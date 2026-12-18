package com.auravpn.app.data

import com.auravpn.app.ui.L10n

import java.util.UUID

/**
 * بروفايل اتصال SSH (اختياري التغليف بـ TLS مع SNI وpayload).
 *
 * صيغة JSON القابلة للاستيراد/التصدير موثقة في docs/ARCHITECTURE.md،
 * ويولّدها سكربت السيرفر. يحتوي البروفايل أسراراً (كلمة مرور/مفتاح خاص):
 * لا يُسجَّل في اللوغ ولا تُضمَّن قيمه في رسائل الأخطاء.
 */
/** طريقة بدء الاتصال في وضع TLS/SSH، كما في تطبيقات الحقن. */
enum class SshConnectionMethod(val jsonValue: String, val label: String) {
    /** اتصال مباشر: TLS دون payload؛ SNI هو المكتوب أو الـ host نفسه. */
    DIRECT("direct", L10n.t("مباشر")),
    /** إرسال payload مخصص قبل TLS/SSH. */
    PAYLOAD("payload", "Payload"),
    /** وضع المضيف SNI: TLS handshake باسم مضيف SNI منفصل عن عنوان السيرفر. */
    SNI("sni", L10n.t("المضيف SNI"));

    companion object {
        fun fromJson(raw: String?): SshConnectionMethod? = when (raw?.trim()?.lowercase()) {
            "direct" -> DIRECT
            "payload" -> PAYLOAD
            "sni" -> SNI
            else -> null
        }
    }
}

data class SshProfile(
    val id: String,
    val name: String,
    val host: String,
    val sshPort: Int = 22,
    val tlsEnabled: Boolean = true,
    val tlsPort: Int = 443,
    val sni: String = "",
    val payload: String = "",
    /** null في البروفايلات القديمة: تُشتق الطريقة من الحقول الموجودة. */
    val connectionMethod: SshConnectionMethod? = null,
    val username: String,
    val password: String = "",
    val privateKey: String = "",
    val keyPassphrase: String = "",
    val hostKeyFingerprint: String = "",
    val tlsCertFingerprintSha256: String = "",
    val udpgwHost: String = "127.0.0.1",
    val udpgwPort: Int = 7300,
    val dns: List<String> = listOf("1.1.1.1", "9.9.9.9"),
) {

    /** الطريقة الفعلية: المحفوظة، أو مشتقة رجعياً من payload/sni في البروفايلات القديمة. */
    fun effectiveMethod(): SshConnectionMethod = connectionMethod ?: when {
        payload.isNotBlank() -> SshConnectionMethod.PAYLOAD
        sni.isNotBlank() -> SshConnectionMethod.SNI
        else -> SshConnectionMethod.DIRECT
    }

    /**
     * اسم المضيف الذي يُرسل فعلياً في TLS server_name.
     * أي SNI مكتوب صراحة في البروفايل يُستخدم في كل الطرق: الواجهة
     * تعرض حقل SNI الاختياري في «مباشر» وPayload أيضاً، فتجاهله في
     * «مباشر» كان يجعل الحقل الظاهر بلا أثر. الفارغ يعني host نفسه.
     */
    fun effectiveSni(): String =
        Hostname.normalize(sni) ?: Hostname.normalize(host)
            ?: sni.ifBlank { host }

    /** الـ payload الذي يُرسل فعلياً: في طريقة Payload فقط. */
    fun effectivePayload(): String =
        if (effectiveMethod() == SshConnectionMethod.PAYLOAD) payload else ""

    /** يتحقق من سلامة الحقول؛ يرمي [IllegalArgumentException] برسالة عربية دون أي سر. */
    fun validate() {
        require(host.isNotBlank()) { L10n.t("حقل host (عنوان السيرفر) فارغ") }
        require(host.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("حقل host يحتوي أحرفاً غير صالحة")
        }
        require(username.isNotBlank()) { L10n.t("حقل username (اسم المستخدم) فارغ") }
        require(username.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("حقل username يحتوي أحرفاً غير صالحة")
        }
        requirePort(sshPort, "sshPort")
        requirePort(tlsPort, "tlsPort")
        requirePort(udpgwPort, "udpgwPort")
        require(password.isNotEmpty() || privateKey.isNotBlank()) {
            L10n.t("لا توجد بيانات اعتماد: يلزم password أو privateKey")
        }
        if (sni.isNotBlank()) Hostname.requireValid(sni)
        if (effectiveMethod() == SshConnectionMethod.SNI) {
            require(tlsEnabled) { L10n.t("وضع المضيف SNI يحتاج تفعيل تغليف TLS") }
            require(sni.isNotBlank()) { L10n.t("اكتب اسم المضيف SNI أولاً، مثل example.com") }
        }
        if (effectiveMethod() == SshConnectionMethod.PAYLOAD) {
            require(payload.isNotBlank()) { L10n.t("طريقة Payload تحتاج نص payload") }
        }
        require(udpgwHost.isNotBlank()) { L10n.t("حقل udpgwHost فارغ") }
        require(udpgwHost.none { it.isWhitespace() || it.isISOControl() }) {
            L10n.t("حقل udpgwHost يحتوي أحرفاً غير صالحة")
        }
        for (entry in dns) {
            require(entry.isNotBlank() && entry.none { it.isWhitespace() || it.isISOControl() }) {
                L10n.t("قائمة dns تحتوي قيمة غير صالحة")
            }
        }
        if (hostKeyFingerprint.isNotBlank()) {
            require(isPlausibleFingerprint(hostKeyFingerprint)) {
                L10n.t("صيغة hostKeyFingerprint غير صالحة")
            }
        }
        if (tlsCertFingerprintSha256.isNotBlank()) {
            require(isPlausibleFingerprint(tlsCertFingerprintSha256)) {
                L10n.t("صيغة tlsCertFingerprintSha256 غير صالحة")
            }
        }
    }

    /** JSON كامل بكل الحقول (بما فيها id وtlsEnabled وudpgw المتداخل). */
    fun toJson(): String {
        val map = LinkedHashMap<String, Any?>()
        map["type"] = TYPE
        map["version"] = 1
        map["id"] = id
        map["name"] = name
        map["host"] = host
        map["sshPort"] = sshPort
        map["tlsEnabled"] = tlsEnabled
        map["tlsPort"] = tlsPort
        map["sni"] = sni
        map["payload"] = payload
        connectionMethod?.let { map["connectionMethod"] = it.jsonValue }
        map["username"] = username
        map["password"] = password
        map["privateKey"] = privateKey
        map["keyPassphrase"] = keyPassphrase
        map["hostKeyFingerprint"] = hostKeyFingerprint
        map["tlsCertFingerprintSha256"] = tlsCertFingerprintSha256
        map["udpgw"] = linkedMapOf<String, Any?>("host" to udpgwHost, "port" to udpgwPort)
        map["dns"] = dns
        return JsonMini.stringify(map)
    }

    companion object {
        const val TYPE = "hero-ssh-tls"
        private const val LEGACY_TYPE = "aura-ssh-tls"

        /**
         * يحلّل بروفايلاً من JSON.
         *
         * - يقبل type ‏"hero-ssh-tls" أو "aura-ssh-tls" أو غياب type؛ ويرفض غيرها.
         * - [id]: إن وُجد id داخل JSON يُستخدم هو (ثبات المعرّف عبر الحفظ/التحميل)،
         *   وإلا يُستخدم [id] الممرَّر إن وُجد، وإلا يُولَّد UUID عشوائي.
         * - tlsEnabled: من الحقل إن وُجد، وإلا true إن وُجد tlsPort أو
         *   tlsCertFingerprintSha256، وإلا false.
         * - udpgw: كائن متداخل {host, port} أو حقول مسطحة udpgwHost/udpgwPort
         *   (المتداخل له الأولوية عند وجود الاثنين).
         *
         * الأخطاء [IllegalArgumentException] برسائل عربية لا تحتوي أي قيمة من المدخلات.
         */
        fun parse(json: String, id: String? = null): SshProfile {
            val root = JsonMini.parse(json) as? Map<*, *>
                ?: throw IllegalArgumentException(L10n.t("بروفايل SSH يجب أن يكون كائن JSON"))
            @Suppress("UNCHECKED_CAST")
            val obj = root as Map<String, Any?>

            when (obj["type"]) {
                null -> Unit // غياب type مقبول
                TYPE, LEGACY_TYPE -> Unit
                else -> throw IllegalArgumentException(
                    L10n.t("نوع البروفايل غير مدعوم؛ المتوقع بروفايل SSH/TLS")
                )
            }
            obj["version"]?.let { version ->
                val v = asInt(version, "version")
                if (v != 1) throw IllegalArgumentException(L10n.t("إصدار البروفايل غير مدعوم"))
            }

            val jsonId = obj["id"]?.let { raw ->
                val s = asString(raw, "id").trim()
                if (s.isEmpty()) throw IllegalArgumentException(L10n.t("حقل id فارغ"))
                s
            }
            val effectiveId = jsonId ?: id?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()

            val host = optString(obj, "host", "").trim()
            val name = optString(obj, "name", "").trim().ifEmpty { host }

            val tlsEnabled = when (val raw = obj["tlsEnabled"]) {
                null -> obj.containsKey("tlsPort") || obj.containsKey("tlsCertFingerprintSha256")
                is Boolean -> raw
                else -> throw IllegalArgumentException(L10n.t("حقل tlsEnabled يجب أن يكون true أو false"))
            }

            var udpgwHost = "127.0.0.1"
            var udpgwPort = 7300
            // الحقول المسطحة أولاً ثم المتداخل يطغى عليها
            if (obj.containsKey("udpgwHost")) udpgwHost = asString(obj["udpgwHost"], "udpgwHost").trim()
            if (obj.containsKey("udpgwPort")) udpgwPort = asInt(obj["udpgwPort"], "udpgwPort")
            obj["udpgw"]?.let { raw ->
                val nested = raw as? Map<*, *>
                    ?: throw IllegalArgumentException(L10n.t("حقل udpgw يجب أن يكون كائناً"))
                @Suppress("UNCHECKED_CAST")
                val nestedObj = nested as Map<String, Any?>
                if (nestedObj.containsKey("host")) {
                    udpgwHost = asString(nestedObj["host"], "udpgw.host").trim()
                }
                if (nestedObj.containsKey("port")) {
                    udpgwPort = asInt(nestedObj["port"], "udpgw.port")
                }
            }

            val dns = when (val raw = obj["dns"]) {
                null -> listOf("1.1.1.1", "9.9.9.9")
                is List<*> -> raw.map { item ->
                    (item as? String)?.trim()
                        ?: throw IllegalArgumentException(L10n.t("قائمة dns يجب أن تحتوي نصوصاً فقط"))
                }
                else -> throw IllegalArgumentException(L10n.t("حقل dns يجب أن يكون قائمة نصوص"))
            }

            val profile = SshProfile(
                id = effectiveId,
                name = name,
                host = host,
                sshPort = optInt(obj, "sshPort", 22),
                tlsEnabled = tlsEnabled,
                tlsPort = optInt(obj, "tlsPort", 443),
                sni = optString(obj, "sni", "").trim(),
                payload = optString(obj, "payload", ""),
                connectionMethod = parseMethod(obj),
                username = optString(obj, "username", "").trim(),
                password = optString(obj, "password", ""),
                privateKey = optString(obj, "privateKey", ""),
                keyPassphrase = optString(obj, "keyPassphrase", ""),
                hostKeyFingerprint = optString(obj, "hostKeyFingerprint", "").trim(),
                tlsCertFingerprintSha256 = optString(obj, "tlsCertFingerprintSha256", "").trim(),
                udpgwHost = udpgwHost,
                udpgwPort = udpgwPort,
                dns = dns,
            )
            profile.validate()
            return profile
        }

        private fun parseMethod(obj: Map<String, Any?>): SshConnectionMethod? {
            val raw = obj["connectionMethod"] ?: obj["method"] ?: return null
            val text = asString(raw, "connectionMethod")
            return SshConnectionMethod.fromJson(text)
                ?: throw IllegalArgumentException(
                    L10n.t("طريقة الاتصال غير مدعومة؛ المتوقع direct أو payload أو sni")
                )
        }

        private fun requirePort(port: Int, field: String) {
            require(port in 1..65535) { L10n.t("قيمة $field خارج المدى 1..65535") }
        }

        /**
         * صيغ معقولة للبصمات:
         * - ‏SHA256:<base64> (صيغة OpenSSH، حشو = اختياري)
         * - hex بطول 32/40/64 (MD5/SHA1/SHA256) مع أو بدون فواصل ':' أو مسافات
         */
        private fun isPlausibleFingerprint(raw: String): Boolean {
            val value = raw.trim()
            if (value.startsWith("SHA256:", ignoreCase = true)) {
                val body = value.substring(7).trimEnd('=')
                // بصمة SHA-256 بـ base64 دون حشو طولها 43 حرفاً
                return body.length in 40..44 &&
                    body.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '-' || it == '_' }
            }
            val hex = value.replace(":", "").replace(" ", "")
            return hex.length in setOf(32, 40, 64) &&
                hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }

        private fun asString(raw: Any?, field: String): String =
            raw as? String ?: throw IllegalArgumentException(L10n.t("حقل $field يجب أن يكون نصاً"))

        private fun optString(obj: Map<String, Any?>, field: String, default: String): String {
            val raw = obj[field] ?: return default
            return asString(raw, field)
        }

        private fun asInt(raw: Any?, field: String): Int = when (raw) {
            is Long -> {
                if (raw !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                    throw IllegalArgumentException(L10n.t("قيمة $field خارج المدى"))
                }
                raw.toInt()
            }
            is Double -> {
                if (raw % 1.0 != 0.0 || raw < Int.MIN_VALUE || raw > Int.MAX_VALUE) {
                    throw IllegalArgumentException(L10n.t("حقل $field يجب أن يكون عدداً صحيحاً"))
                }
                raw.toInt()
            }
            is String -> raw.trim().toIntOrNull()
                ?: throw IllegalArgumentException(L10n.t("حقل $field يجب أن يكون عدداً صحيحاً"))
            else -> throw IllegalArgumentException(L10n.t("حقل $field يجب أن يكون عدداً صحيحاً"))
        }

        private fun optInt(obj: Map<String, Any?>, field: String, default: Int): Int {
            val raw = obj[field] ?: return default
            return asInt(raw, field)
        }
    }
}
