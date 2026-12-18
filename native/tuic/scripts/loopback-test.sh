#!/usr/bin/env bash
# Loopback interop test: TUIC server + our client (cmd/tuic-client) on Linux.
# Default server: cmd/tuic-test-server (sing-quic tuic.Service, the code
# sing-box embeds) with a connected-socket wrapper, because this VM blocks
# unconnected UDP sendto (EPERM) which a stock QUIC server needs to reply.
# Set USE_SING_BOX=1 to use the official sing-box binary in testdata/bin
# instead (works on a normal machine; digest in REPORT.md).
#   1. TCP: curl --socks5-hostname to a local HTTP server (domain dest)
#   2. UDP: SOCKS5 UDP ASSOCIATE echo round-trip
#   3. Same TCP test again with disableSNI=true
# Everything runs on 127.0.0.1 with throwaway credentials/cert in $WORK.
set -u
cd "$(dirname "$0")/.."
GO_BIN="${GO_BIN:-go}"
SING_BOX="${SING_BOX:-testdata/bin/sing-box-1.14.9-linux-amd64/sing-box}"
WORK="$(mktemp -d /tmp/hero-tuic-loopback.XXXXXX)"
UUID="00112233-4455-6677-8899-aabbccddeeff"
PASSWORD="loopback-test-password"
TUIC_PORT=18443 HTTP_PORT=18080 UDP_PORT=15353 SOCKS_PORT=11080
PIDS=()
cleanup() { kill "${PIDS[@]}" 2>/dev/null; }
trap cleanup EXIT
echo "workdir: $WORK"

openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes \
  -keyout "$WORK/key.pem" -out "$WORK/cert.pem" -days 1 \
  -subj "/CN=localhost" -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" \
  >/dev/null 2>&1 || { echo "FAIL openssl"; exit 1; }

cat > "$WORK/server.json" <<EOF
{"log":{"level":"info"},
 "inbounds":[{"type":"tuic","tag":"tuic-in","listen":"127.0.0.1",
   "listen_port":$TUIC_PORT,
   "users":[{"uuid":"$UUID","password":"$PASSWORD"}],
   "congestion_control":"cubic",
   "tls":{"enabled":true,"alpn":["h3"],
          "certificate_path":"$WORK/cert.pem","key_path":"$WORK/key.pem"}}],
 "outbounds":[{"type":"direct","tag":"direct"}],
 "route":{"final":"direct"}}
EOF

client_config() { # $1 = disableSNI true/false, $2 = outfile
  cat > "$2" <<EOF
{"host":"127.0.0.1","port":$TUIC_PORT,"uuid":"$UUID","password":"$PASSWORD",
 "sni":"localhost","disableSNI":$1,"alpn":["h3"],"allowInsecure":true,
 "congestion":"cubic","udpRelayMode":"native","socksPort":$SOCKS_PORT,
 "resolvedIP":"127.0.0.1","probe":true}
EOF
}

# Local HTTP target + UDP echo target
mkdir -p "$WORK/www"; echo "HERO-TUIC-LOOPBACK-OK" > "$WORK/www/index.html"
python3 -m http.server $HTTP_PORT --bind 127.0.0.1 --directory "$WORK/www" \
  >"$WORK/http.log" 2>&1 & PIDS+=($!)
python3 - "$UDP_PORT" >"$WORK/udp-echo.log" 2>&1 <<'PY' & PIDS+=($!)
import socket, sys
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.bind(("127.0.0.1", int(sys.argv[1])))
while True:
    data, addr = s.recvfrom(65535)
    s.connect(addr)  # connected send: VM blocks unconnected UDP sendto
    s.send(b"echo:" + data)
PY

if [ "${USE_SING_BOX:-0}" = "1" ]; then
  "$SING_BOX" check -c "$WORK/server.json" || { echo "FAIL sing-box check"; exit 1; }
  "$SING_BOX" run -c "$WORK/server.json" >"$WORK/sing-box.log" 2>&1 & PIDS+=($!)
else
  "$GO_BIN" build -o "$WORK/tuic-test-server" ./cmd/tuic-test-server || { echo "FAIL server build"; exit 1; }
  "$WORK/tuic-test-server" -listen 127.0.0.1:$TUIC_PORT -uuid "$UUID" -password "$PASSWORD" \
    >"$WORK/sing-box.log" 2>&1 & PIDS+=($!)
fi
"$GO_BIN" build -o "$WORK/tuic-client" ./cmd/tuic-client || { echo "FAIL client build"; exit 1; }
sleep 1

run_client() { # $1 = config
  "$WORK/tuic-client" -config "$1" >"$WORK/client.log" 2>&1 &
  CLIENT_PID=$!; PIDS+=($CLIENT_PID)
  for _ in $(seq 1 150); do
    grep -q "^READY" "$WORK/client.log" 2>/dev/null && return 0
    kill -0 $CLIENT_PID 2>/dev/null || return 1
    sleep 0.2
  done
  return 1
}

FAIL=0
client_config false "$WORK/client.json"
if run_client "$WORK/client.json"; then
  echo "client: $(cat "$WORK/client.log")"
  BODY="$(curl -s --max-time 10 --socks5-hostname 127.0.0.1:$SOCKS_PORT http://localhost:$HTTP_PORT/)"
  echo "TCP curl via SOCKS: $BODY"
  [ "$BODY" = "HERO-TUIC-LOOPBACK-OK" ] || FAIL=1

  python3 - "$SOCKS_PORT" "$UDP_PORT" <<'PY' || FAIL=1
import socket, struct, sys
socks_port, udp_port = int(sys.argv[1]), int(sys.argv[2])
tcp = socket.create_connection(("127.0.0.1", socks_port), timeout=10)
tcp.sendall(b"\x05\x01\x00"); assert tcp.recv(2) == b"\x05\x00"
tcp.sendall(b"\x05\x03\x00\x01\x00\x00\x00\x00\x00\x00")  # UDP ASSOCIATE
resp = b""
while len(resp) < 10: resp += tcp.recv(10 - len(resp))
assert resp[1] == 0, resp
bind_port = struct.unpack("!H", resp[8:10])[0]
udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); udp.settimeout(10)
payload = b"hero-tuic-udp"
packet = b"\x00\x00\x00\x01\x7f\x00\x00\x01" + struct.pack("!H", udp_port) + payload
udp.connect(("127.0.0.1", bind_port))  # connected send (VM sendto block)
udp.send(packet)
data = udp.recv(65535)
assert data[3] == 1 and data[10:] == b"echo:" + payload, data
print("UDP echo via SOCKS ASSOCIATE: OK", data[10:])
PY
  kill $CLIENT_PID 2>/dev/null; wait $CLIENT_PID 2>/dev/null
else
  echo "FAIL client start:"; cat "$WORK/client.log"; FAIL=1
  kill $CLIENT_PID 2>/dev/null
fi

# disableSNI path (no SNI on the wire; allowInsecure because cert is self-signed)
client_config true "$WORK/client-nosni.json"
if run_client "$WORK/client-nosni.json"; then
  BODY="$(curl -s --max-time 10 --socks5-hostname 127.0.0.1:$SOCKS_PORT http://localhost:$HTTP_PORT/)"
  echo "TCP curl via SOCKS (disableSNI): $BODY"
  [ "$BODY" = "HERO-TUIC-LOOPBACK-OK" ] || FAIL=1
  kill $CLIENT_PID 2>/dev/null; wait $CLIENT_PID 2>/dev/null
else
  echo "FAIL client start (disableSNI):"; cat "$WORK/client.log"; FAIL=1
fi

echo "--- server log (tail) ---"; tail -5 "$WORK/sing-box.log"
[ $FAIL -eq 0 ] && echo "LOOPBACK: ALL OK" || echo "LOOPBACK: FAILED"
exit $FAIL
