package com.auravpn.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبار منطق قواعد الشبكة النقي دون أندرويد. */
class NetworkRulesTest {

    private val allOn = NetworkRulesConfig(
        autoConnectOnCellular = true,
        autoConnectOnUntrustedWifi = true,
        disconnectOnTrustedWifi = true,
        trustedSsids = setOf("HomeWifi")
    )

    @Test
    fun `disabled rules never act`() {
        val off = NetworkRulesConfig()
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(off, NetworkSnapshot(NetworkKind.CELLULAR), false).action
        )
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(
                off, NetworkSnapshot(NetworkKind.WIFI, "Cafe"), false
            ).action
        )
    }

    @Test
    fun `cellular connects only when enabled and disconnected`() {
        val snap = NetworkSnapshot(NetworkKind.CELLULAR)
        assertEquals(
            RuleDecision(RuleAction.CONNECT, RuleReason.CELLULAR),
            decideNetworkRule(allOn, snap, tunnelActive = false)
        )
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(allOn, snap, tunnelActive = true).action
        )
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(
                allOn.copy(autoConnectOnCellular = false), snap, false
            ).action
        )
    }

    @Test
    fun `untrusted and unknown wifi connect, never disconnect`() {
        assertEquals(
            RuleDecision(RuleAction.CONNECT, RuleReason.UNTRUSTED_WIFI),
            decideNetworkRule(
                allOn, NetworkSnapshot(NetworkKind.WIFI, "Cafe"), false
            )
        )
        // SSID غير معروف (بلا إذن موقع): يُعامل كغير موثوق احتياطاً
        assertEquals(
            RuleDecision(RuleAction.CONNECT, RuleReason.UNKNOWN_SSID_WIFI),
            decideNetworkRule(allOn, NetworkSnapshot(NetworkKind.WIFI, null), false)
        )
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(
                allOn, NetworkSnapshot(NetworkKind.WIFI, "Cafe"), true
            ).action
        )
    }

    @Test
    fun `trusted wifi never auto-connects and disconnects when enabled`() {
        val home = NetworkSnapshot(NetworkKind.WIFI, "HomeWifi")
        assertEquals(
            RuleDecision(RuleAction.DISCONNECT, RuleReason.TRUSTED_WIFI),
            decideNetworkRule(allOn, home, tunnelActive = true)
        )
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(allOn, home, tunnelActive = false).action
        )
        // فصل معطّل: يبقى الاتصال القائم، ولا اتصال تلقائي جديد
        val keep = allOn.copy(disconnectOnTrustedWifi = false)
        assertEquals(
            RuleDecision(RuleAction.NONE, RuleReason.TRUSTED_WIFI_KEEP),
            decideNetworkRule(keep, home, tunnelActive = true)
        )
        assertEquals(
            RuleAction.NONE,
            decideNetworkRule(keep, home, tunnelActive = false).action
        )
        // SSID حساس لحالة الأحرف
        assertEquals(
            RuleAction.CONNECT,
            decideNetworkRule(
                allOn, NetworkSnapshot(NetworkKind.WIFI, "homewifi"), false
            ).action
        )
    }

    @Test
    fun `ethernet other and no network have no rule`() {
        for (kind in listOf(NetworkKind.ETHERNET, NetworkKind.OTHER, NetworkKind.NONE)) {
            assertEquals(
                RuleAction.NONE,
                decideNetworkRule(allOn, NetworkSnapshot(kind), false).action
            )
            assertEquals(
                RuleAction.NONE,
                decideNetworkRule(allOn, NetworkSnapshot(kind), true).action
            )
        }
    }

    @Test
    fun `normalize ssid strips quotes and unknown markers`() {
        assertEquals("HomeWifi", normalizeSsid("\"HomeWifi\""))
        assertEquals("Home Wifi", normalizeSsid("  Home Wifi  "))
        assertNull(normalizeSsid("<unknown ssid>"))
        assertNull(normalizeSsid("\"<unknown ssid>\""))
        assertNull(normalizeSsid("0x"))
        assertNull(normalizeSsid(""))
        assertNull(normalizeSsid(null))
    }

    @Test
    fun `sanitize trusted ssids dedupes caps and drops invalid`() {
        val clean = sanitizeTrustedSsids(
            listOf(" B ", "\"A\"", "A", "", "<unknown ssid>", "x".repeat(33))
        )
        assertEquals(setOf("A", "B"), clean)
        val many = sanitizeTrustedSsids((1..30).map { "net$it" })
        assertEquals(MAX_TRUSTED_SSIDS, many.size)
    }

    @Test
    fun `gate suppresses same decision on same network, allows change`() {
        val gate = RuleGate(suppressMs = 60_000L)
        val cafe = NetworkSnapshot(NetworkKind.WIFI, "Cafe")
        val connect = RuleDecision(RuleAction.CONNECT, RuleReason.UNTRUSTED_WIFI)
        assertTrue(gate.shouldApply(connect, cafe, nowMs = 0L))
        // تكرار فوري على الشبكة نفسها: محظور (لا حلقة إعادة اتصال)
        assertFalse(gate.shouldApply(connect, cafe, nowMs = 10_000L))
        // شبكة أخرى: يمر
        assertTrue(
            gate.shouldApply(
                connect, NetworkSnapshot(NetworkKind.WIFI, "Airport"), 10_000L
            )
        )
        // بعد انقضاء مدة الحظر على الشبكة نفسها: يمر
        assertTrue(
            gate.shouldApply(
                connect, NetworkSnapshot(NetworkKind.WIFI, "Airport"), 80_000L
            )
        )
        // NONE لا يمر أبداً ولا يلوث البوابة
        assertFalse(
            gate.shouldApply(
                RuleDecision(RuleAction.NONE, RuleReason.DISABLED), cafe, 90_000L
            )
        )
        gate.reset()
        assertTrue(gate.shouldApply(connect, cafe, nowMs = 91_000L))
    }
}
