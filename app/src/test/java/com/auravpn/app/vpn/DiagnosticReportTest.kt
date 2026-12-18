package com.auravpn.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportTest {

    private val network = Diagnostics.NetworkSnapshot(
        transport = "wifi", validated = true, metered = false, vpnTransport = false
    )

    @Test
    fun reportRedactsAddressesHostsAndCredentialsButKeepsStages() {
        val report = Diagnostics.buildReport(
            appVersion = "1.15.0",
            androidRelease = "14",
            androidSdk = 34,
            deviceModel = "Google Pixel",
            tunnelState = "ERROR",
            network = network,
            logLines = listOf(
                "12:00:01 [OpenVPN] RESOLVE vpn.secret-host.example:1194",
                "12:00:02 [TLS/SSH] SNI used: hidden.sni-name.eg",
                "12:00:03 [Xray] error connecting to 203.0.113.7:443 password=hunter2",
                "12:00:04 [OpenVPN] AUTH_FAILED user@198.51.100.9 mail me@example.org",
                "12:00:05 [Xray] vless://550e8400-e29b-41d4-a716-446655440000@host.example:8443"
            ),
            generatedAt = "2026-12-17 22:30:00"
        )
        // لا عناوين ولا مضيفين ولا بيانات اعتماد
        for (leak in listOf(
            "secret-host", "sni-name", "203.0.113.7", "198.51.100.9",
            "hunter2", "me@example.org", "550e8400", "host.example", "user@"
        )) {
            assertFalse("leaked: $leak", report.contains(leak))
        }
        // المراحل والبورتات والوقت تبقى مفيدة
        assertTrue(report.contains("RESOLVE"))
        assertTrue(report.contains("1194"))
        assertTrue(report.contains("AUTH_FAILED"))
        assertTrue(report.contains("12:00:03"))
        assertTrue(report.contains("Hero VPN 1.15.0"))
        assertTrue(report.contains("ERROR"))
        assertTrue(report.contains("wifi"))
    }

    @Test
    fun errorLinesKeepsLastErrorsInOrder() {
        val lines = listOf(
            "start", "error one", "ok", "AUTH_FAILED", "connected", "timeout here"
        )
        assertEquals(
            listOf("error one", "AUTH_FAILED", "timeout here"),
            Diagnostics.errorLines(lines)
        )
        assertEquals(
            listOf("AUTH_FAILED", "timeout here"),
            Diagnostics.errorLines(lines, max = 2)
        )
    }

    @Test
    fun emptyLogReportStillBuilds() {
        val report = Diagnostics.buildReport(
            appVersion = "1.15.0",
            androidRelease = "14",
            androidSdk = 34,
            deviceModel = "Pixel",
            tunnelState = "IDLE",
            network = network,
            logLines = emptyList(),
            generatedAt = "2026-12-17 22:30:00"
        )
        assertTrue(report.contains("No errors recorded"))
        assertTrue(report.contains("No log yet"))
    }
}
