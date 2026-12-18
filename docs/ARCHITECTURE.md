# Hero VPN — Architecture

Android app (Kotlin + Jetpack Compose, Material 3), package
`com.auravpn.app`, minSdk 24, target/compile SDK 35. TLS/SSH and Xray
modes require Android 10+.

## Modes

One tunnel mode is active at a time, all owned by the VPN service so
reconnect, network switching and the drop watcher survive the UI:

- **TLS/SSH**: `VpnService` TUN → hev-socks5-tunnel (tun2socks) → local
  SOCKS5 bridge with per-session credentials → SSH over a socket the
  app creates (optional payload, optional TLS wrap with SNI and TOFU
  certificate pinning) → stunnel:443 → OpenSSH. UDP via badvpn-udpgw
  inside the SSH channel (server-side, localhost only).
- **Xray**: TUN → tun2socks → local SOCKS inbound → libXray core
  (VMess/VLESS/Trojan/Shadowsocks/Hysteria2).
- **TUIC**: TUN → tun2socks → local SOCKS → own cgo/JNI wrapper around
  sing-quic (`native/tuic/`).
- **OpenVPN**: separate `libheroopenvpn.so` PIE binary driven through
  its management interface (`native/openvpn/`); "connected" requires
  real routes, and an absent address family is blocked, not leaked.
- **DNS only**: not a VPN; a local tunnel that forwards only DNS
  queries to the chosen resolver.

## Data and security

- Profiles, subscriptions and secrets are stored encrypted with
  Android Keystore keys; corrupt stores refuse to be overwritten.
- Every local SOCKS port requires per-session random credentials so
  other apps cannot use the tunnel or bypass split tunneling.
- The LAN computer-sharing proxy is manually enabled, uses per-session
  credentials, stops immediately when the tunnel drops (optionally
  resuming with the same credentials when it returns), and refuses
  private-address targets.
- Logs are unified and sanitized before display, copy or share;
  credentials, links and keys never reach the log.
- No account, analytics or tracking. Free-server lists are public
  third-party lists fetched only when the user opens that section.

## Native components

Pinned versions, SHA-256 fingerprints and licenses: [NATIVE.md](NATIVE.md)
and [../NOTICES](../NOTICES). In-app updates: [UPDATES.md](UPDATES.md).
