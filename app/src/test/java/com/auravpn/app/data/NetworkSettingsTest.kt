package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSettingsTest {

    // ---------- isValidIpv4 ----------

    @Test
    fun validIpv4() {
        for (ip in listOf("1.1.1.1", "0.0.0.0", "255.255.255.255", "94.140.14.14", "8.8.4.4")) {
            assertTrue(ip, isValidIpv4(ip))
        }
    }

    @Test
    fun invalidIpv4() {
        for (ip in listOf(
            "", "1.1.1", "1.1.1.1.1", "256.1.1.1", "1.1.1.256", "01.1.1.1",
            "1.1.1.01", " 1.1.1.1", "1.1.1.1 ", "1..1.1", "a.b.c.d",
            "1.1.1.-1", "1.1.1.+1", "::1", "1.1.1.1/32", "1234.1.1.1"
        )) {
            assertFalse(ip, isValidIpv4(ip))
        }
    }

    // ---------- effectiveDnsServers ----------

    @Test
    fun dnsProviders() {
        assertEquals(emptyList<String>(), effectiveDnsServers(DnsProvider.PROFILE, "1.2.3.4", ""))
        assertEquals(
            listOf("1.1.1.1", "1.0.0.1"),
            effectiveDnsServers(DnsProvider.CLOUDFLARE, "", "")
        )
        assertEquals(
            listOf("8.8.8.8", "8.8.4.4"),
            effectiveDnsServers(DnsProvider.GOOGLE, "", "")
        )
        assertEquals(
            listOf("9.9.9.9", "149.112.112.112"),
            effectiveDnsServers(DnsProvider.QUAD9, "", "")
        )
        assertEquals(
            listOf("94.140.14.14", "94.140.15.15"),
            effectiveDnsServers(DnsProvider.ADGUARD, "", "")
        )
    }

    @Test
    fun dnsCustomKeepsOnlyValid() {
        assertEquals(
            listOf("1.2.3.4", "5.6.7.8"),
            effectiveDnsServers(DnsProvider.CUSTOM, " 1.2.3.4 ", "5.6.7.8")
        )
        assertEquals(
            listOf("1.2.3.4"),
            effectiveDnsServers(DnsProvider.CUSTOM, "1.2.3.4", "999.1.1.1")
        )
        assertEquals(
            listOf("5.6.7.8"),
            effectiveDnsServers(DnsProvider.CUSTOM, "not-an-ip", "5.6.7.8")
        )
        assertEquals(
            emptyList<String>(),
            effectiveDnsServers(DnsProvider.CUSTOM, "", "")
        )
        // تكرار يُزال مع حفظ الترتيب
        assertEquals(
            listOf("1.2.3.4"),
            effectiveDnsServers(DnsProvider.CUSTOM, "1.2.3.4", "1.2.3.4")
        )
    }

    // ---------- effectiveMtu ----------

    @Test
    fun mtuModes() {
        assertNull(effectiveMtu(MtuMode.AUTO, 1400))
        assertEquals(1280, effectiveMtu(MtuMode.DEFAULT_1280, 1400))
        assertEquals(1400, effectiveMtu(MtuMode.CUSTOM, 1400))
        assertEquals(576, effectiveMtu(MtuMode.CUSTOM, 100))
        assertEquals(576, effectiveMtu(MtuMode.CUSTOM, 576))
        assertEquals(1500, effectiveMtu(MtuMode.CUSTOM, 9000))
        assertEquals(1500, effectiveMtu(MtuMode.CUSTOM, 1500))
    }

    @Test
    fun companionDelegatesMatchTopLevel() {
        assertEquals(
            effectiveDnsServers(DnsProvider.QUAD9, "", ""),
            AppSettings.effectiveDnsServers(DnsProvider.QUAD9, "", "")
        )
        assertTrue(AppSettings.isValidIpv4("1.1.1.1"))
        assertEquals(1280, AppSettings.effectiveMtu(MtuMode.DEFAULT_1280, 0))
    }
}
