package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** اختبار منطق PIN وسياسة القفل والتباطؤ، دون Android. */
class AppLockTest {

    private val fixedSalt = ByteArray(16) { it.toByte() }

    private fun record(pin: String = "1234") = AppLockCrypto.hashPin(
        pin,
        salt = fixedSalt,
        iterations = 1_000 // قليل عمداً لسرعة الاختبار فقط
    )

    @Test
    fun `pin format is 4 to 8 digits`() {
        assertTrue(AppLockCrypto.isValidPinFormat("1234"))
        assertTrue(AppLockCrypto.isValidPinFormat("12345678"))
        assertFalse(AppLockCrypto.isValidPinFormat("123"))
        assertFalse(AppLockCrypto.isValidPinFormat("123456789"))
        assertFalse(AppLockCrypto.isValidPinFormat("12a4"))
        assertFalse(AppLockCrypto.isValidPinFormat(""))
        assertFalse(AppLockCrypto.isValidPinFormat("١٢٣٤")) // أرقام عربية مشرقية لا تُقبل
    }

    @Test
    fun `hash and verify round trip`() {
        val record = record("2468")
        assertTrue(AppLockCrypto.verifyPin("2468", record))
        assertFalse(AppLockCrypto.verifyPin("2469", record))
        assertFalse(AppLockCrypto.verifyPin("246", record))
        assertFalse(AppLockCrypto.verifyPin("", record))
        assertFalse(AppLockCrypto.verifyPin("2468", null))
    }

    @Test
    fun `different salt gives different hash for same pin`() {
        val a = AppLockCrypto.hashPin("1234", salt = ByteArray(16) { 1 }, iterations = 1_000)
        val b = AppLockCrypto.hashPin("1234", salt = ByteArray(16) { 2 }, iterations = 1_000)
        assertNotEquals(a.hashHex, b.hashHex)
        assertTrue(AppLockCrypto.verifyPin("1234", a))
        assertTrue(AppLockCrypto.verifyPin("1234", b))
    }

    @Test
    fun `random salt is used by default and record hides pin`() {
        val a = AppLockCrypto.hashPin("1357", iterations = 1_000)
        val b = AppLockCrypto.hashPin("1357", iterations = 1_000)
        assertNotEquals(a.saltHex, b.saltHex)
        assertFalse(a.encode().contains("1357"))
        assertTrue(AppLockCrypto.verifyPin("1357", a))
    }

    @Test
    fun `hashing invalid pin throws`() {
        try {
            AppLockCrypto.hashPin("12", iterations = 1_000)
            fail("كان يجب رمي استثناء لشكل PIN غير صالح")
        } catch (expected: IllegalArgumentException) {
            // متوقع
        }
    }

    @Test
    fun `record encode decode round trip and corruption tolerated`() {
        val record = record()
        assertEquals(record, PinRecord.decode(record.encode()))
        assertNull(PinRecord.decode(null))
        assertNull(PinRecord.decode(""))
        assertNull(PinRecord.decode("v2|algo|1000|aabb|ccdd"))
        assertNull(PinRecord.decode("v1|algo|zero|aabb|ccdd"))
        assertNull(PinRecord.decode("v1|algo|1000|zz|ccdd"))
        assertNull(PinRecord.decode("v1|algo|1000|aab|ccdd")) // hex فردي الطول
    }

    @Test
    fun `tampered record fails verification`() {
        val record = record("9999")
        val tampered = record.copy(
            hashHex = record.hashHex.replaceFirst(
                record.hashHex[0],
                if (record.hashHex[0] == '0') '1' else '0'
            )
        )
        assertFalse(AppLockCrypto.verifyPin("9999", tampered))
    }

    @Test
    fun `lock on launch requires enabled and pin`() {
        assertTrue(AppLockLogic.shouldLockOnLaunch(enabled = true, hasPin = true))
        assertFalse(AppLockLogic.shouldLockOnLaunch(enabled = false, hasPin = true))
        assertFalse(AppLockLogic.shouldLockOnLaunch(enabled = true, hasPin = false))
    }

    @Test
    fun `lock on return respects timeout`() {
        val backgroundedAt = 1_000_000L
        fun shouldLock(now: Long, timeout: LockTimeout = LockTimeout.ONE_MINUTE) =
            AppLockLogic.shouldLockOnReturn(
                enabled = true, hasPin = true,
                backgroundedAtMs = backgroundedAt, nowMs = now, timeout = timeout
            )
        assertFalse(shouldLock(backgroundedAt + 30_000))
        assertTrue(shouldLock(backgroundedAt + 60_000))
        assertTrue(shouldLock(backgroundedAt + 600_000))
        assertTrue(shouldLock(backgroundedAt, LockTimeout.IMMEDIATELY))
        assertFalse(shouldLock(backgroundedAt + 86_400_000, LockTimeout.NEVER))
    }

    @Test
    fun `lock on return edge cases`() {
        // لم ندخل الخلفية أصلاً: ليست عودة، لا قفل من هذه السياسة
        assertFalse(
            AppLockLogic.shouldLockOnReturn(true, true, 0L, 999_999L, LockTimeout.IMMEDIATELY)
        )
        // ساعة رجعت للخلف: نقفل احتياطاً
        assertTrue(
            AppLockLogic.shouldLockOnReturn(true, true, 500_000L, 400_000L, LockTimeout.FIVE_MINUTES)
        )
        // معطّل أو بلا PIN: لا قفل مهما طالت الخلفية
        assertFalse(
            AppLockLogic.shouldLockOnReturn(false, true, 1L, 999_999_999L, LockTimeout.IMMEDIATELY)
        )
        assertFalse(
            AppLockLogic.shouldLockOnReturn(true, false, 1L, 999_999_999L, LockTimeout.IMMEDIATELY)
        )
    }

    @Test
    fun `remaining grace counts down and nulls when lock impossible`() {
        assertEquals(
            30_000L,
            AppLockLogic.remainingGraceMs(true, true, 100_000L, 130_000L, LockTimeout.ONE_MINUTE)
        )
        assertEquals(
            0L,
            AppLockLogic.remainingGraceMs(true, true, 100_000L, 999_000L, LockTimeout.ONE_MINUTE)
        )
        assertNull(
            AppLockLogic.remainingGraceMs(true, true, 100_000L, 130_000L, LockTimeout.NEVER)
        )
        assertNull(
            AppLockLogic.remainingGraceMs(false, true, 100_000L, 130_000L, LockTimeout.ONE_MINUTE)
        )
        assertNull(
            AppLockLogic.remainingGraceMs(true, true, 0L, 130_000L, LockTimeout.ONE_MINUTE)
        )
    }

    @Test
    fun `throttle waits after free attempts and doubles to cap`() {
        assertEquals(0L, PinThrottle.lockDurationMs(0))
        assertEquals(0L, PinThrottle.lockDurationMs(PinThrottle.FREE_ATTEMPTS))
        assertEquals(30_000L, PinThrottle.lockDurationMs(PinThrottle.FREE_ATTEMPTS + 1))
        assertEquals(60_000L, PinThrottle.lockDurationMs(PinThrottle.FREE_ATTEMPTS + 2))
        assertEquals(120_000L, PinThrottle.lockDurationMs(PinThrottle.FREE_ATTEMPTS + 3))
        assertEquals(PinThrottle.MAX_LOCK_MS, PinThrottle.lockDurationMs(10_000))
    }

    @Test
    fun `throttle state transitions`() {
        var state = PinAttemptState()
        val now = 1_000_000L
        repeat(PinThrottle.FREE_ATTEMPTS) {
            state = PinThrottle.registerFailure(state, now)
        }
        assertFalse(PinThrottle.isThrottled(state, now))
        state = PinThrottle.registerFailure(state, now)
        assertTrue(PinThrottle.isThrottled(state, now))
        assertEquals(30_000L, PinThrottle.remainingLockMs(state, now))
        assertEquals(10_000L, PinThrottle.remainingLockMs(state, now + 20_000))
        assertFalse(PinThrottle.isThrottled(state, now + 30_000))
        assertEquals(PinAttemptState(), PinThrottle.registerSuccess())
    }
}
