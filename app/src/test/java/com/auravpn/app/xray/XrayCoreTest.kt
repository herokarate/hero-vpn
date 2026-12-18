package com.auravpn.app.xray

import com.auravpn.app.data.JsonMini
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** اختبار بناء/تحليل مغلف invoke وDNS النقي دون تحميل النواة native. */
class XrayCoreTest {

    @Test
    fun `invoke request envelope apiVersion 3`() {
        val json = XrayCore.buildInvokeRequest(
            "runXray", linkedMapOf("xrayJson" to "{\"outbounds\":[]}")
        )
        @Suppress("UNCHECKED_CAST")
        val root = JsonMini.parse(json) as Map<String, Any?>
        assertEquals(3L, root["apiVersion"])
        assertEquals("runXray", root["method"])
        @Suppress("UNCHECKED_CAST")
        val payload = root["payload"] as Map<String, Any?>
        assertEquals("{\"outbounds\":[]}", payload["xrayJson"])
    }

    @Test
    fun `invoke response success and failure`() {
        val data = XrayCore.parseInvokeResponse(
            """{"success":true,"data":{"running":true},"error":""}"""
        )
        assertEquals(true, data["running"])

        try {
            XrayCore.parseInvokeResponse(
                """{"success":false,"data":null,"error":"raw core error with config"}"""
            )
            fail("كان يجب الرمي")
        } catch (e: XrayCore.XrayException) {
            // الخطأ الخام من النواة لا يُسرَّب للمستخدم/السجل
            assertTrue(!(e.message ?: "").contains("raw core error"))
        }
    }

    @Test
    fun `dns servers prefer settings then profile then default`() {
        assertEquals(
            listOf("8.8.8.8", "8.8.4.4"),
            XrayCore.resolveDnsServers(listOf("8.8.8.8", "8.8.4.4"), listOf("1.1.1.1"))
        )
        // «حسب البروفايل» = قائمة فارغة من الإعدادات
        assertEquals(
            listOf("9.9.9.9"),
            XrayCore.resolveDnsServers(emptyList(), listOf("9.9.9.9"))
        )
        assertEquals(
            listOf("1.1.1.1", "9.9.9.9"),
            XrayCore.resolveDnsServers(emptyList(), emptyList())
        )
        // قيم فارغة/مسافات تُصفّى ولا تنتج قائمة فارغة
        assertEquals(
            listOf("1.1.1.1"),
            XrayCore.resolveDnsServers(listOf(" ", ""), listOf("1.1.1.1"))
        )
    }

    @Test
    fun `dns endpoint formatting ipv4 and ipv6`() {
        assertEquals("1.1.1.1:53", XrayCore.dnsServerEndpoint("1.1.1.1"))
        assertEquals("[2606:4700:4700::1111]:53", XrayCore.dnsServerEndpoint("2606:4700:4700::1111"))
        assertEquals("[::1]:53", XrayCore.dnsServerEndpoint("[::1]"))
    }

    @Test
    fun `apply dns servers to xray config preserves rest`() {
        val config = """{"log":{"loglevel":"warning"},""" +
            """"dns":{"servers":["1.1.1.1"],"queryStrategy":"UseIPv4"},""" +
            """"outbounds":[{"tag":"proxy","protocol":"vless"}]}"""
        val updated = XrayCore.applyDnsServersToConfig(config, listOf("8.8.8.8", "8.8.4.4"))
        @Suppress("UNCHECKED_CAST")
        val root = JsonMini.parse(updated) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val dns = root["dns"] as Map<String, Any?>
        assertEquals(listOf("8.8.8.8", "8.8.4.4"), dns["servers"])
        // queryStrategy الموجودة تُحفظ وبقية الإعداد لا تُمس
        assertEquals("UseIPv4", dns["queryStrategy"])
        assertTrue(root.containsKey("outbounds"))
        assertTrue(root.containsKey("log"))
    }

    @Test
    fun `apply dns servers adds section and ignores empty or broken config`() {
        val updated = XrayCore.applyDnsServersToConfig(
            """{"outbounds":[]}""", listOf("9.9.9.9")
        )
        @Suppress("UNCHECKED_CAST")
        val root = JsonMini.parse(updated) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val dns = root["dns"] as Map<String, Any?>
        assertEquals(listOf("9.9.9.9"), dns["servers"])
        assertEquals("UseIP", dns["queryStrategy"])

        val original = """{"dns":{"servers":["1.1.1.1"]}}"""
        assertEquals(original, XrayCore.applyDnsServersToConfig(original, emptyList()))
        assertEquals("not json", XrayCore.applyDnsServersToConfig("not json", listOf("8.8.8.8")))
    }
}
