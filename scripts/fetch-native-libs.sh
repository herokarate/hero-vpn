#!/usr/bin/env bash
# تنزيل مكتبات native المثبّتة الإصدار إلى app/libs مع التحقق من SHA-256.
#
# لماذا لا تُحفظ في المستودع؟ libXray وحده ~51MB، وحفظ ثنائيات كبيرة في
# Git يجعل الاستنساخ بطيئاً على الجميع. بدلاً من ذلك ننزّلها من إصدارات
# المشاريع الرسمية ونطابق بصمتها المنشورة قبل أي استخدام (docs/NATIVE.md).
#
# الاستخدام: bash scripts/fetch-native-libs.sh
set -euo pipefail

cd "$(dirname "$0")/.."
mkdir -p app/libs
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

check_sha256() {
    # $1 = الملف، $2 = البصمة المتوقعة
    local actual
    actual="$(sha256sum "$1" | awk '{print $1}')"
    if [ "$actual" != "$2" ]; then
        echo "خطأ: بصمة SHA-256 غير مطابقة لـ $1" >&2
        echo "  المتوقعة: $2" >&2
        echo "  الفعلية:  $actual" >&2
        exit 1
    fi
}

# --- hev-socks5-tunnel 2.21.0 (MIT) ---
hev="app/libs/hev-socks5-tunnel-2.21.0.aar"
hev_sha="1bbdf035cf1185bcff63a3c8396b4949cff8cf385023d3f4d16dff786902ad34"
if [ -f "$hev" ] && [ "$(sha256sum "$hev" | awk '{print $1}')" = "$hev_sha" ]; then
    echo "hev-socks5-tunnel: موجود وبصمته سليمة، تخطي التنزيل"
else
    echo "تنزيل hev-socks5-tunnel 2.21.0..."
    curl -fL --retry 3 -o "$tmp/hev.aar" \
        "https://github.com/heiher/hev-socks5-tunnel/releases/download/2.21.0/hev-socks5-tunnel.aar"
    check_sha256 "$tmp/hev.aar" "$hev_sha"
    cp "$tmp/hev.aar" "$hev"
fi

# --- libXray 26.11.9 / Xray-core (MIT + MPL-2.0) ---
libxray="app/libs/libXray-26.11.9.aar"
libxray_sha="4ddb0608ffee6e642ab9cda056c37df0b420a6b1e2be7292de33a1a3f3ca7a9a"
libxray_zip_sha="1b1aa12124a7112af983a6cea74c77f27aadc6b650acf3c5a57019619ba9fa48"
if [ -f "$libxray" ] && [ "$(sha256sum "$libxray" | awk '{print $1}')" = "$libxray_sha" ]; then
    echo "libXray: موجود وبصمته سليمة، تخطي التنزيل"
else
    echo "تنزيل libXray 26.11.9 (~52MB)..."
    curl -fL --retry 3 -o "$tmp/libxray-android.zip" \
        "https://github.com/XTLS/libXray/releases/download/v26.11.9/libxray-android.zip"
    check_sha256 "$tmp/libxray-android.zip" "$libxray_zip_sha"
    # داخل الأرشيف: libxray-android/libXray.aar
    unzip -p "$tmp/libxray-android.zip" "libxray-android/libXray.aar" > "$tmp/libXray.aar"
    check_sha256 "$tmp/libXray.aar" "$libxray_sha"
    cp "$tmp/libXray.aar" "$libxray"
fi

echo "تم: app/libs جاهزة للبناء."
