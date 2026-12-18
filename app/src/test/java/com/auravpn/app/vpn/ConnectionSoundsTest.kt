package com.auravpn.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** منطق أصوات الاتصال/الفصل: انتقالات حقيقية فقط، بلا تكرار. */
class ConnectionSoundsTest {

    private fun snap(
        connected: Boolean,
        wants: Boolean = connected,
        session: String? = if (connected) "xray:p1" else null,
        enabled: Boolean = true
    ) = ConnectionSoundSnapshot(connected, wants, session, enabled)

    @Test
    fun initialConnectedStateIsSilentAndRepeatsDoNotRing() {
        val tracker = ConnectionSoundTracker()
        assertNull(tracker.onSnapshot(snap(connected = true)))
        assertNull(tracker.onSnapshot(snap(connected = true)))
        assertNull(tracker.onSnapshot(snap(connected = true)))
    }

    @Test
    fun connectRingsOnceAndManualDisconnectRingsOnce() {
        val tracker = ConnectionSoundTracker()
        assertNull(tracker.onSnapshot(snap(connected = false, wants = false)))
        assertNull(tracker.onSnapshot(snap(connected = false, wants = true)))
        assertEquals(
            ConnectionSound.CONNECTED,
            tracker.onSnapshot(snap(connected = true))
        )
        assertNull(tracker.onSnapshot(snap(connected = true)))
        // فصل يدوي: الرغبة تسقط أولاً والنفق ما زال قائماً لحظياً
        assertNull(
            tracker.onSnapshot(snap(connected = true, wants = false))
        )
        assertEquals(
            ConnectionSound.DISCONNECTED,
            tracker.onSnapshot(snap(connected = false, wants = false))
        )
        assertNull(tracker.onSnapshot(snap(connected = false, wants = false)))
    }

    @Test
    fun dropWithReconnectIntentIsSilentUntilRecoveryOrFinalEnd() {
        val tracker = ConnectionSoundTracker()
        tracker.onSnapshot(snap(connected = false, wants = false))
        assertEquals(
            ConnectionSound.CONNECTED,
            tracker.onSnapshot(snap(connected = true))
        )
        // سقوط مع إعادة اتصال/سلسلة حرة: لا صوت فصل
        assertNull(tracker.onSnapshot(snap(connected = false, wants = true)))
        assertNull(tracker.onSnapshot(snap(connected = false, wants = true)))
        // رجوع الاتصال: صوت نجاح واحد
        assertEquals(
            ConnectionSound.CONNECTED,
            tracker.onSnapshot(snap(connected = true))
        )
        // سقوط آخر ثم إلغاء/فشل نهائي: صوت فصل واحد
        assertNull(tracker.onSnapshot(snap(connected = false, wants = true)))
        assertEquals(
            ConnectionSound.DISCONNECTED,
            tracker.onSnapshot(snap(connected = false, wants = false))
        )
    }

    @Test
    fun cancellingAnAttemptThatNeverConnectedIsSilent() {
        val tracker = ConnectionSoundTracker()
        tracker.onSnapshot(snap(connected = false, wants = false))
        assertNull(tracker.onSnapshot(snap(connected = false, wants = true)))
        assertNull(tracker.onSnapshot(snap(connected = false, wants = false)))
    }

    @Test
    fun switchingConnectedSessionRingsSuccessOnce() {
        val tracker = ConnectionSoundTracker()
        tracker.onSnapshot(snap(connected = false, wants = false))
        assertEquals(
            ConnectionSound.CONNECTED,
            tracker.onSnapshot(snap(connected = true, session = "xray:p1"))
        )
        assertEquals(
            ConnectionSound.CONNECTED,
            tracker.onSnapshot(snap(connected = true, session = "ovpn:p2"))
        )
        assertNull(
            tracker.onSnapshot(snap(connected = true, session = "ovpn:p2"))
        )
    }

    @Test
    fun disabledSettingConsumesTransitionsSilently() {
        val tracker = ConnectionSoundTracker()
        tracker.onSnapshot(
            snap(connected = false, wants = false, enabled = false)
        )
        assertNull(
            tracker.onSnapshot(snap(connected = true, enabled = false))
        )
        // إعادة التفعيل أثناء الاتصال نفسه لا تصدر صوتاً متأخراً
        assertNull(tracker.onSnapshot(snap(connected = true, enabled = true)))
        assertEquals(
            ConnectionSound.DISCONNECTED,
            tracker.onSnapshot(
                snap(connected = false, wants = false, enabled = true)
            )
        )
    }

    @Test
    fun tonesRiseForConnectAndFallForDisconnect() {
        val up = connectionTones(ConnectionSound.CONNECTED)
        val down = connectionTones(ConnectionSound.DISCONNECTED)
        assertEquals(2, up.size)
        assertEquals(2, down.size)
        assertTrue(up[1].frequencyHz > up[0].frequencyHz)
        assertTrue(down[1].frequencyHz < down[0].frequencyHz)
        assertTrue(up.all { it.durationMs in 80..180 })
        assertTrue(down.all { it.durationMs in 80..180 })
        // توليد PCM فعلي غير صامت وقصير
        val pcm = ConnectionSoundPlayer.render(up)
        assertTrue(pcm.isNotEmpty())
        assertTrue(pcm.any { it.toInt() != 0 })
        assertTrue(pcm.size < 44_100 / 2)
    }
}
