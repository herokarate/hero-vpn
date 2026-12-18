package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبارات حزمة الاستقرار: إعادة محاولة الخدمة، حماية الانهيار، الفحص الذاتي. */
class StabilityTest {

    private fun desired(
        everConnected: Boolean = true,
        attempts: Int = 0,
        updatedAtMs: Long = 1_000L
    ) = DesiredConnection(
        mode = DesiredMode.XRAY,
        profileId = "p1",
        updatedAtMs = updatedAtMs,
        everConnected = everConnected,
        attempts = attempts
    )

    @Test
    fun retryAfterDropUsesIncreasingBackoff() {
        assertEquals(
            2_000L,
            ServiceReconnectCore.retryDelayMs(desired(attempts = 0), true, false, 0L)
        )
        assertEquals(
            10_000L,
            ServiceReconnectCore.retryDelayMs(desired(attempts = 2), true, false, 0L)
        )
        assertEquals(
            60_000L,
            ServiceReconnectCore.retryDelayMs(desired(attempts = 5), true, false, 0L)
        )
    }

    @Test
    fun noRetryWhenAttemptsExhausted() {
        assertNull(
            ServiceReconnectCore.retryDelayMs(
                desired(attempts = ReconnectPolicy.MAX_ATTEMPTS), true, false, 0L
            )
        )
    }

    @Test
    fun noRetryForFirstFailureOrDisabledOrSmartOrManualStop() {
        // فشل أول مرة (لم ينجح أصلاً): رسالة واضحة لا دوران
        assertNull(
            ServiceReconnectCore.retryDelayMs(
                desired(everConnected = false), true, false, 0L
            )
        )
        assertNull(ServiceReconnectCore.retryDelayMs(desired(), false, false, 0L))
        assertNull(ServiceReconnectCore.retryDelayMs(desired(), true, true, 0L))
        // فصل خارجي أحدث من طلب الاتصال يُحترم دائماً
        assertNull(ServiceReconnectCore.retryDelayMs(desired(), true, false, 2_000L))
        assertNull(ServiceReconnectCore.retryDelayMs(null, true, false, 0L))
    }

    @Test
    fun restoreOnlyForPreviouslyConnectedDesired() {
        assertTrue(ServiceReconnectCore.shouldRestore(desired(), true, 0L))
        assertFalse(
            ServiceReconnectCore.shouldRestore(
                desired(everConnected = false), true, 0L
            )
        )
        assertFalse(ServiceReconnectCore.shouldRestore(desired(), false, 0L))
        assertFalse(ServiceReconnectCore.shouldRestore(desired(), true, 2_000L))
        assertFalse(
            ServiceReconnectCore.shouldRestore(
                desired(attempts = ReconnectPolicy.MAX_ATTEMPTS), true, 0L
            )
        )
        assertFalse(ServiceReconnectCore.shouldRestore(null, true, 0L))
    }

    @Test
    fun crashFormatSanitizesSecretsAndKeepsFrames() {
        val error = IllegalStateException(
            "connect failed password=hunter2 token=abc123"
        )
        val line = CrashGuardCore.formatCrash("main", error)
        assertTrue(line.contains("IllegalStateException"))
        assertTrue(line.contains("StabilityTest"))
        assertFalse(line.contains("hunter2"))
        assertFalse(line.contains("abc123"))
    }

    @Test
    fun crashLoopGuardStopsRestarting() {
        val now = 1_000_000L
        assertTrue(CrashGuardCore.shouldRestart(emptyList(), now))
        assertTrue(
            CrashGuardCore.shouldRestart(listOf(now - 1_000, now - 2_000), now)
        )
        assertFalse(
            CrashGuardCore.shouldRestart(
                listOf(now - 1_000, now - 2_000, now - 3_000), now
            )
        )
        // انهيارات قديمة خارج النافذة لا تحسب
        assertTrue(
            CrashGuardCore.shouldRestart(
                listOf(now - CrashGuardCore.WINDOW_MS - 1), now
            )
        )
    }

    @Test
    fun selfCheckFlagsUndecryptableStoreOnlyWhenDataExists() {
        val issues = SelfCheckCore.issues(
            stores = listOf(
                StoreCheck("Xray", hasStoredData = true, loadedCount = 0),
                StoreCheck("TLS/SSH", hasStoredData = false, loadedCount = 0),
                StoreCheck("OpenVPN", hasStoredData = true, loadedCount = 2),
                StoreCheck("WireGuard", hasStoredData = true, loadedCount = null)
            ),
            nativeLibsPresent = SelfCheckCore.REQUIRED_NATIVE_LIBS.toSet(),
            keyStoreAvailable = true
        )
        assertEquals(2, issues.size)
        assertTrue(issues[0].contains("Xray"))
        assertTrue(issues[1].contains("WireGuard"))
    }

    @Test
    fun selfCheckFlagsMissingNativeLibsAndKeyStore() {
        val issues = SelfCheckCore.issues(
            stores = emptyList(),
            nativeLibsPresent = setOf("libheroawg.so"),
            keyStoreAvailable = false
        )
        assertEquals(2, issues.size)
        assertTrue(issues[0].contains("libheroopenvpn.so"))
        // تعذّر قراءة مجلد المكتبات لا ينبّه زوراً
        assertTrue(
            SelfCheckCore.issues(emptyList(), null, true).isEmpty()
        )
    }

    @Test
    fun elfHeaderCheck() {
        assertTrue(
            SelfCheckCore.isElfHeader(
                byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
            )
        )
        assertFalse(SelfCheckCore.isElfHeader(byteArrayOf(1, 2, 3, 4)))
        assertFalse(SelfCheckCore.isElfHeader(byteArrayOf(0x7F)))
    }
}
