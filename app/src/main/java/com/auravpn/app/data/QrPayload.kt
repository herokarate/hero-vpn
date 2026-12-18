package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/** نوع محتوى QR بعد تصنيفه، قبل الاستيراد الفعلي في الوضع المناسب. */
sealed interface QrPayload {
    data class XrayLink(val text: String) : QrPayload
    data class SshJson(val text: String) : QrPayload
    data class Unknown(val reason: String) : QrPayload
}

/**
 * تصنيف نص QR: رابط Xray أو بروفايل SSH JSON.
 * لا تُسجَّل محتويات QR في اللوغ أبداً (تحتوي بيانات اعتماد).
 */
object QrPayloadClassifier {

    private val XRAY_SCHEMES = listOf("vmess://", "vless://", "trojan://", "ss://", "hysteria2://", "hy2://", "tuic://")

    fun classify(raw: String): QrPayload {
        val text = raw.trim()
        if (text.isEmpty()) return QrPayload.Unknown(L10n.t("رمز QR فارغ."))
        val lower = text.lowercase()
        if (XRAY_SCHEMES.any { lower.startsWith(it) }) {
            return QrPayload.XrayLink(text)
        }
        if (text.startsWith("{")) {
            // بروفايل SSH/TLS: type معروف أو حقول host/username
            val looksSsh = lower.contains("\"hero-ssh-tls\"") ||
                lower.contains("\"aura-ssh-tls\"") ||
                (lower.contains("\"host\"") && lower.contains("\"username\""))
            return if (looksSsh) {
                QrPayload.SshJson(text)
            } else {
                QrPayload.Unknown(
                    L10n.t("رمز QR يحتوي JSON غير معروف. المتوقع بروفايل TLS/SSH من Hero VPN.")
                )
            }
        }
        return QrPayload.Unknown(
            L10n.t("رمز QR غير معروف. المتوقع رابط vmess:// أو vless:// أو trojan:// أو ss:// أو hysteria2:// أو tuic://، ") +
                L10n.t("أو بروفايل TLS/SSH.")
        )
    }
}
