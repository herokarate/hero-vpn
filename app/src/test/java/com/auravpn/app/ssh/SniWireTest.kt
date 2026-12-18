package com.auravpn.app.ssh

import com.auravpn.app.data.SshConnectionMethod
import com.auravpn.app.data.SshProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * دليل محلي على السلك: خادم TCP محلي يلتقط ClientHello الذي يرسله
 * مسار TLS/SSH فعلاً ويقرأ امتداد server_name (SNI) من بايتاته،
 * بدل الاكتفاء بفحص الإعداد. الخادم لا يكمل المصافحة، فيفشل
 * الاتصال بعد إرسال ClientHello — وهذا مقصود وكافٍ للالتقاط.
 */
class SniWireTest {

    private class Capture {
        val payload = AtomicReference<String?>(null)
        val sni = AtomicReference<String?>(null)
        val sawClientHello = AtomicReference(false)
    }

    private fun profile(
        port: Int,
        method: SshConnectionMethod,
        sni: String = "",
        payload: String = ""
    ) = SshProfile(
        id = "sni-wire-test",
        name = "اختبار SNI",
        host = "127.0.0.1",
        sshPort = 22,
        tlsEnabled = true,
        tlsPort = port,
        sni = sni,
        payload = payload,
        connectionMethod = method,
        username = "hero",
        password = "synthetic"
    )

    /** يشغّل خادم الالتقاط، يتصل بالبروفايل، ويعيد ما التُقط وسطور السجل. */
    private fun capture(profile: (Int) -> SshProfile, readPayloadFirst: Boolean): Pair<Capture, List<String>> {
        val capture = Capture()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            runCatching {
                server.use { srv ->
                    srv.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val input = socket.getInputStream()
                        if (readPayloadFirst) {
                            capture.payload.set(readUntilDoubleCrlf(input))
                        }
                        val hello = readTlsRecord(input)
                        capture.sawClientHello.set(hello != null)
                        capture.sni.set(hello?.let { parseSni(it) })
                    }
                }
            }
        }
        val logs = mutableListOf<String>()
        val connection = SshConnection(
            profile = profile(server.localPort),
            protectSocket = { true },
            onPhase = {},
            log = { logs += it },
            onLearnedHostKey = {}
        )
        // المصافحة لن تكتمل (الخادم يغلق بعد الالتقاط) — الفشل متوقع
        runCatching { connection.connect() }
        connection.disconnect()
        worker.join(10_000)
        return capture to logs
    }

    @Test
    fun `sni method sends chosen hostname in client hello`() {
        val (capture, logs) = capture(
            { port -> profile(port, SshConnectionMethod.SNI, sni = "cdn.example.com") },
            readPayloadFirst = false
        )
        assertTrue("كان يجب التقاط ClientHello", capture.sawClientHello.get())
        assertEquals("cdn.example.com", capture.sni.get())
        assertTrue(logs.any { it.contains("SNI: cdn.example.com") })
    }

    @Test
    fun `direct method with ip host sends no sni and log says so`() {
        val (capture, logs) = capture(
            { port -> profile(port, SshConnectionMethod.DIRECT) },
            readPayloadFirst = false
        )
        assertTrue("كان يجب التقاط ClientHello", capture.sawClientHello.get())
        assertNull("عنوان IP لا يُرسل كـ SNI", capture.sni.get())
        assertTrue(logs.any { it.contains("مش هيتبعت مضيف SNI") })
    }

    @Test
    fun `payload crlf and sni placeholders expand then tls carries same sni`() {
        val (capture, _) = capture(
            { port ->
                profile(
                    port, SshConnectionMethod.PAYLOAD,
                    sni = "payload.example.com",
                    payload = "GET / HTTP/1.1[crlf]Host: [sni][crlf][crlf]"
                )
            },
            readPayloadFirst = true
        )
        assertEquals(
            "GET / HTTP/1.1\r\nHost: payload.example.com\r\n\r\n",
            capture.payload.get()
        )
        assertTrue("كان يجب التقاط ClientHello بعد الـ payload", capture.sawClientHello.get())
        assertEquals("payload.example.com", capture.sni.get())
    }

    // ---------- قراءة وتحليل بايتات TLS ----------

    private fun readUntilDoubleCrlf(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val tail = ArrayDeque<Int>()
        while (true) {
            val b = input.read()
            if (b < 0) break
            out.write(b)
            tail.addLast(b)
            if (tail.size > 4) tail.removeFirst()
            if (tail.toList() == listOf(13, 10, 13, 10)) break
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readFully(input: InputStream, count: Int): ByteArray? {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buf, read, count - read)
            if (n < 0) return null
            read += n
        }
        return buf
    }

    /** أول سجل TLS كاملاً (ترويسة 5 بايتات + الجسم)، أو null. */
    private fun readTlsRecord(input: InputStream): ByteArray? {
        val header = readFully(input, 5) ?: return null
        if (header[0].toInt() != 22) return null // handshake
        val length = ((header[3].toInt() and 0xFF) shl 8) or (header[4].toInt() and 0xFF)
        val body = readFully(input, length) ?: return null
        return header + body
    }

    /** استخراج server_name من ClientHello، أو null إن غاب الامتداد. */
    private fun parseSni(record: ByteArray): String? {
        var pos = 5 // بعد ترويسة السجل
        fun u8(): Int = record[pos++].toInt() and 0xFF
        fun u16(): Int = (u8() shl 8) or u8()
        fun skip(n: Int) { pos += n }

        if (u8() != 1) return null // ClientHello
        skip(3) // طول المصافحة
        skip(2) // إصدار العميل
        skip(32) // random
        skip(u8()) // session id
        skip(u16()) // cipher suites
        skip(u8()) // compression methods
        if (pos + 2 > record.size) return null
        val extensionsEnd = pos + 2 + u16()
        while (pos + 4 <= minOf(extensionsEnd, record.size)) {
            val type = u16()
            val length = u16()
            val dataStart = pos
            if (type == 0) { // server_name
                skip(2) // طول قائمة الأسماء
                if (u8() != 0) return null // host_name
                val nameLength = u16()
                return String(record, pos, nameLength, Charsets.UTF_8)
            }
            pos = dataStart + length
        }
        return null
    }
}
