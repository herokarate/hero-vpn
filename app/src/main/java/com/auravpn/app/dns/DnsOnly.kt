package com.auravpn.app.dns

import com.auravpn.app.data.DnsProvider
import com.auravpn.app.data.effectiveDnsServers
import com.auravpn.app.data.isValidIpv4

/**
 * وضع «DNS فقط»: نفق محلي على الجهاز يعترض طلبات DNS وحدها ويعيد
 * توجيهها لخادم DNS يختاره المستخدم (Google/AdGuard/…)، بينما يمر
 * باقي الترافيك مباشرة على الشبكة كما هو — لا يتغير IP ولا الدولة،
 * ولا يوجد أي خادم VPN. الآلية: VpnService بمسارات /32 لخوادم DNS
 * المختارة فقط، فلا يدخل النفقَ إلا حزم DNS الموجهة إليها، ونعيد
 * إرسالها بسوكيت محمي (protect) إلى الخادم نفسه ونكتب الرد في النفق.
 *
 * هذا الملف منطق نقي قابل للاختبار: اختيار الخوادم، وتحليل حزم
 * IPv4/UDP الخاصة بـ DNS، وبناء حزم الرد، وكشف ردود الحجب
 * (0.0.0.0 / ::) التي ترجعها خوادم حجب الإعلانات.
 */
object DnsOnlyServers {

    /** المزوّدات المتاحة في وضع DNS فقط (PROFILE لا معنى له هنا). */
    val providers: List<DnsProvider> = listOf(
        DnsProvider.ADGUARD,
        DnsProvider.GOOGLE,
        DnsProvider.CLOUDFLARE,
        DnsProvider.QUAD9,
        DnsProvider.CUSTOM
    )

    /**
     * خوادم DNS الفعلية للوضع. PROFILE تُعامل كـ AdGuard (الافتراضي)،
     * وCUSTOM ترجع العناوين الصالحة فقط — فارغة إن لم يوجد عنوان صالح،
     * وعلى الواجهة/الخدمة حينها رفض التشغيل برسالة واضحة.
     */
    fun resolve(
        provider: DnsProvider,
        customPrimary: String,
        customSecondary: String
    ): List<String> {
        val effective = if (provider == DnsProvider.PROFILE) {
            DnsProvider.ADGUARD
        } else {
            provider
        }
        return effectiveDnsServers(effective, customPrimary, customSecondary)
            .filter { isValidIpv4(it) }
            .distinct()
            .take(2)
    }
}

/** طلب DNS واحد مستخرج من حزمة IPv4/UDP داخل النفق المحلي. */
data class DnsQueryPacket(
    val sourceIp: ByteArray,
    val sourcePort: Int,
    val destinationIp: ByteArray,
    val destinationPort: Int,
    val ipId: Int,
    val payload: ByteArray
) {
    val destinationIpText: String
        get() = destinationIp.joinToString(".") { (it.toInt() and 0xFF).toString() }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DnsQueryPacket) return false
        return sourcePort == other.sourcePort &&
            destinationPort == other.destinationPort &&
            ipId == other.ipId &&
            sourceIp.contentEquals(other.sourceIp) &&
            destinationIp.contentEquals(other.destinationIp) &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = sourceIp.contentHashCode()
        result = 31 * result + sourcePort
        result = 31 * result + destinationIp.contentHashCode()
        result = 31 * result + destinationPort
        result = 31 * result + ipId
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

object DnsPacket {

    const val DNS_PORT = 53
    private const val IPV4_HEADER = 20
    private const val UDP_HEADER = 8
    private const val PROTOCOL_UDP = 17
    private const val PROTOCOL_TCP = 6

    /**
     * تحليل حزمة من النفق: IPv4 غير مجزأة، UDP، وجهتها منفذ 53.
     * أي شيء آخر يرجع null ليُتجاهل بصمت (المسارات /32 تضمن أصلاً
     * ألا يصلنا إلا DNS، لكن لا نثق بذلك وحده).
     */
    fun parseQuery(packet: ByteArray, length: Int): DnsQueryPacket? {
        if (length < IPV4_HEADER + UDP_HEADER + 12) return null
        val version = (packet[0].toInt() shr 4) and 0x0F
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (version != 4 || ihl < IPV4_HEADER || length < ihl + UDP_HEADER) return null
        val totalLength = u16(packet, 2)
        if (totalLength < ihl + UDP_HEADER || totalLength > length) return null
        // لا حزم مجزأة: MF أو إزاحة تجزئة غير صفرية
        val flagsFragment = u16(packet, 6)
        if (flagsFragment and 0x3FFF != 0) return null
        if ((packet[9].toInt() and 0xFF) != PROTOCOL_UDP) return null

        val udpStart = ihl
        val sourcePort = u16(packet, udpStart)
        val destinationPort = u16(packet, udpStart + 2)
        if (destinationPort != DNS_PORT) return null
        val udpLength = u16(packet, udpStart + 4)
        if (udpLength < UDP_HEADER + 12) return null
        val payloadLength = minOf(udpLength - UDP_HEADER, totalLength - ihl - UDP_HEADER)
        if (payloadLength < 12) return null

        return DnsQueryPacket(
            sourceIp = packet.copyOfRange(12, 16),
            sourcePort = sourcePort,
            destinationIp = packet.copyOfRange(16, 20),
            destinationPort = destinationPort,
            ipId = u16(packet, 4),
            payload = packet.copyOfRange(
                udpStart + UDP_HEADER, udpStart + UDP_HEADER + payloadLength
            )
        )
    }

    /** بناء حزمة IPv4/UDP للرد: عكس العناوين والمنافذ وبصمات صحيحة. */
    fun buildResponse(query: DnsQueryPacket, responsePayload: ByteArray): ByteArray {
        val totalLength = IPV4_HEADER + UDP_HEADER + responsePayload.size
        val packet = ByteArray(totalLength)
        packet[0] = 0x45 // IPv4, IHL=5
        packet[1] = 0 // DSCP/ECN
        putU16(packet, 2, totalLength)
        putU16(packet, 4, query.ipId)
        putU16(packet, 6, 0x4000) // DF, no fragmentation
        packet[8] = 64 // TTL
        packet[9] = PROTOCOL_UDP.toByte()
        // بصمة رأس IP تُحسب بعد ملء الحقول (مكانها 10..11 صفر الآن)
        query.destinationIp.copyInto(packet, 12)
        query.sourceIp.copyInto(packet, 16)
        putU16(packet, 10, checksum(packet, 0, IPV4_HEADER))

        val udpStart = IPV4_HEADER
        putU16(packet, udpStart, query.destinationPort)
        putU16(packet, udpStart + 2, query.sourcePort)
        putU16(packet, udpStart + 4, UDP_HEADER + responsePayload.size)
        responsePayload.copyInto(packet, udpStart + UDP_HEADER)
        putU16(packet, udpStart + 6, udpChecksum(packet, udpStart))
        return packet
    }

    /**
     * حزمة TCP إلى منفذ 53 داخل نفق DNS فقط: لا مكدّس TCP هنا،
     * فبدل إسقاطها صامتاً حتى timeout نبني RST فورياً ليرجع
     * النظام/التطبيق لـ UDP بسرعة. null لغير ذلك.
     */
    fun buildTcpReset(packet: ByteArray, length: Int): ByteArray? {
        if (length < IPV4_HEADER + 20) return null
        val version = (packet[0].toInt() shr 4) and 0x0F
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (version != 4 || ihl < IPV4_HEADER || length < ihl + 20) return null
        val totalLength = u16(packet, 2)
        if (totalLength < ihl + 20 || totalLength > length) return null
        if (u16(packet, 6) and 0x3FFF != 0) return null
        if ((packet[9].toInt() and 0xFF) != PROTOCOL_TCP) return null
        val tcpStart = ihl
        val sourcePort = u16(packet, tcpStart)
        val destinationPort = u16(packet, tcpStart + 2)
        if (destinationPort != DNS_PORT) return null
        val dataOffset = ((packet[tcpStart + 12].toInt() shr 4) and 0x0F) * 4
        if (dataOffset < 20 || totalLength < ihl + dataOffset) return null
        val flags = packet[tcpStart + 13].toInt() and 0xFF
        if (flags and 0x04 != 0) return null // RST وارد: لا رد
        fun u32(offset: Int): Long =
            ((packet[offset].toLong() and 0xFF) shl 24) or
                ((packet[offset + 1].toLong() and 0xFF) shl 16) or
                ((packet[offset + 2].toLong() and 0xFF) shl 8) or
                (packet[offset + 3].toLong() and 0xFF)
        val seq = u32(tcpStart + 4)
        val payloadLength = totalLength - ihl - dataOffset
        val ack = (seq + payloadLength +
            (if (flags and 0x02 != 0) 1 else 0) +
            (if (flags and 0x01 != 0) 1 else 0)) and 0xFFFFFFFFL
        val total = IPV4_HEADER + 20
        val out = ByteArray(total)
        out[0] = 0x45
        putU16(out, 2, total)
        putU16(out, 4, u16(packet, 4))
        putU16(out, 6, 0x4000)
        out[8] = 64
        out[9] = PROTOCOL_TCP.toByte()
        packet.copyOfRange(16, 20).copyInto(out, 12)
        packet.copyOfRange(12, 16).copyInto(out, 16)
        putU16(out, 10, checksum(out, 0, IPV4_HEADER))
        val tcp = IPV4_HEADER
        putU16(out, tcp, destinationPort)
        putU16(out, tcp + 2, sourcePort)
        // seq=0 مع ACK=seq الوارد+حمولته (RFC 9293 لرد RST على SYN)
        out[tcp + 8] = (ack shr 24).toByte()
        out[tcp + 9] = (ack shr 16).toByte()
        out[tcp + 10] = (ack shr 8).toByte()
        out[tcp + 11] = ack.toByte()
        out[tcp + 12] = 0x50
        out[tcp + 13] = 0x14 // RST+ACK
        // بصمة TCP مع الرأس الزائف
        var sum = 0L
        sum += u16(out, 12); sum += u16(out, 14)
        sum += u16(out, 16); sum += u16(out, 18)
        sum += PROTOCOL_TCP
        sum += 20
        var i = tcp
        while (i + 1 < out.size) { sum += u16(out, i); i += 2 }
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        putU16(out, tcp + 16, (sum.inv() and 0xFFFF).toInt())
        return out
    }

    /**
     * هل الرد ردُّ حجب؟ خوادم حجب الإعلانات (AdGuard مثلاً) ترجع
     * 0.0.0.0 لسجلات A و:: لسجلات AAAA للنطاقات المحجوبة. نعدّها
     * إحصائياً فقط، دون تسجيل اسم النطاق أبداً.
     */
    fun isBlockedResponse(payload: ByteArray): Boolean {
        if (payload.size < 12) return false
        val flags = u16(payload, 2)
        if (flags and 0x8000 == 0) return false // ليس رداً
        val questionCount = u16(payload, 4)
        val answerCount = u16(payload, 6)
        if (answerCount == 0) return false
        var offset = 12
        repeat(questionCount) {
            offset = skipName(payload, offset) ?: return false
            offset += 4 // QTYPE + QCLASS
            if (offset > payload.size) return false
        }
        repeat(answerCount) {
            offset = skipName(payload, offset) ?: return false
            if (offset + 10 > payload.size) return false
            val type = u16(payload, offset)
            val rdLength = u16(payload, offset + 8)
            val rdata = offset + 10
            if (rdata + rdLength > payload.size) return false
            when {
                type == 1 && rdLength == 4 &&
                    (0 until 4).all { payload[rdata + it].toInt() == 0 } -> return true
                type == 28 && rdLength == 16 &&
                    (0 until 16).all { payload[rdata + it].toInt() == 0 } -> return true
            }
            offset = rdata + rdLength
        }
        return false
    }

    /** تخطي اسم DNS مع دعم مؤشرات الضغط؛ يرجع الإزاحة بعد الاسم أو null. */
    private fun skipName(payload: ByteArray, start: Int): Int? {
        var offset = start
        while (true) {
            if (offset >= payload.size) return null
            val length = payload[offset].toInt() and 0xFF
            when {
                length == 0 -> return offset + 1
                length and 0xC0 == 0xC0 -> {
                    return if (offset + 2 <= payload.size) offset + 2 else null
                }
                length and 0xC0 != 0 -> return null
                else -> offset += 1 + length
            }
        }
    }

    private fun udpChecksum(packet: ByteArray, udpStart: Int): Int {
        val udpLength = packet.size - udpStart
        var sum = 0L
        // الرأس الزائف: المصدر والوجهة والبروتوكول وطول UDP
        sum += u16(packet, 12); sum += u16(packet, 14)
        sum += u16(packet, 16); sum += u16(packet, 18)
        sum += PROTOCOL_UDP
        sum += udpLength
        var i = udpStart
        while (i + 1 < packet.size) {
            sum += u16(packet, i)
            i += 2
        }
        if (i < packet.size) {
            sum += (packet[i].toInt() and 0xFF) shl 8
        }
        while (sum shr 16 != 0L) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        val result = (sum.inv() and 0xFFFF).toInt()
        // صفر في بصمة UDP يعني «لا بصمة»، فالمعيار يرسل 0xFFFF بدلاً منه
        return if (result == 0) 0xFFFF else result
    }

    private fun checksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += u16(data, i)
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        while (sum shr 16 != 0L) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun putU16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value shr 8).toByte()
        data[offset + 1] = value.toByte()
    }
}
