//go:build linux || android || darwin

package core

import (
	"errors"
	"net"

	"golang.org/x/sys/unix"
)

// connectUDP connect()s a bound UDP socket to addr, so replies can use
// plain Write and the kernel filters out other senders. (It also makes
// the SOCKS UDP relay work in sandboxes that reject unconnected UDP
// sendto; on Android either form works.)
func connectUDP(conn *net.UDPConn, addr *net.UDPAddr) error {
	raw, err := conn.SyscallConn()
	if err != nil {
		return err
	}
	var sa unix.Sockaddr
	if ip4 := addr.IP.To4(); ip4 != nil {
		sa4 := &unix.SockaddrInet4{Port: addr.Port}
		copy(sa4.Addr[:], ip4)
		sa = sa4
	} else if ip16 := addr.IP.To16(); ip16 != nil {
		sa6 := &unix.SockaddrInet6{Port: addr.Port, ZoneId: 0}
		copy(sa6.Addr[:], ip16)
		sa = sa6
	} else {
		return errors.New("invalid UDP address")
	}
	var opErr error
	if err := raw.Control(func(fd uintptr) { opErr = unix.Connect(int(fd), sa) }); err != nil {
		return err
	}
	return opErr
}
