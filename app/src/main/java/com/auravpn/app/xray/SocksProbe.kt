package com.auravpn.app.xray

import java.net.InetSocketAddress
import java.net.Socket

/**
 * فحص اتصال حقيقي عبر SOCKS5 المحلي للنواة: CONNECT إلى وجهة معلومة
 * (1.1.1.1:443 افتراضياً). لا نعلن «متصل» قبل نجاحه، حتى لا يكون
 * النفق قائماً شكلياً والسيرفر ميتاً أو الرابط منتهياً.
 */
object SocksProbe {

    /**
     * @return true عند نجاح CONNECT (رد SOCKS5 ‏REP=0).
     * أي فشل/مهلة يعيد false دون رمي ودون تسريب تفاصيل.
     */
    fun probe(
        socksPort: Int,
        targetHost: String = "1.1.1.1",
        targetPort: Int = 443,
        timeoutMs: Int = 8_000,
        username: String = "",
        password: String = ""
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Int =
            (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(1)
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", socksPort), remaining())
                socket.soTimeout = remaining()
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                if (username.isEmpty()) {
                    out.write(byteArrayOf(0x05, 0x01, 0x00))
                } else {
                    out.write(byteArrayOf(0x05, 0x01, 0x02))
                }
                out.flush()
                val greeting = readFully(input, 2) ?: return false
                if (greeting[0] != 0x05.toByte()) return false
                if (username.isEmpty()) {
                    if (greeting[1] != 0x00.toByte()) return false
                } else {
                    if (greeting[1] != 0x02.toByte()) return false
                    val u = username.toByteArray(Charsets.UTF_8)
                    val pw = password.toByteArray(Charsets.UTF_8)
                    out.write(byteArrayOf(0x01, u.size.toByte()) + u + byteArrayOf(pw.size.toByte()) + pw)
                    out.flush()
                    val auth = readFully(input, 2) ?: return false
                    if (auth[0] != 0x01.toByte() || auth[1] != 0x00.toByte()) return false
                }
                // CONNECT إلى IPv4
                val ip = targetHost.split('.').map { it.toIntOrNull() }
                if (ip.size != 4 || ip.any { it == null || it !in 0..255 }) return false
                out.write(
                    byteArrayOf(
                        0x05, 0x01, 0x00, 0x01,
                        ip[0]!!.toByte(), ip[1]!!.toByte(),
                        ip[2]!!.toByte(), ip[3]!!.toByte(),
                        (targetPort shr 8).toByte(), targetPort.toByte()
                    )
                )
                out.flush()
                val head = readFully(input, 4) ?: return false
                if (head[0] != 0x05.toByte() || head[1] != 0x00.toByte()) return false
                // استهلاك عنوان الربط حسب نوعه حتى لا نغلق مبكراً بشكل مربك
                val addrLen = when (head[3].toInt()) {
                    0x01 -> 4
                    0x04 -> 16
                    0x03 -> (readFully(input, 1)?.get(0)?.toInt()?.and(0xFF)) ?: return false
                    else -> return false
                }
                readFully(input, addrLen + 2) ?: return false
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun readFully(input: java.io.InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) return null
            read += n
        }
        return buffer
    }
}
