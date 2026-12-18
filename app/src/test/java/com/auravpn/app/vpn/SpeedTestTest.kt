package com.auravpn.app.vpn

import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * اختبار قياس السرعة: حسابات نقية، وقياس فعلي على خادم HTTP
 * loopback محلي يحاكي نقاط __down/__up، دون شبكة خارجية.
 */
class SpeedTestTest {

    // ---- حسابات نقية ----

    @Test
    fun `mbps converts bytes and time`() {
        // 10MB في ثانية = 80 Mbps
        assertEquals(80.0, SpeedTestMath.mbps(10_000_000, 1_000), 0.001)
        assertEquals(8.0, SpeedTestMath.mbps(1_000_000, 1_000), 0.001)
        assertEquals(0.0, SpeedTestMath.mbps(0, 1_000), 0.0)
        assertEquals(0.0, SpeedTestMath.mbps(1_000_000, 0), 0.0)
    }

    @Test
    fun `ping summary handles successes failures and jitter`() {
        val stats = SpeedTestMath.summarizePing(listOf(10L, 20L, null, 30L, 20L))
        assertEquals(5, stats.attempts)
        assertEquals(4, stats.successes)
        assertEquals(10L, stats.minMs)
        assertEquals(20L, stats.medianMs)
        assertEquals(20.0, stats.averageMs!!, 0.001)
        // فروق متتالية: 10,10,10
        assertEquals(10.0, stats.jitterMs!!, 0.001)
        assertEquals(20.0, stats.lossPercent, 0.001)

        val empty = SpeedTestMath.summarizePing(listOf(null, null))
        assertEquals(0, empty.successes)
        assertNull(empty.minMs)
        assertNull(empty.medianMs)
        assertNull(empty.jitterMs)
        assertEquals(100.0, empty.lossPercent, 0.001)
    }

    @Test
    fun `median average jitter edge cases`() {
        assertNull(SpeedTestMath.median(emptyList()))
        assertEquals(5L, SpeedTestMath.median(listOf(5L)))
        assertEquals(15L, SpeedTestMath.median(listOf(10L, 20L)))
        assertNull(SpeedTestMath.average(emptyList()))
        assertNull(SpeedTestMath.jitterMs(listOf(10L)))
        assertEquals(0.0, SpeedTestMath.jitterMs(listOf(10L, 10L, 10L))!!, 0.001)
    }

    @Test
    fun `progress fraction and suggested size are clamped`() {
        assertEquals(0.5, SpeedTestMath.progressFraction(50, 100)!!, 0.001)
        assertEquals(1.0, SpeedTestMath.progressFraction(150, 100)!!, 0.001)
        assertNull(SpeedTestMath.progressFraction(50, 0))
        // 80 Mbps لخمس ثوانٍ = 50MB
        assertEquals(50_000_000L, SpeedTestMath.suggestedBytesFor(80.0, 5.0))
        assertEquals(1_000_000L, SpeedTestMath.suggestedBytesFor(0.1, 5.0))
        assertEquals(100_000_000L, SpeedTestMath.suggestedBytesFor(10_000.0, 5.0))
        assertEquals(1_000_000L, SpeedTestMath.suggestedBytesFor(0.0))
    }

    @Test
    fun `formatting is human readable`() {
        assertEquals("12.4 Mbps", SpeedTestMath.formatMbps(12.36))
        assertEquals("500 Kbps", SpeedTestMath.formatMbps(0.5))
        assertEquals("—", SpeedTestMath.formatMbps(null))
        assertEquals("10.0 MB", SpeedTestMath.formatBytes(10_000_000))
        assertEquals("512 بايت", SpeedTestMath.formatBytes(512))
    }

    // ---- قياس فعلي على loopback ----

    /**
     * خادم HTTP بسيط يحاكي Cloudflare: __down?bytes=N يرجع N بايت،
     * و__up يقرأ الجسم كاملاً ثم يرد 200. طلب تنزيل ضخم
     * (>1MB) يتأخر عمداً لاختبار الإلغاء.
     */
    private class FakeSpeedServer : AutoCloseable {
        private val serverSocket = ServerSocket(0)
        private val running = AtomicBoolean(true)
        val baseUrl: String get() = "http://127.0.0.1:${serverSocket.localPort}"

        private val thread = Thread {
            while (running.get()) {
                val socket = runCatching { serverSocket.accept() }.getOrNull()
                    ?: break
                Thread { handle(socket) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; start() }

        private fun handle(socket: Socket) {
            socket.use { client ->
                val input = client.getInputStream()
                val header = readHeader(input) ?: return
                val requestLine = header.lineSequence().firstOrNull().orEmpty()
                val contentLength = header.lineSequence()
                    .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
                // قراءة جسم الرفع كاملاً قبل الرد
                var remaining = contentLength
                val buffer = ByteArray(16 * 1024)
                while (remaining > 0) {
                    val read = input.read(
                        buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()
                    )
                    if (read < 0) break
                    remaining -= read
                }
                val downloadBytes = Regex("bytes=(\\d+)")
                    .find(requestLine)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                if (downloadBytes > 1_000_000L) {
                    Thread.sleep(3_000) // لاختبار الإلغاء أثناء الانتظار
                }
                val output = client.getOutputStream()
                val head = "HTTP/1.1 200 OK\r\n" +
                    "Content-Length: $downloadBytes\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(head.toByteArray(Charsets.US_ASCII))
                var sent = 0L
                val chunk = ByteArray(16 * 1024) { 'x'.code.toByte() }
                while (sent < downloadBytes) {
                    val toWrite = minOf(chunk.size.toLong(), downloadBytes - sent).toInt()
                    output.write(chunk, 0, toWrite)
                    sent += toWrite
                }
                output.flush()
            }
        }

        private fun readHeader(input: InputStream): String? {
            val bytes = mutableListOf<Byte>()
            var matched = 0
            val terminator = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
            while (bytes.size < 64 * 1024) {
                val next = input.read()
                if (next < 0) return null
                bytes += next.toByte()
                matched = if (next.toByte() == terminator[matched]) {
                    matched + 1
                } else if (next.toByte() == terminator[0]) {
                    1
                } else {
                    0
                }
                if (matched == terminator.size) break
            }
            return String(bytes.toByteArray(), Charsets.US_ASCII)
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    @Test
    fun `full run against loopback measures all phases`() = runBlocking {
        FakeSpeedServer().use { server ->
            val tester = SpeedTester(
                SpeedTestConfig(
                    downloadBytes = 256_000,
                    uploadBytes = 128_000,
                    pingAttempts = 3,
                    baseUrl = server.baseUrl
                )
            )
            val progress = mutableListOf<SpeedTestProgress>()
            val result = tester.run { progress += it }
            assertNotNull(result.ping)
            assertEquals(3, result.ping!!.attempts)
            assertEquals(3, result.ping.successes)
            assertEquals(256_000L, result.downloadedBytes)
            assertEquals(128_000L, result.uploadedBytes)
            assertTrue(result.downloadMbps!! > 0.0)
            assertTrue(result.uploadMbps!! > 0.0)
            assertTrue(progress.any { it.phase == SpeedPhase.DOWNLOAD })
            assertTrue(progress.any { it.phase == SpeedPhase.UPLOAD })
            assertEquals(SpeedPhase.DONE, progress.last().phase)
        }
    }

    @Test
    fun `cancellation interrupts a stuck download promptly`() = runBlocking {
        FakeSpeedServer().use { server ->
            val tester = SpeedTester(
                SpeedTestConfig(
                    downloadBytes = 5_000_000, // الخادم يؤخر هذا الحجم 3 ثوانٍ
                    uploadBytes = 1_000,
                    pingAttempts = 1,
                    baseUrl = server.baseUrl
                )
            )
            val startedAt = System.nanoTime()
            val job = async { tester.download() }
            delay(300)
            job.cancel()
            try {
                job.await()
                fail("كان يجب أن يُلغى القياس")
            } catch (expected: CancellationException) {
                // متوقع
            }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            assertTrue(
                "الإلغاء استغرق ${elapsedMs}ms، كان يجب أن يقطع الانتظار",
                elapsedMs < 2_500
            )
        }
    }

    @Test
    fun `unreachable endpoint fails with safe exception`() = runBlocking {
        // منفذ مغلق على loopback: فتحه ثم إغلاقه للحصول على رقم حر
        val closedPort = ServerSocket(0).use { it.localPort }
        val tester = SpeedTester(
            SpeedTestConfig(
                downloadBytes = 1_000,
                uploadBytes = 1_000,
                pingAttempts = 1,
                connectTimeoutMs = 2_000,
                readTimeoutMs = 2_000,
                baseUrl = "http://127.0.0.1:$closedPort"
            )
        )
        try {
            tester.run()
            fail("كان يجب أن يفشل القياس كلياً")
        } catch (expected: SpeedTestException) {
            assertTrue(expected.message!!.contains("تعذر قياس السرعة"))
        }
    }
}
