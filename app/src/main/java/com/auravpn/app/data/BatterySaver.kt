package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/**
 * منطق توفير البطارية — قرارات نقية قابلة للاختبار، دون أي اعتماد
 * على Android: المستدعي يغذّيه بحالة الشاشة والشحن والنفق، وهو
 * يقرر ما يُخفَّض وإلى كم. التنفيذ (مؤقّتات، إعادة ضبط keepalive
 * في النواة/البروتوكول) مسؤولية الـ ViewModel/الخدمة.
 *
 * المبدأ: ما لا يراه المستخدم ولا يحمي النفق يُخفَّض بقوة عند
 * إطفاء الشاشة (عداد سرعة الواجهة، قياسات زمن دورية، فحص IP،
 * تحديث اشتراكات)، وما يحمي النفق من موت NAT/الخادم يُخفَّض
 * بحذر أو لا يُمسّ أصلاً:
 *   حول 30 ثانية خمول، فإطالة persistent-keepalive فوق 25 ثانية
 *   توفّر بطارية تافهة مقابل نفق ميت عند عودة المستخدم —
 *   القرار: لا إطالة.
 * - TLS/SSH ‏(TCP): خرائط NAT للـ TCP تعيش دقائق عادة، فإطالة
 *   ServerAlive من 15 إلى 30 ثانية آمنة غالباً.
 * - Xray ‏(TCP/QUIC مختلط: VMess/VLESS/Trojan/SS/Hysteria2/TUIC):
 *   وضع مختلط لا نعرف بروتوكوله هنا، فنختار وسطاً محافظاً 30 ثانية.
 * - OpenVPN: ping يُطال من 10 إلى 30 مع ping-restart متناسب
 *   (يجب أن يبقى أكبر من ping بفارق واضح حتى لا يعيد الاتصال
 *   عبثاً عند تأخر رد واحد).
 *
 * الوضع يُمرَّر كـ [SmartKind] الموجود أصلاً لأنه يقابل أوضاع
 * التطبيق الأربعة، بدل اختراع enum رابع لنفس الشيء.
 */

/** إعدادات توفير البطارية كما يضبطها المستخدم. */
data class BatterySaverConfig(
    /** المفتاح الرئيسي؛ إيقافه يعني قرارات «طبيعية» دائماً. */
    val enabled: Boolean = true,
    /** التخفيض عند إطفاء الشاشة فقط (وضع البطارية المنخفضة يعمل دائماً). */
    val reduceWhenScreenOff: Boolean = true,
    /** نسبة بطارية عندها يبدأ تخفيض معتدل حتى والشاشة مضيئة. */
    val lowBatteryThresholdPercent: Int = 20
)

/** مستوى التخفيض الذي أنتج القرارات (للعرض/السجل). */
enum class BatteryReductionLevel(val label: String) {
    /** تشغيل طبيعي بلا تخفيض. */
    NONE(L10n.t("طبيعي")),
    /** تخفيض معتدل: بطارية منخفضة والشاشة مضيئة. */
    MODERATE(L10n.t("معتدل")),
    /** تخفيض قوي: شاشة مطفأة (أو بطارية منخفضة جداً). */
    STRONG(L10n.t("قوي"))
}

/**
 * قرارات التخفيض لحظة معينة. فترات الفحوصات الدورية بالمللي
 * ثانية، وnull تعني «أوقف هذا الفحص الدوري مؤقتاً» (يبقى
 * التشغيل اليدوي من الواجهة متاحاً دائماً). قيم keepalive
 * بالثواني كما تُضبط في البروتوكولات، وnull تعني «لا تلمس
 * ضبط البروفايل/النواة الحالي» (غير متصل، أو وضع لا يدعمه).
 */
data class BatteryDecisions(
    val level: BatteryReductionLevel,
    /** فترة تحديث عداد السرعة في الواجهة. */
    val speedCounterIntervalMs: Long,
    /** فترة قياس زمن البروفايل الحالي دورياً، أو null للإيقاف المؤقت. */
    val latencyProbeIntervalMs: Long?,
    /** فترة فحص IP/التسريب الدوري، أو null للإيقاف المؤقت. */
    val ipCheckIntervalMs: Long?,
    /** هل يجوز تحديث الاشتراكات تلقائياً الآن؟ */
    val subscriptionAutoUpdateAllowed: Boolean,
    /** keepalive المقترح للوضع الحالي بالثواني، أو null = لا تغيير. */
    val keepAliveIntervalSec: Int?,
    /** مهلة إعادة الاتصال عند صمت الخادم (OpenVPN ping-restart)، أو null. */
    val keepAliveRestartSec: Int?,
    /** مضاعف مهلات إعادة الاتصال التلقائية (1.0 = كما هي). */
    val reconnectBackoffMultiplier: Double,
    /** سبب بشري قصير للقرار، للسجل/الواجهة. */
    val reason: String
) {
    val isReduced: Boolean get() = level != BatteryReductionLevel.NONE
}

object BatterySaverLogic {

    // فترات التشغيل الطبيعي (شاشة مضيئة وبطارية مريحة)
    const val NORMAL_SPEED_COUNTER_MS = 1_000L
    const val NORMAL_LATENCY_PROBE_MS = 30_000L
    const val NORMAL_IP_CHECK_MS = 60_000L

    // تخفيض معتدل (بطارية منخفضة، شاشة مضيئة)
    const val MODERATE_SPEED_COUNTER_MS = 2_000L
    const val MODERATE_LATENCY_PROBE_MS = 120_000L
    const val MODERATE_IP_CHECK_MS = 300_000L

    // تخفيض قوي (شاشة مطفأة): الواجهة غير مرئية أصلاً،
    // فعداد السرعة شبه متوقف والفحوصات الدورية متوقفة.
    const val STRONG_SPEED_COUNTER_MS = 10_000L

    /** نسبة بطارية حرجة: تخفيض قوي حتى والشاشة مضيئة. */
    const val CRITICAL_BATTERY_PERCENT = 10

    /**
     * حساب قرارات التخفيض من الحالة الحالية.
     *
     * [batteryLevelPercent] ‏0..100 أو null إن تعذرت قراءته
     * (يُعامَل كأنه مريح). الشحن يلغي التخفيض كلياً: لا معنى
     * لتوفير بطارية تُشحن، والنفق الأسرع استجابة أولى.
     * عدم الاتصال يلغي keepalive وحده (لا نفق يحميه) لكن
     * تخفيض الفحوصات يبقى منطقياً.
     */
    fun decide(
        mode: SmartKind,
        screenOn: Boolean,
        connected: Boolean,
        batteryLevelPercent: Int? = null,
        isCharging: Boolean = false,
        config: BatterySaverConfig = BatterySaverConfig()
    ): BatteryDecisions {
        val level = reductionLevel(screenOn, batteryLevelPercent, isCharging, config)
        val reason = reasonFor(level, screenOn, batteryLevelPercent, isCharging, config)
        return when (level) {
            BatteryReductionLevel.NONE -> BatteryDecisions(
                level = level,
                speedCounterIntervalMs = NORMAL_SPEED_COUNTER_MS,
                latencyProbeIntervalMs = NORMAL_LATENCY_PROBE_MS,
                ipCheckIntervalMs = NORMAL_IP_CHECK_MS,
                subscriptionAutoUpdateAllowed = true,
                keepAliveIntervalSec = if (connected) normalKeepAliveSec(mode) else null,
                keepAliveRestartSec = if (connected) normalRestartSec(mode) else null,
                reconnectBackoffMultiplier = 1.0,
                reason = reason
            )
            BatteryReductionLevel.MODERATE -> BatteryDecisions(
                level = level,
                speedCounterIntervalMs = MODERATE_SPEED_COUNTER_MS,
                latencyProbeIntervalMs = MODERATE_LATENCY_PROBE_MS,
                ipCheckIntervalMs = MODERATE_IP_CHECK_MS,
                // تحديث الاشتراكات خفيف ومفيد؛ يبقى مسموحاً في المعتدل
                subscriptionAutoUpdateAllowed = true,
                keepAliveIntervalSec = if (connected) reducedKeepAliveSec(mode) else null,
                keepAliveRestartSec = if (connected) reducedRestartSec(mode) else null,
                reconnectBackoffMultiplier = 1.5,
                reason = reason
            )
            BatteryReductionLevel.STRONG -> BatteryDecisions(
                level = level,
                speedCounterIntervalMs = STRONG_SPEED_COUNTER_MS,
                latencyProbeIntervalMs = null,
                ipCheckIntervalMs = null,
                subscriptionAutoUpdateAllowed = false,
                keepAliveIntervalSec = if (connected) reducedKeepAliveSec(mode) else null,
                keepAliveRestartSec = if (connected) reducedRestartSec(mode) else null,
                reconnectBackoffMultiplier = 2.0,
                reason = reason
            )
        }
    }

    /** مستوى التخفيض وحده، لمن يحتاج القرار دون كل التفاصيل. */
    fun reductionLevel(
        screenOn: Boolean,
        batteryLevelPercent: Int? = null,
        isCharging: Boolean = false,
        config: BatterySaverConfig = BatterySaverConfig()
    ): BatteryReductionLevel {
        if (!config.enabled || isCharging) return BatteryReductionLevel.NONE
        val level = batteryLevelPercent?.coerceIn(0, 100)
        if (level != null && level <= CRITICAL_BATTERY_PERCENT) {
            return BatteryReductionLevel.STRONG
        }
        if (!screenOn && config.reduceWhenScreenOff) {
            return BatteryReductionLevel.STRONG
        }
        if (level != null && level <= config.lowBatteryThresholdPercent) {
            return BatteryReductionLevel.MODERATE
        }
        return BatteryReductionLevel.NONE
    }

    /**
     * هل حان موعد فحص دوري؟ فترة null (موقوف مؤقتاً) = لا،
     * إلا بطلب صريح [force] (زر يدوي في الواجهة يتجاوز التوفير).
     * أول تشغيل (lastRunMs <= 0) يحين فوراً، وساعة رجعت للخلف
     * تُعامَل كأن الموعد حان حتى لا يتجمد فحص للأبد.
     */
    fun shouldRunPeriodicCheck(
        lastRunMs: Long,
        intervalMs: Long?,
        nowMs: Long,
        force: Boolean = false
    ): Boolean {
        if (force) return true
        if (intervalMs == null) return false
        if (lastRunMs <= 0L) return true
        if (nowMs < lastRunMs) return true
        return nowMs - lastRunMs >= intervalMs
    }

    /**
     * تطبيق مضاعف التخفيض على مهلة إعادة اتصال أساسية
     * (من ReconnectPolicy مثلاً) مع سقف حتى لا تطول العودة
     * للاتصال عبثاً بعد عودة الشاشة/الشبكة.
     */
    fun adjustedReconnectDelayMs(
        baseDelayMs: Long,
        decisions: BatteryDecisions,
        capMs: Long = 120_000L
    ): Long {
        if (baseDelayMs <= 0L) return baseDelayMs
        val scaled = (baseDelayMs * decisions.reconnectBackoffMultiplier).toLong()
        return scaled.coerceAtMost(capMs.coerceAtLeast(baseDelayMs))
    }

    // ---- keepalive لكل وضع: طبيعي مقابل مخفَّض ----

    /** keepalive الطبيعي بالثواني لكل وضع. */
    fun normalKeepAliveSec(mode: SmartKind): Int = when (mode) {
        SmartKind.SSH_TLS -> 15
        SmartKind.XRAY -> 30
        SmartKind.OPENVPN -> 10
    }

    /**
     * keepalive المخفَّض بالثواني لكل وضع.
     */
    fun reducedKeepAliveSec(mode: SmartKind): Int = when (mode) {
        SmartKind.SSH_TLS -> 30
        SmartKind.XRAY -> 45
        SmartKind.OPENVPN -> 30
    }

    /** مهلة اعتبار الخادم صامتاً (OpenVPN ping-restart) طبيعياً، أو null لغيره. */
    fun normalRestartSec(mode: SmartKind): Int? = when (mode) {
        SmartKind.OPENVPN -> 60
        else -> null
    }

    /** مهلة الصمت المخفَّضة: تبقى أضعاف ping حتى لا يعاد الاتصال عبثاً. */
    fun reducedRestartSec(mode: SmartKind): Int? = when (mode) {
        SmartKind.OPENVPN -> 120
        else -> null
    }

    private fun reasonFor(
        level: BatteryReductionLevel,
        screenOn: Boolean,
        batteryLevelPercent: Int?,
        isCharging: Boolean,
        config: BatterySaverConfig
    ): String = when {
        !config.enabled -> L10n.t("توفير البطارية معطّل من الإعدادات")
        isCharging -> L10n.t("الجهاز يشحن: تشغيل طبيعي بلا تخفيض")
        level == BatteryReductionLevel.STRONG &&
            batteryLevelPercent != null &&
            batteryLevelPercent <= CRITICAL_BATTERY_PERCENT ->
            L10n.t("بطارية حرجة ($batteryLevelPercent٪): تخفيض قوي")
        level == BatteryReductionLevel.STRONG && !screenOn ->
            L10n.t("الشاشة مطفأة: إيقاف الفحوصات الدورية وإبطاء العدادات")
        level == BatteryReductionLevel.MODERATE ->
            L10n.t("بطارية منخفضة (${batteryLevelPercent}٪): تخفيض معتدل")
        else -> L10n.t("شاشة مضيئة وبطارية مريحة: تشغيل طبيعي")
    }
}
