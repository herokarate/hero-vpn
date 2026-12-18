package com.auravpn.app.openvpn

import com.auravpn.app.ui.L10n

/**
 * تنقية ملف .ovpn قبل تمريره لعملية OpenVPN (منطق نقي بلا Android، قابل
 * للاختبار على JVM). Hero VPN GPL-3.0.
 *
 * القواعد:
 * - التوجيهات التنفيذية/الإدارية (script-security, up, down, plugin,
 *   management, ...) تُرفض برسالة عربية لا تحتوي أي قيمة من الملف.
 * - الشهادات/المفاتيح يجب أن تكون inline ‏(<ca>...</ca> إلخ)؛ أي إشارة
 *   لملف خارجي تُرفض.
 * - توجيهات يتحكم بها المحرك (dev, verb, management, daemon, log, status)
 *   تُحذف من نسخة الاتصال ويحقن المحرك قيمه بعدها.
 * - auth-user-pass مع وسيط ملف تتحول لصيغة مجردة: بيانات الاعتماد تأتي
 *   من البروفايل عبر management interface، لا من ملف على القرص.
 * - كتل <connection> تُنقّى توجيهاتها بنفس القواعد.
 *
 * لا تُعدَّل النسخة المحفوظة في البروفايل أبداً؛ هذه نسخة الاتصال فقط.
 */
object OpenVpnConfigSanitizer {

    data class Result(
        /** نص config المنقّى (بدون ترويسة management وبدون ذيل المحرك). */
        val config: String,
        val needsUsernamePassword: Boolean,
        val hasInlineCa: Boolean,
        val isStaticKey: Boolean,
        val hasClientDirective: Boolean,
        val remoteHost: String,
        val remotePort: Int,
        val protocol: String,
        /** الملف يضبط ping/ping-restart/keepalive بنفسه. */
        val hasPingConfig: Boolean = false,
        /** الملف يطلب رمز تحقق static-challenge (2FA) وقت الاتصال. */
        val hasStaticChallenge: Boolean = false
    )

    private val FORBIDDEN = setOf(
        "script-security", "up", "down", "route-up", "route-pre-down",
        "ipchange", "plugin", "auth-user-pass-verify", "client-connect",
        "client-disconnect", "learn-address", "tls-verify", "askpass",
        "keying-material-exporter", "config", "cd", "chroot", "tmp-dir",
        "writepid", "pkcs11-providers", "pkcs11-id", "engine",
        "cryptoapicert", "show-ciphers", "show-digests", "show-engines",
        "show-curves", "show-tls", "genkey", "mktun", "rmtun",
        "management-external-key", "management-external-cert",
        "auth-token-user", "providers", "keying-material-exporter-label",
        "dns-updown", "route-updown", "client-updown", "tls-crypt-v2-verify"
    )

    /** توجيهات ملفات: تُقبل فقط ككتل inline. */
    private val FILE_DIRECTIVES = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "pkcs12", "extra-certs", "crl-verify", "dh", "secret"
    )

    private val INLINE_BLOCKS = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "extra-certs", "secret", "http-proxy-user-pass", "connection",
        "pkcs12", "auth-user-pass"
    )

    /** توجيهات يحقنها المحرك بنفسه؛ تُحذف من نسخة المستخدم. */
    private val ENGINE_OWNED = setOf(
        "management", "management-client", "management-query-passwords",
        "management-hold", "management-query-proxy", "management-signal",
        "management-up-down", "management-log-cache", "management-forget-disconnect",
        "daemon", "log", "log-append", "status", "verb", "mute",
        "machine-readable-output", "dev", "dev-type", "dev-node",
        "persist-tun", "persist-key", "auth-nocache", "auth-retry",
        "resolv-retry", "connect-retry", "connect-retry-max", "connect-timeout",
        "ifconfig-nowarn", "allow-recursive-routing"
    )

    fun sanitize(raw: String): Result {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        require(text.isNotEmpty()) { L10n.t("ملف OpenVPN فارغ") }
        require(text.length <= 512 * 1024) { L10n.t("ملف OpenVPN كبير أكثر من اللازم") }
        require(!text.contains('\u0000')) { L10n.t("هذا ليس ملف OpenVPN نصياً صالحاً") }

        val out = mutableListOf<String>()
        var remoteHost = ""
        var remotePort = 1194
        var protocol = "udp"
        var needsAuth = false
        var hasClient = false
        var hasPing = false
        var hasStaticChallenge = false
        val inlineSeen = mutableSetOf<String>()
        var inlineBlock: String? = null
        // كتلة بيانات الدخول inline تُحذف من نسخة المحرك: البيانات
        // تأتي من حقلي البروفايل عبر واجهة الإدارة، لا من الملف
        var suppressBlock = false
        var inConnection = false

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (inlineBlock != null) {
                if (!suppressBlock) out.add(rawLine)
                if (line.equals("</$inlineBlock>", ignoreCase = true)) {
                    inlineBlock = null
                    suppressBlock = false
                }
                continue
            }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue

            if (line.startsWith("<") && line.endsWith(">") && !line.startsWith("</")) {
                val tag = line.substring(1, line.length - 1).trim().lowercase()
                require(tag in INLINE_BLOCKS) {
                    L10n.t("ملف OpenVPN يحتوي كتلة مضمّنة غير مدعومة")
                }
                if (tag == "auth-user-pass") {
                    needsAuth = true
                    inlineSeen += tag
                    inlineBlock = tag
                    suppressBlock = true
                    out.add("auth-user-pass")
                } else if (tag == "connection") {
                    out.add(line)
                    inConnection = true
                } else {
                    out.add(line)
                    inlineSeen += tag
                    inlineBlock = tag
                }
                continue
            }
            if (line.equals("</connection>", ignoreCase = true)) {
                require(inConnection) { L10n.t("ملف OpenVPN غير صالح: كتلة connection غير متوازنة") }
                inConnection = false
                out.add(line)
                continue
            }

            val parts = splitDirective(line)
            if (parts.isEmpty()) continue
            val directive = parts[0].lowercase().removePrefix("--")
            val args = parts.drop(1)

            require(directive !in FORBIDDEN) {
                L10n.t("ملف OpenVPN يحتوي توجيهاً تنفيذياً أو إدارياً غير مسموح به أمنياً في Hero VPN")
            }
            if (directive in ENGINE_OWNED) {
                if (directive == "dev" || directive == "dev-type") {
                    val dev = args.firstOrNull()?.lowercase().orEmpty()
                    require(!dev.startsWith("tap")) {
                        L10n.t("ملفات OpenVPN بنمط TAP غير مدعومة على أندرويد؛ المطلوب dev tun")
                    }
                }
                continue
            }
            require(directive !in FILE_DIRECTIVES) {
                L10n.t("ملف OpenVPN يشير إلى ملف شهادة/مفتاح خارجي غير مضمّن. ") +
                    L10n.t("اطلب من مزوّدك ملف .ovpn واحداً بالشهادات مضمّنة inline.")
            }

            when (directive) {
                "ping", "ping-restart", "ping-exit", "keepalive" -> hasPing = true
                "client", "tls-client" -> hasClient = true
                "pull" -> hasClient = true
                "remote" -> {
                    require(args.isNotEmpty()) { L10n.t("ملف OpenVPN غير صالح: سطر remote ناقص") }
                    if (remoteHost.isEmpty()) {
                        remoteHost = args[0]
                        args.getOrNull(1)?.toIntOrNull()?.let { remotePort = it }
                        args.getOrNull(2)?.lowercase()?.let {
                            if (it.startsWith("tcp")) protocol = "tcp"
                            else if (it.startsWith("udp")) protocol = "udp"
                        }
                    }
                }
                "proto" -> {
                    val value = args.firstOrNull()?.lowercase().orEmpty()
                    protocol = when {
                        value.startsWith("tcp") -> "tcp"
                        value.startsWith("udp") -> "udp"
                        else -> throw IllegalArgumentException(
                            L10n.t("ملف OpenVPN يطلب بروتوكول نقل غير مدعوم؛ المدعوم UDP وTCP")
                        )
                    }
                }
                "auth-user-pass" -> {
                    needsAuth = true
                    out.add("auth-user-pass")
                    continue
                }
                "static-challenge" -> {
                    // يمر كما هو للمحرك؛ الرمز يُطلب عبر management
                    needsAuth = true
                    hasStaticChallenge = true
                }
                "http-proxy", "socks-proxy" -> {
                    // host port فقط؛ ملف اعتماد وكيل خارجي مرفوض
                    require(args.size <= 2) {
                        L10n.t("ملف OpenVPN يطلب ملف اعتماد وكيل خارجي غير مدعوم")
                    }
                }
            }
            out.add(line)
        }
        require(inlineBlock == null) { L10n.t("ملف OpenVPN غير صالح: كتلة مضمّنة غير مغلقة") }
        require(!inConnection) { L10n.t("ملف OpenVPN غير صالح: كتلة connection غير مغلقة") }
        require(remoteHost.isNotBlank()) { L10n.t("ملف OpenVPN ناقص: لا يوجد سيرفر remote") }
        require(remoteHost.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("ملف OpenVPN غير صالح: عنوان السيرفر يحتوي أحرفاً غير صالحة")
        }
        require(remotePort in 1..65535) {
            L10n.t("ملف OpenVPN غير صالح: بورت السيرفر خارج المدى 1..65535")
        }
        val staticKey = "secret" in inlineSeen && "ca" !in inlineSeen
        require(staticKey || "ca" in inlineSeen) {
            L10n.t("ملف OpenVPN ناقص: شهادة CA غير مضمّنة inline. اطلب ملفاً واحداً كاملاً من مزوّدك.")
        }
        return Result(
            config = out.joinToString("\n"),
            needsUsernamePassword = needsAuth,
            hasInlineCa = "ca" in inlineSeen,
            isStaticKey = staticKey,
            hasClientDirective = hasClient,
            remoteHost = remoteHost,
            remotePort = remotePort,
            protocol = protocol,
            hasPingConfig = hasPing,
            hasStaticChallenge = hasStaticChallenge
        )
    }

    /** تقسيم سطر توجيه مع احترام علامات الاقتباس البسيطة. */
    internal fun splitDirective(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        for (c in line) {
            when {
                quote != null -> {
                    if (c == quote) quote = null else current.append(c)
                }
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        result += current.toString()
                        current.clear()
                    }
                }
                else -> current.append(c)
            }
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }

    /** تهريب قيمة لأمر management ‏(username/password) كما يتوقع OpenVPN. */
    fun escapeManagementValue(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
        val needsQuotes = escaped != value || escaped.isEmpty() ||
            escaped.any { it.isWhitespace() || it == '#' || it == ';' || it == '\'' }
        return if (needsQuotes) "\"$escaped\"" else escaped
    }
}
