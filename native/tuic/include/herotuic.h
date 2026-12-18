/* Hero VPN TUIC core — C ABI of libherotuic.so
 *
 * A TUIC v5 client (sing-quic) exposed as a local SOCKS5 server
 * (TCP CONNECT + UDP ASSOCIATE). No gomobile/go.Seq: this library can
 * coexist with libXray in the same process.
 *
 * Threading: all functions are thread-safe. The protect callback may be
 * invoked from arbitrary native threads, before connect() on every
 * outbound UDP socket; it must be safe to call concurrently and must not
 * call back into hero_tuic_*.
 *
 * Ownership: strings returned by hero_tuic_start/hero_tuic_status are
 * malloc'ed and must be released with hero_tuic_free(). The string from
 * hero_tuic_version() is static and must NOT be freed.
 */
#ifndef HEROTUIC_H
#define HEROTUIC_H

#ifdef __cplusplus
extern "C" {
#endif

/* Return non-zero to allow the socket, 0 to abort the connection.
 * On Android this wraps VpnService.protect(fd). May be NULL (no
 * protection; desktop/tests only). ctx is passed through untouched. */
typedef int (*hero_tuic_protect_fn)(int fd, void *ctx);

/* Start (or restart: any running engine is stopped first).
 * config_json: see core.Config / REPORT.md, e.g.
 *   {"host":"example.com","port":443,"uuid":"...","password":"...",
 *    "sni":"example.com","alpn":["h3"],"allowInsecure":false,
 *    "disableSNI":false,"congestion":"cubic","udpRelayMode":"native",
 *    "socksPort":10808,"resolvedIP":"203.0.113.7","probe":true}
 * Returns NULL on success, otherwise a malloc'ed, secret-free error
 * message (free with hero_tuic_free). */
char *hero_tuic_start(const char *config_json,
                      hero_tuic_protect_fn protect,
                      void *protect_ctx);

/* Stop the engine if running. Idempotent. After it returns, the protect
 * callback will not be invoked again for that engine. */
void hero_tuic_stop(void);

/* Malloc'ed JSON status, e.g.
 * {"running":true,"state":"connected","socksAddr":"127.0.0.1:10808",
 *  "server":"example.com:443","protectCalls":1,"protectFailures":0,
 *  "version":"0.1.0"}  (free with hero_tuic_free; never NULL) */
char *hero_tuic_status(void);

/* Static version string of this wrapper, e.g. "0.1.0". Do not free. */
const char *hero_tuic_version(void);

/* Free a string returned by hero_tuic_start/hero_tuic_status. NULL-safe. */
void hero_tuic_free(char *p);

#ifdef __cplusplus
}
#endif

#endif /* HEROTUIC_H */
