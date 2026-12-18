package com.auravpn.app.data

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

/**
 * إحصائيات استهلاك البيانات اليومية لكل بروفايل/وضع (تنزيل/رفع).
 *
 * التصميم: منطق نقي قابل للاختبار في [UsageStatsLogic] (حساب اليوم،
 * الدمج، التقليم، التجميع، الترميز المضغوط) زائد مخزن رفيع
 * [UsageStatsStore] في SharedPreferences خاصة به، مستقلاً عن
 * AppSettings. لا أسرار هنا: معرّف البروفايل والوضع وعدد البايتات
 * فقط — لا أسماء مضيفين ولا أي جزء من إعدادات الاتصال.
 *
 * «اليوم» هو اليوم المحلي للمستخدم (منطقة زمنية الجهاز افتراضياً)،
 * ويُمثَّل برقم يوم منذ epoch ‏(dayEpoch) حتى يكون الدمج والتقليم
 * حساباً عددياً بسيطاً لا يتأثر بتغيّر المنطقة الزمنية لاحقاً.
 * لا نستخدم java.time لأنه غير متاح قبل Android 8 ‏(API 26)
 * وminSdk عندنا 24، فنعتمد Calendar/TimeZone.
 */

/** وضع الاتصال الذي سُجّل الاستهلاك تحته.
 * [code] ثابت محفوظ على القرص: قيمه هي الأرقام الترتيبية القديمة
 * نفسها (كان WireGuard=0 وAmneziaWG=4 وأُزيلا في 1.15.0) حتى لا
 * تنزاح إحصائيات الأوضاع الباقية عند الترقية؛ مدخلات الوضعين
 * المحذوفين تُتخطى عند الفك. */
enum class UsageMode(val label: String, val code: Int) {
    SSH_TLS("TLS/SSH", 1),
    XRAY("Xray", 2),
    OPENVPN("OpenVPN", 3)
}

/** استهلاك يوم واحد لبروفايل واحد في وضع واحد. */
data class UsageEntry(
    val dayEpoch: Long,
    val profileId: String,
    val mode: UsageMode,
    val downloadBytes: Long,
    val uploadBytes: Long
) {
    val totalBytes: Long get() = downloadBytes + uploadBytes
}

/** استهلاك يوم واحد مجمّعاً عبر كل البروفايلات والأوضاع. */
data class DayUsage(
    val dayEpoch: Long,
    val downloadBytes: Long,
    val uploadBytes: Long
) {
    val totalBytes: Long get() = downloadBytes + uploadBytes
}

/** استهلاك بروفايل واحد (في وضع واحد) عبر فترة التجميع كلها. */
data class ProfileUsage(
    val profileId: String,
    val mode: UsageMode,
    val downloadBytes: Long,
    val uploadBytes: Long
) {
    val totalBytes: Long get() = downloadBytes + uploadBytes
}

/**
 * ملخص فترة (آخر N يوماً افتراضياً): الإجماليات، وسلسلة يومية
 * مكتملة بالأصفار للأيام بلا استهلاك (جاهزة للرسم البياني)،
 * وترتيب البروفايلات تنازلياً بالاستهلاك، وإجمالي كل وضع.
 */
data class UsageSummary(
    val fromDayEpoch: Long,
    val toDayEpoch: Long,
    val totalDownloadBytes: Long,
    val totalUploadBytes: Long,
    val perDay: List<DayUsage>,
    val perProfile: List<ProfileUsage>,
    val perMode: Map<UsageMode, DayUsage>
) {
    val totalBytes: Long get() = totalDownloadBytes + totalUploadBytes
    val isEmpty: Boolean get() = totalBytes == 0L
}

object UsageStatsLogic {

    /**
     * أيام الاحتفاظ: 62 يوماً حتى تغطي دورة حد استهلاك شهرية كاملة
     * مهما كان يوم بدئها (العرض الافتراضي في الواجهة آخر 30 يوماً).
     */
    const val RETENTION_DAYS = 62

    private const val DAY_MS = 86_400_000L

    /**
     * رقم اليوم المحلي لطابع زمني: نضيف إزاحة المنطقة الزمنية
     * (مع التوقيت الصيفي عند تلك اللحظة) ثم نقسم على طول اليوم.
     * floorDiv حتى تصح الطوابع قبل epoch أيضاً.
     */
    fun dayEpochFor(
        timestampMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val offsetMs = timeZone.getOffset(timestampMs).toLong()
        return Math.floorDiv(timestampMs + offsetMs, DAY_MS)
    }

    /**
     * طابع بداية اليوم المحلي لرقم يوم معطى (للعرض/العناوين).
     * نبدأ بتخمين UTC ثم نصحح بالإزاحة عند الناتج مرتين حتى
     * يستقر الحساب حول انتقالات التوقيت الصيفي.
     */
    fun dayStartMs(
        dayEpoch: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        var guess = dayEpoch * DAY_MS - timeZone.getOffset(dayEpoch * DAY_MS)
        repeat(2) {
            guess = dayEpoch * DAY_MS - timeZone.getOffset(guess)
        }
        return guess
    }

    /** اسم اليوم بصيغة yyyy-MM-dd في المنطقة الزمنية المعطاة. */
    fun dayLabel(
        dayEpoch: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val calendar = Calendar.getInstance(timeZone)
        calendar.timeInMillis = dayStartMs(dayEpoch, timeZone)
        return "%04d-%02d-%02d".format(
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH)
        )
    }

    /**
     * تنظيف مدخل واحد: قصّ المعرّف، وتصفير القيم السالبة (عدادات
     * تراجعت بعد إعادة تشغيل النفق مثلاً لا يجب أن تنقص الإحصائية).
     * يُرجع null إن كان المعرّف فارغاً أو اليوم والقيم كلها صفراً.
     */
    fun sanitized(entry: UsageEntry): UsageEntry? {
        val id = entry.profileId.trim()
        if (id.isEmpty()) return null
        val clean = entry.copy(
            profileId = id,
            downloadBytes = entry.downloadBytes.coerceAtLeast(0L),
            uploadBytes = entry.uploadBytes.coerceAtLeast(0L)
        )
        return if (clean.totalBytes == 0L) null else clean
    }

    /**
     * دمج مداخل مكررة (نفس اليوم والبروفايل والوضع) بجمع البايتات،
     * مع التنظيف، وترتيب ثابت: اليوم تصاعدياً ثم الوضع ثم المعرّف.
     */
    fun merge(entries: List<UsageEntry>): List<UsageEntry> {
        val byKey = LinkedHashMap<Triple<Long, String, UsageMode>, UsageEntry>()
        for (raw in entries) {
            val entry = sanitized(raw) ?: continue
            val key = Triple(entry.dayEpoch, entry.profileId, entry.mode)
            val existing = byKey[key]
            byKey[key] = if (existing == null) {
                entry
            } else {
                existing.copy(
                    downloadBytes = existing.downloadBytes + entry.downloadBytes,
                    uploadBytes = existing.uploadBytes + entry.uploadBytes
                )
            }
        }
        return byKey.values.sortedWith(
            compareBy<UsageEntry> { it.dayEpoch }
                .thenBy { it.mode.ordinal }
                .thenBy { it.profileId }
        )
    }

    /**
     * إضافة دلتا استهلاك (فرق عدادات منذ آخر قراءة) إلى قائمة
     * موجودة وإرجاع القائمة المدمجة. دلتا صفرية أو سالبة تُتجاهل.
     */
    fun addDelta(
        entries: List<UsageEntry>,
        dayEpoch: Long,
        profileId: String,
        mode: UsageMode,
        downloadDeltaBytes: Long,
        uploadDeltaBytes: Long
    ): List<UsageEntry> {
        val delta = sanitized(
            UsageEntry(dayEpoch, profileId, mode, downloadDeltaBytes, uploadDeltaBytes)
        ) ?: return merge(entries)
        return merge(entries + delta)
    }

    /**
     * تقليم ما هو أقدم من نافذة الاحتفاظ: نبقي [retentionDays] يوماً
     * شاملاً [todayEpoch]. مداخل «المستقبل» (انحراف ساعة الجهاز)
     * تُبقى حتى لا نضيّع بيانات، وستدخل النافذة مع تقدّم الأيام.
     */
    fun prune(
        entries: List<UsageEntry>,
        todayEpoch: Long,
        retentionDays: Int = RETENTION_DAYS
    ): List<UsageEntry> {
        val days = retentionDays.coerceAtLeast(1)
        val earliestKept = todayEpoch - (days - 1)
        return merge(entries).filter { it.dayEpoch >= earliestKept }
    }

    /**
     * تجميع آخر [days] يوماً شاملاً [todayEpoch]. السلسلة اليومية
     * مكتملة (أصفار للأيام الفارغة) وتصاعدية، والبروفايلات مرتبة
     * تنازلياً بالإجمالي مع حسم تعادل ثابت، و[UsageSummary.perMode]
     * يحمل إجمالي كل وضع ظهر في الفترة (يومه = أول يوم في الفترة).
     */
    fun summarize(
        entries: List<UsageEntry>,
        todayEpoch: Long,
        days: Int = RETENTION_DAYS
    ): UsageSummary {
        val windowDays = days.coerceAtLeast(1)
        val fromDay = todayEpoch - (windowDays - 1)
        val inWindow = merge(entries).filter { it.dayEpoch in fromDay..todayEpoch }

        val perDayMap = inWindow.groupBy { it.dayEpoch }
        val perDay = (0 until windowDays).map { offset ->
            val day = fromDay + offset
            val dayEntries = perDayMap[day].orEmpty()
            DayUsage(
                dayEpoch = day,
                downloadBytes = dayEntries.sumOf { it.downloadBytes },
                uploadBytes = dayEntries.sumOf { it.uploadBytes }
            )
        }

        val perProfile = inWindow
            .groupBy { it.profileId to it.mode }
            .map { (key, list) ->
                ProfileUsage(
                    profileId = key.first,
                    mode = key.second,
                    downloadBytes = list.sumOf { it.downloadBytes },
                    uploadBytes = list.sumOf { it.uploadBytes }
                )
            }
            .sortedWith(
                compareByDescending<ProfileUsage> { it.totalBytes }
                    .thenBy { it.mode.ordinal }
                    .thenBy { it.profileId }
            )

        val perMode = inWindow
            .groupBy { it.mode }
            .mapValues { (_, list) ->
                DayUsage(
                    dayEpoch = fromDay,
                    downloadBytes = list.sumOf { it.downloadBytes },
                    uploadBytes = list.sumOf { it.uploadBytes }
                )
            }

        return UsageSummary(
            fromDayEpoch = fromDay,
            toDayEpoch = todayEpoch,
            totalDownloadBytes = perDay.sumOf { it.downloadBytes },
            totalUploadBytes = perDay.sumOf { it.uploadBytes },
            perDay = perDay,
            perProfile = perProfile,
            perMode = perMode
        )
    }

    // ------------------------------------------------------------------
    // الترميز المضغوط للحفظ: سطر واحد، مدخل لكل مقطع مفصول بـ ';'
    // وبصيغة: dayEpoch,modeCode,profileId,download,upload
    // معرّف البروفايل يُرمَّز بنسبة مئوية (percent-encoding) لأي حرف
    // خارج [A-Za-z0-9._-] حتى لا يكسر الفواصل مهما كان محتواه.
    // لا نستخدم Base64 لأن java.util.Base64 غير متاح قبل API 26.
    // ------------------------------------------------------------------

    fun encode(entries: List<UsageEntry>): String =
        merge(entries).joinToString(";") { entry ->
            listOf(
                entry.dayEpoch.toString(),
                entry.mode.code.toString(),
                percentEncode(entry.profileId),
                entry.downloadBytes.toString(),
                entry.uploadBytes.toString()
            ).joinToString(",")
        }

    /** فك الترميز بتسامح: أي مقطع تالف يُتخطى ولا يرمي استثناء. */
    fun decode(text: String?): List<UsageEntry> {
        if (text.isNullOrBlank()) return emptyList()
        val decoded = text.split(';').mapNotNull { segment ->
            val parts = segment.split(',')
            if (parts.size != 5) return@mapNotNull null
            val day = parts[0].toLongOrNull() ?: return@mapNotNull null
            val mode = UsageMode.values().firstOrNull { it.code == parts[1].toIntOrNull() }
                ?: return@mapNotNull null
            val profileId = percentDecode(parts[2]) ?: return@mapNotNull null
            val download = parts[3].toLongOrNull() ?: return@mapNotNull null
            val upload = parts[4].toLongOrNull() ?: return@mapNotNull null
            UsageEntry(day, profileId, mode, download, upload)
        }
        return merge(decoded)
    }

    private fun percentEncode(value: String): String {
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val unsigned = byte.toInt() and 0xFF
            val ch = unsigned.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '.' || ch == '_' || ch == '-'
            ) {
                out.append(ch)
            } else {
                out.append('%').append("%02X".format(unsigned))
            }
        }
        return out.toString()
    }

    private fun percentDecode(value: String): String? {
        val bytes = mutableListOf<Byte>()
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch == '%') {
                if (index + 2 >= value.length) return null
                val hex = value.substring(index + 1, index + 3)
                val parsed = hex.toIntOrNull(16) ?: return null
                bytes += parsed.toByte()
                index += 3
            } else {
                // الحروف غير المرمّزة ASCII آمنة أصلاً من ترميزنا
                if (ch.code > 0x7F) return null
                bytes += ch.code.toByte()
                index++
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

/**
 * مخزن إحصائيات الاستهلاك في SharedPreferences خاصة.
 * المستدعي (الـ ViewModel/الخدمة) يمرر دلتا العدادات دورياً
 * (مثلاً كل بضع ثوانٍ أثناء الاتصال أو عند الفصل)؛ المخزن يدمجها
 * في يومها المحلي ويقلّم ما تجاوز 62 يوماً عند كل تسجيل.
 * كل العمليات متزامنة داخلياً وآمنة من خيوط متعددة.
 */
class UsageStatsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** كل المداخل المحفوظة (مدمجة ومرتبة)، دون تقليم إضافي. */
    @Synchronized
    fun entries(): List<UsageEntry> =
        UsageStatsLogic.decode(prefs.getString(KEY_ENTRIES, null))

    /**
     * تسجيل دلتا استهلاك لبروفايل/وضع في يوم [nowMs] المحلي.
     * دلتا صفرية أو سالبة لا تكتب شيئاً. يُقلَّم القديم تلقائياً.
     */
    @Synchronized
    fun record(
        profileId: String,
        mode: UsageMode,
        downloadDeltaBytes: Long,
        uploadDeltaBytes: Long,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ) {
        if (downloadDeltaBytes <= 0L && uploadDeltaBytes <= 0L) return
        val today = UsageStatsLogic.dayEpochFor(nowMs, timeZone)
        val updated = UsageStatsLogic.prune(
            UsageStatsLogic.addDelta(
                entries(), today, profileId, mode,
                downloadDeltaBytes, uploadDeltaBytes
            ),
            todayEpoch = today
        )
        save(updated)
    }

    /** ملخص آخر [days] يوماً حتى [nowMs]، جاهز للعرض مباشرة. */
    @Synchronized
    fun summary(
        days: Int = UsageStatsLogic.RETENTION_DAYS,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): UsageSummary = UsageStatsLogic.summarize(
        entries(),
        todayEpoch = UsageStatsLogic.dayEpochFor(nowMs, timeZone),
        days = days
    )

    /** مسح إحصائيات بروفايل واحد (عند حذفه مثلاً)، في وضع واحد أو كل الأوضاع. */
    @Synchronized
    fun clearProfile(profileId: String, mode: UsageMode? = null) {
        val kept = entries().filterNot {
            it.profileId == profileId.trim() && (mode == null || it.mode == mode)
        }
        save(kept)
    }

    /** مسح كل الإحصائيات. */
    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_ENTRIES).apply()
    }

    private fun save(entries: List<UsageEntry>) {
        prefs.edit()
            .putString(KEY_ENTRIES, UsageStatsLogic.encode(entries))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "usage_stats"
        private const val KEY_ENTRIES = "entries_v1"
    }
}
