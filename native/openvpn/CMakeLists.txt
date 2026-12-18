# Hero VPN OpenVPN core build (our own glue build file, GPL-3.0).
# Builds ONE statically-linked PIE executable named libheroopenvpn.so so it can
# ship in jniLibs/<abi>/ and be exec'ed from nativeLibraryDir (Android >= 10
# forbids executing files from the app data dir).
#
# Sources are the pinned ics-openvpn v0.7.69 tree (see ../../scripts/fetch.sh):
#   openvpn/         schwabe/openvpn @ c29ee42e (OpenVPN 2.8_git, GPL-2.0)
#   openssl/         schwabe/platform_external_openssl @ b280e0c0 (OpenSSL 4.1.0-dev, Apache-2.0)
#   lz4/             lz4/lz4 @ 5ff83968 (LZ4 1.9.4, BSD-2)
#   lzo/             vendored in ics-openvpn (LZO 2.10, GPL-2.0)
#   openvpn-config/  config.h from ics-openvpn (TARGET_ANDROID, ENABLE_MANAGEMENT)
# The openvpn_srcs list below is copied verbatim from ics-openvpn's
# main/src/main/cpp/CMakeLists.txt at v0.7.69 (102 files). Unlike upstream we
# skip OpenVPN3/SWIG/fmt/mbedTLS and link everything static into one PIE
# instead of libopenvpn.so + empty libovpnexec.so.
cmake_minimum_required(VERSION 3.22)
project(heroopenvpn C)
add_link_options("LINKER:--build-id=none")

set(SSLLIBTYPE STATIC)
set(OPENSSL_PATH "openssl")

include(tools.cmake)
include(lzo.cmake)
include(lz4.cmake)
include(openssl/openssl.cmake)

set(openvpn_srcs
        src/compat/compat-basename.c
        src/compat/compat-daemon.c
        src/compat/compat-dirname.c
        src/compat/compat-gettimeofday.c
        src/openvpn/argv.c
        src/openvpn/acc.c
        src/openvpn/auth_token.c
        src/openvpn/base64.c
        src/openvpn/buffer.c
        src/openvpn/check_file_access.c
        src/openvpn/check_file_access.h
        src/openvpn/clinat.c
        src/openvpn/console.c
        src/openvpn/console_builtin.c
        src/openvpn/crypto.c
        src/openvpn/crypto_epoch.c
        src/openvpn/crypto_openssl.c
        src/openvpn/crypto_mbedtls.c
        src/openvpn/cryptoapi.c
        src/openvpn/dhcp.c
        src/openvpn/dns.c
        src/openvpn/dns.h
        src/openvpn/error.c
        src/openvpn/event.c
        src/openvpn/env_set.c
        src/openvpn/fdmisc.c
        src/openvpn/forward.c
        src/openvpn/fragment.c
        src/openvpn/gremlin.c
        src/openvpn/helper.c
        src/openvpn/httpdigest.c
        src/openvpn/init.c
        src/openvpn/interval.c
        src/openvpn/list.c
        src/openvpn/lladdr.c
        src/openvpn/lzo.c
        src/openvpn/manage.c
        src/openvpn/mbuf.c
        src/openvpn/misc.c
        src/openvpn/mroute.c
        src/openvpn/mss.c
        src/openvpn/mtcp.c
        src/openvpn/mtu.c
        src/openvpn/mudp.c
        src/openvpn/multi.c
        src/openvpn/multi_io.c
        src/openvpn/occ.c
        src/openvpn/openvpn.c
        src/openvpn/options.c
        src/openvpn/options_parse.c
        src/openvpn/options_show.c
        src/openvpn/options_show.h
        src/openvpn/options_string.c
        src/openvpn/options_string.h
        src/openvpn/options_util.c
        src/openvpn/otime.c
        src/openvpn/packet_id.c
        src/openvpn/ping.c
        src/openvpn/pkcs11.c
        src/openvpn/pkcs11_openssl.c
        src/openvpn/platform.c
        src/openvpn/plugin.c
        src/openvpn/pool.c
        src/openvpn/proto.c
        src/openvpn/proxy.c
        src/openvpn/ps.c
        src/openvpn/push.c
        src/openvpn/push_util.c
        src/openvpn/reflect_filter.c
        src/openvpn/reliable.c
        src/openvpn/resolve.c
        src/openvpn/route.c
        src/openvpn/run_command.c
        src/openvpn/schedule.c
        src/openvpn/session_id.c
        src/openvpn/shaper.c
        src/openvpn/sig.c
        src/openvpn/siphash.c
        src/openvpn/siphash_reference.c
        src/openvpn/socket.c
        src/openvpn/socket_util.c
        src/openvpn/socks.c
        src/openvpn/ssl.c
        src/openvpn/ssl_openssl.c
        src/openvpn/ssl_mbedtls.c
        src/openvpn/ssl_ncp.c
        src/openvpn/ssl_pkt.c
        src/openvpn/ssl_pkt.h
        src/openvpn/ssl_util.c
        src/openvpn/ssl_verify.c
        src/openvpn/ssl_verify_openssl.c
        src/openvpn/ssl_verify_mbedtls.c
        src/openvpn/status.c
        src/openvpn/tls_crypt.c
        src/openvpn/tun.c
        src/openvpn/tun_afunix.c
        src/openvpn/vlan.c
        src/openvpn/xkey_helper.c
        src/openvpn/xkey_provider.c
        src/openvpn/comp-lz4.c
        src/openvpn/comp.c
        src/openvpn/compstub.c
        )
PREPEND(openvpn_srcs_with_path "openvpn" ${openvpn_srcs})
# Extra sources only for the Linux loopback server build
# (e.g. -DHERO_EXTRA_SRCS=openvpn/src/openvpn/networking_sitnl.c)
if(DEFINED HERO_EXTRA_SRCS)
    list(APPEND openvpn_srcs_with_path ${HERO_EXTRA_SRCS})
endif()

add_library(heroopenvpn_core STATIC ${openvpn_srcs_with_path})
# Config dir can be overridden for the Linux loopback server build
# (same config.h minus TARGET_ANDROID, plus TARGET_LINUX).
if(NOT DEFINED HERO_OPENVPN_CONFIG_DIR)
    set(HERO_OPENVPN_CONFIG_DIR openvpn-config)
endif()
target_include_directories(heroopenvpn_core PRIVATE
        ${HERO_OPENVPN_CONFIG_DIR}
        openvpn/src/compat
        openvpn/include
        lzo/include
        openvpn
        )
target_compile_definitions(heroopenvpn_core PRIVATE
        -DHAVE_CONFIG_H
        -DCONFIGURE_GIT_REVISION=\"ics-v0.7.69-openvpn-c29ee42e\"
        -DCONFIGURE_GIT_FLAGS=\"\"
         -DTARGET_ABI=\"${ANDROID_ABI}\"
        -DOPENSSL_API_COMPAT=0x11000000L
        -DDEFAULT_DNS_UPDOWN=\"/not/supported/on/android\"
        -DENABLE_CRYPTO_OPENSSL=1
        )
# Upstream compiles crypto_mbedtls.c/ssl_mbedtls.c unconditionally; they are
# empty without ENABLE_CRYPTO_MBEDTLS. Keep the list identical to upstream.
target_link_libraries(heroopenvpn_core crypto ssl lzo lz4)

# main() lives in openvpn/src/openvpn/openvpn.c inside the static core.
# A tiny anchor TU forces the linker to pull it (and the whole core) in.
add_executable(libheroopenvpn.so hero_main.c)
target_compile_options(libheroopenvpn.so PRIVATE -fPIE)
target_link_libraries(libheroopenvpn.so PRIVATE
        -Wl,--whole-archive heroopenvpn_core -Wl,--no-whole-archive
        crypto ssl lzo lz4 -fPIE -pie)
