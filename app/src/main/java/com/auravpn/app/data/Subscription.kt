package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/**
 * اشتراك روابط Xray: رابط HTTPS واحد يجلب مجموعة بروفايلات
 * (vmess/vless/trojan/ss/hysteria2/tuic) ويحدّثها. رابط الاشتراك نفسه سرّ
 * (يحمل عادة توكناً): يُحفظ مشفّراً فقط، ولا يُعرض بعد الحفظ،
 * ولا يُكتب في أي سجل، ولا يظهر في أي رسالة خطأ.
 */
data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    /** صفر = تحديث يدوي فقط؛ غير ذلك فاصل التحديث التلقائي بالساعات. */
    val autoUpdateHours: Int = 0,
    val lastUpdatedAtMillis: Long = 0L,
    /** معرّفات بروفايلات Xray التابعة لهذا الاشتراك (الوسم). */
    val profileIds: List<String> = emptyList(),
    /** استهلاك الاشتراك كما أبلغه المزوّد في ترويسة subscription-userinfo. */
    val usageUploadBytes: Long = 0L,
    val usageDownloadBytes: Long = 0L,
    /** إجمالي باقة الاشتراك بالبايت؛ صفر = غير مُبلَّغ/غير محدود. */
    val usageTotalBytes: Long = 0L,
    /** انتهاء الاشتراك بالمللي ثانية كما أبلغه المزوّد؛ صفر = غير مُبلَّغ. */
    val expiresAtMillis: Long = 0L
) {
    val usageUsedBytes: Long get() = usageUploadBytes + usageDownloadBytes
    val hasUsageInfo: Boolean
        get() = usageTotalBytes > 0L || usageUsedBytes > 0L || expiresAtMillis > 0L

    fun validate() {
        require(id.isNotBlank()) { L10n.t("معرّف الاشتراك فارغ") }
        require(name.isNotBlank() && name.length <= MAX_NAME_LENGTH &&
            name.none { it.isISOControl() }) { L10n.t("اسم الاشتراك غير صالح") }
        SubscriptionUrl.validate(url)
        require(autoUpdateHours in AUTO_UPDATE_OPTIONS) {
            L10n.t("فاصل التحديث التلقائي غير مدعوم")
        }
        require(lastUpdatedAtMillis >= 0) { L10n.t("وقت آخر تحديث غير صالح") }
        require(profileIds.size <= SubscriptionParser.MAX_LINKS) {
            L10n.t("عدد بروفايلات الاشتراك أكبر من الحد المسموح")
        }
        require(profileIds.all { it.isNotBlank() && it.none { c -> c.isISOControl() } }) {
            L10n.t("قائمة بروفايلات الاشتراك غير صالحة")
        }
        require(
            usageUploadBytes >= 0L && usageDownloadBytes >= 0L &&
                usageTotalBytes >= 0L && expiresAtMillis >= 0L
        ) { L10n.t("بيانات استهلاك الاشتراك غير صالحة") }
    }

    /** هل حان التحديث التلقائي عند فتح القسم؟ */
    fun isDue(nowMillis: Long): Boolean =
        autoUpdateHours > 0 &&
            (lastUpdatedAtMillis <= 0L ||
                nowMillis - lastUpdatedAtMillis >= autoUpdateHours * 3_600_000L)

    fun toJson(): String = JsonMini.stringify(
        linkedMapOf<String, Any?>(
            "type" to TYPE,
            "version" to 1,
            "id" to id,
            "name" to name,
            "url" to url,
            "autoUpdateHours" to autoUpdateHours,
            "lastUpdatedAtMillis" to lastUpdatedAtMillis,
            "profileIds" to profileIds,
            "usageUploadBytes" to usageUploadBytes,
            "usageDownloadBytes" to usageDownloadBytes,
            "usageTotalBytes" to usageTotalBytes,
            "expiresAtMillis" to expiresAtMillis
        )
    )

    companion object {
        const val TYPE = "hero-subscription"
        const val MAX_NAME_LENGTH = 60
        val AUTO_UPDATE_OPTIONS = listOf(0, 6, 12, 24)

        /** إنشاء من إدخال المستخدم؛ الاسم الفارغ يأخذ اسماً افتراضياً. */
        fun create(name: String, rawUrl: String, autoUpdateHours: Int): Subscription {
            val cleanName = name.trim()
            require(cleanName.length <= MAX_NAME_LENGTH &&
                cleanName.none { it.isISOControl() }) {
                L10n.t("اسم الاشتراك طويل أو يحتوي أحرفاً غير صالحة")
            }
            val subscription = Subscription(
                id = UUID.randomUUID().toString(),
                name = cleanName.ifEmpty { L10n.t("اشتراك") },
                url = SubscriptionUrl.validate(rawUrl),
                autoUpdateHours = autoUpdateHours
            )
            subscription.validate()
            return subscription
        }

        /** أخطاء عربية لا تحتوي أي قيمة من المدخلات (الرابط سرّ). */
        fun parse(json: String): Subscription {
            val root = JsonMini.parse(json) as? Map<*, *>
                ?: throw IllegalArgumentException(L10n.t("الاشتراك يجب أن يكون كائن JSON"))
            @Suppress("UNCHECKED_CAST")
            val obj = root as Map<String, Any?>
            when (obj["type"]) {
                null, TYPE -> Unit
                else -> throw IllegalArgumentException(L10n.t("نوع الاشتراك غير مدعوم"))
            }
            fun str(key: String): String =
                (obj[key] as? String) ?: throw IllegalArgumentException(L10n.t("حقل $key مفقود أو ليس نصاً"))
            fun long(key: String): Long = when (val v = obj[key]) {
                null -> 0L
                is Long -> v
                is Double -> v.toLong()
                else -> throw IllegalArgumentException(L10n.t("حقل $key يجب أن يكون رقماً"))
            }
            val profileIds = when (val raw = obj["profileIds"]) {
                null -> emptyList()
                is List<*> -> raw.map {
                    (it as? String)?.trim()
                        ?: throw IllegalArgumentException(L10n.t("قائمة profileIds يجب أن تحتوي نصوصاً فقط"))
                }
                else -> throw IllegalArgumentException(L10n.t("حقل profileIds يجب أن يكون قائمة نصوص"))
            }
            val subscription = Subscription(
                id = str("id").trim().ifEmpty {
                    throw IllegalArgumentException(L10n.t("حقل id فارغ"))
                },
                name = str("name").trim(),
                url = SubscriptionUrl.validate(str("url")),
                autoUpdateHours = long("autoUpdateHours").toInt(),
                lastUpdatedAtMillis = long("lastUpdatedAtMillis"),
                profileIds = profileIds.distinct(),
                usageUploadBytes = long("usageUploadBytes").coerceAtLeast(0L),
                usageDownloadBytes = long("usageDownloadBytes").coerceAtLeast(0L),
                usageTotalBytes = long("usageTotalBytes").coerceAtLeast(0L),
                expiresAtMillis = long("expiresAtMillis").coerceAtLeast(0L)
            )
            subscription.validate()
            return subscription
        }
    }
}

/**
 * تحقق رابط الاشتراك: HTTPS فقط (يُرفض http صراحة)، بلا بيانات
 * اعتماد مضمّنة، وبلا جزء fragment (لا يُرسل للسيرفر أصلاً).
 * رسائل الأخطاء لا تحتوي أي جزء من الرابط.
 */
object SubscriptionUrl {

    const val MAX_LENGTH = 4096

    fun validate(raw: String): String {
        val url = raw.trim()
        require(url.isNotEmpty()) { L10n.t("الصق رابط الاشتراك الأول.") }
        require(url.length <= MAX_LENGTH) { L10n.t("رابط الاشتراك أطول من الحد المسموح.") }
        require(url.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("رابط الاشتراك يحتوي مسافات أو أحرفاً غير صالحة — انسخه كاملاً كما هو.")
        }
        val schemeEnd = url.indexOf("://")
        require(schemeEnd > 0) {
            L10n.t("رابط الاشتراك غير صالح. المتوقع رابط يبدأ بـ https://")
        }
        when (val scheme = url.substring(0, schemeEnd).lowercase()) {
            "https" -> Unit
            "http" -> throw IllegalArgumentException(
                L10n.t("روابط http غير مقبولة للاشتراكات لأنها غير مشفّرة، ") +
                    L10n.t("والرابط نفسه سرّ. استخدم رابط https:// من المزوّد.")
            )
            else -> throw IllegalArgumentException(
                L10n.t("رابط الاشتراك يجب أن يبدأ بـ https:// فقط.")
            )
        }
        val rest = url.substring(schemeEnd + 3).substringBefore('#')
        require(rest.isNotEmpty()) { L10n.t("رابط الاشتراك ناقص: لا يوجد عنوان سيرفر.") }
        // التأكد من سلامة الصيغة العامة دون الاعتماد على URI.getHost
        // (يرفض أسماء مضيف فيها شرطة سفلية رغم أنها تعمل عملياً)
        try {
            URI("https://$rest")
        } catch (e: Exception) {
            throw IllegalArgumentException(L10n.t("رابط الاشتراك غير صالح الصيغة."))
        }
        val authority = rest.substringBefore('/').substringBefore('?')
        require(authority.isNotEmpty()) { L10n.t("رابط الاشتراك ناقص: لا يوجد عنوان سيرفر.") }
        require(!authority.contains('@')) {
            L10n.t("رابط الاشتراك يحتوي بيانات اعتماد مضمّنة قبل علامة @، ") +
                L10n.t("وهي غير مدعومة. اطلب من المزوّد رابطاً بتوكن في المسار أو الاستعلام.")
        }
        val host: String
        val portText: String?
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            require(close > 1) { L10n.t("رابط الاشتراك غير صالح: صيغة عنوان IPv6 غير سليمة.") }
            host = authority.substring(1, close)
            val tail = authority.substring(close + 1)
            require(tail.isEmpty() || tail.startsWith(":")) {
                L10n.t("رابط الاشتراك غير صالح الصيغة.")
            }
            portText = tail.removePrefix(":").ifEmpty { null }
            require(host.all { it.isLetterOrDigit() || it == ':' || it == '.' }) {
                L10n.t("رابط الاشتراك غير صالح: عنوان السيرفر يحتوي أحرفاً غير صالحة.")
            }
        } else {
            val colon = authority.lastIndexOf(':')
            if (colon >= 0) {
                host = authority.substring(0, colon)
                portText = authority.substring(colon + 1)
            } else {
                host = authority
                portText = null
            }
            require(host.isNotEmpty() &&
                host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }) {
                L10n.t("رابط الاشتراك غير صالح: عنوان السيرفر يحتوي أحرفاً غير صالحة.")
            }
        }
        if (portText != null) {
            val port = portText.toIntOrNull()
            require(port != null && port in 1..65535) {
                L10n.t("رابط الاشتراك غير صالح: البورت خارج المدى 1..65535.")
            }
        }
        return "https://$rest"
    }
}

/**
 * بيانات استهلاك/انتهاء الاشتراك من ترويسة `subscription-userinfo`
 * القياسية لدى مزوّدي الاشتراكات:
 * `upload=<bytes>; download=<bytes>; total=<bytes>; expire=<epoch>`.
 * كل الحقول اختيارية؛ expire بالثواني عادة ونقبل المللي ثانية أيضاً.
 */
data class SubscriptionUsageInfo(
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expiresAtMillis: Long = 0L
) {
    val usedBytes: Long get() = uploadBytes + downloadBytes
    val isEmpty: Boolean
        get() = usedBytes == 0L && totalBytes == 0L && expiresAtMillis == 0L

    /** تطبيق البيانات على اشتراك؛ الغائب يبقي القيمة السابقة. */
    fun applyTo(subscription: Subscription): Subscription = subscription.copy(
        usageUploadBytes = uploadBytes,
        usageDownloadBytes = downloadBytes,
        usageTotalBytes = totalBytes,
        expiresAtMillis = if (expiresAtMillis > 0L) expiresAtMillis
        else subscription.expiresAtMillis
    )

    companion object {
        /** تحليل متسامح: أي جزء تالف يُتجاهل، ولا يرمي أبداً. */
        fun parseHeader(raw: String?): SubscriptionUsageInfo? {
            if (raw.isNullOrBlank() || raw.length > 512) return null
            var upload = 0L
            var download = 0L
            var total = 0L
            var expire = 0L
            for (part in raw.split(';', ',')) {
                val pieces = part.split('=', limit = 2)
                if (pieces.size != 2) continue
                val key = pieces[0].trim().lowercase()
                val value = pieces[1].trim().toLongOrNull() ?: continue
                if (value < 0L) continue
                when (key) {
                    "upload" -> upload = value
                    "download" -> download = value
                    "total" -> total = value
                    "expire", "expires", "expiry" -> expire = value
                }
            }
            val expiresAtMillis = when {
                expire <= 0L -> 0L
                // ثوانٍ منذ epoch (الصيغة القياسية)
                expire < 100_000_000_000L -> expire * 1000L
                else -> expire
            }
            val info = SubscriptionUsageInfo(upload, download, total, expiresAtMillis)
            return info.takeUnless { it.isEmpty }
        }
    }
}

/** نتيجة جلب اشتراك: البروفايلات المحللة + بيانات الاستهلاك إن أُبلغت. */
data class SubscriptionFetchResult(
    val parsed: SubscriptionParseResult,
    val usageInfo: SubscriptionUsageInfo? = null
)

/** رابط واحد صالح من محتوى اشتراك: النص الأصلي + التحليل. */
data class SubscriptionLink(val raw: String, val link: XrayLink)

data class SubscriptionParseResult(
    val links: List<SubscriptionLink>,
    /** روابط/أسطر غير صالحة تم تجاهلها. */
    val failedCount: Int,
    /** روابط مكررة دلالياً (نفس الاتصال باسم/صيغة مختلفة) أُزيلت. */
    val duplicateCount: Int = 0,
    /** روابط صالحة زائدة عن الحد الأقصى تم تجاهلها. */
    val ignoredExtraCount: Int,
    val decodedFromBase64: Boolean
)

/**
 * تحليل محتوى اشتراك: base64 كلي (الصيغة الشائعة)، أو روابط نصية
 * بسطر لكل رابط، أو مختلط (روابط + كتل base64 + أسطر تالفة).
 * حدود صارمة للحجم والعدد، ورسائل عربية بلا أي جزء من المحتوى.
 */
object SubscriptionParser {

    const val MAX_CONTENT_BYTES = 2 * 1024 * 1024
    const val MAX_LINKS = 200
    private const val MAX_DECODE_DEPTH = 3

    private val LINK_RE = Regex("""(?i)\b(vmess|vless|trojan|ss|hysteria2|hy2|tuic)://[^\s"'<>]+""")
    private val BASE64_RE = Regex("""^[A-Za-z0-9+/=_-]+$""")

    fun parse(content: String): SubscriptionParseResult {
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_CONTENT_BYTES) {
            L10n.t("محتوى الاشتراك أكبر من الحد المسموح (2MB).")
        }
        val text = content.removePrefix("\uFEFF")
        require(text.isNotBlank()) {
            L10n.t("محتوى الاشتراك فارغ. تأكد أن الرابط رابط اشتراك فعلي من المزوّد.")
        }
        val collected = collect(text, depth = 0)
        val unique = collected.candidates.distinct()
        val ignoredExtra = (unique.size - MAX_LINKS).coerceAtLeast(0)
        val links = mutableListOf<SubscriptionLink>()
        val seenCanonical = mutableSetOf<String>()
        var duplicates = 0
        var failed = collected.junkLines
        for (raw in unique.take(MAX_LINKS)) {
            try {
                val parsed = XrayLinkParser.parse(raw)
                // تكرار دلالي: نفس الاتصال باسم أو ترتيب معاملات
                // مختلف لا يصنع بروفايلاً ثانياً
                if (!seenCanonical.add(parsed.canonicalKey())) {
                    duplicates++
                    continue
                }
                links.add(SubscriptionLink(raw, parsed))
            } catch (e: IllegalArgumentException) {
                failed++
            }
        }
        if (links.isEmpty()) {
            throw IllegalArgumentException(
                when {
                    text.contains("proxies:") ->
                        L10n.t("المحتوى بصيغة Clash YAML، وهي غير مدعومة هنا. ") +
                            L10n.t("اطلب من المزوّد رابط اشتراك بصيغة base64 أو روابط ") +
                            L10n.t("vmess/vless/trojan/ss/hysteria2/tuic (صيغة v2ray).")
                    collected.candidates.isNotEmpty() ->
                        L10n.t("كل الروابط في الاشتراك غير صالحة أو غير مدعومة ") +
                            L10n.t("(${collected.candidates.size}). لم يُغيَّر أي بروفايل.")
                    else ->
                        L10n.t("لم أجد أي رابط vmess/vless/trojan/ss/hysteria2/tuic في محتوى الاشتراك. ") +
                            L10n.t("ممكن الرابط منتهي أو المحتوى بصيغة غير مدعومة.")
                }
            )
        }
        return SubscriptionParseResult(
            links = links,
            failedCount = failed,
            duplicateCount = duplicates,
            ignoredExtraCount = ignoredExtra,
            decodedFromBase64 = collected.decodedFromBase64
        )
    }

    fun parseBytes(bytes: ByteArray): SubscriptionParseResult {
        require(bytes.size <= MAX_CONTENT_BYTES) {
            L10n.t("محتوى الاشتراك أكبر من الحد المسموح (2MB).")
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException(
                L10n.t("محتوى الاشتراك ليس نصاً سليماً (UTF-8). ممكن الرابط لا يعود باشتراك فعلي.")
            )
        }
        return parse(text)
    }

    private class Collected(
        val candidates: List<String>,
        val junkLines: Int,
        val decodedFromBase64: Boolean
    )

    private fun collect(text: String, depth: Int): Collected {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val hasLinkLine = lines.any { LINK_RE.containsMatchIn(it) }

        // base64 كلي: لا روابط ظاهرة، والمحتوى كله كتلة واحدة
        // (قد تكون طبقتين: المفكوك نفسه base64 آخر بلا روابط ظاهرة)
        if (!hasLinkLine && depth < MAX_DECODE_DEPTH) {
            val compact = text.replace(Regex("\\s"), "")
            val decoded = decodeBase64Text(compact)
            if (decoded != null) {
                val inner = collect(decoded, depth + 1)
                if (inner.candidates.isNotEmpty()) {
                    return Collected(
                        inner.candidates, inner.junkLines, decodedFromBase64 = true
                    )
                }
            }
        }

        val candidates = mutableListOf<String>()
        var junk = 0
        var decodedAny = false
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val matches = LINK_RE.findAll(line).map { trimCandidate(it.value) }.toList()
            when {
                matches.isNotEmpty() -> {
                    candidates.addAll(matches)
                    index++
                }
                line.startsWith("#") || line.startsWith("//") -> index++ // تعليق
                isBase64Line(line) && depth < MAX_DECODE_DEPTH -> {
                    // كتلة base64 مختلطة بين الروابط (قد تمتد لعدة أسطر)
                    var end = index
                    val block = StringBuilder()
                    while (end < lines.size && isBase64Line(lines[end]) &&
                        !LINK_RE.containsMatchIn(lines[end])
                    ) {
                        block.append(lines[end])
                        end++
                    }
                    val decoded = decodeBase64Text(block.toString())
                    if (decoded != null && LINK_RE.containsMatchIn(decoded)) {
                        val inner = collect(decoded, depth + 1)
                        candidates.addAll(inner.candidates)
                        junk += inner.junkLines
                        decodedAny = true
                    } else {
                        junk += end - index
                    }
                    index = end
                }
                else -> {
                    junk++
                    index++
                }
            }
        }
        return Collected(candidates, junk, decodedAny)
    }

    private fun isBase64Line(line: String): Boolean =
        line.length >= 8 && BASE64_RE.matches(line)

    /** فك base64 صارم: أحرف صالحة فقط وناتج نص UTF-8 سليم. */
    private fun decodeBase64Text(compact: String): String? {
        if (compact.length < 8 || !BASE64_RE.matches(compact)) return null
        val bytes = try {
            var s = compact.replace('-', '+').replace('_', '/')
            val remainder = s.length % 4
            if (remainder == 1) return null
            if (remainder > 0) s += "=".repeat(4 - remainder)
            Base64.getDecoder().decode(s)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (bytes.size > MAX_CONTENT_BYTES) return null
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    /** إزالة علامات ترقيم لاحقة من نص محيط بالرابط، لا من الرابط نفسه. */
    private fun trimCandidate(raw: String): String =
        raw.trimEnd(',', ';')
}

/**
 * دمج روابط اشتراك محدثة مع البروفايلات الحالية دون تكرار:
 * - رابط يطابق دلالياً بروفايلاً قديماً من نفس الاشتراك يبقي
 *   معرّفه (فالمفضلة والبيانات والجدولة تبقى) وتجاوز SNI وDNS،
 *   ولو تغيّر اسمه أو صيغة رابطه. عند تكرار قديم يُفضَّل المفضّل.
 * - رابط يطابق بروفايلاً موجوداً خارج الاشتراك (يدوي/اشتراك آخر)
 *   لا يُكرَّر؛ البروفايل الباقي بمفضلته هو المعتمد.
 * منطق نقي قابل للاختبار.
 */
object SubscriptionMerge {

    data class Plan(
        val profiles: List<XrayProfile>,
        /** روابط تُخطيت لأنها موجودة أصلاً خارج هذا الاشتراك. */
        val skippedExistingDuplicates: Int
    )

    fun plan(
        oldSubscriptionProfiles: List<XrayProfile>,
        otherProfiles: List<XrayProfile>,
        links: List<SubscriptionLink>,
        favoriteIds: Set<String> = emptySet()
    ): Plan {
        fun canonicalOf(profile: XrayProfile): String? =
            runCatching { profile.parsed().canonicalKey() }.getOrNull()

        val otherCanonicals = otherProfiles
            .mapNotNull { canonicalOf(it) }
            .toSet()
        val oldByCanonical = oldSubscriptionProfiles
            .groupBy { canonicalOf(it) }
            .mapValues { (_, group) ->
                group.firstOrNull { it.id in favoriteIds } ?: group.first()
            }
        var skipped = 0
        val profiles = mutableListOf<XrayProfile>()
        val seen = mutableSetOf<String>()
        for (entry in links) {
            val key = entry.link.canonicalKey()
            if (!seen.add(key)) continue
            if (key in otherCanonicals) {
                skipped++
                continue
            }
            val created = XrayProfile.fromLink(entry.link, entry.raw)
            val previous = oldByCanonical[key]
            profiles += if (previous == null) {
                created
            } else {
                created.copy(
                    id = previous.id,
                    sniOverride = previous.sniOverride,
                    dns = previous.dns
                )
            }
        }
        return Plan(profiles, skipped)
    }
}

/**
 * جلب محتوى اشتراك عبر HTTPS فقط. إعادة التوجيه تُتَّبع يدوياً
 * مع إعادة التحقق من كل وجهة (لا نزول إلى http أبداً)، ومهلات
 * وحجم أقصى صارمان. لا يُسجَّل الرابط في أي مكان، ورسائل الأخطاء
 * لا تحتوي الرابط أو اسم المضيف أو نص الاستثناء الأصلي.
 * استدعِ من خيط IO.
 */
object SubscriptionFetcher {

    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 15_000
    const val MAX_REDIRECTS = 5

    fun fetch(rawUrl: String): SubscriptionFetchResult {
        var current = SubscriptionUrl.validate(rawUrl)
        var redirects = 0
        while (true) {
            val connection = try {
                URL(current).openConnection()
            } catch (e: Exception) {
                throw IllegalArgumentException(L10n.t("رابط الاشتراك غير صالح الصيغة."))
            }
            require(connection is HttpsURLConnection) {
                L10n.t("روابط الاشتراك يجب أن تكون HTTPS فقط.")
            }
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "text/plain, */*;q=0.8")
            connection.setRequestProperty("User-Agent", "HeroVPN (Android)")
            connection.setRequestProperty("Cache-Control", "no-cache")
            try {
                val code = connection.responseCode
                when {
                    code in intArrayOf(
                        HttpURLConnection.HTTP_MOVED_PERM,
                        HttpURLConnection.HTTP_MOVED_TEMP,
                        HttpURLConnection.HTTP_SEE_OTHER,
                        307, 308
                    ) -> {
                        val location = connection.getHeaderField("Location")
                            ?: throw IllegalArgumentException(
                                L10n.t("سيرفر الاشتراك أعاد توجيهاً بلا وجهة. جرّب لاحقاً.")
                            )
                        if (++redirects > MAX_REDIRECTS) {
                            throw IllegalArgumentException(
                                L10n.t("سيرفر الاشتراك يعيد التوجيه مرات كثيرة. تأكد من الرابط.")
                            )
                        }
                        val resolved = try {
                            URI(current).resolve(location).toString()
                        } catch (e: Exception) {
                            throw IllegalArgumentException(
                                L10n.t("سيرفر الاشتراك أعاد توجيهاً غير صالح.")
                            )
                        }
                        // يعيد التحقق: أي نزول إلى http يُرفض هنا
                        current = SubscriptionUrl.validate(resolved)
                    }
                    code == HttpURLConnection.HTTP_OK -> {
                        val declared = connection.contentLengthLong
                        require(declared < 0 || declared <= SubscriptionParser.MAX_CONTENT_BYTES) {
                            L10n.t("محتوى الاشتراك أكبر من الحد المسموح (2MB).")
                        }
                        val usageInfo = SubscriptionUsageInfo.parseHeader(
                            connection.getHeaderField("subscription-userinfo")
                        )
                        val bytes = connection.inputStream.use { readBounded(it) }
                        return SubscriptionFetchResult(
                            parsed = SubscriptionParser.parseBytes(bytes),
                            usageInfo = usageInfo
                        )
                    }
                    code == 401 || code == 403 -> throw IllegalArgumentException(
                        L10n.t("السيرفر رفض رابط الاشتراك (HTTP $code) — ممكن الرابط ") +
                            L10n.t("انتهى أو اتغيّر عند المزوّد. حدّث الرابط منه.")
                    )
                    code == 404 -> throw IllegalArgumentException(
                        L10n.t("رابط الاشتراك غير موجود على السيرفر (HTTP 404) — ") +
                            L10n.t("ممكن اتحذف أو اتغيّر. حدّث الرابط من المزوّد.")
                    )
                    code == 429 -> throw IllegalArgumentException(
                        L10n.t("طلبات كثيرة على سيرفر الاشتراك (HTTP 429). استنى شوية وجرّب تاني.")
                    )
                    code >= 500 -> throw IllegalArgumentException(
                        L10n.t("سيرفر الاشتراك فيه مشكلة حالياً (HTTP $code). جرّب لاحقاً.")
                    )
                    else -> throw IllegalArgumentException(
                        L10n.t("سيرفر الاشتراك رد برد غير متوقع (HTTP $code).")
                    )
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw IllegalArgumentException(
                    L10n.t("انتهت مهلة جلب الاشتراك. تأكد من الاتصال وجرّب تاني.")
                )
            } catch (e: UnknownHostException) {
                throw IllegalArgumentException(
                    L10n.t("تعذر الوصول لسيرفر الاشتراك. تأكد أن الإنترنت شغال وجرّب تاني.")
                )
            } catch (e: SSLException) {
                throw IllegalArgumentException(
                    L10n.t("شهادة TLS لسيرفر الاشتراك غير صالحة، فرفضنا الاتصال حفاظاً ") +
                        L10n.t("على سرية الرابط.")
                )
            } catch (e: IOException) {
                throw IllegalArgumentException(
                    L10n.t("تعذر جلب الاشتراك بسبب مشكلة في الشبكة. جرّب تاني.")
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun readBounded(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= SubscriptionParser.MAX_CONTENT_BYTES) {
                L10n.t("محتوى الاشتراك أكبر من الحد المسموح (2MB).")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
