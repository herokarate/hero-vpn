package com.auravpn.app.ui

import android.content.Context
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.FeedbackSettings
import com.auravpn.app.data.VibrationStrength
import com.auravpn.app.data.DataCapConfig
import com.auravpn.app.data.ExperienceSettingsStore
import com.auravpn.app.data.ScheduleRule
import com.auravpn.app.data.ScheduleStore
import com.auravpn.app.data.DnsProvider
import com.auravpn.app.data.JsonMini
import com.auravpn.app.data.MtuMode
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.SplitMode
import com.auravpn.app.data.SplitTunnelConfig
import com.auravpn.app.data.SshProfile
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.Subscription
import com.auravpn.app.data.SubscriptionStore
import com.auravpn.app.data.ThemeMode
import com.auravpn.app.data.XrayProfile
import com.auravpn.app.data.XrayProfileStore
import com.auravpn.app.vpn.ConnectionSchedule
import com.auravpn.app.vpn.ExperienceAlerts

/**
 * تجميع/استعادة النسخة الاحتياطية من مخازن الواجهة الحالية:
 * بروفايلات TLS/SSH وVMess/VLESS وOpenVPN والإعدادات.
 *
 * الصيغة JSON واحدة (`type: hero-vpn-backup`, version 1) تُشفَّر بعدها بـ
 * BackupCrypto في شاشة الإعدادات قبل الكتابة عبر SAF. النص الصريح يحتوي
 * بيانات اعتماد، فلا يُعرض في الواجهة ولا يُكتب في أي سجل أبداً.
 *
 * الاستيراد يدمج البروفايلات (upsert بالـ id) ولا يحذف الموجود، ويعيد
 * الإعدادات كـ [SettingsSnapshot]. نسخ قديمة فيها قسم wireguard
 * (قبل 1.15.0) تُستعاد مع تجاهل ذلك القسم وحده.
 * لمن يستدعيه ليطبقها عبر دوال تحديث VpnViewModel (فتُحفظ فوراً في
 * AppSettings وتُعاد إعادة الاتصال عند الحاجة).
 */
object BackupManager {

    const val BACKUP_TYPE = "hero-vpn-backup"
    const val BACKUP_VERSION = 1
    const val SUGGESTED_FILE_NAME = "hero-vpn-backup.hvbak"
    private const val MAX_PROFILES_PER_TYPE = 1000

    /** لقطة إعدادات قابلة للنقل (AppSettings نفسه مخزن prefs لا قيمة). */
    data class SettingsSnapshot(
        val themeMode: ThemeMode,
        val dnsProvider: DnsProvider,
        val customDnsPrimary: String,
        val customDnsSecondary: String,
        val mtuMode: MtuMode,
        val customMtu: Int,
        val autoConnectOnLaunch: Boolean,
        val autoConnectOnBoot: Boolean,
        val splitTunnel: SplitTunnelConfig,
        val autoReconnect: Boolean,
        val language: String = "system",
        val batterySaver: Boolean = false,
        val connectionSounds: Boolean = true,
        val feedback: FeedbackSettings = FeedbackSettings(),
        val dnsOnlyProvider: DnsProvider = DnsProvider.ADGUARD,
        val dnsOnlyCustomPrimary: String = "",
        val dnsOnlyCustomSecondary: String = "",
        val shizukuPack: com.auravpn.app.data.ShizukuPackSettings =
            com.auravpn.app.data.ShizukuPackSettings()
    )

    data class Restored(
        val settings: SettingsSnapshot?,
        val sshCount: Int,
        val xrayCount: Int,
        val openVpnCount: Int = 0
    )

    /** يبني JSON النسخة من المخازن الحالية. يُستدعى على خيط IO. */
    fun buildJson(context: Context): String {
        val settings = snapshot(context)
        val sshProfiles = SshProfileStore(context).loadAll()
        val xrayProfiles = XrayProfileStore(context).loadAll()
        val openVpnProfiles = OpenVpnProfileStore(context).loadAll()
        val root = linkedMapOf<String, Any?>(
            "type" to BACKUP_TYPE,
            "version" to BACKUP_VERSION,
            "exportedAt" to System.currentTimeMillis(),
            "settings" to encodeSettings(settings),
            "sshProfiles" to sshProfiles.map { JsonMini.parse(it.toJson()) },
            "xrayProfiles" to xrayProfiles.map { JsonMini.parse(it.toJson()) },
            "openVpnProfiles" to openVpnProfiles.map { JsonMini.parse(it.toJson()) },
            "subscriptions" to SubscriptionStore(context).loadAll().map { JsonMini.parse(it.toJson()) },
            "profileMeta" to ProfileMetaStore(context).exportState().let { (favorites, sorts) ->
                linkedMapOf<String, Any?>(
                    "favorites" to favorites.sorted(),
                    "sorts" to sorts,
                    "expiries" to ProfileMetaStore(context).expiries()
                )
            },
            "experience" to ExperienceSettingsStore(context).let { experience ->
                linkedMapOf<String, Any?>(
                    "expiryAlertDays" to experience.expiryAlertDays,
                    "dataCap" to linkedMapOf<String, Any?>(
                        "enabled" to experience.dataCap.enabled,
                        "limitBytes" to experience.dataCap.limitBytes,
                        "cycleStartDay" to experience.dataCap.cycleStartDay,
                        "disconnectAtLimit" to experience.dataCap.disconnectAtLimit
                    )
                )
            },
            "scheduleRules" to ScheduleStore(context).loadAll()
                .map { JsonMini.parse(it.toJson()) }
        )
        return JsonMini.stringify(root)
    }

    /**
     * يفك JSON نسخة (بعد فك التشفير) ويعيد الحفظ عبر المخازن نفسها.
     * يرمي [IllegalArgumentException] برسالة عربية آمنة عند أي تلف،
     * دون تضمين أي جزء من محتوى النسخة في الرسالة.
     * يُستدعى على خيط IO.
     */
    fun restore(context: Context, json: String): Restored {
        val root = JsonMini.parse(json) as? Map<*, *>
            ?: throw IllegalArgumentException(L10n.t("ملف النسخة الاحتياطية غير صالح."))
        @Suppress("UNCHECKED_CAST")
        val obj = root as Map<String, Any?>
        if (obj["type"] != BACKUP_TYPE) {
            throw IllegalArgumentException(L10n.t("هذا الملف ليس نسخة احتياطية من Hero VPN."))
        }
        val version = (obj["version"] as? Number)?.toInt()
        if (version == null || version > BACKUP_VERSION) {
            throw IllegalArgumentException(
                L10n.t("إصدار النسخة الاحتياطية أحدث مما يدعمه هذا الإصدار من التطبيق.")
            )
        }

        // نحلّل كل شيء أولاً قبل أي كتابة، حتى لا تترك نسخة تالفة نصف استعادة
        val sshProfiles = parseProfiles(obj["sshProfiles"]) { SshProfile.parse(it) }
        val xrayProfiles = parseProfiles(obj["xrayProfiles"]) { XrayProfile.parse(it) }
        val openVpnProfiles = parseProfiles(obj["openVpnProfiles"]) { OpenVpnProfile.parse(it) }
        val subscriptions = parseProfiles(obj["subscriptions"]) { Subscription.parse(it) }
        // قسم wireguard في نسخ قبل 1.15.0 يُتجاهل عمداً
        val settings = (obj["settings"] as? Map<*, *>)?.let { decodeSettings(it) }

        // دمج وحفظ واحد لكل مخزن بعد تحليل الكل: لا نصف استعادة عند تلف قسم
        SshProfileStore(context).let { store ->
            store.saveAll((store.loadAll().associateBy { it.id } +
                sshProfiles.associateBy { it.id }).values.toList())
        }
        XrayProfileStore(context).let { store ->
            store.saveAll((store.loadAll().associateBy { it.id } +
                xrayProfiles.associateBy { it.id }).values.toList())
        }
        OpenVpnProfileStore(context).let { store ->
            store.saveAll((store.loadAll().associateBy { it.id } +
                openVpnProfiles.associateBy { it.id }).values.toList())
        }
        SubscriptionStore(context).let { store ->
            store.saveAll((store.loadAll().associateBy { it.id } +
                subscriptions.associateBy { it.id }).values.toList())
        }
        (obj["profileMeta"] as? Map<*, *>)?.let { rawMeta ->
            @Suppress("UNCHECKED_CAST")
            val meta = rawMeta as Map<String, Any?>
            val favorites = (meta["favorites"] as? List<*>)
                ?.filterIsInstance<String>()?.toSet() ?: emptySet()
            val sorts = (meta["sorts"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    if (k is String && v is String) k to v else null
                }?.toMap() ?: emptyMap()
            ProfileMetaStore(context).importState(favorites, sorts)
            (meta["expiries"] as? Map<*, *>)?.entries?.forEach { (k, v) ->
                val expiresAt = (v as? Number)?.toLong() ?: 0L
                if (k is String && expiresAt > 0L && k.length <= 200) {
                    ProfileMetaStore(context).setExpiryAtMs(k, expiresAt)
                }
            }
        }
        (obj["experience"] as? Map<*, *>)?.let { rawExperience ->
            @Suppress("UNCHECKED_CAST")
            val experience = rawExperience as Map<String, Any?>
            val store = ExperienceSettingsStore(context)
            (experience["expiryAlertDays"] as? Number)?.let {
                store.expiryAlertDays = it.toInt()
            }
            (experience["dataCap"] as? Map<*, *>)?.let { rawCap ->
                @Suppress("UNCHECKED_CAST")
                val cap = rawCap as Map<String, Any?>
                store.dataCap = DataCapConfig(
                    enabled = (cap["enabled"] as? Boolean) ?: false,
                    limitBytes = (cap["limitBytes"] as? Number)?.toLong() ?: 0L,
                    cycleStartDay =
                        (cap["cycleStartDay"] as? Number)?.toInt() ?: 1,
                    disconnectAtLimit =
                        (cap["disconnectAtLimit"] as? Boolean) ?: false
                )
            }
        }
        val scheduleRules = (obj["scheduleRules"] as? List<*>)
            ?.mapNotNull { entry ->
                ScheduleRule.parse(JsonMini.stringify(entry))
            }
            ?.filter { runCatching { it.validate() }.isSuccess }
            ?.take(ScheduleStore.MAX_RULES)
            ?: emptyList()
        if (scheduleRules.isNotEmpty()) {
            val store = ScheduleStore(context)
            val merged = (store.loadAll().associateBy { it.id } +
                scheduleRules.associateBy { it.id })
                .values.take(ScheduleStore.MAX_RULES)
            store.saveAll(merged)
        }
        ConnectionSchedule.reschedule(context)
        runCatching { ExperienceAlerts.checkAndNotify(context) }
        return Restored(
            settings = settings,
            sshCount = sshProfiles.size,
            xrayCount = xrayProfiles.size,
            openVpnCount = openVpnProfiles.size
        )
    }

    private fun <T> parseProfiles(raw: Any?, parse: (String) -> T): List<T> {
        if (raw == null) return emptyList()
        val list = raw as? List<*>
            ?: throw IllegalArgumentException(L10n.t("قائمة بروفايلات داخل النسخة تالفة."))
        require(list.size <= MAX_PROFILES_PER_TYPE) {
            L10n.t("عدد البروفايلات داخل النسخة أكبر من الحد المسموح.")
        }
        return list.map { entry ->
            // نعيد تسلسل كل بروفايل ونمرره لمحلله الرسمي ليتحقق منه كاملاً
            parse(JsonMini.stringify(entry))
        }
    }

    private fun snapshot(context: Context): SettingsSnapshot =
        AppSettings(context).let { stored ->
            SettingsSnapshot(
                themeMode = stored.themeMode,
                dnsProvider = stored.dnsProvider,
                customDnsPrimary = stored.customDnsPrimary,
                customDnsSecondary = stored.customDnsSecondary,
                mtuMode = stored.mtuMode,
                customMtu = stored.customMtu,
                autoConnectOnLaunch = stored.autoConnectOnLaunch,
                autoConnectOnBoot = stored.autoConnectOnBoot,
                splitTunnel = stored.splitTunnel,
                autoReconnect = stored.autoReconnect,
                language = stored.language,
                batterySaver = stored.batterySaver,
                connectionSounds = stored.connectionSounds,
                feedback = stored.feedback,
                dnsOnlyProvider = stored.dnsOnlyProvider,
                dnsOnlyCustomPrimary = stored.dnsOnlyCustomPrimary,
                dnsOnlyCustomSecondary = stored.dnsOnlyCustomSecondary,
                shizukuPack = stored.shizukuPack
            )
        }

    private fun encodeSettings(settings: SettingsSnapshot): Map<String, Any?> = linkedMapOf(
        "themeMode" to settings.themeMode.name,
        "dnsProvider" to settings.dnsProvider.name,
        "customDnsPrimary" to settings.customDnsPrimary,
        "customDnsSecondary" to settings.customDnsSecondary,
        "mtuMode" to settings.mtuMode.name,
        "customMtu" to settings.customMtu,
        "autoConnectOnLaunch" to settings.autoConnectOnLaunch,
        "autoConnectOnBoot" to settings.autoConnectOnBoot,
        "autoReconnect" to settings.autoReconnect,
        "language" to settings.language,
        "batterySaver" to settings.batterySaver,
        "connectionSounds" to settings.connectionSounds,
        "connectionVibration" to settings.feedback.connectionVibration,
        "deleteFeedback" to settings.feedback.deleteFeedback,
        "shareFeedback" to settings.feedback.shareFeedback,
        "touchFeedback" to settings.feedback.touchFeedback,
        "vibrationStrength" to settings.feedback.vibrationStrength.name,
        "dnsOnlyProvider" to settings.dnsOnlyProvider.name,
        "dnsOnlyCustomPrimary" to settings.dnsOnlyCustomPrimary,
        "dnsOnlyCustomSecondary" to settings.dnsOnlyCustomSecondary,
        "shizukuPack" to linkedMapOf<String, Any?>(
            "dnsByNetwork" to settings.shizukuPack.dnsByNetwork,
            "wifiDnsHost" to settings.shizukuPack.wifiDnsHost,
            "cellularDnsHost" to settings.shizukuPack.cellularDnsHost,
            "dnsRevertOnDisconnect" to settings.shizukuPack.dnsRevertOnDisconnect,
            "killSwitchGuard" to settings.shizukuPack.killSwitchGuard,
            "expectedAlwaysOn" to settings.shizukuPack.expectedAlwaysOn,
            "expectedLockdown" to settings.shizukuPack.expectedLockdown,
            "dataAlertGb" to settings.shizukuPack.dataAlertGb,
            "restrictedPackages" to settings.shizukuPack.restrictedPackages.sorted()
        ),
        "splitTunnel" to linkedMapOf<String, Any?>(
            "mode" to settings.splitTunnel.mode.name,
            "packages" to settings.splitTunnel.packages.sorted()
        )
    )

    private fun decodeShizukuPack(
        raw: Any?
    ): com.auravpn.app.data.ShizukuPackSettings {
        val obj = (raw as? Map<*, *>) ?: return com.auravpn.app.data.ShizukuPackSettings()
        @Suppress("UNCHECKED_CAST")
        val map = obj as Map<String, Any?>
        return com.auravpn.app.data.ShizukuPackSettings(
            dnsByNetwork = (map["dnsByNetwork"] as? Boolean) ?: false,
            wifiDnsHost = (map["wifiDnsHost"] as? String) ?: "",
            cellularDnsHost = (map["cellularDnsHost"] as? String) ?: "",
            dnsRevertOnDisconnect =
                (map["dnsRevertOnDisconnect"] as? Boolean) ?: false,
            killSwitchGuard = (map["killSwitchGuard"] as? Boolean) ?: false,
            expectedAlwaysOn = (map["expectedAlwaysOn"] as? Boolean) ?: false,
            expectedLockdown = (map["expectedLockdown"] as? Boolean) ?: false,
            dataAlertGb = (map["dataAlertGb"] as? Number)?.toInt() ?: 0,
            restrictedPackages = (map["restrictedPackages"] as? List<*>)
                ?.filterIsInstance<String>()?.toSet() ?: emptySet()
        ).sanitized()
    }

    private fun decodeSettings(raw: Map<*, *>): SettingsSnapshot {
        @Suppress("UNCHECKED_CAST")
        val obj = raw as Map<String, Any?>
        fun <T : Enum<T>> enumValue(key: String, values: Array<T>, fallback: T): T =
            values.firstOrNull { it.name == obj[key] } ?: fallback
        val split = (obj["splitTunnel"] as? Map<*, *>)?.let { rawSplit ->
            @Suppress("UNCHECKED_CAST")
            val splitObj = rawSplit as Map<String, Any?>
            SplitTunnelConfig(
                mode = SplitMode.values()
                    .firstOrNull { it.name == splitObj["mode"] } ?: SplitMode.OFF,
                packages = (splitObj["packages"] as? List<*>)
                    ?.filterIsInstance<String>()?.toSet() ?: emptySet()
            )
        } ?: SplitTunnelConfig()
        // الافتراضيات نفسها في AppSettings عند غياب أي حقل من النسخة
        return SettingsSnapshot(
            themeMode = enumValue("themeMode", ThemeMode.values(), ThemeMode.SYSTEM),
            dnsProvider = enumValue("dnsProvider", DnsProvider.values(), DnsProvider.PROFILE),
            customDnsPrimary = (obj["customDnsPrimary"] as? String) ?: "",
            customDnsSecondary = (obj["customDnsSecondary"] as? String) ?: "",
            mtuMode = enumValue("mtuMode", MtuMode.values(), MtuMode.DEFAULT_1280),
            customMtu = (obj["customMtu"] as? Number)?.toInt() ?: 1280,
            autoConnectOnLaunch = (obj["autoConnectOnLaunch"] as? Boolean) ?: false,
            autoConnectOnBoot = (obj["autoConnectOnBoot"] as? Boolean) ?: false,
            splitTunnel = split,
            autoReconnect = (obj["autoReconnect"] as? Boolean) ?: true,
            language = (obj["language"] as? String) ?: "system",
            batterySaver = (obj["batterySaver"] as? Boolean) ?: false,
            connectionSounds = (obj["connectionSounds"] as? Boolean) ?: true,
            // نسخ قديمة بلا حقول اهتزاز: افتراضيات معتدلة،
            // ومفتاح الصوت القديم يبقى محترماً كما كان
            feedback = FeedbackSettings(
                connectionSounds =
                    (obj["connectionSounds"] as? Boolean) ?: true,
                connectionVibration =
                    (obj["connectionVibration"] as? Boolean) ?: true,
                deleteFeedback =
                    (obj["deleteFeedback"] as? Boolean) ?: true,
                shareFeedback =
                    (obj["shareFeedback"] as? Boolean) ?: true,
                touchFeedback =
                    (obj["touchFeedback"] as? Boolean) ?: true,
                vibrationStrength = enumValue(
                    "vibrationStrength", VibrationStrength.values(),
                    VibrationStrength.MEDIUM
                )
            ),
            dnsOnlyProvider = enumValue(
                "dnsOnlyProvider", DnsProvider.values(), DnsProvider.ADGUARD
            ).takeIf { it != DnsProvider.PROFILE } ?: DnsProvider.ADGUARD,
            dnsOnlyCustomPrimary = (obj["dnsOnlyCustomPrimary"] as? String) ?: "",
            dnsOnlyCustomSecondary =
                (obj["dnsOnlyCustomSecondary"] as? String) ?: "",
            shizukuPack = decodeShizukuPack(obj["shizukuPack"])
        )
    }
}
