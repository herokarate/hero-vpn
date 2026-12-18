package com.auravpn.app.ssh

import com.auravpn.app.ui.L10n

/** حزمة badvpn-udpgw مفكوكة من إطار TCP. */
class UdpgwPacket(
    val flags: Int,
    val conid: Int,
    /** عنوان IP الوجهة/المصدر كنص؛ فارغ في إطار keepalive (بلا عنوان). */
    val ip: String,
    /** المنفذ؛ صفر في إطار keepalive. */
    val port: Int,
    val payload: ByteArray,
) {
    val isKeepalive: Boolean get() = flags and UdpgwProtocol.FLAG_KEEPALIVE != 0
    val isIpv6: Boolean get() = flags and UdpgwProtocol.FLAG_IPV6 != 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is UdpgwPacket) return false
        return flags == other.flags && conid == other.conid && ip == other.ip &&
            port == other.port && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = flags
        result = 31 * result + conid
        result = 31 * result + ip.hashCode()
        result = 31 * result + port
        result = 31 * result + payload.contentHashCode()
        return result
    }

    override fun toString(): String =
        "UdpgwPacket(flags=$flags, conid=$conid, ip=$ip, port=$port, payload=${payload.size} bytes)"
}

/**
 * بروتوكول badvpn-udpgw كما في مصدر badvpn ‏(protocol/udpgw_proto.h
 * وprotocol/packetproto.h): إطار على تيار TCP صيغته:
 *
 * ```
 * length  uint16 little-endian  (طول كل ما بعد حقل الطول)
 * flags   uint8
 * conid   uint16 little-endian
 * address 4 بايت IPv4، أو 16 بايت IPv6 عند FLAG_IPV6 — بترتيب الشبكة
 * port    uint16 big-endian (ترتيب الشبكة)
 * payload بقية الإطار
 * ```
 *
 * إطار keepalive جسمه الترويسة فقط (flags+conid، بلا عنوان ولا حمولة).
 * الأعلام: KEEPALIVE=0x01، REBIND=0x02، DNS=0x04، IPV6=0x08.
 */
object UdpgwProtocol {

    const val FLAG_KEEPALIVE = 0x01
    const val FLAG_REBIND = 0x02
    const val FLAG_DNS = 0x04
    const val FLAG_IPV6 = 0x08

    private const val KNOWN_FLAGS = FLAG_KEEPALIVE or FLAG_REBIND or FLAG_DNS or FLAG_IPV6
    private const val HEADER_SIZE = 3 // flags + conid
    private const val IPV4_ADDRESS_SIZE = 4 + 2 // ip + port
    private const val IPV6_ADDRESS_SIZE = 16 + 2

    /** أكبر طول جسم إطار (بعد حقل الطول). */
    const val MAX_BODY_SIZE = 0xFFFF

    /**
     * يبني إطاراً كاملاً جاهزاً للكتابة على تيار TCP.
     *
     * عند [FLAG_KEEPALIVE] يُبنى إطار بلا عنوان/حمولة وتُتجاهل [ip]/[port]،
     * ويجب أن تكون [payload] فارغة. علم [FLAG_IPV6] يُضبط تلقائياً من صيغة
     * [ip] (وجود ':')؛ تمريره صراحة مع IPv4 أو العكس خطأ.
     */
    fun encodeFrame(
        flags: Int,
        conid: Int,
        ip: String,
        port: Int,
        payload: ByteArray,
    ): ByteArray {
        require(flags in 0..255 && flags and KNOWN_FLAGS.inv() == 0) {
            L10n.t("أعلام udpgw غير معروفة")
        }
        require(conid in 0..0xFFFF) { L10n.t("conid خارج المدى 0..65535") }

        if (flags and FLAG_KEEPALIVE != 0) {
            require(payload.isEmpty()) { L10n.t("إطار keepalive لا يحمل حمولة") }
            val frame = ByteArray(2 + HEADER_SIZE)
            writeLengthAndHeader(frame, flags, conid)
            return frame
        }

        require(port in 0..65535) { L10n.t("منفذ udpgw خارج المدى") }
        val ipBytes = parseIp(ip)
            ?: throw IllegalArgumentException(L10n.t("عنوان IP غير صالح لحزمة udpgw"))
        val isV6 = ipBytes.size == 16
        // صيغة العنوان لا لبس فيها: نضبط FLAG_IPV6 تلقائياً لعناوين IPv6،
        // ونرفض تمريره صراحة مع عنوان IPv4.
        if (!isV6) {
            require(flags and FLAG_IPV6 == 0) { L10n.t("FLAG_IPV6 مع عنوان IPv4") }
        }
        val effectiveFlags = if (isV6) flags or FLAG_IPV6 else flags

        val bodySize = HEADER_SIZE + ipBytes.size + 2 + payload.size
        require(bodySize <= MAX_BODY_SIZE) { L10n.t("حزمة udpgw أكبر من الحد المسموح") }

        val frame = ByteArray(2 + bodySize)
        writeLengthAndHeader(frame, effectiveFlags, conid)
        ipBytes.copyInto(frame, 2 + HEADER_SIZE)
        val portOffset = 2 + HEADER_SIZE + ipBytes.size
        frame[portOffset] = (port ushr 8).toByte() // big-endian
        frame[portOffset + 1] = port.toByte()
        payload.copyInto(frame, portOffset + 2)
        return frame
    }

    /** إطار keepalive جاهز (يصفّر مؤقّت فصل العميل على السيرفر). */
    fun encodeKeepalive(conid: Int = 0): ByteArray =
        encodeFrame(FLAG_KEEPALIVE, conid, "", 0, ByteArray(0))

    /**
     * يفك إطاراً كاملاً من أول [length] بايت من [bytes] (يشمل حقل الطول).
     * صارم: حقل الطول يجب أن يطابق [length] تماماً.
     */
    fun decodeFrame(bytes: ByteArray, length: Int = bytes.size): UdpgwPacket {
        require(length in 0..bytes.size) { L10n.t("طول إطار udpgw خارج حدود المصفوفة") }
        if (length < 2 + HEADER_SIZE) {
            throw IllegalArgumentException(L10n.t("إطار udpgw أقصر من الترويسة"))
        }
        val bodyLength = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        if (bodyLength != length - 2) {
            throw IllegalArgumentException(L10n.t("حقل طول إطار udpgw لا يطابق طول الإطار"))
        }
        val flags = bytes[2].toInt() and 0xFF
        if (flags and KNOWN_FLAGS.inv() != 0) {
            throw IllegalArgumentException(L10n.t("أعلام udpgw غير معروفة"))
        }
        val conid = (bytes[3].toInt() and 0xFF) or ((bytes[4].toInt() and 0xFF) shl 8)

        if (flags and FLAG_KEEPALIVE != 0) {
            if (bodyLength != HEADER_SIZE) {
                throw IllegalArgumentException(L10n.t("إطار keepalive يجب أن يكون ترويسة فقط"))
            }
            return UdpgwPacket(flags, conid, "", 0, ByteArray(0))
        }

        val isV6 = flags and FLAG_IPV6 != 0
        val addressSize = if (isV6) IPV6_ADDRESS_SIZE else IPV4_ADDRESS_SIZE
        if (bodyLength < HEADER_SIZE + addressSize) {
            throw IllegalArgumentException(L10n.t("إطار udpgw ناقص العنوان"))
        }
        val ipOffset = 2 + HEADER_SIZE
        val ipLength = addressSize - 2
        val ip = if (isV6) formatIpv6(bytes, ipOffset) else formatIpv4(bytes, ipOffset)
        val portOffset = ipOffset + ipLength
        val port = ((bytes[portOffset].toInt() and 0xFF) shl 8) or
            (bytes[portOffset + 1].toInt() and 0xFF)
        val payload = bytes.copyOfRange(portOffset + 2, length)
        return UdpgwPacket(flags, conid, ip, port, payload)
    }

    /**
     * يقرأ طول الجسم من أول بايتين (little-endian) إن توفرا، ليعرف القارئ
     * كم بايتاً إضافياً يحتاج لإكمال الإطار. يعيد -1 إن نقصت البايتات.
     */
    fun peekBodyLength(bytes: ByteArray, offset: Int = 0, available: Int = bytes.size - offset): Int {
        require(offset >= 0 && available >= 0 && offset + available <= bytes.size) {
            L10n.t("حدود قراءة طول udpgw غير صالحة")
        }
        if (available < 2) return -1
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun writeLengthAndHeader(frame: ByteArray, flags: Int, conid: Int) {
        val bodyLength = frame.size - 2
        frame[0] = bodyLength.toByte() // little-endian
        frame[1] = (bodyLength ushr 8).toByte()
        frame[2] = flags.toByte()
        frame[3] = conid.toByte() // little-endian
        frame[4] = (conid ushr 8).toByte()
    }

    // ------------------------------------------------------------- IP نصي

    private fun parseIp(ip: String): ByteArray? =
        if (ip.contains(':')) parseIpv6(ip) else parseIpv4(ip)

    private fun parseIpv4(ip: String): ByteArray? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toInt()
            if (value > 255) return null
            out[index] = value.toByte()
        }
        return out
    }

    private fun formatIpv4(bytes: ByteArray, offset: Int): String =
        (0 until 4).joinToString(".") { (bytes[offset + it].toInt() and 0xFF).toString() }

    private fun parseIpv6(ip: String): ByteArray? {
        var text = ip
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
        if (bestLength < 2) return groups.joinToString(":") { it.toString(16) }
        val head = (0 until bestStart).joinToString(":") { groups[it].toString(16) }
        val tail = (bestStart + bestLength until 8).joinToString(":") { groups[it].toString(16) }
        return head + "::" + tail
    }
}
