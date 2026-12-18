package com.auravpn.app.tuic

/**
 * JNI binding for libherotuic.so (TUIC v5 client -> local SOCKS5).
 * Copy into the app as-is; the .so goes to jniLibs/<abi>/libherotuic.so.
 * No gomobile/go.Seq, so it coexists with libXray.
 */
object TuicNative {

    /** Called with the raw fd before connect(); wrap VpnService.protect(fd). */
    fun interface ProtectCallback {
        fun protect(fd: Int): Boolean
    }

    init {
        System.loadLibrary("herotuic")
    }

    /**
     * Start (or restart) the TUIC client.
     * @param configJson see REPORT.md, e.g.
     *   {"host":"example.com","port":443,"uuid":"...","password":"...",
     *    "sni":"example.com","disableSNI":false,"alpn":["h3"],
     *    "allowInsecure":false,"congestion":"cubic","udpRelayMode":"native",
     *    "socksPort":10808,"resolvedIP":"203.0.113.7","probe":true}
     * @return null on success, otherwise a secret-free error message.
     */
    external fun start(configJson: String, protect: ProtectCallback): String?

    /** Stop the client. Idempotent. */
    external fun stop()

    /** JSON status: running/state/socksAddr/server/lastError/protectCalls/... */
    external fun statusJson(): String

    /** Wrapper version, e.g. "0.1.0". */
    external fun version(): String
}
