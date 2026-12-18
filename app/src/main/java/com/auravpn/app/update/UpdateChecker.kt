package com.auravpn.app.update

import com.auravpn.app.data.JsonMini
import java.net.URI

/**
 * منطق فحص التحديثات النقي (بدون أندرويد وبدون شبكة) حتى يُختبر
 * بوحدات محلية: تحليل وسم الإصدار ومقارنته، تحليل استجابة
 * GitHub Releases API، اختيار أصل APK المناسب لمعمارية الجهاز،
 * والتحقق من أن روابط التنزيل HTTPS ومن نطاقات GitHub الرسمية فقط.
 *
 * مصدر التحديث الوحيد هو مستودع المشروع العام. الفحص طلب GET عام
 * لا يحمل أي بيانات مستخدم أو بروفايلات أو روابط اشتراك.
 */
object UpdateChecker {

    /** مستودع المشروع العام؛ مصدر الإصدارات الرسمي الوحيد. */
    const val REPO = "herokarate/hero-vpn"

    /** نقطة أحدث إصدار منشور (تتجاهل المسودات والإصدارات التجريبية). */
    const val LATEST_RELEASE_API =
        "https://api.github.com/repos/$REPO/releases/latest"

    /** أقصى فاصل بين فحصين تلقائيين: مرة كل 24 ساعة. */
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    /** مدة تأجيل التنبيه عند ضغط «لاحقاً»: يوم واحد. */
    const val SNOOZE_MS = 24L * 60 * 60 * 1000

    /** حد أعلى لحجم استجابة API المقبولة (حماية من ردود شاذة). */
    const val MAX_API_BYTES = 1024 * 1024

    /** حد أعلى لحجم APK مقبول للتنزيل (النسخة الشاملة ~92MB حالياً). */
    const val MAX_APK_BYTES = 400L * 1024 * 1024

    // -----------------------------------------------------------------
    // الإصدارات
    // -----------------------------------------------------------------

    /**
     * رقم إصدار دلالي مبسّط (major.minor.patch). المقارنة رقمية
     * مكوّناً بمكوّن، فـ 1.10.0 أحدث من 1.9.0.
     */
    data class AppVersion(val major: Int, val minor: Int, val patch: Int) :
        Comparable<AppVersion> {
        override fun compareTo(other: AppVersion): Int = when {
            major != other.major -> major.compareTo(other.major)
            minor != other.minor -> minor.compareTo(other.minor)
            else -> patch.compareTo(other.patch)
        }

        override fun toString(): String = "$major.$minor.$patch"
    }

    private val VERSION_REGEX =
        Regex("""^(\d{1,6})\.(\d{1,6})(?:\.(\d{1,6}))?(?:[-+][0-9A-Za-z.\-]+)?$""")

    /**
     * يستخرج رقم الإصدار من وسم GitHub أو من versionName.
     * الصيغ المدعومة: `Hero-VPN-1.9.0` و`v1.9.0` و`1.9.0` و`1.9`
     * (مع لاحقة اختيارية مثل `-beta` تُتجاهل في المقارنة).
     * يعيد null لأي صيغة أخرى حتى لا نخمّن إصداراً من وسم غريب.
     */
    fun parseVersion(raw: String?): AppVersion? {
        if (raw.isNullOrBlank()) return null
        var text = raw.trim()
        // بادئات الوسم المعروفة فقط، وبترتيب الأطول أولاً
        for (prefix in listOf("hero-vpn-", "hero_vpn-", "hero-vpn", "v", "V")) {
            if (text.startsWith(prefix, ignoreCase = true)) {
                text = text.substring(prefix.length).trim()
                break
            }
        }
        val match = VERSION_REGEX.matchEntire(text) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: 0
        return AppVersion(major, minor, patch)
    }

    // -----------------------------------------------------------------
    // نموذج الإصدار من GitHub
    // -----------------------------------------------------------------

    /** أصل مرفق بإصدار GitHub (ملف APK قابل للتنزيل). */
    data class ReleaseAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        /** بصمة SHA-256 سداسية صغيرة إن أعلنها GitHub أو الملاحظات. */
        val sha256: String? = null
    )

    /** إصدار منشور كما يصفه GitHub Releases API. */
    data class GithubRelease(
        val tag: String,
        val version: AppVersion,
        val title: String,
        val notes: String,
        val pageUrl: String?,
        val assets: List<ReleaseAsset>
    )

    /**
     * يحلّل استجابة `releases/latest`. يعيد null عند أي نقص جوهري
     * (وسم غير قابل للتحليل، مسودة/تجريبي، لا أصول) بدل تخمين.
     * لا تتضمن الأخطاء أي جزء من الاستجابة.
     */
    fun parseReleaseJson(json: String): GithubRelease? {
        val root = runCatching { JsonMini.parse(json) }.getOrNull()
            as? Map<*, *> ?: return null
        if (root["draft"] == true || root["prerelease"] == true) return null
        val tag = root["tag_name"] as? String ?: return null
        val version = parseVersion(tag) ?: return null
        val notes = (root["body"] as? String)?.trim().orEmpty()
        val rawAssets = root["assets"] as? List<*> ?: return null
        val assets = rawAssets.mapNotNull { item ->
            val asset = item as? Map<*, *> ?: return@mapNotNull null
            val name = asset["name"] as? String ?: return@mapNotNull null
            val url = asset["browser_download_url"] as? String
                ?: return@mapNotNull null
            val size = when (val s = asset["size"]) {
                is Long -> s
                is Double -> s.toLong()
                is Int -> s.toLong()
                else -> 0L
            }
            // GitHub يعلن بصمة الأصل أحياناً بصيغة "sha256:<hex>"
            val digest = (asset["digest"] as? String)
                ?.substringAfter("sha256:", "")
                ?.trim()?.lowercase()
                ?.takeIf { SHA256_REGEX.matches(it) }
            ReleaseAsset(
                name = name,
                downloadUrl = url,
                sizeBytes = size,
                sha256 = digest ?: extractSha256FromNotes(notes, name)
            )
        }
        if (assets.isEmpty()) return null
        return GithubRelease(
            tag = tag,
            version = version,
            title = (root["name"] as? String)?.trim().orEmpty(),
            notes = notes,
            pageUrl = (root["html_url"] as? String)
                ?.takeIf { isTrustedGithubUrl(it) },
            assets = assets
        )
    }

    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val SHA256_FIND = Regex("\\b[0-9a-fA-F]{64}\\b")

    /**
     * يستخرج بصمة SHA-256 الخاصة بأصل بعينه من ملاحظات الإصدار:
     * سطر يجمع اسم الملف والبصمة (الصيغة الموثقة في قالب الإصدار)،
     * أو بصمة وحيدة في الملاحظات كلها. عند تعدد بصمات بلا أسماء
     * ملفات نعيد null حتى لا نتحقق من بصمة ملف آخر بالخطأ.
     */
    fun extractSha256FromNotes(notes: String, assetName: String): String? {
        if (notes.isBlank()) return null
        for (line in notes.lineSequence()) {
            if (line.contains(assetName)) {
                SHA256_FIND.find(line)?.let {
                    return it.value.lowercase()
                }
            }
        }
        val all = SHA256_FIND.findAll(notes)
            .map { it.value.lowercase() }.toSet()
        return all.singleOrNull()
    }

    // -----------------------------------------------------------------
    // اختيار الأصل المناسب
    // -----------------------------------------------------------------

    /**
     * وسوم المعماريات كما قد تظهر في أسماء الأصول. إصداراتنا تسمي
     * أصل arm64-v8a بـ «arm64» اختصاراً (hero-vpn-1.9.0-arm64-…)،
     * فيجب مطابقة الاسمين. أصل لمعمارية أخرى وحدها لا يصلح للتثبيت.
     */
    private val ABI_TOKENS = mapOf(
        "arm64-v8a" to listOf("arm64-v8a", "arm64"),
        "armeabi-v7a" to listOf("armeabi-v7a", "armeabi", "armv7"),
        "x86_64" to listOf("x86_64", "x64"),
        "x86" to listOf("x86")
    )

    private val ALL_ABI_TOKENS = ABI_TOKENS.values.flatten()

    /** هل يحمل اسم الأصل وسم معمارية [abi] (أو اختصارها المعروف)؟ */
    private fun assetMatchesAbi(assetName: String, abi: String): Boolean {
        val name = assetName.lowercase()
        val tokens = ABI_TOKENS[abi.lowercase()] ?: listOf(abi.lowercase())
        return tokens.any { token ->
            // «x86» وحدها لا تطابق «x86_64» حتى لا يأخذ جهاز x86
            // أصل 64-بت لا يعمل عليه
            if (token == "x86") {
                name.contains("x86") && !name.contains("x86_64")
            } else {
                name.contains(token)
            }
        }
    }

    /**
     * يختار APK الإصدار المناسب: أولاً أصل يحمل معمارية الجهاز
     * بترتيب تفضيل الجهاز نفسه، ثم أصل «universal»، ثم أصل عام
     * بلا أي وسم معمارية. أصول debug وأصول معماريات أخرى وحدها
     * تُستبعد، وروابط خارج نطاقات GitHub الرسمية تُستبعد دائماً.
     */
    fun selectAsset(
        assets: List<ReleaseAsset>,
        supportedAbis: List<String>
    ): ReleaseAsset? {
        val apks = assets.filter { asset ->
            val name = asset.name.lowercase()
            name.endsWith(".apk") &&
                !name.contains("debug") &&
                asset.sizeBytes in 1..MAX_APK_BYTES &&
                isTrustedGithubUrl(asset.downloadUrl)
        }
        if (apks.isEmpty()) return null
        for (abi in supportedAbis) {
            apks.firstOrNull { assetMatchesAbi(it.name, abi) }
                ?.let { return it }
        }
        apks.firstOrNull { it.name.lowercase().contains("universal") }
            ?.let { return it }
        return apks.firstOrNull { asset ->
            ALL_ABI_TOKENS.none { asset.name.lowercase().contains(it) }
        }
    }

    // -----------------------------------------------------------------
    // روابط موثوقة
    // -----------------------------------------------------------------

    /**
     * رابط تنزيل موثوق: HTTPS فقط، ومضيفه github.com أو نطاق فرعي
     * رسمي له، أو githubusercontent.com ونطاقاته الفرعية (منها
     * يقدّم GitHub ملفات الإصدارات فعلياً بعد إعادة التوجيه).
     * مضيفات مقلِّدة مثل evilgithub.com أو github.com.evil.com تُرفض.
     */
    fun isTrustedGithubUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.userInfo != null) return false
        val host = uri.host?.lowercase() ?: return false
        return host == "github.com" || host.endsWith(".github.com") ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    // -----------------------------------------------------------------
    // نتيجة الفحص وجدولته
    // -----------------------------------------------------------------

    /** نتيجة مقارنة الإصدار الحالي بأحدث إصدار منشور. */
    sealed interface CheckOutcome {
        /** يوجد إصدار أحدث مع أصل APK مناسب لهذا الجهاز. */
        data class UpdateAvailable(
            val release: GithubRelease,
            val asset: ReleaseAsset
        ) : CheckOutcome

        /** الإصدار المنشور هو نفسه الحالي. */
        data class UpToDate(val current: AppVersion) : CheckOutcome

        /**
         * إصدار الجهاز أحدث من المنشور (يحدث عند تثبيت نسخة قبل
         * نشرها على GitHub، مثل أول تثبيت يدوي لـ 1.9.0).
         */
        data class CurrentNewer(
            val current: AppVersion,
            val published: AppVersion
        ) : CheckOutcome

        /** يوجد إصدار أحدث لكن بلا APK مناسب لهذا الجهاز في أصوله. */
        data class NoSuitableAsset(val release: GithubRelease) : CheckOutcome
    }

    fun evaluate(
        current: AppVersion,
        release: GithubRelease,
        supportedAbis: List<String>
    ): CheckOutcome = when {
        release.version > current -> {
            val asset = selectAsset(release.assets, supportedAbis)
            if (asset != null) CheckOutcome.UpdateAvailable(release, asset)
            else CheckOutcome.NoSuitableAsset(release)
        }
        release.version == current -> CheckOutcome.UpToDate(current)
        else -> CheckOutcome.CurrentNewer(current, release.version)
    }

    /**
     * هل حان الفحص التلقائي؟ مفعّل، ومرّت 24 ساعة على آخر فحص
     * (أو لم يحدث فحص قط). ساعة الجهاز إن رجعت للخلف لا تعطّل
     * الفحص للأبد: أي فارق غير منطقي يُعامل كحلول الموعد.
     */
    fun shouldAutoCheck(
        enabled: Boolean,
        lastCheckAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (!enabled) return false
        if (lastCheckAtMs <= 0L) return true
        val elapsed = nowMs - lastCheckAtMs
        return elapsed >= AUTO_CHECK_INTERVAL_MS || elapsed < 0
    }

    /**
     * هل يُكتم تنبيه هذا الإصدار الآن لأن المستخدم ضغط «لاحقاً»
     * لنفس الإصدار ولم تنقضِ مدة التأجيل؟ إصدار أحدث من المؤجَّل
     * يظهر فوراً، والفحص اليدوي يتجاهل التأجيل دائماً.
     */
    fun isSnoozed(
        version: AppVersion,
        snoozedVersion: String?,
        snoozeUntilMs: Long,
        nowMs: Long
    ): Boolean {
        if (snoozeUntilMs <= nowMs) return false
        val snoozed = parseVersion(snoozedVersion) ?: return false
        return version <= snoozed
    }
}
