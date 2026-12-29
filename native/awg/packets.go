package main

import (
	"bufio"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"

	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun/netstack"
)

// packets is the other way to use this program: something else (OpenVPN) holds the
// connection to the server and wants a network interface. It gets a socket instead, one
// IP packet per message, and this program is the network behind it, served as the same
// SOCKS5 proxy. So OpenVPN can be one of several ways out side by side, which the
// phone's single VPN interface does not allow.
//
//	packets=<path>      in place of endpoint, device and peer: the socket to listen on
//
// After "start", each time OpenVPN has its addresses:
//
//	open mtu=1500 address=10.8.0.2 address=fd00::2 dns=10.8.0.1
type packets struct {
	path     string
	listener *net.UnixListener
	proxy    *proxy

	mu     sync.Mutex
	device tun.Device
	link   *net.UnixConn
}

func startPackets(c *config) (*packets, error) {
	os.Remove(c.packets)
	l, err := net.ListenUnix("unixpacket", &net.UnixAddr{Name: c.packets, Net: "unixpacket"})
	if err != nil {
		return nil, err
	}
	p := &packets{path: c.packets, listener: l}
	if p.proxy, err = listen(c, nil); err != nil {
		l.Close()
		return nil, err
	}
	go p.accept()
	return p, nil
}

func (p *packets) close() {
	p.proxy.close()
	p.listener.Close()
	p.mu.Lock()
	device, link := p.device, p.link
	p.device, p.link = nil, nil
	p.mu.Unlock()
	if link != nil {
		link.Close()
	}
	if device != nil {
		device.Close()
	}
}

// follow obeys the commands on stdin until it closes.
func (p *packets) follow(in *bufio.Reader) {
	for {
		line, err := in.ReadString('\n')
		if err != nil {
			return
		}
		if err := p.command(strings.TrimSpace(line)); err != nil {
			complain("%v", err)
		}
	}
}

func (p *packets) command(line string) error {
	fields := strings.Fields(line)
	if len(fields) == 0 || fields[0] != "open" {
		return errors.New("unknown command")
	}
	mtu := 1500
	var addresses, dns []netip.Addr
	for _, field := range fields[1:] {
		key, value, _ := strings.Cut(field, "=")
		switch key {
		case "mtu":
			n, err := strconv.Atoi(value)
			if err != nil || n < 576 || n > 9000 {
				return fmt.Errorf("bad MTU %q", value)
			}
			mtu = n
		case "address", "dns":
			a, err := netip.ParseAddr(value)
			if err != nil {
				return fmt.Errorf("bad address: %w", err)
			}
			if key == "dns" {
				dns = append(dns, a.Unmap())
			} else {
				addresses = append(addresses, a.Unmap())
			}
		}
	}
	if len(addresses) == 0 {
		return errors.New("no address in the tunnel")
	}
	device, network, err := netstack.CreateNetTUN(addresses, dns, mtu)
	if err != nil {
		return err
	}
	p.mu.Lock()
	old := p.device
	p.device = device
	p.mu.Unlock()
	go p.fromApps(device)
	p.proxy.use(network, addresses)
	if old != nil {
		old.Close()
	}
	say("OPENED")
	return nil
}

// accept takes OpenVPN's end of the socket. A new one replaces the last: OpenVPN asks for
// its new interface before it closes the old one.
func (p *packets) accept() {
	for {
		c, err := p.listener.AcceptUnix()
		if err != nil {
			return
		}
		p.mu.Lock()
		old := p.link
		p.link = c
		p.mu.Unlock()
		if old != nil {
			old.Close()
		}
		go p.fromServer(c)
	}
}

func (p *packets) fromServer(c *net.UnixConn) {
	buffer := make([]byte, maxDatagram)
	for {
		n, err := c.Read(buffer)
		if err != nil || n == 0 {
			break
		}
		p.mu.Lock()
		device := p.device
		p.mu.Unlock()
		if device != nil {
			device.Write([][]byte{buffer[:n]}, 0)
		}
	}
	p.mu.Lock()
	if p.link == c {
		p.link = nil
	}
	p.mu.Unlock()
	c.Close()
}

// fromApps reads until the device is closed, also while OpenVPN is away: then the packets
// are dropped, there is nowhere else for them to go.
func (p *packets) fromApps(device tun.Device) {
	buffer, sizes := [][]byte{make([]byte, maxDatagram)}, []int{0}
	for {
		if _, err := device.Read(buffer, sizes, 0); err != nil {
			return
		}
		p.mu.Lock()
		link := p.link
		if p.device != device {
			link = nil // packets from the address the server gave before
		}
		p.mu.Unlock()
		if link != nil {
			link.Write(buffer[0][:sizes[0]])
		}
	}
}
