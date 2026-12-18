#!/usr/bin/env bash
# setup-hero-server.sh — تجهيز سيرفر Hero VPN الموحّد على Ubuntu (ARM64/x86_64):
#   SSH/STunnel (443) + VLESS/REALITY عبر Xray (8443) + WireGuard (51820/udp)
#
# الاستخدام (كـ root على VPS نظيف):
#   sudo bash setup-hero-server.sh [--rotate]
#
# متغيرات بيئة اختيارية:
#   HERO_USER            اسم مستخدم النفق            (الافتراضي: hero)
#   HERO_PUBLIC_HOST     اسم/عنوان السيرفر العام     (الافتراضي: اكتشاف تلقائي)
#   HERO_SNI             قيمة SNI في البروفايل       (الافتراضي: HERO_PUBLIC_HOST)
#   HERO_TLS_PORT        منفذ غلاف TLS               (الافتراضي: 443)
#   HERO_SSH_PORT        منفذ OpenSSH                (الافتراضي: 22)
#   HERO_UDPGW_PORT      منفذ badvpn-udpgw المحلي    (الافتراضي: 7300)
#   HERO_XRAY_PORT       منفذ VLESS/REALITY          (الافتراضي: 8443؛ 443 محجوز لـ stunnel)
#   HERO_REALITY_SNI     اسم التمويه لـ REALITY      (الافتراضي: dl.google.com)
#   HERO_WG_PORT         منفذ WireGuard UDP          (الافتراضي: 51820)
#   HERO_ADMIN_SSH_PORT  منفذ SSH إداري إضافي يُفتح في الجدار الناري إن وُجد
#
# توافق خلفي: متغيرات AURA_* القديمة ما زالت مقبولة كـ fallback عند غياب
# متغير HERO_* المقابل لها.
#
# السكربت idempotent: إعادة تشغيله تعيد استخدام بيانات الاعتماد والشهادات
# والمفاتيح نفسها. --rotate يدوّر كل بيانات الاعتماد (SSH وXray وWireGuard)
# فيُلغي ملفات العميل القديمة. لا أسرار ثابتة في هذا الملف؛ كل الأسرار
# تولَّد على السيرفر وتحفظ في /root/.hero-server بصلاحيات 600، ولا تُطبع
# في المخرجات أبداً — تُطبع أسماء ملفات العميل فقط.

set -euo pipefail

# توافق خلفي: قبول متغيرات AURA_* القديمة كـ fallback (HERO_* لها الأولوية)
HERO_USER="${HERO_USER:-${AURA_USER:-}}"
HERO_PUBLIC_HOST="${HERO_PUBLIC_HOST:-${AURA_PUBLIC_HOST:-}}"
HERO_SNI="${HERO_SNI:-${AURA_SNI:-}}"
HERO_TLS_PORT="${HERO_TLS_PORT:-${AURA_TLS_PORT:-}}"
HERO_SSH_PORT="${HERO_SSH_PORT:-${AURA_SSH_PORT:-}}"
HERO_UDPGW_PORT="${HERO_UDPGW_PORT:-${AURA_UDPGW_PORT:-}}"
HERO_ADMIN_SSH_PORT="${HERO_ADMIN_SSH_PORT:-${AURA_ADMIN_SSH_PORT:-}}"

HERO_USER="${HERO_USER:-hero}"
HERO_TLS_PORT="${HERO_TLS_PORT:-443}"
HERO_SSH_PORT="${HERO_SSH_PORT:-22}"
HERO_UDPGW_PORT="${HERO_UDPGW_PORT:-7300}"
HERO_XRAY_PORT="${HERO_XRAY_PORT:-8443}"
HERO_REALITY_SNI="${HERO_REALITY_SNI:-dl.google.com}"
HERO_WG_PORT="${HERO_WG_PORT:-51820}"
STATE_DIR="/root/.hero-server"
PROFILE_FILE="/root/hero-profile.json"
VLESS_FILE="/root/hero-vless.txt"
WG_CLIENT_FILE="/root/hero-wireguard.conf"
ROTATE=0

log() { printf '[hero] %s\n' "$*"; }
die() { printf '[hero] خطأ: %s\n' "$*" >&2; exit 1; }

for arg in "$@"; do
  case "$arg" in
    --rotate) ROTATE=1 ;;
    *) die "وسيط غير معروف: $arg (المتاح: --rotate)" ;;
  esac
done

# --- تحققات أولية -----------------------------------------------------------
[ "$(id -u)" -eq 0 ] || die "يجب التشغيل كـ root (sudo bash $0)"
[ -r /etc/os-release ] || die "لا يوجد /etc/os-release"
# shellcheck disable=SC1091
. /etc/os-release
[ "${ID:-}" = "ubuntu" ] || die "هذا السكربت لأوبونتو فقط (وُجد: ${ID:-غير معروف})"
case "$HERO_USER" in
  *[!a-z0-9_-]*|"") die "HERO_USER غير صالح: $HERO_USER" ;;
esac
for p in "$HERO_TLS_PORT" "$HERO_SSH_PORT" "$HERO_UDPGW_PORT" "$HERO_XRAY_PORT" "$HERO_WG_PORT"; do
  case "$p" in *[!0-9]*|"") die "منفذ غير صالح: $p" ;; esac
  if [ "$p" -lt 1 ] || [ "$p" -gt 65535 ]; then die "منفذ خارج النطاق: $p"; fi
done
# المنافذ العامة يجب أن تكون مختلفة (443 لـ stunnel و8443 لـ Xray افتراضياً)
if [ "$HERO_XRAY_PORT" = "$HERO_TLS_PORT" ] || [ "$HERO_XRAY_PORT" = "$HERO_SSH_PORT" ] \
   || [ "$HERO_TLS_PORT" = "$HERO_SSH_PORT" ]; then
  die "منافذ SSH وTLS وXray يجب أن تكون مختلفة"
fi
case "$(uname -m)" in
  aarch64|x86_64) ;;
  *) die "معمارية غير مدعومة: $(uname -m) (المدعوم: aarch64 وx86_64)" ;;
esac

export DEBIAN_FRONTEND=noninteractive

# --- حزم أساسية -------------------------------------------------------------
log "تثبيت الحزم الأساسية…"
apt-get update -qq
apt-get install -y -qq openssh-server stunnel4 ufw openssl python3 ca-certificates curl \
  wireguard-tools iproute2 iptables unzip >/dev/null

mkdir -p "$STATE_DIR"
chmod 700 "$STATE_DIR"

# --- اكتشاف العنوان العام ---------------------------------------------------
PUBLIC_HOST="${HERO_PUBLIC_HOST:-}"
if [ -z "$PUBLIC_HOST" ]; then
  PUBLIC_HOST="$(curl -fsS --max-time 10 https://api.ipify.org 2>/dev/null || true)"
fi
if [ -z "$PUBLIC_HOST" ]; then
  PUBLIC_HOST="$(hostname -I 2>/dev/null | awk '{print $1}')"
fi
[ -n "$PUBLIC_HOST" ] || die "تعذر اكتشاف العنوان العام؛ مرّر HERO_PUBLIC_HOST"
SNI="${HERO_SNI:-$PUBLIC_HOST}"
log "العنوان العام: $PUBLIC_HOST"

# --- مستخدم النفق وبيانات الاعتماد -------------------------------------------
if ! id "$HERO_USER" >/dev/null 2>&1; then
  log "إنشاء مستخدم النفق $HERO_USER (بدون shell)…"
  useradd --create-home --shell /usr/sbin/nologin "$HERO_USER"
fi
# ضمان غياب الـ shell حتى لو وُجد المستخدم من قبل بإعداد مختلف
usermod --shell /usr/sbin/nologin "$HERO_USER"

PASS_FILE="$STATE_DIR/password"
CLIENT_KEY="$STATE_DIR/client_ed25519"
if [ "$ROTATE" -eq 1 ]; then
  log "تدوير كل بيانات الاعتماد (--rotate): SSH وXray وWireGuard…"
  rm -f "$PASS_FILE" "$CLIENT_KEY" "$CLIENT_KEY.pub" \
    "$STATE_DIR/xray-uuid" "$STATE_DIR/xray-private-key" \
    "$STATE_DIR/xray-public-key" "$STATE_DIR/xray-short-id" \
    "$STATE_DIR/wg-server.key" "$STATE_DIR/wg-client.key"
fi
if [ ! -s "$PASS_FILE" ]; then
  openssl rand -base64 36 | tr -d '\n/+=' | cut -c1-32 > "$PASS_FILE"
  chmod 600 "$PASS_FILE"
fi
HERO_PASSWORD="$(cat "$PASS_FILE")"
printf '%s:%s\n' "$HERO_USER" "$HERO_PASSWORD" | chpasswd

if [ ! -s "$CLIENT_KEY" ]; then
  ssh-keygen -q -t ed25519 -N '' -C "hero-client" -f "$CLIENT_KEY"
  chmod 600 "$CLIENT_KEY"
fi
SSH_DIR="$(getent passwd "$HERO_USER" | cut -d: -f6)/.ssh"
mkdir -p "$SSH_DIR"
chmod 700 "$SSH_DIR"
# authorized_keys: مفتاح العميل الحالي فقط (يستبدل أي مفاتيح سابقة لهذا المستخدم)
install -m 600 "$CLIENT_KEY.pub" "$SSH_DIR/authorized_keys"
chown -R "$HERO_USER:$HERO_USER" "$SSH_DIR"

# --- إعداد OpenSSH للمستخدم ---------------------------------------------------
SSHD_DROPIN="/etc/ssh/sshd_config.d/60-hero.conf"
mkdir -p /etc/ssh/sshd_config.d
TMP_CONF="$(mktemp)"
cat > "$TMP_CONF" <<EOF
# Hero VPN: مستخدم نفق فقط — تمرير TCP مسموح، لا shell ولا TTY ولا وكلاء
Match User $HERO_USER
    PasswordAuthentication yes
    PubkeyAuthentication yes
    AllowTcpForwarding yes
    PermitOpen *:*
    GatewayPorts no
    PermitTunnel no
    AllowAgentForwarding no
    X11Forwarding no
    PermitTTY no
    ForceCommand /usr/sbin/nologin
EOF
if ! cmp -s "$TMP_CONF" "$SSHD_DROPIN" 2>/dev/null; then
  install -m 644 "$TMP_CONF" "$SSHD_DROPIN"
  SSHD_CHANGED=1
else
  SSHD_CHANGED=0
fi
rm -f "$TMP_CONF"
# ملحوظة: منفذ SSH نفسه لا نغيّره هنا حتى لا نقطع وصول المدير الحالي؛
# HERO_SSH_PORT يصف المنفذ الفعلي الذي يستمع عليه sshd لاستخدامه في البروفايل.
sshd -t || die "إعداد sshd غير صالح؛ لم يُعاد تشغيل الخدمة"
systemctl enable ssh >/dev/null 2>&1 || systemctl enable sshd >/dev/null 2>&1 || true
if [ "$SSHD_CHANGED" -eq 1 ]; then
  systemctl restart ssh 2>/dev/null || systemctl restart sshd
fi

# --- غلاف TLS (stunnel) على 443 ----------------------------------------------
TLS_DIR="/etc/stunnel/hero"
mkdir -p "$TLS_DIR"
chmod 700 "$TLS_DIR"
if [ ! -s "$TLS_DIR/cert.pem" ] || [ ! -s "$TLS_DIR/key.pem" ]; then
  log "توليد شهادة TLS ذاتية التوقيع (EC P-256)…"
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 \
    -keyout "$TLS_DIR/key.pem" -out "$TLS_DIR/cert.pem" \
    -days 825 -nodes -subj "/CN=$SNI" \
    -addext "subjectAltName=DNS:$SNI" >/dev/null 2>&1
  chmod 600 "$TLS_DIR/key.pem"
  chmod 644 "$TLS_DIR/cert.pem"
fi
cat > /etc/stunnel/hero.conf <<EOF
; Hero VPN: غلاف TLS يمرر إلى OpenSSH المحلي
foreground = yes
pid =
debug = notice
output = /var/log/hero-stunnel.log
options = NO_SSLv2
options = NO_SSLv3
options = NO_TLSv1
options = NO_TLSv1_1
sslVersionMin = TLSv1.2
ciphersuites = TLS_AES_256_GCM_SHA384:TLS_CHACHA20_POLY1305_SHA256:TLS_AES_128_GCM_SHA256
TIMEOUTclose = 0

[hero-ssh]
accept = $HERO_TLS_PORT
connect = 127.0.0.1:$HERO_SSH_PORT
cert = $TLS_DIR/cert.pem
key = $TLS_DIR/key.pem
EOF
cat > /etc/systemd/system/hero-stunnel.service <<'EOF'
[Unit]
Description=Hero VPN TLS wrapper (stunnel to OpenSSH)
After=network.target ssh.service
Wants=network.target

[Service]
Type=simple
ExecStart=/usr/bin/stunnel /etc/stunnel/hero.conf
Restart=on-failure
RestartSec=3
ProtectSystem=full
ProtectHome=yes
PrivateTmp=yes
NoNewPrivileges=yes

[Install]
WantedBy=multi-user.target
EOF

# --- badvpn-udpgw (UDP فوق SSH) ----------------------------------------------
UDPGW_BIN="/usr/local/bin/badvpn-udpgw"
if [ ! -x "$UDPGW_BIN" ]; then
  log "بناء badvpn-udpgw من المصدر (إصدار مثبّت 1.999.130)…"
  apt-get install -y -qq git cmake build-essential >/dev/null
  BUILD_DIR="$(mktemp -d)"
  git clone -q --depth 1 --branch 1.999.130 https://github.com/ambrop72/badvpn.git "$BUILD_DIR/badvpn"
  cmake -S "$BUILD_DIR/badvpn" -B "$BUILD_DIR/build" \
    -DBUILD_NOTHING_BY_DEFAULT=1 -DBUILD_UDPGW=1 -DCMAKE_BUILD_TYPE=Release >/dev/null
  cmake --build "$BUILD_DIR/build" -j"$(nproc)" >/dev/null
  install -m 755 "$BUILD_DIR/build/udpgw/badvpn-udpgw" "$UDPGW_BIN"
  rm -rf "$BUILD_DIR"
fi
if ! id hero-udpgw >/dev/null 2>&1; then
  useradd --system --no-create-home --shell /usr/sbin/nologin hero-udpgw
fi
cat > /etc/systemd/system/hero-udpgw.service <<EOF
[Unit]
Description=Hero VPN UDP gateway (badvpn-udpgw, localhost only)
After=network.target

[Service]
Type=simple
User=hero-udpgw
ExecStart=$UDPGW_BIN --listen-addr 127.0.0.1:$HERO_UDPGW_PORT --max-clients 200 --max-connections-for-client 50
Restart=on-failure
RestartSec=3
ProtectSystem=full
ProtectHome=yes
PrivateTmp=yes
NoNewPrivileges=yes

[Install]
WantedBy=multi-user.target
EOF

# --- Xray-core: VLESS + REALITY على 8443 --------------------------------------
# إصدار مثبّت مطابق لنواة التطبيق (libXray)؛ البصمات من ملفات .dgst الرسمية
# لإصدار XTLS/Xray-core على GitHub. VMess غير مضاف على السيرفر عمداً:
# VLESS/REALITY يكفي ويغني، وإضافة VMess تعني منفذاً وإعداداً إضافيين بلا مكسب.
XRAY_VERSION="26.11.9"
case "$(uname -m)" in
  aarch64) XRAY_ASSET="Xray-linux-arm64-v8a.zip"
           XRAY_SHA256="64ed6858982a7f5eb85d88b811089063bd4f17561f4c8f44e0f1dc8e6f6430be" ;;
  x86_64)  XRAY_ASSET="Xray-linux-64.zip"
           XRAY_SHA256="b651f7e1d9966ee2c1b1ee1bf8b52c72771824d3065dce96bbc8bcc19ed95f82" ;;
esac
XRAY_BIN="/usr/local/bin/xray"
if [ ! -x "$XRAY_BIN" ] || ! "$XRAY_BIN" version 2>/dev/null | head -1 | grep -q "$XRAY_VERSION"; then
  log "تنزيل Xray-core $XRAY_VERSION والتحقق من بصمته…"
  XRAY_TMP="$(mktemp -d)"
  curl -fsSL --max-time 300 -o "$XRAY_TMP/xray.zip" \
    "https://github.com/XTLS/Xray-core/releases/download/v$XRAY_VERSION/$XRAY_ASSET"
  printf '%s  %s\n' "$XRAY_SHA256" "$XRAY_TMP/xray.zip" | sha256sum -c - >/dev/null \
    || die "بصمة Xray لا تطابق الإصدار الرسمي؛ أُوقف التثبيت"
  unzip -q -o "$XRAY_TMP/xray.zip" xray -d "$XRAY_TMP"
  install -m 755 "$XRAY_TMP/xray" "$XRAY_BIN"
  rm -rf "$XRAY_TMP"
fi

if ! id hero-xray >/dev/null 2>&1; then
  useradd --system --no-create-home --shell /usr/sbin/nologin hero-xray
fi
# بيانات اعتماد Xray: تولَّد مرة واحدة وتُعاد عند إعادة التشغيل
if [ ! -s "$STATE_DIR/xray-uuid" ]; then
  "$XRAY_BIN" uuid > "$STATE_DIR/xray-uuid"
  chmod 600 "$STATE_DIR/xray-uuid"
fi
if [ ! -s "$STATE_DIR/xray-private-key" ] || [ ! -s "$STATE_DIR/xray-public-key" ]; then
  X25519_OUT="$("$XRAY_BIN" x25519)"
  printf '%s\n' "$X25519_OUT" | awk -F': ' '/^PrivateKey:/{print $2}' > "$STATE_DIR/xray-private-key"
  printf '%s\n' "$X25519_OUT" | awk -F': ' '/PublicKey/{print $2}' > "$STATE_DIR/xray-public-key"
  chmod 600 "$STATE_DIR/xray-private-key" "$STATE_DIR/xray-public-key"
  [ -s "$STATE_DIR/xray-private-key" ] && [ -s "$STATE_DIR/xray-public-key" ] \
    || die "تعذر توليد مفاتيح REALITY من xray x25519"
fi
if [ ! -s "$STATE_DIR/xray-short-id" ]; then
  openssl rand -hex 8 > "$STATE_DIR/xray-short-id"
  chmod 600 "$STATE_DIR/xray-short-id"
fi

XRAY_DIR="/etc/hero-xray"
mkdir -p "$XRAY_DIR"
chown root:hero-xray "$XRAY_DIR"
chmod 750 "$XRAY_DIR"
HERO_XRAY_UUID="$(cat "$STATE_DIR/xray-uuid")" \
HERO_XRAY_PRIV="$(cat "$STATE_DIR/xray-private-key")" \
HERO_XRAY_SHORT_ID="$(cat "$STATE_DIR/xray-short-id")" \
HERO_XRAY_PORT_ENV="$HERO_XRAY_PORT" HERO_REALITY_SNI_ENV="$HERO_REALITY_SNI" \
python3 - <<'PY'
import json, os
config = {
    "log": {"loglevel": "warning"},
    "inbounds": [{
        "tag": "vless-reality",
        "listen": "0.0.0.0",
        "port": int(os.environ["HERO_XRAY_PORT_ENV"]),
        "protocol": "vless",
        "settings": {
            "clients": [{
                "id": os.environ["HERO_XRAY_UUID"],
                "flow": "xtls-rprx-vision",
            }],
            "decryption": "none",
        },
        "streamSettings": {
            "network": "tcp",
            "security": "reality",
            "realitySettings": {
                "show": False,
                "dest": os.environ["HERO_REALITY_SNI_ENV"] + ":443",
                "xver": 0,
                "serverNames": [os.environ["HERO_REALITY_SNI_ENV"]],
                "privateKey": os.environ["HERO_XRAY_PRIV"],
                "shortIds": [os.environ["HERO_XRAY_SHORT_ID"]],
            },
        },
        "sniffing": {"enabled": True, "destOverride": ["http", "tls", "quic"]},
    }],
    "outbounds": [
        {"tag": "direct", "protocol": "freedom"},
        {"tag": "blocked", "protocol": "blackhole"},
    ],
}
out = "/etc/hero-xray/config.json"
with open(out, "w") as f:
    json.dump(config, f, indent=2)
    f.write("\n")
PY
chown root:hero-xray "$XRAY_DIR/config.json"
chmod 640 "$XRAY_DIR/config.json"
"$XRAY_BIN" run -test -config "$XRAY_DIR/config.json" >/dev/null \
  || die "إعداد Xray غير صالح؛ لم تُشغَّل الخدمة"
cat > /etc/systemd/system/hero-xray.service <<EOF
[Unit]
Description=Hero VPN Xray (VLESS + REALITY)
After=network.target
Wants=network.target

[Service]
Type=simple
User=hero-xray
Group=hero-xray
ExecStart=$XRAY_BIN run -config $XRAY_DIR/config.json
Restart=on-failure
RestartSec=3
LimitNOFILE=1048576
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
NoNewPrivileges=yes
CapabilityBoundingSet=
AmbientCapabilities=

[Install]
WantedBy=multi-user.target
EOF

# --- WireGuard على 51820/udp ---------------------------------------------------
if [ ! -s "$STATE_DIR/wg-server.key" ]; then
  (umask 077; wg genkey > "$STATE_DIR/wg-server.key")
fi
if [ ! -s "$STATE_DIR/wg-client.key" ]; then
  (umask 077; wg genkey > "$STATE_DIR/wg-client.key")
fi
chmod 600 "$STATE_DIR/wg-server.key" "$STATE_DIR/wg-client.key"
WG_SERVER_PUB="$(wg pubkey < "$STATE_DIR/wg-server.key")"
WG_CLIENT_PUB="$(wg pubkey < "$STATE_DIR/wg-client.key")"
EGRESS_IF="$(ip -4 route show default | awk '{print $5; exit}')"
[ -n "$EGRESS_IF" ] || die "تعذر اكتشاف واجهة الخروج الافتراضية لـ WireGuard NAT"
# تفعيل تمرير IPv4 (لازم لـ NAT)
printf 'net.ipv4.ip_forward=1\n' > /etc/sysctl.d/60-hero.conf
sysctl -q -w net.ipv4.ip_forward=1
mkdir -p /etc/wireguard
chmod 700 /etc/wireguard
cat > /etc/wireguard/wg0.conf <<EOF
# Hero VPN WireGuard — عميل واحد مبدئياً (10.8.0.2)
[Interface]
Address = 10.8.0.1/24
ListenPort = $HERO_WG_PORT
PrivateKey = $(cat "$STATE_DIR/wg-server.key")
PostUp = iptables -A FORWARD -i wg0 -j ACCEPT; iptables -A FORWARD -o wg0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT; iptables -t nat -A POSTROUTING -s 10.8.0.0/24 -o $EGRESS_IF -j MASQUERADE
PostDown = iptables -D FORWARD -i wg0 -j ACCEPT; iptables -D FORWARD -o wg0 -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT; iptables -t nat -D POSTROUTING -s 10.8.0.0/24 -o $EGRESS_IF -j MASQUERADE

[Peer]
PublicKey = $WG_CLIENT_PUB
AllowedIPs = 10.8.0.2/32
EOF
chmod 600 /etc/wireguard/wg0.conf

systemctl daemon-reload
systemctl enable --now hero-stunnel.service hero-udpgw.service hero-xray.service >/dev/null
systemctl enable wg-quick@wg0.service >/dev/null
# إعادة تشغيل WireGuard لتطبيق المفاتيح/المنفذ الحاليين عند كل تشغيل للسكربت
systemctl restart wg-quick@wg0.service

# --- الجدار الناري -------------------------------------------------------------
# المنافذ العامة فقط: SSH و443/tcp (stunnel) و8443/tcp (Xray) و51820/udp (WG).
# تنبيه Oracle: فتح المنافذ هنا لا يكفي وحده؛ يجب فتحها أيضاً في
# Security List أو NSG داخل VCN من لوحة Oracle (انظر server/README.md).
# صور Oracle Ubuntu تأتي بقواعد iptables افتراضية فيها REJECT في آخر INPUT
# قد تحجب المنافذ رغم ufw، لذا نضيف قواعد ACCEPT صريحة قبلها عبر خدمة
# صغيرة تعمل عند الإقلاع (idempotent)، ونفتح SSH أولاً حتى لا نُقفل خارجاً.
log "ضبط الجدار الناري (SSH و$HERO_TLS_PORT/tcp و$HERO_XRAY_PORT/tcp و$HERO_WG_PORT/udp فقط)…"
cat > /usr/local/sbin/hero-firewall.sh <<EOF
#!/usr/bin/env bash
# Hero VPN: قواعد ACCEPT صريحة قبل أي REJECT افتراضي (صور Oracle Ubuntu)
set -e
add_rule() {
  iptables -C INPUT -p "\$1" --dport "\$2" -m comment --comment hero-vpn -j ACCEPT 2>/dev/null \\
    || iptables -I INPUT 1 -p "\$1" --dport "\$2" -m comment --comment hero-vpn -j ACCEPT
}
add_rule tcp $HERO_SSH_PORT
add_rule tcp $HERO_TLS_PORT
add_rule tcp $HERO_XRAY_PORT
add_rule udp $HERO_WG_PORT
EOF
chmod 755 /usr/local/sbin/hero-firewall.sh
cat > /etc/systemd/system/hero-firewall.service <<'EOF'
[Unit]
Description=Hero VPN firewall ACCEPT rules (before Oracle image REJECT)
After=network-pre.target
Before=network.target
DefaultDependencies=no

[Service]
Type=oneshot
ExecStart=/usr/local/sbin/hero-firewall.sh
RemainAfterExit=yes

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --now hero-firewall.service >/dev/null
ufw default deny incoming >/dev/null
ufw default allow outgoing >/dev/null
ufw allow "$HERO_SSH_PORT/tcp" >/dev/null
ufw allow "$HERO_TLS_PORT/tcp" >/dev/null
ufw allow "$HERO_XRAY_PORT/tcp" >/dev/null
ufw allow "$HERO_WG_PORT/udp" >/dev/null
if [ -n "${HERO_ADMIN_SSH_PORT:-}" ]; then
  ufw allow "$HERO_ADMIN_SSH_PORT/tcp" >/dev/null
fi
ufw --force enable >/dev/null

# --- بصمات وبروفايل العميل ------------------------------------------------------
HOSTKEY_FP=""
for k in /etc/ssh/ssh_host_ed25519_key.pub /etc/ssh/ssh_host_rsa_key.pub; do
  if [ -r "$k" ]; then
    HOSTKEY_FP="$(ssh-keygen -lf "$k" | awk '{print $2}')"
    break
  fi
done
TLS_FP="$(openssl x509 -in "$TLS_DIR/cert.pem" -noout -fingerprint -sha256 | cut -d= -f2)"

log "كتابة بروفايل العميل إلى $PROFILE_FILE"
HERO_PROFILE_HOST="$PUBLIC_HOST" HERO_PROFILE_SNI="$SNI" \
HERO_PROFILE_USER="$HERO_USER" HERO_PROFILE_PASS="$HERO_PASSWORD" \
HERO_PROFILE_SSH_PORT="$HERO_SSH_PORT" HERO_PROFILE_TLS_PORT="$HERO_TLS_PORT" \
HERO_PROFILE_UDPGW_PORT="$HERO_UDPGW_PORT" \
HERO_PROFILE_HOSTKEY_FP="$HOSTKEY_FP" HERO_PROFILE_TLS_FP="$TLS_FP" \
HERO_PROFILE_KEY_FILE="$CLIENT_KEY" HERO_PROFILE_OUT="$PROFILE_FILE" \
python3 - <<'PY'
import json, os
profile = {
    "type": "hero-ssh-tls",
    "version": 1,
    "name": "سيرفري",
    "host": os.environ["HERO_PROFILE_HOST"],
    "sshPort": int(os.environ["HERO_PROFILE_SSH_PORT"]),
    "tlsPort": int(os.environ["HERO_PROFILE_TLS_PORT"]),
    "sni": os.environ["HERO_PROFILE_SNI"],
    "payload": "",
    "username": os.environ["HERO_PROFILE_USER"],
    "password": os.environ["HERO_PROFILE_PASS"],
    "privateKey": open(os.environ["HERO_PROFILE_KEY_FILE"]).read(),
    "hostKeyFingerprint": os.environ["HERO_PROFILE_HOSTKEY_FP"],
    "tlsCertFingerprintSha256": os.environ["HERO_PROFILE_TLS_FP"],
    "udpgw": {"host": "127.0.0.1", "port": int(os.environ["HERO_PROFILE_UDPGW_PORT"])},
    "dns": ["1.1.1.1", "9.9.9.9"],
}
out = os.environ["HERO_PROFILE_OUT"]
with open(out, "w") as f:
    json.dump(profile, f, ensure_ascii=False, indent=2)
    f.write("\n")
os.chmod(out, 0o600)
PY

# --- ملفات عميل Xray وWireGuard (600، دون طباعة محتواها) -----------------------
printf 'vless://%s@%s:%s?encryption=none&flow=xtls-rprx-vision&security=reality&sni=%s&fp=chrome&pbk=%s&sid=%s&type=tcp#Hero-VLESS\n' \
  "$(cat "$STATE_DIR/xray-uuid")" "$PUBLIC_HOST" "$HERO_XRAY_PORT" \
  "$HERO_REALITY_SNI" "$(cat "$STATE_DIR/xray-public-key")" \
  "$(cat "$STATE_DIR/xray-short-id")" > "$VLESS_FILE"
chmod 600 "$VLESS_FILE"

cat > "$WG_CLIENT_FILE" <<EOF
[Interface]
PrivateKey = $(cat "$STATE_DIR/wg-client.key")
Address = 10.8.0.2/32
DNS = 1.1.1.1
MTU = 1280

[Peer]
PublicKey = $WG_SERVER_PUB
Endpoint = $PUBLIC_HOST:$HERO_WG_PORT
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 25
EOF
chmod 600 "$WG_CLIENT_FILE"

# --- تحقق بعد التثبيت -----------------------------------------------------------
log "التحقق من الخدمات والمنافذ…"
VERIFY_FAIL=0
for svc in ssh hero-stunnel hero-udpgw hero-xray wg-quick@wg0; do
  if systemctl is-active --quiet "$svc"; then
    log "  ✓ $svc يعمل"
  else
    log "  ✗ $svc لا يعمل — راجع: journalctl -u $svc -n 50"
    VERIFY_FAIL=1
  fi
done
for spec in "tcp:$HERO_TLS_PORT" "tcp:$HERO_XRAY_PORT" "udp:$HERO_WG_PORT"; do
  proto="${spec%%:*}"; port="${spec##*:}"
  if [ "$proto" = "tcp" ]; then SS_OUT="$(ss -tln)"; else SS_OUT="$(ss -uln)"; fi
  if printf '%s\n' "$SS_OUT" | grep -qE "[:.]$port[[:space:]]"; then
    log "  ✓ منفذ $port/$proto يستمع"
  else
    log "  ✗ منفذ $port/$proto لا يستمع"
    VERIFY_FAIL=1
  fi
done
if wg show wg0 >/dev/null 2>&1; then
  log "  ✓ واجهة wg0 قائمة"
else
  log "  ✗ واجهة wg0 غير قائمة"
  VERIFY_FAIL=1
fi

cat <<EOF

[hero] تم. ملفات العميل (كلها بصلاحيات 600، ولم تُطبع محتوياتها):
[hero]   $PROFILE_FILE   (بروفايل SSH/TLS لـ Hero VPN)
[hero]   $VLESS_FILE     (رابط vless:// لوضع VMess/VLESS)
[hero]   $WG_CLIENT_FILE (كونفج WireGuard)
[hero] تحذير: هذه الملفات أسرار كاملة — انقلها للهاتف بأمان (scp من جهازك)
[hero] ولا تنشرها ولا تضمّنها في أي APK. لإلغائها: أعد التشغيل مع --rotate.
[hero] على Oracle لا تنسَ فتح $HERO_TLS_PORT/tcp و$HERO_XRAY_PORT/tcp و$HERO_WG_PORT/udp
[hero] في Security List/NSG داخل VCN أيضاً، وإلا لن تصل الاتصالات للسيرفر.
EOF
[ "$VERIFY_FAIL" -eq 0 ] || die "بعض فحوصات التحقق فشلت؛ راجع السجل أعلاه"
