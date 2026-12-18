package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/** روابط ومحتوى اصطناعي فقط — لا روابط اشتراك أو بيانات اعتماد حقيقية. */
class SubscriptionTest {

    private val uuid = "11111111-2222-3333-4444-555555555555"

    private fun vless(host: String, name: String = "Synthetic"): String =
        "vless://$uuid@$host:443?encryption=none&security=tls&sni=$host&type=tcp#$name"

    private fun vmessLink(): String {
        val json = """{"v":"2","ps":"Synthetic VMess","add":"vmess.example.com","port":"443",""" +
            """"id":"$uuid","aid":"0","scy":"auto","net":"ws","type":"none",""" +
            """"host":"cdn.example.com","path":"/ws","tls":"tls","sni":"sni.example.com"}"""
        return "vmess://" + Base64.getEncoder()
            .encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    private fun base64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    // ---------- تحليل المحتوى ----------

    @Test
    fun `plain links of all protocols`() {
        val ssUserInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("aes-256-gcm:synthetic-ss-pass".toByteArray(Charsets.UTF_8))
        val content = listOf(
            vless("a.example.com"),
            vmessLink(),
            "trojan://synthetic-pass@trojan.example.com:443?sni=trojan.example.com#Trojan",
            "ss://$ssUserInfo@ss.example.com:8388#SS"
        ).joinToString("\n")
        val result = SubscriptionParser.parse(content)
        assertEquals(4, result.links.size)
        assertEquals(0, result.failedCount)
        assertEquals(0, result.ignoredExtraCount)
        assertFalse(result.decodedFromBase64)
        assertEquals(
            listOf(
                XrayProtocol.VLESS, XrayProtocol.VMESS,
                XrayProtocol.TROJAN, XrayProtocol.SHADOWSOCKS
            ),
            result.links.map { it.link.protocol }
        )
        // النص الأصلي محفوظ كما هو للحفظ في البروفايل
        assertEquals(vless("a.example.com"), result.links[0].raw)
    }

    @Test
    fun `whole base64 wrapped and urlsafe without padding`() {
        val plain = listOf(vless("a.example.com"), vless("b.example.com"))
            .joinToString("\n")
        val wrapped = base64(plain).chunked(40).joinToString("\n")
        val result = SubscriptionParser.parse(wrapped)
        assertEquals(2, result.links.size)
        assertTrue(result.decodedFromBase64)

        val urlSafe = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(plain.toByteArray(Charsets.UTF_8))
        assertEquals(2, SubscriptionParser.parse(urlSafe).links.size)
    }

    @Test
    fun `double base64`() {
        val plain = vless("a.example.com")
        val result = SubscriptionParser.parse(base64(base64(plain)))
        assertEquals(1, result.links.size)
        assertTrue(result.decodedFromBase64)
    }

    @Test
    fun `mixed links base64 block comments and garbage`() {
        val block = base64(
            listOf(vless("b.example.com"), vless("c.example.com")).joinToString("\n")
        )
        val content = listOf(
            "# تعليق من المزوّد",
            vless("a.example.com"),
            "!!! سطر تالف !!!",
            block,
            "vless://not-a-uuid@bad.example.com:443?security=tls"
        ).joinToString("\n")
        val result = SubscriptionParser.parse(content)
        assertEquals(3, result.links.size)
        assertTrue(result.decodedFromBase64)
        // سطر تالف + رابط غير صالح
        assertEquals(2, result.failedCount)
    }

    @Test
    fun `duplicates removed preserving order`() {
        val content = listOf(
            vless("a.example.com"), vless("b.example.com"), vless("a.example.com")
        ).joinToString("\n")
        val result = SubscriptionParser.parse(content)
        assertEquals(2, result.links.size)
        assertEquals("a.example.com", result.links[0].link.host)
        assertEquals("b.example.com", result.links[1].link.host)
    }

    @Test
    fun `link count capped at 200 with extra reported`() {
        val content = (1..205).joinToString("\n") { vless("h$it.example.com", "S$it") }
        val result = SubscriptionParser.parse(content)
        assertEquals(SubscriptionParser.MAX_LINKS, result.links.size)
        assertEquals(5, result.ignoredExtraCount)
    }

    @Test
    fun `oversize content rejected`() {
        try {
            SubscriptionParser.parse("a".repeat(SubscriptionParser.MAX_CONTENT_BYTES + 1))
            fail("كان يجب رفض المحتوى الأكبر من الحد")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("2MB"))
        }
        try {
            SubscriptionParser.parseBytes(
                ByteArray(SubscriptionParser.MAX_CONTENT_BYTES + 1)
            )
            fail("كان يجب رفض البايتات الأكبر من الحد")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("2MB"))
        }
    }

    @Test
    fun `empty and linkless and all-invalid content rejected in arabic`() {
        for (content in listOf("", "   \n  ", "لا روابط هنا", base64("نص بلا روابط"))) {
            try {
                SubscriptionParser.parse(content)
                fail("كان يجب رفض محتوى بلا روابط صالحة")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
        try {
            SubscriptionParser.parse("vless://bad@x.example.com:443")
            fail("كان يجب رفض رابطاً وحيداً غير صالح")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("غير صالحة"))
            // الرسالة لا تحتوي أي جزء من المحتوى
            assertFalse(e.message!!.contains("x.example.com"))
        }
    }

    @Test
    fun `clash yaml gets a specific message`() {
        val yaml = "proxies:\n  - {name: x, type: vmess, server: a.example.com, port: 443}"
        try {
            SubscriptionParser.parse(yaml)
            fail("كان يجب رفض Clash YAML")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Clash"))
        }
    }

    @Test
    fun `bom and invalid utf8 bytes`() {
        val withBom = "\uFEFF" + vless("a.example.com")
        assertEquals(1, SubscriptionParser.parse(withBom).links.size)
        try {
            SubscriptionParser.parseBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41))
            fail("كان يجب رفض بايتات ليست UTF-8")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("UTF-8"))
        }
    }

    // ---------- رابط الاشتراك ----------

    @Test
    fun `https url accepted and fragment stripped`() {
        val url = "https://sub.example.com/api/v1/client/subscribe?token=synthetic-token"
        assertEquals(url, SubscriptionUrl.validate("  $url  "))
        assertEquals(url, SubscriptionUrl.validate("$url#fragment"))
        assertEquals(
            "https://sub_domain.example.com:8443/sub",
            SubscriptionUrl.validate("HTTPS://sub_domain.example.com:8443/sub")
        )
        assertEquals(
            "https://[2001:db8::1]:8443/sub",
            SubscriptionUrl.validate("https://[2001:db8::1]:8443/sub")
        )
    }

    @Test
    fun `http and other schemes rejected without leaking the url`() {
        val secret = "synthetic-secret-token"
        try {
            SubscriptionUrl.validate("http://sub.example.com/sub?token=$secret")
            fail("كان يجب رفض http")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("https"))
            assertFalse(e.message!!.contains(secret))
            assertFalse(e.message!!.contains("sub.example.com"))
        }
        for (bad in listOf(
            "ftp://sub.example.com/sub",
            "sub.example.com/sub",
            "https://",
            "https://sub.example.com:99999/sub",
            "https://sub.example.com:notaport/sub",
            "https://user:pass@sub.example.com/sub",
            "https://sub.example.com/sub with space",
            ""
        )) {
            try {
                SubscriptionUrl.validate(bad)
                fail("كان يجب رفض رابط غير صالح")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.isNotBlank())
                assertFalse(e.message!!.contains("synthetic"))
            }
        }
    }

    // ---------- نموذج الاشتراك ----------

    @Test
    fun `create defaults name and json roundtrip`() {
        val created = Subscription.create(
            "  ", "https://sub.example.com/sub?token=synthetic", 12
        )
        assertEquals("اشتراك", created.name)
        assertEquals(12, created.autoUpdateHours)
        assertTrue(created.profileIds.isEmpty())

        val full = Subscription(
            id = "id-1",
            name = "اشتراكي",
            url = "https://sub.example.com/sub?token=synthetic",
            autoUpdateHours = 24,
            lastUpdatedAtMillis = 1_700_000_000_000L,
            profileIds = listOf("p1", "p2")
        )
        assertEquals(full, Subscription.parse(full.toJson()))
    }

    @Test
    fun `stored http url and bad interval rejected on parse`() {
        val httpJson = """{"type":"hero-subscription","id":"x","name":"n",""" +
            """"url":"http://sub.example.com/sub","autoUpdateHours":0}"""
        try {
            Subscription.parse(httpJson)
            fail("كان يجب رفض رابط http محفوظ")
        } catch (e: IllegalArgumentException) {
            assertFalse(e.message!!.contains("sub.example.com"))
        }
        try {
            Subscription.create("n", "https://sub.example.com/sub", 3)
            fail("كان يجب رفض فاصل تحديث غير مدعوم")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun `auto update due logic`() {
        val base = Subscription(
            id = "id", name = "n", url = "https://sub.example.com/sub",
            autoUpdateHours = 6, lastUpdatedAtMillis = 1_000_000L
        )
        assertFalse(base.isDue(1_000_000L + 5 * 3_600_000L))
        assertTrue(base.isDue(1_000_000L + 6 * 3_600_000L))
        assertTrue(base.copy(lastUpdatedAtMillis = 0L).isDue(1_000_000L))
        assertFalse(base.copy(autoUpdateHours = 0).isDue(Long.MAX_VALUE / 2))
    }

    // ---------- بيانات الاستهلاك/الانتهاء من الترويسة ----------

    @Test
    fun `subscription userinfo header parsed in seconds`() {
        val info = SubscriptionUsageInfo.parseHeader(
            "upload=1000; download=2000; total=10000; expire=1798761600"
        )!!
        assertEquals(1000L, info.uploadBytes)
        assertEquals(2000L, info.downloadBytes)
        assertEquals(10000L, info.totalBytes)
        assertEquals(1_798_761_600_000L, info.expiresAtMillis)
    }

    @Test
    fun `subscription userinfo header accepts millis and ignores junk`() {
        val info = SubscriptionUsageInfo.parseHeader(
            "total=5000, expire=1798761600000, upload=-5, download=abc, foo=bar"
        )!!
        assertEquals(0L, info.uploadBytes)
        assertEquals(0L, info.downloadBytes)
        assertEquals(5000L, info.totalBytes)
        assertEquals(1_798_761_600_000L, info.expiresAtMillis)
        assertEquals(null, SubscriptionUsageInfo.parseHeader(null))
        assertEquals(null, SubscriptionUsageInfo.parseHeader(""))
        assertEquals(null, SubscriptionUsageInfo.parseHeader("foo=bar; x=y"))
    }

    @Test
    fun `usage info applies and preserves expiry when header omits it`() {
        val base = Subscription(
            id = "id", name = "n", url = "https://sub.example.com/sub",
            expiresAtMillis = 1_798_761_600_000L
        )
        val applied = SubscriptionUsageInfo(
            uploadBytes = 10L, downloadBytes = 20L, totalBytes = 100L,
            expiresAtMillis = 0L
        ).applyTo(base)
        assertEquals(30L, applied.usageUsedBytes)
        assertTrue(applied.hasUsageInfo)
        assertEquals(1_798_761_600_000L, applied.expiresAtMillis)
        assertEquals(applied, Subscription.parse(applied.toJson()))
    }

    @Test
    fun `old subscription json without usage fields still parses`() {
        val oldJson = """{"type":"hero-subscription","id":"x","name":"n",""" +
            """"url":"https://sub.example.com/sub","autoUpdateHours":0}"""
        val parsed = Subscription.parse(oldJson)
        assertFalse(parsed.hasUsageInfo)
        assertEquals(0L, parsed.expiresAtMillis)
    }
}
