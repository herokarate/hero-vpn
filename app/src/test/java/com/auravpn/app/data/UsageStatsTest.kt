package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** اختبار منطق إحصائيات الاستهلاك النقي، دون Android ولا شبكة. */
class UsageStatsTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val cairo: TimeZone = TimeZone.getTimeZone("Africa/Cairo")

    private fun entry(
        day: Long,
        profile: String = "p1",
        mode: UsageMode = UsageMode.XRAY,
        down: Long = 100,
        up: Long = 10
    ) = UsageEntry(day, profile, mode, down, up)

    @Test
    fun `day epoch respects local timezone boundary`() {
        // 2026-01-15T22:30Z = 2026-01-16 00:30 في القاهرة (UTC+2 شتاءً)
        val calendar = Calendar.getInstance(utc).apply {
            set(2026, Calendar.JANUARY, 15, 22, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val ts = calendar.timeInMillis
        val utcDay = UsageStatsLogic.dayEpochFor(ts, utc)
        val cairoDay = UsageStatsLogic.dayEpochFor(ts, cairo)
        assertEquals(utcDay + 1, cairoDay)
        assertEquals("2026-01-15", UsageStatsLogic.dayLabel(utcDay, utc))
        assertEquals("2026-01-16", UsageStatsLogic.dayLabel(cairoDay, cairo))
    }

    @Test
    fun `day start round trips through day epoch`() {
        val day = UsageStatsLogic.dayEpochFor(1_800_000_000_000L, cairo)
        val start = UsageStatsLogic.dayStartMs(day, cairo)
        assertEquals(day, UsageStatsLogic.dayEpochFor(start, cairo))
        assertEquals(day - 1, UsageStatsLogic.dayEpochFor(start - 1, cairo))
        assertEquals(day, UsageStatsLogic.dayEpochFor(start + 3_600_000L, cairo))
    }

    @Test
    fun `merge sums duplicates and drops junk`() {
        val merged = UsageStatsLogic.merge(
            listOf(
                entry(day = 10, down = 100, up = 5),
                entry(day = 10, down = 50, up = 5),
                entry(day = 10, profile = "  ", down = 999),
                entry(day = 11, down = -20, up = 30), // سالب يُصفَّر لا يُنقص
                entry(day = 12, down = 0, up = 0) // صفر كلي يُحذف
            )
        )
        assertEquals(2, merged.size)
        assertEquals(150L, merged[0].downloadBytes)
        assertEquals(10L, merged[0].uploadBytes)
        assertEquals(0L, merged[1].downloadBytes)
        assertEquals(30L, merged[1].uploadBytes)
    }

    @Test
    fun `add delta accumulates and ignores non positive`() {
        var entries = emptyList<UsageEntry>()
        entries = UsageStatsLogic.addDelta(entries, 5, "a", UsageMode.SSH_TLS, 1000, 100)
        entries = UsageStatsLogic.addDelta(entries, 5, "a", UsageMode.SSH_TLS, 500, 0)
        entries = UsageStatsLogic.addDelta(entries, 5, "a", UsageMode.SSH_TLS, 0, 0)
        entries = UsageStatsLogic.addDelta(entries, 5, "a", UsageMode.SSH_TLS, -9, -9)
        assertEquals(1, entries.size)
        assertEquals(1500L, entries[0].downloadBytes)
        assertEquals(100L, entries[0].uploadBytes)
    }

    @Test
    fun `prune keeps retention window including today and future`() {
        val today = 100L
        val entries = listOf(
            entry(day = today - 30), // أقدم من نافذة 30 يوماً
            entry(day = today - 29), // أول يوم داخل النافذة
            entry(day = today),
            entry(day = today + 2) // انحراف ساعة: يُبقى
        )
        val pruned = UsageStatsLogic.prune(entries, today, retentionDays = 30)
        assertEquals(
            listOf(today - 29, today, today + 2),
            pruned.map { it.dayEpoch }
        )
    }

    @Test
    fun `summarize fills empty days and ranks profiles`() {
        val today = 50L
        val entries = listOf(
            entry(day = today, profile = "big", down = 900, up = 100),
            entry(day = today - 2, profile = "small", mode = UsageMode.SSH_TLS, down = 10, up = 0),
            entry(day = today - 2, profile = "big", down = 100, up = 0),
            entry(day = today - 40, profile = "old", down = 9999, up = 9999)
        )
        val summary = UsageStatsLogic.summarize(entries, today, days = 30)
        assertEquals(30, summary.perDay.size)
        assertEquals(today - 29, summary.fromDayEpoch)
        assertEquals(today, summary.toDayEpoch)
        assertEquals(1010L, summary.totalDownloadBytes)
        assertEquals(100L, summary.totalUploadBytes)
        // يوم بلا استهلاك داخل السلسلة يظهر صفراً لا يختفي
        val emptyDay = summary.perDay.first { it.dayEpoch == today - 1 }
        assertEquals(0L, emptyDay.totalBytes)
        assertEquals(listOf("big", "small"), summary.perProfile.map { it.profileId })
        assertEquals(1100L, summary.perProfile[0].totalBytes)
        assertEquals(1000L, summary.perMode[UsageMode.XRAY]?.downloadBytes)
        assertEquals(100L, summary.perMode[UsageMode.XRAY]?.uploadBytes)
        assertTrue(summary.perMode.containsKey(UsageMode.SSH_TLS))
    }

    @Test
    fun `encode decode round trips hostile profile ids`() {
        val entries = listOf(
            entry(day = 7, profile = "a;b,c|d=e", down = 123, up = 45),
            entry(day = 8, profile = "بروفايل ألمانيا %", mode = UsageMode.OPENVPN, down = 1, up = 2),
            entry(day = 8, profile = "plain-1.2_x", mode = UsageMode.SSH_TLS, down = 3, up = 4)
        )
        val encoded = UsageStatsLogic.encode(entries)
        assertEquals(UsageStatsLogic.merge(entries), UsageStatsLogic.decode(encoded))
    }

    @Test
    fun `decode tolerates corruption`() {
        assertEquals(emptyList<UsageEntry>(), UsageStatsLogic.decode(null))
        assertEquals(emptyList<UsageEntry>(), UsageStatsLogic.decode(""))
        assertEquals(emptyList<UsageEntry>(), UsageStatsLogic.decode("garbage;;1,2,3"))
        // أكواد WireGuard=0 وAmneziaWG=4 القديمة تُتخطى ولا تنزاح البقية
        val mixed = "10,2,p1,100,10;broken;11,99,p2,5,5;12,0,oldwg,5,5;13,4,oldawg,5,5"
        val decoded = UsageStatsLogic.decode(mixed)
        assertEquals(1, decoded.size)
        assertEquals("p1", decoded[0].profileId)
        assertEquals(UsageMode.XRAY, decoded[0].mode)
    }

    @Test
    fun `sanitized rejects blank profile and zero totals`() {
        assertNull(UsageStatsLogic.sanitized(entry(day = 1, profile = " ")))
        assertNull(UsageStatsLogic.sanitized(entry(day = 1, down = 0, up = 0)))
        assertNull(UsageStatsLogic.sanitized(entry(day = 1, down = -5, up = -5)))
    }
}
