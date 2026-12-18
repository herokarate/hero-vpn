package com.auravpn.app.vpn

import com.auravpn.app.ui.L10n

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.auravpn.app.MainActivity
import com.auravpn.app.R
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ExperienceSettingsStore
import com.auravpn.app.data.DesiredConnectionStore
import com.auravpn.app.data.DesiredMode
import com.auravpn.app.dns.DnsOnlyPhase
import com.auravpn.app.dns.DnsOnlyState
import com.auravpn.app.ssh.HeroVpnService
import com.auravpn.app.ssh.SshPhase
import com.auravpn.app.ssh.SshTunnelState
import com.auravpn.app.widget.HeroWidgetProvider
import com.auravpn.app.openvpn.OpenVpnPhase
import com.auravpn.app.shizuku.ShizukuManager
import com.auravpn.app.openvpn.OpenVpnTunnelState
import com.auravpn.app.xray.XrayPhase
import com.auravpn.app.xray.XrayTunnelState

// ===========================================================================
// قواعد الشبكة: منطق نقي (قابل للاختبار دون أندرويد) + مراقب NetworkCallback
// + تحكم مشترك في النفق تستخدمه القواعد وبلاطة QS والـ Widget.
//
// آلية التشغيل/الفصل (دون لمس VpnViewModel): نفس آلية BootReceiver القائمة —
// آخر بروفايل من LastConnectionStore، وبدء HeroVpnService لوضعي TLS/SSH
// وVMess/VLESS، والفصل عبر
// HeroVpnService.stop. إذن VPN لا يمكن طلبه من
// الخلفية: عند غيابه (أو غياب بروفايل، أو حظر بدء خدمة أمامية من الخلفية)
// يُفتح التطبيق بـ Intent يحمل إجراءً موثقاً في TunnelControl أدناه.
//
// حدود صريحة:
// - المراقب يعيش داخل عملية التطبيق؛ لا توجد خدمة دائمة جديدة. إن قتل
//   النظام العملية توقفت القواعد حتى يوقظها فتح التطبيق أو البلاطة أو
//   الـ Widget أو الإقلاع. هذا مقصود لتجنب خدمة أمامية دائمة وبطارية.
// - فصل خارجي (قواعد/بلاطة/Widget) أثناء اتصال بدأ من الواجهة مع تفعيل
//   إعادة الاتصال التلقائية قد يعيده Drop Monitor في VpnViewModel، لأنه
//   لا يعلم بالفصل الخارجي. نقطة الربط الجاهزة: AppSettings.externalStopAtMs
//   يُضبط عند كل فصل خارجي ويُصفَّر عند كل اتصال خارجي؛ على VpnViewModel
//   (خارج نطاق هذا الجزء) تجاهل إعادة الاتصال إن كان أحدث من بدء الاتصال.
// ===========================================================================

/** نوع الشبكة الأساسية (تحت النفق، لا شبكة VPN نفسها). */
enum class NetworkKind { WIFI, CELLULAR, ETHERNET, OTHER, NONE }

/** لقطة شبكة: النوع وSSID إن أمكنت قراءته (null = غير معروف). */
data class NetworkSnapshot(
    val kind: NetworkKind,
    val ssid: String? = null
) {
    /** مفتاح هوية الشبكة لمنع تكرار القرار نفسه على الشبكة نفسها. */
    val key: String get() = kind.name + "|" + (ssid ?: "?")
}

/**
 * إعدادات قواعد الشبكة. أسماء SSID الموثوقة ليست أسراراً (أسماء شبكات
 * يختارها المستخدم) فتُحفظ في SharedPreferences عادية عبر AppSettings.
 */
data class NetworkRulesConfig(
    val autoConnectOnCellular: Boolean = false,
    val autoConnectOnUntrustedWifi: Boolean = false,
    val disconnectOnTrustedWifi: Boolean = false,
    val trustedSsids: Set<String> = emptySet()
) {
    /** أي قاعدة مفعّلة؟ وجود SSID موثوق وحده يمنع الاتصال التلقائي عليه. */
    val isEnabled: Boolean
        get() = autoConnectOnCellular || autoConnectOnUntrustedWifi ||
            disconnectOnTrustedWifi

    /** نسخة منظفة: SSID صالحة فقط، بلا تكرار، وبحد أقصى. */
    fun sanitized(): NetworkRulesConfig =
        copy(trustedSsids = sanitizeTrustedSsids(trustedSsids))

    fun isTrusted(ssid: String?): Boolean =
        ssid != null && ssid in sanitized().trustedSsids
}

enum class RuleAction { CONNECT, DISCONNECT, NONE }

enum class RuleReason {
    DISABLED, NO_NETWORK, CELLULAR, UNTRUSTED_WIFI, UNKNOWN_SSID_WIFI,
    TRUSTED_WIFI, TRUSTED_WIFI_KEEP, ETHERNET_NO_RULE, OTHER_NO_RULE,
    ALREADY_CONNECTED, ALREADY_DISCONNECTED
}

data class RuleDecision(val action: RuleAction, val reason: RuleReason)

/**
 * قرار القواعد النقي.
 *
 * - بيانات موبايل + قاعدة مفعّلة + غير متصل = اتصال.
 * - Wi-Fi موثوق (SSID معروف ومدرج): لا اتصال تلقائي أبداً، وفصل إن
 *   فعّل المستخدم ذلك وكان النفق قائماً/في طريقه.
 * - Wi-Fi غير موثوق أو SSID غير معروف (بلا إذن موقع مثلاً): يُعامل
 *   كغير موثوق احتياطاً (اتصال إن فُعّلت القاعدة)، ولا يُفصل عليه أبداً.
 * - Ethernet/أخرى/لا شبكة: لا شيء (لا قاعدة لها).
 * [tunnelActive] = متصل أو جارٍ الاتصال، حتى لا نكرر بدءاً فوق بدء.
 */
fun decideNetworkRule(
    config: NetworkRulesConfig,
    snapshot: NetworkSnapshot,
    tunnelActive: Boolean
): RuleDecision {
    val cfg = config.sanitized()
    if (!cfg.isEnabled) return RuleDecision(RuleAction.NONE, RuleReason.DISABLED)
    return when (snapshot.kind) {
        NetworkKind.NONE -> RuleDecision(RuleAction.NONE, RuleReason.NO_NETWORK)
        NetworkKind.ETHERNET ->
            RuleDecision(RuleAction.NONE, RuleReason.ETHERNET_NO_RULE)
        NetworkKind.OTHER -> RuleDecision(RuleAction.NONE, RuleReason.OTHER_NO_RULE)
        NetworkKind.CELLULAR -> when {
            !cfg.autoConnectOnCellular ->
                RuleDecision(RuleAction.NONE, RuleReason.DISABLED)
            tunnelActive ->
                RuleDecision(RuleAction.NONE, RuleReason.ALREADY_CONNECTED)
            else -> RuleDecision(RuleAction.CONNECT, RuleReason.CELLULAR)
        }
        NetworkKind.WIFI -> when {
            cfg.isTrusted(snapshot.ssid) -> when {
                cfg.disconnectOnTrustedWifi && tunnelActive ->
                    RuleDecision(RuleAction.DISCONNECT, RuleReason.TRUSTED_WIFI)
                cfg.disconnectOnTrustedWifi ->
                    RuleDecision(RuleAction.NONE, RuleReason.ALREADY_DISCONNECTED)
                else -> RuleDecision(RuleAction.NONE, RuleReason.TRUSTED_WIFI_KEEP)
            }
            !cfg.autoConnectOnUntrustedWifi ->
                RuleDecision(RuleAction.NONE, RuleReason.DISABLED)
            tunnelActive ->
                RuleDecision(RuleAction.NONE, RuleReason.ALREADY_CONNECTED)
            snapshot.ssid == null ->
                RuleDecision(RuleAction.CONNECT, RuleReason.UNKNOWN_SSID_WIFI)
            else -> RuleDecision(RuleAction.CONNECT, RuleReason.UNTRUSTED_WIFI)
        }
    }
}

/**
 * تنظيف SSID خام من النظام: إزالة علامتي الاقتباس، واعتبار
 * "<unknown ssid>" و"0x" والفارغ غير معروف (null). SSID حساس لحالة
 * الأحرف، فلا نغيّر حالته. نقي وقابل للاختبار.
 */
fun normalizeSsid(raw: String?): String? {
    var value = raw?.trim().orEmpty()
    if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
        value = value.substring(1, value.length - 1).trim()
    }
    if (value.isEmpty() || value == "<unknown ssid>" || value == "0x") return null
    return value
}

/** تنظيف قائمة SSID موثوقة يدخلها المستخدم: قصّ، حد طول، إزالة تكرار. */
fun sanitizeTrustedSsids(values: Collection<String>): Set<String> =
    values.mapNotNull { normalizeSsid(it) }
        .filter { it.length <= MAX_SSID_LENGTH }
        .toSortedSet()
        .take(MAX_TRUSTED_SSIDS)
        .toSortedSet()

const val MAX_SSID_LENGTH = 32
const val MAX_TRUSTED_SSIDS = 20

/**
 * بوابة منع الحلقات: القرار نفسه (إجراء + هوية شبكة) لا يُطبَّق مرتين
 * خلال [suppressMs]، فلا يعيد اتصال فاشل المحاولة ولا يقاتل فصلاً
 * يدوياً على الشبكة نفسها. تغيّر الشبكة أو الإجراء يمر فوراً.
 * الوقت يُحقن للاختبار.
 */
class RuleGate(private val suppressMs: Long = DEFAULT_SUPPRESS_MS) {
    private var lastKey: String? = null
    private var lastAtMs: Long = Long.MIN_VALUE

    fun shouldApply(decision: RuleDecision, snapshot: NetworkSnapshot, nowMs: Long): Boolean {
        if (decision.action == RuleAction.NONE) return false
        val key = decision.action.name + "|" + snapshot.key
        if (key == lastKey && nowMs - lastAtMs < suppressMs) return false
        lastKey = key
        lastAtMs = nowMs
        return true
    }

    fun reset() {
        lastKey = null
        lastAtMs = Long.MIN_VALUE
    }

    companion object {
        /** خمس دقائق: كافية لمنع حلقة، ولا تحبس قاعدة بعد فشل عابر طويلاً. */
        const val DEFAULT_SUPPRESS_MS = 5 * 60_000L
    }
}

// ===========================================================================
// حالة النفق والتحكم المشترك (بلاطة / Widget / قواعد)
// ===========================================================================

enum class TunnelUiState { CONNECTED, CONNECTING, OFF, UNKNOWN_VPN }

enum class ConnectResult {
    STARTED, NEEDS_VPN_PERMISSION, NO_PROFILE, BLOCKED_IN_BACKGROUND, FAILED
}

object TunnelControl {

    /**
     * عقد Intent فتح التطبيق مع إجراء (لمن يربطه في MainActivity لاحقاً):
     * الإجراء في Extra باسم [EXTRA_ACTION] وقيمه [ACTION_TOGGLE] أو
     * [ACTION_CONNECT] أو [ACTION_DISCONNECT]، والمصدر في [EXTRA_SOURCE]
     * (tile/widget/rules/notification). حتى يُربط، فتح التطبيق وحده هو
     * السلوك: يطلب المستخدم إذن VPN أو يختار بروفايلاً ثم يتصل يدوياً.
     */
    const val EXTRA_ACTION = "com.auravpn.app.extra.ACTION"
    const val EXTRA_SOURCE = "com.auravpn.app.extra.SOURCE"
    const val ACTION_TOGGLE = "toggle"
    const val ACTION_CONNECT = "connect"
    const val ACTION_DISCONNECT = "disconnect"
    /** اتصال ببروفايل محدد (اختصار شاشة رئيسية/جدولة): الوضع والمعرّف فقط، لا أسرار. */
    const val ACTION_CONNECT_PROFILE = "connect_profile"
    const val EXTRA_MODE = "com.auravpn.app.extra.MODE"
    const val EXTRA_PROFILE_ID = "com.auravpn.app.extra.PROFILE_ID"
    const val EXTRA_TOKEN = "com.auravpn.app.extra.TOKEN"

    /**
     * توكن داخلي عشوائي محفوظ في تفضيلات خاصة: MainActivity
     * مُصدَّرة كمشغّل، فبدونه يستطيع أي تطبيق إرسال extras متوقعة
     * الأسماء لفصل الـ VPN أو تشغيل بروفايل متجاوزاً قفل التطبيق.
     * يُضمَّن فقط في PendingIntents/اختصارات ينشئها التطبيق نفسه.
     */
    fun internalToken(context: Context): String {
        val prefs = context.applicationContext
            .getSharedPreferences("internal_action", Context.MODE_PRIVATE)
        prefs.getString("token", null)?.takeIf { it.length >= 32 }?.let {
            return it
        }
        val bytes = ByteArray(32)
        java.security.SecureRandom().nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("token", token).commit()
        return token
    }

    fun isValidToken(context: Context, presented: String?): Boolean {
        if (presented.isNullOrEmpty()) return false
        val expected = internalToken(context)
        return java.security.MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            presented.toByteArray(Charsets.UTF_8)
        )
    }

    /**
     * حالة النفق كما تراها الأسطح الخارجية: مراحل الأوضاع داخل العملية،
     * وTRANSPORT_VPN كإشارة أخيرة (قد تكون VPN
     * لتطبيق آخر، فلا نفصلها ولا نبدأ فوقها).
     */
    fun state(context: Context): TunnelUiState {
        if (SshTunnelState.phase == SshPhase.CONNECTED ||
            XrayTunnelState.phase == XrayPhase.CONNECTED ||
            OpenVpnTunnelState.phase == OpenVpnPhase.CONNECTED ||
            DnsOnlyState.phase == DnsOnlyPhase.CONNECTED
        ) {
            return TunnelUiState.CONNECTED
        }
        if ((SshTunnelState.phase != SshPhase.IDLE &&
                SshTunnelState.phase != SshPhase.ERROR) ||
            (XrayTunnelState.phase != XrayPhase.IDLE &&
                XrayTunnelState.phase != XrayPhase.ERROR) ||
            (OpenVpnTunnelState.phase != OpenVpnPhase.IDLE &&
                OpenVpnTunnelState.phase != OpenVpnPhase.ERROR) ||
            DnsOnlyState.phase == DnsOnlyPhase.STARTING
        ) {
            return TunnelUiState.CONNECTING
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        return if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            TunnelUiState.UNKNOWN_VPN
        } else {
            TunnelUiState.OFF
        }
    }

    fun isActive(context: Context): Boolean =
        state(context) == TunnelUiState.CONNECTED ||
            state(context) == TunnelUiState.CONNECTING

    /** هل يوجد آخر بروفايل قابل للاتصال به أصلاً؟ */
    fun hasLastProfile(context: Context): Boolean {
        val last = LastConnectionStore(context).load() ?: return false
        return hasProfile(context, last.mode, last.profileId)
    }

    /** هل يوجد بروفايل محدد قابل للاتصال به؟ */
    fun hasProfile(context: Context, mode: VpnMode, profileId: String): Boolean =
        when (mode) {
            VpnMode.SSH_TLS ->
                LastConnectionResolver.sshProfile(context, profileId) != null
            VpnMode.XRAY ->
                LastConnectionResolver.xrayProfile(context, profileId) != null
            VpnMode.OPENVPN ->
                LastConnectionResolver.openVpnProfile(context, profileId) != null
            VpnMode.DNS_ONLY -> true
        }

    /**
     * اتصال بآخر بروفايل بنفس آلية BootReceiver. لا يطلب إذن VPN (مستحيل
     * من الخلفية) ولا يرمي: النتيجة تخبر المستدعي أن يفتح التطبيق أو
     * ينبّه المستخدم.
     */
    fun connectLast(context: Context): ConnectResult {
        val last = LastConnectionStore(context.applicationContext).load()
            ?: return ConnectResult.NO_PROFILE
        return connectProfile(context, last.mode, last.profileId)
    }

    /**
     * اتصال ببروفايل محدد (جدولة/اختصار) بنفس آلية [connectLast].
     * [manual] true لضغطة مستخدم مباشرة، فيُسجَّل وقتها حتى لا
     * تفصله جدولة متأخرة أقدم من قراره.
     */
    fun connectProfile(
        context: Context,
        mode: VpnMode,
        profileId: String,
        manual: Boolean = false
    ): ConnectResult {
        val appContext = context.applicationContext
        if (VpnService.prepare(appContext) != null) {
            return ConnectResult.NEEDS_VPN_PERMISSION
        }
        if (!hasProfile(appContext, mode, profileId)) {
            return ConnectResult.NO_PROFILE
        }
        return try {
            // بدء خدمة Hero آمن ويُرجع Boolean (1.14.1): false هنا
            // غالباً حظر بدء خدمة مقدمة من الخلفية، فيُعامل كذلك
            // ليصل المستخدم تنبيه «اضغط للاتصال» بدل ادعاء البدء
            val started = when (mode) {
                VpnMode.SSH_TLS -> HeroVpnService.startSsh(appContext, profileId)
                VpnMode.XRAY -> HeroVpnService.startXray(appContext, profileId)
                VpnMode.OPENVPN -> HeroVpnService.startOpenVpn(appContext, profileId)
                VpnMode.DNS_ONLY -> HeroVpnService.startDnsOnly(appContext)
            }
            if (!started) return ConnectResult.BLOCKED_IN_BACKGROUND
            LastConnectionStore(appContext).save(mode, profileId)
            AppSettings(appContext).externalStopAtMs = 0L
            if (manual) {
                ExperienceSettingsStore(appContext).lastManualConnectAtMs =
                    System.currentTimeMillis()
            }
            refreshSurfaces(appContext)
            ConnectResult.STARTED
        } catch (e: Throwable) {
            // ForegroundServiceStartNotAllowedException (Android 12+):
            // بدء خدمة أمامية من الخلفية محظور في هذا السياق.
            if (e.javaClass.simpleName == "ForegroundServiceStartNotAllowedException") {
                ConnectResult.BLOCKED_IN_BACKGROUND
            } else {
                ConnectResult.FAILED
            }
        }
    }

    /**
     * فصل كل أوضاعنا عبر خدمة Hero.
     * يضبط externalStopAtMs لنقطة ربط VpnViewModel الموثقة أعلى الملف.
     */
    fun disconnect(context: Context, manual: Boolean = false) {
        val appContext = context.applicationContext
        DesiredConnectionStore(appContext).clear()
        AppSettings(appContext).externalStopAtMs = System.currentTimeMillis()
        if (manual) {
            ExperienceSettingsStore(appContext).lastManualDisconnectAtMs =
                System.currentTimeMillis()
        }
        runCatching { HeroVpnService.stop(appContext) }
        refreshSurfaces(appContext)
    }

    /**
     * تبديل بلمسة واحدة للبلاطة والـ Widget. [openApp] تُستدعى عند حاجة
     * إذن VPN أو غياب بروفايل أو VPN غير معروف أو حظر خلفي، لأن الحل
     * الوحيد الصادق حينها هو فتح التطبيق.
     */
    fun toggle(context: Context, source: String, openApp: () -> Unit) {
        when (state(context)) {
            TunnelUiState.CONNECTED, TunnelUiState.CONNECTING -> disconnect(context, manual = true)
            TunnelUiState.UNKNOWN_VPN -> openApp()
            TunnelUiState.OFF -> {
                if (connectLast(context) != ConnectResult.STARTED) openApp()
            }
        }
        // تحديث متأخر لأن بدء النفق غير متزامن
        Handler(Looper.getMainLooper()).postDelayed(
            { refreshSurfaces(context.applicationContext) }, 2_500L
        )
    }

    /** Intent فتح التطبيق مع إجراء موثق (انظر عقد EXTRA_ACTION). */
    fun openAppIntent(context: Context, action: String, source: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_ACTION, action)
            putExtra(EXTRA_SOURCE, source)
            putExtra(EXTRA_TOKEN, internalToken(context))
        }

    /** Intent فتح التطبيق للاتصال ببروفايل محدد (معرّف ووضع فقط). */
    fun openAppProfileIntent(
        context: Context,
        mode: VpnMode,
        profileId: String,
        source: String
    ): Intent = openAppIntent(context, ACTION_CONNECT_PROFILE, source).apply {
        putExtra(EXTRA_MODE, mode.name)
        putExtra(EXTRA_PROFILE_ID, profileId)
    }

    /**
     * تنبيه «اضغط للاتصال» ببروفايل محدد عندما تحظر الخلفية بدء
     * الخدمة أو يغيب إذن VPN (جدولة). النص اسم البروفايل فقط.
     */
    fun notifyTapToConnectProfile(
        context: Context,
        mode: VpnMode,
        profileId: String,
        profileName: String
    ) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                appContext, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RULES, L10n.t("قواعد الشبكة"),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val pending = PendingIntent.getActivity(
            appContext, 72,
            openAppProfileIntent(appContext, mode, profileId, "schedule"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_RULES)
            .setSmallIcon(R.drawable.ic_stat_hero)
            .setContentTitle("Hero VPN")
            .setContentText(
                L10n.t("حان موعد الاتصال المجدول بـ «$profileName» — اضغط للاتصال")
            )
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_RULES + 1, notification) }
    }

    /** طلب تحديث البلاطة والـ Widget ليعكسا الحالة الحالية. */
    fun refreshSurfaces(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            TileService.requestListeningState(
                appContext,
                ComponentName(appContext, HeroTileService::class.java)
            )
        }
        runCatching { HeroWidgetProvider.refreshAll(appContext) }
    }

    /**
     * تنبيه «اضغط للاتصال» عندما تحظر الخلفية بدء الخدمة ولا واجهة
     * مفتوحة (قواعد الشبكة). بلا إذن إشعارات لا نفعل شيئاً بصمت.
     */
    fun notifyTapToConnect(context: Context) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                appContext, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE)
            as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_RULES, L10n.t("قواعد الشبكة"), NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val pending = PendingIntent.getActivity(
            appContext, 71,
            openAppIntent(appContext, ACTION_CONNECT, "notification"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_RULES)
            .setSmallIcon(R.drawable.ic_stat_hero)
            .setContentTitle("Hero VPN")
            .setContentText(L10n.t("قواعد الشبكة تريد الاتصال — اضغط لفتح التطبيق والاتصال"))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_RULES, notification) }
    }

    private const val CHANNEL_RULES = "hero_network_rules"
    private const val NOTIFICATION_RULES = 7101
}

// ===========================================================================
// مراقب تغيّر الشبكة
// ===========================================================================

/**
 * يطبق قواعد الشبكة عند تغيّر الشبكة الأساسية (NetworkCallback على
 * شبكات INTERNET غير VPN حتى لا يوقظنا النفق نفسه)، مع debounce
 * وبوابة منع تكرار. يُبدأ من الإعدادات والبلاطة والـ Widget؛ تكرار
 * البدء آمن. يعيش داخل العملية فقط (انظر حدود أعلى الملف).
 */
object NetworkRulesMonitor {

    private const val DEBOUNCE_MS = 2_500L
    private const val SURFACE_POLL_MS = 20_000L

    private val handler = Handler(Looper.getMainLooper())
    private val gate = RuleGate()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var appContext: Context? = null
    private var ssidHint: String? = null
    private var ssidHintAtMs = 0L
    private var lastSurfaceState: TunnelUiState? = null

    private val evaluateRunnable = Runnable { evaluateNowInternal() }
    private val pollRunnable = object : Runnable {
        override fun run() {
            val context = appContext ?: return
            val state = TunnelControl.state(context)
            if (state != lastSurfaceState) {
                lastSurfaceState = state
                TunnelControl.refreshSurfaces(context)
            }
            handler.postDelayed(this, SURFACE_POLL_MS)
        }
    }

    /** بدء المراقبة إن لم تكن قائمة، ثم تقييم فوري للشبكة الحالية. */
    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (callback == null) {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager
            if (cm != null) {
                // ملحوظة: WifiInfo داخل transportInfo قد يصل منقّحاً من
                // SSID، لذا قراءة الاسم الأساسية عبر WifiManager
                // (currentWifiSsid) بشرط إذن الموقع وخدمات الموقع.
                val requestBuilder = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = scheduleEvaluate()

                    override fun onLost(network: Network) {
                        ssidHint = null
                        ssidHintAtMs = 0L
                        scheduleEvaluate()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        caps: NetworkCapabilities
                    ) {
                        ssidFromCaps(caps)?.let {
                            ssidHint = it
                            ssidHintAtMs = System.currentTimeMillis()
                        }
                        scheduleEvaluate()
                    }
                }
                callback = cb
                runCatching { cm.registerNetworkCallback(requestBuilder.build(), cb) }
            }
            handler.removeCallbacks(pollRunnable)
            handler.postDelayed(pollRunnable, SURFACE_POLL_MS)
        }
        scheduleEvaluate()
    }

    /** إيقاف المراقبة (عند تعطيل كل القواعد مثلاً). */
    @Synchronized
    fun stop(context: Context) {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        callback?.let { cb -> runCatching { cm?.unregisterNetworkCallback(cb) } }
        callback = null
        handler.removeCallbacks(evaluateRunnable)
        handler.removeCallbacks(pollRunnable)
        gate.reset()
    }

    /** تقييم فوري بعد تغيير الإعدادات؛ يصفّر البوابة ليعكس الاختيار الجديد. */
    fun evaluateNow(context: Context) {
        appContext = context.applicationContext
        gate.reset()
        handler.removeCallbacks(evaluateRunnable)
        handler.post(evaluateRunnable)
    }

    private fun scheduleEvaluate() {
        // Shizuku اختياري: تحديث SSID في الخلفية دون إذن موقع،
        // وإعادة التقييم إن وصل اسم جديد
        appContext?.let { ctx ->
            ShizukuManager.refreshSsidAsync(ctx) { scheduleEvaluate() }
        }
        handler.removeCallbacks(evaluateRunnable)
        handler.postDelayed(evaluateRunnable, DEBOUNCE_MS)
    }

    private fun evaluateNowInternal() {
        val context = appContext ?: return
        val snapshot = currentSnapshot(context)
        // حزمة Shizuku الاختيارية تعمل حتى لو قواعد الشبكة معطّلة
        com.auravpn.app.shizuku.ShizukuPackMonitor.onNetworkEvaluated(
            context,
            when (snapshot.kind) {
                NetworkKind.WIFI, NetworkKind.ETHERNET ->
                    com.auravpn.app.data.PrivateDnsRule.Kind.WIFI
                NetworkKind.CELLULAR ->
                    com.auravpn.app.data.PrivateDnsRule.Kind.CELLULAR
                NetworkKind.NONE ->
                    com.auravpn.app.data.PrivateDnsRule.Kind.NONE
                NetworkKind.OTHER ->
                    com.auravpn.app.data.PrivateDnsRule.Kind.OTHER
            },
            TunnelControl.isActive(context)
        )
        val config = AppSettings(context).networkRules
        if (!config.isEnabled) return
        val decision = decideNetworkRule(
            config, snapshot, TunnelControl.isActive(context)
        )
        if (!gate.shouldApply(decision, snapshot, System.currentTimeMillis())) return
        when (decision.action) {
            RuleAction.CONNECT -> {
                when (TunnelControl.connectLast(context)) {
                    ConnectResult.STARTED -> Unit
                    // لا واجهة مفتوحة: تنبيه يفتح التطبيق بإجراء اتصال
                    else -> TunnelControl.notifyTapToConnect(context)
                }
            }
            RuleAction.DISCONNECT -> TunnelControl.disconnect(context)
            RuleAction.NONE -> Unit
        }
        TunnelControl.refreshSurfaces(context)
    }

    /**
     * لقطة الشبكة الأساسية الحالية: نفحص كل الشبكات ونختار غير VPN
     * ذات INTERNET، مفضلين المُتحقق منها ثم Wi-Fi/Ethernet على الخلوية
     * (عند اجتماع Wi-Fi وبيانات فالأساسية عادة Wi-Fi).
     */
    fun currentSnapshot(context: Context): NetworkSnapshot {
        val app = context.applicationContext
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return NetworkSnapshot(NetworkKind.NONE)
        var best: Pair<Int, NetworkSnapshot>? = null
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val kind = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    NetworkKind.ETHERNET
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    NetworkKind.CELLULAR
                else -> NetworkKind.OTHER
            }
            val ssid = if (kind == NetworkKind.WIFI) {
                currentWifiSsid(app) ?: ssidFromCaps(caps) ?: ssidHint?.takeIf {
                    System.currentTimeMillis() - ssidHintAtMs <= 60_000L
                }
            } else {
                null
            }
            var score = when (kind) {
                NetworkKind.WIFI -> 40
                NetworkKind.ETHERNET -> 30
                NetworkKind.CELLULAR -> 20
                else -> 10
            }
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                score += 100
            }
            if (best == null || score > best.first) {
                best = score to NetworkSnapshot(kind, ssid)
            }
        }
        return best?.second ?: NetworkSnapshot(NetworkKind.NONE)
    }

    /** SSID من WifiInfo داخل القدرات (Android 12+، يحتاج إذن موقع). */
    private fun ssidFromCaps(caps: NetworkCapabilities): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val info = caps.transportInfo as? WifiInfo ?: return null
        return normalizeSsid(info.ssid)
    }

    /**
     * SSID الحالي عبر WifiManager. على Android 10+ يرجع "<unknown ssid>"
     * دون إذن موقع دقيق ودون تشغيل خدمات الموقع، فيتحول هنا إلى null.
     */
    @Suppress("DEPRECATION")
    fun currentWifiSsid(context: Context): String? {
        val wifi = context.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val direct = wifi?.let {
            runCatching { normalizeSsid(it.connectionInfo?.ssid) }.getOrNull()
        }
        // بديل Shizuku الاختياري: آخر SSID قُرئ بصلاحية shell دون موقع
        return direct ?: ShizukuManager.cachedSsid
    }

    /** هل إذن الموقع الدقيق ممنوح (شرط قراءة SSID على أندرويد حديث)؟ */
    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
}
