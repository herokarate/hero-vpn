package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * اختبارات تصدير بروفايل واحد كملف مستقل وإعادة استيراده
 * (round-trip) لكل بروتوكول، ببيانات وهمية محلية فقط.
 */
class ProfileExportTest {

    private val uuid = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun safeFileNameSanitizes() {
        assertEquals("My-Server.txt", ProfileExporter.safeFileName("My Server", "txt"))
        assertEquals("سيرفري.json", ProfileExporter.safeFileName("سيرفري", ".json"))
        assertEquals(
            "hero-vpn-profile.txt",
            ProfileExporter.safeFileName("../../", "txt")
        )
        assertFalse(ProfileExporter.safeFileName("a/b\\c:d", "ovpn").contains("/"))
        assertFalse(ProfileExporter.safeFileName("a/b\\c:d", "ovpn").contains("\\"))
    }


    @Test
    fun xrayExportRoundTrip() {
        val raw = "vless://$uuid@reality.example.com:443" +
            "?encryption=none&security=reality&sni=www.example.com" +
            "&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=abcd#My%20Server"
        val profile = XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
        val file = ProfileExporter.xray(profile)
        assertTrue(file.fileName.endsWith(".txt"))
        // إعادة الاستيراد من محتوى الملف
        val reimported = XrayLinkParser.parse(file.content.trim())
        assertEquals("reality.example.com", reimported.host)
        assertEquals(profile.link, ProfileExporter.xrayLinkText(profile))
    }

    @Test
    fun tuicExportRoundTrip() {
        val raw = "tuic://$uuid:secret-pass@example.com:443" +
            "?congestion_control=bbr&sni=cdn.example.com#TUIC%20One"
        val profile = XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
        val file = ProfileExporter.xray(profile)
        val reimported = XrayLinkParser.parse(file.content.trim())
        assertEquals(XrayProtocol.TUIC, reimported.protocol)
        assertEquals("example.com", reimported.host)
    }

    @Test
    fun sshExportRoundTrip() {
        val original = SshProfile(
            id = "export-test-id",
            name = "سيرفر TLS",
            host = "203.0.113.9",
            sshPort = 2222,
            tlsEnabled = true,
            tlsPort = 443,
            sni = "example.org",
            connectionMethod = SshConnectionMethod.SNI,
            username = "hero",
            password = "test-password",
            dns = listOf("1.1.1.1", "9.9.9.9")
        )
        val file = ProfileExporter.ssh(original)
        assertTrue(file.fileName.endsWith(".json"))
        assertEquals("application/json", file.mimeType)
        // JSON منسّق قابل للقراءة وإعادة الاستيراد كما هو
        assertTrue(file.content.contains("\n  \"host\":"))
        val restored = SshProfile.parse(file.content)
        assertEquals(original, restored)
    }

    private fun ovpnConfig(): String = """
        client
        dev tun
        proto udp
        remote vpn.example.com 1194
        nobind
        remote-cert-tls server
        auth-user-pass
        cipher AES-256-GCM
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUQ2VydGlmaWNhdGVQbGFjZWhvbGRlcg==
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    @Test
    fun openVpnExportWithoutCredentialsByDefault() {
        val profile = OpenVpnProfile(
            id = "ovpn-1",
            name = "My OVPN",
            config = ovpnConfig(),
            username = "hero-user",
            password = "super-secret-pass"
        )
        assertTrue(ProfileExporter.openVpnHasCredentials(profile))
        val file = ProfileExporter.openVpn(profile, includeCredentials = false)
        assertEquals("My-OVPN.ovpn", file.fileName)
        assertFalse(file.content.contains("super-secret-pass"))
        assertFalse(file.content.contains("hero-user"))
        assertFalse(file.content.contains("<auth-user-pass>"))
        // إعادة الاستيراد تعمل وتطلب بيانات الدخول من المستقبِل
        val reimported = OpenVpnProfile.fromConfig("copy", file.content)
        assertEquals("vpn.example.com", reimported.parsed().remoteHost)
        assertTrue(reimported.parsed().needsUsernamePassword)
        assertEquals("", reimported.username)
        assertEquals("", reimported.password)
    }

    @Test
    fun openVpnExportWithCredentialsRoundTrip() {
        val profile = OpenVpnProfile(
            id = "ovpn-2",
            name = "My OVPN",
            config = ovpnConfig(),
            username = "hero-user",
            password = "super-secret-pass"
        )
        val file = ProfileExporter.openVpn(profile, includeCredentials = true)
        assertTrue(file.content.contains("<auth-user-pass>"))
        // إعادة الاستيراد تنقل البيانات لحقليها وتزيلها من نص الـ config
        val reimported = OpenVpnProfile.fromConfig("copy", file.content)
        assertEquals("hero-user", reimported.username)
        assertEquals("super-secret-pass", reimported.password)
        assertFalse(reimported.config.contains("super-secret-pass"))
        assertFalse(reimported.config.contains("<auth-user-pass>"))
        // والتصدير من جديد بلا تضمين لا يسرّبها
        val again = ProfileExporter.openVpn(reimported, includeCredentials = false)
        assertFalse(again.content.contains("super-secret-pass"))
    }

    @Test
    fun openVpnInlineCredentialsInImportedFileAreExtracted() {
        val withInline = ovpnConfig() +
            "\n<auth-user-pass>\ninline-user\ninline-pass\n</auth-user-pass>\n"
        val profile = OpenVpnProfile.fromConfig("inline", withInline)
        assertEquals("inline-user", profile.username)
        assertEquals("inline-pass", profile.password)
        assertFalse(profile.config.contains("inline-pass"))
    }
}
