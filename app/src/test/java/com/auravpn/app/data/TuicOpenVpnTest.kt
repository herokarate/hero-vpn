package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TuicOpenVpnTest {

    private val uuid = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun tuicFullLinkParses() {
        val link = XrayLinkParser.parse(
            "tuic://$uuid:secret-pass@example.com:443" +
                "?congestion_control=bbr&udp_relay_mode=native&alpn=h3" +
                "&sni=cdn.example.com#My%20Server"
        )
        assertEquals(XrayProtocol.TUIC, link.protocol)
        assertEquals("My Server", link.name)
        assertEquals("example.com", link.host)
        assertEquals(443, link.port)
        assertEquals(uuid, link.credential)
        assertEquals("secret-pass", link.tuicPassword)
        assertEquals("bbr", link.congestionControl)
        assertEquals("native", link.udpRelayMode)
        assertEquals("cdn.example.com", link.sni)
        assertEquals(listOf("h3"), link.alpn)
        assertFalse(link.allowInsecure)
    }

    @Test
    fun tuicDefaultsAndInsecureWarning() {
        val link = XrayLinkParser.parse(
            "tuic://$uuid:pw@[2001:db8::1]:8443?allow_insecure=1&congestion-controller=new-reno"
        )
        assertEquals("2001:db8::1", link.host)
        assertEquals(8443, link.port)
        assertEquals("new_reno", link.congestionControl)
        assertEquals("native", link.udpRelayMode)
        assertTrue(link.allowInsecure)
        assertTrue(link.summary.contains("بلا تحقق شهادة"))
    }

    @Test
    fun tuicRejectsBadLinks() {
        val bad = listOf(
            "tuic://not-a-uuid:pw@example.com:443",
            "tuic://$uuid@example.com:443",
            "tuic://$uuid:@example.com:443",
            "tuic://$uuid:pw@example.com:99999",
            "tuic://$uuid:pw@example.com:443?congestion_control=westwood",
            "tuic://$uuid:pw@example.com:443?udp_relay_mode=gre"
        )
        for (raw in bad) {
            try {
                XrayLinkParser.parse(raw)
                fail("كان يجب رفض الرابط")
            } catch (expected: IllegalArgumentException) {
                assertFalse(expected.message!!.contains("pw@"))
            }
        }
    }

    @Test
    fun tuicInParseManyAndQr() {
        val result = XrayLinkParser.parseMany(
            "tuic://$uuid:pw@example.com:443#one\n" +
                "hysteria2://auth@example.com:443#two"
        )
        assertEquals(2, result.links.size)
        assertEquals(0, result.failedCount)
        assertTrue(
            QrPayloadClassifier.classify("tuic://$uuid:pw@example.com:443")
                is QrPayload.XrayLink
        )
    }

    private fun ovpn(extra: String = ""): String = """
        client
        dev tun
        proto udp
        remote vpn.example.com 1194
        resolv-retry infinite
        nobind
        persist-key
        persist-tun
        remote-cert-tls server
        auth-user-pass
        cipher AES-256-GCM
        verb 3
        $extra
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUQ2VydGlmaWNhdGVQbGFjZWhvbGRlcg==
        -----END CERTIFICATE-----
        </ca>
        <tls-crypt>
        -----BEGIN OpenVPN Static key V1-----
        0123456789abcdef0123456789abcdef
        -----END OpenVPN Static key V1-----
        </tls-crypt>
    """.trimIndent()

    @Test
    fun openVpnConfigParses() {
        val info = OpenVpnConfigParser.parse(ovpn())
        assertEquals("vpn.example.com", info.remoteHost)
        assertEquals(1194, info.remotePort)
        assertEquals("udp", info.protocol)
        assertTrue(info.needsUsernamePassword)
        assertTrue(info.hasInlineCa)
    }

    @Test
    fun openVpnTcpRemotePortAndProto() {
        val info = OpenVpnConfigParser.parse(
            ovpn().replace("proto udp", "proto tcp-client")
                .replace("remote vpn.example.com 1194", "remote 203.0.113.7 443 tcp")
        )
        assertEquals("203.0.113.7", info.remoteHost)
        assertEquals(443, info.remotePort)
        assertEquals("tcp", info.protocol)
    }

    @Test
    fun openVpnRejectsUnsafeAndIncomplete() {
        val bad = listOf(
            ovpn("script-security 2\nup /tmp/evil.sh"),
            ovpn("plugin /tmp/evil.so"),
            ovpn().replace("<ca>", "ca ca.crt\n<ca>"),
            ovpn().replace("dev tun", "dev tap"),
            ovpn().substringBefore("<ca>"),
            "not an ovpn file at all"
        )
        for (raw in bad) {
            try {
                OpenVpnConfigParser.parse(raw)
                fail("كان يجب رفض الملف")
            } catch (expected: IllegalArgumentException) {
                // رسائل عربية آمنة بلا قيم من الملف
                assertFalse(expected.message!!.contains("evil"))
            }
        }
    }

    @Test
    fun openVpnProfileJsonRoundTrip() {
        val profile = OpenVpnProfile.fromConfig("", ovpn())
            .copy(username = "user", password = "pass")
        val restored = OpenVpnProfile.parse(profile.toJson())
        assertEquals(profile.id, restored.id)
        assertEquals(profile.name, restored.name)
        assertEquals("user", restored.username)
        assertEquals("pass", restored.password)
        assertTrue(restored.summary.startsWith("OpenVPN"))
    }
    @Test
    fun openVpnAcceptsConnectionPullDevTypeAndAuthFile() {
        val raw = ovpn()
            .replace("client\n", "pull\n")
            .replace("dev tun", "dev-type tun")
            .replace("remote vpn.example.com 1194",
                "<connection>\nremote vpn.example.com 1194\nproto udp\n</connection>")
            .replace("auth-user-pass", "auth-user-pass creds.txt")
        val info = OpenVpnConfigParser.parse(raw)
        assertEquals("vpn.example.com", info.remoteHost)
        assertTrue(info.needsUsernamePassword)
        // وسيط الملف لا يعيش في النص المحفوظ
        val profile = OpenVpnProfile.fromConfig("", raw)
        assertFalse(profile.config.contains("creds.txt"))
        assertTrue(profile.config.lineSequence().any { it.trim() == "auth-user-pass" })
    }

    @Test
    fun openVpnLegacyFlagRoundTripAndMarkerNormalization() {
        val legacyText = ovpn() +
            "\n# Hero VPN: VPN Gate legacy TLS compatibility" +
            "\ntls-version-min 1.0\ntls-cipher DEFAULT:@SECLEVEL=0\n"
        val profile = OpenVpnProfile.fromConfig("", legacyText)
        assertTrue(profile.legacyTlsCompat)
        assertFalse(profile.config.contains("tls-version-min"))
        assertFalse(profile.config.contains("SECLEVEL"))
        val restored = OpenVpnProfile.parse(profile.toJson())
        assertTrue(restored.legacyTlsCompat)
        val exported = ProfileExporter.openVpn(profile, includeCredentials = false)
        assertFalse(exported.content.contains("tls-version-min"))
        assertFalse(exported.content.contains("SECLEVEL"))
    }
}
