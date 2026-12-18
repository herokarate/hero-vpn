package com.auravpn.app.vpn

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.data.FeedbackSettings
import com.auravpn.app.data.VibrationStrength
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * نظام التفاعل الملموس الموحد: صوت قصير مولّد و/أو اهتزاز مميز
 * لكل حدث مهم، بلا ملفات صوت ولا تراخيص. كل حدث يمر من هنا
 * حتى تطبق الإعدادات وقوة الاهتزاز واحترام وضع الهاتف في مكان
 * واحد، ولا يتكرر منطقها في الشاشات.
 *
 * قواعد عدم الإزعاج:
 * - الأصوات لا تخرج في الصامت/الاهتزاز (في مشغّل النغمات).
 * - الاهتزاز يبقى في وضع الاهتزاز، ولا يحدث إن أوقفه المستخدم
 *   من إعدادات التطبيق.
 * - النبضات والنجاح والفشل اهتزاز فقط بلا صوت.
 * - الأحداث نفسها لا تتكرر: انتقالات حقيقية فقط (انظر المراقبات
 *   في VpnViewModel ومتعقّبات هذا الملف).
 */
object Feedback {

    // خيط واحد: الأصوات قصيرة متتابعة، فلا تتداخل نغمتان
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hero-feedback").apply { isDaemon = true }
    }

    /**
     * إصدار تغذية راجعة لحدث، بقراءة الإعدادات الحالية فوراً.
     * آمن من أي خيط؛ الصوت يُشغَّل في الخلفية والاهتزاز فوري.
     */
    fun emit(context: Context, event: FeedbackEvent) {
        val app = context.applicationContext
        val settings = runCatching { AppSettings(app).feedback }
            .getOrDefault(FeedbackSettings())
        emit(app, event, settings)
    }

    /** إصدار بإعدادات معطاة (معاينة الإعدادات والاختبارات). */
    fun emit(context: Context, event: FeedbackEvent, settings: FeedbackSettings) {
        val app = context.applicationContext
        if (settings.allowsVibration(event)) {
            vibrate(app, event, settings.vibrationStrength)
        }
        if (settings.allowsSound(event)) {
            executor.execute {
                runCatching { playSound(app, event) }
            }
        }
    }

    /** معاينة قوة الاهتزاز من الإعدادات: نبضة نجاح بالقوة المختارة. */
    fun previewVibration(context: Context, strength: VibrationStrength) {
        vibrate(context.applicationContext, FeedbackEvent.CONNECTED, strength)
    }

    private fun playSound(context: Context, event: FeedbackEvent) {
        when (event) {
            FeedbackEvent.CONNECTED ->
                ConnectionSoundPlayer.play(context, ConnectionSound.CONNECTED)
            FeedbackEvent.DISCONNECTED ->
                ConnectionSoundPlayer.play(context, ConnectionSound.DISCONNECTED)
            FeedbackEvent.DELETED ->
                ConnectionSoundPlayer.playSamples(context, renderDeleteWhoosh())
            FeedbackEvent.RESTORED -> ConnectionSoundPlayer.playTones(
                context,
                listOf(ConnectionTone(587.33, 90), ConnectionTone(783.99, 120)),
                amplitude = 0.11
            )
            FeedbackEvent.SHARE_ON -> ConnectionSoundPlayer.playTones(
                context,
                listOf(ConnectionTone(523.25, 80), ConnectionTone(659.25, 80),
                    ConnectionTone(783.99, 110)),
                amplitude = 0.12
            )
            FeedbackEvent.SHARE_OFF -> ConnectionSoundPlayer.playTones(
                context,
                listOf(ConnectionTone(659.25, 90), ConnectionTone(440.0, 130)),
                amplitude = 0.12
            )
            FeedbackEvent.TAP, FeedbackEvent.SUCCESS,
            FeedbackEvent.FAILURE -> Unit
        }
    }

    private fun vibrate(
        context: Context,
        event: FeedbackEvent,
        strength: VibrationStrength
    ) {
        val vibrator = vibrator(context) ?: return
        if (!vibrator.hasVibrator()) return
        val pattern = vibrationPattern(event, strength)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amplitudes = if (vibrator.hasAmplitudeControl()) {
                    pattern.amplitudes
                } else {
                    // جهاز بلا تحكم في الشدة: نفس الإيقاع بقوة افتراضية
                    IntArray(pattern.amplitudes.size) { index ->
                        if (pattern.amplitudes[index] == 0) 0
                        else VibrationEffect.DEFAULT_AMPLITUDE
                    }
                }
                vibrator.vibrate(
                    VibrationEffect.createWaveform(
                        pattern.timingsMs, amplitudes, -1
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern.timingsMs, -1)
            }
        }
    }

    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
}

/** نمط اهتزاز جاهز للنظام: مدد متناوبة صمت/اهتزاز وشدة لكل مدة. */
data class VibrationPattern(
    val timingsMs: LongArray,
    val amplitudes: IntArray
) {
    override fun equals(other: Any?): Boolean =
        other is VibrationPattern &&
            timingsMs.contentEquals(other.timingsMs) &&
            amplitudes.contentEquals(other.amplitudes)

    override fun hashCode(): Int =
        31 * timingsMs.contentHashCode() + amplitudes.contentHashCode()
}

/**
 * أنماط اهتزاز مميزة لكل حدث، نقي وقابل للاختبار. الشدة الأساسية
 * لكل نبضة تُضرب في مقياس قوة المستخدم، فتتدرج كل الأنماط معاً.
 * الإيقاعات: اتصال نبضتان صاعدتان الإحساس، فصل نبضة واحدة أطول
 * هابطة، حذف نبضة قصيرة حاسمة، استرجاع نبضتان ناعمتان، مشاركة
 * ثلاث/واحدة، لمس نبضة بالكاد تُحس، نجاح نبضة خفيفة، فشل
 * نبضتان تنبيهيتان خفيفتان.
 */
internal fun vibrationPattern(
    event: FeedbackEvent,
    strength: VibrationStrength
): VibrationPattern {
    // (مدة اهتزاز، شدة أساسية 0..255) وبينها صمت قصير ثابت
    val pulses: List<Pair<Long, Int>> = when (event) {
        FeedbackEvent.CONNECTED -> listOf(45L to 150, 70L to 220)
        FeedbackEvent.DISCONNECTED -> listOf(110L to 170)
        FeedbackEvent.DELETED -> listOf(55L to 200)
        FeedbackEvent.RESTORED -> listOf(35L to 110, 55L to 150)
        FeedbackEvent.SHARE_ON -> listOf(35L to 130, 35L to 170, 60L to 210)
        FeedbackEvent.SHARE_OFF -> listOf(90L to 160)
        FeedbackEvent.TAP -> listOf(18L to 90)
        FeedbackEvent.SUCCESS -> listOf(40L to 140)
        FeedbackEvent.FAILURE -> listOf(60L to 180, 60L to 180)
    }
    val gapMs = 55L
    val timings = LongArray(pulses.size * 2)
    val amplitudes = IntArray(pulses.size * 2)
    pulses.forEachIndexed { index, (duration, base) ->
        timings[index * 2] = if (index == 0) 0L else gapMs
        amplitudes[index * 2] = 0
        timings[index * 2 + 1] = duration
        amplitudes[index * 2 + 1] =
            (base * strength.amplitudeScale).roundToInt().coerceIn(1, 255)
    }
    return VibrationPattern(timings, amplitudes)
}

/**
 * صوت الحذف المعروف الإحساس: «ووش» سلة مهملات قصير — ضجيج
 * مُرشَّح ينزلق تردده لأسفل مع تلاشٍ سريع، مولّد بالكامل بلا
 * ملف صوت. بذرة ثابتة حتى يبدو الصوت نفسه كل مرة. نقي للاختبار.
 */
internal fun renderDeleteWhoosh(
    sampleRate: Int = 44_100,
    durationMs: Int = 260
): ShortArray {
    val count = sampleRate * durationMs / 1000
    val out = ShortArray(count)
    val random = Random(0x4845524F) // "HERO"
    var lowPassed = 0.0
    for (i in 0 until count) {
        val progress = i.toDouble() / count
        // مرشح تمرير منخفض ينغلق تدريجياً: إحساس انزلاق لأسفل
        val coefficient = 0.55 - 0.45 * progress
        val noise = random.nextDouble(-1.0, 1.0)
        lowPassed += coefficient * (noise - lowPassed)
        // غلاف: صعود سريع ثم تلاشٍ طويل، وذيل «طقطقة» خفيفة أخيرة
        val envelope = when {
            progress < 0.12 -> progress / 0.12
            else -> (1.0 - progress) * (1.0 - progress)
        }
        val thud = if (progress > 0.78) {
            sin(2.0 * PI * 140.0 * (i - count * 0.78) / sampleRate) *
                0.35 * (1.0 - progress) / 0.22
        } else {
            0.0
        }
        val value = (lowPassed * 0.55 * envelope + thud) * 0.5
        out[i] = (value.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt()
            .toShort()
    }
    return out
}

/**
 * متعقّب أحداث مشاركة الكمبيوتر، نقي وقابل للاختبار:
 * - أول لقطة صامتة (فتح التطبيق على مشاركة قائمة لا يرن).
 * - بدء فعلي من سكون = SHARE_ON.
 * - تعليق مؤقت (سقوط نفق/اختفاء LAN) وعودته صامتان: صوت
 *   الاتصال نفسه يكفي إشارة، وتكراره هنا إزعاج.
 * - انتهاء نهائي من تشغيل أو تعليق (إيقاف يدوي/تلقائي/فصل
 *   نهائي/انتهاء مهلة) = SHARE_OFF مرة واحدة.
 * - تغيّر عنوان LAN مع بقاء التشغيل لا حدث له أصلاً هنا.
 */
class ShareFeedbackTracker {

    private var initialized = false
    private var wasRunning = false
    private var wasSuspended = false

    fun onSnapshot(running: Boolean, suspended: Boolean): FeedbackEvent? {
        if (!initialized) {
            initialized = true
            wasRunning = running
            wasSuspended = suspended
            return null
        }
        val event = when {
            running && !wasRunning && !wasSuspended ->
                FeedbackEvent.SHARE_ON
            !running && !suspended && (wasRunning || wasSuspended) ->
                FeedbackEvent.SHARE_OFF
            else -> null
        }
        wasRunning = running
        wasSuspended = suspended
        return event
    }
}

/**
 * متعقّب فشل الاتصال النهائي، نقي وقابل للاختبار: اهتزاز تنبيه
 * مرة واحدة حين تنتهي محاولة/سلسلة/إعادة اتصال بخطأ ورغبة
 * الاتصال انتهت. لا تنبيه مع إعادة محاولات جارية (الرغبة باقية)،
 * ولا مع إلغاء يدوي (لا خطأ)، ولا تكرار ما دام الخطأ معروضاً.
 */
class FailureFeedbackTracker {

    private var attemptSeen = false
    private var notified = false

    fun onSnapshot(
        anyError: Boolean,
        wantsConnection: Boolean,
        connected: Boolean
    ): FeedbackEvent? {
        if (wantsConnection || connected) {
            attemptSeen = true
            notified = false
            return null
        }
        if (anyError && attemptSeen && !notified) {
            notified = true
            attemptSeen = false
            return FeedbackEvent.FAILURE
        }
        if (!anyError) attemptSeen = false
        return null
    }
}
