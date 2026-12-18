package com.auravpn.app.vpn

import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.data.FeedbackSettings
import com.auravpn.app.data.VibrationStrength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * نظام التفاعل الملموس: إعدادات وبوابات أحداث وأنماط اهتزاز
 * وصوت حذف مولّد ومتعقّبا مشاركة وفشل بلا تكرار.
 */
class FeedbackTest {

    @Test
    fun defaultsAreOnAndModerate() {
        val settings = FeedbackSettings()
        assertTrue(settings.connectionSounds)
        assertTrue(settings.connectionVibration)
        assertTrue(settings.deleteFeedback)
        assertTrue(settings.shareFeedback)
        assertTrue(settings.touchFeedback)
        assertEquals(VibrationStrength.MEDIUM, settings.vibrationStrength)
    }

    @Test
    fun eachToggleGatesOnlyItsGroup() {
        val noConnVib = FeedbackSettings(connectionVibration = false)
        assertFalse(noConnVib.allowsVibration(FeedbackEvent.CONNECTED))
        assertFalse(noConnVib.allowsVibration(FeedbackEvent.DISCONNECTED))
        assertTrue(noConnVib.allowsSound(FeedbackEvent.CONNECTED))
        assertTrue(noConnVib.allowsVibration(FeedbackEvent.DELETED))

        val noDelete = FeedbackSettings(deleteFeedback = false)
        assertFalse(noDelete.allowsSound(FeedbackEvent.DELETED))
        assertFalse(noDelete.allowsVibration(FeedbackEvent.RESTORED))
        assertTrue(noDelete.allowsVibration(FeedbackEvent.CONNECTED))

        val noShare = FeedbackSettings(shareFeedback = false)
        assertFalse(noShare.allowsSound(FeedbackEvent.SHARE_ON))
        assertFalse(noShare.allowsVibration(FeedbackEvent.SHARE_OFF))

        val noTouch = FeedbackSettings(touchFeedback = false)
        assertFalse(noTouch.allowsVibration(FeedbackEvent.TAP))
        assertFalse(noTouch.allowsVibration(FeedbackEvent.SUCCESS))
        assertFalse(noTouch.allowsVibration(FeedbackEvent.FAILURE))
        assertTrue(noTouch.allowsVibration(FeedbackEvent.CONNECTED))
    }

    @Test
    fun touchEventsAreVibrationOnly() {
        val settings = FeedbackSettings()
        for (event in listOf(
            FeedbackEvent.TAP, FeedbackEvent.SUCCESS, FeedbackEvent.FAILURE
        )) {
            assertFalse(settings.allowsSound(event))
            assertTrue(settings.allowsVibration(event))
        }
    }

    @Test
    fun strengthScalesEveryPattern() {
        for (event in FeedbackEvent.values()) {
            val light = vibrationPattern(event, VibrationStrength.LIGHT)
            val medium = vibrationPattern(event, VibrationStrength.MEDIUM)
            val strong = vibrationPattern(event, VibrationStrength.STRONG)
            assertEquals(light.timingsMs.toList(), strong.timingsMs.toList())
            val lightMax = light.amplitudes.max()
            val mediumMax = medium.amplitudes.max()
            val strongMax = strong.amplitudes.max()
            assertTrue("$event", lightMax < mediumMax)
            assertTrue("$event", mediumMax < strongMax)
            assertTrue(strongMax <= 255)
            // كل نبضة فعلية فوق الصفر حتى على أخف قوة
            assertTrue(light.amplitudes.filter { it > 0 }.all { it >= 1 })
        }
    }

    @Test
    fun patternsAreDistinctAndShort() {
        fun totalMs(event: FeedbackEvent): Long =
            vibrationPattern(event, VibrationStrength.MEDIUM)
                .timingsMs.sum()
        // اللمس أخف/أقصر من الكل، والاتصال أطول من اللمس
        assertTrue(totalMs(FeedbackEvent.TAP) < totalMs(FeedbackEvent.SUCCESS))
        assertTrue(totalMs(FeedbackEvent.TAP) < totalMs(FeedbackEvent.CONNECTED))
        for (event in FeedbackEvent.values()) {
            assertTrue("$event", totalMs(event) <= 450)
        }
        // الفشل نبضتان، الفصل نبضة واحدة أطول من نبضة حذف
        val failure = vibrationPattern(
            FeedbackEvent.FAILURE, VibrationStrength.MEDIUM
        )
        assertEquals(2, failure.amplitudes.count { it > 0 })
        val disconnect = vibrationPattern(
            FeedbackEvent.DISCONNECTED, VibrationStrength.MEDIUM
        )
        assertEquals(1, disconnect.amplitudes.count { it > 0 })
    }

    @Test
    fun deleteWhooshIsAudibleBoundedAndDeterministic() {
        val pcm = renderDeleteWhoosh()
        assertEquals(44_100 * 260 / 1000, pcm.size)
        val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("peak=$peak", peak > 2_000)
        assertTrue(peak <= Short.MAX_VALUE)
        // بذرة ثابتة: الصوت نفسه كل مرة، لا عشوائية مزعجة
        assertTrue(pcm.contentEquals(renderDeleteWhoosh()))
        // تلاشٍ: ذيل الصوت أهدأ من وسطه
        val mid = pcm.sliceArray(pcm.size / 4 until pcm.size / 2)
            .maxOf { kotlin.math.abs(it.toInt()) }
        val tail = pcm.sliceArray(pcm.size * 9 / 10 until pcm.size)
            .maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue(tail < mid)
    }

    @Test
    fun shareTrackerOnlyManualAndFinal() {
        val tracker = ShareFeedbackTracker()
        // فتح التطبيق على مشاركة قائمة: صامت
        assertNull(tracker.onSnapshot(running = true, suspended = false))
        // تعليق مؤقت وعودته: صامتان
        assertNull(tracker.onSnapshot(running = false, suspended = true))
        assertNull(tracker.onSnapshot(running = true, suspended = false))
        // إيقاف نهائي: مرة واحدة
        assertEquals(
            FeedbackEvent.SHARE_OFF,
            tracker.onSnapshot(running = false, suspended = false)
        )
        assertNull(tracker.onSnapshot(running = false, suspended = false))
        // تشغيل يدوي من سكون
        assertEquals(
            FeedbackEvent.SHARE_ON,
            tracker.onSnapshot(running = true, suspended = false)
        )
        // تعليق ثم انتهاء مهلة/فصل نهائي من التعليق
        assertNull(tracker.onSnapshot(running = false, suspended = true))
        assertEquals(
            FeedbackEvent.SHARE_OFF,
            tracker.onSnapshot(running = false, suspended = false)
        )
    }

    @Test
    fun failureTrackerOnceAndNotOnCancelOrRetry() {
        val tracker = FailureFeedbackTracker()
        // خطأ قديم معروض بلا محاولة في هذه الجلسة: صامت
        assertNull(
            tracker.onSnapshot(
                anyError = true, wantsConnection = false, connected = false
            )
        )
        // محاولة جارية ثم خطأ مع بقاء الرغبة (إعادة محاولة): صامت
        assertNull(
            tracker.onSnapshot(
                anyError = false, wantsConnection = true, connected = false
            )
        )
        assertNull(
            tracker.onSnapshot(
                anyError = true, wantsConnection = true, connected = false
            )
        )
        // انتهت الرغبة والخطأ قائم: تنبيه مرة واحدة
        assertEquals(
            FeedbackEvent.FAILURE,
            tracker.onSnapshot(
                anyError = true, wantsConnection = false, connected = false
            )
        )
        assertNull(
            tracker.onSnapshot(
                anyError = true, wantsConnection = false, connected = false
            )
        )
        // إلغاء يدوي بلا خطأ: صامت
        assertNull(
            tracker.onSnapshot(
                anyError = false, wantsConnection = true, connected = false
            )
        )
        assertNull(
            tracker.onSnapshot(
                anyError = false, wantsConnection = false, connected = false
            )
        )
        // محاولة جديدة تفشل نهائياً: تنبيه جديد
        assertNull(
            tracker.onSnapshot(
                anyError = false, wantsConnection = true, connected = false
            )
        )
        assertEquals(
            FeedbackEvent.FAILURE,
            tracker.onSnapshot(
                anyError = true, wantsConnection = false, connected = false
            )
        )
    }
}
