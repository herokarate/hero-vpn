//go:build !linux && !android && !darwin

package core

import (
	"errors"
	"net"
)

func connectUDP(conn *net.UDPConn, addr *net.UDPAddr) error {
	return errors.New("connectUDP unsupported on this platform")
}
