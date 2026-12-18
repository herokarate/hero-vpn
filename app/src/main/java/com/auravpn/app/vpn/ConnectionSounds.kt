package com.auravpn.app.vpn

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** صوتا انتقال الاتصال اللذان طلبهما المستخدم. */
enum class ConnectionSound { CONNECTED, DISCONNECTED }

/** لقطة حالة الاتصال كما يراها مراقب الأصوات. */
data class ConnectionSoundSnapshot(
    val connected: Boolean,
    val wantsConnection: Boolean,
    /** هوية الجلسة المتصلة (وضع:بروفايل) أو null إن لا اتصال مؤكد. */
    val sessionKey: String?,
    val enabled: Boolean
)

/**
 * منطق انتقالات صوت الاتصال/الفصل، نقي وقابل للاختبار:
 *
 * - أول لقطة لا تصدر صوتاً (فتح التطبيق على نفق قائم لا يرن).
 * - الانتقال الحقيقي إلى متصل يصدر صوت نجاح مرة واحدة؛ تكرار
 *   اللقطة نفسها أو تصفح الأوضاع لا يكرره.
 * - سقوط النفق مع بقاء رغبة الاتصال (إعادة اتصال تلقائية، سلسلة
 *   خوادم حرة، failover ذكي، تبديل بروفايل) لا يصدر صوت فصل؛
 *   وعودة الاتصال تصدر صوت النجاح مرة كإشارة رجوع.
 * - صوت الفصل عند الفصل النهائي فقط: فصل يدوي/خارجي، أو انتهاء
 *   رغبة الاتصال بعد سقوط كان متصلاً (فشل نهائي/إلغاء إعادة وصل).
 * - إلغاء محاولة لم تتصل أصلاً لا يصدر صوت فصل.
 * - تبديل جلسة متصلة بأخرى دون فجوة يصدر صوت نجاح واحداً.
 * - الإيقاف من الإعدادات يستهلك الانتقال بصمت، فلا صوت متأخر
 *   عند إعادة التفعيل أثناء الاتصال نفسه.
 */
class ConnectionSoundTracker {

    private var initialized = false
    private var wasConnected = false
    private var sessionKey: String? = null
    private var pendingDisconnect = false

    fun onSnapshot(snapshot: ConnectionSoundSnapshot): ConnectionSound? {
        if (!initialized) {
            initialized = true
            wasConnected = snapshot.connected
            sessionKey = snapshot.sessionKey
            return null
        }
        var sound: ConnectionSound? = null
        when {
            snapshot.connected && !wasConnected -> {
                wasConnected = true
                pendingDisconnect = false
                sound = ConnectionSound.CONNECTED
            }
            snapshot.connected && wasConnected -> {
                val previous = sessionKey
                val current = snapshot.sessionKey
                if (previous != null && current != null &&
                    previous != current
                ) {
                    sound = ConnectionSound.CONNECTED
                }
                pendingDisconnect = false
            }
            !snapshot.connected && wasConnected -> {
                wasConnected = false
                if (snapshot.wantsConnection) {
                    pendingDisconnect = true
                } else {
                    pendingDisconnect = false
                    sound = ConnectionSound.DISCONNECTED
                }
            }
            !snapshot.connected && pendingDisconnect &&
                !snapshot.wantsConnection -> {
                pendingDisconnect = false
                sound = ConnectionSound.DISCONNECTED
            }
        }
        if (snapshot.connected) sessionKey = snapshot.sessionKey
        return if (snapshot.enabled) sound else null
    }
}

/** نغمة واحدة مولّدة: تردد ومدة. */
data class ConnectionTone(val frequencyHz: Double, val durationMs: Int)

/** نغمتا كل صوت: صاعدتان للاتصال وهابطتان للفصل. نقي للاختبار. */
internal fun connectionTones(sound: ConnectionSound): List<ConnectionTone> =
    when (sound) {
        ConnectionSound.CONNECTED -> listOf(
            ConnectionTone(659.25, 110),
            ConnectionTone(880.0, 140)
        )
        ConnectionSound.DISCONNECTED -> listOf(
            ConnectionTone(523.25, 110),
            ConnectionTone(392.0, 150)
        )
    }

/**
 * مشغّل أصوات الاتصال: نغمات جيبية مولّدة داخل التطبيق، بلا ملفات
 * صوت ولا تراخيص، بحجم معتدل وغلاف تلاشٍ ناعم حتى لا تطقطق.
 * يحترم وضع الهاتف: لا صوت إطلاقاً في الصامت أو الاهتزاز، ويخرج
 * على قناة إشعارات حتى يخضع لمستوى صوتها ولا يزاحم الوسائط.
 * يُستدعى من خيط خلفي (الكتابة والانتظار حاجبان لربع ثانية).
 */
object ConnectionSoundPlayer {

    private const val SAMPLE_RATE = 44_100
    private const val GAP_MS = 35
    private const val AMPLITUDE = 0.16

    /** يُرجع true إن شُغّل الصوت فعلاً، وfalse إن كتمه وضع الهاتف. */
    fun play(context: Context, sound: ConnectionSound): Boolean =
        playSamples(context, render(connectionTones(sound)))

    /** نغمات مخصصة (استرجاع/مشاركة) بنفس احترام وضع الهاتف. */
    fun playTones(
        context: Context,
        tones: List<ConnectionTone>,
        amplitude: Double = AMPLITUDE
    ): Boolean = playSamples(context, render(tones, amplitude))

    /**
     * تشغيل PCM جاهز (صوت الحذف مثلاً) على قناة الإشعارات،
     * وبصمت كامل في وضع الصامت أو الاهتزاز.
     */
    fun playSamples(context: Context, samples: ShortArray): Boolean {
        val audio = context.applicationContext
            .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            return false
        }
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(
                            AudioAttributes.CONTENT_TYPE_SONIFICATION
                        )
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return false
        return try {
            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(
                samples.size * 1000L / SAMPLE_RATE + 60L
            )
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    /** توليد PCM 16-bit بنغمات متتابعة وفجوة قصيرة وتلاشٍ عند الطرفين. */
    internal fun render(
        tones: List<ConnectionTone>,
        amplitude: Double = AMPLITUDE
    ): ShortArray {
        val gapSamples = SAMPLE_RATE * GAP_MS / 1000
        val total = tones.sumOf { SAMPLE_RATE * it.durationMs / 1000 } +
            gapSamples * (tones.size - 1).coerceAtLeast(0)
        val out = ShortArray(total)
        var offset = 0
        tones.forEachIndexed { index, tone ->
            val count = SAMPLE_RATE * tone.durationMs / 1000
            val fade = (SAMPLE_RATE * 12 / 1000).coerceAtMost(count / 2)
            for (i in 0 until count) {
                val envelope = when {
                    i < fade -> i.toDouble() / fade
                    i >= count - fade ->
                        (count - i).toDouble() / fade
                    else -> 1.0
                }
                val value = sin(
                    2.0 * PI * tone.frequencyHz * i / SAMPLE_RATE
                ) * amplitude * envelope
                out[offset + i] = (value * Short.MAX_VALUE).toInt()
                    .toShort()
            }
            offset += count
            if (index < tones.lastIndex) offset += gapSamples
        }
        return out
    }
}
