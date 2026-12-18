package com.auravpn.app.dns

import com.auravpn.app.data.DnsProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsPacketTest {

    private fun dnsQueryPayload(): ByteArray = byteArrayOf(
        0x12, 0x34, 0x01, 0x00,
        0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        7, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(),
        'm'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(),
        'e'.code.toByte(),
        3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
        0x00, 0x00, 0x01, 0x00, 0x01
    )

    private fun ipv4UdpPacket(
        src: ByteArray = byteArrayOf(198.toByte(), 18, 0, 2),
        dst: ByteArray = byteArrayOf(94, 140.toByte(), 14, 14),
        srcPort: Int = 53000,
        dstPort: Int = 53,
        payload: ByteArray = dnsQueryPayload(),
        protocol: Int = 17,
        fragment: Int = 0
    ): ByteArray {
        val total = 20 + 8 + payload.size
        val packet = ByteArray(total)
        packet[0] = 0x45
        packet[2] = (total shr 8).toByte()
        packet[3] = total.toByte()
        packet[4] = 0xAB.toByte()
        packet[5] = 0xCD.toByte()
        packet[6] = (fragment shr 8).toByte()
        packet[7] = fragment.toByte()
        packet[8] = 64
        packet[9] = protocol.toByte()
        src.copyInto(packet, 12)
        dst.copyInto(packet, 16)
        packet[20] = (srcPort shr 8).toByte()
        packet[21] = srcPort.toByte()
        packet[22] = (dstPort shr 8).toByte()
        packet[23] = dstPort.toByte()
        val udpLength = 8 + payload.size
        packet[24] = (udpLength shr 8).toByte()
        packet[25] = udpLength.toByte()
        payload.copyInto(packet, 28)
        return packet
    }

    @Test
    fun parseQueryExtractsDnsPayload() {
        val packet = ipv4UdpPacket()
        val query = DnsPacket.parseQuery(packet, packet.size)
        assertNotNull(query)
        query!!
        assertEquals(53000, query.sourcePort)
        assertEquals(53, query.destinationPort)
        assertEquals("94.140.14.14", query.destinationIpText)
        assertArrayEquals(dnsQueryPayload(), query.payload)
    }

    @Test
    fun parseQueryRejectsNonDnsAndFragments() {
        val tcp = ipv4UdpPacket(protocol = 6)
        assertNull(DnsPacket.parseQuery(tcp, tcp.size))
        val wrongPort = ipv4UdpPacket(dstPort = 853)
        assertNull(DnsPacket.parseQuery(wrongPort, wrongPort.size))
        val fragmented = ipv4UdpPacket(fragment = 0x2000)
        assertNull(DnsPacket.parseQuery(fragmented, fragmented.size))
        assertNull(DnsPacket.parseQuery(ByteArray(10), 10))
    }

    @Test
    fun buildResponseSwapsAddressesAndChecksumsValidate() {
        val packet = ipv4UdpPacket()
        val query = DnsPacket.parseQuery(packet, packet.size)!!
        val responsePayload = dnsQueryPayload().also {
            it[2] = 0x81.toByte(); it[3] = 0x80.toByte()
        }
        val response = DnsPacket.buildResponse(query, responsePayload)
        // المصدر صار خادم DNS والوجهة صارت الجهاز، والمنافذ معكوسة
        assertArrayEquals(
            byteArrayOf(94, 140.toByte(), 14, 14), response.copyOfRange(12, 16)
        )
        assertArrayEquals(
            byteArrayOf(198.toByte(), 18, 0, 2), response.copyOfRange(16, 20)
        )
        assertEquals(53, u16(response, 20))
        assertEquals(53000, u16(response, 22))
        // بصمة رأس IP: مجموع الكلمات مع البصمة = 0xFFFF
        assertEquals(0xFFFF, wordSum(response, 0, 20))
        // بصمة UDP مع الرأس الزائف
        var sum = wordSum(response, 12, 8) + 17 + (response.size - 20)
        sum += wordSum(response, 20, response.size - 20)
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        assertEquals(0xFFFF, sum)
        assertArrayEquals(responsePayload, response.copyOfRange(28, response.size))
    }

    @Test
    fun blockedResponseDetectsSinkholeAnswers() {
        val blocked = dnsResponse(answerRdata = byteArrayOf(0, 0, 0, 0), type = 1)
        assertTrue(DnsPacket.isBlockedResponse(blocked))
        val normal = dnsResponse(
            answerRdata = byteArrayOf(93, 184.toByte(), 216.toByte(), 34), type = 1
        )
        assertFalse(DnsPacket.isBlockedResponse(normal))
        val blocked6 = dnsResponse(answerRdata = ByteArray(16), type = 28)
        assertTrue(DnsPacket.isBlockedResponse(blocked6))
        // طلب (ليس رداً) لا يُعد حجباً
        assertFalse(DnsPacket.isBlockedResponse(dnsQueryPayload()))
    }

    private fun dnsResponse(answerRdata: ByteArray, type: Int): ByteArray {
        val question = dnsQueryPayload().copyOfRange(12, dnsQueryPayload().size)
        val header = byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x80.toByte(),
            0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00
        )
        val answer = ByteArray(12 + answerRdata.size)
        answer[0] = 0xC0.toByte(); answer[1] = 0x0C // مؤشر لاسم السؤال
        answer[2] = (type shr 8).toByte(); answer[3] = type.toByte()
        answer[4] = 0; answer[5] = 1 // IN
        answer[9] = 60 // TTL
        answer[10] = (answerRdata.size shr 8).toByte()
        answer[11] = answerRdata.size.toByte()
        answerRdata.copyInto(answer, 12)
        return header + question + answer
    }

    @Test
    fun serversResolveProvidersAndCustom() {
        assertEquals(
            listOf("94.140.14.14", "94.140.15.15"),
            DnsOnlyServers.resolve(DnsProvider.ADGUARD, "", "")
        )
        assertEquals(
            listOf("8.8.8.8", "8.8.4.4"),
            DnsOnlyServers.resolve(DnsProvider.GOOGLE, "", "")
        )
        // PROFILE لا معنى له هنا: الافتراضي AdGuard
        assertEquals(
            listOf("94.140.14.14", "94.140.15.15"),
            DnsOnlyServers.resolve(DnsProvider.PROFILE, "", "")
        )
        assertEquals(
            listOf("9.9.9.9"),
            DnsOnlyServers.resolve(DnsProvider.CUSTOM, " 9.9.9.9 ", "غير صالح")
        )
        assertTrue(
            DnsOnlyServers.resolve(DnsProvider.CUSTOM, "", "").isEmpty()
        )
        assertFalse(DnsOnlyServers.providers.contains(DnsProvider.PROFILE))
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun wordSum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var i = offset
        while (i + 1 < offset + length) {
            sum += u16(data, i)
            i += 2
        }
        if (i < offset + length) sum += (data[i].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum
    }
}
