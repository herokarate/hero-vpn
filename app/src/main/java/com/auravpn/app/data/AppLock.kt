package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * قفل التطبيق برقم PIN — منطق ومخزن فقط، دون أي واجهة.
 *
 * الأمان:
 * - الـ PIN لا يُحفظ أبداً كنص؛ تُحفظ تجزئة PBKDF2 بملح عشوائي
 *   16 بايت لكل PIN، وعدد تكرارات محفوظ مع السجل حتى يمكن
 *   رفعه مستقبلاً دون كسر السجلات القديمة.
 * - التحقق يقارن التجزئات بزمن ثابت (MessageDigest.isEqual)
 *   فلا يتسرب موضع أول اختلاف من توقيت الرد.
 * - محاولات خاطئة متكررة تُبطَّأ بمهلة تصاعدية (PinThrottle)
 *   محفوظة في المخزن فلا يصفّرها إغلاق التطبيق.
 * - هذا قفل واجهة ضد العبث العابر، لا تشفير للبيانات: البروفايلات
 *   محمية أصلاً بتشفيرها الخاص، ومن يملك الجهاز مفتوحاً وصلاحيات
 *   جذر يستطيع تجاوز أي قفل واجهة. لا يُبنى عليه أكثر من ذلك.
 *
 * PBKDF2WithHmacSHA256 متاح من Android 8 ‏(API 26)؛ على الأقدم
 * (minSdk عندنا 24) نرجع لـ PBKDF2WithHmacSHA1 بتكرارات أعلى،
 * واسم الخوارزمية محفوظ في السجل فيتحقق كل سجل بخوارزميته.
 * الترميز سداسي عشري (hex) لأن java.util.Base64 غير متاح قبل
 * API 26 ولا نريد الاعتماد على android.util.Base64 في الاختبارات.
 */

/** سجل PIN محفوظ: كل ما يلزم للتحقق، ولا شيء يكشف الـ PIN نفسه. */
data class PinRecord(
    val algorithm: String,
    val iterations: Int,
    val saltHex: String,
    val hashHex: String
) {
    /** صيغة حفظ مضغوطة: v1|algorithm|iterations|saltHex|hashHex */
    fun encode(): String =
        listOf("v1", algorithm, iterations.toString(), saltHex, hashHex)
            .joinToString("|")

    companion object {
        /** فك صيغة الحفظ بتسامح: أي تلف يُرجع null ولا يرمي. */
        fun decode(text: String?): PinRecord? {
            if (text.isNullOrBlank()) return null
            val parts = text.split('|')
            if (parts.size != 5 || parts[0] != "v1") return null
            val iterations = parts[2].toIntOrNull() ?: return null
            if (iterations <= 0) return null
            if (AppLockCrypto.hexDecode(parts[3]) == null) return null
            if (AppLockCrypto.hexDecode(parts[4]) == null) return null
            if (parts[1].isBlank()) return null
            return PinRecord(parts[1], iterations, parts[3], parts[4])
        }
    }
}

object AppLockCrypto {

    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 8

    /** تكرارات PBKDF2 الافتراضية مع SHA-256 (توازن أمان/سرعة على هاتف). */
    const val DEFAULT_ITERATIONS_SHA256 = 120_000

    /** تكرارات أعلى لخوارزمية SHA-1 الاحتياطية على Android 7 وما دون. */
    const val DEFAULT_ITERATIONS_SHA1 = 210_000

    private const val SALT_BYTES = 16
    private const val KEY_BITS = 256
    private const val ALGORITHM_SHA256 = "PBKDF2WithHmacSHA256"
    private const val ALGORITHM_SHA1 = "PBKDF2WithHmacSHA1"

    /** PIN صالح الشكل: أرقام ASCII فقط، 4 إلى 8 خانات (لوحة أرقام الواجهة). */
    fun isValidPinFormat(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }

    /**
     * تجزئة PIN جديد بملح عشوائي. [salt] و[iterations] و[algorithm]
     * قابلة للحقن للاختبار فقط؛ الإنتاج يستخدم الافتراضيات.
     * يرمي IllegalArgumentException إن كان شكل الـ PIN غير صالح.
     */
    fun hashPin(
        pin: String,
        salt: ByteArray = SecureRandom().generateSeed(SALT_BYTES),
        iterations: Int? = null,
        algorithm: String? = null
    ): PinRecord {
        require(isValidPinFormat(pin)) {
            L10n.t("PIN يجب أن يكون $MIN_PIN_LENGTH إلى $MAX_PIN_LENGTH أرقام")
        }
        val chosenAlgorithm = algorithm ?: preferredAlgorithm()
        val chosenIterations = iterations ?: defaultIterationsFor(chosenAlgorithm)
        require(chosenIterations > 0) { L10n.t("عدد التكرارات يجب أن يكون موجباً") }
        val hash = derive(pin, salt, chosenIterations, chosenAlgorithm)
        return PinRecord(
            algorithm = chosenAlgorithm,
            iterations = chosenIterations,
            saltHex = hexEncode(salt),
            hashHex = hexEncode(hash)
        )
    }

    /**
     * التحقق من PIN مقابل سجل محفوظ بمقارنة زمن ثابت.
     * شكل PIN غير صالح أو سجل تالف = false دون رمي.
     * (حتى مع شكل غير صالح نشتق التجزئة إن أمكن، حتى لا يكون
     * زمن الرد نفسه معلومة عن سبب الرفض.)
     */
    fun verifyPin(pin: String, record: PinRecord?): Boolean {
        if (record == null) return false
        val salt = hexDecode(record.saltHex) ?: return false
        val expected = hexDecode(record.hashHex) ?: return false
        val derived = runCatching {
            derive(pin, salt, record.iterations, record.algorithm)
        }.getOrNull() ?: return false
        val matches = MessageDigest.isEqual(derived, expected)
        return matches && isValidPinFormat(pin)
    }

    /** أقوى خوارزمية PBKDF2 متاحة على هذا الجهاز/البيئة. */
    fun preferredAlgorithm(): String =
        if (runCatching { SecretKeyFactory.getInstance(ALGORITHM_SHA256) }.isSuccess) {
            ALGORITHM_SHA256
        } else {
            ALGORITHM_SHA1
        }

    fun defaultIterationsFor(algorithm: String): Int =
        if (algorithm == ALGORITHM_SHA1) {
            DEFAULT_ITERATIONS_SHA1
        } else {
            DEFAULT_ITERATIONS_SHA256
        }

    private fun derive(
        pin: String,
        salt: ByteArray,
        iterations: Int,
        algorithm: String
    ): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance(algorithm)
                .generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    internal fun hexEncode(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    internal fun hexDecode(text: String): ByteArray? {
        if (text.isEmpty() || text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        var index = 0
        while (index < text.length) {
            val value = text.substring(index, index + 2).toIntOrNull(16)
                ?: return null
            out[index / 2] = value.toByte()
            index += 2
        }
        return out
    }
}

/** مهلة القفل بعد مغادرة التطبيق للخلفية. */
enum class LockTimeout(val label: String, val timeoutMs: Long) {
    IMMEDIATELY(L10n.t("فوراً"), 0L),
    ONE_MINUTE(L10n.t("بعد دقيقة"), 60_000L),
    FIVE_MINUTES(L10n.t("بعد 5 دقائق"), 300_000L),
    FIFTEEN_MINUTES(L10n.t("بعد 15 دقيقة"), 900_000L),

    /** لا قفل عند العودة من الخلفية (يبقى قفل الإقلاع إن فُعّل القفل). */
    NEVER(L10n.t("أبداً عند العودة"), -1L)
}

/**
 * سياسة متى يُقفل التطبيق — منطق نقي بالكامل: المستدعي يمرر
 * حالة التفعيل ووجود PIN ووقت الدخول للخلفية والوقت الحالي،
 * والقرار هنا. لا حالة داخلية ولا ساعة نظام مخفية.
 */
object AppLockLogic {

    /**
     * هل يجب إظهار شاشة القفل عند إقلاع التطبيق (عملية جديدة)؟
     * نعم متى فُعّل القفل ووُضع PIN، مهما كانت مهلة الخلفية.
     */
    fun shouldLockOnLaunch(enabled: Boolean, hasPin: Boolean): Boolean =
        enabled && hasPin

    /**
     * هل يجب القفل عند العودة من الخلفية؟
     * - قفل معطّل أو بلا PIN: لا.
     * - مهلة NEVER: لا.
     * - لم نسجل دخولاً للخلفية أصلاً (backgroundedAtMs <= 0):
     *   لا — هذه ليست عودة من خلفية (قفل الإقلاع قرار منفصل).
     * - ساعة رجعت للخلف (nowMs قبل وقت الخلفية): نقفل احتياطاً،
     *   فالعبث بالساعة لا يجب أن يمدّد مهلة السماح.
     * - غير ذلك: نقفل إن بلغت مدة الخلفية المهلة أو تجاوزتها.
     */
    fun shouldLockOnReturn(
        enabled: Boolean,
        hasPin: Boolean,
        backgroundedAtMs: Long,
        nowMs: Long,
        timeout: LockTimeout
    ): Boolean {
        if (!enabled || !hasPin) return false
        if (timeout == LockTimeout.NEVER) return false
        if (backgroundedAtMs <= 0L) return false
        if (nowMs < backgroundedAtMs) return true
        return nowMs - backgroundedAtMs >= timeout.timeoutMs
    }

    /**
     * كم تبقّى من مهلة السماح قبل القفل (للعرض أو جدولة مؤقّت)،
     * أو null إن كان القفل غير وارد أصلاً (معطّل/NEVER/لا خلفية).
     * صفر يعني: اقفل الآن.
     */
    fun remainingGraceMs(
        enabled: Boolean,
        hasPin: Boolean,
        backgroundedAtMs: Long,
        nowMs: Long,
        timeout: LockTimeout
    ): Long? {
        if (!enabled || !hasPin) return null
        if (timeout == LockTimeout.NEVER) return null
        if (backgroundedAtMs <= 0L) return null
        if (nowMs < backgroundedAtMs) return 0L
        return (timeout.timeoutMs - (nowMs - backgroundedAtMs)).coerceAtLeast(0L)
    }
}

/** حالة تباطؤ المحاولات الخاطئة (تُحفظ كما هي في المخزن). */
data class PinAttemptState(
    val failedCount: Int = 0,
    val lockedUntilMs: Long = 0L
)

/**
 * تباطؤ تصاعدي بعد محاولات PIN خاطئة — منطق نقي:
 * أول [FREE_ATTEMPTS] محاولات بلا انتظار، ثم انتظار يتضاعف
 * من [BASE_LOCK_MS] حتى سقف [MAX_LOCK_MS]. نجاح واحد يصفّر كل شيء.
 */
object PinThrottle {

    const val FREE_ATTEMPTS = 5
    const val BASE_LOCK_MS = 30_000L
    const val MAX_LOCK_MS = 15 * 60_000L

    /** مدة الانتظار بعد عدد معين من الإخفاقات المتتالية. */
    fun lockDurationMs(failedCount: Int): Long {
        if (failedCount <= FREE_ATTEMPTS) return 0L
        val doublings = failedCount - FREE_ATTEMPTS - 1
        // إزاحة مقيدة حتى لا يفيض الحساب مع أعداد ضخمة
        val shifted = BASE_LOCK_MS shl doublings.coerceAtMost(10)
        return shifted.coerceAtMost(MAX_LOCK_MS)
    }

    /** تسجيل محاولة خاطئة وإرجاع الحالة الجديدة. */
    fun registerFailure(state: PinAttemptState, nowMs: Long): PinAttemptState {
        val failures = state.failedCount + 1
        val duration = lockDurationMs(failures)
        return PinAttemptState(
            failedCount = failures,
            lockedUntilMs = if (duration > 0L) nowMs + duration else 0L
        )
    }

    /** نجاح التحقق يصفّر العداد والانتظار. */
    fun registerSuccess(): PinAttemptState = PinAttemptState()

    /** كم تبقّى من الانتظار الإجباري، أو صفر إن كان الإدخال مسموحاً. */
    fun remainingLockMs(state: PinAttemptState, nowMs: Long): Long =
        (state.lockedUntilMs - nowMs).coerceAtLeast(0L)

    fun isThrottled(state: PinAttemptState, nowMs: Long): Boolean =
        remainingLockMs(state, nowMs) > 0L
}

/**
 * مخزن قفل التطبيق في SharedPreferences خاصة: تفعيل القفل،
 * سجل تجزئة الـ PIN، مهلة الخلفية، وحالة تباطؤ المحاولات.
 * لا يُحفظ الـ PIN نفسه في أي صورة.
 */
class AppLockStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** هل قفل التطبيق مفعّل؟ (بلا PIN مضبوط لا يقفل شيئاً فعلياً). */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    var lockTimeout: LockTimeout
        get() = runCatching {
            LockTimeout.valueOf(prefs.getString(KEY_TIMEOUT, LockTimeout.IMMEDIATELY.name)!!)
        }.getOrDefault(LockTimeout.IMMEDIATELY)
        set(value) {
            prefs.edit().putString(KEY_TIMEOUT, value.name).apply()
        }

    val hasPin: Boolean get() = pinRecord() != null

    /** سجل الـ PIN المحفوظ أو null إن لم يُضبط/تلف. */
    fun pinRecord(): PinRecord? = PinRecord.decode(prefs.getString(KEY_PIN_RECORD, null))

    /**
     * ضبط PIN جديد (أو تغييره): يجزّئه بملح جديد، يفعّل القفل،
     * ويصفّر تباطؤ المحاولات. يرمي إن كان شكل الـ PIN غير صالح.
     * التحقق من الـ PIN القديم قبل التغيير مسؤولية الواجهة.
     */
    fun setPin(pin: String) {
        val record = AppLockCrypto.hashPin(pin)
        prefs.edit()
            .putString(KEY_PIN_RECORD, record.encode())
            .putBoolean(KEY_ENABLED, true)
            .putInt(KEY_FAILED_COUNT, 0)
            .putLong(KEY_LOCKED_UNTIL, 0L)
            .apply()
    }

    /**
     * محاولة فتح بالـ PIN مع احترام التباطؤ وتحديثه:
     * أثناء الانتظار الإجباري تُرفض المحاولة فوراً دون تحقق
     * (ولا تُحتسب إخفاقاً جديداً)، والنجاح يصفّر العداد.
     */
    @Synchronized
    fun attemptUnlock(pin: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val state = attemptState()
        if (PinThrottle.isThrottled(state, nowMs)) return false
        val ok = AppLockCrypto.verifyPin(pin, pinRecord())
        val newState = if (ok) {
            PinThrottle.registerSuccess()
        } else {
            PinThrottle.registerFailure(state, nowMs)
        }
        saveAttemptState(newState)
        return ok
    }

    fun attemptState(): PinAttemptState = PinAttemptState(
        failedCount = prefs.getInt(KEY_FAILED_COUNT, 0),
        lockedUntilMs = prefs.getLong(KEY_LOCKED_UNTIL, 0L)
    )

    /** إزالة الـ PIN وتعطيل القفل وتصفير التباطؤ (بعد تحقق الواجهة). */
    fun clearPin() {
        prefs.edit()
            .remove(KEY_PIN_RECORD)
            .putBoolean(KEY_ENABLED, false)
            .putInt(KEY_FAILED_COUNT, 0)
            .putLong(KEY_LOCKED_UNTIL, 0L)
            .apply()
    }

    private fun saveAttemptState(state: PinAttemptState) {
        prefs.edit()
            .putInt(KEY_FAILED_COUNT, state.failedCount)
            .putLong(KEY_LOCKED_UNTIL, state.lockedUntilMs)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "app_lock"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_TIMEOUT = "lock_timeout"
        private const val KEY_PIN_RECORD = "pin_record_v1"
        private const val KEY_FAILED_COUNT = "failed_count"
        private const val KEY_LOCKED_UNTIL = "locked_until_ms"
    }
}
