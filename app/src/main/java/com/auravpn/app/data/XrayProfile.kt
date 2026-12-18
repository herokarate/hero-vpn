package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import java.util.UUID

/**
 * بروفايل وضع VMess/VLESS (Xray): الرابط الأصلي كما استُورد،
 * ويُحلَّل عند كل اتصال. يحتوي بيانات اعتماد — لا يُسجَّل في اللوغ أبداً.
 */
data class XrayProfile(
    val id: String,
    val name: String,
    val link: String,
    /** تجاوز اختياري لاسم مضيف SNI دون تعديل الرابط الأصلي؛ فارغ يعني قيمة الرابط. */
    val sniOverride: String = "",
    val dns: List<String> = listOf("1.1.1.1", "9.9.9.9"),
    /** جاء من قائمة خوادم مجانية عامة؛ قابل لتنظيف التراكم التلقائي. */
    val freeSource: Boolean = false
) {
    /** الرابط محلَّلاً؛ يرمي برسالة عربية آمنة إن كان تالفاً. */
    fun parsed(): XrayLink = XrayLinkParser.parse(link)

    val summary: String
        get() = runCatching { parsed().summary }.getOrDefault(L10n.t("رابط غير صالح"))

    fun validate() {
        parsed()
        if (sniOverride.isNotBlank()) Hostname.requireValid(sniOverride)
        for (entry in dns) {
            require(entry.isNotBlank() && entry.none { it.isWhitespace() || it.isISOControl() }) {
                L10n.t("قائمة dns تحتوي قيمة غير صالحة")
            }
        }
    }

    fun toJson(): String = JsonMini.stringify(
        linkedMapOf<String, Any?>(
            "type" to TYPE,
            "version" to 1,
            "id" to id,
            "name" to name,
            "link" to link,
            "sniOverride" to sniOverride,
            "dns" to dns,
            "freeSource" to freeSource
        )
    )

    companion object {
        const val TYPE = "hero-xray"

        fun fromLink(link: XrayLink, rawLink: String): XrayProfile = XrayProfile(
            id = UUID.randomUUID().toString(),
            name = link.name,
            link = rawLink.trim()
        )

        /** أخطاء عربية لا تحتوي أي قيمة من المدخلات. */
        fun parse(json: String): XrayProfile {
            val root = JsonMini.parse(json) as? Map<*, *>
                ?: throw IllegalArgumentException(L10n.t("بروفايل Xray يجب أن يكون كائن JSON"))
            @Suppress("UNCHECKED_CAST")
            val obj = root as Map<String, Any?>
            when (obj["type"]) {
                null, TYPE -> Unit
                else -> throw IllegalArgumentException(L10n.t("نوع البروفايل غير مدعوم في وضع VMess/VLESS"))
            }
            fun str(key: String): String =
                (obj[key] as? String) ?: throw IllegalArgumentException(L10n.t("حقل $key مفقود أو ليس نصاً"))
            val dns = when (val raw = obj["dns"]) {
                null -> listOf("1.1.1.1", "9.9.9.9")
                is List<*> -> raw.map {
                    (it as? String)?.trim()
                        ?: throw IllegalArgumentException(L10n.t("قائمة dns يجب أن تحتوي نصوصاً فقط"))
                }
                else -> throw IllegalArgumentException(L10n.t("حقل dns يجب أن يكون قائمة نصوص"))
            }
            val profile = XrayProfile(
                id = str("id").trim().ifEmpty {
                    throw IllegalArgumentException(L10n.t("حقل id فارغ"))
                },
                name = str("name"),
                link = str("link").trim(),
                sniOverride = (obj["sniOverride"] as? String)?.trim() ?: "",
                dns = dns,
                freeSource = obj["freeSource"] as? Boolean ?: false
            )
            profile.validate()
            return profile
        }
    }
}

/**
 * كشف ملفات TLS Tunnel (.tls/.tnl) بالامتداد من اسم الملف في منتقيات SAF.
 * الصيغة مشفرة وخاصة بتطبيق TLS Tunnel: لا نحاول فكّها أو تجاوز قفلها أبداً،
 * بل نوجّه المستخدم لنقل الإعدادات الظاهرة يدوياً إن كانت ظاهرة وغير مقفولة.
 */
object TlsTunnelFile {

    val MESSAGE = L10n.t("هذا ملف إعدادات TLS Tunnel ‏(.tls/.tnl)، وصيغته مشفّرة وخاصة بتطبيق TLS Tunnel، ") +
            L10n.t("فلا يمكن استيراده مباشرة في Hero VPN. إن كانت إعداداته ظاهرة وغير مقفولة في ") +
            L10n.t("تطبيقه الأصلي، انقلها يدوياً (host والبورت واسم المستخدم وكلمة المرور وSNI ") +
            L10n.t("وpayload) إلى بروفايل TLS/SSH جديد هنا. أما ملفات VMess/VLESS فتُستورد كرابط ") +
            L10n.t("نصي vmess:// أو vless:// في وضع VMess/VLESS.")

    fun isTlsTunnelFileName(displayName: String?): Boolean {
        val name = displayName?.trim()?.lowercase() ?: return false
        return name.endsWith(".tls") || name.endsWith(".tnl")
    }
}

/**
 * كشف ملفات OpenVPN (.ovpn) في منتقيات الأوضاع الأخرى لتوجيه
 * المستخدم لوضع OpenVPN بدل استيرادها في وضع خاطئ.
 */
object OpenVpnFile {

    val MESSAGE = L10n.t("ده ملف OpenVPN ‏(.ovpn) — بدّل لوضع OpenVPN من أعلى الشاشة ") +
            L10n.t("واستورده هناك بزر «استيراد .ovpn».")

    fun isOpenVpnFileName(displayName: String?): Boolean {
        val name = displayName?.trim()?.lowercase() ?: return false
        return name.endsWith(".ovpn")
    }
}
