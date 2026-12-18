package com.auravpn.app.data

import android.content.Context
import com.auravpn.app.ui.L10n

/**
 * حزمة الاستقرار (1.14.0): منطق نقي قابل للاختبار + مخازن صغيرة.
 *
 * - [DesiredConnection]: الاتصال الذي يريده المستخدم فعلاً (وضع + معرّف
 *   بروفايل فقط، لا أسرار) محفوظ على القرص، حتى تستطيع خدمة الـVPN
 *   استعادته بعد قتل العملية أو سقوط النفق دون الاعتماد على الواجهة.
 * - [CrashGuardCore]: تنسيق سجل انهيار منقّى وقرار منع حلقة إعادة التشغيل.
 * - [SelfCheckCore]: تقييم فحص ذاتي سريع عند الفتح.
 * - [ServiceReconnectCore]: قرار إعادة محاولة الخدمة بحد وفواصل متزايدة.
 */

/** أوضاع خدمة Hero نفسها (نفس قيم HeroVpnService الداخلية). */
object DesiredMode {
    const val SSH = "ssh"
    const val XRAY = "xray"
    const val OPENVPN = "openvpn"
    const val DNS = "dns_only"

    /** أوضاع تديرها خدمة Hero مباشرة. */
    val SERVICE_MODES = setOf(SSH, XRAY, OPENVPN, DNS)
}

data class DesiredConnection(
    val mode: String,
    val profileId: String,
    /** وقت طلب الاتصال؛ يقارَن بعلامة الفصل الخارجي لاحترام قرار المستخدم. */
    val updatedAtMs: Long,
    /** هل نجح هذا الاتصال فعلاً مرة على الأقل؟ إعادة المحاولة للسقوط فقط. */
    val everConnected: Boolean = false,
    /** محاولات إعادة اتصال متتالية منذ آخر نجاح. */
    val attempts: Int = 0
)

/**
 * حفظ الاتصال المطلوب في SharedPreferences عادية: الوضع والمعرّف
 * ليست أسراراً (بيانات البروفايل تبقى مشفرة في مخازنها).
 * الفصل اليدوي/الخارجي يمسحه، فلا تُبعث إعادة اتصال ضد قرار المستخدم.
 */
class DesiredConnectionStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * تسجيل طلب اتصال. نفس الوضع والبروفايل يحتفظ بـ everConnected
     * والمحاولات (إعادة تشغيل لإعدادات/شبكة)، وبروفايل مختلف يبدأ نظيفاً.
     */
    fun save(mode: String, profileId: String, nowMs: Long = System.currentTimeMillis()) {
        val current = load()
        val same = current != null && current.mode == mode &&
            current.profileId == profileId
        prefs.edit()
            .putString(KEY_MODE, mode)
            .putString(KEY_PROFILE_ID, profileId)
            .putLong(KEY_UPDATED_AT, nowMs)
            .putBoolean(KEY_EVER_CONNECTED, same && current!!.everConnected)
            .putInt(KEY_ATTEMPTS, if (same) current!!.attempts else 0)
            .apply()
    }

    fun load(): DesiredConnection? {
        val mode = prefs.getString(KEY_MODE, null)?.takeIf { it.isNotBlank() }
            ?: return null
        val profileId = prefs.getString(KEY_PROFILE_ID, null) ?: ""
        if (mode != DesiredMode.DNS && profileId.isBlank()) return null
        return DesiredConnection(
            mode = mode,
            profileId = profileId,
            updatedAtMs = prefs.getLong(KEY_UPDATED_AT, 0L),
            everConnected = prefs.getBoolean(KEY_EVER_CONNECTED, false),
            attempts = prefs.getInt(KEY_ATTEMPTS, 0)
        )
    }

    /** نجاح اتصال فعلي: تصفير المحاولات وتثبيت أن السقوط يستحق إعادة. */
    fun markConnected() {
        if (load() == null) return
        prefs.edit()
            .putBoolean(KEY_EVER_CONNECTED, true)
            .putInt(KEY_ATTEMPTS, 0)
            .putString(KEY_STATUS, null)
            .apply()
    }

    /** زيادة عدّاد المحاولات وإرجاع القيمة الجديدة. */
    fun nextAttempt(): Int {
        val next = (load()?.attempts ?: 0) + 1
        prefs.edit().putInt(KEY_ATTEMPTS, next).apply()
        return next
    }

    fun clear() {
        prefs.edit()
            .remove(KEY_MODE)
            .remove(KEY_PROFILE_ID)
            .remove(KEY_UPDATED_AT)
            .remove(KEY_EVER_CONNECTED)
            .remove(KEY_ATTEMPTS)
            .remove(KEY_STATUS)
            .remove(KEY_SMART_ACTIVE)
            .apply()
    }

    /** حالة إعادة اتصال الخدمة لتعرضها الواجهة (نص عربي جاهز أو null). */
    var status: String?
        get() = prefs.getString(KEY_STATUS, null)
        set(value) {
            prefs.edit().putString(KEY_STATUS, value).apply()
        }

    /**
     * جلسة اتصال ذكي نشطة: الخدمة تتنحى عن إعادة الاتصال بنفس
     * البروفايل حتى لا تنافس failover الواجهة على نفس النفق.
     */
    var smartSessionActive: Boolean
        get() = prefs.getBoolean(KEY_SMART_ACTIVE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SMART_ACTIVE, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "hero_desired_connection"
        private const val KEY_MODE = "mode"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val KEY_UPDATED_AT = "updated_at"
        private const val KEY_EVER_CONNECTED = "ever_connected"
        private const val KEY_ATTEMPTS = "attempts"
        private const val KEY_STATUS = "status"
        private const val KEY_SMART_ACTIVE = "smart_active"
    }
}

/** قرار إعادة محاولة خدمة الـVPN بعد سقوط/فشل اتصال كان ناجحاً. */
object ServiceReconnectCore {

    /**
     * مهلة قبل المحاولة التالية، أو null عند عدم إعادة المحاولة:
     * لا إعادة إن عطّل المستخدم الإعداد، أو لم ينجح الاتصال أصلاً
     * (فشل أول = رسالة واضحة لا دوران)، أو جلسة ذكية تملك الفشل،
     * أو فصل خارجي أحدث من طلب الاتصال، أو استُنفد حد المحاولات.
     */
    fun retryDelayMs(
        desired: DesiredConnection?,
        autoReconnect: Boolean,
        smartSessionActive: Boolean,
        externalStopAtMs: Long
    ): Long? {
        if (desired == null || !autoReconnect || smartSessionActive) return null
        if (!desired.everConnected) return null
        if (externalStopAtMs > desired.updatedAtMs) return null
        return ReconnectPolicy.delayForAttempt(desired.attempts + 1)
    }

    /** هل تستحق استعادة الاتصال عند إعادة تشغيل العملية/فتح التطبيق؟ */
    fun shouldRestore(
        desired: DesiredConnection?,
        autoReconnect: Boolean,
        externalStopAtMs: Long
    ): Boolean {
        if (desired == null || !autoReconnect) return false
        if (!desired.everConnected) return false
        if (externalStopAtMs > desired.updatedAtMs) return false
        return desired.attempts < ReconnectPolicy.MAX_ATTEMPTS
    }
}

/** حماية من الانهيار: سجل منقّى + منع حلقة إعادة تشغيل لا نهائية. */
object CrashGuardCore {
    const val MAX_RESTARTS_IN_WINDOW = 3
    const val WINDOW_MS = 10 * 60_000L

    /**
     * سطر سجل انهيار: نوع الاستثناء ورسالته المنقّاة وأعلى إطارات
     * (كلاس/دالة فقط دون وسائط) — مفيد للتشخيص دون أي أسرار.
     */
    fun formatCrash(threadName: String, error: Throwable): String {
        val frames = error.stackTrace.take(5).joinToString(" ← ") { frame ->
            val cls = frame.className.substringAfterLast('.')
            "$cls.${frame.methodName}:${frame.lineNumber}"
        }
        val message = LogSanitizer.sanitizeLine(error.message ?: "").trim()
        val head = error.javaClass.simpleName +
            if (message.isNotEmpty()) ": $message" else ""
        return "انهيار غير متوقع ($threadName) — $head" +
            if (frames.isNotEmpty()) " @ $frames" else ""
    }

    /** أوقات انهيار داخل النافذة بعد إضافة الانهيار الحالي. */
    fun pruneWindow(timesMs: List<Long>, nowMs: Long): List<Long> =
        (timesMs + nowMs).filter { nowMs - it in 0..WINDOW_MS }.sorted()

    /** إعادة تشغيل آمنة مسموحة ما لم تتكرر الانهيارات بسرعة (حلقة). */
    fun shouldRestart(timesMs: List<Long>, nowMs: Long): Boolean =
        pruneWindow(timesMs, nowMs).size <= MAX_RESTARTS_IN_WINDOW
}

/** سجل أوقات الانهيار وتنبيه معلّق لعرضه عند الفتح التالي. */
class CrashRecordStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun recordAndShouldRestart(nowMs: Long = System.currentTimeMillis()): Boolean {
        val previous = prefs.getString(KEY_TIMES, null)
            ?.split(',')?.mapNotNull { it.toLongOrNull() } ?: emptyList()
        val window = CrashGuardCore.pruneWindow(previous, nowMs)
        prefs.edit()
            .putString(KEY_TIMES, window.joinToString(","))
            .putBoolean(KEY_NOTICE_PENDING, true)
            .commit()
        return window.size <= CrashGuardCore.MAX_RESTARTS_IN_WINDOW
    }

    /** true مرة واحدة بعد انهيار، ثم تُستهلك حتى لا يتكرر التنبيه. */
    fun consumeNotice(): Boolean {
        val pending = prefs.getBoolean(KEY_NOTICE_PENDING, false)
        if (pending) prefs.edit().putBoolean(KEY_NOTICE_PENDING, false).apply()
        return pending
    }

    companion object {
        private const val PREFS_NAME = "hero_crash_guard"
        private const val KEY_TIMES = "crash_times"
        private const val KEY_NOTICE_PENDING = "notice_pending"
    }
}

/** نتيجة فحص مخزن بروفايلات واحد عند الفتح. */
data class StoreCheck(
    val label: String,
    /** توجد بيانات مشفرة محفوظة على القرص أصلاً. */
    val hasStoredData: Boolean,
    /** عدد البروفايلات التي فُكّت بنجاح (null = الاستدعاء نفسه رمى). */
    val loadedCount: Int?
)

/** فحص ذاتي سريع: بروفايلات قابلة للفك + مكتبات أصلية موجودة وسليمة. */
object SelfCheckCore {

    /** المكتبات الأصلية التي يبنيها المشروع نفسه لكل معمارية. */
    val REQUIRED_NATIVE_LIBS = listOf(
        "libheroopenvpn.so", "libherotuic.so"
    )

    /**
     * مشاكل الفحص كرسائل عربية جاهزة للعرض/السجل. مخزن فيه بيانات
     * لكن لا يفك أي بروفايل = مشكلة حقيقية (مفتاح/بيانات تالفة)،
     * ومخزن فارغ أصلاً ليس مشكلة.
     */
    fun issues(
        stores: List<StoreCheck>,
        nativeLibsPresent: Set<String>?,
        keyStoreAvailable: Boolean
    ): List<String> {
        val issues = mutableListOf<String>()
        for (store in stores) {
            if (store.hasStoredData && (store.loadedCount == null || store.loadedCount == 0)) {
                issues += L10n.t(
                    "تعذّر فك بروفايلات ${store.label} المحفوظة — قد تكون البيانات أو مفتاح التشفير تالفاً. استعد من نسخة احتياطية مشفرة أو أعد استيراد البروفايلات."
                )
            }
        }
        if (nativeLibsPresent != null) {
            val missing = REQUIRED_NATIVE_LIBS.filter { it !in nativeLibsPresent }
            if (missing.isNotEmpty()) {
                issues += L10n.t(
                    "مكتبات محرك ناقصة على الجهاز (${missing.joinToString("، ")}) — أعد تثبيت التطبيق من النسخة الرسمية."
                )
            }
        }
        if (!keyStoreAvailable) {
            issues += L10n.t(
                "مخزن مفاتيح أندرويد غير متاح — البروفايلات المشفرة لن تُفك حتى يعود. أعد تشغيل الجهاز وحاول تاني."
            )
        }
        return issues
    }

    /** تحقق ELF بسيط: أول 4 بايتات هي توقيع ELF المعروف. */
    fun isElfHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x7F.toByte() &&
            bytes[1] == 'E'.code.toByte() && bytes[2] == 'L'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
}
