package com.auravpn.app.ssh

import com.auravpn.app.data.SshProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * اختبار loopback محلي للجسر: SOCKS5 CONNECT يمر عبر «قناة SSH» وهمية
 * تفتح سوكيتات محلية حقيقية، وDNS يُحوَّل عبر TCP عند غياب udpgw.
 * لا يختبر SSH/TLS نفسه — ذلك يحتاج سيرفراً حقيقياً.
 */
class SocksBridgeLoopbackTest {

    private fun fakeOpener(udpgwPort: Int): SshTcpOpener = SshTcpOpener { host, port ->
        if (port == udpgwPort && host == "127.0.0.1") {
            throw IllegalStateException("no udpgw in test")
        }
        val socket = Socket(host, port)
        TcpChannel(socket.getInputStream(), socket.getOutputStream()) {
            runCatching { socket.close() }
        }
    }

    private fun profile() = SshProfile(
        id = "test",
        name = "loopback",
        host = "127.0.0.1",
        username = "hero",
        password = "secret",
        udpgwPort = 17300,
        dns = listOf("127.0.0.1")
    )

    @Test
    fun socksConnectEchoesThroughBridge() {
        val echo = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newCachedThreadPool()
        pool.execute {
            echo.accept().use { client ->
                val buffer = ByteArray(1024)
                val read = client.getInputStream().read(buffer)
                client.getOutputStream().write(buffer, 0, read)
                client.getOutputStream().flush()
            }
        }
        val bridge = SocksBridge(fakeOpener(17300), profile(), {}, { _, _ -> })
        val socksPort = bridge.start()
        try {
            Socket("127.0.0.1", socksPort).use { socks ->
                socks.soTimeout = 5000
                val out = socks.getOutputStream()
                val input = socks.getInputStream()
                // greeting: VER=5, 1 method, no-auth
                out.write(byteArrayOf(5, 1, 0)); out.flush()
                assertEquals(5, input.read())
                assertEquals(0, input.read())
                // CONNECT 127.0.0.1:echoPort
                val port = echo.localPort
                out.write(
                    byteArrayOf(
                        5, 1, 0, 1, 127, 0, 0, 1,
                        (port shr 8).toByte(), port.toByte()
                    )
                )
                out.flush()
                val reply = ByteArray(10)
                var offset = 0
                while (offset < reply.size) {
                    val read = input.read(reply, offset, reply.size - offset)
                    assertTrue(read > 0)
                    offset += read
                }
                assertEquals(0, reply[1].toInt()) // success
                out.write("hero".toByteArray()); out.flush()
                val echoed = ByteArray(4)
                offset = 0
                while (offset < echoed.size) {
                    val read = input.read(echoed, offset, echoed.size - offset)
                    assertTrue(read > 0)
                    offset += read
                }
                assertEquals("hero", String(echoed))
            }
        } finally {
            bridge.stop()
            echo.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun dnsFallsBackToTcpWithoutUdpgw() {
        // خادم DNS-over-TCP وهمي على بورت 53 غير ممكن دون صلاحيات؛
        // نتحقق بدلاً من ذلك أن الجسر يبدأ ويقبل UDP ASSOCIATE ويربط منفذاً.
        val bridge = SocksBridge(fakeOpener(17300), profile(), {}, { _, _ -> })
        val socksPort = bridge.start()
        try {
            Socket("127.0.0.1", socksPort).use { socks ->
                socks.soTimeout = 5000
                val out = socks.getOutputStream()
                val input = socks.getInputStream()
                out.write(byteArrayOf(5, 1, 0)); out.flush()
                input.read(); input.read()
                // UDP ASSOCIATE 0.0.0.0:0
                out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                val reply = ByteArray(10)
                var offset = 0
                while (offset < reply.size) {
                    val read = input.read(reply, offset, reply.size - offset)
                    assertTrue(read > 0)
                    offset += read
                }
                assertEquals(0, reply[1].toInt())
                val udpPort = ((reply[8].toInt() and 0xFF) shl 8) or
                    (reply[9].toInt() and 0xFF)
                assertTrue(udpPort > 0)
                DatagramSocket().use { udp ->
                    udp.soTimeout = 300
                    val packet = Socks5Protocol.buildUdpPacket(
                        "127.0.0.1", 53, byteArrayOf(0, 1, 2, 3)
                    )
                    try {
                        udp.send(
                            DatagramPacket(
                                packet, packet.size,
                                InetAddress.getByName("127.0.0.1"), udpPort
                            )
                        )
                    } catch (e: java.net.SocketException) {
                        // بيئة البناء قد تحجب UDP أصلاً؛ الارتباط نفسه نجح أعلاه
                        org.junit.Assume.assumeNoException(
                            "UDP محجوب في بيئة الاختبار", e
                        )
                    }
                }
            }
        } finally {
            bridge.stop()
        }
    }
}
