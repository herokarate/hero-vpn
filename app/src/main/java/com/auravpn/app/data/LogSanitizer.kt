package com.auravpn.app.data

/**
 * تنقية أسطر السجل قبل العرض/المشاركة: تقنيع كلمات المرور وUUID وروابط
 * vmess/vless/trojan/ss/hysteria2/tuic والمفاتيح الخاصة وأي token/password/secret=...
 * وأشباهها بـ "***"، مع إبقاء بقية السطر (المرحلة، المضيف، الخطأ) مفيداً
 * للتشخيص. عدد الأسطر وترتيبها لا يتغيران.
 */
object LogSanitizer {

    private const val MASK = "***"

    // روابط بروتوكولات Xray كاملة (تحمل UUID/كلمة مرور في داخلها)
    private val LINK_REGEX =
        Regex("""(?i)\b(vmess|vless|trojan|ss|hysteria2|hy2|tuic)://[^\s"'<>]+""")

    // بيانات اعتماد داخل أي رابط: scheme://user:pass@host
    private val URL_CREDENTIALS_REGEX =
        Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)[^\s/@:]+:[^\s/@]+@""")

    // كتل PEM للمفاتيح الخاصة (متعددة الأسطر)
    private val PEM_BEGIN_REGEX =
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----""")
    private val PEM_END_REGEX =
        Regex("""-----END [A-Z0-9 ]*PRIVATE KEY-----""")

    // JWT: eyJ.... .... ....
    private val JWT_REGEX =
        Regex("""\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")

    private val UUID_REGEX = Regex(
        """(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b"""
    )

    // مفتاح base64 ‏44 حرفاً ينتهي بـ = — خاصاً كان أو عاماً
    private val WG_KEY_REGEX = Regex("""\b[A-Za-z0-9+/]{43}=(?![A-Za-z0-9+/=])""")

    // Authorization: Bearer/Basic <قيمة>
    private val BEARER_REGEX =
        Regex("""(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]+""")

    // مفاتيح حساسة بصيغة key=value أو key: value أو "key": "value"
    private val SECRET_KV_REGEX = Regex(
        """(?i)(["']?)\b(password|passwd|pwd|passphrase|token|access[_-]?token|""" +
            """refresh[_-]?token|secret|client[_-]?secret|api[_-]?key|auth|""" +
            """authorization|credential|credentials|session|private[_-]?key|""" +
            """preshared[_-]?key|username|user)\b\1(\s*[:=]\s*)""" +
            // لا تبتلع كلمة Bearer/Basic نفسها؛ قيمتها قُنّعت قبلاً بـ BEARER_REGEX
            """(?!(?i:bearer|basic)\b)(?:"[^"]*"|'[^']*'|[^\s,;}\]]+)"""
    )

    // سلسلة طويلة بلا فواصل تشبه token/مفتاحاً (احتياط أخير)
    private val LONG_TOKEN_REGEX = Regex("""\b[A-Za-z0-9+/=_-]{48,}\b""")

    fun sanitizeLog(lines: List<String>): List<String> {
        var inPemBlock = false
        return lines.map { line ->
            when {
                inPemBlock -> {
                    if (PEM_END_REGEX.containsMatchIn(line)) inPemBlock = false
                    MASK
                }
                PEM_BEGIN_REGEX.containsMatchIn(line) -> {
                    if (!PEM_END_REGEX.containsMatchIn(line)) inPemBlock = true
                    PEM_BEGIN_REGEX.replace(line, "-----BEGIN PRIVATE KEY----- $MASK")
                }
                else -> sanitizeLine(line)
            }
        }
    }

    fun sanitizeLine(line: String): String {
        var out = line
        out = LINK_REGEX.replace(out) { "${it.groupValues[1].lowercase()}://$MASK" }
        out = URL_CREDENTIALS_REGEX.replace(out) { "${it.groupValues[1]}$MASK@" }
        out = JWT_REGEX.replace(out, MASK)
        out = BEARER_REGEX.replace(out) { "${it.groupValues[1]} $MASK" }
        out = SECRET_KV_REGEX.replace(out) {
            "${it.groupValues[1]}${it.groupValues[2]}${it.groupValues[1]}" +
                "${it.groupValues[3]}$MASK"
        }
        out = UUID_REGEX.replace(out, MASK)
        out = WG_KEY_REGEX.replace(out, MASK)
        out = LONG_TOKEN_REGEX.replace(out, MASK)
        return out
    }
}

/** اختصار على مستوى الحزمة: انظر [LogSanitizer.sanitizeLog]. */
fun sanitizeLog(lines: List<String>): List<String> = LogSanitizer.sanitizeLog(lines)
