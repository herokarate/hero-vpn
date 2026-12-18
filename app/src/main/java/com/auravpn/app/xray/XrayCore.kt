package com.auravpn.app.xray

import com.auravpn.app.ui.L10n

import com.auravpn.app.data.JsonMini
import libXray.DialerController
import libXray.LibXray

/**
 * غلاف رقيق حول نواة Xray (libXray v26.11.9، API v3 عبر invoke JSON).
 *
 * حماية السوكيتات: الـ AAR يصدّر DialerController.protectFd(long) و
 * LibXray.registerDialerController — نوصّله بـ VpnService.protect(fd)
 * حتى تخرج اتصالات النواة خارج النفق ولا تدور في حلقة.
 * وsetDNS يجعل محلّل Go يستخدم DNS مختاراً بسوكيت محمي أيضاً.
 *
 * أخطاء النواة الخام لا تُعرض ولا تُسجَّل (قد تتضمن أجزاء من الإعداد)؛
 * نرمي فقط رسائل عربية مرحلية آمنة.
 */
object XrayCore {

    class XrayException(message: String) : Exception(message)

    /** بناء طلب invoke — نقي وقابل للاختبار. */
    internal fun buildInvokeRequest(method: String, payload: Map<String, Any?>): String =
        JsonMini.stringify(
            linkedMapOf<String, Any?>(
                "apiVersion" to 3,
                "method" to method,
                "payload" to payload
            )
        )

    /** تحليل رد invoke — نقي وقابل للاختبار. يعيد data عند النجاح. */
    internal fun parseInvokeResponse(responseJson: String?): Map<String, Any?> {
        val root = try {
            JsonMini.parse(responseJson ?: "") as? Map<*, *>
        } catch (e: Exception) {
            null
        } ?: throw XrayException(L10n.t("رد غير مفهوم من نواة Xray"))
        @Suppress("UNCHECKED_CAST")
        val obj = root as Map<String, Any?>
        if (obj["success"] != true) {
            throw XrayException(L10n.t("رفضت نواة Xray الطلب"))
        }
        @Suppress("UNCHECKED_CAST")
        return (obj["data"] as? Map<String, Any?>) ?: emptyMap()
    }

    /**
     * خوادم DNS الفعلية لإعداد Xray: اختيار المستخدم من الإعدادات أولاً،
     * ثم DNS البروفايل، ثم الافتراضي. لا تُرجع قائمة فارغة أبداً.
     * نقي وقابل للاختبار.
     */
    internal fun resolveDnsServers(
        effective: List<String>,
        profileDns: List<String>
    ): List<String> = effective.filter { it.isNotBlank() }
        .ifEmpty { profileDns.filter { it.isNotBlank() } }
        .ifEmpty { listOf("1.1.1.1", "9.9.9.9") }

    /** صيغة خادم DNS لـ LibXray.setDNS: ‏IP:port مع أقواس IPv6. نقي. */
    internal fun dnsServerEndpoint(server: String): String {
        val text = server.trim()
        return if (text.contains(':') && !text.startsWith("[")) "[$text]:53" else "$text:53"
    }

    /**
     * فرض خوادم DNS على إعداد Xray JSON جاهز (قسم dns.servers)،
     * مع الحفاظ على بقية الإعداد وعلى queryStrategy الموجودة.
     * قائمة فارغة تترك الإعداد كما هو. نقي وقابل للاختبار.
     */
    internal fun applyDnsServersToConfig(xrayJson: String, dnsServers: List<String>): String {
        val servers = dnsServers.filter { it.isNotBlank() }
        if (servers.isEmpty()) return xrayJson
        val root = try {
            JsonMini.parse(xrayJson) as? Map<*, *>
        } catch (e: Exception) {
            null
        } ?: return xrayJson
        @Suppress("UNCHECKED_CAST")
        val out = LinkedHashMap(root as Map<String, Any?>)
        @Suppress("UNCHECKED_CAST")
        val existingDns = (out["dns"] as? Map<String, Any?>) ?: emptyMap()
        val dns = LinkedHashMap(existingDns)
        dns["servers"] = servers
        if (!dns.containsKey("queryStrategy")) dns["queryStrategy"] = "UseIP"
        out["dns"] = dns
        return JsonMini.stringify(out)
    }

    private fun invoke(method: String, payload: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val response = try {
            LibXray.invoke(buildInvokeRequest(method, payload))
        } catch (e: Throwable) {
            throw XrayException(L10n.t("تعذر استدعاء نواة Xray"))
        }
        return parseInvokeResponse(response)
    }

    /**
     * تسجيل حماية السوكيتات وضبط DNS قبل بدء النواة.
     * [protectFd] يجب أن يوصّل بـ VpnService.protect(fd).
     * [dnsServer] بصيغة IP:port مثل "1.1.1.1:53".
     */
    fun prepare(protectFd: (Int) -> Boolean, dnsServer: String) {
        val controller = object : DialerController {
            override fun protectFd(fd: Long): Boolean =
                fd in 0..Int.MAX_VALUE.toLong() && protectFd(fd.toInt())
        }
        try {
            LibXray.registerDialerController(controller)
            LibXray.registerListenerController(controller)
            LibXray.setDNS(controller, dnsServer)
        } catch (e: Throwable) {
            throw XrayException(L10n.t("تعذر تهيئة نواة Xray (حماية السوكيتات/DNS)"))
        }
    }

    fun run(xrayJson: String) {
        // testXray يتحقق من الإعداد دون تشغيل؛ رسالته لا تُعرض خاماً
        try {
            invoke("testXray", linkedMapOf("xrayJson" to xrayJson))
        } catch (e: XrayException) {
            throw XrayException(
                L10n.t("رفضت النواة إعداد هذا البروفايل. تأكد أن الرابط كامل وغير منتهٍ، ") +
                    L10n.t("وأن نوع النقل والأمان فيه مدعومان.")
            )
        }
        try {
            invoke("runXray", linkedMapOf("xrayJson" to xrayJson))
        } catch (e: XrayException) {
            throw XrayException(L10n.t("تعذر بدء نواة Xray بهذا البروفايل"))
        }
    }

    fun isRunning(): Boolean = try {
        invoke("getXrayState")["running"] == true
    } catch (e: Exception) {
        false
    }

    fun version(): String? = try {
        invoke("xrayVersion")["version"] as? String
    } catch (e: Exception) {
        null
    }

    /** إيقاف النواة وإعادة DNS — آمن عند التكرار ولا يرمي أبداً. */
    fun stop() {
        runCatching { invoke("stopXray") }
        runCatching { LibXray.resetDNS() }
    }
}
