package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/** روابط اصطناعية فقط — لا بيانات اعتماد حقيقية في الاختبارات. */
class XrayLinkTest {

    private val uuid = "11111111-2222-3333-4444-555555555555"

    private fun vmessLink(json: String): String =
        "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))

    @Test
    fun `vmess ws tls`() {
        val link = XrayLinkParser.parse(
            vmessLink(
                """{"v":"2","ps":"Synthetic VMess","add":"vmess.example.com","port":"443",""" +
                    """"id":"$uuid","aid":"0","scy":"auto","net":"ws","type":"none",""" +
                    """"host":"cdn.example.com","path":"/ws-path","tls":"tls",""" +
                    """"sni":"sni.example.com","alpn":"h2,http/1.1","fp":"chrome"}"""
            )
        )
        assertEquals(XrayProtocol.VMESS, link.protocol)
        assertEquals("Synthetic VMess", link.name)
        assertEquals("vmess.example.com", link.host)
        assertEquals(443, link.port)
        assertEquals(uuid, link.credential)
        assertEquals("ws", link.network)
        assertEquals("tls", link.security)
        assertEquals("sni.example.com", link.sni)
        assertEquals(listOf("h2", "http/1.1"), link.alpn)
        assertEquals("/ws-path", link.path)
        assertEquals("cdn.example.com", link.hostHeader)
    }

    @Test
    fun `vmess grpc path is serviceName and numeric fields`() {
        val link = XrayLinkParser.parse(
            vmessLink(
                """{"ps":"g","add":"203.0.113.7","port":8443,"id":"$uuid","aid":0,""" +
                    """"net":"grpc","path":"gun-service","tls":"tls","sni":"g.example.com"}"""
            )
        )
        assertEquals(8443, link.port)
        assertEquals("grpc", link.network)
        assertEquals("gun-service", link.serviceName)
        assertEquals("", link.path)
    }

    @Test
    fun `vmess tcp kcp xhttp networks`() {
        for (net in listOf("tcp", "kcp", "xhttp")) {
            val link = XrayLinkParser.parse(
                vmessLink(
                    """{"ps":"n","add":"n.example.com","port":"10086","id":"$uuid",""" +
                        """"net":"$net","type":"none","tls":""}"""
                )
            )
            assertEquals(net, link.network)
            assertEquals("none", link.security)
        }
    }

    @Test
    fun `vless reality vision`() {
        val link = XrayLinkParser.parse(
            "vless://$uuid@reality.example.com:443?encryption=none&flow=xtls-rprx-vision" +
                "&security=reality&sni=www.example.com&fp=chrome" +
                "&pbk=SyntheticPublicKey_0123456789-abcdefghij&sid=0123abcd&spx=%2F" +
                "&type=tcp#Synthetic%20Reality"
        )
        assertEquals(XrayProtocol.VLESS, link.protocol)
        assertEquals("Synthetic Reality", link.name)
        assertEquals("reality", link.security)
        assertEquals("xtls-rprx-vision", link.flow)
        assertEquals("SyntheticPublicKey_0123456789-abcdefghij", link.publicKey)
        assertEquals("0123abcd", link.shortId)
        assertEquals("/", link.spiderX)
        assertEquals("www.example.com", link.sni)
    }

    @Test
    fun `vless ws tls and grpc`() {
        val ws = XrayLinkParser.parse(
            "vless://$uuid@ws.example.com:443?security=tls&sni=ws.example.com" +
                "&type=ws&host=cdn.example.com&path=%2Fray&alpn=h2"
        )
        assertEquals("ws", ws.network)
        assertEquals("/ray", ws.path)
        assertEquals("cdn.example.com", ws.hostHeader)

        val grpc = XrayLinkParser.parse(
            "vless://$uuid@grpc.example.com:443?security=tls&type=grpc" +
                "&serviceName=svc&mode=multi&sni=grpc.example.com"
        )
        assertEquals("grpc", grpc.network)
        assertEquals("svc", grpc.serviceName)
        assertEquals("multi", grpc.mode)
    }

    @Test
    fun `vless ipv6 host`() {
        val link = XrayLinkParser.parse("vless://$uuid@[2001:db8::1]:443?security=none")
        assertEquals("2001:db8::1", link.host)
        assertEquals(443, link.port)
    }

    @Test
    fun `trojan ws`() {
        val link = XrayLinkParser.parse(
            "trojan://synthetic-pass@trojan.example.com:443?sni=trojan.example.com" +
                "&type=ws&path=%2Ftj&host=cdn.example.com#Synthetic%20Trojan"
        )
        assertEquals(XrayProtocol.TROJAN, link.protocol)
        assertEquals("synthetic-pass", link.credential)
        assertEquals("tls", link.security)
        assertEquals("ws", link.network)
    }

    @Test
    fun `shadowsocks sip002 base64 and plain`() {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("aes-256-gcm:synthetic-ss-pass".toByteArray(Charsets.UTF_8))
        val link = XrayLinkParser.parse("ss://$userInfo@ss.example.com:8388#Synthetic%20SS")
        assertEquals(XrayProtocol.SHADOWSOCKS, link.protocol)
        assertEquals("aes-256-gcm", link.cipher)
        assertEquals("synthetic-ss-pass", link.credential)
        assertEquals(8388, link.port)

        val plain = XrayLinkParser.parse(
            "ss://chacha20-ietf-poly1305:synthetic-pass@ss2.example.com:8388"
        )
        assertEquals("chacha20-ietf-poly1305", plain.cipher)
    }

    @Test
    fun `parseMany multiple lines and base64 subscription`() {
        val text = """
            vless://$uuid@a.example.com:443?security=tls&sni=a.example.com
            trojan://synthetic-pass@b.example.com:443
            hysteria2://synthetic-pass@c.example.com:443?sni=c.example.com
            not-a-link
        """.trimIndent()
        val result = XrayLinkParser.parseMany(text)
        assertEquals(3, result.links.size)
        assertEquals(1, result.failedCount)

        val subscription = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        val fromSub = XrayLinkParser.parseMany(subscription)
        assertEquals(3, fromSub.links.size)
    }

    @Test
    fun `rejections are arabic and never leak credentials`() {
        val secretUuid = "99999999-8888-7777-6666-555555555555"
        val cases = listOf(
            // UUID ناقص الصيغة
            "vless://not-a-uuid@x.example.com:443?security=tls",
            // REALITY بلا pbk
            "vless://$secretUuid@x.example.com:443?security=reality&sni=www.example.com",
            // allowInsecure مرفوض
            "vless://$secretUuid@x.example.com:443?security=tls&allowInsecure=1",
            "trojan://super-secret-pass@x.example.com:443?allowInsecure=true",
            // بروتوكول غير مدعوم
            "socks://super-secret-pass@x.example.com:443",
            // بورت خارج المدى
            "vless://$secretUuid@x.example.com:99999?security=none",
            // نقل غير مدعوم
            "vless://$secretUuid@x.example.com:443?type=quic&security=none"
        )
        for (bad in cases) {
            try {
                XrayLinkParser.parse(bad)
                fail("كان يجب رفض الرابط")
            } catch (e: IllegalArgumentException) {
                val message = e.message ?: ""
                assertTrue("الرسالة عربية: $message", message.any { it in '\u0600'..'\u06FF' })
                assertFalse(message.contains(secretUuid))
                assertFalse(message.contains("super-secret-pass"))
                assertFalse(message.contains("x.example.com"))
            }
        }
    }

    @Test
    fun `hysteria2 full params salamander pin and hopping`() {
        val pinColon = (1..32).joinToString(":") { "AB" }
        val link = XrayLinkParser.parse(
            "hysteria2://user%3Asynthetic-pass@hy2.example.com:20000-50000/" +
                "?obfs=salamander&obfs-password=synthetic-obfs&sni=sni.example.com" +
                "&insecure=1&pinSHA256=$pinColon&alpn=h3,h4&fp=chrome#Synthetic%20Hy2"
        )
        assertEquals(XrayProtocol.HYSTERIA2, link.protocol)
        assertEquals("Synthetic Hy2", link.name)
        assertEquals("hy2.example.com", link.host)
        assertEquals(20000, link.port)
        assertEquals("20000-50000", link.portHopping)
        assertEquals("user:synthetic-pass", link.credential)
        assertEquals("sni.example.com", link.sni)
        assertEquals(listOf("h3", "h4"), link.alpn)
        assertEquals("synthetic-obfs", link.obfsPassword)
        assertEquals("ab".repeat(32), link.pinnedPeerCertSha256)
        assertTrue(link.summary.contains("QUIC"))
        assertTrue(link.summary.contains("Salamander"))
    }

    @Test
    fun `hy2 alias default port ipv6 and no auth`() {
        val alias = XrayLinkParser.parse("hy2://synthetic-pass@hy2.example.com?sni=hy2.example.com")
        assertEquals(443, alias.port)
        assertEquals(listOf("h3"), alias.alpn)
        assertEquals("", alias.portHopping)

        val ipv6 = XrayLinkParser.parse("hysteria2://synthetic-pass@[2001:db8::2]:8443")
        assertEquals("2001:db8::2", ipv6.host)
        assertEquals(8443, ipv6.port)

        val noAuth = XrayLinkParser.parse("hysteria2://hy2.example.com:443?sni=hy2.example.com")
        assertEquals("", noAuth.credential)

        val listHop = XrayLinkParser.parse(
            "hysteria2://synthetic-pass@hy2.example.com:123,5000-6000"
        )
        assertEquals(123, listHop.port)
        assertEquals("123,5000-6000", listHop.portHopping)
    }

    @Test
    fun `hysteria2 rejections`() {
        val cases = listOf(
            // obfs غير مدعوم
            "hysteria2://synthetic-pass@hy2.example.com:443?obfs=gecko&obfs-password=x",
            // salamander بلا كلمة مرور
            "hysteria2://synthetic-pass@hy2.example.com:443?obfs=salamander",
            // insecure بلا pin
            "hysteria2://synthetic-pass@hy2.example.com:443?insecure=1",
            "hysteria2://synthetic-pass@hy2.example.com:443?allowInsecure=true",
            // pin بصيغة base64/قصيرة
            "hysteria2://synthetic-pass@hy2.example.com:443?pinSHA256=deadbeef",
            // مدى منافذ معكوس/خارج المدى
            "hysteria2://synthetic-pass@hy2.example.com:50000-20000",
            "hysteria2://synthetic-pass@hy2.example.com:70000",
            // بلا host
            "hysteria2://synthetic-pass@:443",
            "hysteria2://",
            // ECH غير مدعوم
            "hysteria2://synthetic-pass@hy2.example.com:443?ech=AAAA"
        )
        for (bad in cases) {
            try {
                XrayLinkParser.parse(bad)
                fail("كان يجب رفض الرابط")
            } catch (e: IllegalArgumentException) {
                val message = e.message ?: ""
                assertTrue("الرسالة عربية: $message", message.any { it in '\u0600'..'\u06FF' })
                assertFalse(message.contains("synthetic-pass"))
                assertFalse(message.contains("hy2.example.com"))
            }
        }
    }

    @Test
    fun `config generation hysteria2`() {
        val pin = "cd".repeat(32)
        val link = XrayLinkParser.parse(
            "hysteria2://synthetic-pass@hy2.example.com:20000-50000" +
                "?obfs=salamander&obfs-password=synthetic-obfs&sni=sni.example.com" +
                "&insecure=1&pinSHA256=$pin#Hy2"
        )
        val json = XrayConfigBuilder.build(
            link, socksPort = 10810, dns = listOf("8.8.8.8"),
            sniOverride = "override.example.com"
        )
        @Suppress("UNCHECKED_CAST")
        val root = JsonMini.parse(json) as Map<String, Any?>
        assertEquals(listOf("8.8.8.8"), (root["dns"] as Map<*, *>)["servers"])
        val proxy = (root["outbounds"] as List<*>)[0] as Map<*, *>
        assertEquals("hysteria", proxy["protocol"])
        val settings = proxy["settings"] as Map<*, *>
        assertEquals(2L, settings["version"])
        assertEquals("hy2.example.com", settings["address"])
        assertEquals(20000L, settings["port"])
        val stream = proxy["streamSettings"] as Map<*, *>
        assertEquals("hysteria", stream["method"])
        assertEquals("tls", stream["security"])
        val tls = stream["tlsSettings"] as Map<*, *>
        assertEquals("override.example.com", tls["serverName"])
        assertEquals(listOf("h3"), tls["alpn"])
        assertEquals(pin, tls["pinnedPeerCertSha256"])
        val hy = stream["hysteriaSettings"] as Map<*, *>
        assertEquals(2L, hy["version"])
        assertEquals("synthetic-pass", hy["auth"])
        val finalmask = stream["finalmask"] as Map<*, *>
        val udpMask = (finalmask["udp"] as List<*>)[0] as Map<*, *>
        assertEquals("salamander", udpMask["type"])
        assertEquals(
            "synthetic-obfs",
            (udpMask["settings"] as Map<*, *>)["password"]
        )
        val udpHop = (finalmask["quicParams"] as Map<*, *>)["udpHop"] as Map<*, *>
        assertEquals("20000-50000", udpHop["ports"])
        assertFalse(json.contains("allowInsecure"))

        // بلا obfs/قفز: لا finalmask، وSNI من الرابط
        val plain = XrayLinkParser.parse(
            "hy2://synthetic-pass@hy2.example.com?sni=sni.example.com"
        )
        val plainJson = XrayConfigBuilder.build(plain, 10811, emptyList())
        @Suppress("UNCHECKED_CAST")
        val plainRoot = JsonMini.parse(plainJson) as Map<String, Any?>
        val plainStream = ((plainRoot["outbounds"] as List<*>)[0] as Map<*, *>)["streamSettings"]
            as Map<*, *>
        assertFalse(plainStream.containsKey("finalmask"))
        assertEquals(
            "sni.example.com",
            (plainStream["tlsSettings"] as Map<*, *>)["serverName"]
        )
    }

    @Test
    fun `allowInsecure message explains removal`() {
        try {
            XrayLinkParser.parse(
                "vless://$uuid@x.example.com:443?security=tls&allowInsecure=1"
            )
            fail("كان يجب الرفض")
        } catch (e: IllegalArgumentException) {
            assertEquals(XrayLinkParser.ALLOW_INSECURE_MESSAGE, e.message)
        }
    }

    @Test
    fun `config generation vless reality`() {
        val link = XrayLinkParser.parse(
            "vless://$uuid@reality.example.com:443?encryption=none&flow=xtls-rprx-vision" +
                "&security=reality&sni=www.example.com&fp=chrome" +
                "&pbk=SyntheticPublicKey_0123456789-abcdefghij&sid=0123abcd&type=tcp"
        )
        val json = XrayConfigBuilder.build(link, socksPort = 10808, dns = listOf("1.1.1.1"))
        @Suppress("UNCHECKED_CAST")
        val root = JsonMini.parse(json) as Map<String, Any?>
        assertEquals("warning", (root["log"] as Map<*, *>)["loglevel"])
        val inbound = (root["inbounds"] as List<*>)[0] as Map<*, *>
        assertEquals("127.0.0.1", inbound["listen"])
        assertEquals(10808L, inbound["port"])
        assertEquals(true, (inbound["settings"] as Map<*, *>)["udp"])
        val outbounds = root["outbounds"] as List<*>
        assertEquals(3, outbounds.size)
        val proxy = outbounds[0] as Map<*, *>
        assertEquals("vless", proxy["protocol"])
        val stream = proxy["streamSettings"] as Map<*, *>
        assertEquals("reality", stream["security"])
        val reality = stream["realitySettings"] as Map<*, *>
        assertEquals("www.example.com", reality["serverName"])
        assertFalse(json.contains("allowInsecure"))
        assertFalse(json.contains("geoip"))
        assertFalse(json.contains("geosite"))
    }

    @Test
    fun `config generation vmess ws tls`() {
        val link = XrayLinkParser.parse(
            vmessLink(
                """{"ps":"w","add":"w.example.com","port":"443","id":"$uuid","aid":"0",""" +
                    """"scy":"aes-128-gcm","net":"ws","host":"cdn.example.com",""" +
                    """"path":"/ws","tls":"tls","sni":"w.example.com"}"""
            )
        )
        val json = XrayConfigBuilder.build(link, socksPort = 10809, dns = emptyList())
        @Suppress("UNCHECKED_CAST")
        val root = JsonMini.parse(json) as Map<String, Any?>
        val proxy = (root["outbounds"] as List<*>)[0] as Map<*, *>
        assertEquals("vmess", proxy["protocol"])
        val stream = proxy["streamSettings"] as Map<*, *>
        assertEquals("ws", stream["network"])
        assertEquals("/ws", (stream["wsSettings"] as Map<*, *>)["path"])
        val dns = root["dns"] as Map<*, *>
        assertEquals(listOf("1.1.1.1", "9.9.9.9"), dns["servers"])
    }

    @Test
    fun `profile round trip`() {
        val raw = "vless://$uuid@rt.example.com:443?security=tls&sni=rt.example.com#Round%20Trip"
        val profile = XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
        val restored = XrayProfile.parse(profile.toJson())
        assertEquals(profile, restored)
        assertEquals("Round Trip", restored.name)
    }

    @Test
    fun `tls tunnel file extension detection`() {
        assertTrue(TlsTunnelFile.isTlsTunnelFileName("config.tls"))
        assertTrue(TlsTunnelFile.isTlsTunnelFileName("My Server.TNL"))
        assertTrue(TlsTunnelFile.isTlsTunnelFileName("a.b.tls"))
        assertFalse(TlsTunnelFile.isTlsTunnelFileName("server.conf"))
        assertFalse(TlsTunnelFile.isTlsTunnelFileName("links.txt"))
        assertFalse(TlsTunnelFile.isTlsTunnelFileName("tls"))
        assertFalse(TlsTunnelFile.isTlsTunnelFileName(null))
        assertTrue(TlsTunnelFile.MESSAGE.contains("TLS Tunnel"))
        assertTrue(TlsTunnelFile.MESSAGE.contains("يدوياً"))
    }

    @Test
    fun `openvpn file extension detection`() {
        assertTrue(OpenVpnFile.isOpenVpnFileName("server.ovpn"))
        assertTrue(OpenVpnFile.isOpenVpnFileName("My Server.OVPN"))
        assertFalse(OpenVpnFile.isOpenVpnFileName("server.conf"))
        assertFalse(OpenVpnFile.isOpenVpnFileName(null))
        assertTrue(OpenVpnFile.MESSAGE.contains("OpenVPN"))
        assertTrue(OpenVpnFile.MESSAGE.contains("وضع OpenVPN"))
    }

    @Test
    fun `tuic link with bad uuid rejected with explicit message`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            XrayLinkParser.parse("tuic://uuid:pass@x.example.com:443#t")
        }
        assertTrue(e.message!!.contains("TUIC"))
        assertFalse(e.message!!.contains("pass@"))
    }
}
