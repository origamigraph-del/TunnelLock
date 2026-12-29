// Command awg runs one AmneziaWG (or plain WireGuard) connection for TunnelLock.
//
// The tunnel lives entirely in this process (amneziawg-go with a userspace network
// stack): it never touches the phone's interfaces or routes. Xray hands it the apps'
// traffic over a SOCKS5 proxy on 127.0.0.1 that wants a random login, so no other app
// on the phone can use it.
//
// The configuration comes in on stdin, so no key is ever in a file or on the command
// line. The program ends when stdin closes: it cannot outlive TunnelLock.
//
//	listen=127.0.0.1:0
//	user=...            the proxy's login
//	password=...
//	address=10.8.1.2    one line per address of this end of the tunnel
//	dns=1.1.1.1         one line per resolver, asked through the tunnel
//	mtu=1280
//	endpoint=host:port  the server; names are looked up here
//	device=key=value    one line per UAPI setting of the device (private_key, jc, h1...)
//	peer=key=value      and of the server (public_key first, preshared_key...)
//	start
//
// It answers on stdout, one event per line: "LISTEN <address>", "HANDSHAKE" once the
// server has answered, "LOG <text>" and "ERROR <text>" (then it ends).
//
// It can also be the network behind an OpenVPN process: see packets.go.
package main

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

const (
	resolveTimeout = 10 * time.Second
	// Without an answer for this long the next address of the server is tried
	// (the name is looked up again too: it may have moved).
	endpointPatience = 15 * time.Second
)

type config struct {
	listen, user, password string
	addresses, dns         []netip.Addr
	mtu                    int
	endpoint               string
	device, peer           []string
	packets                string
}

var (
	outMu sync.Mutex
	out   io.Writer = os.Stdout
)

// TunnelLock's log may be sent to the developer: it never says which server is used.
var addresses = regexp.MustCompile(`\[?[0-9a-fA-F]*:[0-9a-fA-F:.]*:[0-9a-fA-F.]*(%\w+)?\]?(:\d+)?|\b\d+\.\d+\.\d+\.\d+(:\d+)?`)

func complain(format string, args ...any) {
	say("LOG %s", addresses.ReplaceAllString(fmt.Sprintf(format, args...), "[address]"))
}

func say(format string, args ...any) {
	line := strings.ReplaceAll(fmt.Sprintf(format, args...), "\n", " ")
	outMu.Lock()
	defer outMu.Unlock()
	fmt.Fprintln(out, line)
}

func main() {
	in := bufio.NewReader(os.Stdin)
	cfg, err := readConfig(in)
	if err == nil && cfg.packets != "" {
		var p *packets
		if p, err = startPackets(cfg); err == nil {
			say("LISTEN %s", p.proxy.Addr())
			p.follow(in)
			p.close()
			return
		}
	} else if err == nil {
		var t *tunnel
		if t, err = start(cfg); err == nil {
			say("LISTEN %s", t.proxy.Addr())
			// Until TunnelLock closes the pipe, or is gone.
			io.Copy(io.Discard, in)
			t.close()
			return
		}
	}
	say("ERROR %v", err)
	os.Exit(1)
}

func readConfig(in *bufio.Reader) (*config, error) {
	c := &config{listen: "127.0.0.1:0", mtu: 1280}
	for {
		line, err := in.ReadString('\n')
		if err != nil {
			return nil, errors.New("the configuration ended early")
		}
		line = strings.TrimRight(line, "\r\n")
		if line == "start" {
			break
		}
		key, value, _ := strings.Cut(line, "=")
		switch key {
		case "listen":
			c.listen = value
		case "user":
			c.user = value
		case "password":
			c.password = value
		case "address", "dns":
			addr, err := netip.ParseAddr(value)
			if err != nil {
				return nil, fmt.Errorf("bad %s: %w", key, err)
			}
			if key == "dns" {
				c.dns = append(c.dns, addr.Unmap())
			} else {
				c.addresses = append(c.addresses, addr.Unmap())
			}
		case "mtu":
			if c.mtu, err = strconv.Atoi(value); err != nil || c.mtu < 576 || c.mtu > 9000 {
				return nil, fmt.Errorf("bad MTU %q", value)
			}
		case "endpoint":
			c.endpoint = value
		case "packets":
			c.packets = value
		case "device":
			c.device = append(c.device, value)
		case "peer":
			c.peer = append(c.peer, value)
		default:
			return nil, fmt.Errorf("unknown setting %q", key)
		}
	}
	if c.user == "" || c.password == "" {
		return nil, errors.New("the proxy needs a login")
	}
	if c.packets != "" {
		return c, nil
	}
	if len(c.addresses) == 0 || c.endpoint == "" || len(c.peer) == 0 || !strings.HasPrefix(c.peer[0], "public_key=") {
		return nil, errors.New("the address, endpoint or server key is missing")
	}
	return c, nil
}

type tunnel struct {
	dev    *device.Device
	proxy  *proxy
	cancel context.CancelFunc
}

func start(c *config) (*tunnel, error) {
	tunDev, network, err := netstack.CreateNetTUN(c.addresses, c.dns, c.mtu)
	if err != nil {
		return nil, err
	}
	logger := &device.Logger{
		Verbosef: device.DiscardLogf,
		Errorf:   complain,
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), logger)
	if err := dev.IpcSet(strings.Join(c.device, "\n") + "\n"); err != nil {
		dev.Close()
		return nil, err
	}
	t := &tunnel{dev: dev}
	if t.proxy, err = listen(c, network); err != nil {
		dev.Close()
		return nil, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	t.cancel = cancel
	go t.follow(ctx, c)
	return t, nil
}

func (t *tunnel) close() {
	t.cancel()
	t.proxy.close()
	t.dev.Close()
}

// follow gives the device the server's address, tries its other addresses while it does
// not answer, and reports the first handshake.
func (t *tunnel) follow(ctx context.Context, c *config) {
	announced, added := false, false
	for attempt := 0; ctx.Err() == nil; attempt++ {
		addrs, err := resolve(ctx, c.endpoint)
		if err != nil {
			complain("the server's name could not be looked up: %s", strings.ReplaceAll(err.Error(), host(c.endpoint), "[server]"))
			sleep(ctx, 3*time.Second)
			continue
		}
		endpoint := "endpoint=" + addrs[attempt%len(addrs)].String()
		var settings []string
		if added {
			settings = []string{c.peer[0], "update_only=true", endpoint}
		} else {
			// The server is only added once its address is known: a handshake tried before
			// that would hold up the first real one for seconds. Everything goes to it,
			// whatever AllowedIPs the config has: there is no other way out for the apps.
			settings = append(append([]string{}, c.peer...), endpoint, "allowed_ip=0.0.0.0/0", "allowed_ip=::/0")
		}
		if err := t.dev.IpcSet(strings.Join(settings, "\n") + "\n"); err != nil {
			if !added {
				say("ERROR %v", err)
				os.Exit(1)
			}
			complain("setting the server's address failed: %v", err)
		}
		if !added {
			added = true
			t.greet(strings.TrimPrefix(c.peer[0], "public_key="))
		}
		// Stay with this address unless something is sent and nothing comes back.
		since, before := time.Now(), t.stats()
		for ctx.Err() == nil {
			now := t.stats()
			if now.answered && !announced {
				announced = true
				say("HANDSHAKE")
			}
			if now.received != before.received || now.sent == before.sent {
				since, before = time.Now(), now
			} else if time.Since(since) > endpointPatience {
				break
			}
			if announced {
				sleep(ctx, 5*time.Second)
			} else {
				sleep(ctx, 200*time.Millisecond)
			}
		}
	}
}

// greet starts the first handshake now instead of with the first traffic.
func (t *tunnel) greet(publicKey string) {
	var key device.NoisePublicKey
	if err := key.FromHex(publicKey); err != nil {
		return
	}
	if err := t.dev.Up(); err != nil {
		complain("starting failed: %v", err)
	}
	if peer := t.dev.LookupPeer(key); peer != nil {
		peer.SendHandshakeInitiation(false)
	}
}

type stats struct {
	sent, received string
	answered       bool
}

func (t *tunnel) stats() (s stats) {
	state, err := t.dev.IpcGet()
	if err != nil {
		return
	}
	for _, line := range strings.Split(state, "\n") {
		key, value, _ := strings.Cut(line, "=")
		switch key {
		case "tx_bytes":
			s.sent = value
		case "rx_bytes":
			s.received = value
		case "last_handshake_time_sec":
			s.answered = value != "0"
		}
	}
	return
}

func resolve(ctx context.Context, endpoint string) ([]netip.AddrPort, error) {
	name, portText, err := net.SplitHostPort(endpoint)
	if err != nil {
		return nil, err
	}
	port, err := strconv.ParseUint(portText, 10, 16)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(ctx, resolveTimeout)
	defer cancel()
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", name)
	if err != nil {
		return nil, err
	}
	result := make([]netip.AddrPort, 0, len(ips))
	for _, ip := range ips {
		result = append(result, netip.AddrPortFrom(ip.Unmap(), uint16(port)))
	}
	if len(result) == 0 {
		return nil, errors.New("no address found")
	}
	return result, nil
}

func host(endpoint string) string {
	name, _, _ := net.SplitHostPort(endpoint)
	return name
}

func sleep(ctx context.Context, d time.Duration) {
	select {
	case <-ctx.Done():
	case <-time.After(d):
	}
}
