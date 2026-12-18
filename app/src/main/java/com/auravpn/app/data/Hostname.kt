package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/** تحقق صيغة اسم مضيف SNI (server_name): أسماء DNS فقط، لا IP ولا مسافات ولا منفذ. */
object Hostname {

    val ERROR = L10n.t("اسم المضيف SNI غير صالح: اكتبه كاسم نطاق مثل example.com ") +
            L10n.t("من غير مسافات أو منفذ أو http://")

    fun isValid(raw: String): Boolean {
        val host = raw.trim()
        if (host.isEmpty() || host.length > 253) return false
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) return false
        // عنوان IP لا يصلح server_name في وضع المضيف SNI
        if (host.all { it.isDigit() || it == '.' }) return false
        return host.split('.').all { label ->
            label.length in 1..63 &&
                !label.startsWith("-") && !label.endsWith("-") &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }

    fun requireValid(raw: String) {
        require(isValid(raw)) { ERROR }
    }

    /**
     * تطبيع SNI لصيغة ASCII التي تُرسل فعلاً في ClientHello:
     * قص مسافات، أحرف صغيرة، IDNA للملصقات اليونيكود، وحذف
     * نقطة أخيرة. null إن لم يكن اسم نطاق صالحاً (IP/مسافات/…).
     * بدونه كانت قيمة صالحة بأحرف كبيرة أو يونيكود تُرفض عند
     * مقارنة asciiName الحرفية في النقل.
     */
    fun normalize(raw: String): String? {
        val trimmed = raw.trim().trimEnd('.').lowercase()
        if (!isValid(trimmed)) return null
        val ascii = runCatching {
            trimmed.split('.').joinToString(".") { label ->
                java.net.IDN.toASCII(label)
            }
        }.getOrNull() ?: return null
        return ascii.takeIf { isValid(it) }
    }
}
