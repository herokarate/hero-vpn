package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** وضع المضيف SNI: طريقة اتصال TLS/SSH وتجاوز SNI لبروفايلات Xray. */
class SniModeTest {

    private val uuid = "11111111-2222-3333-4444-555555555555"

    private fun sshProfile(
        method: SshConnectionMethod? = null,
        sni: String = "",
        payload: String = ""
    ) = SshProfile(
        id = "test-id",
        name = "اختبار",
        host = "203.0.113.5",
        tlsEnabled = true,
        tlsPort = 443,
        sni = sni,
        payload = payload,
        connectionMethod = method,
        username = "hero",
        password = "test-password"
    )

    @Test
    fun `sni method round trip preserves method and host`() {
        val profile = sshProfile(SshConnectionMethod.SNI, sni = "cdn.example.com")
        profile.validate()
        val restored = SshProfile.parse(profile.toJson())
        assertEquals(SshConnectionMethod.SNI, restored.effectiveMethod())
        assertEquals("cdn.example.com", restored.sni)
        assertEquals("cdn.example.com", restored.effectiveSni())
        assertEquals("", restored.effectivePayload())
    }

    @Test
    fun `legacy profile with sni derives sni method`() {
        val json = """{"host":"203.0.113.5","tlsPort":443,"sni":"old.example.com",""" +
            """"username":"u","password":"p"}"""
        val profile = SshProfile.parse(json)
        assertEquals(SshConnectionMethod.SNI, profile.effectiveMethod())
        assertEquals("old.example.com", profile.effectiveSni())
    }

    @Test
    fun `legacy profile with payload derives payload method`() {
        val json = """{"host":"203.0.113.5","tlsPort":443,"payload":"GET / HTTP/1.1",""" +
            """"username":"u","password":"p"}"""
        val profile = SshProfile.parse(json)
        assertEquals(SshConnectionMethod.PAYLOAD, profile.effectiveMethod())
        assertEquals("GET / HTTP/1.1", profile.effectivePayload())
    }

    @Test
    fun `legacy plain profile derives direct method`() {
        val json = """{"host":"ssh.example.com","tlsPort":443,"username":"u","password":"p"}"""
        val profile = SshProfile.parse(json)
        assertEquals(SshConnectionMethod.DIRECT, profile.effectiveMethod())
        assertEquals("ssh.example.com", profile.effectiveSni())
    }

    @Test
    fun `direct method uses stored sni but ignores payload`() {
        // حقل SNI الاختياري ظاهر في الواجهة بطريقة «مباشر» أيضاً،
        // فالمكتوب فيه يجب أن يُرسل فعلاً لا أن يُتجاهل
        val profile = sshProfile(
            SshConnectionMethod.DIRECT,
            sni = "chosen.example.com",
            payload = "GET / HTTP/1.1"
        )
        assertEquals("chosen.example.com", profile.effectiveSni())
        assertEquals("", profile.effectivePayload())
        // والفارغ يرجع لعنوان السيرفر نفسه
        assertEquals(
            "203.0.113.5",
            sshProfile(SshConnectionMethod.DIRECT).effectiveSni()
        )
    }

    @Test
    fun `sni method requires valid hostname`() {
        for (bad in listOf("", "not a host", "example.com:443", "https://example.com", "1.2.3.4")) {
            try {
                sshProfile(SshConnectionMethod.SNI, sni = bad).validate()
                fail("كان يجب رفض SNI: $bad")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("SNI"))
            }
        }
        assertTrue(Hostname.isValid("a-b.cdn.example.co.uk"))
    }

    @Test
    fun `unknown connection method rejected`() {
        val json = """{"host":"203.0.113.5","tlsPort":443,"connectionMethod":"magic",""" +
            """"username":"u","password":"p"}"""
        try {
            SshProfile.parse(json)
            fail("كان يجب الرفض")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("طريقة الاتصال"))
        }
    }

    @Test
    fun `xray profile sni override round trip and legacy parse`() {
        val raw = "vless://$uuid@rt.example.com:443?security=tls&sni=rt.example.com#T"
        val profile = XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
            .copy(sniOverride = "override.example.com")
        val restored = XrayProfile.parse(profile.toJson())
        assertEquals("override.example.com", restored.sniOverride)
        assertEquals(raw, restored.link) // الرابط الأصلي لم يتغير

        val legacy = XrayProfile.parse(
            """{"type":"hero-xray","version":1,"id":"x","name":"T","link":"$raw"}"""
        )
        assertEquals("", legacy.sniOverride)
    }

    @Test
    fun `xray config uses sni override for tls and reality`() {
        val tlsLink = XrayLinkParser.parse(
            "vless://$uuid@a.example.com:443?security=tls&sni=orig.example.com"
        )
        val withOverride = XrayConfigBuilder.build(
            tlsLink, 10810, listOf("1.1.1.1"), sniOverride = "new.example.com"
        )
        assertTrue(withOverride.contains("\"serverName\":\"new.example.com\""))
        val without = XrayConfigBuilder.build(tlsLink, 10810, listOf("1.1.1.1"))
        assertTrue(without.contains("\"serverName\":\"orig.example.com\""))

        val realityLink = XrayLinkParser.parse(
            "vless://$uuid@r.example.com:443?security=reality&sni=www.example.com" +
                "&fp=chrome&pbk=SyntheticPublicKey_0123456789-abcdefghij&sid=0123abcd"
        )
        val realityJson = XrayConfigBuilder.build(
            realityLink, 10811, listOf("1.1.1.1"), sniOverride = "dl.example.com"
        )
        assertTrue(realityJson.contains("\"serverName\":\"dl.example.com\""))
    }

    @Test
    fun `xray invalid sni override rejected`() {
        val link = XrayLinkParser.parse(
            "vless://$uuid@a.example.com:443?security=tls&sni=a.example.com"
        )
        try {
            XrayConfigBuilder.build(link, 10812, listOf("1.1.1.1"), sniOverride = "bad host")
            fail("كان يجب الرفض")
        } catch (e: IllegalArgumentException) {
            assertEquals(Hostname.ERROR, e.message)
        }
    }

    @Test
    fun `effective server name per protocol and override precedence`() {
        // Trojan: sni الرابط، والتجاوز يغلب
        val trojan = XrayLinkParser.parse(
            "trojan://synthetic-pass@198.51.100.9:443?sni=trojan.example.com#T"
        )
        assertEquals("trojan.example.com", XrayConfigBuilder.effectiveServerName(trojan))
        assertEquals(
            "mine.example.com",
            XrayConfigBuilder.effectiveServerName(trojan, "mine.example.com")
        )
        assertTrue(
            XrayConfigBuilder.build(trojan, 10820, listOf("1.1.1.1"), "mine.example.com")
                .contains("\"serverName\":\"mine.example.com\"")
        )

        // Hysteria2: بلا sni يرجع لاسم المضيف، ومع IP بلا sni لا SNI
        val hy2 = XrayLinkParser.parse("hysteria2://auth@hy.example.com:443#H")
        assertEquals("hy.example.com", XrayConfigBuilder.effectiveServerName(hy2))
        val hy2Ip = XrayLinkParser.parse("hysteria2://auth@198.51.100.9:443#H")
        assertEquals("", XrayConfigBuilder.effectiveServerName(hy2Ip))
        assertTrue(
            !XrayConfigBuilder.build(hy2Ip, 10821, listOf("1.1.1.1"))
                .contains("\"serverName\"")
        )

        // VMess TLS بلا sni: host header ثم عنوان السيرفر
        val vmessJson = "{\"v\":\"2\",\"ps\":\"V\",\"add\":\"198.51.100.9\"," +
            "\"port\":\"443\",\"id\":\"$uuid\",\"aid\":\"0\",\"net\":\"ws\"," +
            "\"host\":\"cdn.example.com\",\"path\":\"/ws\",\"tls\":\"tls\"}"
        val vmessB64 = java.util.Base64.getEncoder()
            .encodeToString(vmessJson.toByteArray(Charsets.UTF_8))
        val vmess = XrayLinkParser.parse("vmess://$vmessB64")
        assertEquals("cdn.example.com", XrayConfigBuilder.effectiveServerName(vmess))

        // Shadowsocks وsecurity=none: لا SNI أصلاً والتجاوز بلا أثر
        val ss = XrayLinkParser.parse(
            "ss://" + java.util.Base64.getEncoder().encodeToString(
                "aes-256-gcm:synthetic-pass".toByteArray(Charsets.UTF_8)
            ) + "@198.51.100.9:8388#S"
        )
        assertNull(XrayConfigBuilder.effectiveServerName(ss, "mine.example.com"))
        val plain = XrayLinkParser.parse("vless://$uuid@198.51.100.9:80?security=none#P")
        assertNull(XrayConfigBuilder.effectiveServerName(plain, "mine.example.com"))

        // VLESS يقبل peer كبديل قديم لـ sni مثل Trojan/TUIC
        val peer = XrayLinkParser.parse(
            "vless://$uuid@198.51.100.9:443?security=tls&peer=peer.example.com#P"
        )
        assertEquals("peer.example.com", peer.sni)
    }

    @Test
    fun `tuic effective sni precedence and generated config`() {
        val base = "tuic://$uuid:synthetic-pass@198.51.100.9:443"
        val withSni = XrayLinkParser.parse("$base?sni=tuic.example.com#T")
        assertEquals(
            "tuic.example.com" to false,
            com.auravpn.app.tuic.TuicCore.effectiveSni(withSni, "")
        )
        // التجاوز اليدوي يغلب قيمة الرابط
        assertEquals(
            "mine.example.com" to false,
            com.auravpn.app.tuic.TuicCore.effectiveSni(withSni, "mine.example.com")
        )
        // disable_sni وحده: لا SNI
        val disabled = XrayLinkParser.parse("$base?disable_sni=1&sni=tuic.example.com#T")
        assertEquals(
            "" to true,
            com.auravpn.app.tuic.TuicCore.effectiveSni(disabled, "")
        )
        // لكن تجاوزاً يدوياً صريحاً لا يُبتلع بـ disable_sni
        assertEquals(
            "mine.example.com" to false,
            com.auravpn.app.tuic.TuicCore.effectiveSni(disabled, "mine.example.com")
        )
        val config = com.auravpn.app.tuic.TuicCore.buildConfig(
            disabled, 10822, "mine.example.com"
        )
        assertTrue(config.contains("\"sni\":\"mine.example.com\""))
        assertTrue(config.contains("\"disableSNI\":false"))

        // بلا sni: اسم المضيف إن كان نطاقاً، ولا شيء مع IP
        val named = XrayLinkParser.parse(
            "tuic://$uuid:synthetic-pass@tuic-host.example.com:443#T"
        )
        assertEquals(
            "tuic-host.example.com" to false,
            com.auravpn.app.tuic.TuicCore.effectiveSni(named, "")
        )
        val ipOnly = XrayLinkParser.parse("$base#T")
        assertEquals(
            "" to false,
            com.auravpn.app.tuic.TuicCore.effectiveSni(ipOnly, "")
        )
    }

    @Test
    fun hostnameNormalizeHandlesCaseUnicodeAndRejectsIp() {
        assertEquals("cdn.example.com", Hostname.normalize(" CDN.Example.COM. "))
        assertEquals("xn--mnchen-3ya.de", Hostname.normalize("münchen.de"))
        assertNull(Hostname.normalize("203.0.113.9"))
        assertNull(Hostname.normalize("bad host.example.com"))
        assertNull(Hostname.normalize(""))
    }
}
