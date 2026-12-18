#!/bin/bash
# Fetch pinned sources as curl tarballs (no git clone) and lay them out
# under src/ + glue/native symlinks. Every download has an explicit
# timeout and a pinned SHA-256 verified after download.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p downloads src

fetch() { # name url sha256
  local file="downloads/$1"
  if [ ! -f "$file" ]; then
    echo "== downloading $1"
    timeout 180 curl -fsSL --max-time 170 -o "$file" "$2"
  fi
  echo "$3  $file" | sha256sum -c -
}

# ics-openvpn v0.7.69 (commit f669267e2547fddca04d0bc699739137085eb633)
fetch ics-openvpn-v0.7.69.tar.gz \
  "https://codeload.github.com/schwabe/ics-openvpn/tar.gz/refs/tags/v0.7.69" \
  10344ab962828916090f53bcf2166acbc9325d6ba266493bcd38b89be0d91ea2
# submodule main/src/main/cpp/openvpn @ c29ee42e (schwabe/openvpn, OpenVPN 2.8_git)
fetch openvpn-c29ee42e48df0de5993f7b256829196e67e76006.tar.gz \
  "https://codeload.github.com/schwabe/openvpn/tar.gz/c29ee42e48df0de5993f7b256829196e67e76006" \
  2df6e1bcf0b0023b50a1c6fa750dc52ef5211b2cdcac31baad9966b71f375a6f
# submodule main/src/main/cpp/openssl @ b280e0c0 (schwabe/platform_external_openssl, OpenSSL 4.1.0-dev)
fetch openssl-b280e0c0c81ce6f8d5291c1f8efb6712c357c28a.tar.gz \
  "https://codeload.github.com/schwabe/platform_external_openssl/tar.gz/b280e0c0c81ce6f8d5291c1f8efb6712c357c28a" \
  39a066e84e31ccea2ee6a0a9ae95f679f619c2e273395c7c3ce67b471c32ad7c
# submodule main/src/main/cpp/lz4 @ 5ff83968 (lz4/lz4 1.9.4)
fetch lz4-5ff839680134437dbf4678f3d0c7b371d84f4964.tar.gz \
  "https://codeload.github.com/lz4/lz4/tar.gz/5ff839680134437dbf4678f3d0c7b371d84f4964" \
  11b926f9605b258c35bd9ed806a10cab7ef5edd673ad53a014427b1c71d24a9e

if [ ! -d src/ics-openvpn ]; then
  tar xzf downloads/ics-openvpn-v0.7.69.tar.gz -C src
  mv src/ics-openvpn-0.7.69 src/ics-openvpn
  CPP=src/ics-openvpn/main/src/main/cpp
  for spec in "openvpn openvpn-c29ee42e48df0de5993f7b256829196e67e76006" \
              "openssl platform_external_openssl-b280e0c0c81ce6f8d5291c1f8efb6712c357c28a" \
              "lz4 lz4-5ff839680134437dbf4678f3d0c7b371d84f4964"; do
    set -- $spec
    tar xzf "downloads/$2.tar.gz" -C /tmp
    rmdir "$CPP/$1"
    mv "/tmp/$2" "$CPP/$1"
  done
fi

# glue/native symlinks into the pinned tree (relative, so the checkout moves)
CPP_ABS="$PWD/src/ics-openvpn/main/src/main/cpp"
for d in openvpn openssl lzo lz4 openvpn-config; do
  ln -sfn "$CPP_ABS/$d" "glue/native/$d"
done
for f in tools.cmake lzo.cmake lz4.cmake; do
  ln -sfn "$CPP_ABS/$f" "glue/native/$f"
done
echo "sources ready"
