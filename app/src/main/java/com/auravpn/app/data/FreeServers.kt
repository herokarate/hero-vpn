package com.auravpn.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.auravpn.app.ui.L10n
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.HttpsURLConnection

/**
 * خوادم مجانية عامة (1.13.0):
 * - OpenVPN من قائمة VPN Gate الرسمية (شبكة متطوعين، ملف .ovpn مضمّن).
 * - V2Ray/Xray من قائمة عامة مجمّعة (روابط Shadowsocks/VMess/VLESS).
 * المصادر موثقة في README. القوائم عامة لكن مشغّلي الخوادم مجهولون:
 * لا تُسجَّل الروابط/الملفات في اللوغ أبداً، ولا تُعرض أسرارها في الواجهة.
 */

data class FreeOpenVpnServer(
    val hostName: String,
    val ip: String,
    val score: Long,
    /** بينج VPN Gate المعلن (ms)؛ قد يكون null إن لم يُعلن. */
    val pingMs: Int?,
    /** سرعة الخط المعلنة (bps) من VPN Gate. */
    val speedBps: Long,
    val country: String,
    val countryCode: String,
    val sessions: Int,
    val protocol: String,
    val port: Int,
    val needsUsernamePassword: Boolean,
    /** ملف .ovpn بصيغة base64 كما جاء من القائمة؛ لا يُسجَّل أبداً. */
    val configBase64: String,
    /** وسم المصدر المعروض للمستخدم (VPN Gate حالياً). */
    val source: String = "VPN Gate"
) {
    val id: String get() = "ovpn:$ip:$port:$protocol"

    fun configText(): String =
        String(Base64.getDecoder().decode(configBase64), Charsets.UTF_8)

    /** بروفايل جاهز للحفظ المشفّر والاتصال عبر وضع OpenVPN القائم. */
    fun toProfile(): OpenVpnProfile {
        // علمان مستقلان: freeSource لسلوك المجاني (مهلات قصيرة/
        // حذف تلقائي) وlegacyTlsCompat لخفض TLS وحده يُحقن وقت
        // الاتصال فقط، لا نص داخل config المحفوظ/المصدَّر
        val profile = OpenVpnProfile.fromConfig(
            name = L10n.t("مجاني · $country · ${protocol.uppercase()} $port · OpenVPN"),
            config = configText()
        ).copy(legacyTlsCompat = true, freeSource = true)
        // خوادم VPN Gate التي تطلب دخولاً تستخدم vpn/vpn علناً
        return if (needsUsernamePassword && profile.username.isEmpty()) {
            profile.copy(username = "vpn", password = "vpn")
        } else {
            profile
        }
    }
}

data class FreeXrayServer(
    /** الرابط الكامل؛ يحتوي بيانات اعتماد — لا يُسجَّل ولا يُعرض أبداً. */
    val link: String,
    val parsed: XrayLink,
    /** رمز دولة مستنتج من اسم الرابط (US/JP…) أو فارغ. */
    val countryCode: String,
    /** وسم قائمة المصدر المعروض للمستخدم. */
    val source: String = ""
) {
    val id: String get() = "xray:${parsed.protocol}:${parsed.host}:${parsed.port}"

    fun toProfile(): XrayProfile {
        val label = countryCode.ifEmpty { parsed.host }
        return XrayProfile.fromLink(parsed, link).copy(
            name = L10n.t("مجاني · $label · ${parsed.protocol.label}"),
            freeSource = true
        )
    }
}

enum class FreeSort { PING, SPEED, COUNTRY }

/** تحليل CSV الخاص بـ VPN Gate؛ نقي وقابل لاختبار الوحدة. */
object VpnGateParser {

    const val MAX_CONTENT_BYTES = 12 * 1024 * 1024
    const val MAX_SERVERS = 300
    private const val MAX_CONFIG_B64 = 300_000

    private val HOST_RE = Regex("^[A-Za-z0-9._-]{1,253}$")

    fun parse(content: String): List<FreeOpenVpnServer> {
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_CONTENT_BYTES) {
            L10n.t("قائمة الخوادم المجانية أكبر من الحد المسموح.")
        }
        val lines = content.removePrefix("﻿").lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() && !it.startsWith("*") }
            .toList()
        val headerIndex = lines.indexOfFirst { it.startsWith("#HostName") }
        require(headerIndex >= 0) {
            L10n.t("تعذر قراءة قائمة خوادم VPN Gate. جرّب التحديث لاحقاً.")
        }
        val header = splitCsv(lines[headerIndex].removePrefix("#"))
            .map { it.trim() }
        fun col(name: String): Int = header.indexOf(name)
        val cHost = col("HostName"); val cIp = col("IP"); val cScore = col("Score")
        val cPing = col("Ping"); val cSpeed = col("Speed")
        val cCountry = col("CountryLong"); val cCode = col("CountryShort")
        val cSessions = col("NumVpnSessions")
        val cConfig = col("OpenVPN_ConfigData_Base64")
        require(listOf(cHost, cIp, cCountry, cConfig).all { it >= 0 }) {
            L10n.t("تعذر قراءة قائمة خوادم VPN Gate. جرّب التحديث لاحقاً.")
        }

        val servers = mutableListOf<FreeOpenVpnServer>()
        for (line in lines.drop(headerIndex + 1)) {
            if (servers.size >= MAX_SERVERS) break
            val fields = splitCsv(line)
            if (fields.size <= maxOf(cHost, cIp, cCountry, cConfig)) continue
            // فواصل غير مقتبسة داخل Operator/Message تزحزح الأعمدة؛
            // config دائماً آخر حقل في الصف
            val configCol = if (fields.size > header.size) {
                fields.lastIndex
            } else {
                cConfig
            }
            val server = runCatching {
                val ip = fields[cIp].trim()
                val hostName = fields[cHost].trim()
                require(HOST_RE.matches(ip) && HOST_RE.matches(hostName))
                val configB64 = fields[configCol].trim()
                require(configB64.length in 100..MAX_CONFIG_B64)
                val configText = String(
                    Base64.getDecoder().decode(configB64), Charsets.UTF_8
                )
                // التحقق الكامل القائم: يرفض التوجيهات التنفيذية والملفات الخارجية
                val info = OpenVpnConfigParser.parse(configText)
                // الـ remote الفعلي يجب أن يطابق صف CSV (IP أو اسم
                // المضيف المعلن) وإلا عُرضت دولة واتُّصل بغيرها
                require(
                    info.remoteHost.equals(ip, ignoreCase = true) ||
                        info.remoteHost.equals(hostName, ignoreCase = true)
                )
                FreeOpenVpnServer(
                    hostName = hostName,
                    ip = ip,
                    score = fields.getOrNull(cScore)?.trim()?.toLongOrNull() ?: 0L,
                    pingMs = fields.getOrNull(cPing)?.trim()?.toIntOrNull()
                        ?.takeIf { it in 1..10_000 },
                    speedBps = fields.getOrNull(cSpeed)?.trim()?.toLongOrNull()
                        ?.coerceAtLeast(0L) ?: 0L,
                    country = fields[cCountry].trim().take(60)
                        .ifEmpty { L10n.t("غير معروف") },
                    countryCode = fields.getOrNull(cCode)?.trim()?.uppercase()
                        ?.takeIf { it.length == 2 && it.all { c -> c.isLetter() } } ?: "",
                    sessions = fields.getOrNull(cSessions)?.trim()?.toIntOrNull()
                        ?.coerceAtLeast(0) ?: 0,
                    protocol = info.protocol,
                    port = info.remotePort,
                    needsUsernamePassword = info.needsUsernamePassword,
                    configBase64 = configB64
                )
            }.getOrNull()
            if (server != null) servers += server
        }
        require(servers.isNotEmpty()) {
            L10n.t("قائمة خوادم VPN Gate فارغة أو غير صالحة حالياً.")
        }
        return servers.distinctBy { it.id }
    }

    /** تقسيم سطر CSV مع دعم الحقول المقتبسة والفواصل داخلها. */
    internal fun splitCsv(line: String): List<String> {
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"'); i += 2
                }
                c == '"' -> { inQuotes = !inQuotes; i++ }
                c == ',' && !inQuotes -> {
                    fields += current.toString(); current.clear(); i++
                }
                else -> { current.append(c); i++ }
            }
        }
        fields += current.toString()
        return fields
    }

    /**
     * طبقة أفضلية الاتصال: TCP 443 أولاً (الأرجح عبوراً على شبكات
     * الموبايل)، ثم TCP بمنافذ أخرى، ثم UDP أخيراً.
     */
    fun connectionTier(server: FreeOpenVpnServer): Int = when {
        server.protocol.equals("tcp", ignoreCase = true) && server.port == 443 -> 0
        server.protocol.equals("tcp", ignoreCase = true) -> 1
        else -> 2
    }

    /**
     * طبقة نتيجة الفحص الفعلي: 0 ردّ على فحص OpenVPN،
     * 1 لم يُختبر بعد، 2 صامت (اختُبر ولم يرد).
     * الصامت يتأخر دائماً حتى لا يجرّبه المستخدم واحداً واحداً،
     * كما حدث على موبايل أحمد: TCP فتح وعلّق في WAIT بلا رد.
     */
    fun probeTier(
        server: FreeOpenVpnServer,
        measuredPing: Map<String, Int?>
    ): Int = when {
        measuredPing[server.id] != null -> 0
        measuredPing.containsKey(server.id) -> 2
        else -> 1
    }

    fun sort(
        servers: List<FreeOpenVpnServer>,
        sort: FreeSort,
        measuredPing: Map<String, Int?>
    ): List<FreeOpenVpnServer> {
        fun ping(server: FreeOpenVpnServer): Int =
            measuredPing[server.id] ?: server.pingMs ?: Int.MAX_VALUE
        return when (sort) {
            // الافتراضي: الأسرع ردّاً فعلياً أولاً مهما كان منفذه،
            // ثم غير المختبر بطبقة الاتصال (TCP 443 أولاً)،
            // والصامت أخيراً دائماً
            FreeSort.PING -> servers.sortedWith(
                compareBy<FreeOpenVpnServer> { probeTier(it, measuredPing) }
                    .thenBy {
                        if (probeTier(it, measuredPing) == 0) 0
                        else connectionTier(it)
                    }
                    // خادم متطوع مشبع بمئات الجلسات يصمت/يبطأ
                    // مهما كان بينجه المعلن؛ الأهدأ أولاً
                    .thenBy { if (it.sessions > BUSY_SESSIONS) 1 else 0 }
                    .thenBy { ping(it) }
                    .thenByDescending { it.score }
                    .thenByDescending { it.speedBps }
            )
            FreeSort.SPEED -> servers.sortedWith(
                compareBy<FreeOpenVpnServer> { probeTier(it, measuredPing) }
                    .thenByDescending { it.speedBps }
            )
            FreeSort.COUNTRY -> servers.sortedWith(
                compareBy<FreeOpenVpnServer> { probeTier(it, measuredPing) }
                    .thenBy { it.country }
                    .thenBy { connectionTier(it) }
                    .thenBy { ping(it) }
            )
        }
    }

    /**
     * تنويع جشع: إعادة ترتيب تحافظ على الأفضلية الأصلية قدر
     * الإمكان لكن تعاقب تكرار نفس الدولة+المنفذ ونفس شبكة /24.
     * قائمة VPN Gate تتصدرها عناقيد من مشغّل واحد (عشرات عناوين
     * اليابان على 443 مثلاً)؛ إن حُجب العنقود أو مات، حرق السلسلة
     * كل محاولاتها عليه عبثاً بينما خادم بدولة/منفذ آخر يعمل —
     * كما حدث على موبايل أحمد: أربع محاولات WAIT صامتة ثم نجاح
     * خادم يابان على منفذ 1820. التنويع يوزع المحاولات مبكراً.
     */
    fun diversify(servers: List<FreeOpenVpnServer>): List<FreeOpenVpnServer> {
        val remaining = servers.toMutableList()
        val out = mutableListOf<FreeOpenVpnServer>()
        fun subnet(ip: String): String =
            ip.substringBeforeLast('.', ip)
        while (remaining.isNotEmpty()) {
            var bestIndex = 0
            var bestScore = Int.MAX_VALUE
            for ((index, candidate) in remaining.withIndex()) {
                var score = index
                for (picked in out) {
                    if (picked.countryCode == candidate.countryCode &&
                        picked.port == candidate.port
                    ) score += 1200
                    if (subnet(picked.ip) == subnet(candidate.ip)) score += 2000
                    if (picked.port == candidate.port) score += 20
                    if (picked.countryCode == candidate.countryCode) score += 1000
                }
                if (score < bestScore) {
                    bestScore = score
                    bestIndex = index
                }
            }
            out += remaining.removeAt(bestIndex)
        }
        return out
    }

    /** أقصى محاولات سلسلة «جرّب اللي بعده» التلقائية لخادم مجاني. */
    const val MAX_CHAIN_ATTEMPTS = 5

    /**
     * مرشحو سلسلة الانتقال التلقائي عند تعليق/فشل خادم مجاني:
     * الخادم المختار أولاً (قرار المستخدم حتى لو عُلّم صامتاً)،
     * ثم الأسرع ردّاً فعلياً من بقية القائمة المرئية، ثم غير
     * المختبر بترتيبه الحالي. الصامتون لا يدخلون إلا حشواً
     * أخيراً إن لم تكفِ البدائل الأفضل، لأن صمت الفحص قد
     * يكون كاذباً (فلترة/ضياع حزمة) والسلسلة الفارغة أسوأ.
     * [ordered] هي القائمة بعد الفلاتر والترتيب الحاليين.
     */
    fun chainCandidates(
        ordered: List<FreeOpenVpnServer>,
        chosen: FreeOpenVpnServer,
        measuredPing: Map<String, Int?>,
        maxAttempts: Int = MAX_CHAIN_ATTEMPTS
    ): List<FreeOpenVpnServer> {
        if (maxAttempts <= 0) return emptyList()
        fun subnet(ip: String): String = ip.substringBeforeLast('.', ip)
        // جودة أساسية عبر كل الطبقات، ثم اختيار جشع واحد يرى
        // المختار وكل ما اختير بعده. قبل ذلك كانت كل طبقة
        // تُنوَّع وحدها وتُلحق بالتالية، فإذا كان الردّادون كلهم
        // Japan صارت السلسلة كلها Japan رغم دول أخرى غير مختبرة
        // في القائمة (سجل أحمد 2026-12-18: 189 خادماً وكل
        // المحاولات Japan). الآن دولة مختلفة غير مختبرة تتقدم
        // على ردّاد آخر من دولة/عنقود فشل للتو، بينما الصامت
        // المختلف لا يتقدم على ردّاد من نفس الدولة إلا أخيراً.
        val pool = ordered.filter { it.id != chosen.id }
            .distinctBy { it.id }
            .sortedWith(
                compareBy<FreeOpenVpnServer> { probeTier(it, measuredPing) }
                    .thenBy { if (it.sessions > BUSY_SESSIONS) 1 else 0 }
                    .thenBy {
                        measuredPing[it.id] ?: it.pingMs ?: Int.MAX_VALUE
                    }
                    .thenBy { connectionTier(it) }
                    .thenByDescending { it.score }
                    .thenByDescending { it.speedBps }
            )
        val picked = mutableListOf(chosen)
        val remaining = pool.toMutableList()
        while (picked.size < maxAttempts && remaining.isNotEmpty()) {
            var bestIndex = 0
            var bestScore = Int.MAX_VALUE
            for ((index, candidate) in remaining.withIndex()) {
                var score = index
                score += when (probeTier(candidate, measuredPing)) {
                    0 -> 0
                    1 -> 100
                    else -> 10_000
                }
                if (candidate.sessions > BUSY_SESSIONS) score += 20
                for (already in picked) {
                    if (already.countryCode.isNotEmpty() &&
                        already.countryCode == candidate.countryCode
                    ) score += 1_000
                    if (subnet(already.ip) == subnet(candidate.ip)) {
                        score += 2_000
                    }
                    if (already.port == candidate.port) score += 20
                }
                if (score < bestScore) {
                    bestScore = score
                    bestIndex = index
                }
            }
            picked += remaining.removeAt(bestIndex)
        }
        return picked
    }

    /** جلسات فوق هذا الحد = خادم متطوع مشبع يُؤخَّر في الترتيب. */
    const val BUSY_SESSIONS = 80

    /**
     * دمج قوائم VPN Gate من أكثر من مصدر لنفس البيانات:
     * الرسمي يوزّع مجموعات جزئية دوّارة تتغير كل ~30 دقيقة،
     * والمرآة لقطة أخرى منها، فالاتحاد يضاعف المجمّع تقريباً
     * ويكسر احتكار عنقود واحد لمنفذ 443. التكرار بالمعرّف
     * يُحسم لصالح القائمة الأولى (الرسمي). نقي وقابل للاختبار.
     */
    fun mergeServers(
        lists: List<List<FreeOpenVpnServer>>
    ): List<FreeOpenVpnServer> {
        val byId = LinkedHashMap<String, FreeOpenVpnServer>()
        for (list in lists) {
            for (server in list) byId.putIfAbsent(server.id, server)
        }
        return byId.values.toList()
    }

    /** هل الخادم TCP 443 (الأرجح عبوراً على شبكات الموبايل)؟ */
    fun isTcp443(server: FreeOpenVpnServer): Boolean =
        server.protocol.equals("tcp", ignoreCase = true) &&
            server.port == 443

    /**
     * أسرع خادم TCP 443 ردّ فعلياً على الفحص، أو null إن لم يرد
     * أيٌّ منها بعد. الرد الفعلي وحده يصلح أساساً لزر «الأسرع»:
     * بينج VPN Gate المعلن قديم ولا يثبت أن الخادم حي على شبكة
     * المستخدم. التعادل يُحسم بالسرعة المعلنة الأعلى.
     */
    fun fastestTcp443Responder(
        servers: List<FreeOpenVpnServer>,
        measuredPing: Map<String, Int?>
    ): FreeOpenVpnServer? = servers
        .filter { isTcp443(it) && measuredPing[it.id] != null }
        .minWithOrNull(
            compareBy<FreeOpenVpnServer> {
                measuredPing[it.id] ?: Int.MAX_VALUE
            }.thenByDescending { it.speedBps }
        )

    /** أقصى خوادم تُفحص عند ضغطة «الأسرع» بلا ردّاد معروف. */
    const val FASTEST_PROBE_LIMIT = 30

    /**
     * مرشحو فحص ضغطة «الأسرع» حين لا ردّاد TCP 443 معروفاً:
     * غير المختبر أولاً ثم الصامت (إعادة فحص صريحة بطلب
     * المستخدم قد تنجح بعد تبدّل الشبكة)، منوَّعين حتى لا
     * يستهلك عنقود دولة/شبكة واحد كل الفحص، وبحد صارم.
     */
    fun fastestProbeTargets(
        servers: List<FreeOpenVpnServer>,
        measuredPing: Map<String, Int?>,
        limit: Int = FASTEST_PROBE_LIMIT
    ): List<FreeOpenVpnServer> {
        if (limit <= 0) return emptyList()
        val tcp443 = servers.filter { isTcp443(it) }
        fun byAdvertised(list: List<FreeOpenVpnServer>) = list.sortedWith(
            compareBy<FreeOpenVpnServer> { it.pingMs ?: Int.MAX_VALUE }
                .thenByDescending { it.speedBps }
        )
        val unprobed = diversify(
            byAdvertised(tcp443.filter { probeTier(it, measuredPing) == 1 })
        )
        val silent = diversify(
            byAdvertised(tcp443.filter { probeTier(it, measuredPing) == 2 })
        )
        return (unprobed + silent).distinctBy { it.id }.take(limit)
    }
}

/** تحليل قوائم روابط V2Ray العامة؛ نقي وقابل لاختبار الوحدة. */
object FreeXrayParser {

    const val MAX_CONTENT_BYTES = 4 * 1024 * 1024
    const val MAX_SERVERS = 400

    private val ALLOWED = setOf(
        XrayProtocol.SHADOWSOCKS, XrayProtocol.VMESS, XrayProtocol.VLESS
    )
    private val LINK_RE = Regex("""(?i)\b(vmess|vless|ss)://[^\s"'<>]+""")

    fun parse(
        content: String,
        source: String = "",
        maxServers: Int = MAX_SERVERS
    ): List<FreeXrayServer> {
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_CONTENT_BYTES) {
            L10n.t("قائمة الخوادم المجانية أكبر من الحد المسموح.")
        }
        var text = content.removePrefix("﻿")
        if (!LINK_RE.containsMatchIn(text)) {
            // قوائم كثيرة تأتي base64 كلياً
            val compact = text.filter { !it.isWhitespace() }
            text = runCatching {
                String(Base64.getMimeDecoder().decode(compact), Charsets.UTF_8)
            }.getOrDefault(text)
        }
        val servers = mutableListOf<FreeXrayServer>()
        val seen = mutableSetOf<String>()
        for (match in LINK_RE.findAll(text)) {
            if (servers.size >= maxServers) break
            val raw = match.value.trim().trimEnd(',', ';')
            val parsed = runCatching { XrayLinkParser.parse(raw) }.getOrNull()
                ?: continue
            if (parsed.protocol !in ALLOWED) continue
            val server = FreeXrayServer(raw, parsed, countryCodeOf(parsed.name), source)
            if (seen.add(server.id)) servers += server
        }
        require(servers.isNotEmpty()) {
            L10n.t("قائمة خوادم V2Ray المجانية فارغة أو غير صالحة حالياً.")
        }
        return servers
    }

    /**
     * دمج قوائم مصادر متعددة بالتناوب (واحد من كل مصدر بالدور)
     * مع إزالة التكرار بالمعرّف، حتى لا يدفن مصدرٌ واحد القائمة
     * بأول روابطه ولا يختفي المصدر الثاني خلف حد العدد.
     * مصدر فاسد/فارغ يُتخطى ما دام غيره صالحاً.
     */
    fun merge(
        sources: List<Pair<String, String>>,
        perSourceCap: Int = 250
    ): List<FreeXrayServer> {
        val lists = sources.mapNotNull { (label, content) ->
            runCatching { parse(content, label, perSourceCap) }.getOrNull()
        }
        require(lists.isNotEmpty()) {
            L10n.t("قائمة خوادم V2Ray المجانية فارغة أو غير صالحة حالياً.")
        }
        val out = mutableListOf<FreeXrayServer>()
        val seen = mutableSetOf<String>()
        var index = 0
        while (out.size < MAX_SERVERS) {
            var added = false
            for (list in lists) {
                if (index < list.size) {
                    added = true
                    val server = list[index]
                    if (seen.add(server.id)) out += server
                    if (out.size >= MAX_SERVERS) break
                }
            }
            if (!added) break
            index++
        }
        return out
    }

    /** رمز دولة من بداية اسم الرابط: علم + US-… أو US-… */
    internal fun countryCodeOf(name: String): String {
        val cleaned = name.trim()
            .replace(Regex("^[\\uD83C\\uDDE6-\\uD83C\\uDDFF]{2}"), "")
            .trim()
        val prefix = cleaned.takeWhile { it.isLetter() }
        return if (prefix.length == 2) prefix.uppercase() else ""
    }

    fun sort(
        servers: List<FreeXrayServer>,
        sort: FreeSort,
        measuredPing: Map<String, Int?>
    ): List<FreeXrayServer> = when (sort) {
        FreeSort.PING, FreeSort.SPEED -> servers.sortedBy {
            measuredPing[it.id] ?: Int.MAX_VALUE
        }
        FreeSort.COUNTRY -> servers.sortedWith(
            compareBy<FreeXrayServer> { it.countryCode.ifEmpty { "ZZ" } }
                .thenBy { measuredPing[it.id] ?: Int.MAX_VALUE }
        )
    }
}

/** جلب HTTPS فقط من مصادر ثابتة، بمهلات وحد حجم وتحويلات آمنة. */
object FreeServersFetcher {

    const val OPENVPN_URL = "https://www.vpngate.net/api/iphone/"

    /**
     * مرآة عامة لنفس CSV الخاص بـ VPN Gate (تُحدَّث آلياً)؛
     * تُستخدم فقط إن فشل المصدر الرسمي — vpngate.net محجوب أو
     * يقطع الاتصال على بعض الشبكات، وبدون بديل يتجمد الكاش
     * على خوادم ميتة. نفس التحليل والتحقق الكامل يطبق عليها.
     */
    const val OPENVPN_MIRROR_URL =
        "https://raw.githubusercontent.com/GeorgeXie2333/vpngate-list-mirror/main/data/vpngate.csv"

    /** نفس ملف المرآة عبر jsDelivr إن حُجب raw.githubusercontent. */
    const val OPENVPN_MIRROR_CDN_URL =
        "https://cdn.jsdelivr.net/gh/GeorgeXie2333/vpngate-list-mirror@latest/data/vpngate.csv"
    const val XRAY_URL =
        "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/sub/sub_merge.txt"

    /** مصدر V2Ray عام ثانٍ (يُحدَّث آلياً كل ~15 دقيقة). */
    const val XRAY_URL_2 =
        "https://raw.githubusercontent.com/barry-far/V2ray-config/main/All_Configs_Sub.txt"
    const val XRAY_SOURCE_1 = "V2RayAggregator"
    const val XRAY_SOURCE_2 = "barry-far"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5

    /**
     * حد تزامن جلب المصادر: مصدرا V2Ray معاً بدل التسلسل
     * (كان الفاشل البطيء يؤخر الناجح بمهلته كاملة)، دون فتح
     * اتصالات أكثر من عدد المصادر الثابتة أصلاً.
     */
    const val MAX_PARALLEL_SOURCES = 2

    /**
     * تنفيذ مهام جلب بتوازٍ محدود مع الحفاظ على ترتيب الإدخال
     * في النتائج وعزل فشل كل مهمة عن غيرها. نقي عن الشبكة
     * (الدالة تُمرَّر) فيُختبر بمهام اصطناعية.
     */
    internal fun <T> fetchInParallel(
        tasks: List<() -> T>,
        maxParallel: Int = MAX_PARALLEL_SOURCES
    ): List<Result<T>> {
        if (tasks.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(
            minOf(maxParallel.coerceAtLeast(1), tasks.size)
        ) { runnable ->
            Thread(runnable, "hero-free-fetch").apply { isDaemon = true }
        }
        return try {
            val futures: List<Future<T>> = tasks.map { task ->
                pool.submit(Callable { task() })
            }
            futures.map { future ->
                runCatching { future.get() }
                    .recoverCatching { error ->
                        // فك غلاف ExecutionException حتى يصل
                        // الخطأ الأصلي برسائله العربية كما كان
                        throw (error.cause ?: error)
                    }
            }
        } finally {
            pool.shutdown()
        }
    }

    /** قوائم OpenVPN الصالحة + من أين جاءت. */
    class OpenVpnFetch(
        /** محتويات CSV صالحة التحليل، الرسمي أولاً إن نجح. */
        val sources: List<String>,
        val usedOfficial: Boolean,
        val usedMirror: Boolean
    )

    /**
     * جلب قائمة VPN Gate من الرسمي والمرآة معاً ودمجهما:
     * كلٌّ منهما مجموعة جزئية دوّارة من نفس البيانات تتغير
     * كل ~30 دقيقة، فالاتحاد أوسع وأقل عنقودية من أيٍّ وحده.
     * مصدر يفشل جلباً أو تحليلاً (بوابة أسيرة/محتوى فاسد)
     * لا يقتل الآخر؛ والمرآة لها بديل توزيع jsDelivr إن
     * حُجب raw. التحليل الكامل نفسه يطبق على الكل.
     */
    fun fetchOpenVpn(): OpenVpnFetch {
        val results = fetchInParallel(
            listOf(
                {
                    // مهلة أقصر للرسمي: إن علّق على شبكة
                    // المستخدم لا ننتظره طويلاً
                    fetch(
                        OPENVPN_URL, VpnGateParser.MAX_CONTENT_BYTES,
                        connectTimeoutMs = 6_000, readTimeoutMs = 10_000
                    )
                },
                {
                    try {
                        fetch(
                            OPENVPN_MIRROR_URL,
                            VpnGateParser.MAX_CONTENT_BYTES
                        )
                    } catch (raw: Exception) {
                        fetch(
                            OPENVPN_MIRROR_CDN_URL,
                            VpnGateParser.MAX_CONTENT_BYTES
                        )
                    }
                }
            )
        )
        val sources = mutableListOf<String>()
        var usedOfficial = false
        var usedMirror = false
        var lastError: Exception? = null
        results.forEachIndexed { index, result ->
            result.fold(
                onSuccess = { content ->
                    // تحليل فعلي الآن: محتوى 200 فاسد لا يُحفظ
                    // ولا يمنع المصدر الآخر
                    val valid = runCatching {
                        VpnGateParser.parse(content).isNotEmpty()
                    }.getOrDefault(false)
                    if (valid) {
                        sources += content
                        if (index == 0) usedOfficial = true
                        else usedMirror = true
                    } else if (lastError == null) {
                        lastError = IllegalArgumentException(
                            L10n.t("قائمة خوادم VPN Gate فارغة أو غير صالحة حالياً.")
                        )
                    }
                },
                onFailure = { error ->
                    if (lastError == null) {
                        lastError = error as? Exception
                            ?: IllegalStateException(error)
                    }
                }
            )
        }
        if (sources.isEmpty()) {
            throw lastError ?: IllegalArgumentException(
                L10n.t("تعذر جلب قائمة الخوادم المجانية. جرّب لاحقاً.")
            )
        }
        return OpenVpnFetch(sources, usedOfficial, usedMirror)
    }

    /** نتيجة جلب مصادر V2Ray: الناجح منها وأسماء الفاشل. */
    class XrayFetch(
        val sources: List<Pair<String, String>>,
        val failedLabels: List<String>
    )

    fun fetchXraySources(): XrayFetch {
        val sources = listOf(
            XRAY_SOURCE_1 to XRAY_URL,
            XRAY_SOURCE_2 to XRAY_URL_2
        )
        // المصدران بالتوازي المحدود: بطء/فشل أحدهما لا يؤخر
        // الآخر، والترتيب في النتيجة ثابت كترتيب المصادر حتى
        // لا يتغير وسم الكاش ولا دمج القوائم بسباق الشبكة.
        // مصدرا OpenVPN (رسمي ثم مرآة) يبقيان تسلسليين قصداً:
        // المرآة احتياط عند الفشل فقط، وجلبها دائماً بالتوازي
        // يضاعف حجم القائمة المستهلك بلا فائدة.
        val results = fetchInParallel(
            sources.map { (_, url) ->
                { fetch(url, FreeXrayParser.MAX_CONTENT_BYTES) }
            }
        )
        val ok = mutableListOf<Pair<String, String>>()
        val failed = mutableListOf<String>()
        var lastError: Exception? = null
        for ((index, result) in results.withIndex()) {
            val label = sources[index].first
            result.fold(
                onSuccess = { content -> ok += label to content },
                onFailure = { error ->
                    failed += label
                    lastError = error as? Exception
                        ?: IllegalStateException(error)
                }
            )
        }
        if (ok.isEmpty()) {
            throw lastError ?: IllegalArgumentException(
                L10n.t("تعذر جلب قائمة الخوادم المجانية. جرّب لاحقاً.")
            )
        }
        return XrayFetch(ok, failed)
    }

    private fun fetch(
        rawUrl: String,
        maxBytes: Int,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): String {
        var current = rawUrl
        var redirects = 0
        while (true) {
            val connection = URL(current).openConnection()
            require(connection is HttpsURLConnection) {
                L10n.t("مصدر الخوادم المجانية يجب أن يكون HTTPS فقط.")
            }
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "text/plain, text/csv, */*;q=0.8")
            connection.setRequestProperty("User-Agent", "HeroVPN (Android)")
            try {
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val declared = connection.contentLengthLong
                        require(declared < 0 || declared <= maxBytes) {
                            L10n.t("قائمة الخوادم المجانية أكبر من الحد المسموح.")
                        }
                        val bytes = connection.inputStream.use { input ->
                            val buffer = ByteArray(64 * 1024)
                            val out = java.io.ByteArrayOutputStream()
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                                require(out.size() <= maxBytes) {
                                    L10n.t("قائمة الخوادم المجانية أكبر من الحد المسموح.")
                                }
                            }
                            out.toByteArray()
                        }
                        return String(bytes, Charsets.UTF_8)
                    }
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                            ?: throw IllegalArgumentException(
                                L10n.t("تعذر جلب قائمة الخوادم المجانية. جرّب لاحقاً.")
                            )
                        if (++redirects > MAX_REDIRECTS) {
                            throw IllegalArgumentException(
                                L10n.t("تعذر جلب قائمة الخوادم المجانية. جرّب لاحقاً.")
                            )
                        }
                        val resolved = URI(current).resolve(location).toString()
                        require(resolved.startsWith("https://")) {
                            L10n.t("مصدر الخوادم المجانية يجب أن يكون HTTPS فقط.")
                        }
                        current = resolved
                    }
                    else -> throw IllegalArgumentException(
                        L10n.t("تعذر جلب قائمة الخوادم المجانية (HTTP $code). جرّب لاحقاً.")
                    )
                }
            } finally {
                connection.disconnect()
            }
        }
    }
}

/**
 * فحص استجابة فعلي لخادم OpenVPN، أعمق من مجرد فتح TCP:
 * نرسل حزمة P_CONTROL_HARD_RESET_CLIENT_V2 دنيا (نفس أول
 * حزمة يرسلها أي عميل OpenVPN، بلا أي بيانات اعتماد) وننتظر
 * رد الخادم بحزمة تحكم OpenVPN صالحة. فتح TCP وحده كان
 * يكذب على شبكة أحمد: الاتصال فتح وعلّق في WAIT لأن الخادم
 * لم يرد أصلاً، فظهر «يرد» وهو صامت.
 *
 * يعمل على TCP (بإطار طول بايتين) وعلى UDP (حزمة مباشرة).
 * حدوده: خادم يفرض tls-auth/tls-crypt لن يرد على حزمة بلا
 * HMAC فيظهر صامتاً رغم أنه قد يعمل بملفه الكامل؛ لذلك
 * الصامت يُعلَّم ويتأخر ولا يُحذف من القائمة، واختيار
 * المستخدم الصريح له يبقى ممكناً. لا تُرسل أي بيانات بروفايل.
 */
object FreeServerProbe {

    // أكواد عمليات OpenVPN (opcode في أعلى 5 بتات من أول بايت)
    private const val OP_HARD_RESET_CLIENT_V2 = 7
    private val SERVER_OPCODES = setOf(
        4,  // P_CONTROL_V1
        5,  // P_ACK_V1
        8,  // P_CONTROL_HARD_RESET_SERVER_V2
        10  // P_CONTROL_HARD_RESET_SERVER_V3
    )

    private val random = SecureRandom()

    /** مهلة حل DNS داخل مهلة الفحص الكلية. */
    const val DNS_TIMEOUT_MS = 1_500

    /**
     * حل DNS بمهلة صريحة: InetSocketAddress(host, port) يحل
     * الاسم حاجباً بلا أي مهلة، فاسم مضيف بطيء/محجوب كان
     * يعلّق خيط الفحص أضعاف مهلته المعلنة ويحبس مكاناً في
     * توازي الفحص. الحل يجري على مجمع محدود الخيوط (لا إغراق
     * لمحلل الشبكة مهما كثرت الخوادم المفحوصة) وننتظره بمهلة
     * فقط؛ العناوين الرقمية لا تحتاج DNS أصلاً فتمر مباشرة.
     * [resolver] قابل للحقن للاختبار دون شبكة حقيقية.
     */
    internal fun resolveWithTimeout(
        host: String,
        timeoutMs: Int,
        resolver: (String) -> InetAddress = { InetAddress.getByName(it) }
    ): InetAddress? {
        val name = host.trim()
        if (name.isEmpty() || timeoutMs <= 0) return null
        if (isIpLiteral(name)) {
            return runCatching { resolver(name) }.getOrNull()
        }
        val future = dnsPool.submit(Callable { resolver(name) })
        return try {
            future.get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // الحل الأصلي قد لا يقبل المقاطعة، لكن خيوط المجمع
            // محدودة فلا يتراكم عمل بلا حد؛ نحرر الفحص فوراً
            future.cancel(true)
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') ||
            host.split('.').let { parts ->
                parts.size == 4 && parts.all { part ->
                    part.isNotEmpty() && part.all { it.isDigit() } &&
                        (part.toIntOrNull() ?: 256) in 0..255
                }
            }

    /** حد خيوط حل DNS المتزامنة مهما بلغ توازي الفحص. */
    private const val MAX_PARALLEL_DNS = 8
    private val dnsPool = Executors.newFixedThreadPool(MAX_PARALLEL_DNS) {
        runnable ->
        Thread(runnable, "hero-probe-dns").apply { isDaemon = true }
    }

    /** حزمة hard-reset دنيا: opcode + session id + لا acks + packet id. */
    fun hardResetPacket(sessionId: ByteArray): ByteArray {
        require(sessionId.size == 8)
        val packet = ByteArray(1 + 8 + 1 + 4)
        packet[0] = (OP_HARD_RESET_CLIENT_V2 shl 3).toByte()
        sessionId.copyInto(packet, 1)
        packet[9] = 0 // عدد الـ ack packet ids
        // packet id = 0 (أربعة بايتات صفرية أصلاً)
        return packet
    }

    /** هل هذه حزمة تحكم OpenVPN من خادم؟ تحقق نقي قابل للاختبار. */
    fun isServerReply(packet: ByteArray, length: Int): Boolean {
        if (length < 1 + 8 + 1) return false
        val opcode = (packet[0].toInt() and 0xFF) ushr 3
        return opcode in SERVER_OPCODES
    }

    /**
     * قياس زمن رد OpenVPN الفعلي بالمللي ثانية، أو null إن لم
     * يرد الخادم رداً صالحاً خلال المهلة (صامت/مفلتر/ميت).
     * حاجب — يُستدعى من خيط خلفي فقط.
     */
    fun openVpnPingMs(
        host: String,
        port: Int,
        protocol: String,
        timeoutMs: Int = 4_000
    ): Int? {
        if (host.isBlank() || port !in 1..65535) return null
        val sessionId = ByteArray(8).also { random.nextBytes(it) }
        val packet = hardResetPacket(sessionId)
        val started = System.nanoTime()
        // حل DNS داخل الميزانية: مهلته جزء من مهلة الفحص
        // الكلية لا إضافة فوقها
        val address = resolveWithTimeout(
            host, minOf(DNS_TIMEOUT_MS, timeoutMs)
        ) ?: return null
        val remainingMs = timeoutMs -
            ((System.nanoTime() - started) / 1_000_000).toInt()
        if (remainingMs <= 0) return null
        val ok = try {
            if (protocol.equals("udp", ignoreCase = true)) {
                probeUdp(address, port, packet, remainingMs)
            } else {
                probeTcp(address, port, packet, remainingMs)
            }
        } catch (e: Exception) {
            false
        }
        if (!ok) return null
        return ((System.nanoTime() - started) / 1_000_000)
            .toInt().coerceAtLeast(1)
    }

    private fun probeTcp(
        address: InetAddress,
        port: Int,
        packet: ByteArray,
        timeoutMs: Int
    ): Boolean {
        // محاولتان داخل الميزانية: اتصال TCP واحد ضائع/بطيء
        // على بيانات موبايل مزدحمة كان يعلّم خادماً حياً صامتاً
        val deadline = System.currentTimeMillis() + timeoutMs
        repeat(2) { attempt ->
            val remainingTotal =
                (deadline - System.currentTimeMillis()).toInt()
            if (remainingTotal <= 300) return false
            val budget = if (attempt == 0) {
                maxOf(800, remainingTotal * 2 / 3)
            } else {
                remainingTotal
            }
            if (probeTcpOnce(address, port, packet, budget)) return true
        }
        return false
    }

    private fun probeTcpOnce(
        address: InetAddress,
        port: Int,
        packet: ByteArray,
        timeoutMs: Int
    ): Boolean {
        return try {
            Socket().use { socket ->
                val deadline = System.currentTimeMillis() + timeoutMs
                socket.connect(InetSocketAddress(address, port), timeoutMs)
                // إطار TCP في OpenVPN: طول بايتين big-endian ثم الحزمة
                val framed = ByteArray(2 + packet.size)
                framed[0] = (packet.size ushr 8).toByte()
                framed[1] = packet.size.toByte()
                packet.copyInto(framed, 2)
                socket.getOutputStream().write(framed)
                socket.getOutputStream().flush()
                val input = socket.getInputStream()
                fun remaining(): Int =
                    (deadline - System.currentTimeMillis()).toInt()
                if (remaining() <= 0) return false
                socket.soTimeout = remaining()
                val hi = input.read()
                if (hi < 0) return false
                if (remaining() <= 0) return false
                socket.soTimeout = remaining()
                val lo = input.read()
                if (lo < 0) return false
                val length = (hi shl 8) or lo
                if (length !in 10..65_535) return false
                val reply = ByteArray(minOf(length, 64))
                var read = 0
                while (read < reply.size) {
                    if (remaining() <= 0) return false
                    socket.soTimeout = remaining()
                    val n = input.read(reply, read, reply.size - read)
                    if (n < 0) break
                    read += n
                }
                isServerReply(reply, read)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun probeUdp(
        address: InetAddress,
        port: Int,
        packet: ByteArray,
        timeoutMs: Int
    ): Boolean {
        DatagramSocket().use { socket ->
            // محاولتان: حزمة UDP واحدة ضائعة على شبكة موبايل
            // كانت تعلّم خادماً شغالاً صامتاً
            repeat(2) {
                socket.soTimeout = maxOf(500, timeoutMs / 2)
                socket.send(DatagramPacket(packet, packet.size, address, port))
                val buffer = ByteArray(2048)
                val reply = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(reply)
                } catch (e: Exception) {
                    return@repeat
                }
                // الرد يجب أن يأتي من نفس الخادم لا من أي مصدر آخر
                if (reply.address == address && reply.port == port &&
                    isServerReply(buffer, reply.length)
                ) {
                    return true
                }
            }
            return false
        }
    }

    /** قياس وصول TCP خفيف لخوادم V2Ray؛ لا يثبت صحة بيانات الدخول. */
    fun tcpPingMs(host: String, port: Int, timeoutMs: Int = 2_500): Int? {
        if (host.isBlank() || port !in 1..65535) return null
        val started = System.nanoTime()
        // أسماء مضيفي V2Ray هي الحالة الشائعة هنا: حل DNS
        // بمهلة داخل ميزانية الفحص، لا حجب بلا حد قبلها
        val address = resolveWithTimeout(
            host, minOf(DNS_TIMEOUT_MS, timeoutMs)
        ) ?: return null
        val remainingMs = timeoutMs -
            ((System.nanoTime() - started) / 1_000_000).toInt()
        if (remainingMs <= 0) return null
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, port), remainingMs)
            }
            ((System.nanoTime() - started) / 1_000_000).toInt().coerceAtLeast(1)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * كاش محلي للقوائم الخام + وقت آخر تحديث + إقرار تحذير V2Ray.
 * القوائم عامة، لكنها تحتوي بيانات اعتماد عامة منشورة؛ تبقى في
 * تخزين التطبيق الخاص ولا تُسجَّل أبداً.
 */
class FreeServersCache(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * حفظ قوائم OpenVPN (رسمي/مرآة) كلٌّ في ملفها حتى يُدمجا
     * عند التحميل كما جُلبا؛ قائمة واحدة تمسح الأخرى حتى لا
     * تعود مجموعة قديمة للدمج بعد تحديث ناجح بمصدر واحد.
     */
    fun saveOpenVpnSources(sources: List<String>) {
        save(FILE_OPENVPN, KEY_OPENVPN_TIME, sources.firstOrNull() ?: "")
        val second = sources.getOrNull(1)
        runCatching {
            val file = File(appContext.filesDir, FILE_OPENVPN_2)
            if (second.isNullOrBlank()) file.delete()
            else file.writeText(second, Charsets.UTF_8)
        }
    }

    fun saveXraySources(sources: List<Pair<String, String>>) {
        // الحفظ بالوسم لا بالموضع: إن نجح المصدر الثاني وحده
        // لا يُحفظ في ملف الأول فيُعرض بوسم كاذب، وكاش المصدر
        // الغائب يبقى كما هو بدل مسحه بفراغ
        for ((label, content) in sources) {
            when (label) {
                FreeServersFetcher.XRAY_SOURCE_1 ->
                    save(FILE_XRAY, KEY_XRAY_TIME, content)
                FreeServersFetcher.XRAY_SOURCE_2 -> runCatching {
                    File(appContext.filesDir, FILE_XRAY_2)
                        .writeText(content, Charsets.UTF_8)
                    prefs.edit()
                        .putLong(KEY_XRAY_TIME, System.currentTimeMillis())
                        .apply()
                }
            }
        }
    }

    /** قوائم OpenVPN المحفوظة ووقت تحديثها، أو null. */
    fun loadOpenVpnSources(): Pair<List<String>, Long>? {
        val first = load(FILE_OPENVPN, KEY_OPENVPN_TIME) ?: return null
        val sources = mutableListOf(first.first)
        val secondFile = File(appContext.filesDir, FILE_OPENVPN_2)
        if (secondFile.isFile && secondFile.length() <= MAX_CACHE_BYTES) {
            runCatching { secondFile.readText(Charsets.UTF_8) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { sources += it }
        }
        return sources to first.second
    }

    /** مصادر V2Ray المحفوظة (وسم + محتوى) ووقت آخر تحديث. */
    fun loadXraySources(): Pair<List<Pair<String, String>>, Long>? {
        val first = load(FILE_XRAY, KEY_XRAY_TIME) ?: return null
        val sources = mutableListOf(
            FreeServersFetcher.XRAY_SOURCE_1 to first.first
        )
        val second = runCatching {
            File(appContext.filesDir, FILE_XRAY_2).readText(Charsets.UTF_8)
        }.getOrNull()
        if (!second.isNullOrBlank()) {
            sources += FreeServersFetcher.XRAY_SOURCE_2 to second
        }
        return sources to first.second
    }

    var xrayWarningAcknowledged: Boolean
        get() = prefs.getBoolean(KEY_XRAY_ACK, false)
        set(value) = prefs.edit().putBoolean(KEY_XRAY_ACK, value).apply()

    /**
     * نتائج فحص OpenVPN الفعلي محفوظة لفترة قصيرة حتى لا يعيد
     * فتح القسم تجربة الخوادم الصامتة من الصفر. لكل نتيجة وقتها
     * وتنتهي وحدها بعد [PROBE_TTL_MS]: قبل ذلك كان حفظ أي نتيجة
     * جديدة يجدّد وقت الكاش كله، فالردّاد الذي مات منذ أيام بقي
     * «ردّاداً» في مقدمة القائمة والسلسلة ولا يُعاد فحصه أبداً —
     * آلية «عملت أولاً ثم توقفت». النتائج أيضاً مقيدة بنوع
     * الشبكة (واي فاي/بيانات): ردّاد على الواي فاي قد يكون
     * صامتاً على بيانات الموبايل والعكس.
     */
    fun mergeProbeResults(
        results: Map<String, Int?>,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, Int?> {
        val scope = networkScope()
        val merged = FreeProbeResults.merge(
            old = storedProbeEntries(scope),
            newResults = results,
            nowMs = nowMs,
            ttlMs = PROBE_TTL_MS
        )
        prefs.edit()
            .putString(KEY_PROBE_RESULTS, FreeProbeResults.encode(merged))
            .putString(KEY_PROBE_SCOPE, scope)
            .apply()
        return merged.mapValues { it.value.first }
    }

    fun loadProbeResults(
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, Int?> =
        FreeProbeResults.fresh(storedProbeEntries(networkScope()), nowMs, PROBE_TTL_MS)
            .mapValues { it.value.first }

    /** نتائج الفحص الطازجة مع أوقاتها لإعادة التحقق من الردّادين القدامى. */
    fun loadProbeEntries(
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, Pair<Int?, Long>> =
        FreeProbeResults.fresh(
            storedProbeEntries(networkScope()), nowMs, PROBE_TTL_MS
        )

    private fun storedProbeEntries(
        scope: String
    ): Map<String, Pair<Int?, Long>> {
        if (prefs.getString(KEY_PROBE_SCOPE, null) != scope) {
            return emptyMap()
        }
        return FreeProbeResults.decodeEntries(
            prefs.getString(KEY_PROBE_RESULTS, null)
        )
    }

    /** نوع الشبكة الحالية نطاقاً لنتائج الفحص؛ بلا أي معرّف شخصي. */
    private fun networkScope(): String = runCatching {
        val manager = appContext.getSystemService(
            Context.CONNECTIVITY_SERVICE
        ) as? ConnectivityManager ?: return@runCatching "unknown"
        val network = manager.activeNetwork ?: return@runCatching "none"
        val caps = manager.getNetworkCapabilities(network)
            ?: return@runCatching "unknown"
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                "ethernet"
            else -> "other"
        }
    }.getOrDefault("unknown")

    /** وقت آخر فحص تلقائي؛ يمنع إعادة فحص عند كل دخول للقسم. */
    var lastAutoProbeAtMs: Long
        get() = prefs.getLong(KEY_AUTO_PROBE_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_AUTO_PROBE_AT, value).apply()
        }

    private fun save(fileName: String, timeKey: String, content: String) {
        runCatching {
            File(appContext.filesDir, fileName).writeText(content, Charsets.UTF_8)
            prefs.edit().putLong(timeKey, System.currentTimeMillis()).apply()
        }
    }

    private fun load(fileName: String, timeKey: String): Pair<String, Long>? {
        val file = File(appContext.filesDir, fileName)
        if (!file.isFile) return null
        if (file.length() > MAX_CACHE_BYTES) return null
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?: return null
        if (content.isBlank()) return null
        return content to prefs.getLong(timeKey, 0L)
    }

    companion object {
        private const val PREFS = "hero_free_servers"
        private const val FILE_OPENVPN = "free_openvpn.csv"
        private const val FILE_OPENVPN_2 = "free_openvpn_2.csv"
        private const val FILE_XRAY = "free_xray.txt"
        private const val FILE_XRAY_2 = "free_xray_2.txt"
        private const val KEY_OPENVPN_TIME = "openvpn_updated_at"
        private const val KEY_XRAY_TIME = "xray_updated_at"
        private const val KEY_XRAY_ACK = "xray_warning_ack"
        private const val KEY_PROBE_RESULTS = "openvpn_probe_results_v2"
        private const val KEY_PROBE_SCOPE = "openvpn_probe_scope"
        private const val KEY_AUTO_PROBE_AT = "openvpn_auto_probe_at"
        /**
         * قائمة أقدم من 30 دقيقة تُحدَّث عند فتح القسم: مجموعات
         * VPN Gate الجزئية تدور كل ~30 دقيقة وخوادم المتطوعين
         * تموت بسرعة، فكاش أقدم أغلبه غائب/ميت.
         */
        const val STALE_MS = 30L * 60 * 1000
        const val PROBE_TTL_MS = 8L * 60 * 1000
        /** لا فحص تلقائي جديد قبل مرور هذه المدة ما لم تتحدث القائمة. */
        const val AUTO_PROBE_COOLDOWN_MS = 10L * 60 * 1000
        private const val MAX_CACHE_BYTES = 16L * 1024 * 1024
    }
}

/**
 * ترميز نتائج الفحص نصاً بسيطاً: id=ms@epochMs أو id=-1@epochMs
 * للصامت، فلكل نتيجة وقتها وتنتهي وحدها. الصيغة القديمة بلا
 * وقت تُرفض عمداً: كاش ما قبل الإصلاح قد يحمل ردّادين ميتين
 * بلا انتهاء، ومسحه مرة عند الترقية هو الإصلاح نفسه.
 * نقي وقابل للاختبار.
 */
object FreeProbeResults {

    fun encode(entries: Map<String, Pair<Int?, Long>>): String =
        entries.entries.joinToString(";") { (id, entry) ->
            "$id=${entry.first ?: -1}@${entry.second}"
        }

    fun decodeEntries(raw: String?): Map<String, Pair<Int?, Long>> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = mutableMapOf<String, Pair<Int?, Long>>()
        for (part in raw.split(';')) {
            val eq = part.lastIndexOf('=')
            if (eq <= 0) continue
            val id = part.substring(0, eq)
            val value = part.substring(eq + 1)
            val at = value.lastIndexOf('@')
            if (at <= 0) continue // صيغة قديمة بلا وقت: منتهية
            val ms = value.substring(0, at).toIntOrNull() ?: continue
            val epochMs = value.substring(at + 1).toLongOrNull() ?: continue
            if (epochMs <= 0L) continue
            out[id] = (if (ms < 0) null else ms) to epochMs
        }
        return out
    }

    /** النتائج غير المنتهية فقط، كلٌّ بحسب وقتها. */
    fun fresh(
        entries: Map<String, Pair<Int?, Long>>,
        nowMs: Long,
        ttlMs: Long
    ): Map<String, Pair<Int?, Long>> = entries.filterValues { (_, at) ->
        nowMs - at in 0..ttlMs
    }

    /**
     * دمج نتائج جديدة فوق القديمة غير المنتهية: الجديد يأخذ
     * وقت الآن، والقديم يحتفظ بوقته الأصلي فينتهي في موعده
     * مهما تكرر الحفظ — لا خلود لردّاد مات.
     */
    fun merge(
        old: Map<String, Pair<Int?, Long>>,
        newResults: Map<String, Int?>,
        nowMs: Long,
        ttlMs: Long
    ): Map<String, Pair<Int?, Long>> {
        val out = fresh(old, nowMs, ttlMs).toMutableMap()
        for ((id, ms) in newResults) out[id] = ms to nowMs
        return out
    }
}

/**
 * تنظيف تراكم بروفايلات الخوادم المجانية: كل محاولة اتصال
 * بخادم مجاني كانت تحفظ بروفايلاً دائماً، ومع سلسلة الانتقال
 * التلقائي يتراكم خمسة في المرة. نحتفظ بأحدث [MAX_FREE_PROFILES]
 * بروفايلاً مجانياً غير محمي، ونحذف الأقدم. المحمي لا يُحذف
 * أبداً: المفضلة، والمتصل/المطلوب حالياً، والمجدول، ومرشحو
 * السلسلة الجارية. الأهلية بعلم freeSource وحده: بروفايل
 * المستخدم الخاص لا يُمس أصلاً حتى لو حمل legacyTlsCompat
 * لخادمه القديم.
 */
object FreeProfilePrune {
    const val MAX_FREE_PROFILES = 10

    fun idsToDelete(
        profiles: List<OpenVpnProfile>,
        protectedIds: Set<String>,
        maxFree: Int = MAX_FREE_PROFILES
    ): List<String> {
        // ترتيب القائمة كما في المخزن: الأقدم أولاً عادة،
        // فالأحدث في الذيل. نحذف من الرأس ما زاد عن الحد.
        val free = profiles.filter { it.freeSource }
        val excess = free.size - maxFree
        if (excess <= 0) return emptyList()
        return free
            .filter { it.id !in protectedIds }
            .take(excess)
            .map { it.id }
    }

    /** نفس التنظيف لبروفايلات Xray المجانية (علم freeSource). */
    fun xrayIdsToDelete(
        profiles: List<XrayProfile>,
        protectedIds: Set<String>,
        maxFree: Int = MAX_FREE_PROFILES
    ): List<String> {
        val free = profiles.filter { it.freeSource }
        val excess = free.size - maxFree
        if (excess <= 0) return emptyList()
        return free
            .filter { it.id !in protectedIds }
            .take(excess)
            .map { it.id }
    }
}

/** علم دولة من رمز ISO من حرفين، أو كرة أرضية عند غيابه. */
fun flagEmoji(countryCode: String): String {
    if (countryCode.length != 2 || !countryCode.all { it in 'A'..'Z' }) return "🌐"
    val first = Character.toChars(0x1F1E6 + (countryCode[0] - 'A'))
    val second = Character.toChars(0x1F1E6 + (countryCode[1] - 'A'))
    return String(first) + String(second)
}
