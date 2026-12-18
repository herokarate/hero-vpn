package com.auravpn.app.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ShizukuLogicTest {

    @Test
    fun privateDnsCommands() {
        assertEquals(
            "settings put global private_dns_mode opportunistic",
            ShizukuLogic.privateDnsSetCommand(null)
        )
        assertEquals(
            "settings put global private_dns_specifier dns.adguard-dns.com; " +
                "settings put global private_dns_mode hostname",
            ShizukuLogic.privateDnsSetCommand("dns.adguard-dns.com")
        )
        // حقن الأوامر مرفوض: hostname غير صالح لا يصل للأمر أبداً
        for (bad in listOf("a.com; rm -rf /", "a b.com", "1.1.1.1", "-x.com", "")) {
            try {
                ShizukuLogic.privateDnsSetCommand(bad)
                fail("expected rejection for: $bad")
            } catch (expected: IllegalArgumentException) {
                // متوقع
            }
        }
    }

    @Test
    fun privateDnsParsing() {
        val host = ShizukuLogic.parsePrivateDns("hostname\ndns.google\n__EXIT__=0")
        assertTrue(host.isHostnameMode)
        assertEquals("dns.google", host.hostname)

        val auto = ShizukuLogic.parsePrivateDns("opportunistic\nnull\n__EXIT__=0")
        assertTrue(auto.isAutomatic)
        assertNull(auto.hostname)

        val unset = ShizukuLogic.parsePrivateDns("null\nnull\n__EXIT__=0")
        assertTrue(unset.isAutomatic)

        val off = ShizukuLogic.parsePrivateDns("off\ndns.google\n__EXIT__=0")
        assertTrue(off.isOff)
        assertFalse(off.isHostnameMode)
    }

    @Test
    fun alwaysOnCommandsAndParsing() {
        assertEquals(
            "settings put secure always_on_vpn_app com.auravpn.app",
            ShizukuLogic.alwaysOnSetCommand("com.auravpn.app", true)
        )
        assertTrue(
            ShizukuLogic.alwaysOnSetCommand("com.auravpn.app", false)
                .contains("always_on_vpn_lockdown 0")
        )
        assertTrue(
            ShizukuLogic.lockdownSetCommand("com.auravpn.app", true)
                .startsWith("settings put secure always_on_vpn_app")
        )
        val state = ShizukuLogic.parseAlwaysOn("com.auravpn.app\n1\n__EXIT__=0")
        assertEquals("com.auravpn.app", state.app)
        assertTrue(state.lockdown)
        val none = ShizukuLogic.parseAlwaysOn("null\n0\n__EXIT__=0")
        assertNull(none.app)
        assertFalse(none.lockdown)
    }

    @Test
    fun batteryCommand() {
        assertEquals(
            "dumpsys deviceidle whitelist +com.auravpn.app",
            ShizukuLogic.batteryWhitelistCommand("com.auravpn.app")
        )
    }

    @Test
    fun wifiSsidParsing() {
        val cmd = """
            Wifi is enabled
            WifiInfo: SSID: "Home Net", BSSID: aa:bb:cc:dd:ee:ff, MAC: 02:00:00:00:00:00
            __EXIT__=0
        """.trimIndent()
        assertEquals("Home Net", ShizukuLogic.parseCmdWifiSsid(cmd))
        assertNull(
            ShizukuLogic.parseCmdWifiSsid("WifiInfo: SSID: <unknown ssid>\n__EXIT__=0")
        )
        assertNull(ShizukuLogic.parseCmdWifiSsid("Wifi is disabled\n__EXIT__=0"))

        val dumpsys = "mWifiInfo SSID: \"Cafe, 5G\", BSSID: 11:22\n__EXIT__=0"
        assertEquals("Cafe, 5G", ShizukuLogic.parseDumpsysWifiSsid(dumpsys))
    }

    @Test
    fun splitExit() {
        assertEquals("out" to 0, ShizukuLogic.splitExit("out\n__EXIT__=0"))
        assertEquals("err" to 1, ShizukuLogic.splitExit("err\n__EXIT__=1"))
        assertEquals("raw" to -1, ShizukuLogic.splitExit("raw"))
    }

    @Test
    fun providersAreValidHostnames() {
        for ((_, host) in ShizukuLogic.PRIVATE_DNS_PROVIDERS) {
            // لا يرمي: كل الخوادم المعروفة صالحة للتعيين
            ShizukuLogic.privateDnsSetCommand(host)
        }
        assertEquals(4, ShizukuLogic.PRIVATE_DNS_PROVIDERS.size)
    }

    @Test
    fun packCommandsAreSanitized() {
        assertEquals(
            "cmd netpolicy add restrict-background-whitelist 10245",
            ShizukuLogic.dataSaverWhitelistCommand(10245, true)
        )
        assertEquals(
            setOf(10245, 1000),
            ShizukuLogic.parseUidList("10245 1000\n__EXIT__=0")
        )
        assertTrue(ShizukuLogic.parseDataSaverOn("true\n__EXIT__=0"))
        assertFalse(ShizukuLogic.parseDataSaverOn("false\n__EXIT__=0"))
        val restrict = ShizukuLogic.restrictBackgroundCommand(
            "com.example.app", 10123, true
        )
        assertTrue("restrict-background-blacklist 10123" in restrict)
        assertTrue("RUN_ANY_IN_BACKGROUND ignore" in restrict)
        var threw = false
        try {
            ShizukuLogic.restrictBackgroundCommand("com.example;rm", 1, true)
        } catch (e: IllegalArgumentException) { threw = true }
        assertTrue(threw)
        threw = false
        try {
            ShizukuLogic.startSoftApCommand("Hero;reboot", "password1")
        } catch (e: IllegalArgumentException) { threw = true }
        assertTrue(threw)
        assertEquals(
            "cmd wifi start-softap HeroVPN wpa2 pass-word1",
            ShizukuLogic.startSoftApCommand("HeroVPN", "pass-word1")
        )
    }

    @Test
    fun netstatsParsingAggregatesRecentBuckets() {
        val out = """
            ident=[{type=WIFI, metered=false}] uid=10245 set=DEFAULT tag=0x0
              NetworkStatsHistory: bucketDuration=3600
                st=1000 rb=100 rp=1 tb=50 tp=1 op=0
                st=2000 rb=300 rp=1 tb=70 tp=1 op=0
            ident=[{type=MOBILE, metered=true}] uid=10111 set=ALL tag=0x0
                st=2000 rb=10 rp=1 tb=5 tp=1 op=0
            __EXIT__=0
        """.trimIndent()
        val usage = ShizukuLogic.parseNetstats(out, sinceEpochSec = 1500)
        assertEquals(2, usage.size)
        assertEquals(10245, usage[0].uid)
        assertEquals(370L, usage[0].totalBytes)
        assertEquals(15L, usage[1].totalBytes)
    }

    @Test
    fun dnsRuleAndGuardLogic() {
        val pack = com.auravpn.app.data.ShizukuPackSettings(
            dnsByNetwork = true,
            wifiDnsHost = "dns.adguard-dns.com",
            cellularDnsHost = "one.one.one.one",
            dnsRevertOnDisconnect = true,
            killSwitchGuard = true,
            expectedAlwaysOn = true,
            expectedLockdown = true
        )
        assertEquals(
            "dns.adguard-dns.com",
            com.auravpn.app.data.PrivateDnsRule.desiredHost(
                pack, com.auravpn.app.data.PrivateDnsRule.Kind.WIFI, true
            )
        )
        assertEquals(
            "one.one.one.one",
            com.auravpn.app.data.PrivateDnsRule.desiredHost(
                pack, com.auravpn.app.data.PrivateDnsRule.Kind.CELLULAR, true
            )
        )
        assertEquals(
            "",
            com.auravpn.app.data.PrivateDnsRule.desiredHost(
                pack, com.auravpn.app.data.PrivateDnsRule.Kind.WIFI, false
            )
        )
        assertEquals(
            com.auravpn.app.data.KillSwitchGuard.Verdict.OK,
            com.auravpn.app.data.KillSwitchGuard.verdict(pack, true, true)
        )
        assertEquals(
            com.auravpn.app.data.KillSwitchGuard.Verdict.TAMPERED,
            com.auravpn.app.data.KillSwitchGuard.verdict(pack, true, false)
        )
        assertEquals(
            com.auravpn.app.data.KillSwitchGuard.Verdict.OK,
            com.auravpn.app.data.KillSwitchGuard.verdict(
                pack.copy(expectedAlwaysOn = false, expectedLockdown = false),
                false, false
            )
        )
    }
}
