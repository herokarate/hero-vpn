package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsTest {

    private val own = "com.auravpn.app"




    @Test
    fun splitAllowedDisallowed() {
        val exclude = SplitTunnelConfig(SplitMode.EXCLUDE, setOf("com.bank.app"))
        assertEquals(setOf(own, "com.bank.app"), exclude.disallowed(own))
        assertTrue(exclude.allowed(own).isEmpty())
        val only = SplitTunnelConfig(SplitMode.ONLY, setOf("com.chat.app", own))
        assertEquals(setOf("com.chat.app"), only.allowed(own))
        assertTrue(SplitTunnelConfig().allowed(own).isEmpty())
    }

    @Test
    fun invalidPackagesAreDropped() {
        val cfg = SplitTunnelConfig(
            SplitMode.EXCLUDE,
            setOf("com.ok.app", "not a package", "single", "com.bad-pkg.app")
        )
        assertEquals(setOf("com.ok.app"), cfg.sanitized(own).packages)
    }

    @Test
    fun reconnectBackoffIsBounded() {
        assertEquals(2_000L, ReconnectPolicy.delayForAttempt(1))
        assertEquals(60_000L, ReconnectPolicy.delayForAttempt(ReconnectPolicy.MAX_ATTEMPTS))
        assertNull(ReconnectPolicy.delayForAttempt(ReconnectPolicy.MAX_ATTEMPTS + 1))
        assertNull(ReconnectPolicy.delayForAttempt(0))
        assertTrue(ReconnectPolicy.shouldRetry(1))
        assertFalse(ReconnectPolicy.shouldRetry(ReconnectPolicy.MAX_ATTEMPTS + 1))
    }

    @Test
    fun qrClassification() {
        assertTrue(
            QrPayloadClassifier.classify("vless://uuid@example.com:443#x")
                is QrPayload.XrayLink
        )
        assertTrue(
            QrPayloadClassifier.classify("vmess://eyJ2IjoiMiJ9") is QrPayload.XrayLink
        )
        assertTrue(
            QrPayloadClassifier.classify(
                """{"type":"hero-ssh-tls","host":"h","username":"u"}"""
            ) is QrPayload.SshJson
        )
        // WireGuard أُزيل في 1.15.0: configه لم يعد معروفاً
        assertTrue(
            QrPayloadClassifier.classify("[Interface]\nPrivateKey = x\n[Peer]\n")
                is QrPayload.Unknown
        )
        assertTrue(
            QrPayloadClassifier.classify("https://example.com") is QrPayload.Unknown
        )
        assertTrue(QrPayloadClassifier.classify("  ") is QrPayload.Unknown)
    }
}
