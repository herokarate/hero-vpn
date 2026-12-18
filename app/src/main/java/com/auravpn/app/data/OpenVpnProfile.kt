package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import java.util.UUID

/**
 * بروفايل OpenVPN: نص ملف .ovpn كما استُورد + اسم مستخدم/كلمة مرور
 * اختيارية (إن طلبها السيرفر). يحتوي أسراراً — لا يُسجَّل في اللوغ أبداً،
 * ويُحفظ مشفّراً في OpenVpnProfileStore.
 */
data class OpenVpnProfile(
    val id: String,
    val name: String,
    val config: String,
    val username: String = "",
    val password: String = "",
    val dns: List<String> = listOf("1.1.1.1", "9.9.9.9"),
    /**
     * توافق TLS قديم فقط (TLS 1.0/شهادة قديمة، كخوادم SoftEther
     * التطوعية التي يرفضها OpenSSL الحديث افتراضياً): يُحقن وقت
     * الاتصال داخل المحرك، ولا يُكتب في config المحفوظ/المصدَّر.
     * التشفير والتحقق من CA يبقيان كما هما.
     * علم مستقل عن [freeSource]: خادم المستخدم القديم قد يحتاجه
     * دون أن يصبح «مجانياً» بمهلات قصيرة وحذف تلقائي.
     */
    val legacyTlsCompat: Boolean = false,
    /**
     * جاء من قائمة خوادم مجانية عامة (VPN Gate): مهلات اتصال
     * قصيرة مع انتقال تلقائي، وتسجيل نتيجة الفحص، وقابلية
     * تنظيف التراكم التلقائي. مستقل عن [legacyTlsCompat] الذي
     * يخص خفض TLS وحده؛ تعديل نص config يزيل العلمين معاً
     * (انظر ProfileEdit) حتى لا يعيش سلوك المجاني على خادم خاص.
     */
    val freeSource: Boolean = false
) {
    fun parsed(): OpenVpnConfigInfo = OpenVpnConfigParser.parse(config)

    val summary: String
        get() = runCatching { parsed().summary }.getOrDefault(L10n.t("ملف OpenVPN غير صالح"))

    fun validate() {
        parsed()
        require(username.none { it.isISOControl() } && password.none { it.isISOControl() }) {
            L10n.t("بيانات اعتماد OpenVPN تحتوي أحرفاً غير صالحة")
        }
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
            "config" to config,
            "username" to username,
            "password" to password,
            "dns" to dns,
            "legacyTlsCompat" to legacyTlsCompat,
            "freeSource" to freeSource
        )
    )

    companion object {
        const val TYPE = "hero-openvpn"

        fun hasLegacyTlsMarker(config: String): Boolean =
            OpenVpnConfigParser.hasLegacyCompatMarker(config)

        /** نص محفوظ نظيف: بلا بيانات inline وبلا وسيط ملف وبلا توافق قديم. */
        fun normalizeConfigText(config: String): String =
            OpenVpnConfigParser.stripLegacyCompatMarker(
                OpenVpnConfigParser.stripInlineCredentials(config)
            ).trim()

        fun fromConfig(name: String, config: String): OpenVpnProfile {
            val info = OpenVpnConfigParser.parse(config)
            val legacy = OpenVpnConfigParser.hasLegacyCompatMarker(config)
            // بيانات دخول inline ‏(<auth-user-pass>) تُنقل لحقليها
            // المشفرين وتُزال من نص الـ config حتى لا تتكرر؛ التصدير
            // يعيد تضمينها فقط إن طلب المستخدم صراحة
            return OpenVpnProfile(
                id = UUID.randomUUID().toString(),
                name = name.trim().ifEmpty { info.suggestedName },
                config = normalizeConfigText(config),
                // علامة التوافق في ملف مستورَد تعني خفض TLS فقط؛
                // الاستيراد اليدوي بروفايل خاص لا «مجاني» حتى لو
                // حمل العلامة. مصدر مجاني حقيقي يعلّم freeSource
                // صراحة (FreeOpenVpnServer.toProfile)
                legacyTlsCompat = legacy,
                username = info.inlineUsername,
                password = info.inlinePassword
            )
        }

        /** أخطاء عربية لا تحتوي أي قيمة من المدخلات. */
        fun parse(json: String): OpenVpnProfile {
            val root = JsonMini.parse(json) as? Map<*, *>
                ?: throw IllegalArgumentException(L10n.t("بروفايل OpenVPN يجب أن يكون كائن JSON"))
            @Suppress("UNCHECKED_CAST")
            val obj = root as Map<String, Any?>
            when (obj["type"]) {
                null, TYPE -> Unit
                else -> throw IllegalArgumentException(L10n.t("نوع البروفايل غير مدعوم في وضع OpenVPN"))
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
            val rawConfig = str("config")
            val legacy = (obj["legacyTlsCompat"] as? Boolean) == true ||
                OpenVpnConfigParser.hasLegacyCompatMarker(rawConfig)
            // ترحيل ما قبل فصل العلمين: غياب حقل freeSource يعني
            // بيانات قديمة كان فيها legacyTlsCompat يقوم بالدورين
            // معاً، فالمجاني القديم يبقى مجانياً + توافقاً قديماً
            // كما كان بالضبط حتى يعدّله المستخدم. وجود الحقل
            // (حتى false) يُحترم كما هو فلا يعود العلم بعد إزالته
            val freeSource = (obj["freeSource"] as? Boolean) ?: legacy
            val profile = OpenVpnProfile(
                id = str("id").trim().ifEmpty {
                    throw IllegalArgumentException(L10n.t("حقل id فارغ"))
                },
                name = str("name"),
                // بروفايلات مجانية قديمة حملت التوافق داخل النص:
                // يُنقل للعلم ويُزال من النص عند أول قراءة/حفظ
                config = normalizeConfigText(rawConfig),
                legacyTlsCompat = legacy,
                freeSource = freeSource,
                username = (obj["username"] as? String) ?: "",
                password = (obj["password"] as? String) ?: "",
                dns = dns
            )
            profile.validate()
            return profile
        }
    }
}

/** معلومات مستخرجة من ملف .ovpn للعرض والاتصال الذكي، بلا أي أسرار. */
data class OpenVpnConfigInfo(
    val remoteHost: String,
    val remotePort: Int,
    val protocol: String,
    val needsUsernamePassword: Boolean,
    val hasInlineCa: Boolean,
    /** بيانات دخول من كتلة <auth-user-pass> inline إن وُجدت؛ أسرار لا تُسجَّل. */
    val inlineUsername: String = "",
    val inlinePassword: String = ""
) {
    val summary: String
        get() = "OpenVPN · $remoteHost:$remotePort · ${protocol.uppercase()}" +
            if (needsUsernamePassword) L10n.t(" · اسم مستخدم/كلمة مرور") else ""
    val suggestedName: String get() = "OpenVPN $remoteHost"
}

/**
 * تحقق من ملف .ovpn قبل الحفظ: يجب أن يكون عميلاً (client/dev tun/remote)،
 * والشهادات/المفاتيح مضمّنة inline، ودون أي توجيهات تنفيذية أو ملفات
 * خارجية (script-security/up/down/plugin/management ومسارات ملفات).
 * الرفض برسائل عربية لا تحتوي قيماً من الملف.
 */
object OpenVpnConfigParser {

    private val FORBIDDEN = setOf(
        "script-security", "up", "down", "route-up", "route-pre-down",
        "ipchange", "plugin", "management", "management-client",
        "auth-user-pass-verify", "client-connect", "client-disconnect",
        "learn-address", "tls-verify", "askpass", "keying-material-exporter"
    )
    /** توجيهات تشير لملفات خارجية؛ تُقبل فقط بصيغة inline <...> </...>. */
    private val FILE_DIRECTIVES = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "pkcs12", "extra-certs", "crl-verify", "dh", "secret"
    )
    private val INLINE_BLOCKS = setOf(
        "ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2",
        "extra-certs", "pkcs12", "secret", "auth-user-pass",
        "http-proxy-user-pass"
    )

    private const val LEGACY_MARKER =
        "# Hero VPN: VPN Gate legacy TLS compatibility"

    fun hasLegacyCompatMarker(config: String): Boolean =
        config.lineSequence().any { it.trim() == LEGACY_MARKER }

    /** إزالة كتلة توافق Hero القديمة من النص (العلم يحملها الآن). */
    fun stripLegacyCompatMarker(config: String): String {
        if (!hasLegacyCompatMarker(config)) return config
        val out = mutableListOf<String>()
        var inLegacy = false
        for (rawLine in config.lineSequence()) {
            val line = rawLine.trim()
            if (line == LEGACY_MARKER) {
                inLegacy = true
                continue
            }
            if (inLegacy && (line == "tls-version-min 1.0" ||
                    line == "tls-cipher DEFAULT:@SECLEVEL=0")
            ) {
                continue
            }
            inLegacy = false
            out += rawLine
        }
        return out.joinToString("\n")
    }

    /**
     * يزيل كتلة <auth-user-pass> inline (بيانات دخول) من النص،
     * ويبقي توجيه auth-user-pass المجرد حتى يطلب المستقبِل/المحرك
     * البيانات بدل قراءتها من الملف. بلا كتلة يعيد النص كما هو.
     */
    fun stripInlineCredentials(raw: String): String {
        val out = mutableListOf<String>()
        var inCredentials = false
        var hadCredentials = false
        var hasDirective = false
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (inCredentials) {
                if (line.equals("</auth-user-pass>", ignoreCase = true)) {
                    inCredentials = false
                }
                continue
            }
            if (line.equals("<auth-user-pass>", ignoreCase = true)) {
                inCredentials = true
                hadCredentials = true
                continue
            }
            if (line.lowercase().startsWith("auth-user-pass") &&
                !line.startsWith("<")
            ) {
                hasDirective = true
                // وسيط ملف خارجي لا يعيش في النص المحفوظ/المصدَّر:
                // البيانات من حقلي البروفايل عبر management فقط
                out.add("auth-user-pass")
                continue
            }
            out.add(rawLine)
        }
        val text = out.joinToString("\n").trim()
        return if (hadCredentials && !hasDirective) {
            text + "\n\nauth-user-pass"
        } else {
            text
        }
    }

    fun parse(raw: String): OpenVpnConfigInfo {
        val text = raw.trim()
        require(text.isNotEmpty()) { L10n.t("ملف OpenVPN فارغ") }
        require(text.length <= 512 * 1024) { L10n.t("ملف OpenVPN كبير أكثر من اللازم") }
        require(!text.contains('\u0000')) { L10n.t("هذا ليس ملف OpenVPN نصياً صالحاً") }

        var remoteHost = ""
        var remotePort = 1194
        var protocol = "udp"
        var isClient = false
        var devTun = false
        var needsAuth = false
        val inlineSeen = mutableSetOf<String>()
        var inlineBlock: String? = null
        val credentialLines = mutableListOf<String>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (inlineBlock != null) {
                if (line.equals("</$inlineBlock>", ignoreCase = true)) {
                    inlineBlock = null
                } else if (inlineBlock == "auth-user-pass") {
                    credentialLines.add(rawLine.trimEnd('\r'))
                }
                continue
            }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.equals("<connection>", ignoreCase = true)) {
                // توجيهات داخلها (remote/proto) تُحلَّل كالمعتاد
                continue
            }
            if (line.equals("</connection>", ignoreCase = true)) continue
            if (line.startsWith("<") && line.endsWith(">") && !line.startsWith("</")) {
                val tag = line.substring(1, line.length - 1).trim().lowercase()
                require(tag in INLINE_BLOCKS) {
                    L10n.t("ملف OpenVPN يحتوي كتلة مضمّنة غير مدعومة")
                }
                inlineSeen += tag
                inlineBlock = tag
                if (tag == "auth-user-pass") needsAuth = true
                continue
            }
            val parts = splitDirective(line)
            if (parts.isEmpty()) continue
            val directive = parts[0].lowercase().removePrefix("--")
            val args = parts.drop(1)
            require(directive !in FORBIDDEN) {
                L10n.t("ملف OpenVPN يحتوي توجيهاً تنفيذياً أو إدارياً غير مسموح به أمنياً في Hero VPN")
            }
            when (directive) {
                "client" -> isClient = true
                "tls-client" -> isClient = true
                "pull" -> isClient = true
                "dev-type" -> {
                    val dev = args.firstOrNull()?.lowercase().orEmpty()
                    require(!dev.startsWith("tap")) {
                        L10n.t("ملفات OpenVPN بنمط TAP غير مدعومة على أندرويد؛ المطلوب dev tun")
                    }
                    if (dev.startsWith("tun")) devTun = true
                }
                "dev" -> {
                    val dev = args.firstOrNull()?.lowercase().orEmpty()
                    require(!dev.startsWith("tap")) {
                        L10n.t("ملفات OpenVPN بنمط TAP غير مدعومة على أندرويد؛ المطلوب dev tun")
                    }
                    if (dev.startsWith("tun")) devTun = true
                }
                "remote" -> {
                    if (remoteHost.isEmpty() && args.isNotEmpty()) {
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
                    // وسيط ملف خارجي يُحوَّل لصيغة مجردة في المنقّي:
                    // البيانات تأتي من حقلي البروفايل عبر management
                    needsAuth = true
                }
                "static-challenge" -> {
                    // تحقق بخطوتين: يحتاج اسم مستخدم/كلمة مرور
                    // أولاً، والرمز يُطلب من المستخدم وقت الاتصال
                    needsAuth = true
                }
                in FILE_DIRECTIVES -> {
                    // tls-auth قد يحمل اتجاه مفتاح رقمياً فقط مع inline،
                    // لكن أي مسار ملف خارجي مرفوض: الشهادات يجب أن تكون مضمّنة
                    throw IllegalArgumentException(
                        L10n.t("ملف OpenVPN يشير إلى ملف شهادة/مفتاح خارجي غير مضمّن. ") +
                            L10n.t("اطلب من مزوّدك ملف .ovpn واحداً بالشهادات مضمّنة inline.")
                    )
                }
            }
        }
        require(inlineBlock == null) { L10n.t("ملف OpenVPN غير صالح: كتلة مضمّنة غير مغلقة") }
        // client/dev tun غائبان مقبولان: المحرك يحقن client عند
        // الحاجة ويفرض dev tun دائماً (ملفات pull فقط شائعة)
        @Suppress("UNUSED_EXPRESSION") isClient
        @Suppress("UNUSED_EXPRESSION") devTun
        require(remoteHost.isNotBlank()) {
            L10n.t("ملف OpenVPN ناقص: لا يوجد سيرفر remote")
        }
        require(remoteHost.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("ملف OpenVPN غير صالح: عنوان السيرفر يحتوي أحرفاً غير صالحة")
        }
        require(remotePort in 1..65535) {
            L10n.t("ملف OpenVPN غير صالح: بورت السيرفر خارج المدى 1..65535")
        }
        val staticKey = "secret" in inlineSeen && "ca" !in inlineSeen
        require(staticKey || "ca" in inlineSeen) {
            L10n.t("ملف OpenVPN ناقص: شهادة CA غير مضمّنة inline. ") +
                L10n.t("اطلب ملفاً واحداً كاملاً من مزوّدك.")
        }
        return OpenVpnConfigInfo(
            remoteHost = remoteHost,
            remotePort = remotePort,
            protocol = protocol,
            needsUsernamePassword = needsAuth,
            hasInlineCa = "ca" in inlineSeen,
            inlineUsername = credentialLines.getOrNull(0)?.trim().orEmpty(),
            inlinePassword = credentialLines.getOrNull(1).orEmpty()
        )
    }

    /** تقسيم سطر توجيه مع احترام علامات الاقتباس البسيطة. */
    private fun splitDirective(line: String): List<String> {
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
}
