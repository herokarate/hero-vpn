package com.auravpn.app.openvpn

import java.math.BigInteger
import java.net.InetAddress

/**
 * حساب مسارات CIDR (منطق نقي قابل للاختبار على JVM). Hero VPN GPL-3.0.
 *
 * OpenVPN يرسل عبر management مسارات مشمولة (عبر النفق) ومستثناة
 * (عبر البوابة الأصلية، مثل عنوان السيرفر نفسه مع redirect-gateway).
 * على Android 13+ يدعم VpnService.Builder.excludeRoute، لكن على الأقدم
 * يجب تحويل (مشمول − مستثنى) إلى قائمة مسارات موجبة فقط، وهو ما
 * تفعله [subtract] بطرح فترات عناوين ثم تفكيكها لأقل عدد CIDR.
 */
object CidrRoutes {

    data class Cidr(val address: String, val prefix: Int, val isV6: Boolean) {
        override fun toString(): String = "$address/$prefix"
    }

    private data class Interval(val start: BigInteger, val end: BigInteger, val bits: Int)

    /** تحليل "10.0.0.0/8" أو "::/0" أو عنوان مجرد (يُعامل /32 أو /128). */
    fun parse(value: String): Cidr? {
        val trimmed = value.trim()
        val slash = trimmed.lastIndexOf('/')
        val addrPart = if (slash >= 0) trimmed.substring(0, slash) else trimmed
        val prefixPart = if (slash >= 0) trimmed.substring(slash + 1) else null
        val bytes = parseIpBytes(addrPart) ?: return null
        val bits = bytes.size * 8
        // بادئة موجودة لكن فاسدة ("/abc" أو "/") تُرفض، لا تصبح /32 صامتاً
        val prefix = if (prefixPart == null) bits
            else prefixPart.toIntOrNull() ?: return null
        if (prefix !in 0..bits) return null
        val network = maskBytes(bytes, prefix)
        return Cidr(formatIp(network), prefix, bits == 128)
    }

    /** CIDR من عنوان وقناع شبكة IPv4 ‏("10.8.0.0", "255.255.255.0"). */
    fun fromIpAndNetmask(ip: String, netmask: String): Cidr? {
        val ipBytes = parseIpBytes(ip) ?: return null
        if (ipBytes.size != 4) return null
        val maskBytes = parseIpBytes(netmask) ?: return null
        if (maskBytes.size != 4) return null
        var prefix = 0
        var seenZero = false
        for (b in maskBytes) {
            for (i in 7 downTo 0) {
                val bit = (b.toInt() shr i) and 1
                if (bit == 1) {
                    if (seenZero) return null // قناع غير متصل
                    prefix++
                } else seenZero = true
            }
        }
        return Cidr(formatIp(maskBytes(ipBytes, prefix)), prefix, false)
    }

    /** طول البادئة من قناع IPv4، أو null إن لم يكن قناعاً صالحاً. */
    fun netmaskPrefix(netmask: String): Int? =
        fromIpAndNetmask("0.0.0.0", netmask)?.prefix

    /**
     * (المشمول − المستثنى) كقائمة CIDR موجبة دنيا، منفصلة لكل عائلة.
     * مدخلات غير صالحة تُتجاهل.
     */
    fun subtract(included: List<Cidr>, excluded: List<Cidr>): List<Cidr> {
        val result = mutableListOf<Cidr>()
        for (isV6 in listOf(false, true)) {
            val inc = merge(included.filter { it.isV6 == isV6 }.mapNotNull { toInterval(it) })
            val exc = merge(excluded.filter { it.isV6 == isV6 }.mapNotNull { toInterval(it) })
            var remaining = inc
            for (ex in exc) {
                remaining = remaining.flatMap { subtractInterval(it, ex) }
            }
            for (interval in remaining) result += intervalToCidrs(interval)
        }
        return result
    }

    /** هل يحتوي أي CIDR في القائمة على العنوان؟ */
    fun containsAny(cidrs: List<Cidr>, ip: String): Boolean {
        val bytes = parseIpBytes(ip) ?: return false
        val value = BigInteger(1, bytes)
        return cidrs.any { cidr ->
            val interval = toInterval(cidr) ?: return@any false
            interval.bits == bytes.size * 8 && value in interval.start..interval.end
        }
    }

    // ---- داخلي ----

    private fun parseIpBytes(value: String): ByteArray? {
        val v = value.trim()
        if (v.isEmpty()) return null
        if (v.contains(':')) {
            // IPv6: InetAddress لا يقوم بـ DNS لعناوين حرفية فيها ':'
            return try {
                val addr = InetAddress.getByName(v)
                if (addr.address.size == 16) addr.address else null
            } catch (e: Exception) {
                null
            }
        }
        val parts = v.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for ((i, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            val n = part.toInt()
            if (n !in 0..255) return null
            bytes[i] = n.toByte()
        }
        return bytes
    }

    private fun maskBytes(bytes: ByteArray, prefix: Int): ByteArray {
        val out = bytes.copyOf()
        for (i in out.indices) {
            val bitsHere = prefix - i * 8
            out[i] = when {
                bitsHere >= 8 -> out[i]
                bitsHere <= 0 -> 0
                else -> (out[i].toInt() and (0xFF shl (8 - bitsHere))).toByte()
            }
        }
        return out
    }

    private fun formatIp(bytes: ByteArray): String =
        InetAddress.getByAddress(bytes).hostAddress ?: bytes.joinToString(".")

    private fun toInterval(cidr: Cidr): Interval? {
        val bytes = parseIpBytes(cidr.address) ?: return null
        val bits = bytes.size * 8
        val start = BigInteger(1, maskBytes(bytes, cidr.prefix))
        val size = BigInteger.ONE.shiftLeft(bits - cidr.prefix)
        return Interval(start, start + size - BigInteger.ONE, bits)
    }

    private fun merge(intervals: List<Interval>): List<Interval> {
        if (intervals.isEmpty()) return emptyList()
        val sorted = intervals.sortedBy { it.start }
        val out = mutableListOf<Interval>()
        var current = sorted[0]
        for (next in sorted.drop(1)) {
            if (next.start <= current.end + BigInteger.ONE) {
                if (next.end > current.end) current = current.copy(end = next.end)
            } else {
                out += current
                current = next
            }
        }
        out += current
        return out
    }

    private fun subtractInterval(interval: Interval, ex: Interval): List<Interval> {
        if (ex.end < interval.start || ex.start > interval.end) return listOf(interval)
        val out = mutableListOf<Interval>()
        if (ex.start > interval.start) {
            out += interval.copy(end = ex.start - BigInteger.ONE)
        }
        if (ex.end < interval.end) {
            out += interval.copy(start = ex.end + BigInteger.ONE)
        }
        return out
    }

    private fun intervalToCidrs(interval: Interval): List<Cidr> {
        val out = mutableListOf<Cidr>()
        var start = interval.start
        val bits = interval.bits
        while (start <= interval.end) {
            // أكبر كتلة محاذاة عند start ولا تتجاوز النهاية
            val remaining = interval.end - start + BigInteger.ONE
            var blockBits = if (start == BigInteger.ZERO) bits
            else start.lowestSetBit.coerceAtMost(bits)
            while (BigInteger.ONE.shiftLeft(blockBits) > remaining) blockBits--
            val prefix = bits - blockBits
            val bytes = ByteArray(bits / 8)
            val raw = start.toByteArray()
            val copyLen = minOf(raw.size, bytes.size)
            System.arraycopy(raw, raw.size - copyLen, bytes, bytes.size - copyLen, copyLen)
            out += Cidr(formatIp(bytes), prefix, bits == 128)
            start += BigInteger.ONE.shiftLeft(blockBits)
        }
        return out
    }
}
