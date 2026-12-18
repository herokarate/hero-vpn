# Hero VPN — TUIC Core (libherotuic.so)

TUIC v5 client for Hero VPN, exposed to the app as a local SOCKS5 server
(TCP CONNECT + UDP ASSOCIATE) that hev-socks5-tunnel can consume exactly
like the Xray core's SOCKS inbound. Plain cgo `c-shared` library with a
small C ABI + hand-written JNI glue. **No gomobile / go.Seq**, so it
coexists with libXray in the same process.

Status: built for 4 ABIs, unit tests pass, Linux loopback against a
sing-quic TUIC server passes (TCP + UDP + disableSNI). **Not yet tested
on a real phone or against a public TUIC server.**

## Layout

```
core/                 Go engine: TUIC client + SOCKS5 (core.go, socks.go,
                      connect_unix.go, core_test.go)
cabi/                 package main: C ABI exports (main.go) + JNI glue (jni.c)
include/herotuic.h    C ABI header
jni/TuicNative.kt     Kotlin binding, copy into the app as-is
cmd/tuic-client/      desktop client for loopback tests
cmd/tuic-test-server/ sing-quic TUIC server for loopback tests (Linux)
scripts/build-android.sh, scripts/loopback-test.sh
libs/<abi>/libherotuic.so
go.mod / go.sum       pinned dependencies
```

## Dependency choice, versions, license

- **github.com/sagernet/sing-quic v0.7.1**
  (commit `8601a428f4db7fc011b3656080bf4c428ca62417`) — the TUIC v5
  implementation maintained by the sing-box author; client + server,
  congestion cubic/bbr/new_reno, UDP native (QUIC datagrams) or quic
  (streams), 0-RTT, heartbeat. Chosen over `eaimty/tuic` (Rust, would
  need a Rust toolchain + different FFI) and over embedding sing-box
  itself (huge, and its libbox is gomobile-based → go.Seq clash with
  libXray).
- **github.com/sagernet/sing v0.9.0-beta.4**
  (commit `3f8f790b7a2968307bbf900544fc8030791c715e`) — required by
  sing-quic v0.7.1; only metadata/network/tls interfaces are used.
- Indirect, pinned in go.mod/go.sum: sagernet/quic-go
  v0.61.0-sing-box-mod.6, metacubex/utls v1.8.7, golang.org/x/{crypto
  v0.54.0, net v0.56.0, sys v0.47.0, text v0.40.0, exp, sync}, etc.
  `go 1.25.0` directive; built with Go 1.27.5.
- **License: GPL-3.0-or-later.** The LICENSE files shipped in sing-quic
  and sing contain only the GPL-3.0-or-later header. The extra
  "no derivative work may use the name or imply association" condition
  exists in **sing-box's** LICENSE; sing-box code is not linked here
  (only used as a test server binary), but we comply anyway: the
  library/product is named Hero TUIC, never sing-box. Hero VPN is
  GPL-3.0, so linking is compatible; keep this source + go.mod pins in
  the public repo for corresponding-source compliance.

## Downloads & fingerprints

| Artifact | Source | Fingerprint |
|---|---|---|
| android-ndk-r27c-linux.zip (606,248,576 B) | dl.google.com/android/repository | SHA1 `090e8083a715fdb1a3e402d0763c388abb03fb4e` (= official android/ndk r27c release table); SHA256 `59c2f6dc96743b5daf5d1626684640b20a6bd2b1d85b13156b90333741bad5cc` |
| sing-box-1.14.9-linux-amd64.tar.gz (32,066,841 B) | github.com/SagerNet/sing-box release v1.14.9 | SHA256 `24cadd90f6907ea0c5786a7dd61a3bfc1aa6b6fd0c4455fcf8737b57f6018f33` (= GitHub asset digest); binary revision `45705f2fd5aaece9b64ee55802b5ec04e658c6a0` |

NDK unpacked at `~/workspace/android-build/android-ndk-r27c`
(Pkg.Revision 27.2.12479018). sing-box test binary kept in
`testdata/bin/` (test-only, never shipped).

## Interface

### Kotlin (`jni/TuicNative.kt`, package `com.auravpn.app.tuic`)

```kotlin
object TuicNative {
    fun interface ProtectCallback { fun protect(fd: Int): Boolean }
    external fun start(configJson: String, protect: ProtectCallback): String?
    external fun stop()
    external fun statusJson(): String
    external fun version(): String
}
```

- `start` returns **null on success**, otherwise a secret-free error
  message (UUID/password are scrubbed from upstream errors; core errors
  never echo them). Starting again restarts (previous engine stopped
  first, its callback released safely).
- `protect(fd)` is called on native threads **before connect()** for
  every outbound UDP socket — wrap `VpnService.protect(fd)`. Returning
  false aborts that connection. Must be thread-safe, must not call back
  into `TuicNative`. The JNI layer attaches threads, clears exceptions
  (exception ⇒ false), and reference-counts the global ref so
  stop/restart cannot race an in-flight protect call.
- `statusJson()` example:
  `{"running":true,"state":"connected","socksAddr":"127.0.0.1:11080","server":"127.0.0.1:18443","protectCalls":1,"protectFailures":0,"version":"0.1.0"}`
  (`state`: stopped|listening|connected|error; `lastError` when set.)
- Verified: TuicNative.kt compiles with kotlinc 1.9.23; javap
  signatures match the JNI symbols exported by every .so
  (`Java_com_auravpn_app_tuic_TuicNative_{start,stop,statusJson,version}`,
  `JNI_OnLoad`).

### C ABI (`include/herotuic.h`)

```c
typedef int (*hero_tuic_protect_fn)(int fd, void *ctx);
char *hero_tuic_start(const char *config_json, hero_tuic_protect_fn protect, void *protect_ctx);
void  hero_tuic_stop(void);
char *hero_tuic_status(void);          /* malloc'ed JSON */
const char *hero_tuic_version(void);   /* static, do not free */
void  hero_tuic_free(char *p);         /* frees start/status strings */
```

`hero_tuic_start` returns NULL on success, else a malloc'ed error.
Thread-safe; single engine at a time (start = restart).

### Config JSON

| Field | Type | Notes |
|---|---|---|
| `host` | string, required | server hostname or IP |
| `port` | int, required | server UDP port |
| `uuid` | string, required | dashes optional |
| `password` | string, required | |
| `sni` | string | default: host (empty if host is an IP) |
| `disableSNI` | bool | **true ⇒ ServerName stays truly empty** (no SNI on the wire, overrides `sni`/host default). Certificate is still verified manually against `host` unless `allowInsecure` — no silent downgrade. |
| `alpn` | string or [string] | default `["h3"]`; `"h3"` or `"h3,spdy/3.1"` accepted |
| `allowInsecure` | bool | skip certificate verification |
| `congestion` | string | `cubic` (default) \| `bbr` \| `new_reno` (`congestionController` alias accepted) |
| `udpRelayMode` | string | `native` (default, QUIC datagrams) \| `quic` (UDP over streams) |
| `socksHost` | string | default `127.0.0.1` — keep loopback |
| `socksPort` | int, required | local SOCKS5 port for hev |
| `resolvedIP` | string | dial this IP instead of resolving `host` in Go (see Limitations) |
| `probe` | bool, default true | establish QUIC during start so handshake failures surface immediately |
| `zeroRTT` | bool | |
| `heartbeatSeconds` | int | default 10 |
| `dialTimeoutSeconds` | int | default 15 |

## Android build

- **API level 24** for all ABIs (= app minSdk; TUIC mode is not bound
  by the hev 29+ restriction, so no need to raise it). 64-bit ABIs are
  linked with `-Wl,-z,max-page-size=16384` (LOAD alignment 0x4000,
  verified with llvm-readelf) for 16 KB-page Android 15+ devices.
- `CGO_ENABLED=1 GOOS=android`, NDK r27c clang wrappers
  (`aarch64-linux-android24-clang`, `armv7a-linux-androideabi24-clang`
  with GOARM=7, `x86_64-linux-android24-clang`,
  `i686-linux-android24-clang`), `-buildmode=c-shared -trimpath
  -ldflags "-s -w -buildid="`, then `llvm-strip --strip-all`.
- DT_NEEDED: only `liblog.so`, `libdl.so`, `libc.so`.

| ABI | Size (bytes) | Size |
|---|---|---|
| arm64-v8a | 9,712,752 | 9.26 MiB |
| armeabi-v7a | 9,820,040 | 9.37 MiB |
| x86 | 9,845,068 | 9.39 MiB |
| x86_64 | 10,512,080 | 10.02 MiB |

SHA256: arm64 `2512cc01…ab5`, armeabi-v7a `4a53ff90…c30`,
x86 `81760026…e8f`, x86_64 `c09275fb…ec9` (full hashes reproducible
via `sha256sum libs/*/libherotuic.so`; Go builds are not guaranteed
bit-reproducible across toolchains).

Integration (app side, not done here): copy `libs/<abi>/libherotuic.so`
to `jniLibs/<abi>/`, copy `jni/TuicNative.kt` into
`com.auravpn.app.tuic`, resolve the server host in Kotlin, pass
`resolvedIP`, feed `socksPort` to hev like Xray mode.

## Rebuild

```bash
export PATH=$HOME/workspace/android-build/go-1.27.5/bin:$PATH
export GOCACHE=$HOME/workspace/android-build/gocache
export GOPATH=$HOME/workspace/android-build/gopath
cd ~/workspace/android-build/tuic-core
go build ./... && go vet ./... && go test ./...     # Linux
ANDROID_NDK_HOME=$HOME/workspace/android-build/android-ndk-r27c \
  ./scripts/build-android.sh                        # 4 ABIs -> libs/
./scripts/loopback-test.sh                          # interop test
```

## Loopback test (2026-12-12, this VM)

`scripts/loopback-test.sh` — **ALL OK**:

1. Client start with probe: `state:"connected"`.
2. TCP: `curl --socks5-hostname 127.0.0.1:11080 http://localhost:18080/`
   → `HERO-TUIC-LOOPBACK-OK` (domain destination, resolved server-side).
3. UDP: SOCKS5 UDP ASSOCIATE echo round-trip → `echo:hero-tuic-udp`.
4. TCP again with `disableSNI:true` → OK (self-signed cert +
   `allowInsecure:true`; the manual-verify path is unit-tested).

Server used: `cmd/tuic-test-server`, i.e. sing-quic's own
`tuic.Service` (the code sing-box embeds) with a direct handler.
The official sing-box 1.14.9 binary was downloaded and digest-verified
and its config validated (`sing-box check`), but it cannot complete a
handshake **in this VM**: the VM firewall rejects UDP
sendto/sendmsg with an explicit destination (EPERM; verified with
Python), and a stock QUIC server replies via WriteTo on an unconnected
socket. Connected UDP sockets work, so the test server wraps its
listen socket into per-peer connected sockets, and our SOCKS UDP relay
likewise connect()s to its first client before replying (harmless /
slightly stricter on Android). `USE_SING_BOX=1 ./scripts/loopback-test.sh`
runs the same test against the sing-box binary on a normal machine —
**that variant is untested here** and should be run once outside the VM
or, better, superseded by a real-device test against a public server.

## Limitations

- **TUIC has no auth acknowledgement.** `probe:true` proves the QUIC/TLS
  handshake and that the server accepted the connection, but a wrong
  UUID/password may only surface as a closed connection on first
  traffic. The app should treat first-traffic failure as possible auth
  failure and show `statusJson().lastError`.
- **`resolvedIP` strongly recommended on Android.** Without it, Go
  resolves `host` itself; that DNS socket is not protect()ed and can
  loop into the TUN. Resolve in Kotlin (Android DNS, before/without
  VPN) and pass the IP; SNI/cert verification still use `sni`/`host`.
  Only one IP (no happy-eyeballs / fallback list) — re-resolve on
  reconnect. Destination domains from SOCKS are resolved server-side.
- Single engine instance; `start` restarts. SOCKS5 is no-auth —
  loopback only, never bind it externally (`socksHost` exists for
  tests). UDP ASSOCIATE serves one client address (first sender) and
  drops fragmented SOCKS UDP datagrams (FRAG≠0), as hev doesn't use them.
- UDP `native` mode is bounded by QUIC datagram size (~1200 B MTU
  inside sing-quic, with its own fragmentation/defrag for larger
  packets); `quic` mode trades latency for stream reliability.
- Certificate verification uses Go's x509 with system roots; with
  `disableSNI` (or IP host without `sni`) verification is manual
  against `host` (DNS name or IP SAN). Servers whose cert doesn't
  cover `host` need explicit `sni` or `allowInsecure`.
- No traffic counters / speed stats yet (status has protect counts
  only); no ECH/uTLS fingerprint options (sing-quic supports more via
  QUICOptions/TLS config if needed later).
- ~9.3–10 MiB per ABI added to the APK (universal APK grows by
  ~39 MiB across 4 ABIs; arm64-only by 9.26 MiB). Consider shipping
  TUIC only in arm64-v8a + x86_64 splits if size matters.
- Not tested: real phone, real/public TUIC server, IPv6 server,
  network switching, protect() against a live VpnService, long-lived
  connection/heartbeat, bbr/new_reno, udpRelayMode=quic, zeroRTT.
