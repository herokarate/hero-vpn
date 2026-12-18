// Package core implements a TUIC v5 client (via github.com/sagernet/sing-quic)
// exposed locally as a SOCKS5 server (TCP CONNECT + UDP ASSOCIATE).
//
// It is deliberately free of any gomobile/go.Seq dependency: the Android
// build is a plain cgo c-shared library (libherotuic.so) with a small C ABI
// (see include/herotuic.h), so it can coexist with libXray in Hero VPN.
package core

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/sagernet/sing-quic/tuic"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	aTLS "github.com/sagernet/sing/common/tls"
)

// Version is the version of this wrapper (not of TUIC itself).
const Version = "0.1.0"

// ProtectFunc is called with the raw fd of every outbound UDP socket
// *before* connect(), so the host app can call VpnService.protect(fd).
// Returning false aborts the connection attempt. May be nil (no protection,
// e.g. desktop loopback tests).
type ProtectFunc func(fd int) bool

// stringList accepts either "h3" or ["h3","spdy/3.1"] in JSON.
type stringList []string

func (s *stringList) UnmarshalJSON(data []byte) error {
	if len(data) == 0 || string(data) == "null" {
		return nil
	}
	if data[0] == '"' {
		var one string
		if err := json.Unmarshal(data, &one); err != nil {
			return err
		}
		if one == "" {
			*s = nil
			return nil
		}
		parts := strings.Split(one, ",")
		out := make([]string, 0, len(parts))
		for _, p := range parts {
			if p = strings.TrimSpace(p); p != "" {
				out = append(out, p)
			}
		}
		*s = out
		return nil
	}
	var many []string
	if err := json.Unmarshal(data, &many); err != nil {
		return err
	}
	*s = many
	return nil
}

// Config is the JSON configuration accepted by hero_tuic_start().
type Config struct {
	Host     string `json:"host"`     // server host name or IP literal (required)
	Port     int    `json:"port"`     // server UDP port (required)
	UUID     string `json:"uuid"`     // TUIC UUID, with or without dashes (required)
	Password string `json:"password"` // TUIC password (required)

	SNI string `json:"sni"` // TLS SNI; default: host (if not an IP)
	// DisableSNI: send no SNI at all (ServerName stays empty). Overrides SNI
	// and the host default. For tuic:// links with disable_sni=1.
	DisableSNI    bool       `json:"disableSNI"`
	ALPN          stringList `json:"alpn"`          // default: ["h3"]
	AllowInsecure bool       `json:"allowInsecure"` // skip TLS certificate verification

	// Congestion: "cubic" (default) | "bbr" | "new_reno" ("reno" accepted).
	Congestion string `json:"congestion"`
	// CongestionController is an alias for Congestion.
	CongestionController string `json:"congestionController"`

	// UDPRelayMode: "native" (default, QUIC datagrams) | "quic" (UDP over streams).
	UDPRelayMode string `json:"udpRelayMode"`

	SocksHost string `json:"socksHost"` // default "127.0.0.1"
	SocksPort int    `json:"socksPort"` // required, 1..65535
	// SocksUsername/SocksPassword: per-session loopback SOCKS auth so
	// other apps cannot use the tunnel through the local port.
	SocksUsername string `json:"socksUsername"`
	SocksPassword string `json:"socksPassword"`

	// ResolvedIP, when set, is dialed instead of resolving Host locally.
	// Strongly recommended on Android: resolve Host in Kotlin (Android DNS)
	// and pass the result here, so no unprotected Go DNS socket is created
	// that could loop into the TUN interface. SNI still uses SNI/Host.
	ResolvedIP string `json:"resolvedIP"`

	// Probe (default true): establish the QUIC connection during Start so
	// handshake failures surface immediately instead of on first traffic.
	// Note TUIC has no auth acknowledgement, so a wrong UUID/password may
	// still only surface as a closed connection on first use.
	Probe *bool `json:"probe"`

	ZeroRTT          bool `json:"zeroRTT"`
	HeartbeatSeconds int  `json:"heartbeatSeconds"` // default 10
	DialTimeoutSec   int  `json:"dialTimeoutSeconds"`
}

func (c *Config) normalize() error {
	c.Host = strings.TrimSpace(c.Host)
	if c.Host == "" {
		return errors.New("host is required")
	}
	if c.Port < 1 || c.Port > 65535 {
		return fmt.Errorf("invalid port %d", c.Port)
	}
	if c.SocksPort < 1 || c.SocksPort > 65535 {
		return fmt.Errorf("invalid socksPort %d", c.SocksPort)
	}
	if c.SocksHost == "" {
		c.SocksHost = "127.0.0.1"
	}
	if _, err := parseUUID(c.UUID); err != nil {
		return err
	}
	if c.Password == "" {
		return errors.New("password is required")
	}
	if c.DisableSNI {
		c.SNI = ""
	} else if c.SNI == "" {
		if _, err := netip.ParseAddr(c.Host); err != nil {
			c.SNI = c.Host
		}
	}
	if len(c.ALPN) == 0 {
		c.ALPN = stringList{"h3"}
	}
	if c.Congestion == "" {
		c.Congestion = c.CongestionController
	}
	switch strings.ToLower(strings.TrimSpace(c.Congestion)) {
	case "", "cubic":
		c.Congestion = "cubic"
	case "bbr":
		c.Congestion = "bbr"
	case "new_reno", "new-reno", "reno":
		c.Congestion = "new_reno"
	default:
		return fmt.Errorf("unknown congestion controller %q (want cubic|bbr|new_reno)", c.Congestion)
	}
	switch strings.ToLower(strings.TrimSpace(c.UDPRelayMode)) {
	case "", "native":
		c.UDPRelayMode = "native"
	case "quic":
		c.UDPRelayMode = "quic"
	default:
		return fmt.Errorf("unknown udpRelayMode %q (want native|quic)", c.UDPRelayMode)
	}
	if c.ResolvedIP != "" {
		if _, err := netip.ParseAddr(c.ResolvedIP); err != nil {
			return fmt.Errorf("invalid resolvedIP %q", c.ResolvedIP)
		}
	}
	if c.HeartbeatSeconds <= 0 {
		c.HeartbeatSeconds = 10
	}
	if c.DialTimeoutSec <= 0 {
		c.DialTimeoutSec = 15
	}
	return nil
}

func parseUUID(s string) ([16]byte, error) {
	var out [16]byte
	clean := strings.ReplaceAll(strings.TrimSpace(s), "-", "")
	b, err := hex.DecodeString(clean)
	if err != nil || len(b) != 16 {
		// Never echo the value: error strings reach Kotlin/UI/logs.
		return out, errors.New("invalid uuid (want 32 hex chars, dashes optional)")
	}
	copy(out[:], b)
	return out, nil
}

// Status is returned (as JSON) by hero_tuic_status().
type Status struct {
	Running    bool   `json:"running"`
	State      string `json:"state"` // stopped|listening|connected|error
	SocksAddr  string `json:"socksAddr,omitempty"`
	Server     string `json:"server,omitempty"`
	LastError  string `json:"lastError,omitempty"`
	StartedAt  string `json:"startedAt,omitempty"`
	ProtectOK  int64  `json:"protectCalls"`
	ProtectBad int64  `json:"protectFailures"`
	Version    string `json:"version"`
}

// Engine is one running TUIC client + local SOCKS5 server. Only one Engine
// is expected to run at a time (enforced by the C ABI layer).
type Engine struct {
	cfg     Config
	protect ProtectFunc

	ctx    context.Context
	cancel context.CancelFunc
	client *tuic.Client
	socks  net.Listener

	mu        sync.Mutex
	state     string
	lastError string
	startedAt time.Time
	protectOK int64
	protectNo int64
	conns     map[net.Conn]struct{}
	closed    bool
}

func (e *Engine) setError(err error) {
	if err == nil {
		return
	}
	e.mu.Lock()
	e.lastError = err.Error()
	e.mu.Unlock()
}

func (e *Engine) markConnected() {
	e.mu.Lock()
	if e.state == "listening" {
		e.state = "connected"
	}
	e.mu.Unlock()
}

// Start validates cfg, creates the TUIC client, binds the SOCKS5 listener
// and (unless Probe is false) establishes the QUIC connection.
func Start(cfg Config, protect ProtectFunc) (*Engine, error) {
	if err := cfg.normalize(); err != nil {
		return nil, err
	}
	uuid, _ := parseUUID(cfg.UUID)
	ctx, cancel := context.WithCancel(context.Background())
	e := &Engine{
		cfg: cfg, protect: protect, ctx: ctx, cancel: cancel,
		state: "listening", startedAt: time.Now(), conns: make(map[net.Conn]struct{}),
	}

	dialHost := cfg.Host
	if cfg.ResolvedIP != "" {
		dialHost = cfg.ResolvedIP
	}
	tlsCfg := &tlsConfig{verifyName: cfg.Host, cfg: &tls.Config{
		ServerName:         cfg.SNI, // empty when disableSNI (or IP host w/o sni)
		NextProtos:         []string(cfg.ALPN),
		InsecureSkipVerify: cfg.AllowInsecure, //nolint:gosec // explicit user option
		MinVersion:         tls.VersionTLS13,
	}}
	client, err := tuic.NewClient(tuic.ClientOptions{
		Context:           ctx,
		Dialer:            &protectDialer{engine: e},
		ServerAddress:     M.ParseSocksaddrHostPort(dialHost, uint16(cfg.Port)),
		TLSConfig:         tlsCfg,
		UUID:              uuid,
		Password:          cfg.Password,
		CongestionControl: cfg.Congestion,
		UDPStream:         cfg.UDPRelayMode == "quic",
		ZeroRTTHandshake:  cfg.ZeroRTT,
		Heartbeat:         time.Duration(cfg.HeartbeatSeconds) * time.Second,
	})
	if err != nil {
		cancel()
		return nil, err
	}
	e.client = client

	ln, err := net.Listen("tcp", net.JoinHostPort(cfg.SocksHost, fmt.Sprint(cfg.SocksPort)))
	if err != nil {
		cancel()
		return nil, fmt.Errorf("socks listen: %w", err)
	}
	e.socks = ln
	go e.serveSocks()

	probe := cfg.Probe == nil || *cfg.Probe
	if probe {
		pctx, pcancel := context.WithTimeout(ctx, time.Duration(cfg.DialTimeoutSec)*time.Second)
		pc, err := client.ListenPacket(pctx)
		pcancel()
		if err != nil {
			e.Stop()
			return nil, fmt.Errorf("tuic connect: %w", err)
		}
		_ = pc.Close()
		e.markConnected()
	}
	return e, nil
}

// Stop shuts down the SOCKS listener, tracked connections and TUIC client.
func (e *Engine) Stop() {
	e.mu.Lock()
	if e.closed {
		e.mu.Unlock()
		return
	}
	e.closed = true
	e.state = "stopped"
	conns := make([]net.Conn, 0, len(e.conns))
	for c := range e.conns {
		conns = append(conns, c)
	}
	e.mu.Unlock()

	if e.socks != nil {
		_ = e.socks.Close()
	}
	for _, c := range conns {
		_ = c.Close()
	}
	if e.client != nil {
		_ = e.client.CloseWithError(errors.New("stopped"))
	}
	e.cancel()
}

func (e *Engine) Status() Status {
	e.mu.Lock()
	defer e.mu.Unlock()
	st := Status{
		Running:    !e.closed,
		State:      e.state,
		LastError:  e.lastError,
		ProtectOK:  e.protectOK,
		ProtectBad: e.protectNo,
		Version:    Version,
	}
	if e.socks != nil {
		st.SocksAddr = e.socks.Addr().String()
	}
	st.Server = net.JoinHostPort(e.cfg.Host, fmt.Sprint(e.cfg.Port))
	if !e.startedAt.IsZero() {
		st.StartedAt = e.startedAt.UTC().Format(time.RFC3339)
	}
	return st
}

func (e *Engine) track(c net.Conn) {
	e.mu.Lock()
	e.conns[c] = struct{}{}
	e.mu.Unlock()
}

func (e *Engine) untrack(c net.Conn) {
	e.mu.Lock()
	delete(e.conns, c)
	e.mu.Unlock()
}

// protectDialer is the sing N.Dialer used by the TUIC client. Its Control
// hook runs after socket creation and before connect(), which is exactly
// where VpnService.protect(fd) must be called.
type protectDialer struct{ engine *Engine }

func (d *protectDialer) control(network, address string, c syscall.RawConn) error {
	if d.engine.protect == nil {
		return nil
	}
	var ok bool
	err := c.Control(func(fd uintptr) {
		ok = d.engine.protect(int(fd))
	})
	if err != nil {
		return err
	}
	d.engine.mu.Lock()
	if ok {
		d.engine.protectOK++
	} else {
		d.engine.protectNo++
	}
	d.engine.mu.Unlock()
	if !ok {
		return errors.New("protect(fd) returned false")
	}
	return nil
}

func (d *protectDialer) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	dialer := net.Dialer{Control: d.control}
	return dialer.DialContext(ctx, network, destination.String())
}

func (d *protectDialer) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	lc := net.ListenConfig{Control: d.control}
	return lc.ListenPacket(ctx, "udp", "")
}

var _ N.Dialer = (*protectDialer)(nil)

// tlsConfig adapts a stdlib *tls.Config to sing's aTLS.Config interface,
// avoiding a dependency on sing-box's TLS stack.
type tlsConfig struct {
	cfg *tls.Config
	// verifyName is the host the certificate is checked against when no
	// SNI is sent (disableSNI, or IP host without explicit sni).
	verifyName string
}

func (t *tlsConfig) ServerName() string       { return t.cfg.ServerName }
func (t *tlsConfig) SetServerName(s string)   { t.cfg.ServerName = s }
func (t *tlsConfig) NextProtos() []string     { return t.cfg.NextProtos }
func (t *tlsConfig) SetNextProtos(p []string) { t.cfg.NextProtos = p }
func (t *tlsConfig) HandshakeTimeout() time.Duration {
	return 15 * time.Second
}
func (t *tlsConfig) SetHandshakeTimeout(time.Duration) {}
func (t *tlsConfig) STDConfig() (*tls.Config, error) {
	cfg := t.cfg.Clone()
	if cfg.ServerName == "" && !cfg.InsecureSkipVerify {
		// Go refuses an empty ServerName with verification on. Send no SNI,
		// but still verify the chain manually against the configured host
		// (DNS name or IP SAN). This is the disableSNI path; it does NOT
		// silently downgrade to allowInsecure.
		verifyName := t.verifyName
		roots := cfg.RootCAs
		cfg.InsecureSkipVerify = true //nolint:gosec // replaced by VerifyPeerCertificate below
		cfg.VerifyPeerCertificate = func(rawCerts [][]byte, _ [][]*x509.Certificate) error {
			if len(rawCerts) == 0 {
				return errors.New("tuic tls: server presented no certificate")
			}
			leaf, err := x509.ParseCertificate(rawCerts[0])
			if err != nil {
				return err
			}
			intermediates := x509.NewCertPool()
			for _, raw := range rawCerts[1:] {
				if cert, err := x509.ParseCertificate(raw); err == nil {
					intermediates.AddCert(cert)
				}
			}
			_, err = leaf.Verify(x509.VerifyOptions{
				DNSName:       verifyName,
				Roots:         roots,
				Intermediates: intermediates,
				KeyUsages:     []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
			})
			return err
		}
	}
	return cfg, nil
}
func (t *tlsConfig) Clone() aTLS.Config {
	return &tlsConfig{cfg: t.cfg.Clone(), verifyName: t.verifyName}
}
func (t *tlsConfig) Client(conn net.Conn) (aTLS.Conn, error) {
	return &tlsConn{Conn: tls.Client(conn, t.cfg)}, nil
}

type tlsConn struct{ *tls.Conn }

func (c *tlsConn) NetConn() net.Conn { return c.Conn.NetConn() }

var _ aTLS.Config = (*tlsConfig)(nil)
