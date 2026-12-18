package com.auravpn.app.proxy

import com.auravpn.app.vpn.Diagnostics
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبارات بروكسي المشاركة وفحص الدولة على loopback فقط. */
class ShareProxyTest {

    private fun echoServer(): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    client.use { socket ->
                        val input = socket.getInputStream()
                        val output = socket.getOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            output.flush()
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        return server
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            assertTrue("انقطع الاتصال أثناء القراءة", read >= 0)
            offset += read
        }
        return buffer
    }

    @Test
    fun socks5AuthConnectRelay() {
        val echo = echoServer()
        val proxy = ProxyServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            preferredPort = 0,
            username = "hero1234",
            password = "secret-pass",
            allowPrivateTargets = true
        )
        proxy.start()
        try {
            Socket("127.0.0.1", proxy.port).use { socket ->
                socket.soTimeout = 5000
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                out.write(byteArrayOf(5, 1, 2)); out.flush()
                assertEquals(5, input.read())
                assertEquals(2, input.read())
                val user = "hero1234".toByteArray()
                val pass = "secret-pass".toByteArray()
                out.write(byteArrayOf(1, user.size.toByte()))
                out.write(user)
                out.write(byteArrayOf(pass.size.toByte()))
                out.write(pass)
                out.flush()
                assertEquals(1, input.read())
                assertEquals(0, input.read())
                val port = echo.localPort
                out.write(
                    byteArrayOf(
                        5, 1, 0, 1, 127, 0, 0, 1,
                        (port shr 8).toByte(), (port and 0xFF).toByte()
                    )
                )
                out.flush()
                val reply = readExactly(input, 10)
                assertEquals(0, reply[1].toInt())
                out.write("ping-hero".toByteArray()); out.flush()
                val echoed = readExactly(input, 9)
                assertEquals("ping-hero", String(echoed))
            }
        } finally {
            proxy.stop()
            echo.close()
        }
    }

    @Test
    fun socks5RejectsWrongPassword() {
        val proxy = ProxyServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            preferredPort = 0,
            username = "hero1234",
            password = "right-pass",
            allowPrivateTargets = true
        )
        proxy.start()
        try {
            Socket("127.0.0.1", proxy.port).use { socket ->
                socket.soTimeout = 5000
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                out.write(byteArrayOf(5, 1, 2)); out.flush()
                input.read(); input.read()
                val user = "hero1234".toByteArray()
                val pass = "wrong-pass".toByteArray()
                out.write(byteArrayOf(1, user.size.toByte()))
                out.write(user)
                out.write(byteArrayOf(pass.size.toByte()))
                out.write(pass)
                out.flush()
                assertEquals(1, input.read())
                assertEquals(1, input.read())
            }
        } finally {
            proxy.stop()
        }
    }

    @Test
    fun httpConnectRelayAndAuthRequired() {
        val echo = echoServer()
        val proxy = ProxyServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            preferredPort = 0,
            username = "hero1234",
            password = "secret-pass",
            allowPrivateTargets = true
        )
        proxy.start()
        try {
            // بدون مصادقة: 407
            Socket("127.0.0.1", proxy.port).use { socket ->
                socket.soTimeout = 5000
                socket.getOutputStream().write(
                    ("CONNECT 127.0.0.1:${echo.localPort} HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n\r\n").toByteArray()
                )
                socket.getOutputStream().flush()
                val response = socket.getInputStream().bufferedReader().readLine()
                assertTrue(response.contains("407"))
            }
            // بمصادقة: نفق وصدى
            Socket("127.0.0.1", proxy.port).use { socket ->
                socket.soTimeout = 5000
                val credentials = Base64.getEncoder()
                    .encodeToString("hero1234:secret-pass".toByteArray())
                socket.getOutputStream().write(
                    ("CONNECT 127.0.0.1:${echo.localPort} HTTP/1.1\r\n" +
                        "Host: 127.0.0.1\r\n" +
                        "Proxy-Authorization: Basic $credentials\r\n\r\n")
                        .toByteArray()
                )
                socket.getOutputStream().flush()
                val reader = socket.getInputStream().bufferedReader()
                assertTrue(reader.readLine().contains("200"))
                assertEquals("", reader.readLine())
                socket.getOutputStream().write("hello".toByteArray())
                socket.getOutputStream().flush()
                val buffer = CharArray(5)
                var offset = 0
                while (offset < 5) {
                    val read = reader.read(buffer, offset, 5 - offset)
                    assertTrue(read >= 0)
                    offset += read
                }
                assertEquals("hello", String(buffer))
            }
        } finally {
            proxy.stop()
            echo.close()
        }
    }

    @Test
    fun countryResponseParsesWithArabicName() {
        val info = Diagnostics.parseCountryResponse(
            """{"ip":"203.0.113.7","city":"Cairo","country_code":"EG",""" +
                """"country_name":"Egypt","org":"Example ISP"}"""
        )
        assertNotNull(info)
        assertEquals("203.0.113.7", info!!.ip)
        assertEquals("EG", info.countryCode)
        assertEquals("مصر", info.displayCountry)
        assertEquals("Cairo", info.city)
        assertNull(Diagnostics.parseCountryResponse("""{"error":true}"""))
        assertNull(Diagnostics.parseCountryResponse("not json"))
    }
}
