package com.auravpn.app.data

import android.content.Context
import com.auravpn.app.vpn.NetworkRulesConfig
import com.auravpn.app.vpn.sanitizeTrustedSsids

/** وضع Split Tunneling: كل التطبيقات، أو استثناء مختارة، أو مختارة فقط. */
enum class SplitMode { OFF, EXCLUDE, ONLY }

/**
 * إعدادات Split Tunneling. أسماء الحزم ليست أسراراً، فتُحفظ في
 * SharedPreferences عادية (بخلاف البروفايلات المشفرة).
 */
data class SplitTunnelConfig(
    val mode: SplitMode = SplitMode.OFF,
    val packages: Set<String> = emptySet()
) {
    /** الحزم الصالحة فقط، مرتبة، وبدون حزمة التطبيق نفسه في وضع ONLY. */
    fun sanitized(ownPackage: String): SplitTunnelConfig {
        val clean = packages
            .map { it.trim() }
            .filter { PACKAGE_REGEX.matches(it) }
            .filterNot { mode == SplitMode.ONLY && it == ownPackage }
            .toSortedSet()
        return copy(packages = clean)
    }

    /** حزم تُستثنى من النفق فعلياً (وضع EXCLUDE يشمل التطبيق نفسه دائماً). */
    fun disallowed(ownPackage: String): Set<String> = when (mode) {
        SplitMode.EXCLUDE -> (sanitized(ownPackage).packages + ownPackage).toSortedSet()
        else -> emptySet()
    }

    /** حزم تمر وحدها عبر النفق (وضع ONLY). فارغة = لا قيد. */
    fun allowed(ownPackage: String): Set<String> = when (mode) {
        SplitMode.ONLY -> sanitized(ownPackage).packages
        else -> emptySet()
    }

    val isActive: Boolean get() = mode != SplitMode.OFF && packages.isNotEmpty()

    companion object {
        val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    }
}

/** سياسة إعادة الاتصال: backoff متصاعد وحد محاولات. منطق نقي قابل للاختبار. */
object ReconnectPolicy {
    const val MAX_ATTEMPTS = 6
    private val DELAYS_MS = longArrayOf(2_000, 5_000, 10_000, 20_000, 40_000, 60_000)

    /** مهلة قبل المحاولة رقم [attempt] (تبدأ من 1)، أو null عند تجاوز الحد. */
    fun delayForAttempt(attempt: Int): Long? =
        DELAYS_MS.getOrNull(attempt - 1)

    fun shouldRetry(attempt: Int): Boolean = attempt in 1..MAX_ATTEMPTS
}

/**
 * إعدادات التطبيق العامة: Split Tunneling وإعادة الاتصال التلقائية،
 * والمظهر وDNS وMTU والاتصال التلقائي عند الفتح/الإقلاع.
 * كل خاصية تُحفظ فوراً في SharedPreferences عند تعيينها.
 * (لا أسرار هنا؛ البروفايلات المشفرة في مخازنها الخاصة.)
 */
class AppSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var splitTunnel: SplitTunnelConfig
        get() {
            val mode = runCatching {
                SplitMode.valueOf(prefs.getString(KEY_SPLIT_MODE, SplitMode.OFF.name)!!)
            }.getOrDefault(SplitMode.OFF)
            val packages = prefs.getStringSet(KEY_SPLIT_PACKAGES, emptySet())
                ?.toSet() ?: emptySet()
            return SplitTunnelConfig(mode, packages)
        }
        set(value) {
            prefs.edit()
                .putString(KEY_SPLIT_MODE, value.mode.name)
                .putStringSet(KEY_SPLIT_PACKAGES, value.packages)
                .apply()
        }

    var autoReconnect: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RECONNECT, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_RECONNECT, value).apply()
        }

    /**
     * إعدادات الأصوات والاهتزاز (تفاعل ملموس). مفتاح أصوات
     * الاتصال يبقى بمفتاحه القديم حتى لا يفقد من أوقفه اختياره.
     */
    var feedback: FeedbackSettings
        get() = FeedbackSettings(
            connectionSounds =
                prefs.getBoolean(KEY_CONNECTION_SOUNDS, true),
            connectionVibration =
                prefs.getBoolean(KEY_CONNECTION_VIBRATION, true),
            deleteFeedback =
                prefs.getBoolean(KEY_DELETE_FEEDBACK, true),
            shareFeedback =
                prefs.getBoolean(KEY_SHARE_FEEDBACK, true),
            touchFeedback =
                prefs.getBoolean(KEY_TOUCH_FEEDBACK, true),
            vibrationStrength = enumPref(
                KEY_VIBRATION_STRENGTH, VibrationStrength.MEDIUM
            )
        )
        set(value) {
            prefs.edit()
                .putBoolean(KEY_CONNECTION_SOUNDS, value.connectionSounds)
                .putBoolean(
                    KEY_CONNECTION_VIBRATION, value.connectionVibration
                )
                .putBoolean(KEY_DELETE_FEEDBACK, value.deleteFeedback)
                .putBoolean(KEY_SHARE_FEEDBACK, value.shareFeedback)
                .putBoolean(KEY_TOUCH_FEEDBACK, value.touchFeedback)
                .putString(
                    KEY_VIBRATION_STRENGTH, value.vibrationStrength.name
                )
                .apply()
        }

    /** أصوات الاتصال والفصل؛ جزء من [feedback] للتوافق. */
    var connectionSounds: Boolean
        get() = feedback.connectionSounds
        set(value) {
            feedback = feedback.copy(connectionSounds = value)
        }

    /** وضع المظهر؛ الافتراضي حسب النظام. */
    var themeMode: ThemeMode
        get() = enumPref(KEY_THEME_MODE, ThemeMode.SYSTEM)
        set(value) {
            prefs.edit().putString(KEY_THEME_MODE, value.name).apply()
        }

    /** مزوّد DNS؛ الافتراضي PROFILE (اترك DNS البروفايل كما هو). */
    var dnsProvider: DnsProvider
        get() = enumPref(KEY_DNS_PROVIDER, DnsProvider.PROFILE)
        set(value) {
            prefs.edit().putString(KEY_DNS_PROVIDER, value.name).apply()
        }

    /** DNS مخصص أساسي (يُستخدم مع DnsProvider.CUSTOM فقط). */
    var customDnsPrimary: String
        get() = prefs.getString(KEY_CUSTOM_DNS_PRIMARY, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_DNS_PRIMARY, value.trim()).apply()
        }

    /** DNS مخصص ثانوي (اختياري، مع DnsProvider.CUSTOM فقط). */
    var customDnsSecondary: String
        get() = prefs.getString(KEY_CUSTOM_DNS_SECONDARY, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_DNS_SECONDARY, value.trim()).apply()
        }

    /** وضع MTU؛ الافتراضي DEFAULT_1280 (الآمن ضد حجب/تجزئة الشبكات). */
    var mtuMode: MtuMode
        get() = enumPref(KEY_MTU_MODE, MtuMode.DEFAULT_1280)
        set(value) {
            prefs.edit().putString(KEY_MTU_MODE, value.name).apply()
        }

    /** MTU مخصص (يُستخدم مع MtuMode.CUSTOM ويُقيَّد 576..1500 عند التطبيق). */
    var customMtu: Int
        get() = prefs.getInt(KEY_CUSTOM_MTU, MTU_DEFAULT)
        set(value) {
            prefs.edit().putInt(KEY_CUSTOM_MTU, value).apply()
        }

    /** الاتصال تلقائياً بآخر بروفايل عند فتح التطبيق. */
    var autoConnectOnLaunch: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CONNECT_ON_LAUNCH, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CONNECT_ON_LAUNCH, value).apply()
        }

    /** الاتصال تلقائياً بآخر بروفايل بعد إقلاع الجهاز. */
    var autoConnectOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CONNECT_ON_BOOT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CONNECT_ON_BOOT, value).apply()
        }

    /**
     * قواعد الشبكة (اتصال تلقائي على بيانات/ Wi-Fi غير موثوق، وفصل على
     * Wi-Fi موثوق). أسماء SSID ليست أسراراً. انظر vpn/NetworkRules.kt.
     */
    var networkRules: NetworkRulesConfig
        get() = NetworkRulesConfig(
            autoConnectOnCellular =
                prefs.getBoolean(KEY_RULES_CELLULAR, false),
            autoConnectOnUntrustedWifi =
                prefs.getBoolean(KEY_RULES_UNTRUSTED_WIFI, false),
            disconnectOnTrustedWifi =
                prefs.getBoolean(KEY_RULES_TRUSTED_DISCONNECT, false),
            trustedSsids = sanitizeTrustedSsids(
                prefs.getStringSet(KEY_RULES_TRUSTED_SSIDS, emptySet()) ?: emptySet()
            )
        )
        set(value) {
            val clean = value.sanitized()
            prefs.edit()
                .putBoolean(KEY_RULES_CELLULAR, clean.autoConnectOnCellular)
                .putBoolean(KEY_RULES_UNTRUSTED_WIFI, clean.autoConnectOnUntrustedWifi)
                .putBoolean(KEY_RULES_TRUSTED_DISCONNECT, clean.disconnectOnTrustedWifi)
                .putStringSet(KEY_RULES_TRUSTED_SSIDS, clean.trustedSsids)
                .apply()
        }

    /**
     * وقت آخر فصل خارجي (قواعد شبكة/بلاطة QS/Widget) بالمللي ثانية،
     * أو 0. نقطة ربط لـ VpnViewModel حتى لا تعيد إعادةُ الاتصال
     * التلقائية وصلَ نفق فصله المستخدم/القواعد من خارج الواجهة.
     */
    var externalStopAtMs: Long
        get() = prefs.getLong(KEY_EXTERNAL_STOP_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_EXTERNAL_STOP_AT, value).apply()
        }

    // ---- التحديث التلقائي من GitHub Releases (انظر update/) ----

    /** فحص التحديثات تلقائياً عند فتح التطبيق (مرة كل 24 ساعة كحد أقصى). */
    var autoUpdateCheck: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE_CHECK, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_UPDATE_CHECK, value).apply()
        }

    /** وقت آخر فحص تحديث (تلقائي أو يدوي) بالمللي ثانية، أو 0. */
    var lastUpdateCheckAtMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_AT, value).apply()
        }

    /** وصف عربي قصير لنتيجة آخر فحص تحديث، لعرضه في الإعدادات. */
    var lastUpdateCheckStatus: String
        get() = prefs.getString(KEY_LAST_UPDATE_CHECK_STATUS, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LAST_UPDATE_CHECK_STATUS, value).apply()
        }

    /** إصدار أجّل المستخدم تنبيهه بزر «لاحقاً» (مثل 1.10.0) أو فارغ. */
    var snoozedUpdateVersion: String
        get() = prefs.getString(KEY_SNOOZED_UPDATE_VERSION, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_SNOOZED_UPDATE_VERSION, value).apply()
        }

    /** نهاية مدة تأجيل تنبيه التحديث بالمللي ثانية، أو 0. */
    var updateSnoozeUntilMs: Long
        get() = prefs.getLong(KEY_UPDATE_SNOOZE_UNTIL, 0L)
        set(value) {
            prefs.edit().putLong(KEY_UPDATE_SNOOZE_UNTIL, value).apply()
        }


    /** لغة الواجهة: "system" أو رمز لغة (ar/en/fr/es/tr/fa/ur/ru). */
    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "system") ?: "system"
        set(value) { prefs.edit().putString(KEY_LANGUAGE, value).apply() }

    // ---- وضع «DNS فقط» المستقل (خانة لوحدها، لا علاقة له بـ DNS البروفايلات) ----

    /** مزوّد DNS لوضع DNS فقط؛ الافتراضي AdGuard لحجب الإعلانات. */
    var dnsOnlyProvider: DnsProvider
        get() = enumPref(KEY_DNS_ONLY_PROVIDER, DnsProvider.ADGUARD)
            .takeIf { it != DnsProvider.PROFILE } ?: DnsProvider.ADGUARD
        set(value) {
            prefs.edit().putString(KEY_DNS_ONLY_PROVIDER, value.name).apply()
        }

    /** DNS مخصص أساسي لوضع DNS فقط (مع CUSTOM فقط). */
    var dnsOnlyCustomPrimary: String
        get() = prefs.getString(KEY_DNS_ONLY_CUSTOM_PRIMARY, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_DNS_ONLY_CUSTOM_PRIMARY, value.trim()).apply()
        }

    /** DNS مخصص ثانوي لوضع DNS فقط (اختياري، مع CUSTOM فقط). */
    var dnsOnlyCustomSecondary: String
        get() = prefs.getString(KEY_DNS_ONLY_CUSTOM_SECONDARY, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_DNS_ONLY_CUSTOM_SECONDARY, value.trim()).apply()
        }

    /**
     * إعادة تشغيل مشاركة الكمبيوتر تلقائياً بنفس بيانات جلسة
     * البروكسي بعد رجوع النفق من سقوط مؤقت. الفصل اليدوي/النهائي
     * يوقفها نهائياً دائماً، ولا تعمل أبداً دون نفق مؤهل.
     */
    var shareAutoRestart: Boolean
        get() = prefs.getBoolean(KEY_SHARE_AUTO_RESTART, true)
        set(value) { prefs.edit().putBoolean(KEY_SHARE_AUTO_RESTART, value).apply() }

    /** إيقاف مشاركة الكمبيوتر تلقائياً بعد دقائق من بدء الجلسة؛ 0 = معطّل. */
    var shareAutoStopMinutes: Int
        get() = prefs.getInt(KEY_SHARE_AUTO_STOP_MINUTES, 0).coerceIn(0, 24 * 60)
        set(value) {
            prefs.edit()
                .putInt(KEY_SHARE_AUTO_STOP_MINUTES, value.coerceIn(0, 24 * 60))
                .apply()
        }

    /** وضع توفير البطارية (تقليل النشاط الدوري عند إطفاء الشاشة). */
    var batterySaver: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_SAVER, false)
        set(value) { prefs.edit().putBoolean(KEY_BATTERY_SAVER, value).apply() }

    /** إعدادات حزمة Shizuku الاختيارية؛ كلها معطّلة افتراضياً. */
    var shizukuPack: ShizukuPackSettings
        get() = ShizukuPackSettings(
            dnsByNetwork = prefs.getBoolean(KEY_SZ_DNS_BY_NETWORK, false),
            wifiDnsHost = prefs.getString(KEY_SZ_WIFI_DNS, "") ?: "",
            cellularDnsHost = prefs.getString(KEY_SZ_CELL_DNS, "") ?: "",
            dnsRevertOnDisconnect =
                prefs.getBoolean(KEY_SZ_DNS_REVERT, false),
            killSwitchGuard = prefs.getBoolean(KEY_SZ_GUARD, false),
            expectedAlwaysOn = prefs.getBoolean(KEY_SZ_EXP_ALWAYS_ON, false),
            expectedLockdown = prefs.getBoolean(KEY_SZ_EXP_LOCKDOWN, false),
            dataAlertGb = prefs.getInt(KEY_SZ_DATA_ALERT_GB, 0),
            restrictedPackages =
                prefs.getStringSet(KEY_SZ_RESTRICTED, emptySet()) ?: emptySet()
        ).sanitized()
        set(value) {
            val clean = value.sanitized()
            prefs.edit()
                .putBoolean(KEY_SZ_DNS_BY_NETWORK, clean.dnsByNetwork)
                .putString(KEY_SZ_WIFI_DNS, clean.wifiDnsHost)
                .putString(KEY_SZ_CELL_DNS, clean.cellularDnsHost)
                .putBoolean(KEY_SZ_DNS_REVERT, clean.dnsRevertOnDisconnect)
                .putBoolean(KEY_SZ_GUARD, clean.killSwitchGuard)
                .putBoolean(KEY_SZ_EXP_ALWAYS_ON, clean.expectedAlwaysOn)
                .putBoolean(KEY_SZ_EXP_LOCKDOWN, clean.expectedLockdown)
                .putInt(KEY_SZ_DATA_ALERT_GB, clean.dataAlertGb)
                .putStringSet(KEY_SZ_RESTRICTED, clean.restrictedPackages)
                .apply()
        }

    /** خوادم DNS الفعلية من الإعدادات الحالية؛ فارغة = اترك البروفايل. */
    fun effectiveDnsServers(): List<String> = com.auravpn.app.data.effectiveDnsServers(
        dnsProvider, customDnsPrimary, customDnsSecondary
    )

    /** MTU الفعلي من الإعدادات الحالية؛ null = لا حقن (تلقائي). */
    fun effectiveMtu(): Int? = com.auravpn.app.data.effectiveMtu(mtuMode, customMtu)

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        runCatching { enumValueOf<T>(prefs.getString(key, default.name)!!) }
            .getOrDefault(default)

    companion object {
        private const val PREFS_NAME = "app_settings"
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_SPLIT_PACKAGES = "split_packages"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_CONNECTION_SOUNDS = "connection_sounds"
        private const val KEY_CONNECTION_VIBRATION = "connection_vibration"
        private const val KEY_DELETE_FEEDBACK = "delete_feedback"
        private const val KEY_SHARE_FEEDBACK = "share_feedback"
        private const val KEY_TOUCH_FEEDBACK = "touch_feedback"
        private const val KEY_VIBRATION_STRENGTH = "vibration_strength"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DNS_PROVIDER = "dns_provider"
        private const val KEY_CUSTOM_DNS_PRIMARY = "custom_dns_primary"
        private const val KEY_CUSTOM_DNS_SECONDARY = "custom_dns_secondary"
        private const val KEY_MTU_MODE = "mtu_mode"
        private const val KEY_CUSTOM_MTU = "custom_mtu"
        private const val KEY_AUTO_CONNECT_ON_LAUNCH = "auto_connect_on_launch"
        private const val KEY_AUTO_CONNECT_ON_BOOT = "auto_connect_on_boot"
        private const val KEY_RULES_CELLULAR = "rules_auto_cellular"
        private const val KEY_RULES_UNTRUSTED_WIFI = "rules_auto_untrusted_wifi"
        private const val KEY_RULES_TRUSTED_DISCONNECT = "rules_trusted_disconnect"
        private const val KEY_RULES_TRUSTED_SSIDS = "rules_trusted_ssids"
        private const val KEY_EXTERNAL_STOP_AT = "external_stop_at_ms"
        private const val KEY_AUTO_UPDATE_CHECK = "auto_update_check"
        private const val KEY_LAST_UPDATE_CHECK_AT = "last_update_check_at_ms"
        private const val KEY_LAST_UPDATE_CHECK_STATUS = "last_update_check_status"
        private const val KEY_SNOOZED_UPDATE_VERSION = "snoozed_update_version"
        private const val KEY_UPDATE_SNOOZE_UNTIL = "update_snooze_until_ms"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_BATTERY_SAVER = "battery_saver"
        private const val KEY_SHARE_AUTO_RESTART = "share_auto_restart"
        private const val KEY_SHARE_AUTO_STOP_MINUTES = "share_auto_stop_minutes"
        private const val KEY_DNS_ONLY_PROVIDER = "dns_only_provider"
        private const val KEY_DNS_ONLY_CUSTOM_PRIMARY = "dns_only_custom_primary"
        private const val KEY_DNS_ONLY_CUSTOM_SECONDARY = "dns_only_custom_secondary"
        private const val KEY_SZ_DNS_BY_NETWORK = "sz_dns_by_network"
        private const val KEY_SZ_WIFI_DNS = "sz_wifi_dns_host"
        private const val KEY_SZ_CELL_DNS = "sz_cell_dns_host"
        private const val KEY_SZ_DNS_REVERT = "sz_dns_revert_disconnect"
        private const val KEY_SZ_GUARD = "sz_kill_guard"
        private const val KEY_SZ_EXP_ALWAYS_ON = "sz_expected_always_on"
        private const val KEY_SZ_EXP_LOCKDOWN = "sz_expected_lockdown"
        private const val KEY_SZ_DATA_ALERT_GB = "sz_data_alert_gb"
        private const val KEY_SZ_RESTRICTED = "sz_restricted_packages"

        // تفويض للدوال النقية على مستوى الحزمة (NetworkSettings.kt)
        // حتى تتوفر أيضاً عبر AppSettings.* لمن يفضّل ذلك.

        fun effectiveDnsServers(
            provider: DnsProvider,
            customPrimary: String,
            customSecondary: String
        ): List<String> = com.auravpn.app.data.effectiveDnsServers(
            provider, customPrimary, customSecondary
        )

        fun isValidIpv4(value: String): Boolean =
            com.auravpn.app.data.isValidIpv4(value)

        fun effectiveMtu(mode: MtuMode, customMtu: Int): Int? =
            com.auravpn.app.data.effectiveMtu(mode, customMtu)

    }
}
