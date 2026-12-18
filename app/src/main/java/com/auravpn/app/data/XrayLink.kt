package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import java.util.Base64

enum class XrayProtocol(val label: String, val outboundType: String) {
    VMESS("VMess", "vmess"),
    VLESS("VLESS", "vless"),
    TROJAN("Trojan", "trojan"),
    SHADOWSOCKS("Shadowsocks", "shadowsocks"),
    HYSTERIA2("Hysteria2", "hysteria"),
    TUIC("TUIC", "tuic")
}

/**
 * رابط مشاركة محلَّل (vmess/vless/trojan/ss/hysteria2). يحتوي بيانات اعتماد:
 * لا يُسجَّل في اللوغ ولا تظهر قيمه في رسائل الأخطاء أبداً.
 */
data class XrayLink(
    val protocol: XrayProtocol,
    val name: String,
    val host: String,
    val port: Int,
    /** UUID لـ VMess/VLESS، كلمة مرور Trojan/Shadowsocks، أو auth ‏Hysteria2 */
    val credential: String,
    val alterId: Int = 0,
    /** scy في VMess أو method في Shadowsocks */
    val cipher: String = "",
    val encryption: String = "none",
    val flow: String = "",
    val network: String = "tcp",
    val headerType: String = "",
    val hostHeader: String = "",
    val path: String = "",
    val security: String = "none",
    val sni: String = "",
    val alpn: List<String> = emptyList(),
    val fingerprint: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val serviceName: String = "",
    val mode: String = "",
    /** كلمة مرور obfs ‏salamander في Hysteria2 (فارغة = بلا obfs) */
    val obfsPassword: String = "",
    /** بصمة شهادة SHA-256 hex مثبّتة (pinSHA256) — ليست سراً لكن لا تُسجَّل */
    val pinnedPeerCertSha256: String = "",
    /** مواصفة منافذ القفز في Hysteria2 مثل "20000-50000" أو "123,5000-6000" */
    val portHopping: String = "",
    /** كلمة مرور TUIC (credential يحمل UUID) */
    val tuicPassword: String = "",
    /** متحكم ازدحام TUIC: bbr أو cubic أو new_reno */
    val congestionControl: String = "",
    /** وضع ترحيل UDP في TUIC: native أو quic */
    val udpRelayMode: String = "",
    /** تجاوز التحقق من الشهادة في TUIC — مقبول بتحذير ظاهر للمستخدم */
    val allowInsecure: Boolean = false,
    /** تعطيل SNI في TUIC */
    val disableSni: Boolean = false
) {
    /**
     * مفتاح تكرار دلالي: كل حقول الاتصال دون الاسم، مع تطبيع
     * حالة المضيف وترتيب ALPN. رابطان بنفس المفتاح هما نفس
     * الاتصال ولو اختلف الاسم أو ترتيب المعاملات أو صيغة
     * base64. يحتوي بيانات اعتماد: للذاكرة فقط، لا يُسجَّل أبداً.
     */
    fun canonicalKey(): String = listOf(
        protocol.name,
        host.lowercase(),
        port.toString(),
        credential,
        alterId.toString(),
        cipher.lowercase(),
        encryption.lowercase(),
        flow,
        network.lowercase(),
        headerType.lowercase(),
        hostHeader.lowercase(),
        path,
        security.lowercase(),
        sni.lowercase(),
        alpn.map { it.lowercase() }.sorted().joinToString(","),
        fingerprint.lowercase(),
        publicKey,
        shortId.lowercase(),
        spiderX,
        serviceName,
        mode.lowercase(),
        obfsPassword,
        pinnedPeerCertSha256.lowercase(),
        portHopping,
        tuicPassword,
        congestionControl.lowercase(),
        udpRelayMode.lowercase(),
        allowInsecure.toString(),
        disableSni.toString()
    ).joinToString("\u0001")

    val summary: String
        get() = if (protocol == XrayProtocol.HYSTERIA2) {
            "${protocol.label} · $host:${portHopping.ifEmpty { port.toString() }} · QUIC" +
                if (obfsPassword.isNotEmpty()) " · Salamander" else ""
        } else if (protocol == XrayProtocol.TUIC) {
            "${protocol.label} · $host:$port · QUIC" +
                if (allowInsecure) L10n.t(" · ⚠ بلا تحقق شهادة") else ""
        } else {
            "${protocol.label} · $host:$port · ${network.uppercase()}" +
                if (security != "none") " · ${security.uppercase()}" else ""
        }
}

data class XrayImportResult(val links: List<XrayLink>, val failedCount: Int)

/**
 * محللات روابط نقية (بلا Android) قابلة لاختبار الوحدة.
 * كل الرفض برسائل عربية لا تحتوي أي جزء من الرابط أو بيانات الاعتماد.
 */
object XrayLinkParser {

    private val UUID_RE = Regex(
        "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
    )
    private val NETWORKS = setOf(
        "tcp", "ws", "grpc", "xhttp", "kcp", "httpupgrade", "http"
    )
    private val SS_METHODS = setOf(
        "aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305",
        "xchacha20-ietf-poly1305", "none", "plain",
        "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305"
    )

    val ALLOW_INSECURE_MESSAGE = L10n.t("هذا الرابط يطلب allowInsecure (تجاوز التحقق من شهادة TLS)، والنواة الحديثة ") +
            L10n.t("أزالت هذا الخيار لأنه غير آمن. اطلب من مزوّدك رابطاً بشهادة صالحة وSNI صحيح.")

    fun parse(raw: String): XrayLink {
        val link = raw.trim()
        require(link.isNotEmpty()) { L10n.t("الرابط فارغ") }
        require(link.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("الرابط يحتوي مسافات أو أحرفاً غير صالحة — انسخه كاملاً كما هو")
        }
        val schemeEnd = link.indexOf("://")
        require(schemeEnd > 0) {
            L10n.t("صيغة غير معروفة. المتوقع رابط يبدأ بـ vmess:// أو vless:// أو trojan:// أو ss:// أو hysteria2://")
        }
        return when (link.substring(0, schemeEnd).lowercase()) {
            "vmess" -> parseVmess(link.substring(schemeEnd + 3))
            "vless" -> parseVless(link.substring(schemeEnd + 3))
            "trojan" -> parseTrojan(link.substring(schemeEnd + 3))
            "ss" -> parseShadowsocks(link.substring(schemeEnd + 3))
            "hysteria2", "hy2" -> parseHysteria2(link.substring(schemeEnd + 3))
            "tuic" -> parseTuic(link.substring(schemeEnd + 3))
            else -> throw IllegalArgumentException(
                L10n.t("بروتوكول غير مدعوم في هذا الوضع. المدعوم: VMess وVLESS وTrojan وShadowsocks وHysteria2 وTUIC.")
            )
        }
    }

    /**
     * استيراد نص قد يحتوي رابطاً واحداً أو عدة روابط بأسطر،
     * أو اشتراكاً كاملاً مشفّراً بـ base64 (نص الروابط بأسطر).
     */
    fun parseMany(text: String): XrayImportResult {
        var candidates = text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() }.toList()
        if (candidates.none { it.contains("://") }) {
            val decoded = runCatching {
                String(decodeBase64(text.trim().replace(Regex("\\s"), "")), Charsets.UTF_8)
            }.getOrNull()
            if (decoded != null && decoded.contains("://")) {
                candidates = decoded.lineSequence().map { it.trim() }
                    .filter { it.isNotEmpty() }.toList()
            }
        }
        require(candidates.isNotEmpty()) { L10n.t("لا يوجد أي رابط في النص الملصق") }
        val links = mutableListOf<XrayLink>()
        var failed = 0
        var firstError: String? = null
        for (candidate in candidates) {
            try {
                links.add(parse(candidate))
            } catch (e: IllegalArgumentException) {
                failed++
                if (firstError == null) firstError = e.message
            }
        }
        if (links.isEmpty()) {
            throw IllegalArgumentException(firstError ?: L10n.t("لا يوجد رابط صالح في النص"))
        }
        return XrayImportResult(links, failed)
    }

    // ---------- VMess ----------

    private fun parseVmess(body: String): XrayLink {
        // بعض الروابط تحمل #اسم بعد الـ base64
        val payload = body.substringBefore('#').substringBefore('?')
        val jsonText = try {
            String(decodeBase64(payload), Charsets.UTF_8)
        } catch (e: Exception) {
            throw IllegalArgumentException(L10n.t("رابط VMess غير صالح: تعذر فك ترميزه"))
        }
        val root = try {
            JsonMini.parse(jsonText) as? Map<*, *>
        } catch (e: Exception) {
            null
        } ?: throw IllegalArgumentException(L10n.t("رابط VMess غير صالح: محتواه ليس JSON سليماً"))
        @Suppress("UNCHECKED_CAST")
        val obj = root as Map<String, Any?>

        fun str(key: String): String = when (val v = obj[key]) {
            null -> ""
            is String -> v.trim()
            is Long -> v.toString()
            is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
            is Boolean -> v.toString()
            else -> throw IllegalArgumentException(L10n.t("رابط VMess غير صالح: حقل $key بصيغة غير متوقعة"))
        }

        rejectAllowInsecure(obj["allowInsecure"]?.toString())
        val host = str("add")
        val port = str("port").toIntOrNull()
            ?: throw IllegalArgumentException(L10n.t("رابط VMess ناقص: البورت غير موجود أو غير صالح"))
        val uuid = str("id")
        val network = normalizeNetwork(str("net").ifEmpty { "tcp" })
        val tlsField = str("tls").lowercase()
        val security = when (tlsField) {
            "", "none" -> "none"
            "tls" -> "tls"
            "reality" -> "reality"
            else -> throw IllegalArgumentException(L10n.t("رابط VMess يطلب نوع أمان غير مدعوم"))
        }
        val path = str("path")
        val link = XrayLink(
            protocol = XrayProtocol.VMESS,
            name = str("ps").ifEmpty { "VMess $host" },
            host = host,
            port = port,
            credential = uuid,
            alterId = str("aid").ifEmpty { "0" }.toIntOrNull()
                ?: throw IllegalArgumentException(L10n.t("رابط VMess غير صالح: قيمة aid غير صالحة")),
            cipher = str("scy").ifEmpty { "auto" }.lowercase(),
            network = network,
            headerType = str("type").lowercase(),
            hostHeader = str("host"),
            path = if (network == "grpc") "" else path,
            security = security,
            sni = str("sni"),
            alpn = splitList(str("alpn")),
            fingerprint = str("fp").lowercase(),
            publicKey = str("pbk"),
            shortId = str("sid"),
            spiderX = str("spx"),
            serviceName = str("serviceName").ifEmpty {
                if (network == "grpc") path else ""
            },
            mode = str("mode").lowercase()
        )
        validate(link, requireUuid = true)
        return link
    }

    // ---------- VLESS / Trojan / Shadowsocks / Hysteria2 (صيغة URL) ----------

    private class UrlParts(
        val userInfo: String,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
        val name: String
    )

    private fun splitUrl(body: String, protocolLabel: String): UrlParts {
        val hashIndex = body.indexOf('#')
        val name = if (hashIndex >= 0) percentDecode(body.substring(hashIndex + 1), true) else ""
        val beforeFragment = if (hashIndex >= 0) body.substring(0, hashIndex) else body
        val queryIndex = beforeFragment.indexOf('?')
        val query = if (queryIndex >= 0) {
            parseQuery(beforeFragment.substring(queryIndex + 1))
        } else emptyMap()
        val authority = (if (queryIndex >= 0) beforeFragment.substring(0, queryIndex)
            else beforeFragment).substringBefore('/')
        val atIndex = authority.lastIndexOf('@')
        require(atIndex > 0) {
            L10n.t("رابط $protocolLabel ناقص: لا توجد بيانات اعتماد قبل علامة @")
        }
        val userInfo = authority.substring(0, atIndex)
        val (host, port) = parseHostPort(authority.substring(atIndex + 1), protocolLabel)
        return UrlParts(userInfo, host, port, query, name.trim())
    }

    private fun parseVless(body: String): XrayLink {
        val parts = splitUrl(body, "VLESS")
        val q = parts.query
        rejectAllowInsecure(q["allowinsecure"] ?: q["insecure"] ?: q["allow_insecure"])
        val network = normalizeNetwork(q["type"] ?: "tcp")
        val link = XrayLink(
            protocol = XrayProtocol.VLESS,
            name = parts.name.ifEmpty { "VLESS ${parts.host}" },
            host = parts.host,
            port = parts.port,
            credential = percentDecode(parts.userInfo),
            encryption = (q["encryption"] ?: "none").lowercase(),
            flow = (q["flow"] ?: "").lowercase(),
            network = network,
            headerType = (q["headertype"] ?: "").lowercase(),
            hostHeader = q["host"] ?: "",
            path = if (network == "grpc") "" else (q["path"] ?: ""),
            security = normalizeSecurity(q["security"] ?: "none"),
            sni = q["sni"] ?: q["peer"] ?: "",
            alpn = splitList(q["alpn"] ?: ""),
            fingerprint = (q["fp"] ?: "").lowercase(),
            publicKey = q["pbk"] ?: "",
            shortId = q["sid"] ?: "",
            spiderX = q["spx"] ?: "",
            serviceName = q["servicename"] ?: if (network == "grpc") (q["path"] ?: "") else "",
            mode = (q["mode"] ?: "").lowercase()
        )
        validate(link, requireUuid = true)
        return link
    }

    private fun parseTrojan(body: String): XrayLink {
        val parts = splitUrl(body, "Trojan")
        val q = parts.query
        rejectAllowInsecure(q["allowinsecure"] ?: q["insecure"] ?: q["allow_insecure"])
        val network = normalizeNetwork(q["type"] ?: "tcp")
        val link = XrayLink(
            protocol = XrayProtocol.TROJAN,
            name = parts.name.ifEmpty { "Trojan ${parts.host}" },
            host = parts.host,
            port = parts.port,
            credential = percentDecode(parts.userInfo),
            flow = (q["flow"] ?: "").lowercase(),
            network = network,
            headerType = (q["headertype"] ?: "").lowercase(),
            hostHeader = q["host"] ?: "",
            path = if (network == "grpc") "" else (q["path"] ?: ""),
            security = normalizeSecurity(q["security"] ?: "tls"),
            sni = q["sni"] ?: q["peer"] ?: "",
            alpn = splitList(q["alpn"] ?: ""),
            fingerprint = (q["fp"] ?: "").lowercase(),
            publicKey = q["pbk"] ?: "",
            shortId = q["sid"] ?: "",
            spiderX = q["spx"] ?: "",
            serviceName = q["servicename"] ?: if (network == "grpc") (q["path"] ?: "") else "",
            mode = (q["mode"] ?: "").lowercase()
        )
        validate(link, requireUuid = false)
        return link
    }

    private fun parseShadowsocks(body: String): XrayLink {
        val parts = splitUrl(body, "Shadowsocks")
        require(parts.query["plugin"].isNullOrBlank()) {
            L10n.t("رابط Shadowsocks يستخدم plugin غير مدعوم في هذا الوضع")
        }
        val decodedUserInfo = if (parts.userInfo.contains(':')) {
            percentDecode(parts.userInfo)
        } else {
            try {
                String(decodeBase64(percentDecode(parts.userInfo)), Charsets.UTF_8)
            } catch (e: Exception) {
                throw IllegalArgumentException(L10n.t("رابط Shadowsocks غير صالح: تعذر فك بيانات الاعتماد"))
            }
        }
        val colon = decodedUserInfo.indexOf(':')
        require(colon > 0) { L10n.t("رابط Shadowsocks ناقص: لا توجد طريقة تشفير وكلمة مرور") }
        val method = decodedUserInfo.substring(0, colon).lowercase()
        val password = decodedUserInfo.substring(colon + 1)
        require(method in SS_METHODS) {
            L10n.t("طريقة تشفير Shadowsocks في هذا الرابط غير مدعومة من النواة الحديثة")
        }
        val link = XrayLink(
            protocol = XrayProtocol.SHADOWSOCKS,
            name = parts.name.ifEmpty { "Shadowsocks ${parts.host}" },
            host = parts.host,
            port = parts.port,
            credential = password,
            cipher = method
        )
        validate(link, requireUuid = false)
        return link
    }

    /**
     * Hysteria2: ‏hysteria2://auth@host[:port|range][/?params][#name]
     * البورت الافتراضي 443، والقفز بين المنافذ (range/قائمة) مدعوم في
     * النواة عبر finalmask.quicParams.udpHop. ‏insecure=1 وحده مرفوض
     * (allowInsecure أُزيل من النواة) لكنه مقبول مع pinSHA256 لأن
     * التثبيت يتحقق من الشهادة فعلياً ويحل محل سلسلة الثقة.
     */
    private fun parseHysteria2(body: String): XrayLink {
        val hashIndex = body.indexOf('#')
        val name = if (hashIndex >= 0) {
            percentDecode(body.substring(hashIndex + 1), true).trim()
        } else ""
        val beforeFragment = if (hashIndex >= 0) body.substring(0, hashIndex) else body
        val queryIndex = beforeFragment.indexOf('?')
        val q = if (queryIndex >= 0) {
            parseQuery(beforeFragment.substring(queryIndex + 1))
        } else emptyMap()
        val authority = (if (queryIndex >= 0) beforeFragment.substring(0, queryIndex)
            else beforeFragment).substringBefore('/')
        require(authority.isNotEmpty()) {
            L10n.t("رابط Hysteria2 ناقص: لا يوجد عنوان سيرفر")
        }
        val atIndex = authority.lastIndexOf('@')
        // auth اختياري في صيغة URI الرسمية (سيرفر بلا مصادقة)
        val auth = if (atIndex >= 0) percentDecode(authority.substring(0, atIndex)) else ""
        val hostPort = if (atIndex >= 0) authority.substring(atIndex + 1) else authority
        val (host, port, portHopping) = parseHysteriaHostPort(hostPort)

        require(q["ech"].isNullOrBlank()) {
            L10n.t("رابط Hysteria2 يستخدم ECH غير المدعوم في هذا الوضع بعد")
        }
        val pinned = normalizePinSha256(q["pinsha256"] ?: q["pcs"] ?: "")
        val insecure = q["insecure"] ?: q["allowinsecure"] ?: q["allow_insecure"]
        if (pinned.isEmpty()) {
            rejectAllowInsecure(insecure)
        }
        val obfs = (q["obfs"] ?: "").trim().lowercase()
        val obfsPassword = q["obfs-password"] ?: q["obfspassword"] ?: ""
        when {
            obfs.isEmpty() || obfs == "none" -> require(obfsPassword.isEmpty()) {
                L10n.t("رابط Hysteria2 غير صالح: توجد كلمة مرور obfs دون نوع obfs")
            }
            obfs == "salamander" -> require(obfsPassword.isNotEmpty()) {
                L10n.t("رابط Hysteria2 ناقص: ‏obfs=salamander يحتاج obfs-password")
            }
            else -> throw IllegalArgumentException(
                L10n.t("نوع obfs في رابط Hysteria2 غير مدعوم في هذا الوضع. المدعوم: salamander فقط.")
            )
        }
        val link = XrayLink(
            protocol = XrayProtocol.HYSTERIA2,
            name = name.ifEmpty { "Hysteria2 $host" },
            host = host,
            port = port,
            credential = auth,
            network = "hysteria",
            security = "tls",
            sni = q["sni"] ?: q["peer"] ?: "",
            alpn = splitList(q["alpn"] ?: "").ifEmpty { listOf("h3") },
            fingerprint = (q["fp"] ?: "").lowercase(),
            obfsPassword = if (obfs == "salamander") obfsPassword else "",
            pinnedPeerCertSha256 = pinned,
            portHopping = portHopping
        )
        validate(link, requireUuid = false, requireCredential = false)
        return link
    }

    /**
     * TUIC v5: ‏tuic://uuid:password@host:port?congestion_control=bbr
     * &udp_relay_mode=native&alpn=h3&sni=host&allow_insecure=1#name
     * تُقبل صيغ الشرطة/الشرطة السفلية للبارامترات. allow_insecure
     * مقبول هنا (نواة TUIC تدعمه) لكنه يظهر كتحذير في ملخص البروفايل.
     */
    private fun parseTuic(body: String): XrayLink {
        val parts = splitUrl(body, "TUIC")
        val q = parts.query
        val userInfo = percentDecode(parts.userInfo)
        val colon = userInfo.indexOf(':')
        require(colon > 0) {
            L10n.t("رابط TUIC ناقص: المتوقع uuid:password قبل علامة @")
        }
        val uuid = userInfo.substring(0, colon).trim()
        val password = userInfo.substring(colon + 1)
        require(password.isNotEmpty()) { L10n.t("رابط TUIC ناقص: كلمة المرور فارغة") }
        val congestion = (q["congestion_control"] ?: q["congestion-controller"]
            ?: q["congestion"] ?: "bbr").trim().lowercase()
            .replace('-', '_')
        require(congestion in setOf("bbr", "cubic", "new_reno")) {
            L10n.t("رابط TUIC يطلب متحكم ازدحام غير مدعوم. المدعوم: bbr وcubic وnew_reno.")
        }
        val udpRelay = (q["udp_relay_mode"] ?: q["udp-relay-mode"]
            ?: "native").trim().lowercase()
        require(udpRelay in setOf("native", "quic")) {
            L10n.t("رابط TUIC يطلب وضع ترحيل UDP غير مدعوم. المدعوم: native وquic.")
        }
        fun boolParam(vararg keys: String): Boolean {
            val value = keys.firstNotNullOfOrNull { q[it] }?.trim()?.lowercase()
            return value == "1" || value == "true" || value == "yes"
        }
        val link = XrayLink(
            protocol = XrayProtocol.TUIC,
            name = parts.name.ifEmpty { "TUIC ${parts.host}" },
            host = parts.host,
            port = parts.port,
            credential = uuid,
            network = "quic",
            security = "tls",
            sni = q["sni"] ?: q["peer"] ?: "",
            alpn = splitList(q["alpn"] ?: "").ifEmpty { listOf("h3") },
            tuicPassword = password,
            congestionControl = congestion,
            udpRelayMode = udpRelay,
            allowInsecure = boolParam("allow_insecure", "allowinsecure", "insecure"),
            disableSni = boolParam("disable_sni", "disable-sni")
        )
        validate(link, requireUuid = true)
        return link
    }

    /**
     * host[:port] مع IPv6 بين قوسين، وبورت افتراضي 443، وقفز منافذ
     * بصيغة "20000-50000" أو "123,5000-6000". يعيد (host, أول بورت, مواصفة القفز).
     */
    private fun parseHysteriaHostPort(raw: String): Triple<String, Int, String> {
        val host: String
        val portSpec: String
        if (raw.startsWith("[")) {
            val close = raw.indexOf(']')
            require(close > 1) {
                L10n.t("رابط Hysteria2 غير صالح: صيغة عنوان IPv6 غير سليمة")
            }
            host = raw.substring(1, close)
            val rest = raw.substring(close + 1)
            require(rest.isEmpty() || rest.startsWith(":")) {
                L10n.t("رابط Hysteria2 غير صالح: صيغة عنوان IPv6 أو البورت غير سليمة")
            }
            portSpec = rest.removePrefix(":")
        } else {
            val colon = raw.indexOf(':')
            if (colon < 0) {
                host = percentDecode(raw)
                portSpec = ""
            } else {
                host = percentDecode(raw.substring(0, colon))
                portSpec = raw.substring(colon + 1)
            }
        }
        require(host.isNotBlank()) { L10n.t("رابط Hysteria2 ناقص: عنوان السيرفر (host) فارغ") }
        if (portSpec.isEmpty()) return Triple(host, 443, "")
        val parts = portSpec.split(',')
        var firstPort = -1
        var hopping = false
        for (part in parts) {
            val bounds = part.split('-')
            require(bounds.size in 1..2) {
                L10n.t("رابط Hysteria2 غير صالح: صيغة بورت أو مدى منافذ غير سليمة")
            }
            val start = bounds[0].toIntOrNull()
            val end = if (bounds.size == 2) bounds[1].toIntOrNull() else start
            require(start != null && end != null && start in 1..65535 &&
                end in 1..65535 && start <= end) {
                L10n.t("رابط Hysteria2 غير صالح: البورت أو مدى المنافذ خارج المدى 1..65535")
            }
            if (firstPort < 0) firstPort = start
            if (bounds.size == 2 || parts.size > 1) hopping = true
        }
        return Triple(host, firstPort, if (hopping) portSpec else "")
    }

    /**
     * pinSHA256: بصمة شهادة SHA-256 بصيغة hex ‏(64 حرفاً، فواصل ":" أو "-"
     * اختيارية، وعدة بصمات بفاصلة). تُطبَّع إلى hex صغير بلا فواصل كما
     * تريد النواة في pinnedPeerCertSha256. صيغة base64 مرفوضة برسالة
     * واضحة لأنها قد تكون بصمة مفتاح عام (SPKI) لا بصمة شهادة.
     */
    private fun normalizePinSha256(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        val pins = value.split(',').map { pin ->
            pin.trim().replace(":", "").replace("-", "").lowercase()
        }
        require(pins.all { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }) {
            L10n.t("رابط Hysteria2 غير صالح: قيمة pinSHA256 ليست بصمة شهادة SHA-256 ") +
                L10n.t("بصيغة hex ‏(64 حرفاً). اطلب من المزوّد بصمة الشهادة بصيغة hex.")
        }
        return pins.joinToString(",")
    }

    // ---------- تحقق ومساعدات ----------

    private fun validate(link: XrayLink, requireUuid: Boolean, requireCredential: Boolean = true) {
        val label = link.protocol.label
        require(link.host.isNotBlank()) { L10n.t("رابط $label ناقص: عنوان السيرفر (host) فارغ") }
        require(link.host.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("رابط $label غير صالح: عنوان السيرفر يحتوي أحرفاً غير صالحة")
        }
        require(link.port in 1..65535) { L10n.t("رابط $label غير صالح: البورت خارج المدى 1..65535") }
        if (requireCredential) {
            require(link.credential.isNotEmpty()) { L10n.t("رابط $label ناقص: بيانات الاعتماد فارغة") }
        }
        if (requireUuid) {
            require(UUID_RE.matches(link.credential)) {
                L10n.t("رابط $label غير صالح: المعرّف (UUID) ناقص أو بصيغة غير سليمة")
            }
        }
        require(link.alterId in 0..65535) { L10n.t("رابط $label غير صالح: قيمة alterId خارج المدى") }
        if (link.security == "reality") {
            require(link.publicKey.isNotBlank()) {
                L10n.t("رابط $label ناقص: اتصال REALITY يحتاج المفتاح العام (pbk)")
            }
            require(link.sni.isNotBlank()) {
                L10n.t("رابط $label ناقص: اتصال REALITY يحتاج اسم SNI")
            }
            require(
                link.shortId.isEmpty() ||
                    (link.shortId.length % 2 == 0 && link.shortId.length <= 16 &&
                        link.shortId.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
            ) { L10n.t("رابط $label غير صالح: قيمة shortId ‏(sid) غير سليمة") }
        }
        if (link.flow.isNotEmpty()) {
            require(link.flow == "xtls-rprx-vision" || link.flow == "xtls-rprx-vision-udp443") {
                L10n.t("رابط $label يطلب flow غير مدعوم")
            }
            require(link.network == "tcp" || link.network == "xhttp") {
                L10n.t("رابط $label غير صالح: الـ flow يعمل مع TCP أو XHTTP فقط")
            }
        }
    }

    private fun normalizeNetwork(raw: String): String {
        val network = when (raw.trim().lowercase()) {
            "", "tcp", "raw" -> "tcp"
            "ws", "websocket" -> "ws"
            "grpc", "gun" -> "grpc"
            "xhttp", "splithttp" -> "xhttp"
            "kcp", "mkcp" -> "kcp"
            "httpupgrade" -> "httpupgrade"
            "http", "h2" -> "http"
            else -> throw IllegalArgumentException(
                L10n.t("نوع النقل (network) في هذا الرابط غير مدعوم في هذا الوضع")
            )
        }
        require(network in NETWORKS) { L10n.t("نوع النقل في هذا الرابط غير مدعوم") }
        return network
    }

    private fun normalizeSecurity(raw: String): String =
        when (raw.trim().lowercase()) {
            "", "none" -> "none"
            "tls" -> "tls"
            "reality" -> "reality"
            else -> throw IllegalArgumentException(L10n.t("نوع الأمان (security) في هذا الرابط غير مدعوم"))
        }

    private fun rejectAllowInsecure(value: String?) {
        val v = value?.trim()?.lowercase() ?: return
        if (v == "1" || v == "true" || v == "yes") {
            throw IllegalArgumentException(ALLOW_INSECURE_MESSAGE)
        }
    }

    private fun parseHostPort(raw: String, protocolLabel: String): Pair<String, Int> {
        val host: String
        val portText: String
        if (raw.startsWith("[")) {
            val close = raw.indexOf(']')
            require(close > 1 && close + 1 < raw.length && raw[close + 1] == ':') {
                L10n.t("رابط $protocolLabel غير صالح: صيغة عنوان IPv6 أو البورت غير سليمة")
            }
            host = raw.substring(1, close)
            portText = raw.substring(close + 2)
        } else {
            val colon = raw.lastIndexOf(':')
            require(colon > 0) { L10n.t("رابط $protocolLabel ناقص: لا يوجد بورت بعد عنوان السيرفر") }
            host = percentDecode(raw.substring(0, colon))
            portText = raw.substring(colon + 1)
        }
        val port = portText.toIntOrNull()
            ?: throw IllegalArgumentException(L10n.t("رابط $protocolLabel غير صالح: البورت ليس رقماً"))
        return host to port
    }

    private fun parseQuery(query: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) pair.substring(0, eq) else pair
            val value = if (eq >= 0) pair.substring(eq + 1) else ""
            result[percentDecode(key, true).lowercase()] = percentDecode(value, true)
        }
        return result
    }

    private fun splitList(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    internal fun decodeBase64(raw: String): ByteArray {
        var s = raw.trim().replace('-', '+').replace('_', '/')
        val remainder = s.length % 4
        if (remainder == 1) throw IllegalArgumentException(L10n.t("base64 غير صالح"))
        if (remainder > 0) s += "=".repeat(4 - remainder)
        return Base64.getDecoder().decode(s)
    }

    internal fun percentDecode(raw: String, plusAsSpace: Boolean = false): String {
        if (!raw.contains('%') && !(plusAsSpace && raw.contains('+'))) return raw
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '%' && i + 2 < raw.length -> {
                    val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                    if (hex == null) {
                        bytes.write(c.code)
                        i++
                    } else {
                        bytes.write(hex)
                        i += 3
                    }
                }
                c == '+' && plusAsSpace -> {
                    bytes.write(' '.code)
                    i++
                }
                else -> {
                    bytes.write(c.toString().toByteArray(Charsets.UTF_8))
                    i++
                }
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

/**
 * توليد إعداد Xray JSON كامل من رابط محلَّل:
 * SOCKS inbound محلي (UDP مفعّل) ← outbound البروتوكول، مع direct/block
 * وDNS وlog warning، ودون أي geo rules (لا حاجة لملفات geoip/geosite).
 * لا يُمرَّر allowInsecure أبداً (مرفوض أصلاً عند تحليل الرابط).
 */
object XrayConfigBuilder {

    fun build(link: XrayLink, socksPort: Int, dns: List<String>, sniOverride: String = "", socksUsername: String = "", socksPassword: String = ""): String {
        if (sniOverride.isNotBlank()) Hostname.requireValid(sniOverride.trim())
        require(socksPort in 1..65535) { L10n.t("بورت SOCKS المحلي خارج المدى") }
        val dnsServers = dns.filter { it.isNotBlank() }
            .ifEmpty { listOf("1.1.1.1", "9.9.9.9") }

        val root = LinkedHashMap<String, Any?>()
        root["log"] = linkedMapOf<String, Any?>("loglevel" to "warning")
        root["dns"] = linkedMapOf<String, Any?>(
            "servers" to dnsServers,
            "queryStrategy" to "UseIP"
        )
        root["inbounds"] = listOf(
            linkedMapOf<String, Any?>(
                "tag" to "socks-in",
                "listen" to "127.0.0.1",
                "port" to socksPort,
                "protocol" to "socks",
                "settings" to linkedMapOf<String, Any?>(
                    "auth" to if (socksUsername.isEmpty()) "noauth" else "password",
                    "accounts" to if (socksUsername.isEmpty()) emptyList<Any>() else listOf(
                        linkedMapOf<String, Any?>("user" to socksUsername, "pass" to socksPassword)
                    ),
                    "udp" to true
                ),
                "sniffing" to linkedMapOf<String, Any?>(
                    "enabled" to true,
                    "destOverride" to listOf("http", "tls", "quic"),
                    "routeOnly" to false
                )
            )
        )
        root["outbounds"] = listOf(
            proxyOutbound(link, sniOverride.trim()),
            linkedMapOf<String, Any?>(
                "tag" to "direct",
                "protocol" to "freedom",
                "settings" to linkedMapOf<String, Any?>(),
                "streamSettings" to linkedMapOf<String, Any?>(
                    "sockopt" to linkedMapOf<String, Any?>("domainStrategy" to "UseIP")
                )
            ),
            linkedMapOf<String, Any?>(
                "tag" to "block",
                "protocol" to "blackhole",
                "settings" to linkedMapOf<String, Any?>()
            )
        )
        root["routing"] = linkedMapOf<String, Any?>(
            "domainStrategy" to "AsIs",
            "rules" to listOf(
                linkedMapOf<String, Any?>(
                    "type" to "field",
                    "inboundTag" to listOf("socks-in"),
                    "outboundTag" to "proxy"
                )
            )
        )
        return JsonMini.stringify(root)
    }

    private fun proxyOutbound(link: XrayLink, sniOverride: String): Map<String, Any?> {
        val settings: Map<String, Any?> = when (link.protocol) {
            XrayProtocol.VMESS -> linkedMapOf(
                "vnext" to listOf(
                    linkedMapOf<String, Any?>(
                        "address" to link.host,
                        "port" to link.port,
                        "users" to listOf(
                            linkedMapOf<String, Any?>(
                                "id" to link.credential,
                                "alterId" to link.alterId,
                                "security" to link.cipher.ifEmpty { "auto" }
                            )
                        )
                    )
                )
            )
            XrayProtocol.VLESS -> linkedMapOf(
                "vnext" to listOf(
                    linkedMapOf<String, Any?>(
                        "address" to link.host,
                        "port" to link.port,
                        "users" to listOf(
                            linkedMapOf<String, Any?>(
                                "id" to link.credential,
                                "encryption" to link.encryption.ifEmpty { "none" },
                                "flow" to link.flow
                            )
                        )
                    )
                )
            )
            XrayProtocol.TROJAN -> linkedMapOf(
                "servers" to listOf(
                    linkedMapOf<String, Any?>(
                        "address" to link.host,
                        "port" to link.port,
                        "password" to link.credential,
                        "flow" to link.flow
                    )
                )
            )
            XrayProtocol.SHADOWSOCKS -> linkedMapOf(
                "servers" to listOf(
                    linkedMapOf<String, Any?>(
                        "address" to link.host,
                        "port" to link.port,
                        "method" to link.cipher,
                        "password" to link.credential
                    )
                )
            )
            XrayProtocol.HYSTERIA2 -> linkedMapOf<String, Any?>(
                "version" to 2,
                "address" to link.host,
                "port" to link.port
            )
            // TUIC لا يمر بنواة Xray إطلاقاً؛ له نواته المنفصلة (TuicCore)
            XrayProtocol.TUIC -> throw IllegalArgumentException(
                L10n.t("بروفايل TUIC يُشغَّل بنواة TUIC لا بنواة Xray")
            )
        }
        return linkedMapOf(
            "tag" to "proxy",
            "protocol" to link.protocol.outboundType,
            "settings" to settings,
            "streamSettings" to streamSettings(link, sniOverride)
        )
    }

    /**
     * اسم المضيف SNI الذي سيُكتب فعلاً في إعداد النواة
     * (tlsSettings.serverName / realitySettings.serverName):
     * - null: لا TLS/REALITY في هذا الرابط (مثل Shadowsocks أو
     *   security=none) فلا SNI يُرسل أصلاً، والتجاوز بلا أثر.
     * - "": TLS موجود لكن لا SNI سيُرسل (عنوان IP بلا sni في الرابط
     *   وبلا تجاوز).
     * - غير ذلك: القيمة المرسلة. الأولوية: تجاوز المستخدم اليدوي،
     *   ثم sni الرابط، ثم host header (TLS فقط)، ثم عنوان السيرفر
     *   إن كان اسم نطاق.
     * مصدر واحد للحقيقة: الإعداد المولّد وسطر السجل يقرآن منه.
     */
    fun effectiveServerName(link: XrayLink, sniOverride: String = ""): String? {
        // أول مرشح صالح مطبَّع؛ قيمة رابط فاسدة (IP/مسافات من
        // قائمة عامة) لا تصل النواة ولا يدّعي السجل إرسالها
        fun firstValid(vararg candidates: String): String =
            candidates.firstNotNullOfOrNull { Hostname.normalize(it) } ?: ""
        val override = sniOverride.trim()
        if (link.protocol == XrayProtocol.HYSTERIA2) {
            return firstValid(override, link.sni, link.host)
        }
        return when (link.security) {
            "tls" -> firstValid(
                override, link.sni,
                link.hostHeader.substringBefore(','), link.host
            )
            "reality" -> firstValid(override, link.sni)
            else -> null
        }
    }

    private fun streamSettings(link: XrayLink, sniOverride: String): Map<String, Any?> {
        if (link.protocol == XrayProtocol.HYSTERIA2) {
            return hysteriaStreamSettings(link, sniOverride)
        }
        val stream = LinkedHashMap<String, Any?>()
        stream["network"] = link.network
        stream["security"] = link.security
        when (link.security) {
            "tls" -> {
                val tls = LinkedHashMap<String, Any?>()
                val serverName = effectiveServerName(link, sniOverride).orEmpty()
                if (serverName.isNotEmpty()) tls["serverName"] = serverName
                if (link.alpn.isNotEmpty()) tls["alpn"] = link.alpn
                if (link.fingerprint.isNotEmpty()) tls["fingerprint"] = link.fingerprint
                stream["tlsSettings"] = tls
            }
            "reality" -> {
                stream["realitySettings"] = linkedMapOf<String, Any?>(
                    "serverName" to effectiveServerName(link, sniOverride).orEmpty(),
                    "fingerprint" to link.fingerprint.ifEmpty { "chrome" },
                    "publicKey" to link.publicKey,
                    "shortId" to link.shortId,
                    "spiderX" to link.spiderX
                )
            }
        }
        when (link.network) {
            "tcp" -> {
                if (link.headerType == "http") {
                    val request = LinkedHashMap<String, Any?>()
                    request["version"] = "1.1"
                    request["method"] = "GET"
                    request["path"] = splitCsv(link.path).ifEmpty { listOf("/") }
                    val hosts = splitCsv(link.hostHeader)
                    if (hosts.isNotEmpty()) {
                        request["headers"] = linkedMapOf<String, Any?>("Host" to hosts)
                    }
                    stream["tcpSettings"] = linkedMapOf<String, Any?>(
                        "header" to linkedMapOf<String, Any?>(
                            "type" to "http",
                            "request" to request
                        )
                    )
                }
            }
            "ws" -> {
                val ws = LinkedHashMap<String, Any?>()
                ws["path"] = link.path.ifEmpty { "/" }
                if (link.hostHeader.isNotEmpty()) ws["host"] = link.hostHeader
                stream["wsSettings"] = ws
            }
            "grpc" -> {
                val grpc = LinkedHashMap<String, Any?>()
                grpc["serviceName"] = link.serviceName
                grpc["multiMode"] = link.mode == "multi"
                if (link.hostHeader.isNotEmpty()) grpc["authority"] = link.hostHeader
                stream["grpcSettings"] = grpc
            }
            "xhttp" -> {
                val xhttp = LinkedHashMap<String, Any?>()
                xhttp["path"] = link.path.ifEmpty { "/" }
                if (link.hostHeader.isNotEmpty()) xhttp["host"] = link.hostHeader
                xhttp["mode"] = link.mode.ifEmpty { "auto" }
                stream["xhttpSettings"] = xhttp
            }
            "kcp" -> {
                val kcp = LinkedHashMap<String, Any?>()
                kcp["header"] = linkedMapOf<String, Any?>(
                    "type" to link.headerType.ifEmpty { "none" }
                )
                if (link.path.isNotEmpty()) kcp["seed"] = link.path
                stream["kcpSettings"] = kcp
            }
            "httpupgrade" -> {
                val upgrade = LinkedHashMap<String, Any?>()
                upgrade["path"] = link.path.ifEmpty { "/" }
                if (link.hostHeader.isNotEmpty()) upgrade["host"] = link.hostHeader
                stream["httpupgradeSettings"] = upgrade
            }
            "http" -> {
                val http = LinkedHashMap<String, Any?>()
                http["path"] = link.path.ifEmpty { "/" }
                val hosts = splitCsv(link.hostHeader)
                if (hosts.isNotEmpty()) http["host"] = hosts
                stream["httpSettings"] = http
            }
        }
        return stream
    }

    /**
     * Hysteria2 حسب وثائق Project X ‏(Xray-core 26.11.9):
     * method=hysteria + security=tls، والمصادقة في hysteriaSettings،
     * وsalamander في finalmask.udp، وقفز المنافذ في
     * finalmask.quicParams.udpHop. لا يُمرَّر allowInsecure أبداً؛
     * pinSHA256 يذهب إلى pinnedPeerCertSha256.
     */
    private fun hysteriaStreamSettings(link: XrayLink, sniOverride: String): Map<String, Any?> {
        val tls = LinkedHashMap<String, Any?>()
        val serverName = effectiveServerName(link, sniOverride).orEmpty()
        if (serverName.isNotEmpty()) tls["serverName"] = serverName
        tls["alpn"] = link.alpn.ifEmpty { listOf("h3") }
        if (link.fingerprint.isNotEmpty()) tls["fingerprint"] = link.fingerprint
        if (link.pinnedPeerCertSha256.isNotEmpty()) {
            tls["pinnedPeerCertSha256"] = link.pinnedPeerCertSha256
        }
        val stream = LinkedHashMap<String, Any?>()
        stream["method"] = "hysteria"
        stream["security"] = "tls"
        stream["tlsSettings"] = tls
        stream["hysteriaSettings"] = linkedMapOf<String, Any?>(
            "version" to 2,
            "auth" to link.credential,
            "udpIdleTimeout" to 60
        )
        val finalmask = LinkedHashMap<String, Any?>()
        if (link.obfsPassword.isNotEmpty()) {
            finalmask["udp"] = listOf(
                linkedMapOf<String, Any?>(
                    "type" to "salamander",
                    "settings" to linkedMapOf<String, Any?>(
                        "password" to link.obfsPassword
                    )
                )
            )
        }
        if (link.portHopping.isNotEmpty()) {
            finalmask["quicParams"] = linkedMapOf<String, Any?>(
                "udpHop" to linkedMapOf<String, Any?>(
                    "ports" to link.portHopping,
                    "interval" to "30"
                )
            )
        }
        if (finalmask.isNotEmpty()) stream["finalmask"] = finalmask
        return stream
    }

    private fun splitCsv(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it.isDigit() || it == '.' }
}
