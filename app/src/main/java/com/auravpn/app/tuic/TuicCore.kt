package com.auravpn.app.tuic

import com.auravpn.app.ui.L10n

import com.auravpn.app.data.Hostname
import com.auravpn.app.data.JsonMini
import com.auravpn.app.data.XrayLink
import java.net.InetAddress

/**
 * غلاف Kotlin حول نواة TUIC ‏(libherotuic.so، عميل TUIC v5 عبر
 * sing-quic ‏GPL-3.0-or-later، يقدّم SOCKS5 محلياً — انظر docs/NATIVE.md).
 * لا تُسجَّل بيانات الاعتماد أو نص الإعداد في أي سجل أبداً.
 */
object TuicCore {

    @Volatile
    private var running = false

    /**
     * المضيف SNI الفعلي وحالة تعطيله، بمصدر واحد للحقيقة يقرأ منه
     * الإعداد المولّد وسطر السجل:
     * - تجاوز المستخدم اليدوي يغلب disable_sni في الرابط: من كتب
     *   SNI بنفسه في الواجهة يقصد إرساله، فلا يُبتلع صامتاً.
     * - بلا تجاوز: disable_sni يعني لا SNI إطلاقاً.
     * - ثم sni الرابط، ثم عنوان السيرفر إن كان اسم نطاق (وهو نفس
     *   افتراضي النواة الأصلية، لكننا نمرره صريحاً ليصدق السجل).
     * - عنوان IP بلا sni: لا SNI.
     */
    fun effectiveSni(link: XrayLink, sniOverride: String): Pair<String, Boolean> {
        val override = sniOverride.trim()
        if (override.isNotEmpty()) {
            Hostname.requireValid(override)
            return (Hostname.normalize(override) ?: override) to false
        }
        if (link.disableSni) return "" to true
        Hostname.normalize(link.sni)?.let { return it to false }
        return (Hostname.normalize(link.host) ?: "") to false
    }

    /** نص إعداد النواة الأصلية؛ لا يُسجَّل أبداً (يحمل بيانات اعتماد). */
    internal fun buildConfig(
        link: XrayLink,
        socksPort: Int,
        sniOverride: String,
        socksUsername: String = "",
        socksPassword: String = "",
        resolvedIp: String = ""
    ): String {
        val (sni, disableSni) = effectiveSni(link, sniOverride)
        return JsonMini.stringify(
            linkedMapOf<String, Any?>(
                "host" to link.host,
                "port" to link.port,
                "uuid" to link.credential,
                "password" to link.tuicPassword,
                "sni" to sni,
                "disableSNI" to disableSni,
                "alpn" to link.alpn.ifEmpty { listOf("h3") },
                "allowInsecure" to link.allowInsecure,
                "congestion" to link.congestionControl.ifEmpty { "bbr" },
                "udpRelayMode" to link.udpRelayMode.ifEmpty { "native" },
                "socksHost" to "127.0.0.1",
                "socksPort" to socksPort,
                "socksUsername" to socksUsername,
                "socksPassword" to socksPassword,
                "resolvedIP" to resolvedIp,
                "probe" to true
            )
        )
    }

    /**
     * بدء النواة على SOCKS محلي. [protectFd] يُستدعى من خيط native
     * قبل اتصال UDP الخارجي ويجب أن ينادي VpnService.protect.
     * يرمي IllegalStateException برسالة عربية آمنة عند الفشل.
     */
    fun start(
        link: XrayLink,
        socksPort: Int,
        sniOverride: String,
        socksUsername: String = "",
        socksPassword: String = "",
        protectFd: (Int) -> Boolean
    ) {
        stop()
        // حل اسم المضيف هنا بدوال أندرويد قبل قيام TUN، حتى لا تفتح
        // النواة سوكيت DNS غير محمي قد يدور داخل النفق نفسه
        val resolvedIp = runCatching {
            InetAddress.getByName(link.host).hostAddress
        }.getOrNull() ?: throw IllegalStateException(
            L10n.t("تعذر حل اسم سيرفر TUIC. تحقق من الرابط واتصالك بالإنترنت.")
        )
        val config = buildConfig(
            link, socksPort, sniOverride, socksUsername, socksPassword,
            resolvedIp
        )
        val error = try {
            TuicNative.start(config, object : TuicNative.ProtectCallback {
                override fun protect(fd: Int): Boolean = protectFd(fd)
            })
        } catch (e: LinkageError) {
            throw IllegalStateException(
                L10n.t("تعذر تحميل نواة TUIC على هذا الجهاز (معمارية غير مدعومة؟).")
            )
        }
        if (error != null) {
            throw IllegalStateException(
                L10n.t("فشل اتصال TUIC بالسيرفر. تأكد من الرابط (UUID وكلمة المرور) ") +
                    L10n.t("ومن أن الشبكة لا تحجب UDP، وجرّب شبكة أخرى.")
            )
        }
        running = true
    }

    fun stop() {
        if (!running) {
            runCatching { TuicNative.stop() }
            return
        }
        running = false
        runCatching { TuicNative.stop() }
    }

    fun isRunning(): Boolean = running
}
