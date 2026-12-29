package main

import (
	"bufio"
	"bytes"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
	"golang.org/x/net/dns/dnsmessage"
)

func keys(t *testing.T) (private, public string) {
	k, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	return hex.EncodeToString(k.Bytes()), hex.EncodeToString(k.PublicKey().Bytes())
}

func freePort(t *testing.T) int {
	c, err := net.ListenPacket("udp", ":0")
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	return c.LocalAddr().(*net.UDPAddr).Port
}

// server is the far end: an AmneziaWG peer at 10.8.1.1 with TCP and UDP echo on port 7.
func server(t *testing.T, private, clientPublic, psk string, obfuscation []string) int {
	tunDev, network, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr("10.8.1.1"), netip.MustParseAddr("fd00::1")}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	dev := device.NewDevice(tunDev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "server: "))
	t.Cleanup(dev.Close)
	port := freePort(t)
	settings := append([]string{"private_key=" + private, fmt.Sprintf("listen_port=%d", port)}, obfuscation...)
	settings = append(settings, "public_key="+clientPublic, "preshared_key="+psk, "allowed_ip=10.8.1.2/32", "allowed_ip=fd00::2/128")
	if err := dev.IpcSet(strings.Join(settings, "\n") + "\n"); err != nil {
		t.Fatal(err)
	}
	if err := dev.Up(); err != nil {
		t.Fatal(err)
	}
	l, err := network.ListenTCPAddrPort(netip.MustParseAddrPort("10.8.1.1:7"))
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
	for _, at := range []string{"10.8.1.1:7", "[fd00::1]:7"} {
		u, err := network.ListenUDPAddrPort(netip.MustParseAddrPort(at))
		if err != nil {
			t.Fatal(err)
		}
		go func() {
			b := make([]byte, 65535)
			for {
				n, from, err := u.ReadFrom(b)
				if err != nil {
					return
				}
				u.WriteTo(b[:n], from)
			}
		}()
	}
	dns, err := network.ListenUDPAddrPort(netip.MustParseAddrPort("10.8.1.1:53"))
	if err != nil {
		t.Fatal(err)
	}
	go answerNames(dns)
	return port
}

// answerNames says that every name is at 10.8.1.1.
func answerNames(c net.PacketConn) {
	b := make([]byte, 1500)
	for {
		n, from, err := c.ReadFrom(b)
		if err != nil {
			return
		}
		var m dnsmessage.Message
		if m.Unpack(b[:n]) != nil || len(m.Questions) == 0 {
			continue
		}
		reply := dnsmessage.Message{Header: dnsmessage.Header{ID: m.ID, Response: true, RecursionAvailable: true}, Questions: m.Questions[:1]}
		if q := m.Questions[0]; q.Type == dnsmessage.TypeA {
			reply.Answers = []dnsmessage.Resource{{
				Header: dnsmessage.ResourceHeader{Name: q.Name, Type: q.Type, Class: q.Class, TTL: 60},
				Body:   &dnsmessage.AResource{A: [4]byte{10, 8, 1, 1}},
			}}
		}
		if packed, err := reply.Pack(); err == nil {
			c.WriteTo(packed, from)
		}
	}
}

func client(t *testing.T, port int, private, serverPublic, psk string, obfuscation []string) *tunnel {
	var b strings.Builder
	b.WriteString("user=u\npassword=p\naddress=10.8.1.2\naddress=fd00::2\ndns=10.8.1.1\nmtu=1280\n")
	fmt.Fprintf(&b, "endpoint=localhost:%d\ndevice=private_key=%s\n", port, private)
	for _, line := range obfuscation {
		b.WriteString("device=" + line + "\n")
	}
	fmt.Fprintf(&b, "peer=public_key=%s\npeer=preshared_key=%s\nstart\n", serverPublic, psk)
	c, err := readConfig(bufio.NewReader(strings.NewReader(b.String())))
	if err != nil {
		t.Fatal(err)
	}
	tun, err := start(c)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(tun.close)
	return tun
}

func socks(t *testing.T, tun *tunnel, password string, command byte, to string) (net.Conn, byte, netip.AddrPort) {
	c, err := net.Dial("tcp", tun.proxy.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	c.SetDeadline(time.Now().Add(20 * time.Second))
	c.Write([]byte{5, 1, 2})
	c.Write(append([]byte{1, 1, 'u', byte(len(password))}, password...))
	var hello [4]byte
	if _, err := io.ReadFull(c, hello[:]); err != nil {
		t.Fatal(err)
	}
	if hello[3] != 0 {
		return c, 0xff, netip.AddrPort{}
	}
	if at, err := netip.ParseAddrPort(to); err == nil {
		c.Write(appendAddress([]byte{5, command, 0}, at))
	} else {
		name, _, _ := net.SplitHostPort(to)
		c.Write(append(append([]byte{5, command, 0, 3, byte(len(name))}, name...), 0, 7))
	}
	var head [3]byte
	if _, err := io.ReadFull(c, head[:]); err != nil {
		t.Fatal(err)
	}
	bound, err := readTarget(c)
	if err != nil {
		t.Fatal(err)
	}
	return c, head[1], netip.AddrPortFrom(bound.ip, bound.port)
}

var versions = map[string][]string{
	"wireguard": nil,
	"awg1":      {"jc=4", "jmin=40", "jmax=70", "s1=86", "s2=12", "h1=1106457265", "h2=249455488", "h3=1209847463", "h4=1646644382"},
	"awg1.5": {"jc=4", "jmin=40", "jmax=70", "s1=86", "s2=12", "h1=1106457265", "h2=249455488", "h3=1209847463", "h4=1646644382",
		"i1=<r 2><b 0x858000010001000000000669636c6f756403636f6d0000010001c00c000100010000105a00044d583737>"},
	"awg2": {"jc=4", "jmin=10", "jmax=50", "s1=30", "s2=40", "s3=20", "s4=15", "h1=100-200", "h2=300-400", "h3=500-600", "h4=700-800"},
	"awg3.1": {"jc=3", "jmin=10", "jmax=30", "s1=30", "s2=40", "s3=20", "s4=12", "h1=100-200", "h2=300-400", "h3=500-600", "h4=700-800",
		"header_protection_key=" + strings.Repeat("ab", 32), "content_padding_addition=10-100", "rekey_after_time=100-120", "rekey_timeout=3-7",
		"reject_after_time=150-180", "keepalive_timeout=5-15", "max_handshake_attempts=15-20", "random_trailers=1", "disable_cookies=1"},
}

func TestTunnel(t *testing.T) {
	for name, obfuscation := range versions {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			clientPrivate, clientPublic := keys(t)
			serverPrivate, serverPublic := keys(t)
			psk := strings.Repeat("5a", 32)
			port := server(t, serverPrivate, clientPublic, psk, obfuscation)
			tun := client(t, port, clientPrivate, serverPublic, psk, obfuscation)

			// Before any traffic.
			for until := time.Now().Add(10 * time.Second); !tun.stats().answered; time.Sleep(20 * time.Millisecond) {
				if time.Now().After(until) {
					t.Fatal("no handshake")
				}
			}

			c, code, _ := socks(t, tun, "p", 1, "10.8.1.1:7")
			if code != replyOK {
				t.Fatalf("connect: %d", code)
			}
			// Larger than any buffer on the way, and the end must come through.
			sent := make([]byte, 3<<20)
			rand.Read(sent)
			go func() { c.Write(sent); c.(*net.TCPConn).CloseWrite() }()
			got, err := io.ReadAll(c)
			if err != nil || !bytes.Equal(got, sent) {
				t.Fatalf("echo: %d of %d bytes, %v", len(got), len(sent), err)
			}
			// By name, looked up inside the tunnel (the second time from memory).
			for range 2 {
				c, code, _ := socks(t, tun, "p", 1, "echo.example:7")
				if code != replyOK {
					t.Fatalf("connect by name: %d", code)
				}
				c.Write([]byte("ping"))
				b := make([]byte, 4)
				if _, err := io.ReadFull(c, b); err != nil || string(b) != "ping" {
					t.Fatalf("echo by name: %q, %v", b, err)
				}
			}

			_, code, relay := socks(t, tun, "p", 3, "0.0.0.0:0")
			if code != replyOK {
				t.Fatalf("associate: %d", code)
			}
			u, err := net.DialUDP("udp", nil, net.UDPAddrFromAddrPort(relay))
			if err != nil {
				t.Fatal(err)
			}
			defer u.Close()
			u.SetDeadline(time.Now().Add(10 * time.Second))
			for _, to := range []string{"10.8.1.1:7", "[fd00::1]:7"} {
				packet := append(appendAddress([]byte{0, 0, 0}, netip.MustParseAddrPort(to)), "hello"...)
				u.Write(packet)
				b := make([]byte, 100)
				n, err := u.Read(b)
				if err != nil || !bytes.Equal(b[:n], packet) {
					t.Fatalf("UDP echo from %s: %x, %v", to, b[:n], err)
				}
			}
		})
	}
}

func TestProxyRefusesWrongLogin(t *testing.T) {
	private, public := keys(t)
	tun := client(t, 9, private, public, strings.Repeat("00", 32), nil)
	if _, code, _ := socks(t, tun, "wrong", 1, "10.8.1.1:7"); code != 0xff {
		t.Fatalf("a wrong password was accepted (%d)", code)
	}
}

func TestReadConfigRefusesIncomplete(t *testing.T) {
	for _, text := range []string{"", "user=u\npassword=p\nstart\n", "nonsense=1\nstart\n", "mtu=5\nstart\n"} {
		if _, err := readConfig(bufio.NewReader(strings.NewReader(text))); err == nil {
			t.Errorf("accepted %q", text)
		}
	}
}

func TestAddressRoundTrip(t *testing.T) {
	b := appendAddress(nil, netip.MustParseAddrPort("[2001:db8::1]:443"))
	got, err := readTarget(bytes.NewReader(b))
	if err != nil || got.ip.String() != "2001:db8::1" || got.port != 443 || binary.BigEndian.Uint16(b[17:]) != 443 {
		t.Fatalf("%v %v", got, err)
	}
}

func TestLogHidesAddresses(t *testing.T) {
	var b bytes.Buffer
	outMu.Lock()
	out = &b
	outMu.Unlock()
	defer func() { outMu.Lock(); out = os.Stdout; outMu.Unlock() }()
	complain("write udp4 0.0.0.0:40000->203.0.113.7:51820 and [2001:db8::7]:51820: network is unreachable, at 12:30")
	got := b.String()
	if strings.Contains(got, "203.0") || strings.Contains(got, "db8") || !strings.Contains(got, "network is unreachable") {
		t.Fatal(got)
	}
}
