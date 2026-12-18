package com.auravpn.app.data

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** اختبارات قسم الخوادم المجانية ببيانات اصطناعية فقط. */
class FreeServersTest {

    private fun ovpn(
        host: String = "vpn.example.com",
        port: Int = 443,
        proto: String = "tcp",
        extra: String = ""
    ): String = """
        client
        dev tun
        proto $proto
        remote $host $port
        auth-user-pass
        cipher AES-256-GCM
        $extra
        <ca>
        -----BEGIN CERTIFICATE-----
        MIIBszCCAVmgAwIBAgIUQ2VydGlmaWNhdGVQbGFjZWhvbGRlcg==
        -----END CERTIFICATE-----
        </ca>
    """.trimIndent()

    private fun b64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    private fun csvRow(
        host: String,
        ip: String,
        ping: String,
        speed: String,
        country: String,
        code: String,
        config: String,
        message: String = "hello"
    ): String = listOf(
        host, ip, "1000", ping, speed, country, code, "3", "100", "10",
        "1000", "2weeks", "operator", message, b64(config)
    ).joinToString(",")

    private fun csv(vararg rows: String): String = buildString {
        appendLine("*vpn_servers")
        appendLine(
            "#HostName,IP,Score,Ping,Speed,CountryLong,CountryShort," +
                "NumVpnSessions,Uptime,TotalUsers,TotalTraffic,LogType," +
                "Operator,Message,OpenVPN_ConfigData_Base64"
        )
        rows.forEach { appendLine(it) }
        appendLine("*")
    }

    @Test
    fun vpnGateCsvParsesServers() {
        val servers = VpnGateParser.parse(
            csv(
                csvRow(
                    "public-vpn-1", "203.0.113.10", "320", "572800000",
                    "Japan", "JP", ovpn("203.0.113.10", 443, "tcp")
                ),
                csvRow(
                    "public-vpn-2", "198.51.100.20", "40", "100000000",
                    "United States", "US", ovpn("198.51.100.20", 1194, "udp")
                )
            )
        )
        assertEquals(2, servers.size)
        val japan = servers.first { it.countryCode == "JP" }
        assertEquals("Japan", japan.country)
        assertEquals(320, japan.pingMs)
        assertEquals(572_800_000L, japan.speedBps)
        assertEquals("tcp", japan.protocol)
        assertEquals(443, japan.port)
        assertTrue(japan.needsUsernamePassword)
        // ملف VPN Gate الذي يطلب دخولاً يحصل على vpn/vpn العلنيين
        val profile = japan.toProfile()
        assertEquals("vpn", profile.username)
        assertEquals("vpn", profile.password)
    }

    @Test
    fun vpnGateCsvHandlesQuotedCommas() {
        val row = csvRow(
            "public-vpn-3", "203.0.113.30", "90", "50000000",
            "Korea Republic of", "KR", ovpn("203.0.113.30", 443, "tcp"),
            message = "\"fast, stable\""
        )
        val servers = VpnGateParser.parse(csv(row))
        assertEquals(1, servers.size)
        assertEquals("KR", servers[0].countryCode)
    }

    @Test
    fun vpnGateRejectsMaliciousAndBrokenRows() {
        val servers = VpnGateParser.parse(
            csv(
                // توجيه تنفيذي: يجب أن يُرفض الصف كله
                csvRow(
                    "evil", "203.0.113.66", "10", "999000000",
                    "Japan", "JP",
                    ovpn("203.0.113.66", 443, "tcp", "script-security 2\nup /tmp/evil.sh")
                ),
                // IP خبيث بصيغة غير صالحة
                csvRow(
                    "bad", "203.0.113.67;rm -rf", "10", "999000000",
                    "Japan", "JP", ovpn("203.0.113.67", 443, "tcp")
                ),
                csvRow(
                    "good", "203.0.113.68", "50", "100000000",
                    "Japan", "JP", ovpn("203.0.113.68", 443, "tcp")
                )
            )
        )
        assertEquals(1, servers.size)
        assertEquals("203.0.113.68", servers[0].ip)
    }

    @Test
    fun vpnGateRejectsGarbage() {
        try {
            VpnGateParser.parse("<html>not a csv</html>")
            fail("كان يجب رفض محتوى بلا ترويسة VPN Gate")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun vpnGateSortByPingSpeedCountry() {
        val servers = VpnGateParser.parse(
            csv(
                csvRow("a", "203.0.113.1", "300", "900000000", "Japan", "JP",
                    ovpn("203.0.113.1", 443, "tcp")),
                csvRow("b", "203.0.113.2", "50", "100000000", "Germany", "DE",
                    ovpn("203.0.113.2", 443, "tcp"))
            )
        )
        assertEquals(
            "203.0.113.2",
            VpnGateParser.sort(servers, FreeSort.PING, emptyMap())[0].ip
        )
        assertEquals(
            "203.0.113.1",
            VpnGateParser.sort(servers, FreeSort.SPEED, emptyMap())[0].ip
        )
        assertEquals(
            "Germany",
            VpnGateParser.sort(servers, FreeSort.COUNTRY, emptyMap())[0].country
        )
        // البينج المقاس يتقدم على المعلن
        val measured = mapOf(servers[0].id to 20)
        assertEquals(
            "203.0.113.1",
            VpnGateParser.sort(servers, FreeSort.PING, measured)[0].ip
        )
    }

    private val uuid = "11111111-2222-4333-8444-555555555555"

    private fun ssLink(host: String, port: Int, name: String): String {
        val userInfo = Base64.getUrlEncoder().withoutPadding().encodeToString(
            "aes-256-gcm:synthetic-pass".toByteArray(Charsets.UTF_8)
        )
        return "ss://$userInfo@$host:$port#$name"
    }

    @Test
    fun freeXrayParsesLinksAndCountry() {
        val content = listOf(
            ssLink("203.0.113.18", 19999, "%F0%9F%87%BA%F0%9F%87%B8US-203.0.113.18-0130"),
            "vless://$uuid@198.51.100.7:443?security=tls&sni=example.com#DE-node",
            "trojan://synthetic@example.com:443#not-allowed-here",
            "not a link at all",
            ssLink("203.0.113.18", 19999, "duplicate")
        ).joinToString("\n")
        val servers = FreeXrayParser.parse(content)
        // Trojan خارج النطاق المعلن، والمكرر يُدمج، والخردة تُتجاهل
        assertEquals(2, servers.size)
        val ss = servers.first { it.parsed.protocol == XrayProtocol.SHADOWSOCKS }
        assertEquals("US", ss.countryCode)
        assertEquals(19999, ss.parsed.port)
        val vless = servers.first { it.parsed.protocol == XrayProtocol.VLESS }
        assertEquals("DE", vless.countryCode)
    }

    @Test
    fun freeXrayParsesBase64Subscription() {
        val plain = ssLink("203.0.113.99", 8388, "JP-node")
        val encoded = Base64.getEncoder()
            .encodeToString(plain.toByteArray(Charsets.UTF_8))
        val servers = FreeXrayParser.parse(encoded)
        assertEquals(1, servers.size)
        assertEquals("JP", servers[0].countryCode)
    }

    @Test
    fun freeXrayRejectsGarbage() {
        try {
            FreeXrayParser.parse("hello world, no links here")
            fail("كان يجب رفض قائمة بلا روابط صالحة")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun vpnGateProfileCarriesCompatAndPublicLogin() {
        val servers = VpnGateParser.parse(
            csv(
                csvRow(
                    "public-vpn-1", "203.0.113.10", "320", "572800000",
                    "Japan", "JP", ovpn("203.0.113.10", 443, "tcp")
                )
            )
        )
        val profile = servers[0].toProfile()
        // التوافق علم على البروفايل، لا نص داخل config المحفوظ/المصدَّر
        assertTrue(profile.legacyTlsCompat)
        assertTrue(profile.freeSource)
        assertTrue(!profile.config.contains("tls-version-min"))
        assertTrue(!profile.config.contains("SECLEVEL"))
        assertEquals("vpn", profile.username)
        // المحرك يحقن التوافق وقت الاتصال؛ المنقّي يمرره ولا يرفضه
        val sanitized = com.auravpn.app.openvpn.OpenVpnConfigSanitizer
            .sanitize(
                profile.config +
                    "\ntls-version-min 1.0\ntls-cipher DEFAULT:@SECLEVEL=0\n"
            )
        assertTrue(sanitized.config.contains("tls-version-min 1.0"))
        assertTrue(sanitized.config.contains("tls-cipher DEFAULT:@SECLEVEL=0"))
        assertEquals("tcp", sanitized.protocol)
        assertEquals(443, sanitized.remotePort)
    }

    @Test
    fun vpnGateSortPrefersTcp443ThenProbed() {
        val servers = VpnGateParser.parse(
            csv(
                csvRow("udp-fast", "203.0.113.1", "10", "900000000",
                    "Japan", "JP", ovpn("203.0.113.1", 1194, "udp")),
                csvRow("tcp-other", "203.0.113.2", "20", "900000000",
                    "Japan", "JP", ovpn("203.0.113.2", 992, "tcp")),
                csvRow("tcp443-slow", "203.0.113.3", "500", "100000000",
                    "Japan", "JP", ovpn("203.0.113.3", 443, "tcp")),
                csvRow("tcp443-dead", "203.0.113.4", "30", "900000000",
                    "Japan", "JP", ovpn("203.0.113.4", 443, "tcp"))
            )
        )
        val sorted = VpnGateParser.sort(servers, FreeSort.PING, emptyMap())
        assertEquals("203.0.113.4", sorted[0].ip) // TCP 443 أولاً
        assertEquals("203.0.113.3", sorted[1].ip)
        assertEquals("203.0.113.2", sorted[2].ip) // TCP منفذ آخر
        assertEquals("203.0.113.1", sorted[3].ip) // UDP أخيراً رغم بينجه
        // الردّاد فعلياً أولاً، وغير المختبر بعده، والصامت
        // أخيراً دائماً حتى لو كان TCP 443 (مشكلة أحمد 2026-12-17)
        val dead = servers.first { it.ip == "203.0.113.4" }
        val alive = servers.first { it.ip == "203.0.113.3" }
        val measured = mapOf(dead.id to null, alive.id to 480)
        val probed = VpnGateParser.sort(servers, FreeSort.PING, measured)
        assertEquals("203.0.113.3", probed[0].ip)
        assertEquals("203.0.113.4", probed.last().ip)
    }

    @Test
    fun flagEmojiFromCountryCode() {
        assertEquals("🇯🇵", flagEmoji("JP"))
        assertEquals("🌐", flagEmoji(""))
        assertEquals("🌐", flagEmoji("J1"))
    }

    @Test
    fun vpnGateCsvHandlesUnquotedCommasInMessage() {
        // فواصل غير مقتبسة في Operator/Message تزحزح الأعمدة؛
        // config آخر حقل فيجب ألا يضيع الخادم
        val row = csvRow(
            "public-vpn-1", "203.0.113.20", "10", "1000000",
            "Japan", "JP", ovpn("203.0.113.20", 443, "tcp"),
            message = "free, fast, welcome"
        )
        val servers = VpnGateParser.parse(csv(row))
        assertEquals(1, servers.size)
        assertEquals(443, servers[0].port)
        assertEquals("VPN Gate", servers[0].source)
    }

    @Test
    fun freeXrayMergeInterleavesDedupsAndLabelsSources() {
        val a = listOf(
            ssLink("203.0.113.1", 8388, "US-a1"),
            ssLink("203.0.113.2", 8388, "US-a2"),
            ssLink("203.0.113.3", 8388, "US-a3")
        ).joinToString("\n")
        val b = listOf(
            ssLink("203.0.113.1", 8388, "US-duplicate-of-a1"),
            ssLink("198.51.100.9", 443, "DE-b1")
        ).joinToString("\n")
        val merged = FreeXrayParser.merge(
            listOf("srcA" to a, "srcB" to b), perSourceCap = 2
        )
        // حد كل مصدر 2، تناوب بين المصدرين، والمكرر مرة واحدة
        assertEquals(3, merged.size)
        assertEquals("srcA", merged[0].source)
        assertEquals("203.0.113.2", merged[1].parsed.host)
        assertEquals("198.51.100.9", merged[2].parsed.host)
        assertEquals("srcB", merged[2].source)
    }

    @Test
    fun freeXrayMergeSkipsBrokenSource() {
        val good = ssLink("203.0.113.7", 8388, "JP-node")
        val merged = FreeXrayParser.merge(
            listOf("broken" to "no links here", "good" to good)
        )
        assertEquals(1, merged.size)
        assertEquals("good", merged[0].source)
    }
}
