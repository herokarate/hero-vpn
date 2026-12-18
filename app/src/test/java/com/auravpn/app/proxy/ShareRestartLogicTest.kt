package com.auravpn.app.proxy

import com.auravpn.app.proxy.ShareRestartLogic.LanAction
import com.auravpn.app.proxy.ShareRestartLogic.TunnelBackAction
import com.auravpn.app.proxy.ShareRestartLogic.TunnelLostAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * بقاء مشاركة الكمبيوتر بعد إعادة الاتصال (اقتراح 3): تعليق عند
 * السقوط المؤقت، إيقاف نهائي عند الفصل اليدوي/النهائي أو تعطيل
 * الخيار، وعودة بنفس بيانات الجلسة فقط مع نفق مؤهل.
 */
class ShareRestartLogicTest {

    @Test
    fun temporaryDropSuspendsWhenAutoRestartOn() {
        assertEquals(
            TunnelLostAction.SUSPEND,
            ShareRestartLogic.onTunnelLost(
                running = true, suspended = false,
                autoRestart = true, finalDisconnect = false
            )
        )
    }

    @Test
    fun manualOrFinalDisconnectStopsForGood() {
        // فصل يدوي أثناء التشغيل
        assertEquals(
            TunnelLostAction.STOP_FINAL,
            ShareRestartLogic.onTunnelLost(
                running = true, suspended = false,
                autoRestart = true, finalDisconnect = true
            )
        )
        // فصل نهائي أثناء التعليق (انتهت محاولات إعادة الاتصال)
        assertEquals(
            TunnelLostAction.STOP_FINAL,
            ShareRestartLogic.onTunnelLost(
                running = false, suspended = true,
                autoRestart = true, finalDisconnect = true
            )
        )
    }

    @Test
    fun autoRestartOffStopsForGoodOnDrop() {
        assertEquals(
            TunnelLostAction.STOP_FINAL,
            ShareRestartLogic.onTunnelLost(
                running = true, suspended = false,
                autoRestart = false, finalDisconnect = false
            )
        )
    }

    @Test
    fun noSessionNoAction() {
        assertEquals(
            TunnelLostAction.NONE,
            ShareRestartLogic.onTunnelLost(
                running = false, suspended = false,
                autoRestart = true, finalDisconnect = false
            )
        )
        assertEquals(
            TunnelLostAction.NONE,
            ShareRestartLogic.onTunnelLost(
                running = false, suspended = false,
                autoRestart = true, finalDisconnect = true
            )
        )
        // معلّقة أصلاً وسقط النفق مجدداً: تبقى معلّقة
        assertEquals(
            TunnelLostAction.NONE,
            ShareRestartLogic.onTunnelLost(
                running = false, suspended = true,
                autoRestart = true, finalDisconnect = false
            )
        )
    }

    @Test
    fun tunnelBackRestartsOnlyWhenEligible() {
        assertEquals(
            TunnelBackAction.RESTART_SAME_CREDENTIALS,
            ShareRestartLogic.onTunnelBack(
                suspended = true, autoRestart = true, tunnelEligible = true
            )
        )
        // DNS فقط/Split: لا تشغيل أبداً دون نفق مؤهل
        assertEquals(
            TunnelBackAction.STAY_SUSPENDED,
            ShareRestartLogic.onTunnelBack(
                suspended = true, autoRestart = true, tunnelEligible = false
            )
        )
        assertEquals(
            TunnelBackAction.STAY_SUSPENDED,
            ShareRestartLogic.onTunnelBack(
                suspended = true, autoRestart = false, tunnelEligible = true
            )
        )
        // لم تكن معلّقة: لا بدء تلقائي من العدم
        assertEquals(
            TunnelBackAction.NONE,
            ShareRestartLogic.onTunnelBack(
                suspended = false, autoRestart = true, tunnelEligible = true
            )
        )
    }

    @Test
    fun lanChangeRebindsAndLanLossSuspends() {
        assertEquals(
            LanAction.REBIND,
            ShareRestartLogic.onLanCheck(true, "192.168.1.5", "192.168.1.9")
        )
        assertEquals(
            LanAction.NONE,
            ShareRestartLogic.onLanCheck(true, "192.168.1.5", "192.168.1.5")
        )
        assertEquals(
            LanAction.SUSPEND_NO_LAN,
            ShareRestartLogic.onLanCheck(true, "192.168.1.5", null)
        )
        assertEquals(
            LanAction.NONE,
            ShareRestartLogic.onLanCheck(false, "192.168.1.5", null)
        )
    }

    @Test
    fun suspendExpiryAndAutoStop() {
        val start = 1_000_000L
        assertFalse(ShareRestartLogic.suspendExpired(start, start + 60_000L))
        assertTrue(
            ShareRestartLogic.suspendExpired(
                start, start + ShareRestartLogic.SUSPEND_MAX_MS
            )
        )
        assertFalse(ShareRestartLogic.suspendExpired(0L, start + 999_999_999L))

        // إيقاف تلقائي معطّل
        assertFalse(ShareRestartLogic.autoStopDue(start, 0, start + 999_999_999L))
        assertFalse(ShareRestartLogic.autoStopDue(start, 30, start + 29 * 60_000L))
        assertTrue(ShareRestartLogic.autoStopDue(start, 30, start + 30 * 60_000L))
        assertFalse(ShareRestartLogic.autoStopDue(0L, 30, start + 999_999_999L))
    }
}
