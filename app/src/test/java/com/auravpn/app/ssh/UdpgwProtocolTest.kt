package com.auravpn.app.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UdpgwProtocolTest {

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { values[it].toByte() }

    @Test
    fun encodeFrameIpv4ExactBytes() {
        // length LE=13 | flags=REBIND | conid LE=0x0201 | 8.8.8.8 | port BE=53 | payload
        val frame = UdpgwProtocol.encodeFrame(
            flags = UdpgwProtocol.FLAG_REBIND,
            conid = 0x0201,
            ip = "8.8.8.8",
            port = 53,
            payload = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte()),
        )
        assertArrayEquals(
            bytes(
                13, 0, // طول الجسم little-endian
                0x02, // FLAG_REBIND
                0x01, 0x02, // conid little-endian
                8, 8, 8, 8,
                0x00, 0x35, // port big-endian
                0xAA, 0xBB, 0xCC, 0xDD,
            ),
            frame,
        )
    }

    @Test
    fun decodeFrameIpv4() {
        val frame = bytes(
            11, 0, // طول الجسم
            0x04, // FLAG_DNS
            0x34, 0x12, // conid = 0x1234 little-endian
            1, 1, 1, 1,
            0x00, 0x35,
            0x01, 0x02,
        )
        val packet = UdpgwProtocol.decodeFrame(frame)
        assertEquals(UdpgwProtocol.FLAG_DNS, packet.flags)
        assertEquals(0x1234, packet.conid)
        assertEquals("1.1.1.1", packet.ip)
        assertEquals(53, packet.port)
        assertArrayEquals(byteArrayOf(1, 2), packet.payload)
    }

    @Test
    fun keepaliveFrameExactBytesAndDecode() {
        val frame = UdpgwProtocol.encodeKeepalive(conid = 7)
        assertArrayEquals(bytes(3, 0, 0x01, 7, 0), frame)
        val packet = UdpgwProtocol.decodeFrame(frame)
        assertTrue(packet.isKeepalive)
        assertEquals(7, packet.conid)
        assertEquals("", packet.ip)
        assertEquals(0, packet.port)
        assertEquals(0, packet.payload.size)
    }

    @Test
    fun ipv6FrameSetsFlagAndRoundTrips() {
        val frame = UdpgwProtocol.encodeFrame(
            flags = 0,
            conid = 1,
            ip = "2001:db8::1",
            port = 1234,
            payload = byteArrayOf(5),
        )
        // الجسم: 3 ترويسة + 16 عنوان + 2 منفذ + 1 حمولة = 22
        assertEquals(22, frame[0].toInt() and 0xFF)
        assertEquals(0, frame[1].toInt() and 0xFF)
        assertEquals(UdpgwProtocol.FLAG_IPV6, frame[2].toInt() and 0xFF)
        // المنفذ big-endian بعد العنوان: offset 2+3+16=21
        assertEquals(0x04, frame[21].toInt() and 0xFF)
        assertEquals(0xD2, frame[22].toInt() and 0xFF)

        val packet = UdpgwProtocol.decodeFrame(frame)
        assertTrue(packet.isIpv6)
        assertEquals("2001:db8::1", packet.ip)
        assertEquals(1234, packet.port)
        assertArrayEquals(byteArrayOf(5), packet.payload)
    }

    @Test
    fun peekBodyLengthLittleEndian() {
        assertEquals(0x1234, UdpgwProtocol.peekBodyLength(bytes(0x34, 0x12, 0x00)))
        assertEquals(-1, UdpgwProtocol.peekBodyLength(bytes(0x34)))
    }

    @Test
    fun decodeRejectsLengthMismatchAndUnknownFlags() {
        // حقل الطول يقول 99 لكن الإطار أقصر
        expectIllegalArgument {
            UdpgwProtocol.decodeFrame(bytes(99, 0, 0x00, 1, 0, 8, 8, 8, 8, 0, 53))
        }
        // علم غير معروف 0x10
        expectIllegalArgument {
            UdpgwProtocol.decodeFrame(bytes(9, 0, 0x10, 1, 0, 8, 8, 8, 8, 0, 53))
        }
        // keepalive بحمولة
        expectIllegalArgument {
            UdpgwProtocol.decodeFrame(bytes(4, 0, 0x01, 1, 0, 0xFF))
        }
        // عنوان ناقص
        expectIllegalArgument {
            UdpgwProtocol.decodeFrame(bytes(5, 0, 0x00, 1, 0, 8, 8))
        }
    }

    @Test
    fun encodeRejectsInvalid() {
        expectIllegalArgument {
            UdpgwProtocol.encodeFrame(UdpgwProtocol.FLAG_IPV6, 1, "8.8.8.8", 53, ByteArray(0))
        }
        expectIllegalArgument {
            UdpgwProtocol.encodeFrame(0, 70000, "8.8.8.8", 53, ByteArray(0))
        }
        expectIllegalArgument {
            UdpgwProtocol.encodeFrame(0, 1, "example.com", 53, ByteArray(0))
        }
        expectIllegalArgument {
            UdpgwProtocol.encodeFrame(
                UdpgwProtocol.FLAG_KEEPALIVE, 1, "", 0, byteArrayOf(1)
            )
        }
    }

    private fun expectIllegalArgument(block: () -> Unit) {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            return
        }
        fail("كان متوقعاً IllegalArgumentException")
    }
}
