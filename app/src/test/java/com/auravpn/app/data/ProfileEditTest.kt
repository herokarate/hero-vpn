package com.auravpn.app.data

import com.auravpn.app.dns.DnsPacket
import com.auravpn.app.openvpn.CidrRoutes
import com.auravpn.app.ssh.Socks5Protocol
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** تعديل البروفايلات داخل التطبيق (1.15.0) وإصلاحات مرافقة. */
class ProfileEditTest {

    private val uuid = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun dnsListParsesAndValidates() {
        assertEquals(
            listOf("1.1.1.1", "dns.example.com"),
            parseDnsList("1.1.1.1, dns.example.com;1.1.1.1")
        )
        try {
            parseDnsList("999.1.1.1")
            fail("كان يجب رفض DNS غير صالح")
        } catch (expected: IllegalArgumentException) {
            // متوقع
        }
    }

    @Test
    fun xrayEditPreservesIdSniAndDns() {
        val raw = "vless://$uuid@old.example.com:443?encryption=none&security=tls#Old"
        val profile = XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
            .copy(sniOverride = "cdn.example.com")
        val edited = profile.withEditedLink(
            "جديد",
            "vless://$uuid@new.example.com:8443?encryption=none&security=tls#New",
            "8.8.8.8"
        )
        assertEquals(profile.id, edited.id)
        assertEquals("جديد", edited.name)
        assertEquals("cdn.example.com", edited.sniOverride)
        assertEquals(listOf("8.8.8.8"), edited.dns)
        assertEquals("new.example.com", edited.parsed().host)
    }

    @Test
    fun sshFingerprintClearsOnlyWhenEndpointChanges() {
        val base = SshProfile(
            id = "id1", name = "s", host = "203.0.113.9", username = "u",
            password = "p", hostKeyFingerprint = "hk",
            tlsCertFingerprintSha256 = "cert"
        )
        val renamed = base.withFingerprintsAfterEdit(base.copy(name = "s2"))
        assertEquals("hk", renamed.hostKeyFingerprint)
        assertEquals("cert", renamed.tlsCertFingerprintSha256)
        val tlsPort = base.withFingerprintsAfterEdit(base.copy(tlsPort = 8443))
        assertEquals("hk", tlsPort.hostKeyFingerprint)
        assertEquals("", tlsPort.tlsCertFingerprintSha256)
        val host = base.withFingerprintsAfterEdit(base.copy(host = "203.0.113.10"))
        assertEquals("", host.hostKeyFingerprint)
        assertEquals("", host.tlsCertFingerprintSha256)
    }

    private fun ovpn(extra: String = ""): String = """
        client
        dev tun
        proto udp
        remote vpn.example.com 1194
        auth-user-pass
        $extra
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUQ2VydGlmaWNhdGVQbGFjZWhvbGRlcg==
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    @Test
    fun openVpnEditPreservesIdAndCredentialsAndStripsInline() {
        val profile = OpenVpnProfile.fromConfig("قديم", ovpn())
            .copy(username = "olduser", password = "oldpass")
        val edited = profile.withEditedConfig(
            "جديد",
            ovpn().replace("vpn.example.com", "vpn2.example.com") +
                "\n<auth-user-pass>\nnewuser\nnewpass\n</auth-user-pass>",
            "9.9.9.9"
        )
        assertEquals(profile.id, edited.id)
        assertEquals("newuser", edited.username)
        assertEquals("newpass", edited.password)
        assertFalse(edited.config.contains("newpass"))
        assertEquals(listOf("9.9.9.9"), edited.dns)
        // بلا inline: بيانات الدخول تبقى
        val again = edited.withEditedConfig("جديد", ovpn())
        assertEquals("newuser", again.username)
        assertEquals("newpass", again.password)
    }

    @Test
    fun cidrRejectsBadPrefix() {
        assertNull(CidrRoutes.parse("10.0.0.0/abc"))
        assertNull(CidrRoutes.parse("10.0.0.0/"))
        assertNull(CidrRoutes.parse("10.0.0.0/33"))
        assertEquals(32, CidrRoutes.parse("10.0.0.1")?.prefix)
        assertEquals("10.0.0.0/8", CidrRoutes.parse("10.1.2.3/8")?.toString())
    }

    @Test
    fun boundedReadRejectsOversize() {
        assertEquals(
            3,
            ByteArrayInputStream(byteArrayOf(1, 2, 3)).readBytesBounded(3).size
        )
        try {
            ByteArrayInputStream(ByteArray(100)).readBytesBounded(10)
            fail("كان يجب رفض الحجم الزائد")
        } catch (expected: IllegalArgumentException) {
            // متوقع
        }
    }

    @Test
    fun socksGreetingRequiresSessionCredentials() {
        fun greeting(user: String, pass: String): Pair<Boolean, ByteArray> {
            val input = ByteArrayInputStream(
                byteArrayOf(0x05, 0x01, 0x02, 0x01, user.length.toByte()) +
                    user.toByteArray() + byteArrayOf(pass.length.toByte()) +
                    pass.toByteArray()
            )
            val output = ByteArrayOutputStream()
            val ok = Socks5Protocol.handleGreeting(input, output, "hero", "secret")
            return ok to output.toByteArray()
        }
        assertTrue(greeting("hero", "secret").first)
        assertFalse(greeting("hero", "wrong").first)
        // no-auth وحده مرفوض عند وجود بيانات جلسة
        val output = ByteArrayOutputStream()
        val ok = Socks5Protocol.handleGreeting(
            ByteArrayInputStream(byteArrayOf(0x05, 0x01, 0x00)),
            output, "hero", "secret"
        )
        assertFalse(ok)
        assertEquals(0xFF, output.toByteArray()[1].toInt() and 0xFF)
    }

    @Test
    fun dnsTcpSynGetsReset() {
        val packet = ByteArray(40)
        packet[0] = 0x45
        packet[2] = 0; packet[3] = 40
        packet[8] = 64; packet[9] = 6
        byteArrayOf(198.toByte(), 18, 0, 2).copyInto(packet, 12)
        byteArrayOf(8, 8, 8, 8).copyInto(packet, 16)
        packet[20] = 0x30; packet[21] = 0x39 // source port
        packet[22] = 0; packet[23] = 53
        packet[27] = 1 // seq = 1
        packet[32] = 0x50
        packet[33] = 0x02 // SYN
        val reset = DnsPacket.buildTcpReset(packet, packet.size)
        assertTrue(reset != null)
        assertEquals(0x14, reset!![33].toInt() and 0xFF) // RST+ACK
        assertEquals(2, reset[31].toInt()) // ack = seq + SYN
        // UDP لا ينتج RST
        packet[9] = 17
        assertNull(DnsPacket.buildTcpReset(packet, packet.size))
    }
}
