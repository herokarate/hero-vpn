package core

import (
	"context"
	"crypto/subtle"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"sync"
	"time"

	M "github.com/sagernet/sing/common/metadata"
)

// Minimal SOCKS5 server: username/password auth (when configured),
// CONNECT and UDP ASSOCIATE,
// IPv4 / IPv6 / domain address types. Intended for loopback use by
// hev-socks5-tunnel inside the app, not as a public proxy.

func (e *Engine) serveSocks() {
	for {
		conn, err := e.socks.Accept()
		if err != nil {
			e.mu.Lock()
			closed := e.closed
			e.mu.Unlock()
			if !closed {
				e.setError(fmt.Errorf("socks accept: %w", err))
			}
			return
		}
		e.track(conn)
		go func() {
			defer e.untrack(conn)
			defer conn.Close()
			e.handleSocks(conn)
		}()
	}
}

func readFull(conn net.Conn, buf []byte) error {
	_, err := io.ReadFull(conn, buf)
	return err
}

// readAddr reads a SOCKS5 address (ATYP + addr + port) from r.
func readAddr(r io.Reader) (M.Socksaddr, error) {
	var head [1]byte
	if _, err := io.ReadFull(r, head[:]); err != nil {
		return M.Socksaddr{}, err
	}
	var dest M.Socksaddr
	switch head[0] {
	case 0x01: // IPv4
		var b [4]byte
		if _, err := io.ReadFull(r, b[:]); err != nil {
			return dest, err
		}
		dest.Addr = netip.AddrFrom4(b)
	case 0x04: // IPv6
		var b [16]byte
		if _, err := io.ReadFull(r, b[:]); err != nil {
			return dest, err
		}
		dest.Addr = netip.AddrFrom16(b)
	case 0x03: // domain
		var l [1]byte
		if _, err := io.ReadFull(r, l[:]); err != nil {
			return dest, err
		}
		b := make([]byte, int(l[0]))
		if _, err := io.ReadFull(r, b); err != nil {
			return dest, err
		}
		dest.Fqdn = string(b)
	default:
		return dest, fmt.Errorf("unsupported address type %d", head[0])
	}
	var p [2]byte
	if _, err := io.ReadFull(r, p[:]); err != nil {
		return dest, err
	}
	dest.Port = binary.BigEndian.Uint16(p[:])
	return dest, nil
}

func writeAddr(w io.Writer, addr M.Socksaddr) error {
	var buf []byte
	switch {
	case addr.IsDomain():
		buf = append(buf, 0x03, byte(len(addr.Fqdn)))
		buf = append(buf, addr.Fqdn...)
	case addr.Addr.Is6():
		b := addr.Addr.As16()
		buf = append(buf, 0x04)
		buf = append(buf, b[:]...)
	default:
		b := addr.Addr.As4()
		buf = append(buf, 0x01)
		buf = append(buf, b[:]...)
	}
	var p [2]byte
	binary.BigEndian.PutUint16(p[:], addr.Port)
	buf = append(buf, p[:]...)
	_, err := w.Write(buf)
	return err
}

func socksReply(conn net.Conn, rep byte, bind M.Socksaddr) error {
	if _, err := conn.Write([]byte{0x05, rep, 0x00}); err != nil {
		return err
	}
	if !bind.IsValid() {
		bind = M.Socksaddr{Addr: netip.IPv4Unspecified(), Port: 0}
	}
	return writeAddr(conn, bind)
}

func (e *Engine) handleSocks(conn net.Conn) {
	_ = conn.SetDeadline(time.Now().Add(30 * time.Second))
	var greet [2]byte
	if err := readFull(conn, greet[:]); err != nil {
		return
	}
	if greet[0] != 0x05 {
		return
	}
	methods := make([]byte, int(greet[1]))
	if err := readFull(conn, methods); err != nil {
		return
	}
	if e.cfg.SocksUsername == "" {
		noAuth := false
		for _, m := range methods {
			if m == 0x00 {
				noAuth = true
			}
		}
		if !noAuth {
			_, _ = conn.Write([]byte{0x05, 0xFF})
			return
		}
		if _, err := conn.Write([]byte{0x05, 0x00}); err != nil {
			return
		}
	} else {
		userPass := false
		for _, m := range methods {
			if m == 0x02 {
				userPass = true
			}
		}
		if !userPass {
			_, _ = conn.Write([]byte{0x05, 0xFF})
			return
		}
		if _, err := conn.Write([]byte{0x05, 0x02}); err != nil {
			return
		}
		var head [2]byte
		if err := readFull(conn, head[:]); err != nil || head[0] != 0x01 {
			return
		}
		user := make([]byte, int(head[1]))
		if err := readFull(conn, user); err != nil {
			return
		}
		var plen [1]byte
		if err := readFull(conn, plen[:]); err != nil {
			return
		}
		pass := make([]byte, int(plen[0]))
		if err := readFull(conn, pass); err != nil {
			return
		}
		ok := subtle.ConstantTimeCompare(user, []byte(e.cfg.SocksUsername)) == 1 &&
			subtle.ConstantTimeCompare(pass, []byte(e.cfg.SocksPassword)) == 1
		status := byte(0x01)
		if ok {
			status = 0x00
		}
		if _, err := conn.Write([]byte{0x01, status}); err != nil || !ok {
			return
		}
	}
	var req [3]byte // VER CMD RSV
	if err := readFull(conn, req[:]); err != nil {
		return
	}
	if req[0] != 0x05 {
		return
	}
	dest, err := readAddr(conn)
	if err != nil {
		_ = socksReply(conn, 0x08, M.Socksaddr{}) // address type not supported
		return
	}
	_ = conn.SetDeadline(time.Time{})

	switch req[1] {
	case 0x01: // CONNECT
		e.socksConnect(conn, dest)
	case 0x03: // UDP ASSOCIATE
		e.socksUDPAssociate(conn)
	default:
		_ = socksReply(conn, 0x07, M.Socksaddr{}) // command not supported
	}
}

func (e *Engine) socksConnect(conn net.Conn, dest M.Socksaddr) {
	ctx, cancel := context.WithTimeout(e.ctx, time.Duration(e.cfg.DialTimeoutSec)*time.Second)
	remote, err := e.client.DialConn(ctx, dest)
	cancel()
	if err != nil {
		e.setError(fmt.Errorf("tuic dial %s: %w", dest, err))
		_ = socksReply(conn, 0x05, M.Socksaddr{}) // connection refused (generic)
		return
	}
	e.markConnected()
	defer remote.Close()
	if err := socksReply(conn, 0x00, M.Socksaddr{Addr: netip.MustParseAddr("127.0.0.1"), Port: 0}); err != nil {
		return
	}
	relay(conn, remote)
}

type closeWriter interface{ CloseWrite() error }

func relay(a, b net.Conn) {
	done := make(chan struct{}, 2)
	copyFn := func(dst, src net.Conn) {
		_, _ = io.Copy(dst, src)
		if cw, ok := dst.(closeWriter); ok {
			_ = cw.CloseWrite()
		}
		done <- struct{}{}
	}
	go copyFn(a, b)
	go copyFn(b, a)
	<-done
	// Give the other direction a brief chance to flush, then force close.
	_ = a.SetDeadline(time.Now().Add(2 * time.Second))
	_ = b.SetDeadline(time.Now().Add(2 * time.Second))
	<-done
}

func (e *Engine) socksUDPAssociate(tcpConn net.Conn) {
	local, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		e.setError(err)
		_ = socksReply(tcpConn, 0x01, M.Socksaddr{})
		return
	}
	defer local.Close()
	bind := M.SocksaddrFromNet(local.LocalAddr())
	if err := socksReply(tcpConn, 0x00, bind); err != nil {
		return
	}

	ctx, cancel := context.WithTimeout(e.ctx, time.Duration(e.cfg.DialTimeoutSec)*time.Second)
	remote, err := e.client.ListenPacket(ctx)
	cancel()
	if err != nil {
		e.setError(fmt.Errorf("tuic udp session: %w", err))
		return
	}
	e.markConnected()
	defer remote.Close()

	// Association lives as long as the TCP control connection.
	go func() {
		buf := make([]byte, 512)
		for {
			if _, err := tcpConn.Read(buf); err != nil {
				_ = local.Close()
				_ = remote.Close()
				return
			}
		}
	}()

	var clientMu sync.Mutex
	var clientAddr net.Addr
	connected := false // local socket connect()ed to the (single) client
	getClient := func() (net.Addr, bool) {
		clientMu.Lock()
		defer clientMu.Unlock()
		return clientAddr, connected
	}
	// local -> tuic
	go func() {
		buf := make([]byte, 65535)
		for {
			n, addr, err := local.ReadFrom(buf)
			if err != nil {
				return
			}
			clientMu.Lock()
			if clientAddr == nil {
				clientAddr = addr
				if udpConn, ok := local.(*net.UDPConn); ok {
					if udpAddr, ok := addr.(*net.UDPAddr); ok {
						// Best effort: replies then use Write; on
						// failure we fall back to WriteTo.
						connected = connectUDP(udpConn, udpAddr) == nil
					}
				}
			}
			clientMu.Unlock()
			payload, dest, err := parseUDPHeader(buf[:n])
			if err != nil {
				continue // drop fragmented / malformed datagrams
			}
			if _, err := remote.WriteTo(payload, dest); err != nil {
				e.setError(fmt.Errorf("tuic udp write: %w", err))
				return
			}
		}
	}()

	// tuic -> local
	buf := make([]byte, 65535)
	for {
		n, addr, err := remote.ReadFrom(buf)
		if err != nil {
			if !errors.Is(err, net.ErrClosed) {
				e.setError(fmt.Errorf("tuic udp read: %w", err))
			}
			return
		}
		target, isConnected := getClient()
		if target == nil {
			continue
		}
		src := M.SocksaddrFromNet(addr)
		var out []byte
		out = append(out, 0x00, 0x00, 0x00) // RSV + FRAG
		// writeAddr to a byte sink
		out = appendAddrBytes(out, src)
		out = append(out, buf[:n]...)
		var writeErr error
		if isConnected {
			_, writeErr = local.(*net.UDPConn).Write(out)
		} else {
			_, writeErr = local.WriteTo(out, target)
		}
		if writeErr != nil {
			return
		}
	}
}

func appendAddrBytes(out []byte, addr M.Socksaddr) []byte {
	switch {
	case addr.IsDomain():
		out = append(out, 0x03, byte(len(addr.Fqdn)))
		out = append(out, addr.Fqdn...)
	case addr.Addr.Is6() && !addr.Addr.Is4In6():
		b := addr.Addr.As16()
		out = append(out, 0x04)
		out = append(out, b[:]...)
	default:
		b := addr.Addr.As4()
		out = append(out, 0x01)
		out = append(out, b[:]...)
	}
	var p [2]byte
	binary.BigEndian.PutUint16(p[:], addr.Port)
	return append(out, p[:]...)
}

func parseUDPHeader(packet []byte) (payload []byte, dest M.Socksaddr, err error) {
	if len(packet) < 4 {
		return nil, dest, errors.New("short udp packet")
	}
	if packet[2] != 0x00 {
		return nil, dest, errors.New("fragmented udp not supported")
	}
	rest := packet[3:]
	// Reuse readAddr over a byte reader.
	r := &byteReader{b: rest}
	dest, err = readAddr(r)
	if err != nil {
		return nil, dest, err
	}
	return rest[r.off:], dest, nil
}

type byteReader struct {
	b   []byte
	off int
}

func (r *byteReader) Read(p []byte) (int, error) {
	if r.off >= len(r.b) {
		return 0, io.EOF
	}
	n := copy(p, r.b[r.off:])
	r.off += n
	return n, nil
}
