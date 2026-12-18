package com.auravpn.app.data

import android.content.Context
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID
import kotlin.math.ceil

/**
 * منطق حزمة تحسينات التجربة (1.12.0): فحص صحة البروفايلات،
 * تنبيهات الانتهاء، حد الاستهلاك الشهري، وجدولة الاتصال.
 * أغلبه نقي وقابل للاختبار؛ المخازن هنا في SharedPreferences عادية
 * لأنها لا تحمل أسراراً (معرّفات وأسماء ومواعيد وحدود فقط).
 */

// ---------------------------------------------------------------------------
// فحص صحة البروفايلات
// ---------------------------------------------------------------------------

enum class HealthState {
    /** ردّ السيرفر على اتصال TCP خلال المهلة. */
    REACHABLE,

    /** بروفايل قابل للقياس بـ TCP ولم يرد خلال المهلة. */
    NO_TCP_REPLY,

    /** UDP/QUIC أو عنوان غير قابل للقياس الصادق بـ TCP. */
    UNKNOWN_UDP
}

object ProfileHealthLogic {

    fun stateOf(result: SmartProbeResult): HealthState = when {
        result.latencyMs != null -> HealthState.REACHABLE
        result.candidate.probeable -> HealthState.NO_TCP_REPLY
        else -> HealthState.UNKNOWN_UDP
    }

    /**
     * «الميتة» القابلة لعرض الحذف: قابلة للقياس بـ TCP ولم ترد فقط.
     * بروفايلات UDP/QUIC لا تُحذف بناءً على فحص لا يستطيع الحكم عليها.
     */
    fun deadResults(results: List<SmartProbeResult>): List<SmartProbeResult> =
        results.filter { stateOf(it) == HealthState.NO_TCP_REPLY }

    fun count(results: List<SmartProbeResult>, state: HealthState): Int =
        results.count { stateOf(it) == state }
}

// ---------------------------------------------------------------------------
// انتهاء البروفايلات والاشتراكات
// ---------------------------------------------------------------------------

object ExpiryLogic {

    const val DAY_MS = 86_400_000L
    val ALERT_DAY_OPTIONS = listOf(1, 3, 7, 14, 30)

    fun sanitizeAlertDays(days: Int): Int =
        if (days in ALERT_DAY_OPTIONS) days else 3

    /** أيام كاملة متبقية تقريباً؛ سالبة بعد الانتهاء. */
    fun daysRemaining(expiresAtMs: Long, nowMs: Long): Long =
        ceil((expiresAtMs - nowMs).toDouble() / DAY_MS.toDouble()).toLong()

    fun isExpired(expiresAtMs: Long, nowMs: Long): Boolean =
        expiresAtMs in 1..nowMs

    /** حان التنبيه: منتهٍ، أو داخل نافذة التنبيه قبل الانتهاء. */
    fun shouldAlert(expiresAtMs: Long, nowMs: Long, alertDays: Int): Boolean {
        if (expiresAtMs <= 0L) return false
        val window = sanitizeAlertDays(alertDays) * DAY_MS
        return expiresAtMs - nowMs <= window
    }

    /**
     * تحليل تاريخ انتهاء بصيغة yyyy-MM-dd إلى نهاية ذلك اليوم محلياً.
     * يُرجع null عند أي صيغة أخرى أو تاريخ مستحيل.
     */
    fun parseExpiryDate(
        text: String,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val match = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")
            .matchEntire(text.trim()) ?: return null
        val year = match.groupValues[1].toInt()
        val month = match.groupValues[2].toInt()
        val day = match.groupValues[3].toInt()
        if (year !in 2020..2100 || month !in 1..12 || day !in 1..31) return null
        val calendar = Calendar.getInstance(timeZone)
        calendar.isLenient = false
        calendar.clear()
        calendar.set(year, month - 1, day, 23, 59, 59)
        calendar.set(Calendar.MILLISECOND, 999)
        return runCatching { calendar.timeInMillis }.getOrNull()
            ?.takeIf {
                val check = Calendar.getInstance(timeZone).apply { timeInMillis = it }
                check.get(Calendar.YEAR) == year &&
                    check.get(Calendar.MONTH) == month - 1 &&
                    check.get(Calendar.DAY_OF_MONTH) == day
            }
    }

    /** تاريخ الانتهاء بصيغة yyyy-MM-dd للعرض وإعادة التحرير. */
    fun formatExpiryDate(
        expiresAtMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        if (expiresAtMs <= 0L) return ""
        val calendar = Calendar.getInstance(timeZone).apply {
            timeInMillis = expiresAtMs
        }
        return "%04d-%02d-%02d".format(
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH)
        )
    }
}

// ---------------------------------------------------------------------------
// حد الاستهلاك الشهري
// ---------------------------------------------------------------------------

/** إعداد حد البيانات: الحد بالبايت، ويوم بدء الدورة 1..31. */
data class DataCapConfig(
    val enabled: Boolean = false,
    val limitBytes: Long = 0L,
    val cycleStartDay: Int = 1,
    /** قطع الاتصال عند بلوغ 100%؛ مطفأ افتراضياً دائماً. */
    val disconnectAtLimit: Boolean = false
) {
    fun sanitized(): DataCapConfig = copy(
        limitBytes = limitBytes.coerceIn(0L, MAX_LIMIT_BYTES),
        cycleStartDay = cycleStartDay.coerceIn(1, 31)
    )

    val isUsable: Boolean get() = enabled && limitBytes > 0L

    companion object {
        const val BYTES_PER_GB = 1_000_000_000L
        const val MAX_LIMIT_BYTES = 10_000L * BYTES_PER_GB
    }
}

data class DataCycle(val startMs: Long, val endMs: Long) {
    val startDayEpoch: Long
        get() = UsageStatsLogic.dayEpochFor(startMs)
}

data class DataCapStatus(
    val config: DataCapConfig,
    val cycle: DataCycle,
    val usedBytes: Long
) {
    val fraction: Double
        get() = if (config.limitBytes <= 0L) 0.0
        else usedBytes.toDouble() / config.limitBytes.toDouble()

    val percent: Int get() = (fraction * 100.0).toInt().coerceAtLeast(0)
    val reached80: Boolean get() = config.isUsable && fraction >= 0.80
    val reached100: Boolean get() = config.isUsable && fraction >= 1.0

    /** مفتاح منع تكرار إشعار عتبة داخل الدورة وبنفس الحد. */
    fun notificationKey(thresholdPercent: Int): String =
        "cap:${cycle.startMs}:${config.limitBytes}:$thresholdPercent"
}

object DataCapLogic {

    /**
     * دورة الاستهلاك الحالية: تبدأ في [startDay] من الشهر (يُقصّ لآخر
     * يوم في الأشهر القصيرة، فبدء 31 في فبراير يعني 28/29) وتنتهي
     * عند بدء الدورة التالية.
     */
    fun cycleFor(
        nowMs: Long,
        startDay: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): DataCycle {
        val day = startDay.coerceIn(1, 31)
        val now = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        var start = anchor(now.get(Calendar.YEAR), now.get(Calendar.MONTH), day, timeZone)
        if (nowMs < start) {
            val previous = (now.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
            start = anchor(
                previous.get(Calendar.YEAR), previous.get(Calendar.MONTH), day, timeZone
            )
        }
        val startCalendar = Calendar.getInstance(timeZone).apply { timeInMillis = start }
        val nextMonth = (startCalendar.clone() as Calendar).apply {
            add(Calendar.MONTH, 1)
        }
        val end = anchor(
            nextMonth.get(Calendar.YEAR), nextMonth.get(Calendar.MONTH), day, timeZone
        )
        return DataCycle(startMs = start, endMs = end)
    }

    private fun anchor(year: Int, month: Int, startDay: Int, timeZone: TimeZone): Long {
        val calendar = Calendar.getInstance(timeZone)
        calendar.clear()
        calendar.set(year, month, 1, 0, 0, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val lastDay = calendar.getActualMaximum(Calendar.DAY_OF_MONTH)
        calendar.set(Calendar.DAY_OF_MONTH, minOf(startDay, lastDay))
        return calendar.timeInMillis
    }

    /** استهلاك الدورة من إحصاءات التطبيق اليومية المحلية فقط. */
    fun usedBytes(
        entries: List<UsageEntry>,
        cycle: DataCycle,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val fromDay = UsageStatsLogic.dayEpochFor(cycle.startMs, timeZone)
        val toDay = UsageStatsLogic.dayEpochFor(cycle.endMs - 1L, timeZone)
        return UsageStatsLogic.merge(entries)
            .filter { it.dayEpoch in fromDay..toDay }
            .sumOf { it.totalBytes }
    }

    fun status(
        config: DataCapConfig,
        entries: List<UsageEntry>,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): DataCapStatus {
        val clean = config.sanitized()
        val cycle = cycleFor(nowMs, clean.cycleStartDay, timeZone)
        return DataCapStatus(clean, cycle, usedBytes(entries, cycle, timeZone))
    }

    /** تحويل إدخال جيجابايت عشري إلى بايت؛ null عند إدخال غير صالح. */
    fun parseGigabytes(text: String): Long? {
        val value = text.trim().replace(',', '.').toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0.0 || value > 10_000.0) return null
        return (value * DataCapConfig.BYTES_PER_GB).toLong()
            .takeIf { it > 0L }
    }

    fun formatGigabytes(bytes: Long): String {
        val gb = bytes.toDouble() / DataCapConfig.BYTES_PER_GB.toDouble()
        return if (gb % 1.0 == 0.0) gb.toLong().toString()
        else "%.2f".format(java.util.Locale.US, gb).trimEnd('0').trimEnd('.')
    }
}

// ---------------------------------------------------------------------------
// جدولة الاتصال
// ---------------------------------------------------------------------------

enum class ScheduleAction { CONNECT, DISCONNECT }

/**
 * قاعدة جدولة واحدة. [daysMask]: bit0 الاثنين … bit6 الأحد.
 * [modeName]/[profileId] لاتصال محدد؛ فارغان لقاعدة فصل.
 * لا أسرار هنا: المعرّف والاسم المعروض فقط.
 */
data class ScheduleRule(
    val id: String = UUID.randomUUID().toString(),
    val enabled: Boolean = true,
    val action: ScheduleAction = ScheduleAction.CONNECT,
    val modeName: String = "",
    val profileId: String = "",
    val profileName: String = "",
    val hour: Int = 9,
    val minute: Int = 0,
    val daysMask: Int = ScheduleLogic.ALL_DAYS
) {
    fun validate() {
        require(id.isNotBlank()) { "schedule id" }
        require(hour in 0..23 && minute in 0..59) { "schedule time" }
        require(daysMask and ScheduleLogic.ALL_DAYS != 0) { "schedule days" }
        if (action == ScheduleAction.CONNECT) {
            require(modeName.isNotBlank() && profileId.isNotBlank()) {
                "schedule profile"
            }
        }
    }

    fun toJson(): String = JsonMini.stringify(
        linkedMapOf<String, Any?>(
            "id" to id,
            "enabled" to enabled,
            "action" to action.name,
            "modeName" to modeName,
            "profileId" to profileId,
            "profileName" to profileName,
            "hour" to hour,
            "minute" to minute,
            "daysMask" to daysMask
        )
    )

    companion object {
        fun parse(json: String): ScheduleRule? {
            val root = runCatching { JsonMini.parse(json) }.getOrNull()
                as? Map<*, *> ?: return null
            @Suppress("UNCHECKED_CAST")
            val obj = root as Map<String, Any?>
            fun str(key: String): String = (obj[key] as? String) ?: ""
            fun int(key: String, fallback: Int): Int =
                (obj[key] as? Number)?.toInt() ?: fallback
            val rule = ScheduleRule(
                id = str("id").ifBlank { return null },
                enabled = (obj["enabled"] as? Boolean) ?: true,
                action = runCatching {
                    ScheduleAction.valueOf(str("action"))
                }.getOrDefault(ScheduleAction.CONNECT),
                modeName = str("modeName"),
                profileId = str("profileId"),
                profileName = str("profileName"),
                hour = int("hour", 9),
                minute = int("minute", 0),
                daysMask = int("daysMask", ScheduleLogic.ALL_DAYS)
            )
            return rule.takeIf { runCatching { it.validate() }.isSuccess }
        }
    }
}

object ScheduleLogic {

    const val ALL_DAYS = 0b1111111
    const val WEEKDAYS = 0b0011111
    const val WEEKEND = 0b1100000

    /** bit اليوم: الاثنين 0 … الأحد 6. */
    fun dayBit(calendarDayOfWeek: Int): Int = when (calendarDayOfWeek) {
        Calendar.MONDAY -> 0
        Calendar.TUESDAY -> 1
        Calendar.WEDNESDAY -> 2
        Calendar.THURSDAY -> 3
        Calendar.FRIDAY -> 4
        Calendar.SATURDAY -> 5
        Calendar.SUNDAY -> 6
        else -> 0
    }

    /**
     * أول موعد تنفيذ بعد [afterMs] بصرامة (لا تنفيذ فوري لموعد فات
     * أثناء إنشاء القاعدة). null إن كانت القاعدة معطلة أو غير صالحة.
     */
    fun nextTriggerMs(
        rule: ScheduleRule,
        afterMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        if (!rule.enabled || runCatching { rule.validate() }.isFailure) return null
        for (offset in 0..8) {
            val calendar = Calendar.getInstance(timeZone).apply {
                timeInMillis = afterMs
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, rule.hour)
                set(Calendar.MINUTE, rule.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val bit = dayBit(calendar.get(Calendar.DAY_OF_WEEK))
            if (rule.daysMask and (1 shl bit) == 0) continue
            if (calendar.timeInMillis > afterMs) return calendar.timeInMillis
        }
        return null
    }

    /** أقرب قاعدة وموعدها من قائمة، أو null. */
    fun nextRule(
        rules: List<ScheduleRule>,
        afterMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Pair<ScheduleRule, Long>? = rules
        .mapNotNull { rule -> nextTriggerMs(rule, afterMs, timeZone)?.let { rule to it } }
        .minByOrNull { it.second }
}

// ---------------------------------------------------------------------------
// مخازن الإعدادات والجدولة
// ---------------------------------------------------------------------------

/**
 * إعدادات الحزمة وحالة منع تكرار الإشعارات وأختام الفصل/الاتصال
 * اليدوي (حتى لا تقاتل جدولة متأخرة قراراً يدوياً أحدث منها).
 */
class ExperienceSettingsStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var expiryAlertDays: Int
        get() = ExpiryLogic.sanitizeAlertDays(
            prefs.getInt(KEY_EXPIRY_ALERT_DAYS, 3)
        )
        set(value) {
            prefs.edit()
                .putInt(KEY_EXPIRY_ALERT_DAYS, ExpiryLogic.sanitizeAlertDays(value))
                .apply()
        }

    var dataCap: DataCapConfig
        get() = DataCapConfig(
            enabled = prefs.getBoolean(KEY_CAP_ENABLED, false),
            limitBytes = prefs.getLong(KEY_CAP_LIMIT_BYTES, 0L),
            cycleStartDay = prefs.getInt(KEY_CAP_CYCLE_DAY, 1),
            disconnectAtLimit = prefs.getBoolean(KEY_CAP_DISCONNECT, false)
        ).sanitized()
        set(value) {
            val clean = value.sanitized()
            prefs.edit()
                .putBoolean(KEY_CAP_ENABLED, clean.enabled)
                .putLong(KEY_CAP_LIMIT_BYTES, clean.limitBytes)
                .putInt(KEY_CAP_CYCLE_DAY, clean.cycleStartDay)
                .putBoolean(KEY_CAP_DISCONNECT, clean.disconnectAtLimit)
                .apply()
        }

    /** هل أُرسل إشعار بهذا المفتاح من قبل؟ */
    fun wasNotified(key: String): Boolean =
        key in (prefs.getStringSet(KEY_NOTIFIED, emptySet()) ?: emptySet())

    fun markNotified(key: String) {
        val current = (prefs.getStringSet(KEY_NOTIFIED, emptySet()) ?: emptySet())
            .toMutableSet()
        current += key
        // حد أعلى حتى لا تنمو القائمة بلا نهاية عبر السنوات
        val trimmed = current.toList().takeLast(MAX_NOTIFIED_KEYS).toSet()
        prefs.edit().putStringSet(KEY_NOTIFIED, trimmed).apply()
    }

    var lastManualDisconnectAtMs: Long
        get() = prefs.getLong(KEY_MANUAL_DISCONNECT_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_MANUAL_DISCONNECT_AT, value).apply() }

    var lastManualConnectAtMs: Long
        get() = prefs.getLong(KEY_MANUAL_CONNECT_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_MANUAL_CONNECT_AT, value).apply() }

    companion object {
        private const val PREFS_NAME = "experience_features"
        private const val KEY_EXPIRY_ALERT_DAYS = "expiry_alert_days"
        private const val KEY_CAP_ENABLED = "data_cap_enabled"
        private const val KEY_CAP_LIMIT_BYTES = "data_cap_limit_bytes"
        private const val KEY_CAP_CYCLE_DAY = "data_cap_cycle_day"
        private const val KEY_CAP_DISCONNECT = "data_cap_disconnect"
        private const val KEY_NOTIFIED = "notified_keys"
        private const val KEY_MANUAL_DISCONNECT_AT = "manual_disconnect_at"
        private const val KEY_MANUAL_CONNECT_AT = "manual_connect_at"
        private const val MAX_NOTIFIED_KEYS = 300
    }
}

/** قواعد الجدولة في SharedPreferences: JSON لكل قاعدة في سطر. */
class ScheduleStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun loadAll(): List<ScheduleRule> =
        (prefs.getString(KEY_RULES, "") ?: "")
            .lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { ScheduleRule.parse(it) }
            .toList()

    @Synchronized
    fun saveAll(rules: List<ScheduleRule>) {
        val clean = rules.filter { runCatching { it.validate() }.isSuccess }
            .distinctBy { it.id }
            .take(MAX_RULES)
        prefs.edit()
            .putString(KEY_RULES, clean.joinToString("\n") { it.toJson() })
            .apply()
    }

    @Synchronized
    fun upsert(rule: ScheduleRule): List<ScheduleRule> {
        rule.validate()
        val list = loadAll().toMutableList()
        val index = list.indexOfFirst { it.id == rule.id }
        if (index >= 0) list[index] = rule else list += rule
        saveAll(list)
        return loadAll()
    }

    @Synchronized
    fun delete(id: String): List<ScheduleRule> {
        saveAll(loadAll().filterNot { it.id == id })
        return loadAll()
    }

    /** حذف قواعد اتصال وضع أُزيل كلياً (ترحيل 1.15.0). */
    @Synchronized
    fun deleteForMode(modeName: String) {
        saveAll(loadAll().filterNot {
            it.action == ScheduleAction.CONNECT && it.modeName == modeName
        })
    }

    /** حذف قواعد الاتصال التي تشير لبروفايل محذوف. */
    @Synchronized
    fun deleteForProfile(modeName: String, profileId: String) {
        saveAll(loadAll().filterNot {
            it.action == ScheduleAction.CONNECT &&
                it.modeName == modeName && it.profileId == profileId
        })
    }

    companion object {
        const val MAX_RULES = 50
        private const val PREFS_NAME = "connection_schedule"
        private const val KEY_RULES = "rules_v1"
    }
}
