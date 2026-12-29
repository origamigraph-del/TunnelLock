package main

import (
	"context"
	"crypto/subtle"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
)

const (
	handshakeTimeout = 15 * time.Second
	dialTimeout      = 20 * time.Second
	// A UDP association with nothing in either direction for this long is dropped.
	udpIdle = 5 * time.Minute
	// After one side of a connection ended, the other gets this long to finish.
	halfCloseTimeout = 2 * time.Minute
	maxDatagram      = 65535
	// Names are looked up through the tunnel; an answer is used again for this long.
	nameLifetime = time.Minute
	maxNames     = 512
)

// proxy is a SOCKS5 server (RFC 1928, RFC 1929) whose connections and datagrams leave
// through the tunnel.
type proxy struct {
	listener       net.Listener
	user, password string

	mu      sync.Mutex
	conns   map[net.Conn]struct{}
	names   map[string]answer
	current *inside
	ready   chan struct{} // closed once there is a network
}

// inside is the network in the tunnel, and this end's addresses there.
type inside struct {
	network *netstack.Net
	v4, v6  netip.Addr
}

type answer struct {
	addrs []netip.Addr
	until time.Time
}

func listen(c *config, network *netstack.Net) (*proxy, error) {
	l, err := net.Listen("tcp4", c.listen)
	if err != nil {
		return nil, err
	}
	p := &proxy{listener: l, user: c.user, password: c.password, conns: map[net.Conn]struct{}{}, names: map[string]answer{}, ready: make(chan struct{})}
	if network != nil {
		p.use(network, c.addresses)
	}
	go p.serve()
	return p, nil
}

// use makes network the way out for everything that starts from now on.
func (p *proxy) use(network *netstack.Net, addresses []netip.Addr) {
	in := &inside{network: network}
	for _, a := range addresses {
		if a.Is6() {
			in.v6 = a
		} else {
			in.v4 = a
		}
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.current == nil {
		close(p.ready)
	}
	p.current = in
	clear(p.names)
}

// inside waits for the network, if there is none yet.
func (p *proxy) inside(ctx context.Context) (*inside, error) {
	select {
	case <-p.ready:
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.current, nil
}

func (p *proxy) Addr() net.Addr { return p.listener.Addr() }

func (p *proxy) serve() {
	for {
		c, err := p.listener.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return
			}
			time.Sleep(50 * time.Millisecond) // e.g. out of file descriptors for a moment
			continue
		}
		go func() {
			p.track(c, true)
			defer p.track(c, false)
			defer c.Close()
			p.handle(c)
		}()
	}
}

func (p *proxy) track(c net.Conn, add bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if add {
		p.conns[c] = struct{}{}
	} else {
		delete(p.conns, c)
	}
}

func (p *proxy) close() {
	p.listener.Close()
	p.mu.Lock()
	defer p.mu.Unlock()
	for c := range p.conns {
		c.Close()
	}
}

// target is an address as SOCKS carries it: an IP, or a name for the tunnel's resolver.
type target struct {
	ip   netip.Addr
	name string
	port uint16
}

const (
	replyOK           = 0
	replyFailed       = 1
	replyUnreachable  = 4
	replyNotSupported = 7
)

func (p *proxy) handle(c net.Conn) {
	c.SetDeadline(time.Now().Add(handshakeTimeout))
	if !p.login(c) {
		return
	}
	var head [3]byte
	if _, err := io.ReadFull(c, head[:]); err != nil || head[0] != 5 {
		return
	}
	to, err := readTarget(c)
	if err != nil {
		return
	}
	switch head[1] {
	case 1:
		p.connect(c, to)
	case 3:
		p.associate(c)
	default:
		reply(c, replyNotSupported, netip.AddrPort{})
	}
}

func (p *proxy) login(c net.Conn) bool {
	var head [2]byte
	if _, err := io.ReadFull(c, head[:]); err != nil || head[0] != 5 {
		return false
	}
	methods := make([]byte, head[1])
	if _, err := io.ReadFull(c, methods); err != nil {
		return false
	}
	offered := false
	for _, m := range methods {
		offered = offered || m == 2
	}
	if !offered {
		c.Write([]byte{5, 0xff})
		return false
	}
	if _, err := c.Write([]byte{5, 2}); err != nil {
		return false
	}
	var version [1]byte
	if _, err := io.ReadFull(c, version[:]); err != nil || version[0] != 1 {
		return false
	}
	user, err := readShort(c)
	if err != nil {
		return false
	}
	password, err := readShort(c)
	if err != nil {
		return false
	}
	ok := subtle.ConstantTimeCompare(user, []byte(p.user)) & subtle.ConstantTimeCompare(password, []byte(p.password))
	_, err = c.Write([]byte{1, byte(1 - ok)})
	return ok == 1 && err == nil
}

func readShort(r io.Reader) ([]byte, error) {
	var size [1]byte
	if _, err := io.ReadFull(r, size[:]); err != nil {
		return nil, err
	}
	b := make([]byte, size[0])
	_, err := io.ReadFull(r, b)
	return b, err
}

func readTarget(r io.Reader) (target, error) {
	var t target
	var kind [1]byte
	if _, err := io.ReadFull(r, kind[:]); err != nil {
		return t, err
	}
	switch kind[0] {
	case 1, 4:
		b := make([]byte, 4)
		if kind[0] == 4 {
			b = make([]byte, 16)
		}
		if _, err := io.ReadFull(r, b); err != nil {
			return t, err
		}
		ip, _ := netip.AddrFromSlice(b)
		t.ip = ip.Unmap()
	case 3:
		name, err := readShort(r)
		if err != nil {
			return t, err
		}
		t.name = string(name)
		if ip, err := netip.ParseAddr(t.name); err == nil {
			t.ip, t.name = ip.Unmap(), ""
		}
	default:
		return t, errors.New("unknown address type")
	}
	var port [2]byte
	if _, err := io.ReadFull(r, port[:]); err != nil {
		return t, err
	}
	t.port = binary.BigEndian.Uint16(port[:])
	return t, nil
}

func appendAddress(b []byte, a netip.AddrPort) []byte {
	ip := a.Addr().Unmap()
	switch {
	case ip.Is6():
		b = append(b, 4)
		b = append(b, ip.AsSlice()...)
	case ip.Is4():
		b = append(b, 1)
		b = append(b, ip.AsSlice()...)
	default:
		b = append(b, 1, 0, 0, 0, 0)
	}
	return binary.BigEndian.AppendUint16(b, a.Port())
}

func reply(c net.Conn, code byte, bound netip.AddrPort) error {
	_, err := c.Write(appendAddress([]byte{5, code, 0}, bound))
	return err
}

// addresses gives the target's addresses that this tunnel can reach.
func (p *proxy) addresses(ctx context.Context, in *inside, to target) ([]netip.Addr, error) {
	if to.name == "" {
		return []netip.Addr{to.ip}, nil
	}
	p.mu.Lock()
	known := p.names[to.name]
	p.mu.Unlock()
	if time.Now().Before(known.until) {
		return known.addrs, nil
	}
	found, err := in.network.LookupContextHost(ctx, to.name)
	if err != nil {
		return nil, err
	}
	var addrs []netip.Addr
	for _, text := range found {
		if ip, err := netip.ParseAddr(text); err == nil {
			addrs = append(addrs, ip.Unmap())
		}
	}
	if len(addrs) == 0 {
		return nil, errors.New("no address found")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(p.names) >= maxNames {
		clear(p.names)
	}
	p.names[to.name] = answer{addrs, time.Now().Add(nameLifetime)}
	return addrs, nil
}

func (p *proxy) dial(ctx context.Context, to target) (net.Conn, error) {
	in, err := p.inside(ctx)
	if err != nil {
		return nil, err
	}
	addrs, err := p.addresses(ctx, in, to)
	if err != nil {
		return nil, err
	}
	for i, ip := range addrs {
		if (ip.Is6() && !in.v6.IsValid()) || (ip.Is4() && !in.v4.IsValid()) {
			err = errors.New("the tunnel has no such address")
			continue
		}
		// One address that does not answer must not use up the time of the others.
		attempt, cancel := context.WithTimeout(ctx, dialTimeout/time.Duration(min(len(addrs)-i, 3)))
		var c *gonet.TCPConn
		c, err = in.network.DialContextTCPAddrPort(attempt, netip.AddrPortFrom(ip, to.port))
		cancel()
		if err == nil {
			return c, nil
		}
	}
	return nil, err
}

func (p *proxy) connect(c net.Conn, to target) {
	ctx, cancel := context.WithTimeout(context.Background(), dialTimeout)
	remote, err := p.dial(ctx, to)
	cancel()
	if err != nil {
		reply(c, replyUnreachable, netip.AddrPort{})
		return
	}
	defer remote.Close()
	if reply(c, replyOK, netip.AddrPort{}) != nil {
		return
	}
	c.SetDeadline(time.Time{})
	done := make(chan struct{}, 2)
	pipe := func(dst, src net.Conn) {
		io.Copy(dst, src)
		// Pass the end of this direction on; the other may still have data.
		if half, ok := dst.(interface{ CloseWrite() error }); ok {
			half.CloseWrite()
		}
		dst.SetReadDeadline(time.Now().Add(halfCloseTimeout))
		done <- struct{}{}
	}
	go pipe(remote, c)
	go pipe(c, remote)
	<-done
	<-done
}

// associate relays datagrams for as long as the TCP connection that asked for it stays
// open. One socket inside the tunnel serves every destination, so replies from other
// addresses reach the app too (voice and video calls need that).
func (p *proxy) associate(c net.Conn) {
	ctx, cancel := context.WithTimeout(context.Background(), dialTimeout)
	in, err := p.inside(ctx)
	cancel()
	if err != nil {
		reply(c, replyFailed, netip.AddrPort{})
		return
	}
	host := c.LocalAddr().(*net.TCPAddr).IP
	local, err := net.ListenUDP("udp", &net.UDPAddr{IP: host})
	if err != nil {
		reply(c, replyFailed, netip.AddrPort{})
		return
	}
	defer local.Close()
	a := &association{proxy: p, inside: in, local: local, sockets: map[bool]*gonet.UDPConn{}}
	defer a.close()
	if reply(c, replyOK, local.LocalAddr().(*net.UDPAddr).AddrPort()) != nil {
		return
	}
	c.SetDeadline(time.Time{})
	go func() {
		a.fromApp()
		c.Close()
	}()
	io.Copy(io.Discard, c)
}

type association struct {
	proxy  *proxy
	inside *inside
	local  *net.UDPConn

	mu      sync.Mutex
	client  netip.AddrPort
	sockets map[bool]*gonet.UDPConn // by "is IPv6"
	closed  bool
}

func (a *association) close() {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.closed = true
	for _, s := range a.sockets {
		s.Close()
	}
}

func (a *association) touch() { a.local.SetReadDeadline(time.Now().Add(udpIdle)) }

func (a *association) fromApp() {
	buffer := make([]byte, maxDatagram)
	for {
		a.touch()
		n, from, err := a.local.ReadFromUDPAddrPort(buffer)
		if err != nil {
			return
		}
		// Only whoever sent first may use it.
		a.mu.Lock()
		if !a.client.IsValid() {
			a.client = from
		}
		known := a.client == from
		a.mu.Unlock()
		if !known || n < 4 || buffer[2] != 0 {
			continue
		}
		r := &sliceReader{buffer[3:n]}
		to, err := readTarget(r)
		if err != nil {
			continue
		}
		if to.name != "" {
			// Looked up aside, so a slow lookup does not hold up the other datagrams.
			payload := append([]byte(nil), r.rest...)
			go func() {
				ctx, cancel := context.WithTimeout(context.Background(), dialTimeout)
				defer cancel()
				addrs, err := a.proxy.addresses(ctx, a.inside, to)
				if err != nil {
					return
				}
				for _, ip := range addrs {
					if a.send(ip, to.port, payload) {
						return
					}
				}
			}()
			continue
		}
		a.send(to.ip, to.port, r.rest)
	}
}

func (a *association) send(ip netip.Addr, port uint16, payload []byte) bool {
	s := a.socket(ip.Is6())
	if s == nil {
		return false
	}
	_, err := s.WriteTo(payload, &net.UDPAddr{IP: ip.AsSlice(), Port: int(port)})
	return err == nil
}

// socket is this association's socket inside the tunnel for IPv4 or IPv6, nil if the
// tunnel has no such address.
func (a *association) socket(v6 bool) *gonet.UDPConn {
	a.mu.Lock()
	defer a.mu.Unlock()
	if s := a.sockets[v6]; s != nil || a.closed {
		return s
	}
	address := a.inside.v4
	if v6 {
		address = a.inside.v6
	}
	if !address.IsValid() {
		return nil
	}
	s, err := a.inside.network.ListenUDPAddrPort(netip.AddrPortFrom(address, 0))
	if err != nil {
		complain("opening a UDP socket in the tunnel failed: %v", err)
		return nil
	}
	a.sockets[v6] = s
	go a.toApp(s)
	return s
}

func (a *association) toApp(s *gonet.UDPConn) {
	buffer := make([]byte, maxDatagram)
	for {
		n, from, err := s.ReadFrom(buffer)
		if err != nil {
			return
		}
		sender, ok := from.(*net.UDPAddr)
		if !ok {
			continue
		}
		a.mu.Lock()
		client := a.client
		a.mu.Unlock()
		packet := appendAddress(make([]byte, 3, n+22), sender.AddrPort())
		a.touch()
		a.local.WriteToUDPAddrPort(append(packet, buffer[:n]...), client)
	}
}

type sliceReader struct{ rest []byte }

func (r *sliceReader) Read(b []byte) (int, error) {
	if len(r.rest) == 0 {
		return 0, io.EOF
	}
	n := copy(b, r.rest)
	r.rest = r.rest[n:]
	return n, nil
}
