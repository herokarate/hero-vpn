package com.auravpn.app.vpn

import com.auravpn.app.data.ConnectionLogCore
import com.auravpn.app.data.JsonMini
import com.auravpn.app.data.readBytesBounded
import com.auravpn.app.ui.L10n

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** حالة عملية تشخيص (فحص IP أو Ping) كما تظهر في الواجهة. */
enum class DiagnosticStatus { IDLE, RUNNING, SUCCESS, FAILURE }

/**
 * تشخيص الشبكة: فحص IP الحالي عبر HTTPS وقياس زمن اتصال TCP.
 * لا تُرسَل أي بيانات اعتماد ولا أي جزء من البروفايلات؛ فحص IP يطلب
 * عنواناً عاماً فقط، والـ Ping يفتح اتصال TCP فارغاً ويغلقه فوراً.
 * الدوال الشبكية حاجبة وتُستدعى من خيط خلفي (Dispatchers.IO).
 */
object Diagnostics {

    /** نوع سجل TXT في DNS (لا ثابت عام له في DnsResolver). */
    private const val DNS_TYPE_TXT = 16
    private const val IP_URL = "https://api64.ipify.org"
    private const val IP_TIMEOUT_MS = 5_000
    private const val PING_TIMEOUT_MS = 3_000
    private const val PING_ATTEMPTS = 3

    /** جلب IP الحالي كما يراه التطبيق. يرمي عند الفشل برسالة عربية آمنة. */
    fun fetchCurrentIpBlocking(): String {
        val connection = URL(IP_URL).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = IP_TIMEOUT_MS
            connection.readTimeout = IP_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", "HeroVPN")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException(L10n.t("رفض مزود فحص IP الطلب"))
            }
            val body = connection.inputStream.use { it.readBytesBounded(64 * 1024).toString(Charsets.UTF_8) }
            return parseIpResponse(body)
                ?: throw IllegalStateException(L10n.t("رد غير مفهوم من مزود فحص IP"))
        } finally {
            connection.disconnect()
        }
    }

    /** نتيجة فحص الدولة: IP الظاهر ودولته كما تراه خدمة خارجية. */
    data class CountryInfo(
        val ip: String,
        val countryCode: String,
        val countryName: String,
        val city: String,
        val provider: String
    ) {
        /** اسم الدولة بالعربية إن عُرف، وإلا اسم الخدمة. */
        val displayCountry: String
            get() = ARABIC_COUNTRY_NAMES[countryCode] ?: countryName
    }

    private const val COUNTRY_URL = "https://ipapi.co/json/"

    /**
     * فحص الدولة الحالية عبر HTTPS لخدمة عامة (ipapi.co)، بمهلة قصيرة
     * ودون أي بيانات اعتماد أو بروفايل. عند الفشل يرجع لفحص IP فقط
     * من ipify مع دولة فارغة. حاجبة: تُستدعى من خيط خلفي.
     */
    fun fetchCountryBlocking(): CountryInfo {
        val parsed = runCatching {
            val connection = URL(COUNTRY_URL).openConnection() as HttpsURLConnection
            try {
                connection.connectTimeout = IP_TIMEOUT_MS
                connection.readTimeout = IP_TIMEOUT_MS
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", "HeroVPN")
                connection.setRequestProperty("Accept", "application/json")
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("country http")
                }
                val body = connection.inputStream
                    .use { it.readBytesBounded(64 * 1024).toString(Charsets.UTF_8) }
                parseCountryResponse(body)
                    ?: throw IllegalStateException("country parse")
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
        if (parsed != null) return parsed
        return CountryInfo(
            ip = fetchCurrentIpBlocking(),
            countryCode = "",
            countryName = "",
            city = "",
            provider = ""
        )
    }

    /** تحليل رد ipapi.co. نقي وقابل للاختبار؛ لا يسجّل الـ IP أبداً. */
    internal fun parseCountryResponse(body: String): CountryInfo? {
        val root = runCatching { JsonMini.parse(body) }.getOrNull()
            as? Map<*, *> ?: return null
        fun str(key: String): String =
            (root[key] as? String)?.trim().orEmpty()
        val ip = parseIpResponse(str("ip")) ?: return null
        val code = str("country_code").uppercase()
            .takeIf { it.length == 2 && it.all { c -> c.isLetter() } }
            ?: str("country").uppercase()
                .takeIf { it.length == 2 && it.all { c -> c.isLetter() } }
            ?: ""
        return CountryInfo(
            ip = ip,
            countryCode = code,
            countryName = str("country_name").take(60),
            city = str("city").take(60),
            provider = str("org").take(80)
        )
    }

    private val ARABIC_COUNTRY_NAMES = mapOf(
        "EG" to "مصر", "SA" to "السعودية", "AE" to "الإمارات",
        "KW" to "الكويت", "QA" to "قطر", "BH" to "البحرين",
        "OM" to "عُمان", "JO" to "الأردن", "LB" to "لبنان",
        "IQ" to "العراق", "SY" to "سوريا", "YE" to "اليمن",
        "PS" to "فلسطين", "LY" to "ليبيا", "TN" to "تونس",
        "DZ" to "الجزائر", "MA" to "المغرب", "SD" to "السودان",
        "MR" to "موريتانيا", "SO" to "الصومال", "DJ" to "جيبوتي",
        "KM" to "جزر القمر", "TR" to "تركيا", "IR" to "إيران",
        "PK" to "باكستان", "IN" to "الهند", "BD" to "بنغلاديش",
        "ID" to "إندونيسيا", "MY" to "ماليزيا", "SG" to "سنغافورة",
        "JP" to "اليابان", "KR" to "كوريا الجنوبية", "CN" to "الصين",
        "HK" to "هونغ كونغ", "TW" to "تايوان", "TH" to "تايلاند",
        "VN" to "فيتنام", "PH" to "الفلبين", "AU" to "أستراليا",
        "NZ" to "نيوزيلندا", "DE" to "ألمانيا", "NL" to "هولندا",
        "FR" to "فرنسا", "GB" to "بريطانيا", "IE" to "أيرلندا",
        "ES" to "إسبانيا", "IT" to "إيطاليا", "PT" to "البرتغال",
        "CH" to "سويسرا", "AT" to "النمسا", "BE" to "بلجيكا",
        "SE" to "السويد", "NO" to "النرويج", "DK" to "الدنمارك",
        "FI" to "فنلندا", "PL" to "بولندا", "CZ" to "التشيك",
        "RO" to "رومانيا", "BG" to "بلغاريا", "GR" to "اليونان",
        "HU" to "المجر", "UA" to "أوكرانيا", "RU" to "روسيا",
        "US" to "أمريكا", "CA" to "كندا", "MX" to "المكسيك",
        "BR" to "البرازيل", "AR" to "الأرجنتين", "CL" to "تشيلي",
        "CO" to "كولومبيا", "ZA" to "جنوب أفريقيا", "NG" to "نيجيريا",
        "KE" to "كينيا", "IL" to "إسرائيل", "CY" to "قبرص",
        "MT" to "مالطا", "LU" to "لوكسمبورغ", "IS" to "آيسلندا",
        "EE" to "إستونيا", "LV" to "لاتفيا", "LT" to "ليتوانيا",
        "SK" to "سلوفاكيا", "SI" to "سلوفينيا", "HR" to "كرواتيا",
        "RS" to "صربيا", "MD" to "مولدوفا", "GE" to "جورجيا",
        "AM" to "أرمينيا", "AZ" to "أذربيجان", "KZ" to "كازاخستان"
    )

    /** استخراج IP صالح من رد نصي، أو null. نقي وقابل للاختبار. */
    internal fun parseIpResponse(body: String): String? {
        val candidate = body.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        if (candidate.isEmpty() || candidate.length > 45) return null
        val isIpv4 = candidate.split('.').let { parts ->
            parts.size == 4 && parts.all { part ->
                part.isNotEmpty() && part.all { it.isDigit() } &&
                    (part.toIntOrNull() ?: -1) in 0..255
            }
        }
        val isIpv6 = candidate.contains(':') &&
            candidate.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' }
        return if (isIpv4 || isIpv6) candidate else null
    }

    /**
     * قياس زمن اتصال TCP (حتى 3 محاولات): يُرجع أسرع زمن بالمللي ثانية
     * وعدد المحاولات الناجحة، أو null إن فشلت كلها.
     */
    fun tcpPingBlocking(host: String, port: Int): Pair<Long, Int>? {
        var bestMs: Long? = null
        var successes = 0
        repeat(PING_ATTEMPTS) {
            val startedAt = System.nanoTime()
            val ok = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), PING_TIMEOUT_MS)
                }
            }.isSuccess
            if (ok) {
                successes++
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                if (bestMs == null || elapsedMs < bestMs!!) bestMs = elapsedMs
            }
        }
        return bestMs?.let { it to successes }
    }

    /** زمن تحليل اسم المضيف بالمللي ثانية، أو null عند الفشل. */
    fun dnsResolveMsBlocking(host: String): Long? {
        val startedAt = System.nanoTime()
        val ok = runCatching { InetAddress.getByName(host) }.isSuccess
        return if (ok) (System.nanoTime() - startedAt) / 1_000_000L else null
    }

    /** هل النص عنوان IP حرفي (لا يحتاج تحليل DNS)؟ نقي وقابل للاختبار. */
    internal fun isIpLiteral(host: String): Boolean = parseIpResponse(host) != null

    /**
     * تحليل endpoint بصيغة host:port أو [ipv6]:port.
     * يُرجع (المضيف، المنفذ) أو null. نقي وقابل للاختبار.
     */
    internal fun parseEndpoint(endpoint: String): Pair<String, Int>? {
        val text = endpoint.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("[")) {
            val close = text.indexOf(']')
            if (close <= 1 || close + 1 >= text.length || text[close + 1] != ':') return null
            val port = text.substring(close + 2).toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return text.substring(1, close) to port
        }
        val colon = text.lastIndexOf(':')
        if (colon <= 0) return null
        val port = text.substring(colon + 1).toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val host = text.substring(0, colon)
        if (host.any { it.isWhitespace() }) return null
        return host to port
    }

    // ------------------------------------------------------------------
    // فحص تسريب IP/DNS
    //
    // ما يفعله: IP العام كما تراه خدمة ipify، وعنوان الـ resolver الذي
    // يظهر خارجياً عند سؤال DNS من نوع whoami (TXT ‏o-o.myaddr.l.google.com
    // عبر محلل النظام، واحتياطياً A ‏whoami.akamai.net)، وخوادم DNS
    // المضبوطة على شبكة النفق/الشبكة النشطة من LinkProperties، ثم مقارنة
    // بالمختار في الإعدادات. لا تُرسَل أي بيانات اعتماد ولا أي جزء من
    // بروفايل؛ الخدمتان تريان فقط IP الطلب ووقته كأي طلب شبكة.
    //
    // حدود صريحة (تظهر للمستخدم أيضاً): فحص لحظي من مسار التطبيق نفسه،
    // فلا يثبت سلامة تطبيقات مستثناة بـ Split Tunneling، ولا IPv6 إن
    // رجع IP من عائلة واحدة، ولا WebRTC، ولا DNS-over-HTTPS داخل متصفح،
    // ولا Private DNS في النظام الذي قد يتجاوز DNS النفق. كما أن خروج
    // resolver مزود كبير (Cloudflare/Google) يأتي غالباً من عنوان egress
    // مختلف عن 1.1.1.1/8.8.8.8 حرفياً، فعدم التطابق الحرفي وحده لا يثبت
    // تسريباً؛ التطابق الحرفي أو ضبط DNS النفق على المختار دليل أقوى.
    // ------------------------------------------------------------------

    enum class LeakVerdict {
        /** DNS النفق مضبوط على المختار و/أو resolver ظاهر يطابقه. */
        CONSISTENT,
        /** DNS المضبوط يختلف عن المختار: احتمال تسريب/تجاوز يستحق الفحص. */
        CONFIGURED_DIFFERS,
        /** لا متوقع للمقارنة (DNS حسب البروفايل ولم يُقرأ من النفق). */
        NO_EXPECTED,
        /** النفق غير متصل: هذه قيم خط الأساس لا فحص تسريب. */
        TUNNEL_OFF,
        /** تعذر جلب IP أو resolver. */
        CHECK_FAILED
    }

    data class LeakAssessment(
        val verdict: LeakVerdict,
        val summary: String,
        val details: List<String>
    )

    data class LeakCheckResult(
        val publicIp: String?,
        val resolverIp: String?,
        val configuredDns: List<String>,
        val expectedDns: List<String>,
        val tunnelConnected: Boolean,
        val assessment: LeakAssessment
    )

    /**
     * حكم فحص التسريب النقي من القيم المجلوبة. [configuredDns] هي خوادم
     * DNS المضبوطة على النفق/الشبكة، و[expectedDns] المختارة في
     * الإعدادات (أو المقروءة من النفق عند «حسب البروفايل»).
     */
    internal fun evaluateLeak(
        publicIp: String?,
        resolverIp: String?,
        configuredDns: List<String>,
        expectedDns: List<String>,
        tunnelConnected: Boolean
    ): LeakAssessment {
        val details = mutableListOf<String>()
        details += L10n.t("IP العام الظاهر: ${publicIp ?: L10n.t("تعذر جلبه")}")
        details += L10n.t("DNS resolver الظاهر خارجياً: ${resolverIp ?: L10n.t("تعذر جلبه")}")
        details += L10n.t("DNS المضبوط على ${if (tunnelConnected) L10n.t("النفق") else L10n.t("الشبكة")}: ") +
            configuredDns.ifEmpty { listOf(L10n.t("غير معروف")) }.joinToString(L10n.t("، "))
        details += L10n.t("DNS المتوقع من الإعدادات: ") +
            expectedDns.ifEmpty { listOf(L10n.t("حسب البروفايل (غير معروف للفحص)")) }
                .joinToString(L10n.t("، "))
        details += LEAK_LIMITS
        if (publicIp == null && resolverIp == null) {
            return LeakAssessment(
                LeakVerdict.CHECK_FAILED,
                L10n.t("تعذر إتمام الفحص — تأكد من اتصالك بالإنترنت وحاول تاني."),
                details
            )
        }
        if (!tunnelConnected) {
            return LeakAssessment(
                LeakVerdict.TUNNEL_OFF,
                L10n.t("النفق غير متصل: هذه قيم شبكتك الحالية (خط أساس للمقارنة)، ") +
                    L10n.t("وليست فحص تسريب. اتصل ثم أعد الفحص وقارن."),
                details
            )
        }
        if (expectedDns.isEmpty()) {
            return LeakAssessment(
                LeakVerdict.NO_EXPECTED,
                L10n.t("لا يوجد DNS متوقع للمقارنة (الإعداد «حسب البروفايل» ولم ") +
                    L10n.t("يُقرأ من النفق). قارن resolver الظاهر بمزود بروفايلك يدوياً."),
                details
            )
        }
        val configuredMatches = configuredDns.isNotEmpty() &&
            configuredDns.all { it in expectedDns }
        val resolverMatches = resolverIp != null && resolverIp in expectedDns
        return when {
            configuredMatches || resolverMatches -> LeakAssessment(
                LeakVerdict.CONSISTENT,
                L10n.t("متسق مع الإعدادات: DNS النفق مضبوط على المختار") +
                    if (resolverMatches) {
                        L10n.t(" والـ resolver الظاهر يطابقه.")
                    } else {
                        L10n.t(". اختلاف عنوان resolver الظاهر حرفياً طبيعي غالباً ") +
                            L10n.t("مع مزودين كبار (egress/anycast) ولا يعني تسريباً وحده.")
                    },
                details
            )
            configuredDns.isNotEmpty() -> LeakAssessment(
                LeakVerdict.CONFIGURED_DIFFERS,
                L10n.t("تنبيه: DNS المضبوط على النفق يختلف عن المختار في ") +
                    L10n.t("الإعدادات. قد يكون Private DNS في النظام أو إعداد ") +
                    L10n.t("بروفايل يتجاوز اختيارك — راجع إعدادات DNS والشبكة."),
                details
            )
            else -> LeakAssessment(
                LeakVerdict.NO_EXPECTED,
                L10n.t("تعذرت قراءة DNS المضبوط على النفق للمقارنة؛ ") +
                    L10n.t("الـ resolver الظاهر وحده لا يكفي للحكم."),
                details
            )
        }
    }

    val LEAK_LIMITS: String = L10n.t("حدود الفحص: لحظي ومن مسار التطبيق نفسه، فلا يثبت سلامة تطبيقات ") +
            L10n.t("مستثناة بـ Split Tunneling، ولا IPv6 إن ظهرت عائلة واحدة، ولا ") +
            L10n.t("WebRTC، ولا DNS-over-HTTPS داخل المتصفح، ولا تجاوز Private DNS.")

    /**
     * تنفيذ فحص التسريب (حاجب، من خيط خلفي). [expectedDns] من إعدادات
     * المستخدم؛ إن فارغة حاولنا قراءة DNS شبكة النفق كمُتوقع فعلي.
     */
    fun leakCheckBlocking(
        context: Context,
        expectedDns: List<String>,
        tunnelConnected: Boolean
    ): LeakCheckResult {
        val publicIp = runCatching { fetchCurrentIpBlocking() }.getOrNull()
        val resolverIp = fetchResolverIpBlocking(context)
        val configured = configuredDnsServers(context, tunnelConnected)
        val expected = expectedDns.ifEmpty {
            if (tunnelConnected) configured else emptyList()
        }
        return LeakCheckResult(
            publicIp = publicIp,
            resolverIp = resolverIp,
            configuredDns = configured,
            expectedDns = expected,
            tunnelConnected = tunnelConnected,
            assessment = evaluateLeak(
                publicIp, resolverIp, configured, expected, tunnelConnected
            )
        )
    }

    /**
     * خوادم DNS المضبوطة: من شبكة VPN إن وجدت والنفق متصل، وإلا من
     * الشبكة النشطة. قراءة محلية فقط، بلا أي طلب شبكة.
     */
    fun configuredDnsServers(context: Context, tunnelConnected: Boolean): List<String> {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptyList()
        if (tunnelConnected) {
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                val dns = cm.getLinkProperties(network)?.dnsServers
                    ?.mapNotNull { it.hostAddress }?.distinct().orEmpty()
                if (dns.isNotEmpty()) return dns
            }
        }
        val active = cm.activeNetwork ?: return emptyList()
        return cm.getLinkProperties(active)?.dnsServers
            ?.mapNotNull { it.hostAddress }?.distinct().orEmpty()
    }

    /**
     * IP الـ resolver كما يظهر لخادم DNS موثوق: سؤال TXT
     * o-o.myaddr.l.google.com عبر محلل النظام (يمر بمسار DNS الحالي،
     * أي النفق عند اتصاله)، واحتياطياً whoami.akamai.net. بلا مفاتيح
     * وبلا بيانات اعتماد.
     */
    fun fetchResolverIpBlocking(context: Context): String? {
        if (Build.VERSION.SDK_INT >= 29) {
            queryTxtWhoamiBlocking(context)?.let { return it }
        }
        return runCatching {
            InetAddress.getByName("whoami.akamai.net").hostAddress
        }.getOrNull()?.let { parseIpResponse(it) }
    }

    /** سؤال TXT خام عبر DnsResolver على الشبكة الافتراضية (النفق إن قام). */
    private fun queryTxtWhoamiBlocking(context: Context): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val latch = CountDownLatch(1)
        var result: String? = null
        val signal = CancellationSignal()
        return try {
            DnsResolver.getInstance().rawQuery(
                null,
                "o-o.myaddr.l.google.com",
                DnsResolver.CLASS_IN,
                DNS_TYPE_TXT,
                DnsResolver.FLAG_EMPTY,
                { command -> command.run() },
                signal,
                object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) {
                        result = parseDnsTxtResponse(answer)
                            .firstNotNullOfOrNull { parseIpResponse(it) }
                        latch.countDown()
                    }

                    override fun onError(error: DnsResolver.DnsException) {
                        latch.countDown()
                    }
                }
            )
            if (!latch.await(IP_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)) {
                signal.cancel()
                null
            } else {
                result
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * استخراج نصوص TXT من رد DNS خام (RFC 1035): تخطي الترويسة والأسئلة،
     * ثم قراءة إجابات TXT مع دعم ضغط الأسماء بمؤشرات. نقي وقابل للاختبار؛
     * أي بنية تالفة ترجع ما جُمع أو قائمة فارغة دون رمي.
     */
    internal fun parseDnsTxtResponse(bytes: ByteArray): List<String> {
        if (bytes.size < 12) return emptyList()
        fun u16(offset: Int): Int? =
            if (offset + 1 < bytes.size) {
                ((bytes[offset].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 1].toInt() and 0xFF)
            } else {
                null
            }
        fun skipName(start: Int): Int? {
            var pos = start
            var hops = 0
            while (true) {
                if (pos >= bytes.size) return null
                val len = bytes[pos].toInt() and 0xFF
                when {
                    len == 0 -> return pos + 1
                    len and 0xC0 == 0xC0 -> return if (pos + 1 < bytes.size) pos + 2 else null
                    len and 0xC0 != 0 -> return null
                    else -> {
                        pos += 1 + len
                        if (++hops > 64) return null
                    }
                }
            }
        }
        val questionCount = u16(4) ?: return emptyList()
        val answerCount = u16(6) ?: return emptyList()
        var pos = 12
        repeat(questionCount) {
            pos = skipName(pos) ?: return emptyList()
            pos += 4 // QTYPE + QCLASS
            if (pos > bytes.size) return emptyList()
        }
        val texts = mutableListOf<String>()
        repeat(answerCount) {
            pos = skipName(pos) ?: return texts
            val type = u16(pos) ?: return texts
            val rdLength = u16(pos + 8) ?: return texts
            val rdataStart = pos + 10
            if (rdataStart + rdLength > bytes.size) return texts
            if (type == 16) { // TXT: سلاسل بطول بادئ
                var p = rdataStart
                val end = rdataStart + rdLength
                val sb = StringBuilder()
                while (p < end) {
                    val len = bytes[p].toInt() and 0xFF
                    p++
                    if (p + len > end) break
                    sb.append(String(bytes, p, len, Charsets.UTF_8))
                    p += len
                }
                if (sb.isNotEmpty()) texts += sb.toString().trim().trim('"')
            }
            pos = rdataStart + rdLength
        }
        return texts
    }

    // ------------------------------------------------------------------
    // تشخيص UDP قبل اتصال OpenVPN عبر UDP
    //
    // لماذا: «لا رد من سيرفر OpenVPN» وحدها لا تفرّق بين حجب UDP
    // كلياً على الشبكة، وحجب بورت السيرفر وحده، وفشل تحليل اسم
    // الـ endpoint، وسيرفر صامت/مفتاح لا يطابق. قبل رفع النفق
    // (حتى لا تدخل الفحوص النفق نفسه) نتحقق من: تحليل الـ endpoint،
    // ورد UDP من خدمتين عامتين معروفتين (DNS على 53 وSTUN على
    // 19302) دون أي سر أو جزء من البروفايل، ورسالة ICMP «البورت غير
    // متاح» من الـ endpoint نفسه إن وصلت. لا يُسجَّل عنوان الـ
    // endpoint أبداً، فقط بورت السيرفر ونتيجة الفحص.
    // ------------------------------------------------------------------

    enum class UdpVerdict {
        /** تعذر تحليل اسم مضيف الـ endpoint. */
        ENDPOINT_DNS_FAIL,
        /** لا رد UDP من أي خدمة عامة: UDP محجوب/مفلتر على الشبكة غالباً. */
        UDP_BLOCKED,
        /** UDP يعمل عموماً لكن سيرفر OpenVPN صامت: بورت مفلتر أو سيرفر لا يرد. */
        UDP_OK_SERVER_SILENT,
        /** الـ endpoint رد بـ ICMP أن البورت غير متاح: وصلنا إليه ولا يستمع. */
        ENDPOINT_PORT_UNREACHABLE
    }

    data class UdpDiagnosis(
        val verdict: UdpVerdict,
        val endpointPort: Int,
        val summary: String
    )

    /** حكم التشخيص النقي من نتائج الفحوص. قابل للاختبار دون شبكة. */
    internal fun evaluateUdp(
        endpointResolved: Boolean,
        dnsUdpOk: Boolean,
        stunUdpOk: Boolean,
        endpointPortUnreachable: Boolean,
        endpointPort: Int
    ): UdpDiagnosis {
        val verdict = when {
            !endpointResolved -> UdpVerdict.ENDPOINT_DNS_FAIL
            endpointPortUnreachable -> UdpVerdict.ENDPOINT_PORT_UNREACHABLE
            dnsUdpOk || stunUdpOk -> UdpVerdict.UDP_OK_SERVER_SILENT
            else -> UdpVerdict.UDP_BLOCKED
        }
        val summary = when (verdict) {
            UdpVerdict.ENDPOINT_DNS_FAIL -> L10n.t(
                "تشخيص UDP: تعذر تحليل اسم مضيف السيرفر. راجع Private DNS في النظام واتصالك بالإنترنت."
            )
            UdpVerdict.UDP_BLOCKED -> L10n.t(
                "تشخيص UDP: لا رد UDP من أي خدمة عامة (DNS/STUN) — الشبكة تحجب UDP أو تفلتره غالباً، فلا اتصال UDP سيعمل عليها. استخدم OpenVPN عبر TCP على 443 أو Xray أو TLS/SSH."
            )
            UdpVerdict.UDP_OK_SERVER_SILENT -> L10n.t(
                "تشخيص UDP: UDP يعمل على الشبكة عموماً، لكن سيرفر OpenVPN على البورت %1\$s صامت — البورت مفلتر أو السيرفر لا يرد. جرّب سيرفراً آخر أو OpenVPN عبر TCP."
            ).replace("%1\$s", endpointPort.toString())
            UdpVerdict.ENDPOINT_PORT_UNREACHABLE -> L10n.t(
                "تشخيص UDP: وصلنا إلى عنوان السيرفر لكنه رد أن بورت OpenVPN %1\$s غير متاح — السيرفر لا يستمع على هذا البورت. جرّب سيرفراً آخر."
            ).replace("%1\$s", endpointPort.toString())
        }
        return UdpDiagnosis(verdict, endpointPort, summary)
    }

    /**
     * تنفيذ تشخيص UDP (حاجب، من خيط خلفي، قبل رفع النفق حصراً).
     * [host] و[port] من endpoint البروفايل؛ لا يخرجان إلى السجل.
     */
    fun udpDiagnosisBlocking(host: String, port: Int): UdpDiagnosis {
        val endpoint = runCatching { InetAddress.getByName(host) }.getOrNull()
            ?: return evaluateUdp(false, false, false, false, port)
        val dnsOk = udpDnsProbeBlocking()
        val stunOk = if (dnsOk) false else udpStunProbeBlocking()
        val unreachable = if (dnsOk || stunOk) {
            udpEndpointUnreachableBlocking(endpoint, port)
        } else {
            false
        }
        return evaluateUdp(true, dnsOk, stunOk, unreachable, port)
    }

    /** سؤال DNS A عادي عبر UDP إلى محللين عامين معروفين. */
    private fun udpDnsProbeBlocking(): Boolean {
        for (server in listOf("1.1.1.1", "8.8.8.8")) {
            if (runCatching { dnsUdpQuery(server) }.getOrDefault(false)) return true
        }
        return false
    }

    private fun dnsUdpQuery(server: String): Boolean {
        val id = (System.nanoTime() and 0xFFFF).toInt()
        val query = buildDnsQuery(id, "example.com")
        DatagramSocket().use { socket ->
            socket.soTimeout = UDP_PROBE_TIMEOUT_MS
            socket.connect(InetAddress.getByName(server), 53)
            socket.send(DatagramPacket(query, query.size))
            val buffer = ByteArray(512)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            return packet.length >= 12 &&
                ((buffer[0].toInt() and 0xFF) shl 8 or (buffer[1].toInt() and 0xFF)) == id &&
                (buffer[2].toInt() and 0x80) != 0
        }
    }

    /** بناء سؤال DNS A قياسي. نقي وقابل للاختبار. */
    internal fun buildDnsQuery(id: Int, name: String): ByteArray {
        val out = mutableListOf<Byte>()
        out += (id shr 8).toByte(); out += id.toByte()
        out += 0x01; out += 0x00 // RD
        out += 0; out += 1 // QDCOUNT
        out += 0; out += 0; out += 0; out += 0; out += 0; out += 0
        for (label in name.split('.')) {
            out += label.length.toByte()
            label.forEach { out += it.code.toByte() }
        }
        out += 0
        out += 0; out += 1 // QTYPE A
        out += 0; out += 1 // QCLASS IN
        return out.toByteArray()
    }

    /** طلب STUN Binding قياسي إلى خادم Google العام. */
    private fun udpStunProbeBlocking(): Boolean = runCatching {
        val request = buildStunBindingRequest()
        DatagramSocket().use { socket ->
            socket.soTimeout = UDP_PROBE_TIMEOUT_MS
            socket.connect(InetAddress.getByName("stun.l.google.com"), 19302)
            socket.send(DatagramPacket(request, request.size))
            val buffer = ByteArray(512)
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            isStunBindingResponse(buffer, packet.length, request)
        }
    }.getOrDefault(false)

    /** بناء طلب STUN Binding (RFC 5389) بمعرّف معاملة عشوائي. */
    internal fun buildStunBindingRequest(): ByteArray {
        val request = ByteArray(20)
        request[0] = 0x00; request[1] = 0x01 // Binding Request
        request[4] = 0x21; request[5] = 0x12; request[6] = 0xA4.toByte(); request[7] = 0x42
        val random = java.security.SecureRandom()
        for (i in 8 until 20) request[i] = random.nextInt(256).toByte()
        return request
    }

    /** هل الرد STUN Binding Success لنفس معرّف المعاملة؟ نقي وقابل للاختبار. */
    internal fun isStunBindingResponse(
        response: ByteArray,
        length: Int,
        request: ByteArray
    ): Boolean {
        if (length < 20 || request.size < 20) return false
        if (response[0].toInt() != 0x01 || response[1].toInt() != 0x01) return false
        if (response[4].toInt() != 0x21 || response[5].toInt() != 0x12 ||
            response[6].toInt() and 0xFF != 0xA4 || response[7].toInt() != 0x42
        ) return false
        return (8 until 20).all { response[it] == request[it] }
    }

    /**
     * حزمة UDP واحدة غير مصادقة إلى الـ endpoint: السيرفر يتجاهلها
     * بصمت إن كان يستمع، لكن إن لم يكن البورت يستمع قد يرد ICMP
     * «غير متاح» فيرمي Java ‏PortUnreachableException. الصمت وحده
     * لا يثبت شيئاً (فلترة أو استماع صامت).
     */
    private fun udpEndpointUnreachableBlocking(
        endpoint: InetAddress,
        port: Int
    ): Boolean {
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = UDP_PROBE_TIMEOUT_MS
                socket.connect(endpoint, port)
                socket.send(DatagramPacket(byteArrayOf(0), 1))
                val buffer = ByteArray(64)
                socket.receive(DatagramPacket(buffer, buffer.size))
                false
            }
        } catch (e: PortUnreachableException) {
            true
        } catch (e: SocketTimeoutException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    private const val UDP_PROBE_TIMEOUT_MS = 1_200

    // ------------------------------------------------------------------
    // تقرير تشخيص آمن للمشاركة بضغطة واحدة
    //
    // نص واحد: إصدار التطبيق وأندرويد والجهاز (طراز فقط، بلا أي
    // معرّف)، حالة النفق والشبكة (نوع النقل فقط، بلا SSID وبلا IP)،
    // آخر الأخطاء، وآخر سطور السجل الموحد. كل سطر يمر بتنقية
    // الأسرار وتقنيع العناوين/المضيفين (ConnectionLogCore.exportText)
    // بما فيه قيم الترويسة نفسها، فلا يخرج عنوان أو مضيف SNI أو
    // بيانات اعتماد حتى لو تسربت إلى سطر سجل.
    // ------------------------------------------------------------------

    /** لقطة شبكة آمنة: نوع نقل وخصائص عامة فقط، بلا SSID/IP/مضيف. */
    data class NetworkSnapshot(
        val transport: String,
        val validated: Boolean,
        val metered: Boolean,
        val vpnTransport: Boolean,
        val captivePortal: Boolean = false,
        /** وضع Private DNS فقط (off/opportunistic/hostname) بلا مضيف. */
        val privateDnsMode: String = "unknown",
        /** هل Hero VPN هو تطبيق Always-on؟ بلا اسم حزمة أخرى. */
        val alwaysOnHero: Boolean = false,
        val lockdown: Boolean = false
    )

    /** قراءة محلية لحالة الشبكة النشطة، بلا أي طلب شبكة. */
    fun networkSnapshot(context: Context): NetworkSnapshot {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkSnapshot("unknown", false, false, false)
        val network = cm.activeNetwork
            ?: return NetworkSnapshot("none", false, false, false)
        val caps = cm.getNetworkCapabilities(network)
            ?: return NetworkSnapshot("unknown", false, false, false)
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        val resolver = context.applicationContext.contentResolver
        val dnsMode = runCatching {
            android.provider.Settings.Global.getString(
                resolver, "private_dns_mode"
            )
        }.getOrNull()?.takeIf { it in setOf("off", "opportunistic", "hostname") }
            ?: "opportunistic"
        val alwaysOnApp = runCatching {
            android.provider.Settings.Secure.getString(
                resolver, "always_on_vpn_app"
            )
        }.getOrNull()
        val lockdown = runCatching {
            android.provider.Settings.Secure.getInt(
                resolver, "always_on_vpn_lockdown", 0
            ) == 1
        }.getOrDefault(false)
        return NetworkSnapshot(
            transport = transport,
            validated = caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_VALIDATED
            ),
            metered = !caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_NOT_METERED
            ),
            vpnTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            captivePortal = caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL
            ),
            privateDnsMode = dnsMode,
            alwaysOnHero = alwaysOnApp == context.packageName,
            lockdown = lockdown
        )
    }

    private val ERROR_MARKERS = listOf(
        "error", "fail", "denied", "timeout", "timed out", "refused",
        "unreachable", "exception", "auth_failed", "خطأ", "فشل", "تعذر"
    )

    /** آخر سطور تبدو أخطاء من السجل، بترتيبها الزمني. نقي وقابل للاختبار. */
    internal fun errorLines(lines: List<String>, max: Int = 10): List<String> =
        lines.filter { line ->
            val lower = line.lowercase()
            ERROR_MARKERS.any { it in lower }
        }.takeLast(max)

    /** عناوين أقسام التقرير؛ الواجهة تمررها مترجمة بلغة المستخدم. */
    data class ReportLabels(
        val title: String = "Hero VPN diagnostic report",
        val tunnelState: String = "Tunnel state",
        val network: String = "Network",
        val lastErrors: String = "Last errors",
        val lastLogLines: String = "Last log lines",
        val noErrors: String = "No errors recorded",
        val noLog: String = "No log yet"
    )

    /**
     * بناء التقرير النهائي المنقّى. [tunnelState] رمز حالة فقط
     * (CONNECTED/CONNECTING/...) لا اسم بروفايل، و[generatedAt]
     * نص وقت جاهز من الواجهة. نقي وقابل للاختبار.
     */
    fun buildReport(
        appVersion: String,
        androidRelease: String,
        androidSdk: Int,
        deviceModel: String,
        tunnelState: String,
        network: NetworkSnapshot,
        logLines: List<String>,
        generatedAt: String,
        labels: ReportLabels = ReportLabels()
    ): String {
        val errors = errorLines(logLines)
        val tail = logLines.takeLast(60)
        val raw = buildList {
            add(labels.title)
            add("Generated: $generatedAt")
            add("App: Hero VPN $appVersion")
            add("Android: $androidRelease (SDK $androidSdk)")
            add("Device: $deviceModel")
            add("${labels.tunnelState}: $tunnelState")
            add(
                "${labels.network}: ${network.transport}" +
                    " validated=${network.validated}" +
                    " metered=${network.metered}" +
                    " vpn=${network.vpnTransport}" +
                    " captivePortal=${network.captivePortal}" +
                    " privateDns=${network.privateDnsMode}" +
                    " alwaysOnHero=${network.alwaysOnHero}" +
                    " lockdown=${network.lockdown}"
            )
            add("")
            add("${labels.lastErrors}:")
            if (errors.isEmpty()) add(labels.noErrors) else addAll(errors)
            add("")
            add("${labels.lastLogLines}:")
            if (tail.isEmpty()) add(labels.noLog) else addAll(tail)
        }
        // تقنيع شامل أخير: الترويسة نفسها تمر بنفس التنقية
        return ConnectionLogCore.exportText(raw)
    }

    /**
     * السطور الظاهرة بعد «مسح السجل»: حالات النفق لا تملك دالة مسح،
     * فنخفي البادئة التي كانت ظاهرة لحظة المسح. عند امتلاء السجل
     * (حد 60 سطراً) تنزاح البادئة، فيُحذف أطول تطابق بين ذيل
     * البادئة ورأس السجل الحالي. نقي وقابل للاختبار.
     */
    internal fun visibleLogLines(
        all: List<String>,
        clearedBaseline: List<String>
    ): List<String> {
        if (clearedBaseline.isEmpty() || all.isEmpty()) return all
        if (all.size >= clearedBaseline.size &&
            all.subList(0, clearedBaseline.size) == clearedBaseline
        ) {
            return all.drop(clearedBaseline.size)
        }
        val maxOverlap = minOf(all.size, clearedBaseline.size)
        for (overlap in maxOverlap downTo 1) {
            if (clearedBaseline.takeLast(overlap) == all.take(overlap)) {
                return all.drop(overlap)
            }
        }
        // سجل جديد كلياً (اتصال جديد صفّر السجل): اعرضه كاملاً
        return all
    }
}
