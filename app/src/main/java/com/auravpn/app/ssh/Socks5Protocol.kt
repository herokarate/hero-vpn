package com.auravpn.app.ssh

import com.auravpn.app.ui.L10n

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** طلب SOCKS5 محلَّل: أمر CONNECT ‏(1) أو UDP ASSOCIATE ‏(3) ووجهته. */
data class SocksRequest(val command: Int, val host: String, val port: Int)

/** حزمة UDP بصيغة SOCKS5 بعد فك ترويستها. */
class SocksUdpPacket(
    val host: String,
    val port: Int,
    val payload: ByteArray,
    /** طول الترويسة (RSV+FRAG+ATYP+العنوان+المنفذ) داخل الحزمة الأصلية. */
    val headerLength: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SocksUdpPacket) return false
        return host == other.host && port == other.port &&
            headerLength == other.headerLength && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = host.hashCode()
        result = 31 * result + port
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + headerLength
        return result
    }

    override fun toString(): String =
        "SocksUdpPacket(host=$host, port=$port, payload=${payload.size} bytes, headerLength=$headerLength)"
}

/**
 * خطأ بروتوكول SOCKS5. [replyCode] هو كود الرد المناسب لإرساله للعميل
 * (RFC 1928 §6) إن كان الاتصال ما يزال صالحاً للرد.
 */
class SocksProtocolException(message: String, val replyCode: Int = Socks5Protocol.REPLY_GENERAL_FAILURE) :
    IOException(message)

/**
 * نواة بروتوكول SOCKS5 (RFC 1928) بجافا نقية: تحية، طلب، رد، وترويسة UDP.
 * نطاق ضيق عمداً: CONNECT وUDP ASSOCIATE فقط، مصادقة username/password لجلسة واحدة (أو no-auth للاختبار)،
 * ورفض التجزئة (FRAG != 0). حدود أحجام صارمة على كل الحقول.
 */
object Socks5Protocol {

    const val VERSION = 0x05
    const val METHOD_NO_AUTH = 0x00
    const val METHOD_USER_PASS = 0x02
    const val METHOD_NO_ACCEPTABLE = 0xFF

    const val CMD_CONNECT = 0x01
    const val CMD_UDP_ASSOCIATE = 0x03

    const val ATYP_IPV4 = 0x01
    const val ATYP_DOMAIN = 0x03
    const val ATYP_IPV6 = 0x04

    const val REPLY_SUCCESS = 0x00
    const val REPLY_GENERAL_FAILURE = 0x01
    const val REPLY_NOT_ALLOWED = 0x02
    const val REPLY_NETWORK_UNREACHABLE = 0x03
    const val REPLY_HOST_UNREACHABLE = 0x04
    const val REPLY_CONNECTION_REFUSED = 0x05
    const val REPLY_COMMAND_NOT_SUPPORTED = 0x07
    const val REPLY_ADDRESS_TYPE_NOT_SUPPORTED = 0x08

    /** أكبر حجم لحزمة UDP واحدة (ترويسة + حمولة). */
    const val MAX_UDP_PACKET_SIZE = 65535

    // ------------------------------------------------------------------ تحية

    /**
     * يقرأ تحية العميل (VER, NMETHODS, METHODS) ويرد باختيار no-auth ‏(0x00)
     * إن عُرضت، وإلا يرد 0xFF. يعيد true عند قبول no-auth.
     */
    fun handleGreeting(
        input: InputStream,
        output: OutputStream,
        username: String = "",
        password: String = ""
    ): Boolean {
        val ver = readByte(input)
        if (ver != VERSION) {
            throw SocksProtocolException(L10n.t("إصدار SOCKS غير مدعوم"))
        }
        val nMethods = readByte(input)
        if (nMethods == 0) throw SocksProtocolException(L10n.t("تحية SOCKS بلا طرق مصادقة"))
        val methods = readFully(input, nMethods).map { it.toInt() and 0xFF }
        if (username.isEmpty()) {
            val accepted = METHOD_NO_AUTH in methods
            output.write(byteArrayOf(VERSION.toByte(), (if (accepted) METHOD_NO_AUTH else METHOD_NO_ACCEPTABLE).toByte()))
            output.flush()
            return accepted
        }
        if (METHOD_USER_PASS !in methods) {
            output.write(byteArrayOf(VERSION.toByte(), METHOD_NO_ACCEPTABLE.toByte()))
            output.flush()
            return false
        }
        output.write(byteArrayOf(VERSION.toByte(), METHOD_USER_PASS.toByte()))
        output.flush()
        // RFC 1929: VER(1) ULEN UNAME PLEN PASSWD
        if (readByte(input) != 0x01) return false
        val user = readFully(input, readByte(input)).toString(Charsets.UTF_8)
        val pass = readFully(input, readByte(input)).toString(Charsets.UTF_8)
        val ok = java.security.MessageDigest.isEqual(
            user.toByteArray(Charsets.UTF_8), username.toByteArray(Charsets.UTF_8)
        ) && java.security.MessageDigest.isEqual(
            pass.toByteArray(Charsets.UTF_8), password.toByteArray(Charsets.UTF_8)
        )
        output.write(byteArrayOf(0x01, if (ok) 0x00 else 0x01))
        output.flush()
        return ok
    }

    // ------------------------------------------------------------------ طلب

    /**
     * يقرأ طلباً (VER, CMD, RSV, ATYP, DST.ADDR, DST.PORT).
     * أوامر غير CONNECT/UDP ASSOCIATE تُرفض بعد قراءة العنوان كاملاً
     * (حتى يبقى التيار متزامناً) بـ [SocksProtocolException] كودها 0x07.
     */
    fun readRequest(input: InputStream): SocksRequest {
        val ver = readByte(input)
        if (ver != VERSION) throw SocksProtocolException(L10n.t("إصدار SOCKS غير مدعوم"))
        val cmd = readByte(input)
        val rsv = readByte(input)
        if (rsv != 0) throw SocksProtocolException(L10n.t("حقل RSV في طلب SOCKS يجب أن يكون صفراً"))
        val atyp = readByte(input)
        val host = readAddress(input, atyp)
        val port = (readByte(input) shl 8) or readByte(input)
        if (cmd != CMD_CONNECT && cmd != CMD_UDP_ASSOCIATE) {
            throw SocksProtocolException(L10n.t("أمر SOCKS غير مدعوم"), REPLY_COMMAND_NOT_SUPPORTED)
        }
        return SocksRequest(cmd, host, port)
    }

    // ------------------------------------------------------------------ رد

    /** يكتب رداً (VER, REP, RSV, ATYP, BND.ADDR, BND.PORT). */
    fun writeReply(
        output: OutputStream,
        replyCode: Int,
        boundHost: String = "0.0.0.0",
        boundPort: Int = 0,
    ) {
        require(replyCode in 0..255) { L10n.t("كود رد SOCKS خارج المدى") }
        require(boundPort in 0..65535) { L10n.t("منفذ الربط خارج المدى") }
        val address = encodeAddress(boundHost)
        val out = ByteArray(3 + address.size + 2)
        out[0] = VERSION.toByte()
        out[1] = replyCode.toByte()
        out[2] = 0
        address.copyInto(out, 3)
        out[out.size - 2] = (boundPort ushr 8).toByte()
        out[out.size - 1] = boundPort.toByte()
        output.write(out)
        output.flush()
    }

    fun writeSuccess(output: OutputStream, boundHost: String = "0.0.0.0", boundPort: Int = 0) =
        writeReply(output, REPLY_SUCCESS, boundHost, boundPort)

    fun writeFailure(output: OutputStream, replyCode: Int = REPLY_GENERAL_FAILURE) =
        writeReply(output, replyCode, "0.0.0.0", 0)

    // ------------------------------------------------------------------ UDP

    /**
     * يفك ترويسة SOCKS UDP ‏(RSV ‏2 بايت، FRAG، ATYP، العنوان، المنفذ)
     * من أول [length] بايت من [bytes]. يرفض RSV != 0 وFRAG != 0.
     */
    fun parseUdpPacket(bytes: ByteArray, length: Int = bytes.size): SocksUdpPacket {
        require(length in 0..bytes.size) { L10n.t("طول حزمة UDP خارج حدود المصفوفة") }
        if (length > MAX_UDP_PACKET_SIZE) {
            throw SocksProtocolException(L10n.t("حزمة SOCKS UDP أكبر من الحد المسموح"))
        }
        if (length < 4) throw SocksProtocolException(L10n.t("حزمة SOCKS UDP أقصر من الترويسة"))
        val rsv = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        if (rsv != 0) throw SocksProtocolException(L10n.t("حقل RSV في ترويسة SOCKS UDP يجب أن يكون صفراً"))
        val frag = bytes[2].toInt() and 0xFF
        if (frag != 0) throw SocksProtocolException(L10n.t("تجزئة SOCKS UDP غير مدعومة (FRAG != 0)"))
        val atyp = bytes[3].toInt() and 0xFF
        val (host, addressLength) = decodeAddress(bytes, 4, length, atyp)
        val portOffset = 4 + addressLength
        if (portOffset + 2 > length) throw SocksProtocolException(L10n.t("حزمة SOCKS UDP ناقصة المنفذ"))
        val port = ((bytes[portOffset].toInt() and 0xFF) shl 8) or
            (bytes[portOffset + 1].toInt() and 0xFF)
        val headerLength = portOffset + 2
        val payload = bytes.copyOfRange(headerLength, length)
        return SocksUdpPacket(host, port, payload, headerLength)
    }

    /** يبني حزمة SOCKS UDP كاملة (ترويسة + حمولة) نحو [host]:[port]. */
    fun buildUdpPacket(host: String, port: Int, payload: ByteArray): ByteArray {
        require(port in 0..65535) { L10n.t("منفذ UDP خارج المدى") }
        val address = encodeAddress(host)
        val total = 3 + address.size + 2 + payload.size
        require(total <= MAX_UDP_PACKET_SIZE) { L10n.t("حزمة SOCKS UDP أكبر من الحد المسموح") }
        val out = ByteArray(total)
        out[0] = 0
        out[1] = 0
        out[2] = 0 // FRAG
        address.copyInto(out, 3)
        val portOffset = 3 + address.size
        out[portOffset] = (port ushr 8).toByte()
        out[portOffset + 1] = port.toByte()
        payload.copyInto(out, portOffset + 2)
        return out
    }

    // ------------------------------------------------------------- عناوين

    /** يرمّز عنواناً مع بايت ATYP: IPv4 أو IPv6 (يحتوي ':') أو اسم نطاق. */
    private fun encodeAddress(host: String): ByteArray {
        require(host.isNotEmpty()) { L10n.t("العنوان فارغ") }
        parseIpv4(host)?.let { ip ->
            return byteArrayOf(ATYP_IPV4.toByte()) + ip
        }
        if (host.contains(':')) {
            val ip = parseIpv6(host)
                ?: throw IllegalArgumentException(L10n.t("عنوان IPv6 غير صالح"))
            return byteArrayOf(ATYP_IPV6.toByte()) + ip
        }
        // اسم نطاق: بايت طول + بايتات UTF-8، بلا أحرف تحكم/مسافات
        require(host.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("اسم النطاق يحتوي أحرفاً غير صالحة")
        }
        val bytes = host.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..255) { L10n.t("اسم النطاق أطول من 255 بايت") }
        return byteArrayOf(ATYP_DOMAIN.toByte(), bytes.size.toByte()) + bytes
    }

    private fun readAddress(input: InputStream, atyp: Int): String = when (atyp) {
        ATYP_IPV4 -> formatIpv4(readFully(input, 4), 0)
        ATYP_IPV6 -> formatIpv6(readFully(input, 16), 0)
        ATYP_DOMAIN -> {
            val len = readByte(input)
            if (len == 0) throw SocksProtocolException(L10n.t("اسم نطاق فارغ في طلب SOCKS"))
            decodeDomain(readFully(input, len))
        }
        else -> throw SocksProtocolException(
            L10n.t("نوع عنوان SOCKS غير مدعوم"), REPLY_ADDRESS_TYPE_NOT_SUPPORTED
        )
    }

    /** يعيد (العنوان كنص، عدد البايتات المستهلكة بعد ATYP). */
    private fun decodeAddress(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        atyp: Int,
    ): Pair<String, Int> = when (atyp) {
        ATYP_IPV4 -> {
            if (offset + 4 > length) throw SocksProtocolException(L10n.t("حزمة SOCKS UDP ناقصة عنوان IPv4"))
            formatIpv4(bytes, offset) to 4
        }
        ATYP_IPV6 -> {
            if (offset + 16 > length) throw SocksProtocolException(L10n.t("حزمة SOCKS UDP ناقصة عنوان IPv6"))
            formatIpv6(bytes, offset) to 16
        }
        ATYP_DOMAIN -> {
            if (offset + 1 > length) throw SocksProtocolException(L10n.t("حزمة SOCKS UDP ناقصة طول النطاق"))
            val len = bytes[offset].toInt() and 0xFF
            if (len == 0) throw SocksProtocolException(L10n.t("اسم نطاق فارغ في حزمة SOCKS UDP"))
            if (offset + 1 + len > length) {
                throw SocksProtocolException(L10n.t("حزمة SOCKS UDP ناقصة اسم النطاق"))
            }
            decodeDomain(bytes.copyOfRange(offset + 1, offset + 1 + len)) to (1 + len)
        }
        else -> throw SocksProtocolException(
            L10n.t("نوع عنوان SOCKS غير مدعوم"), REPLY_ADDRESS_TYPE_NOT_SUPPORTED
        )
    }

    private fun decodeDomain(bytes: ByteArray): String {
        val domain = String(bytes, Charsets.UTF_8)
        if (domain.isEmpty() || domain.any { it.isWhitespace() || it.isISOControl() }) {
            throw SocksProtocolException(L10n.t("اسم نطاق غير صالح في SOCKS"))
        }
        return domain
    }

    // ------------------------------------------------------------- IPv4/IPv6

    /** يعيد 4 بايتات إن كان [host] عنوان IPv4 صارماً (أربعة أعداد 0..255)، وإلا null. */
    private fun parseIpv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            if (part.length > 1 && part[0] == '0') return null // لا أصفار بادئة (غموض ثماني)
            val value = part.toInt()
            if (value > 255) return null
            out[index] = value.toByte()
        }
        return out
    }

    private fun formatIpv4(bytes: ByteArray, offset: Int): String =
        (0 until 4).joinToString(".") { (bytes[offset + it].toInt() and 0xFF).toString() }

    /** يحلّل IPv6 نصياً (مع ضغط :: وذيل IPv4 اختياري) إلى 16 بايت، أو null عند الخطأ. */
    private fun parseIpv6(host: String): ByteArray? {
        var text = host
        // ذيل IPv4 مثل ::ffff:1.2.3.4
        var v4Tail: ByteArray? = null
        if (text.contains('.')) {
            val lastColon = text.lastIndexOf(':')
            if (lastColon < 0) return null
            v4Tail = parseIpv4(text.substring(lastColon + 1)) ?: return null
            text = text.substring(0, lastColon + 1) + "0:0"
        }
        val doubleColon = text.indexOf("::")
        val groups: List<String> = if (doubleColon >= 0) {
            if (text.indexOf("::", doubleColon + 2) >= 0) return null
            val head = text.substring(0, doubleColon)
            val tail = text.substring(doubleColon + 2)
            val headGroups = if (head.isEmpty()) emptyList() else head.split(':')
            val tailGroups = if (tail.isEmpty()) emptyList() else tail.split(':')
            val missing = 8 - headGroups.size - tailGroups.size
            if (missing < 1) return null
            headGroups + List(missing) { "0" } + tailGroups
        } else {
            text.split(':')
        }
        if (groups.size != 8) return null
        val out = ByteArray(16)
        for ((index, group) in groups.withIndex()) {
            if (group.isEmpty() || group.length > 4) return null
            val value = group.toIntOrNull(16) ?: return null
            out[index * 2] = (value ushr 8).toByte()
            out[index * 2 + 1] = value.toByte()
        }
        v4Tail?.copyInto(out, 12)
        return out
    }

    private fun formatIpv6(bytes: ByteArray, offset: Int): String {
        val groups = IntArray(8) {
            ((bytes[offset + it * 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + it * 2 + 1].toInt() and 0xFF)
        }
        // أطول سلسلة أصفار (طولها >= 2) تُضغط إلى ::
        var bestStart = -1
        var bestLength = 0
        var i = 0
        while (i < 8) {
            if (groups[i] == 0) {
                var j = i
                while (j < 8 && groups[j] == 0) j++
                if (j - i > bestLength) {
                    bestStart = i
                    bestLength = j - i
                }
                i = j
            } else {
                i++
            }
        }
        if (bestLength < 2) {
            return groups.joinToString(":") { it.toString(16) }
        }
        val head = (0 until bestStart).joinToString(":") { groups[it].toString(16) }
        val tail = (bestStart + bestLength until 8).joinToString(":") { groups[it].toString(16) }
        return head + "::" + tail
    }

    // ------------------------------------------------------------- قراءة

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw EOFException(L10n.t("انقطع اتصال SOCKS أثناء القراءة"))
        return b and 0xFF
    }

    private fun readFully(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) throw EOFException(L10n.t("انقطع اتصال SOCKS أثناء القراءة"))
            read += n
        }
        return buffer
    }
}
