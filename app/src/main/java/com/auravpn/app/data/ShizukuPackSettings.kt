package com.auravpn.app.data

/**
 * إعدادات حزمة Shizuku الاختيارية. كلها افتراضياً معطّلة، ولا تعمل
 * إلا بصلاحية Shizuku ممنوحة؛ التطبيق كامل بدونه.
 *
 * [wifiDnsHost]/[cellularDnsHost]: hostname مزوّد Private DNS أو فارغ
 * يعني «تلقائي». لا يُسجَّل أي منهما في السجلات.
 */
data class ShizukuPackSettings(
    val dnsByNetwork: Boolean = false,
    val wifiDnsHost: String = "",
    val cellularDnsHost: String = "",
    val dnsRevertOnDisconnect: Boolean = false,
    val killSwitchGuard: Boolean = false,
    /** الحالة المتوقعة التي ضبطها المستخدم من التطبيق نفسه. */
    val expectedAlwaysOn: Boolean = false,
    val expectedLockdown: Boolean = false,
    /** حد تنبيه استهلاك تطبيق واحد بالجيجا؛ 0 = معطّل. */
    val dataAlertGb: Int = 0,
    val restrictedPackages: Set<String> = emptySet()
) {
    fun sanitized(): ShizukuPackSettings = copy(
        wifiDnsHost = wifiDnsHost.trim().lowercase()
            .takeIf { it.isEmpty() || Hostname.isValid(it) } ?: "",
        cellularDnsHost = cellularDnsHost.trim().lowercase()
            .takeIf { it.isEmpty() || Hostname.isValid(it) } ?: "",
        dataAlertGb = dataAlertGb.coerceIn(0, 1000),
        restrictedPackages = restrictedPackages
            .filter { SplitTunnelConfig.PACKAGE_REGEX.matches(it) }
            .toSortedSet()
    )

    /** هل تحتاج الحزمة مراقب شبكة حياً؟ */
    val needsMonitor: Boolean get() = dnsByNetwork || killSwitchGuard
}

/** قرار Private DNS حسب نوع الشبكة؛ null = لا تغيير. منطق نقي. */
object PrivateDnsRule {
    enum class Kind { WIFI, CELLULAR, OTHER, NONE }

    /** hostname المطلوب، أو "" للتلقائي، أو null لترك الإعداد كما هو. */
    fun desiredHost(
        settings: ShizukuPackSettings,
        kind: Kind,
        tunnelActive: Boolean
    ): String? {
        if (!settings.dnsByNetwork) return null
        if (!tunnelActive && settings.dnsRevertOnDisconnect) return ""
        return when (kind) {
            Kind.WIFI -> settings.wifiDnsHost
            Kind.CELLULAR -> settings.cellularDnsHost
            else -> null
        }
    }
}

/** حارس Kill Switch: مقارنة المتوقع بالفعلي دون حلقة فرض. منطق نقي. */
object KillSwitchGuard {
    enum class Verdict { OK, TAMPERED, UNKNOWN }

    fun verdict(
        settings: ShizukuPackSettings,
        actualAppIsHero: Boolean?,
        actualLockdown: Boolean?
    ): Verdict {
        if (!settings.killSwitchGuard) return Verdict.OK
        if (!settings.expectedAlwaysOn && !settings.expectedLockdown) {
            return Verdict.OK
        }
        if (actualAppIsHero == null || actualLockdown == null) {
            return Verdict.UNKNOWN
        }
        val alwaysOnOk = !settings.expectedAlwaysOn || actualAppIsHero
        val lockdownOk = !settings.expectedLockdown ||
            (actualAppIsHero && actualLockdown)
        return if (alwaysOnOk && lockdownOk) Verdict.OK else Verdict.TAMPERED
    }
}
