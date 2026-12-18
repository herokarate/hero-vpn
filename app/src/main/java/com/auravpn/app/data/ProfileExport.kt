package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/**
 * تصدير بروفايل واحد كملف مستقل قابل للاستيراد في Hero VPN وبرامج
 * أخرى حيث ينطبق، لمشاركته مع شخص آخر كما تفعل تطبيقات VPN.
 *
 * كل ملف مصدَّر يحتوي بيانات الاتصال كاملة (مفاتيح/كلمات مرور)،
 * فالواجهة تحذّر المستخدم قبل التصدير دائماً. لا يُسجَّل محتوى
 * أي ملف في السجل أبداً.
 */
object ProfileExporter {

    /** ملف جاهز للمشاركة/الحفظ: اسم ونوع MIME ومحتوى نصي. */
    data class ExportFile(
        val fileName: String,
        val mimeType: String,
        val content: String
    )

    /** تحذير موحّد يعرض قبل أي تصدير. */
    val WARNING = L10n.t("تنبيه: الملف ده يحتوي بيانات الاتصال كاملة، ومن يملكه يقدر ") +
            L10n.t("يتصل بنفس حسابك/سيرفرك. لا تبعته إلا لشخص تثق به، ") +
            L10n.t("وعامله معاملة كلمة المرور.")

    /**
     * اسم ملف آمن من اسم البروفايل: أحرف عربية/لاتينية وأرقام
     * وشرطات فقط، بلا مسارات أو أحرف نظام، وبحد طول معقول.
     */
    fun safeFileName(profileName: String, extension: String): String {
        val base = profileName.trim()
            .replace(Regex("[^\\p{L}\\p{N}._-]+"), "-")
            .trim('-', '.', '_')
            .take(60)
            .trim('-', '.', '_')
            .ifBlank { "hero-vpn-profile" }
        val ext = extension.trim().trimStart('.').lowercase()
        return "$base.$ext"
    }

    /**
     * Xray/TUIC: ملف .txt فيه رابط المشاركة الأصلي وحده
     * (vmess:// أو vless:// أو trojan:// أو ss:// أو
     * hysteria2:// أو tuic://)، يستورده Hero VPN وأي برنامج يدعم
     * نفس البروتوكول. تجاوز SNI المحلي لا يُضمَّن لأنه إعداد خاص
     * بهذا الجهاز؛ الرابط الأصلي كما هو.
     */
    fun xray(profile: XrayProfile): ExportFile {
        profile.validate()
        return ExportFile(
            fileName = safeFileName(profile.name, "txt"),
            mimeType = "text/plain",
            content = profile.link.trim() + "\n"
        )
    }

    /** نص الرابط وحده للنسخ/المشاركة كنص. */
    fun xrayLinkText(profile: XrayProfile): String {
        profile.validate()
        return profile.link.trim()
    }

    /**
     * TLS/SSH: ملف .json بصيغة استيراد Hero VPN الحالية
     * (hero-ssh-tls) منسّقاً للقراءة، يعيد استيراده كما هو.
     */
    fun ssh(profile: SshProfile): ExportFile {
        profile.validate()
        return ExportFile(
            fileName = safeFileName(profile.name, "json"),
            mimeType = "application/json",
            content = prettyJson(profile.toJson()) + "\n"
        )
    }

    /**
     * OpenVPN: ملف .ovpn كما استُورد. بيانات الدخول المحفوظة
     * لا تُضمَّن افتراضياً؛ إن طلب المستخدم تضمينها صراحة تُكتب
     * ككتلة inline ‏<auth-user-pass> القياسية التي تقرأها برامج
     * OpenVPN ويعيد Hero VPN استيرادها إلى حقلي بيانات الدخول.
     * أي كتلة بيانات دخول موجودة أصلاً في النص تُزال أولاً حتى
     * لا تتكرر ولا تتسرب عند اختيار عدم التضمين.
     */
    fun openVpn(profile: OpenVpnProfile, includeCredentials: Boolean): ExportFile {
        profile.validate()
        var config = OpenVpnProfile.normalizeConfigText(profile.config)
            .trim()
        if (includeCredentials &&
            (profile.username.isNotBlank() || profile.password.isNotEmpty())
        ) {
            require(profile.username.none { it == '\n' || it == '\r' } &&
                profile.password.none { it == '\n' || it == '\r' }) {
                L10n.t("بيانات الدخول تحتوي أسطراً جديدة لا يمكن تضمينها في ملف .ovpn.")
            }
            config += "\n\n<auth-user-pass>\n" +
                profile.username + "\n" + profile.password +
                "\n</auth-user-pass>"
        }
        // تحقق أخير: الملف المصدَّر يجب أن يجتاز محلل الاستيراد نفسه
        OpenVpnConfigParser.parse(config)
        return ExportFile(
            fileName = safeFileName(profile.name, "ovpn"),
            mimeType = "application/x-openvpn-profile",
            content = config + "\n"
        )
    }

    /** هل للبروفايل بيانات دخول محفوظة تستحق سؤال التضمين؟ */
    fun openVpnHasCredentials(profile: OpenVpnProfile): Boolean =
        profile.username.isNotBlank() || profile.password.isNotEmpty()

    /** تنسيق JSON بمسافات بادئة للقراءة، دون تغيير القيم. */
    internal fun prettyJson(json: String): String {
        val value = JsonMini.parse(json)
        val sb = StringBuilder()
        writePretty(sb, value, 0)
        return sb.toString()
    }

    private fun writePretty(sb: StringBuilder, value: Any?, depth: Int) {
        when (value) {
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append("{\n")
                val entries = value.entries.toList()
                entries.forEachIndexed { index, (key, item) ->
                    sb.append("  ".repeat(depth + 1))
                    sb.append(JsonMini.stringify(key.toString()))
                    sb.append(": ")
                    writePretty(sb, item, depth + 1)
                    if (index < entries.lastIndex) sb.append(",")
                    sb.append("\n")
                }
                sb.append("  ".repeat(depth)).append("}")
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    sb.append("[]")
                    return
                }
                // قوائم قصيرة من نصوص (dns) في سطر واحد
                if (value.all { it is String }) {
                    sb.append(JsonMini.stringify(value))
                    return
                }
                sb.append("[\n")
                value.forEachIndexed { index, item ->
                    sb.append("  ".repeat(depth + 1))
                    writePretty(sb, item, depth + 1)
                    if (index < value.lastIndex) sb.append(",")
                    sb.append("\n")
                }
                sb.append("  ".repeat(depth)).append("]")
            }
            else -> sb.append(JsonMini.stringify(value))
        }
    }
}
