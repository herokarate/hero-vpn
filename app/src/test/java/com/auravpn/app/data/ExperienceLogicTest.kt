package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ExperienceLogicTest {

    private fun candidate(probeable: Boolean) = SmartCandidate(
        kind = SmartKind.XRAY,
        id = "p1",
        name = "p1",
        host = "192.0.2.1",
        port = 443,
        probeable = probeable
    )

    @Test
    fun healthStatesNeverCallUdpDead() {
        val reachable = SmartProbeResult(candidate(true), 42L)
        val noReply = SmartProbeResult(candidate(true), null)
        val udp = SmartProbeResult(candidate(false), null)
        assertEquals(HealthState.REACHABLE, ProfileHealthLogic.stateOf(reachable))
        assertEquals(
            HealthState.NO_TCP_REPLY, ProfileHealthLogic.stateOf(noReply)
        )
        assertEquals(HealthState.UNKNOWN_UDP, ProfileHealthLogic.stateOf(udp))
        assertEquals(
            listOf(noReply),
            ProfileHealthLogic.deadResults(listOf(reachable, noReply, udp))
        )
    }

    @Test
    fun expiryDateRoundTripAndStrictValidation() {
        val parsed = ExpiryLogic.parseExpiryDate("2026-12-31")!!
        assertEquals("2026-12-31", ExpiryLogic.formatExpiryDate(parsed))
        assertNull(ExpiryLogic.parseExpiryDate("2026-02-31"))
        assertNull(ExpiryLogic.parseExpiryDate("31/12/2026"))
        assertNull(ExpiryLogic.parseExpiryDate(""))
        assertEquals("", ExpiryLogic.formatExpiryDate(0L))
    }

    @Test
    fun expiryAlertWindow() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 13, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val inTwoDays = ExpiryLogic.parseExpiryDate("2026-12-15")!!
        val inTenDays = ExpiryLogic.parseExpiryDate("2026-12-23")!!
        val yesterday = ExpiryLogic.parseExpiryDate("2026-12-12")!!
        assertTrue(ExpiryLogic.shouldAlert(inTwoDays, now, 3))
        assertFalse(ExpiryLogic.shouldAlert(inTenDays, now, 3))
        assertTrue(ExpiryLogic.shouldAlert(yesterday, now, 3))
        assertTrue(ExpiryLogic.isExpired(yesterday, now))
        assertEquals(3L, ExpiryLogic.daysRemaining(inTwoDays, now))
        assertEquals(3, ExpiryLogic.sanitizeAlertDays(4))
        assertEquals(7, ExpiryLogic.sanitizeAlertDays(7))
    }

    private fun ms(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month, day, 12, 0, 0)
        }.timeInMillis

    @Test
    fun dataCapCycleFromFirstOfMonth() {
        val cycle = DataCapLogic.cycleFor(ms(2026, Calendar.DECEMBER, 13), 1)
        assertEquals(ms(2026, Calendar.DECEMBER, 1) - 12L * 3600_000L, cycle.startMs)
        assertEquals(ms(2027, Calendar.JANUARY, 1) - 12L * 3600_000L, cycle.endMs)
    }

    @Test
    fun dataCapCycleMidMonthAndYearBoundary() {
        val before = DataCapLogic.cycleFor(ms(2026, Calendar.DECEMBER, 10), 15)
        assertEquals(
            ms(2026, Calendar.NOVEMBER, 15) - 12L * 3600_000L, before.startMs
        )
        assertEquals(
            ms(2026, Calendar.DECEMBER, 15) - 12L * 3600_000L, before.endMs
        )
        val january = DataCapLogic.cycleFor(ms(2027, Calendar.JANUARY, 5), 15)
        assertEquals(
            ms(2026, Calendar.DECEMBER, 15) - 12L * 3600_000L, january.startMs
        )
    }

    @Test
    fun dataCapCycleStartDayClampsToShortMonth() {
        val cycle = DataCapLogic.cycleFor(ms(2027, Calendar.MARCH, 5), 31)
        // فبراير 2027 فيه 28 يوماً: تبدأ الدورة 28 فبراير وتنتهي 31 مارس
        assertEquals(
            ms(2027, Calendar.FEBRUARY, 28) - 12L * 3600_000L, cycle.startMs
        )
        assertEquals(ms(2027, Calendar.MARCH, 31) - 12L * 3600_000L, cycle.endMs)
    }

    @Test
    fun dataCapUsedBytesOnlyCountsInsideCycle() {
        val cycle = DataCapLogic.cycleFor(ms(2026, Calendar.DECEMBER, 13), 1)
        fun entry(atMs: Long, down: Long, up: Long) = UsageEntry(
            dayEpoch = UsageStatsLogic.dayEpochFor(atMs),
            profileId = "a",
            mode = UsageMode.XRAY,
            downloadBytes = down,
            uploadBytes = up
        )
        val entries = listOf(
            entry(ms(2026, Calendar.NOVEMBER, 30), 500L, 500L),
            entry(ms(2026, Calendar.DECEMBER, 2), 700L, 300L),
            entry(ms(2027, Calendar.JANUARY, 2), 900L, 100L)
        )
        assertEquals(1000L, DataCapLogic.usedBytes(entries, cycle))
    }

    @Test
    fun dataCapThresholdsAndGigabyteParsing() {
        val config = DataCapConfig(
            enabled = true,
            limitBytes = 10_000_000_000L,
            cycleStartDay = 1,
            disconnectAtLimit = false
        )
        fun statusWith(used: Long) = DataCapLogic.status(
            config,
            listOf(
                UsageEntry(
                    dayEpoch = UsageStatsLogic.dayEpochFor(
                        ms(2026, Calendar.DECEMBER, 10)
                    ),
                    profileId = "a",
                    mode = UsageMode.XRAY,
                    downloadBytes = used,
                    uploadBytes = 0L
                )
            ),
            ms(2026, Calendar.DECEMBER, 13)
        )
        val at80 = statusWith(8_000_000_000L)
        assertTrue(at80.reached80)
        assertFalse(at80.reached100)
        assertEquals(80, at80.percent)
        val at100 = statusWith(12_000_000_000L)
        assertTrue(at100.reached100)
        assertEquals(10_000_000_000L, DataCapLogic.parseGigabytes("10"))
        assertEquals(2_500_000_000L, DataCapLogic.parseGigabytes("2.5"))
        assertEquals(2_500_000_000L, DataCapLogic.parseGigabytes("2,5"))
        assertNull(DataCapLogic.parseGigabytes("0"))
        assertNull(DataCapLogic.parseGigabytes("abc"))
        assertEquals("2.5", DataCapLogic.formatGigabytes(2_500_000_000L))
        assertFalse(DataCapConfig().disconnectAtLimit)
    }

    @Test
    fun scheduleNextTriggerSameDayAndWeekWrap() {
        // 2026-12-14 اثنين
        val mondayMorning = Calendar.getInstance().apply {
            clear(); set(2026, Calendar.DECEMBER, 14, 8, 0, 0)
        }.timeInMillis
        val mondayRule = ScheduleRule(
            id = "r1", enabled = true, action = ScheduleAction.CONNECT,
            modeName = "XRAY", profileId = "p1", profileName = "p1",
            hour = 9, minute = 30,
            daysMask = 1 shl 0
        )
        val sameDay = ScheduleLogic.nextTriggerMs(mondayRule, mondayMorning)!!
        assertEquals(mondayMorning + 90L * 60_000L, sameDay)
        // بعد الموعد في نفس اليوم: الاثنين التالي
        val after = ScheduleLogic.nextTriggerMs(
            mondayRule, mondayMorning + 2L * 3600_000L
        )!!
        assertEquals(mondayMorning + 7L * 24 * 3600_000L + 90L * 60_000L, after)
        assertNull(
            ScheduleLogic.nextTriggerMs(
                mondayRule.copy(enabled = false), mondayMorning
            )
        )
        assertNull(
            ScheduleLogic.nextTriggerMs(
                mondayRule.copy(daysMask = 0), mondayMorning
            )
        )
    }

    @Test
    fun scheduleWeekdayMaskAndNearestRule() {
        // 2026-12-18 جمعة؛ قاعدة أيام العمل 9 صباحاً من الجمعة 10 صباحاً
        // تقع الاثنين التالي
        val friday = Calendar.getInstance().apply {
            clear(); set(2026, Calendar.DECEMBER, 18, 10, 0, 0)
        }.timeInMillis
        val workdays = ScheduleRule(
            id = "r2", enabled = true, action = ScheduleAction.DISCONNECT,
            hour = 9, minute = 0, daysMask = ScheduleLogic.WEEKDAYS
        )
        val next = ScheduleLogic.nextTriggerMs(workdays, friday)!!
        val calendar = Calendar.getInstance().apply { timeInMillis = next }
        assertEquals(Calendar.MONDAY, calendar.get(Calendar.DAY_OF_WEEK))
        assertEquals(21, calendar.get(Calendar.DAY_OF_MONTH))

        val tonight = workdays.copy(
            id = "r3", hour = 23, minute = 0, daysMask = ScheduleLogic.ALL_DAYS
        )
        val nearest = ScheduleLogic.nextRule(listOf(workdays, tonight), friday)!!
        assertEquals("r3", nearest.first.id)
    }

    @Test
    fun scheduleRuleJsonRoundTripAndValidation() {
        val rule = ScheduleRule(
            id = "abc", enabled = true, action = ScheduleAction.CONNECT,
            modeName = "SSH_TLS", profileId = "ssh1", profileName = "حساب مؤقت",
            hour = 21, minute = 15, daysMask = ScheduleLogic.WEEKEND
        )
        assertEquals(rule, ScheduleRule.parse(rule.toJson()))
        rule.validate()
        assertTrue(runCatching { rule.copy(profileId = "").validate() }.isFailure)
        assertTrue(runCatching { rule.copy(hour = 24).validate() }.isFailure)
        assertNull(ScheduleRule.parse("{bad json"))
        assertNull(ScheduleRule.parse("""{"id":"x","action":"NOPE"}"""))
    }
}
