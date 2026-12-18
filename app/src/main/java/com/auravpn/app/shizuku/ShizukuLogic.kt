package com.auravpn.app.shizuku

import com.auravpn.app.data.Hostname

/**
 * منطق نقي لدعم Shizuku: بناء أوامر النظام وتحليل مخرجاتها.
 * منفصل عن Android/Shizuku حتى يُختبر بوحدات JVM.
 *
 * أمان: كل قيمة تدخل أمراً إما ثابتة هنا أو hostname متحقق من صيغته
 * بـ[Hostname.isValid] (أحرف وأرقام وشرطات ونقاط فقط)، فلا حقن أوامر.
 */
object ShizukuLogic {

    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"

    /** خوادم Private DNS (DoT) المعروفة: الاسم المعروض ← hostname. */
    val PRIVATE_DNS_PROVIDERS: List<Pair<String, String>> = listOf(
        "AdGuard" to "dns.adguard-dns.com",
        "Cloudflare" to "one.one.one.one",
        "Google" to "dns.google",
        "Quad9" to "dns.quad9.net"
    )

    data class PrivateDnsState(val mode: String?, val hostname: String?) {
        val isHostnameMode: Boolean get() = mode == "hostname" && !hostname.isNullOrBlank()
        val isAutomatic: Boolean get() = mode == null || mode == "opportunistic"
        val isOff: Boolean get() = mode == "off"
    }

    data class AlwaysOnState(val app: String?, val lockdown: Boolean)

    // ------------------------------------------------------------ أوامر

    fun privateDnsGetCommand(): String =
        "settings get global private_dns_mode; settings get global private_dns_specifier"

    /** hostname=null يعني الرجوع للوضع التلقائي (opportunistic). */
    fun privateDnsSetCommand(hostname: String?): String {
        if (hostname == null) {
            return "settings put global private_dns_mode opportunistic"
        }
        require(Hostname.isValid(hostname)) { "invalid private dns hostname" }
        // الـ specifier أولاً حتى لا يمر النظام بلحظة hostname بلا خادم
        return "settings put global private_dns_specifier $hostname; " +
            "settings put global private_dns_mode hostname"
    }

    fun alwaysOnGetCommand(): String =
        "settings get secure always_on_vpn_app; settings get secure always_on_vpn_lockdown"

    fun alwaysOnSetCommand(packageName: String, enabled: Boolean): String {
        require(isSafePackageName(packageName)) { "invalid package" }
        return if (enabled) {
            "settings put secure always_on_vpn_app $packageName"
        } else {
            // إطفاء Always-on يلغي الحظر معه حتى لا يبقى lockdown يتيماً
            "settings put secure always_on_vpn_lockdown 0; " +
                "settings delete secure always_on_vpn_app"
        }
    }

    fun lockdownSetCommand(packageName: String, enabled: Boolean): String {
        require(isSafePackageName(packageName)) { "invalid package" }
        return if (enabled) {
            // الحظر لا معنى له دون تطبيق VPN دائم: نثبّت التطبيق أولاً
            "settings put secure always_on_vpn_app $packageName; " +
                "settings put secure always_on_vpn_lockdown 1"
        } else {
            "settings put secure always_on_vpn_lockdown 0"
        }
    }

    fun batteryWhitelistCommand(packageName: String): String {
        require(isSafePackageName(packageName)) { "invalid package" }
        return "dumpsys deviceidle whitelist +$packageName"
    }

    fun wifiSsidCommand(): String = "cmd wifi status"

    fun wifiSsidFallbackCommand(): String =
        "dumpsys wifi | grep -m 1 -E 'mWifiInfo|WifiInfo:'"

    private fun isSafePackageName(value: String): Boolean =
        value.isNotEmpty() && value.all { it.isLetterOrDigit() || it == '.' || it == '_' }

    // ------------------------------------------------------------ تحليل

    /** فصل مخرجات exec: النص قبل سطر __EXIT__ وكود الخروج. */
    fun splitExit(output: String): Pair<String, Int> {
        val marker = "\n__EXIT__="
        val idx = output.lastIndexOf(marker)
        if (idx < 0) return output to -1
        val code = output.substring(idx + marker.length).trim().toIntOrNull() ?: -1
        return output.substring(0, idx) to code
    }

    private fun cleanSettingValue(raw: String?): String? {
        val value = raw?.trim()
        return if (value.isNullOrEmpty() || value == "null") null else value
    }

    fun parsePrivateDns(output: String): PrivateDnsState {
        val lines = splitExit(output).first.lines()
        return PrivateDnsState(
            mode = cleanSettingValue(lines.getOrNull(0)),
            hostname = cleanSettingValue(lines.getOrNull(1))
        )
    }

    fun parseAlwaysOn(output: String): AlwaysOnState {
        val lines = splitExit(output).first.lines()
        return AlwaysOnState(
            app = cleanSettingValue(lines.getOrNull(0)),
            lockdown = cleanSettingValue(lines.getOrNull(1)) == "1"
        )
    }

    /**
     * SSID من مخرجات `cmd wifi status`:
     * ‏`WifiInfo: SSID: "Name", BSSID: ...` أو `SSID: <unknown ssid>`.
     */
    fun parseCmdWifiSsid(output: String): String? {
        val text = splitExit(output).first
        val match = Regex("""SSID:\s*"([^"]*)"""").find(text) ?: return null
        return cleanSsid(match.groupValues[1])
    }

    /** SSID من سطر mWifiInfo في dumpsys wifi (صيغ تختلف بين الإصدارات). */
    fun parseDumpsysWifiSsid(output: String): String? {
        val text = splitExit(output).first
        val quoted = Regex("""SSID:\s*"([^"]*)"""").find(text)
        if (quoted != null) return cleanSsid(quoted.groupValues[1])
        val bare = Regex("""SSID:\s*([^,\s]+)""").find(text) ?: return null
        return cleanSsid(bare.groupValues[1])
    }

    // ------------------------------------------------------------ حزمة Shizuku

    fun isSafeUid(uid: Int): Boolean = uid in 0..999_999

    /** إعفاء Data Saver: خلفية مقيدة البيانات مسموحة لهذا UID. */
    fun dataSaverWhitelistCommand(uid: Int, add: Boolean): String {
        require(isSafeUid(uid)) { "invalid uid" }
        return "cmd netpolicy ${if (add) "add" else "remove"} " +
            "restrict-background-whitelist $uid"
    }

    fun dataSaverWhitelistListCommand(): String =
        "cmd netpolicy list restrict-background-whitelist"

    fun dataSaverStateCommand(): String =
        "cmd netpolicy get restrict-background"

    /** تحليل قائمة UIDs من netpolicy (أرقام مفصولة بمسافات/أسطر). */
    fun parseUidList(output: String): Set<Int> =
        Regex("""\d+""").findAll(splitExit(output).first)
            .mapNotNull { it.value.toIntOrNull() }
            .filter { isSafeUid(it) }
            .toSet()

    fun parseDataSaverOn(output: String): Boolean =
        splitExit(output).first.trim().equals("true", ignoreCase = true)

    /**
     * تقييد بيانات خلفية تطبيق: حظر خلفية الشبكات المقيدة (netpolicy)
     * + appops تشغيل الخلفية. لا يوقف واجهة التطبيق ولا Wi-Fi غير مقيد.
     */
    fun restrictBackgroundCommand(packageName: String, uid: Int, restrict: Boolean): String {
        require(isSafePackageName(packageName)) { "invalid package" }
        require(isSafeUid(uid)) { "invalid uid" }
        return if (restrict) {
            "cmd netpolicy add restrict-background-blacklist $uid; " +
                "cmd appops set $packageName RUN_IN_BACKGROUND ignore; " +
                "cmd appops set $packageName RUN_ANY_IN_BACKGROUND ignore"
        } else {
            "cmd netpolicy remove restrict-background-blacklist $uid; " +
                "cmd appops set $packageName RUN_IN_BACKGROUND allow; " +
                "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow"
        }
    }

    fun restrictBlacklistListCommand(): String =
        "cmd netpolicy list restrict-background-blacklist"

    /** منح إذن إشعارات التطبيق نفسه (إذن runtime معلن فقط). */
    fun grantNotificationsCommand(packageName: String): String {
        require(isSafePackageName(packageName)) { "invalid package" }
        return "pm grant $packageName android.permission.POST_NOTIFICATIONS"
    }

    fun netstatsCommand(): String = "dumpsys netstats detail"

    data class UidUsage(val uid: Int, val rxBytes: Long, val txBytes: Long) {
        val totalBytes: Long get() = rxBytes + txBytes
    }

    /**
     * تجميع استهلاك كل UID من dumpsys netstats detail خلال [sinceEpochSec]
     * فأحدث. الصيغة ليست API ثابتة، لذا تحليل متسامح: كتلة uid= ثم
     * سطور buckets فيها st=/rb=/tb=. نتجاهل ما لا يُفهم.
     */
    fun parseNetstats(output: String, sinceEpochSec: Long): List<UidUsage> {
        val rx = HashMap<Int, Long>()
        val tx = HashMap<Int, Long>()
        var currentUid: Int? = null
        val uidRegex = Regex("""\buid=(\d+)""")
        val bucketRegex = Regex("""\bst=(\d+)\s+rb=(\d+)\s+rp=\d+\s+tb=(\d+)""")
        for (line in splitExit(output).first.lineSequence()) {
            if ("ident=" in line) {
                currentUid = uidRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?.takeIf { isSafeUid(it) }
                continue
            }
            val uid = currentUid ?: continue
            val bucket = bucketRegex.find(line) ?: continue
            val start = bucket.groupValues[1].toLongOrNull() ?: continue
            if (start < sinceEpochSec) continue
            rx[uid] = (rx[uid] ?: 0L) + (bucket.groupValues[2].toLongOrNull() ?: 0L)
            tx[uid] = (tx[uid] ?: 0L) + (bucket.groupValues[3].toLongOrNull() ?: 0L)
        }
        return rx.keys.union(tx.keys)
            .map { UidUsage(it, rx[it] ?: 0L, tx[it] ?: 0L) }
            .filter { it.totalBytes > 0 }
            .sortedByDescending { it.totalBytes }
    }

    /** SSID/كلمة مرور SoftAP: أحرف آمنة فقط حتى لا حقن أوامر. */
    fun isSafeSoftApSsid(value: String): Boolean =
        value.length in 1..32 &&
            value.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    fun isSafeSoftApPassphrase(value: String): Boolean =
        value.length in 8..63 &&
            value.all { it.isLetterOrDigit() || it in "-_!@#%+" }

    /**
     * SoftAP عارٍ عبر shell: يرفع نقطة وصول لكنه لا يفعّل مشاركة
     * إنترنت النظام ولا يمرر ترافيك العملاء في نفق VPN (يحتاج روت).
     */
    fun startSoftApCommand(ssid: String, passphrase: String): String {
        require(isSafeSoftApSsid(ssid)) { "invalid ssid" }
        require(isSafeSoftApPassphrase(passphrase)) { "invalid passphrase" }
        return "cmd wifi start-softap $ssid wpa2 $passphrase"
    }

    fun stopSoftApCommand(): String = "cmd wifi stop-softap"

    private fun cleanSsid(raw: String): String? {
        val value = raw.trim().trim('"')
        return if (value.isEmpty() || value == "<unknown ssid>" || value == "0x") {
            null
        } else {
            value
        }
    }
}
