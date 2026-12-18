package com.auravpn.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبار منطق التشخيص النقي دون شبكة. */
class DiagnosticsTest {

    @Test
    fun `parse ip response ipv4 ipv6 and garbage`() {
        assertEquals("203.0.113.7", Diagnostics.parseIpResponse("203.0.113.7\n"))
        assertEquals("2001:db8::1", Diagnostics.parseIpResponse("2001:db8::1"))
        assertNull(Diagnostics.parseIpResponse("not an ip"))
        assertNull(Diagnostics.parseIpResponse("999.1.1.1"))
        assertNull(Diagnostics.parseIpResponse(""))
        assertEquals(true, Diagnostics.isIpLiteral("192.0.2.1"))
        assertEquals(false, Diagnostics.isIpLiteral("vpn.example.com"))
    }

    @Test
    fun `parse endpoint host port and ipv6`() {
        assertEquals("vpn.example.com" to 1194, Diagnostics.parseEndpoint("vpn.example.com:1194"))
        assertEquals("192.0.2.1" to 443, Diagnostics.parseEndpoint("192.0.2.1:443"))
        assertEquals("2001:db8::1" to 1194, Diagnostics.parseEndpoint("[2001:db8::1]:1194"))
        assertNull(Diagnostics.parseEndpoint("vpn.example.com"))
        assertNull(Diagnostics.parseEndpoint("vpn.example.com:0"))
        assertNull(Diagnostics.parseEndpoint("vpn.example.com:70000"))
        assertNull(Diagnostics.parseEndpoint(""))
    }

    @Test
    fun `visible log lines after clear`() {
        val log = listOf("a", "b", "c")
        // دون مسح: الكل ظاهر
        assertEquals(log, Diagnostics.visibleLogLines(log, emptyList()))
        // مسح ثم سطور جديدة
        assertEquals(
            listOf("d"),
            Diagnostics.visibleLogLines(listOf("a", "b", "c", "d"), log)
        )
        // مسح دون سطور جديدة: فارغ
        assertEquals(emptyList<String>(), Diagnostics.visibleLogLines(log, log))
        // انزياح عند امتلاء السجل (حد أقصى): يظهر الجديد فقط
        assertEquals(
            listOf("d", "e"),
            Diagnostics.visibleLogLines(listOf("c", "d", "e"), log)
        )
        // اتصال جديد صفّر السجل: يعرض الجديد كاملاً
        assertEquals(
            listOf("x", "y"),
            Diagnostics.visibleLogLines(listOf("x", "y"), log)
        )
    }



    @Test
    fun `leak verdict consistent when configured dns matches expected`() {
        val assessment = Diagnostics.evaluateLeak(
            publicIp = "203.0.113.7",
            // egress مختلف حرفياً: طبيعي مع مزود كبير، لا يقلب الحكم وحده
            resolverIp = "198.51.100.9",
            configuredDns = listOf("1.1.1.1", "1.0.0.1"),
            expectedDns = listOf("1.1.1.1", "1.0.0.1"),
            tunnelConnected = true
        )
        assertEquals(Diagnostics.LeakVerdict.CONSISTENT, assessment.verdict)
        assertTrue(assessment.details.any { it.contains("203.0.113.7") })
        assertTrue(assessment.details.any { it == Diagnostics.LEAK_LIMITS })
    }

    @Test
    fun `leak verdict warns when configured dns differs`() {
        val assessment = Diagnostics.evaluateLeak(
            publicIp = "203.0.113.7",
            resolverIp = "192.0.2.53",
            configuredDns = listOf("192.0.2.53"),
            expectedDns = listOf("1.1.1.1"),
            tunnelConnected = true
        )
        assertEquals(Diagnostics.LeakVerdict.CONFIGURED_DIFFERS, assessment.verdict)
    }

    @Test
    fun `leak verdict tunnel off and no expected and failure`() {
        assertEquals(
            Diagnostics.LeakVerdict.TUNNEL_OFF,
            Diagnostics.evaluateLeak(
                "203.0.113.7", "192.0.2.53",
                listOf("192.0.2.53"), listOf("1.1.1.1"), tunnelConnected = false
            ).verdict
        )
        assertEquals(
            Diagnostics.LeakVerdict.NO_EXPECTED,
            Diagnostics.evaluateLeak(
                "203.0.113.7", "192.0.2.53",
                listOf("192.0.2.53"), emptyList(), tunnelConnected = true
            ).verdict
        )
        assertEquals(
            Diagnostics.LeakVerdict.CHECK_FAILED,
            Diagnostics.evaluateLeak(
                null, null, emptyList(), listOf("1.1.1.1"), tunnelConnected = true
            ).verdict
        )
    }

    @Test
    fun `parse dns txt response with compression pointer`() {
        // رد DNS مصنوع: سؤال واحد وإجابة TXT واحدة باسم مضغوط
        val question = byteArrayOf(
            1, 'o'.code.toByte(), 1, 'o'.code.toByte(),
            6, 'm'.code.toByte(), 'y'.code.toByte(), 'a'.code.toByte(),
            'd'.code.toByte(), 'd'.code.toByte(), 'r'.code.toByte(),
            0, // نهاية الاسم
            0, 16, 0, 1 // TXT, IN
        )
        val txt = "203.0.113.53"
        val answer = byteArrayOf(
            0xC0.toByte(), 12, // مؤشر ضغط لاسم السؤال
            0, 16, 0, 1, // TXT, IN
            0, 0, 0, 60, // TTL
            0, (txt.length + 1).toByte(),
            txt.length.toByte()
        ) + txt.toByteArray(Charsets.UTF_8)
        val header = byteArrayOf(
            0, 1, 0x81.toByte(), 0x80.toByte(),
            0, 1, 0, 1, 0, 0, 0, 0
        )
        assertEquals(
            listOf(txt),
            Diagnostics.parseDnsTxtResponse(header + question + answer)
        )
        assertEquals(emptyList<String>(), Diagnostics.parseDnsTxtResponse(ByteArray(0)))
        assertEquals(
            emptyList<String>(),
            Diagnostics.parseDnsTxtResponse(byteArrayOf(1, 2, 3))
        )
    }

    @Test
    fun `udp verdicts distinguish dns blocked silent unreachable`() {
        assertEquals(
            Diagnostics.UdpVerdict.ENDPOINT_DNS_FAIL,
            Diagnostics.evaluateUdp(false, true, true, false, 1194).verdict
        )
        assertEquals(
            Diagnostics.UdpVerdict.UDP_BLOCKED,
            Diagnostics.evaluateUdp(true, false, false, false, 1194).verdict
        )
        val silent = Diagnostics.evaluateUdp(true, true, false, false, 1194)
        assertEquals(Diagnostics.UdpVerdict.UDP_OK_SERVER_SILENT, silent.verdict)
        assertTrue(silent.summary.contains("1194"))
        assertEquals(
            Diagnostics.UdpVerdict.UDP_OK_SERVER_SILENT,
            Diagnostics.evaluateUdp(true, false, true, false, 1194).verdict
        )
        assertEquals(
            Diagnostics.UdpVerdict.ENDPOINT_PORT_UNREACHABLE,
            Diagnostics.evaluateUdp(true, true, false, true, 1194).verdict
        )
    }

    @Test
    fun `dns query and stun request shapes`() {
        val query = Diagnostics.buildDnsQuery(0x1234, "example.com")
        assertEquals(0x12, query[0].toInt() and 0xFF)
        assertEquals(0x34, query[1].toInt() and 0xFF)
        assertEquals(7, query[12].toInt())
        assertEquals(1, query[query.size - 3].toInt()) // QTYPE A
        val request = Diagnostics.buildStunBindingRequest()
        assertEquals(20, request.size)
        assertEquals(0x21, request[4].toInt())
        val response = request.copyOf()
        response[0] = 0x01; response[1] = 0x01
        assertTrue(Diagnostics.isStunBindingResponse(response, 20, request))
        response[8] = (response[8] + 1).toByte()
        assertEquals(false, Diagnostics.isStunBindingResponse(response, 20, request))
    }
}
