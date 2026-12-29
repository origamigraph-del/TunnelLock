package main

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"io"
	"net"
	"net/netip"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

// farEnd stands for OpenVPN and the network behind its server: what it reads from the
// socket goes into a network of its own, with a TCP and a UDP echo at <at>.
func farEnd(t *testing.T, path, at string) *net.UnixConn {
	address := netip.MustParseAddrPort(at)
	device, network, err := netstack.CreateNetTUN([]netip.Addr{address.Addr()}, nil, 1500)
	if err != nil {
		t.Fatal(err)
	}
	l, err := network.ListenTCPAddrPort(address)
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() { io.Copy(c, c); c.Close() }()
		}
	}()
	u, err := network.ListenUDPAddrPort(address)
	if err != nil {
		t.Fatal(err)
	}
	dns, err := network.ListenUDPAddrPort(netip.AddrPortFrom(address.Addr(), 53))
	if err != nil {
		t.Fatal(err)
	}
	go answerNames(dns)
	go func() {
		b := make([]byte, maxDatagram)
		for {
			n, from, err := u.ReadFrom(b)
			if err != nil {
				return
			}
			u.WriteTo(b[:n], from)
		}
	}()
	link, err := net.DialUnix("unixpacket", nil, &net.UnixAddr{Name: path, Net: "unixpacket"})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { link.Close() })
	go func() {
		b := make([]byte, maxDatagram)
		for {
			n, err := link.Read(b)
			if err != nil {
				return
			}
			device.Write([][]byte{b[:n]}, 0)
		}
	}()
	go func() {
		b, sizes := [][]byte{make([]byte, maxDatagram)}, []int{0}
		for {
			if _, err := device.Read(b, sizes, 0); err != nil {
				return
			}
			link.Write(b[0][:sizes[0]])
		}
	}()
	return link
}

func echoes(t *testing.T, p *packets, to string, size int) {
	t.Helper()
	c, code, _ := socks(t, &tunnel{proxy: p.proxy}, "p", 1, to)
	if code != replyOK {
		t.Fatalf("connect: %d", code)
	}
	sent := make([]byte, size)
	rand.Read(sent)
	go func() { c.Write(sent); c.(*net.TCPConn).CloseWrite() }()
	if got, err := io.ReadAll(c); err != nil || !bytes.Equal(got, sent) {
		t.Fatalf("echo: %d of %d bytes, %v", len(got), size, err)
	}
}

func TestPackets(t *testing.T) {
	path := filepath.Join(t.TempDir(), "p")
	c, err := readConfig(bufio.NewReader(strings.NewReader("user=u\npassword=p\npackets=" + path + "\nstart\n")))
	if err != nil {
		t.Fatal(err)
	}
	p, err := startPackets(c)
	if err != nil {
		t.Fatal(err)
	}
	defer p.close()

	// A request that comes before OpenVPN has connected waits for it.
	early := make(chan struct{})
	go func() {
		defer close(early)
		echoes(t, p, "10.8.1.1:7", 100)
	}()
	time.Sleep(300 * time.Millisecond)
	link := farEnd(t, path, "10.8.1.1:7")
	if err := p.command("open mtu=1500 address=10.8.1.2 dns=10.8.1.1"); err != nil {
		t.Fatal(err)
	}
	<-early
	echoes(t, p, "10.8.1.1:7", 3<<20)
	// By name: the health checks do that. The test's resolver says 10.8.1.1 to every one.
	echoes(t, p, "echo.test:7", 100)

	_, code, relay := socks(t, &tunnel{proxy: p.proxy}, "p", 3, "0.0.0.0:0")
	if code != replyOK {
		t.Fatalf("associate: %d", code)
	}
	u, err := net.DialUDP("udp", nil, net.UDPAddrFromAddrPort(relay))
	if err != nil {
		t.Fatal(err)
	}
	defer u.Close()
	u.SetDeadline(time.Now().Add(10 * time.Second))
	packet := append(appendAddress([]byte{0, 0, 0}, netip.MustParseAddrPort("10.8.1.1:7")), "hello"...)
	u.Write(packet)
	b := make([]byte, 100)
	if n, err := u.Read(b); err != nil || !bytes.Equal(b[:n], packet) {
		t.Fatalf("UDP echo: %x, %v", b[:n], err)
	}

	// OpenVPN reconnects and the server gives another address: a new link, a new network.
	next := farEnd(t, path, "10.9.0.1:7")
	if err := p.command("open mtu=1400 address=10.9.0.2 address=fd00::2"); err != nil {
		t.Fatal(err)
	}
	link.Close()
	echoes(t, p, "10.9.0.1:7", 1<<20)

	// OpenVPN gone: nothing gets anywhere.
	next.Close()
	time.Sleep(100 * time.Millisecond)
	s, err := net.Dial("tcp", p.proxy.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	s.SetDeadline(time.Now().Add(3 * time.Second))
	s.Write([]byte{5, 1, 2, 1, 1, 'u', 1, 'p'})
	s.Write(appendAddress([]byte{5, 1, 0}, netip.MustParseAddrPort("10.9.0.1:7")))
	answer, _ := io.ReadAll(s)
	if len(answer) > 5 && answer[5] == replyOK {
		t.Fatal("connected without OpenVPN")
	}
}

func TestPacketsRefusesBadCommands(t *testing.T) {
	p := &packets{}
	for _, line := range []string{"", "close", "open", "open mtu=5 address=10.0.0.1", "open address=nonsense"} {
		if p.command(line) == nil {
			t.Errorf("accepted %q", line)
		}
	}
}
