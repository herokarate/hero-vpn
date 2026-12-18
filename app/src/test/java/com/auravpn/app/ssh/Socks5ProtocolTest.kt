package com.auravpn.app.ssh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Socks5ProtocolTest {

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { values[it].toByte() }

    // -------------------------------------------------------------- تحية

    @Test
    fun greetingAcceptsNoAuth() {
        val input = ByteArrayInputStream(bytes(0x05, 0x02, 0x00, 0x02))
        val output = ByteArrayOutputStream()
        assertTrue(Socks5Protocol.handleGreeting(input, output))
        assertArrayEquals(bytes(0x05, 0x00), output.toByteArray())
    }

    @Test
    fun greetingRejectsWhenNoAuthNotOffered() {
        val input = ByteArrayInputStream(bytes(0x05, 0x01, 0x02))
        val output = ByteArrayOutputStream()
        assertFalse(Socks5Protocol.handleGreeting(input, output))
        assertArrayEquals(bytes(0x05, 0xFF), output.toByteArray())
    }

    @Test
    fun greetingRejectsWrongVersion() {
        val input = ByteArrayInputStream(bytes(0x04, 0x01, 0x00))
        expectSocksError { Socks5Protocol.handleGreeting(input, ByteArrayOutputStream()) }
    }

    // -------------------------------------------------------------- طلب

    @Test
    fun connectIpv4Request() {
        // VER CMD RSV ATYP=IPv4 93.184.216.34 :443
        val input = ByteArrayInputStream(
            bytes(0x05, 0x01, 0x00, 0x01, 93, 184, 216, 34, 0x01, 0xBB)
        )
        val request = Socks5Protocol.readRequest(input)
        assertEquals(SocksRequest(Socks5Protocol.CMD_CONNECT, "93.184.216.34", 443), request)
    }

    @Test
    fun udpAssociateDomainRequest() {
        val domain = "example.com".toByteArray(Charsets.UTF_8)
        val input = ByteArrayInputStream(
            bytes(0x05, 0x03, 0x00, 0x03, domain.size) + domain + bytes(0x00, 0x35)
        )
        val request = Socks5Protocol.readRequest(input)
        assertEquals(
            SocksRequest(Socks5Protocol.CMD_UDP_ASSOCIATE, "example.com", 53),
            request,
        )
    }

    @Test
    fun connectIpv6Request() {
        // 2001:db8::1 منفذ 8080
        val addr = bytes(
            0x20, 0x01, 0x0D, 0xB8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x01
        )
        val input = ByteArrayInputStream(bytes(0x05, 0x01, 0x00, 0x04) + addr + bytes(0x1F, 0x90))
        val request = Socks5Protocol.readRequest(input)
        assertEquals("2001:db8::1", request.host)
        assertEquals(8080, request.port)
    }

    @Test
    fun unsupportedCommandRejectedWithCode7() {
        // BIND = 2
        val input = ByteArrayInputStream(
            bytes(0x05, 0x02, 0x00, 0x01, 1, 2, 3, 4, 0x00, 0x50)
        )
        val e = expectSocksError { Socks5Protocol.readRequest(input) }
        assertEquals(Socks5Protocol.REPLY_COMMAND_NOT_SUPPORTED, e.replyCode)
    }

    @Test
    fun unsupportedAddressTypeRejectedWithCode8() {
        val input = ByteArrayInputStream(bytes(0x05, 0x01, 0x00, 0x02))
        val e = expectSocksError { Socks5Protocol.readRequest(input) }
        assertEquals(Socks5Protocol.REPLY_ADDRESS_TYPE_NOT_SUPPORTED, e.replyCode)
    }

    // -------------------------------------------------------------- رد

    @Test
    fun successReplyBytes() {
        val output = ByteArrayOutputStream()
        Socks5Protocol.writeSuccess(output, "127.0.0.1", 1080)
        assertArrayEquals(
            bytes(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0x04, 0x38),
            output.toByteArray(),
        )
    }

    @Test
    fun failureReplyBytes() {
        val output = ByteArrayOutputStream()
        Socks5Protocol.writeFailure(output, Socks5Protocol.REPLY_CONNECTION_REFUSED)
        assertArrayEquals(
            bytes(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0),
            output.toByteArray(),
        )
    }

    // -------------------------------------------------------------- UDP

    @Test
    fun udpPacketRoundTripIpv4() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val packet = Socks5Protocol.buildUdpPacket("8.8.8.8", 53, payload)
        assertArrayEquals(
            bytes(0, 0, 0, 0x01, 8, 8, 8, 8, 0x00, 0x35, 1, 2, 3, 4),
            packet,
        )
        val parsed = Socks5Protocol.parseUdpPacket(packet)
        assertEquals("8.8.8.8", parsed.host)
        assertEquals(53, parsed.port)
        assertEquals(10, parsed.headerLength)
        assertArrayEquals(payload, parsed.payload)
    }

    @Test
    fun udpPacketRoundTripDomainAndIpv6() {
        val domainPacket = Socks5Protocol.buildUdpPacket("example.com", 53, byteArrayOf(9))
        val parsedDomain = Socks5Protocol.parseUdpPacket(domainPacket)
        assertEquals("example.com", parsedDomain.host)
        assertEquals(53, parsedDomain.port)
        assertArrayEquals(byteArrayOf(9), parsedDomain.payload)

        val v6Packet = Socks5Protocol.buildUdpPacket("2001:db8::1", 1234, byteArrayOf(7, 7))
        val parsedV6 = Socks5Protocol.parseUdpPacket(v6Packet)
        assertEquals("2001:db8::1", parsedV6.host)
        assertEquals(1234, parsedV6.port)
        assertEquals(22, parsedV6.headerLength)
    }

    @Test
    fun udpPacketRejectsFragmentationAndBadRsv() {
        val frag = bytes(0, 0, 0x01, 0x01, 8, 8, 8, 8, 0, 53)
        expectSocksError { Socks5Protocol.parseUdpPacket(frag) }
        val rsv = bytes(0, 0x01, 0, 0x01, 8, 8, 8, 8, 0, 53)
        expectSocksError { Socks5Protocol.parseUdpPacket(rsv) }
    }

    @Test
    fun udpPacketRejectsTruncated() {
        expectSocksError { Socks5Protocol.parseUdpPacket(bytes(0, 0, 0)) }
        expectSocksError {
            Socks5Protocol.parseUdpPacket(bytes(0, 0, 0, 0x01, 8, 8)) // عنوان ناقص
        }
        expectSocksError {
            // نطاق معلن أطول من الحزمة
            Socks5Protocol.parseUdpPacket(bytes(0, 0, 0, 0x03, 10, 'a'.code, 'b'.code))
        }
    }

    @Test
    fun parseUdpPacketRespectsLength() {
        val packet = Socks5Protocol.buildUdpPacket("8.8.8.8", 53, byteArrayOf(1, 2, 3)) +
            byteArrayOf(99, 99) // بايتات زائدة خارج الطول
        val parsed = Socks5Protocol.parseUdpPacket(packet, packet.size - 2)
        assertArrayEquals(byteArrayOf(1, 2, 3), parsed.payload)
    }

    private fun expectSocksError(block: () -> Unit): SocksProtocolException {
        try {
            block()
        } catch (e: SocksProtocolException) {
            return e
        }
        fail("كان متوقعاً SocksProtocolException")
        throw AssertionError("unreachable")
    }
}
