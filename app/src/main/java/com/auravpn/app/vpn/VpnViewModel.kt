package com.auravpn.app.vpn

import com.auravpn.app.ui.L10n

import android.app.Application
import android.content.Intent
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.data.EphemeralProfiles
import com.auravpn.app.data.FeedbackSettings
import com.auravpn.app.data.FreeProfileCleanup
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.ScheduleStore
import com.auravpn.app.proxy.ShareProxyState
import com.auravpn.app.data.ConnectionLog
import com.auravpn.app.data.DesiredConnectionStore
import com.auravpn.app.data.DesiredMode
import com.auravpn.app.data.ServiceReconnectCore
import com.auravpn.app.data.ExperienceSettingsStore
import com.auravpn.app.data.DnsProvider
import com.auravpn.app.data.SmartCandidate
import com.auravpn.app.data.SmartConnect
import com.auravpn.app.data.SmartConnectPrefs
import com.auravpn.app.data.SmartFailoverSession
import com.auravpn.app.data.SmartKind
import com.auravpn.app.data.SmartProbe
import com.auravpn.app.data.SmartProbeResult
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.XrayProfileStore
import com.auravpn.app.data.MtuMode
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.ReconnectPolicy
import com.auravpn.app.data.SplitTunnelConfig
import com.auravpn.app.data.SshProfile
import com.auravpn.app.data.ThemeMode
import com.auravpn.app.data.XrayProfile
import com.auravpn.app.data.XrayProtocol
import com.auravpn.app.dns.DnsOnlyPhase
import com.auravpn.app.dns.DnsOnlyServers
import com.auravpn.app.dns.DnsOnlyState
import com.auravpn.app.data.UsageMode
import com.auravpn.app.data.UsageStatsStore
import com.auravpn.app.data.effectiveDnsServers
import com.auravpn.app.data.effectiveMtu
import com.auravpn.app.ssh.HeroVpnService
import com.auravpn.app.ssh.SshPhase
import com.auravpn.app.ssh.SshTunnelState
import com.auravpn.app.openvpn.OpenVpnDiagnostics
import com.auravpn.app.openvpn.OpenVpnPhase
import com.auravpn.app.openvpn.OpenVpnTunnelState
import com.auravpn.app.xray.XrayPhase
import com.auravpn.app.xray.XrayTunnelState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LinkState { IDLE, CONNECTING, UP, ERROR }

enum class VpnMode { SSH_TLS, XRAY, OPENVPN, DNS_ONLY }

/**
 * يدير أوضاع الاتصال (TLS/SSH وXray وOpenVPN وDNS فقط) عبر خدمة
 * Hero الموحدة، وإعادة الاتصال والاتصال الذكي والإحصائيات.
 * عدادات السرعة تقرأ الأرقام الفعلية من حالات الأنفاق، لا محاكاة.
 */
class VpnViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = AppSettings(app)
    private val desiredStore = DesiredConnectionStore(app)
    private val lastConnectionStore = LastConnectionStore(app)
    private val smartPrefs = SmartConnectPrefs(app)

    var splitTunnel by mutableStateOf(settings.splitTunnel)
        private set
    var autoReconnect by mutableStateOf(settings.autoReconnect)
        private set
    var connectionSounds by mutableStateOf(settings.connectionSounds)
        private set
    /** إعدادات الأصوات والاهتزاز كاملة (قسمها في الإعدادات). */
    var feedback by mutableStateOf(settings.feedback)
        private set
    /**
     * يزيد عند حفظ بروفايل حر نجح اتصاله أو تنظيف متراكم قديم،
     * فتعيد الواجهة تحميل قوائم البروفايلات.
     */
    var profilesSavedVersion by mutableIntStateOf(0)
        private set
    var themeMode by mutableStateOf(settings.themeMode)
        private set
    var dnsProvider by mutableStateOf(settings.dnsProvider)
        private set
    var customDnsPrimary by mutableStateOf(settings.customDnsPrimary)
        private set
    var customDnsSecondary by mutableStateOf(settings.customDnsSecondary)
        private set
    var dnsOnlyProvider by mutableStateOf(settings.dnsOnlyProvider)
        private set
    var dnsOnlyCustomPrimary by mutableStateOf(settings.dnsOnlyCustomPrimary)
        private set
    var dnsOnlyCustomSecondary by mutableStateOf(settings.dnsOnlyCustomSecondary)
        private set

    var mtuMode by mutableStateOf(settings.mtuMode)
        private set
    var customMtu by mutableStateOf(settings.customMtu)
        private set
    var autoConnectOnLaunch by mutableStateOf(settings.autoConnectOnLaunch)
        private set
    var autoConnectOnBoot by mutableStateOf(settings.autoConnectOnBoot)
        private set
    var batterySaver by mutableStateOf(settings.batterySaver)
        private set
    var language by mutableStateOf(settings.language)
        private set

    /** آخر وضع/بروفايل مختار أو متصل به (للاتصال التلقائي واختيار الواجهة). */
    var lastConnection by mutableStateOf(lastConnectionStore.load())
        private set

    /**
     * الوضع المعروض. يُستعاد عند الإنشاء من النفق النشط فعلياً ثم
     * الاتصال المطلوب ثم آخر اختيار (انظر [restoreSelectionFromStores])،
     * فلا تعرض واجهة جديدة وضعاً بينما نفق آخر قائم.
     */
    var mode by mutableStateOf(VpnMode.SSH_TLS)
        private set

    /** معرّف بروفايل الوضع الحالي المستعاد عند الإنشاء/المزامنة، أو null. */
    var restoredProfileId by mutableStateOf<String?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    // حالة التشخيص: فحص IP وPing البروفايل المختار
    var ipCheckStatus by mutableStateOf(DiagnosticStatus.IDLE)
        private set
    var ipCheckResult by mutableStateOf<String?>(null)
        private set
    var pingStatus by mutableStateOf(DiagnosticStatus.IDLE)
        private set
    // فحص الدولة: قبل الاتصال وبعده، دون تسجيل الـ IP في أي سجل
    var countryStatus by mutableStateOf(DiagnosticStatus.IDLE)
        private set
    var countryBefore by mutableStateOf<Diagnostics.CountryInfo?>(null)
        private set
    var countryNow by mutableStateOf<Diagnostics.CountryInfo?>(null)
        private set
    var countryError by mutableStateOf<String?>(null)
        private set
    var pingResult by mutableStateOf<String?>(null)
        private set
    /** حالة إعادة الاتصال الظاهرة في الواجهة، أو null عند عدم وجودها. */
    var reconnectStatus by mutableStateOf<String?>(null)
        private set

    // الاتصال الذكي: إعداد التشغيل/الإيقاف وحالة الجلسة ونتائج الاختبار
    var smartEnabled by mutableStateOf(smartPrefs.enabled)
        private set
    /** جارٍ اختبار البروفايلات الآن (قبل الاتصال بالأفضل). */
    var smartProbing by mutableStateOf(false)
        private set
    /** جلسة اتصال ذكي نشطة: اختبار أو اتصال أو failover مسلّح بعد الاتصال. */
    var smartActive by mutableStateOf(false)
        private set
    /** حالة الاتصال الذكي الظاهرة في الواجهة (أسماء بروفايلات وأزمنة فقط). */
    var smartStatus by mutableStateOf<String?>(null)
        private set
    /** نتائج اختبار البروفايلات مرتبة من الأفضل، لعرضها في الواجهة. */
    var smartResults by mutableStateOf<List<SmartProbeResult>>(emptyList())
        private set
    /** مفتاح المرشح الحالي في جلسة الاتصال الذكي، أو null. */
    var smartCurrentKey by mutableStateOf<String?>(null)
        private set

    private var smartJob: Job? = null
    private var smartSession: SmartFailoverSession? = null
    /** الجلسة الحالية سلسلة خوادم OpenVPN مجانية لا اتصال ذكي عام. */
    private var smartFreeChain = false
    /** مهلة تأكيد اتصال مرشح الجلسة الحالية قبل الانتقال للتالي. */
    private var smartTimeoutMs = SmartConnect.CONNECT_TIMEOUT_MS

    /** بادئة حالة الجلسة الظاهرة حسب نوعها. */
    private fun smartLabel(): String =
        if (smartFreeChain) L10n.t("خوادم مجانية: ") else L10n.t("الاتصال الذكي: ")
    private var smartAttemptStartedAt = 0L
    private var smartConnectedOnce = false
    private var smartGraceUntil = 0L
    /** true أثناء اتصال يبدأه الاتصال الذكي نفسه حتى لا يلغي جلسته. */
    private var inSmartConnect = false

    /**
     * وقت بدء الاتصال الحالي من الواجهة/الاتصال الذكي. يقارَن بـ
     * [AppSettings.externalStopAtMs]: فصل خارجي (قواعد شبكة/بلاطة/
     * Widget) أحدث من بدء الاتصال فصل مقصود، فلا تقاتله إعادة
     * الاتصال التلقائية ولا failover الاتصال الذكي.
     */
    private var connectionStartedAtMs = 0L

    /** تسجيل بدء اتصال جديد وتصفير علامة الفصل الخارجي القديمة. */
    /** true أثناء اتصال تلقائي/ذكي حتى لا يُحسب قراراً يدوياً للجدولة. */
    private var suppressManualMark = false

    private fun markConnectionStarted() {
        connectionStartedAtMs = System.currentTimeMillis()
        if (settings.externalStopAtMs != 0L) settings.externalStopAtMs = 0L
        if (!suppressManualMark && !inSmartConnect) {
            ExperienceSettingsStore(getApplication()).lastManualConnectAtMs =
                connectionStartedAtMs
        }
    }

    /** هل حدث فصل خارجي مقصود بعد بدء الاتصال الحالي؟ */
    private fun externalStopRequested(): Boolean {
        val stopAt = settings.externalStopAtMs
        return stopAt > 0L && stopAt > connectionStartedAtMs
    }

    /**
     * احترام الفصل الخارجي: إلغاء إعادة الاتصال التلقائية وجلسة
     * الاتصال الذكي فوراً دون إعادة وصل. يُرجع true إن حدث فعلاً.
     */
    private fun handleExternalStopIfNeeded(): Boolean {
        if (!externalStopRequested()) return false
        val wasSmart = smartActive || smartProbing
        userWantsConnection = false
        wasConnected = false
        cancelReconnect()
        cancelSmartSession(
            status = if (wasSmart) {
                L10n.t("تم الفصل من خارج التطبيق (قواعد شبكة/بلاطة/Widget) — ") +
                    L10n.t("لن يعيد الاتصال الذكي الوصل.")
            } else {
                null
            }
        )
        return true
    }

    /**
     * اتصال بآخر بروفايل مختار (لبلاطة QS والـ Widget وتنبيه
     * القواعد عبر MainActivity). لا يطلب إذن VPN بنفسه: يُرجع
     * false إن غاب الإذن أو البروفايل، وtrue إن بدأ اتصالاً أو
     * كان النفق قائماً/في طريقه أصلاً.
     */
    fun connectLastProfile(): Boolean {
        if (connectedConfirmed || heroServiceActive || smartProbing) {
            return true
        }
        if (permissionIntent() != null) return false
        val last = lastConnection ?: return false
        val context = getApplication<Application>()
        return when (last.mode) {
            VpnMode.SSH_TLS -> LastConnectionResolver
                .sshProfile(context, last.profileId)
                ?.also { connectSsh(it) } != null
            VpnMode.XRAY -> LastConnectionResolver
                .xrayProfile(context, last.profileId)
                ?.also { connectXray(it) } != null
            VpnMode.OPENVPN -> LastConnectionResolver
                .openVpnProfile(context, last.profileId)
                ?.also { connectOpenVpn(it) } != null
            VpnMode.DNS_ONLY -> {
                connectDnsOnly()
                true
            }
        }
    }

    /** اتصال ببروفايل محدد (اختصار شاشة رئيسية/جدولة عبر الواجهة). */
    fun connectProfile(mode: VpnMode, profileId: String): Boolean {
        if (permissionIntent() != null) return false
        val context = getApplication<Application>()
        return when (mode) {
            VpnMode.SSH_TLS -> LastConnectionResolver
                .sshProfile(context, profileId)
                ?.also { connectSsh(it) } != null
            VpnMode.XRAY -> LastConnectionResolver
                .xrayProfile(context, profileId)
                ?.also { connectXray(it) } != null
            VpnMode.OPENVPN -> LastConnectionResolver
                .openVpnProfile(context, profileId)
                ?.also { connectOpenVpn(it) } != null
            VpnMode.DNS_ONLY -> {
                connectDnsOnly()
                true
            }
        }
    }

    /**
     * تبديل خارجي (بلاطة/Widget): فصل إن كان النفق قائماً أو في
     * طريقه أو جلسة ذكية نشطة، وإلا اتصال بآخر بروفايل.
     * يُرجع false فقط إن تعذر الاتصال لغياب إذن VPN أو بروفايل.
     */
    fun toggleExternalConnection(): Boolean =
        if (connectedConfirmed || heroServiceActive || smartActive) {
            disconnect()
            true
        } else {
            connectLastProfile()
        }

    // الاتصال المطلوب من المستخدم (لإعادة الاتصال التلقائية)
    // حالة قابلة للملاحظة: الواجهة تميّز بها سقوطاً مؤقتاً (إعادة
    // اتصال جارية/جلسة ذكية) من فصل يدوي/نهائي، لمشاركة الكمبيوتر
    private var userWantsConnection by mutableStateOf(false)

    /** هل ما زال المستخدم يريد الاتصال (نفق قائم أو إعادة اتصال/ذكي جارية)؟ */
    val wantsConnection: Boolean
        get() = userWantsConnection || smartActive || smartProbing
    /** وضع الاتصال المطلوب فعلياً، منفصل عن الوضع المعروض للتصفح. */
    private var desiredMode: VpnMode? = null
    /** المستخدم تصفح وضعاً آخر صراحة أثناء قيام نفق؛ لا نعيده قسراً. */
    private var userBrowsedMode = false
    private var desiredSsh: SshProfile? = null
    private var desiredXray: XrayProfile? = null
    private var desiredOpenVpn: OpenVpnProfile? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var reconnecting = false
    private var reconnectStartedAt = 0L
    private var wasConnected = false
    private var lastNetwork: Network? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    init {
        // علم جلسة ذكية باقٍ من عملية قُتلت: لا جلسة حية في هذا
        // الـ ViewModel الجديد، فلا يقتل إعادة الاتصال للأبد
        runCatching { desiredStore.smartSessionActive = false }
        restoreSelectionFromStores()
        registerNetworkWatcher(app)
        startDropMonitor()
        startFeedbackMonitors(app)
        cleanupNeverSucceededFreeProfiles(app)
        // تسجيل الاستهلاك وحد البيانات في خدمة VPN نفسها حتى يعملا
        // ولو قُتلت الواجهة والنفق قائم
    }

    // ================================================================
    // استعادة الوضع/البروفايل وحماية الاتصال (1.14.1)
    // ===================================================================

    /** النفق النشط فعلياً الآن من مراحل الأوضاع، أو null إن لا نفق. */
    fun activeTunnel(): ActiveTunnel? = when {
        SshTunnelState.phase != SshPhase.IDLE &&
            SshTunnelState.phase != SshPhase.ERROR ->
            ActiveTunnel(VpnMode.SSH_TLS, SshTunnelState.profileId)
        XrayTunnelState.phase != XrayPhase.IDLE &&
            XrayTunnelState.phase != XrayPhase.ERROR ->
            ActiveTunnel(VpnMode.XRAY, XrayTunnelState.profileId)
        OpenVpnTunnelState.phase != OpenVpnPhase.IDLE &&
            OpenVpnTunnelState.phase != OpenVpnPhase.ERROR ->
            ActiveTunnel(VpnMode.OPENVPN, OpenVpnTunnelState.profileId)
        DnsOnlyState.isActive ->
            ActiveTunnel(VpnMode.DNS_ONLY, DNS_ONLY_ID)
        else -> null
    }

    /**
     * معرّف البروفايل المستعاد لوضع معين (نشط > مرغوب > آخر اختيار
     * لنفس الوضع)، لتختاره قائمة ذلك الوضع ابتدائياً بدل أول بروفايل.
     */
    fun restoredProfileIdFor(targetMode: VpnMode): String? {
        val desired = ConnectGuard.guard({ e -> logGuardFailure(targetMode, e) }) {
            desiredStore.load()
        }
        return RestoredModeLogic.profileIdFor(
            mode = targetMode,
            active = activeTunnel(),
            desiredMode = desired?.mode,
            desiredProfileId = desired?.profileId,
            last = lastConnection
        )
    }

    /** ملء كائن البروفايل المطلوب من المخزن المشفر إن أمكن. */
    private fun fillDesiredObject(targetMode: VpnMode, profileId: String?) {
        desiredMode = targetMode
        if (profileId.isNullOrBlank()) return
        val context = getApplication<Application>()
        when (targetMode) {
            VpnMode.SSH_TLS ->
                LastConnectionResolver.sshProfile(context, profileId)
                    ?.let { desiredSsh = it }
            VpnMode.XRAY ->
                LastConnectionResolver.xrayProfile(context, profileId)
                    ?.let { desiredXray = it }
            VpnMode.OPENVPN ->
                LastConnectionResolver.openVpnProfile(context, profileId)
                    ?.let { desiredOpenVpn = it }
            VpnMode.DNS_ONLY -> Unit
        }
    }

    /**
     * استعادة عند الإنشاء: الوضع من النفق النشط فعلياً وإلا الاتصال
     * المطلوب المحفوظ وإلا آخر اختيار، مع بروفايله وكائن المطلوب،
     * واعتبار المستخدم راغباً في الاتصال إن وُجد نفق نشط/مطلوب.
     * أي فشل هنا يُسجَّل ولا يمنع فتح التطبيق.
     */
    private fun restoreSelectionFromStores() {
        ConnectGuard.guard({ e -> logGuardFailure(VpnMode.SSH_TLS, e) }) {
            val active = activeTunnel()
            val desired = desiredStore.load()
            val chosen = RestoredModeLogic.chooseMode(
                activeMode = active?.mode,
                desiredMode = desired?.mode,
                lastMode = lastConnection?.mode
            )
            mode = chosen
            val profileId = RestoredModeLogic.profileIdFor(
                mode = chosen,
                active = active,
                desiredMode = desired?.mode,
                desiredProfileId = desired?.profileId,
                last = lastConnection
            )
            restoredProfileId = profileId
            fillDesiredObject(chosen, profileId)
            if (active != null || desired != null) {
                userWantsConnection = true
                connectionStartedAtMs =
                    desired?.updatedAtMs?.takeIf { it > 0L }
                        ?: System.currentTimeMillis()
            }
        }
    }

    /**
     * مزامنة الواجهة مع نفق نشط فعلياً (تُستدعى من onNewIntent/onStart
     * مثلاً بعد الضغط على إشعار VPN): تصحيح الوضع والبروفايل إن اختلفا
     * عن النفق القائم، دون قطع أي شيء ودون تغيير الاختيار إن لا نفق
     * نشط. تُرجع true إن تغيّر الوضع المعروض.
     */
    fun syncWithActiveTunnel(force: Boolean = false): Boolean {
        val active = activeTunnel() ?: return false
        var changed = false
        ConnectGuard.guard({ e -> logGuardFailure(active.mode, e) }) {
            // تصفح صريح لوضع آخر أثناء الاتصال يبقى كما هو عند
            // العودة للواجهة؛ الإشعار/النية الخارجية فقط (force)
            // يعيد العرض لوضع النفق النشط
            if (force || !userBrowsedMode) {
                changed = mode != active.mode
                mode = active.mode
                if (!active.profileId.isNullOrBlank()) {
                    restoredProfileId = active.profileId
                }
            }
            if (!active.profileId.isNullOrBlank()) {
                fillDesiredObject(active.mode, active.profileId)
            }
            userWantsConnection = true
            if (connectionStartedAtMs == 0L) {
                connectionStartedAtMs = System.currentTimeMillis()
            }
            error = null
        }
        return changed
    }

    /**
     * حالة زر الاتصال في بطاقة بروفايل بعينه، بناءً على الوضع
     * والبروفايل النشطين فعلياً لا المختار في الواجهة فقط.
     */
    fun profileConnectState(
        targetMode: VpnMode,
        profileId: String
    ): ProfileConnectState = when (targetMode) {
        VpnMode.SSH_TLS -> ProfileConnectLogic.state(
            activeProfileId = SshTunnelState.profileId,
            profileId = profileId,
            connected = SshTunnelState.phase == SshPhase.CONNECTED,
            connecting = SshTunnelState.phase != SshPhase.IDLE &&
                SshTunnelState.phase != SshPhase.ERROR &&
                SshTunnelState.phase != SshPhase.CONNECTED
        )
        VpnMode.XRAY -> ProfileConnectLogic.state(
            activeProfileId = XrayTunnelState.profileId,
            profileId = profileId,
            connected = XrayTunnelState.phase == XrayPhase.CONNECTED,
            connecting = XrayTunnelState.phase != XrayPhase.IDLE &&
                XrayTunnelState.phase != XrayPhase.ERROR &&
                XrayTunnelState.phase != XrayPhase.CONNECTED
        )
        VpnMode.OPENVPN -> ProfileConnectLogic.state(
            activeProfileId = OpenVpnTunnelState.profileId,
            profileId = profileId,
            connected = OpenVpnTunnelState.phase == OpenVpnPhase.CONNECTED,
            connecting = OpenVpnTunnelState.phase != OpenVpnPhase.IDLE &&
                OpenVpnTunnelState.phase != OpenVpnPhase.ERROR &&
                OpenVpnTunnelState.phase != OpenVpnPhase.CONNECTED
        )
        VpnMode.DNS_ONLY -> ProfileConnectLogic.state(
            activeProfileId = if (DnsOnlyState.isActive) DNS_ONLY_ID else null,
            profileId = profileId,
            connected = DnsOnlyState.phase == DnsOnlyPhase.CONNECTED,
            connecting = DnsOnlyState.phase == DnsOnlyPhase.STARTING
        )
    }

    /** رسالة خطأ عربية عامة موجودة أصلاً لكل وضع (مترجمة للغات الثماني). */
    private fun genericModeError(targetMode: VpnMode): String =
        when (targetMode) {
            VpnMode.SSH_TLS -> L10n.t("تعذر إنشاء نفق TLS/SSH. راجع السجل أسفل، وتأكد من بيانات البروفايل واتصالك بالإنترنت.")
            VpnMode.XRAY -> L10n.t("تعذر إنشاء نفق VMess/VLESS. راجع السجل، وتأكد من الرابط واتصالك بالإنترنت.")
            VpnMode.OPENVPN -> L10n.t("تعذر إنشاء نفق OpenVPN. راجع السجل، وتأكد من الملف وبيانات الدخول واتصالك بالإنترنت.")
            VpnMode.DNS_ONLY -> L10n.t("تعذر تشغيل وضع DNS فقط. راجع السجل وحاول تاني.")
        }

    private fun modeLogLabel(targetMode: VpnMode): String =
        when (targetMode) {
            VpnMode.SSH_TLS -> "TLS/SSH"
            VpnMode.XRAY -> "Xray"
            VpnMode.OPENVPN -> "OpenVPN"
            VpnMode.DNS_ONLY -> "DNS"
        }

    /** سجل منقّى: الرسالة العامة ونوع الخطأ فقط، دون رسالته أو أسرار. */
    private fun logGuardFailure(targetMode: VpnMode, e: Throwable) {
        ConnectGuard.guard({ }) {
            ConnectionLog.add(
                modeLogLabel(targetMode),
                genericModeError(targetMode) +
                    " (" + e.javaClass.simpleName + ")"
            )
        }
    }

    /**
     * تحويل فشل بدء اتصال لحالة خطأ عربية واضحة في الواجهة وزر
     * البروفايل وسجل منقّى، دون انهيار ودون ابتلاع صامت. جلسة
     * الاتصال الذكي تحتفظ برغبة الاتصال ليبدّل failover للتالي
     * (مرحلة ERROR)، وإعادة الاتصال تحتفظ بها للمحاولة التالية،
     * والفشل اليدوي الأول يمسح المطلوب حتى لا يُستعاد ميتاً.
     */
    private fun reportConnectFailure(
        targetMode: VpnMode,
        e: Throwable,
        profileId: String? = null,
        profileName: String? = null,
        fromReconnect: Boolean = false
    ) {
        val message = genericModeError(targetMode)
        logGuardFailure(targetMode, e)
        error = message
        ConnectGuard.guard({ }) {
            when (targetMode) {
                VpnMode.SSH_TLS -> {
                    if (profileId != null &&
                        SshTunnelState.profileId != profileId
                    ) {
                        SshTunnelState.begin(
                            profileId, profileName ?: L10n.t("بروفايل")
                        )
                    }
                    SshTunnelState.fail(message)
                }
                VpnMode.XRAY -> {
                    if (profileId != null &&
                        XrayTunnelState.profileId != profileId
                    ) {
                        XrayTunnelState.begin(
                            profileId, profileName ?: L10n.t("بروفايل")
                        )
                    }
                    XrayTunnelState.fail(message)
                }
                VpnMode.OPENVPN -> {
                    if (profileId != null &&
                        OpenVpnTunnelState.profileId != profileId
                    ) {
                        OpenVpnTunnelState.begin(
                            profileId, profileName ?: L10n.t("بروفايل")
                        )
                    }
                    OpenVpnTunnelState.fail(message)
                }
                VpnMode.DNS_ONLY -> DnsOnlyState.fail(message)
            }
        }
        when {
            smartActive -> userWantsConnection = true
            fromReconnect -> {
                userWantsConnection = true
                // أوضاع الخدمة تحتاج جدولة صريحة هنا لأن خدمتها لم تبدأ
                reconnecting = false
                scheduleReconnect(
                    immediate = false,
                    reason = L10n.t("فشلت المحاولة")
                )
            }
            else -> {
                userWantsConnection = false
                ConnectGuard.guard({ }) { desiredStore.clear() }
            }
        }
    }

    /** فشل فصل: رسالة واضحة وسجل، دون ادعاء أن نفقاً قائماً سقط. */
    private fun reportDisconnectFailure(targetMode: VpnMode, e: Throwable) {
        val message = genericModeError(targetMode)
        logGuardFailure(targetMode, e)
        error = message
        reconnectStatus = message
        userWantsConnection = false
        ConnectGuard.guard({ }) { desiredStore.clear() }
    }

    /**
     * بدء خدمة Hero مع تحويل false/أي Throwable لحالة خطأ واضحة.
     * الخدمة نفسها آمنة وتُرجع Boolean، وهنا يظهر الفشل للمستخدم.
     */
    private fun startServiceOrReport(
        targetMode: VpnMode,
        profileId: String?,
        profileName: String?,
        fromReconnect: Boolean = false,
        start: () -> Boolean
    ): Boolean {
        val started = ConnectGuard.guard({ e ->
            reportConnectFailure(
                targetMode, e, profileId, profileName, fromReconnect
            )
        }) { start() }
        if (started == false) {
            reportConnectFailure(
                targetMode,
                IllegalStateException("service start failed"),
                profileId, profileName, fromReconnect
            )
        }
        return started == true
    }

    private fun desiredProfileId(): String? = when (desiredMode ?: mode) {
        VpnMode.SSH_TLS -> desiredSsh?.id
        VpnMode.XRAY -> desiredXray?.id
        VpnMode.OPENVPN -> desiredOpenVpn?.id
        VpnMode.DNS_ONLY -> DNS_ONLY_ID
    }

    private fun desiredProfileName(): String? = when (desiredMode ?: mode) {
        VpnMode.SSH_TLS -> desiredSsh?.name
        VpnMode.XRAY -> desiredXray?.name
        VpnMode.OPENVPN -> desiredOpenVpn?.name
        VpnMode.DNS_ONLY -> null
    }

    fun updateBatterySaver(enabled: Boolean) {
        batterySaver = enabled
        settings.batterySaver = enabled
    }

    fun updateLanguage(code: String) {
        language = code
        settings.language = code
    }

    /**
     * تسجيل استهلاك البيانات دورياً: دلتا عدادات النفق الحالي
     * تُنسب للبروفايل/الوضع المتصل وتُحفظ محلياً فقط.
     */
    private fun startUsageRecorder() {
        val store = UsageStatsStore(getApplication())
        var lastKey: String? = null
        var lastRx = 0L
        var lastTx = 0L
        viewModelScope.launch {
            while (isActive) {
                delay(15_000L)
                ConnectGuard.guardSuspend({ e -> logGuardFailure(mode, e) }) {
                val target = currentUsageTarget()
                if (target == null) {
                    lastKey = null
                    return@guardSuspend
                }
                val (key, usageMode, profileId) = target
                val rx = displayTotalRx
                val tx = displayTotalTx
                if (key != lastKey) {
                    lastKey = key; lastRx = rx; lastTx = tx
                    return@guardSuspend
                }
                val downDelta = (rx - lastRx).coerceAtLeast(0L)
                val upDelta = (tx - lastTx).coerceAtLeast(0L)
                lastRx = rx; lastTx = tx
                if (downDelta > 0L || upDelta > 0L) {
                    withContext(Dispatchers.IO) {
                        store.record(profileId, usageMode, downDelta, upDelta)
                    }
                }
                evaluateDataCap()
                }
            }
        }
    }

    /**
     * حد الاستهلاك الشهري: إشعار عند 80%/100%، وقطع اختياري عند
     * بلوغ الحد إن فعّله المستخدم. العدّ من إحصاءات التطبيق فقط.
     */
    private suspend fun evaluateDataCap() {
        val status = withContext(Dispatchers.IO) {
            ExperienceAlerts.checkAndNotify(getApplication(), includeExpiry = false)
        }
        if (status.reached100 && status.config.disconnectAtLimit &&
            userWantsConnection
        ) {
            reconnectStatus = L10n.t("بلغت حدك الشهري داخل Hero VPN — تم قطع الاتصال")
            disconnect()
        }
    }

    private fun currentUsageTarget(): Triple<String, UsageMode, String>? {
        val active = activeTunnel() ?: return null
        val profileId = active.profileId?.takeIf { it.isNotBlank() }
            ?: return null
        return when (active.mode) {
            VpnMode.SSH_TLS ->
                if (SshTunnelState.phase == SshPhase.CONNECTED)
                    Triple("ssh:$profileId", UsageMode.SSH_TLS, profileId)
                else null
            VpnMode.XRAY ->
                if (XrayTunnelState.phase == XrayPhase.CONNECTED)
                    Triple("xray:$profileId", UsageMode.XRAY, profileId)
                else null
            VpnMode.OPENVPN ->
                if (OpenVpnTunnelState.phase == OpenVpnPhase.CONNECTED)
                    Triple("ovpn:$profileId", UsageMode.OPENVPN, profileId)
                else null
            VpnMode.DNS_ONLY -> null
        }
    }

    fun updateConnectionSounds(enabled: Boolean) {
        updateFeedback(feedback.copy(connectionSounds = enabled))
    }

    /** حفظ إعدادات الأصوات والاهتزاز وتطبيقها فوراً. */
    fun updateFeedback(value: FeedbackSettings) {
        feedback = value
        connectionSounds = value.connectionSounds
        settings.feedback = value
    }

    /**
     * مراقبات التفاعل الملموس: لقطات حالة مؤكدة فقط (لا الوضع
     * المعروض)، ومنطق الانتقالات يمنع التكرار وأحداث المحاولات
     * الداخلية. DNS فقط ضمنها باتساق: تشغيله/إيقافه انتقال حقيقي
     * كغيره. الإعدادات تُقرأ لحظة الحدث في [Feedback.emit]،
     * والانتقال يُستهلك حتى لو كان الصوت أو الاهتزاز موقوفاً،
     * فلا حدث متأخر عند إعادة التفعيل أثناء الحالة نفسها.
     */
    private fun startFeedbackMonitors(app: Application) {
        val connectionTracker = ConnectionSoundTracker()
        viewModelScope.launch {
            snapshotFlow {
                ConnectionSoundSnapshot(
                    connected = connectedConfirmed,
                    wantsConnection = wantsConnection,
                    sessionKey = connectedSessionKey(),
                    enabled = true
                )
            }.collect { snapshot ->
                if (snapshot.connected) {
                    persistEphemeralFreeProfile(app, snapshot.sessionKey)
                }
                val sound = connectionTracker.onSnapshot(snapshot)
                    ?: return@collect
                Feedback.emit(
                    app,
                    if (sound == ConnectionSound.CONNECTED) {
                        FeedbackEvent.CONNECTED
                    } else {
                        FeedbackEvent.DISCONNECTED
                    }
                )
            }
        }
        // مشاركة الكمبيوتر: تشغيل/إيقاف نهائي فقط؛ التعليق
        // المؤقت وعودته وتغيّر عنوان LAN صامتة (انظر المتعقّب)
        val shareTracker = ShareFeedbackTracker()
        viewModelScope.launch {
            snapshotFlow {
                ShareProxyState.running to ShareProxyState.suspended
            }.collect { (running, suspended) ->
                shareTracker.onSnapshot(running, suspended)?.let { event ->
                    Feedback.emit(app, event)
                }
            }
        }
        // فشل نهائي: خطأ معروض ورغبة الاتصال انتهت، مرة واحدة
        val failureTracker = FailureFeedbackTracker()
        viewModelScope.launch {
            snapshotFlow {
                Triple(
                    SshTunnelState.phase == SshPhase.ERROR ||
                        XrayTunnelState.phase == XrayPhase.ERROR ||
                        OpenVpnTunnelState.phase == OpenVpnPhase.ERROR ||
                        DnsOnlyState.phase == DnsOnlyPhase.ERROR,
                    wantsConnection,
                    connectedConfirmed
                )
            }.collect { (anyError, wants, connected) ->
                failureTracker.onSnapshot(anyError, wants, connected)
                    ?.let { event -> Feedback.emit(app, event) }
            }
        }
    }

    /**
     * حفظ بروفايل حر مؤقت نجح اتصاله فعلاً، مرة واحدة وبلا
     * تكرار: إن وُجد نفس config/link محفوظاً بمعرّف آخر نوجّه
     * آخر اتصال/الرغبة إليه بدل نسخة ثانية. الفاشل لا يصل
     * هنا أبداً فيبقى خارج «بروفايلاتي» كما طلب أحمد.
     */
    private fun persistEphemeralFreeProfile(
        app: Application,
        sessionKey: String?
    ) {
        val key = sessionKey ?: return
        val id = key.substringAfter(':', "")
        if (id.isBlank()) return
        when {
            key.startsWith("ovpn:") -> {
                val profile = EphemeralProfiles.takeOpenVpnForPersist(id)
                    ?: return
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching {
                        val store = OpenVpnProfileStore(app)
                        val existing = store.loadAll().firstOrNull {
                            it.config == profile.config
                        }
                        if (existing == null) {
                            store.upsert(profile)
                        } else if (existing.id != profile.id) {
                            rememberSelection(VpnMode.OPENVPN, existing.id)
                            desiredStore.save(
                                DesiredMode.OPENVPN, existing.id
                            )
                        }
                        withContext(Dispatchers.Main) {
                            profilesSavedVersion++
                        }
                    }
                }
            }
            key.startsWith("xray:") -> {
                val profile = EphemeralProfiles.takeXrayForPersist(id)
                    ?: return
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching {
                        val store = XrayProfileStore(app)
                        val existing = store.loadAll().firstOrNull {
                            it.link == profile.link
                        }
                        if (existing == null) {
                            store.upsert(profile)
                        } else if (existing.id != profile.id) {
                            rememberSelection(VpnMode.XRAY, existing.id)
                            desiredStore.save(DesiredMode.XRAY, existing.id)
                        }
                        withContext(Dispatchers.Main) {
                            profilesSavedVersion++
                        }
                    }
                }
            }
        }
    }

    /**
     * تنظيف مرة واحدة عند الترقية: بروفايلات حرة تراكمت من
     * محاولات سلسلة قديمة ولم تنجح قط (لا استهلاك مسجلاً)
     * تُحذف، مع حماية المفضلة والمجدولة وآخر اتصال والمتصلة
     * حالياً. الخاصة لا تُمس. علم في prefs حتى لا يتكرر.
     */
    private fun cleanupNeverSucceededFreeProfiles(app: Application) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val prefs = app.getSharedPreferences(
                    "hero_free_cleanup", Context.MODE_PRIVATE
                )
                if (prefs.getBoolean("never_succeeded_v1", false)) {
                    return@runCatching
                }
                val usedIds = UsageStatsStore(app).entries()
                    .map { it.profileId }.toSet()
                val meta = ProfileMetaStore(app)
                val scheduledIds = runCatching {
                    ScheduleStore(app).loadAll().map { it.profileId }
                }.getOrDefault(emptyList()).toSet()
                val lastId = lastConnectionStore.load()?.profileId
                var removed = 0
                val ovpnStore = OpenVpnProfileStore(app)
                val ovpnProtected = scheduledIds + listOfNotNull(
                    lastId, OpenVpnTunnelState.profileId
                ) + ovpnStore.loadAll().filter {
                    meta.isFavorite(ProfileMetaStore.key("OPENVPN", it.id))
                }.map { it.id }
                FreeProfileCleanup.neverSucceededIds(
                    ovpnStore.loadAll().filter { it.freeSource }
                        .map { it.id },
                    usedIds, ovpnProtected
                ).forEach { id ->
                    ovpnStore.delete(id)
                    meta.clearProfile(ProfileMetaStore.key("OPENVPN", id))
                    removed++
                }
                val xrayStore = XrayProfileStore(app)
                val xrayProtected = scheduledIds + listOfNotNull(
                    lastId, XrayTunnelState.profileId
                ) + xrayStore.loadAll().filter {
                    meta.isFavorite(ProfileMetaStore.key("XRAY", it.id))
                }.map { it.id }
                FreeProfileCleanup.neverSucceededIds(
                    xrayStore.loadAll().filter { it.freeSource }
                        .map { it.id },
                    usedIds, xrayProtected
                ).forEach { id ->
                    xrayStore.delete(id)
                    meta.clearProfile(ProfileMetaStore.key("XRAY", id))
                    removed++
                }
                prefs.edit().putBoolean("never_succeeded_v1", true).apply()
                if (removed > 0) {
                    ConnectionLog.add(
                        "OpenVPN",
                        L10n.t("نظّفنا بروفايلات خوادم مجانية قديمة لم تنجح قط من «بروفايلاتي»") +
                            " (" + removed + ")."
                    )
                    withContext(Dispatchers.Main) { profilesSavedVersion++ }
                }
            }
        }
    }

    /** هوية الجلسة المتصلة فعلياً لأي وضع، أو null. */
    private fun connectedSessionKey(): String? = when {
        SshTunnelState.phase == SshPhase.CONNECTED ->
            "ssh:" + SshTunnelState.profileId
        XrayTunnelState.phase == XrayPhase.CONNECTED ->
            "xray:" + XrayTunnelState.profileId
        OpenVpnTunnelState.phase == OpenVpnPhase.CONNECTED ->
            "ovpn:" + OpenVpnTunnelState.profileId
        DnsOnlyState.phase == DnsOnlyPhase.CONNECTED ->
            "dns:" + DNS_ONLY_ID
        else -> null
    }

    fun updateAutoReconnect(enabled: Boolean) {
        autoReconnect = enabled
        settings.autoReconnect = enabled
        if (!enabled) {
            cancelReconnect()
            desiredStore.status = null
        }
    }

    /**
     * تشغيل/إيقاف الاتصال الذكي (يُحفظ في SharedPreferences خاصة).
     * الإيقاف يلغي أي جلسة جارية أو failover مسلّح فوراً دون فصل
     * نفق قائم؛ والفصل اليدوي يلغي الجلسة أيضاً (انظر [disconnect]).
     */
    fun updateSmartEnabled(enabled: Boolean) {
        smartEnabled = enabled
        smartPrefs.enabled = enabled
        if (!enabled && !smartFreeChain) {
            cancelSmartSession(status = L10n.t("تم إيقاف الاتصال الذكي."))
        }
    }

    /**
     * بدء الاتصال الذكي: إيقاف أي نفق قائم أولاً حتى يكون القياس
     * على الشبكة الحقيقية لا داخل النفق، ثم اختبار بروفايلات
     * المستخدم عبر الأوضاع الثلاثة بقياس TCP خفيف (مهلة قصيرة
     * وتوازٍ محدود)، وعرض النتائج، والاتصال بالأفضل. عند فشل
     * الاتصال أو سقوط النفق يبدّل مراقب السقوط للمرشح التالي
     * بحد [SmartConnect.MAX_ATTEMPTS] محاولات. لا تُسجَّل أي
     * أسرار: الحالة والنتائج تحمل أسماء البروفايلات والأزمنة فقط.
     */
    fun startSmartConnect() {
        if (!smartEnabled || smartProbing) return
        smartFreeChain = false
        smartTimeoutMs = SmartConnect.CONNECT_TIMEOUT_MS
        markConnectionStarted()
        cancelReconnect()
        smartJob?.cancel()
        smartActive = true
        desiredStore.smartSessionActive = true
        smartProbing = true
        smartConnectedOnce = false
        smartSession = null
        smartCurrentKey = null
        smartResults = emptyList()
        userWantsConnection = true
        smartStatus = L10n.t("الاتصال الذكي: جاري اختبار بروفايلاتك…")
        smartJob = viewModelScope.launch {
            try {
                val wasActive = connectedConfirmed || heroServiceActive
                if (heroServiceActive) HeroVpnService.stop(getApplication())
                if (wasActive) delay(700L)
                val candidates = withContext(Dispatchers.IO) { gatherSmartCandidates() }
                if (candidates.isEmpty()) {
                    smartProbing = false
                    smartActive = false
                    desiredStore.smartSessionActive = false
                    userWantsConnection = false
                    smartStatus = L10n.t("الاتصال الذكي: لا توجد بروفايلات للاختبار بعد. ") +
                        L10n.t("أضف بروفايل TLS/SSH أو VMess/VLESS أو OpenVPN أولاً.")
                    return@launch
                }
                smartStatus = L10n.t("الاتصال الذكي: اختبار ${candidates.size} بروفايل…")
                val results = probeSmartCandidates(candidates)
                smartResults = SmartConnect.rank(results)
                val plan = SmartConnect.failoverPlan(smartResults)
                smartProbing = false
                if (plan.isEmpty()) {
                    smartActive = false
                    desiredStore.smartSessionActive = false
                    userWantsConnection = false
                    smartStatus = L10n.t("الاتصال الذكي: تعذر اختبار أي بروفايل. ") +
                        L10n.t("تحقق من اتصالك بالإنترنت وحاول تاني.")
                    return@launch
                }
                val session = SmartFailoverSession(plan)
                smartSession = session
                val first = session.start() ?: run {
                    smartActive = false
                    desiredStore.smartSessionActive = false
                    userWantsConnection = false
                    return@launch
                }
                connectSmartCandidate(first)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logGuardFailure(mode, e)
                smartProbing = false
                smartActive = false
                desiredStore.smartSessionActive = false
                userWantsConnection = false
                smartStatus = L10n.t("الاتصال الذكي: تعذر بدء الاختبار. حاول تاني.")
            }
        }
    }

    /**
     * سلسلة خوادم OpenVPN مجانية: اتصال بالخادم المختار، وعند
     * تعليقه/فشله انتقال تلقائي للبدائل الأفضل ردّاً بحد
     * المحاولات الممررة (انظر VpnGateParser.chainCandidates).
     * تعيد استخدام آلية failover الاتصال الذكي القائمة بدل
     * آلية موازية، بمهلة أقصر لأن مهلة تعليق المحرك للمجاني
     * 15/45 ثانية. الفصل اليدوي يلغي السلسلة فوراً كالمعتاد.
     * البروفايلات محفوظة مسبقاً في المخزن من الواجهة.
     */
    fun startFreeOpenVpnChain(profiles: List<OpenVpnProfile>) {
        val candidates = profiles.distinctBy { it.id }.map { profile ->
            val info = runCatching { profile.parsed() }.getOrNull()
            SmartCandidate(
                id = profile.id,
                name = profile.name,
                kind = SmartKind.OPENVPN,
                host = info?.remoteHost ?: "",
                port = info?.remotePort ?: 0,
                probeable = info?.protocol == "tcp"
            )
        }
        if (candidates.isEmpty()) return
        // مرشحو السلسلة مؤقتون في الذاكرة؛ الناجح وحده يُحفظ
        profiles.forEach { EphemeralProfiles.registerOpenVpn(it) }
        markConnectionStarted()
        cancelReconnect()
        smartJob?.cancel()
        smartFreeChain = true
        // مهلة المحرك للمجاني (رد ثم علّق) + سماح انتقال؛
        // ثابت واحد من المحرك حتى لا تقطع السلسلة مصافحة
        // بطيئة شرعية قبل مهلة المحرك نفسها
        smartTimeoutMs = OpenVpnDiagnostics.FREE_CONNECT_CAP_MS + 10_000L
        smartActive = true
        desiredStore.smartSessionActive = true
        smartProbing = false
        smartConnectedOnce = false
        smartResults = emptyList()
        userWantsConnection = true
        val session = SmartFailoverSession(candidates)
        smartSession = session
        val first = session.start() ?: return
        ConnectionLog.add(
            "OpenVPN",
            L10n.t("خوادم مجانية: بدء سلسلة انتقال تلقائي بحد ${candidates.size} محاولات عند التعليق أو الفشل.") +
                " " + candidates.joinToString(" ← ") { it.name }
        )
        connectSmartCandidate(first)
    }

    /** مرشحو الاتصال الذكي من بروفايلات المستخدم فقط (لا سيرفرات تجريبية). */
    private fun gatherSmartCandidates(): List<SmartCandidate> {
        val context = getApplication<Application>()
        val candidates = mutableListOf<SmartCandidate>()
        runCatching { SshProfileStore(context).loadAll() }
            .getOrDefault(emptyList())
            .forEach { profile ->
                candidates += SmartCandidate(
                    id = profile.id,
                    name = profile.name,
                    kind = SmartKind.SSH_TLS,
                    host = profile.host,
                    port = if (profile.tlsEnabled) profile.tlsPort else profile.sshPort
                )
            }
        runCatching { XrayProfileStore(context).loadAll() }
            .getOrDefault(emptyList())
            .forEach { profile ->
                val link = runCatching { profile.parsed() }.getOrNull()
                candidates += SmartCandidate(
                    id = profile.id,
                    name = profile.name,
                    kind = SmartKind.XRAY,
                    host = link?.host ?: "",
                    port = link?.port ?: 0,
                    // Hysteria2 وTUIC يعملان بـ UDP/QUIC فلا يُقاسان بصدق باتصال TCP
                    probeable = link?.protocol != XrayProtocol.HYSTERIA2 &&
                        link?.protocol != XrayProtocol.TUIC
                )
            }
        runCatching { OpenVpnProfileStore(context).loadAll() }
            .getOrDefault(emptyList())
            .forEach { profile ->
                val info = runCatching { profile.parsed() }.getOrNull()
                candidates += SmartCandidate(
                    id = profile.id,
                    name = profile.name,
                    kind = SmartKind.OPENVPN,
                    host = info?.remoteHost ?: "",
                    port = info?.remotePort ?: 0,
                    // OpenVPN بـ UDP لا يُقاس بـ TCP؛ بـ TCP يُقاس
                    probeable = info?.protocol == "tcp"
                )
            }
        return SmartConnect.prepareCandidates(candidates)
    }

    /**
     * قياس TCP لكل مرشح قابل للقياس بتوازٍ محدود ومهلة قصيرة،
     * مع تحديث النتائج الظاهرة أولاً بأول مرتبة من الأفضل.
     */
    private suspend fun probeSmartCandidates(
        candidates: List<SmartCandidate>
    ): List<SmartProbeResult> = coroutineScope {
        val semaphore = Semaphore(SmartConnect.MAX_PARALLEL_PROBES)
        val collected = mutableListOf<SmartProbeResult>()
        candidates.map { candidate ->
            async(Dispatchers.IO) {
                val latencyMs = if (!candidate.probeable) {
                    null
                } else {
                    semaphore.withPermit {
                        SmartProbe.tcpLatencyBlocking(candidate.host, candidate.port)
                    }
                }
                val result = SmartProbeResult(candidate, latencyMs)
                if (latencyMs != null) {
                    ProfileMetaStore(getApplication()).setLatencyMs(
                        ProfileMetaStore.key(candidate.kind.name, candidate.id),
                        latencyMs
                    )
                }
                synchronized(collected) {
                    collected += result
                    smartResults = SmartConnect.rank(collected.toList())
                }
                result
            }
        }.awaitAll()
    }

    /** الاتصال بمرشح من خطة الاتصال الذكي عبر دوال الاتصال القائمة. */
    private fun connectSmartCandidate(candidate: SmartCandidate, prefix: String? = null) {
        val session = smartSession ?: return
        smartConnectedOnce = false
        smartAttemptStartedAt = System.currentTimeMillis()
        smartGraceUntil = smartAttemptStartedAt + SmartConnect.ERROR_GRACE_MS
        smartCurrentKey = candidate.key
        cancelReconnect()
        userWantsConnection = true
        wasConnected = false
        smartStatus = (prefix?.let { "$it — " } ?: smartLabel()) +
            L10n.t("الاتصال بـ «${candidate.name}» (${candidate.kind.label}) ") +
            L10n.t("— محاولة ${session.attemptsUsed} من ${session.size}…")
        val key = candidate.key
        viewModelScope.launch {
            ConnectGuard.guardSuspend({ e ->
                logGuardFailure(mode, e)
                if (smartActive && smartCurrentKey == key) {
                    smartFailover(
                        L10n.t("فشل الاتصال بـ «${candidate.name}»")
                    )
                }
            }) {
            // إيقاف خدمة Hero قبل مرشح جديد حتى لا يتداخلا
            if (!smartActive || smartCurrentKey != key) return@guardSuspend
            if (heroServiceActive) {
                HeroVpnService.stop(getApplication())
                delay(700L)
                if (!smartActive || smartCurrentKey != key) return@guardSuspend
            }
            if (handleExternalStopIfNeeded()) return@guardSuspend
            smartAttemptStartedAt = System.currentTimeMillis()
            smartGraceUntil = smartAttemptStartedAt + SmartConnect.ERROR_GRACE_MS
            val context = getApplication<Application>()
            inSmartConnect = true
            try {
                when (candidate.kind) {
                    SmartKind.SSH_TLS -> LastConnectionResolver
                        .sshProfile(context, candidate.id)
                        ?.let { connectSsh(it) }
                        ?: smartFailover(L10n.t("لم يعد بروفايل «${candidate.name}» موجوداً"))
                    SmartKind.XRAY -> LastConnectionResolver
                        .xrayProfile(context, candidate.id)
                        ?.let { connectXray(it) }
                        ?: smartFailover(L10n.t("لم يعد بروفايل «${candidate.name}» موجوداً"))
                    SmartKind.OPENVPN -> (EphemeralProfiles
                        .openVpnById(candidate.id)
                        ?: LastConnectionResolver
                            .openVpnProfile(context, candidate.id))
                        ?.let { connectOpenVpn(it) }
                        ?: smartFailover(L10n.t("لم يعد بروفايل «${candidate.name}» موجوداً"))
                }
            } finally {
                inSmartConnect = false
            }
            }
        }
    }

    /**
     * التبديل للمرشح التالي في خطة الاتصال الذكي، أو إنهاء الجلسة
     * عند استهلاك كل المحاولات مع تنظيف أي نفق نصف قائم.
     */
    private fun smartFailover(reason: String) {
        if (!smartActive || smartProbing) return
        if (handleExternalStopIfNeeded()) return
        val session = smartSession ?: return
        cancelReconnect()
        val failedName = session.current?.name
        val next = session.advance()
        if (next == null) {
            if (smartFreeChain) {
                EphemeralProfiles.forgetOpenVpn(
                    session.candidateIds()
                )
            }
            smartActive = false
            desiredStore.smartSessionActive = false
            smartSession = null
            smartCurrentKey = null
            smartConnectedOnce = false
            userWantsConnection = false
            wasConnected = false
            smartStatus = smartLabel() + L10n.t("فشلت كل المحاولات (${session.size})") +
                (failedName?.let { L10n.t(" — آخرها «$it»") } ?: "") +
                L10n.t(". تحقق من الشبكة والبروفايلات ثم اتصل يدوياً.")
            if (heroServiceActive) HeroVpnService.stop(getApplication())
            return
        }
        ConnectionLog.add(
            if (smartFreeChain) "OpenVPN" else "استقرار",
            smartLabel() + L10n.t("$reason — الانتقال تلقائياً للخادم التالي «${next.name}» (محاولة ${session.attemptsUsed} من ${session.size}).")
        )
        connectSmartCandidate(next, prefix = smartLabel() + reason)
    }

    /**
     * إلغاء جلسة الاتصال الذكي فوراً (اختبار جارٍ أو failover مسلّح)
     * دون فصل نفق قائم بذاته؛ الفصل نفسه مسؤولية المستدعي.
     */
    private fun cancelSmartSession(status: String? = null) {
        smartFreeChain = false
        smartTimeoutMs = SmartConnect.CONNECT_TIMEOUT_MS
        desiredStore.smartSessionActive = false
        smartJob?.cancel()
        smartJob = null
        smartProbing = false
        smartActive = false
        smartSession = null
        smartCurrentKey = null
        smartConnectedOnce = false
        smartStatus = status
    }

    /**
     * نبضة مراقبة جلسة الاتصال الذكي (تُستدعى كل ثانية من مراقب
     * السقوط القائم بدل إعادة الاتصال التلقائية، حتى لا تتنافس
     * آليتان على نفس النفق): تأكيد الاتصال، أو كشف الفشل/السقوط
     * والتبديل للتالي. حالة ERROR لا تُعتمد إلا بعد فترة سماح
     * قصيرة لأنها قد تكون بقايا المحاولة السابقة.
     */
    private fun smartMonitorTick() {
        val session = smartSession ?: return
        val current = session.current ?: return
        if (connectedConfirmed) {
            if (!smartConnectedOnce) {
                smartConnectedOnce = true
                wasConnected = true
                reconnecting = false
                reconnectAttempt = 0
                reconnectStatus = null
                smartStatus = smartLabel() + L10n.t("متصل بـ «${current.name}» ") +
                    L10n.t("(${current.kind.label}) — التبديل التلقائي جاهز عند سقوط النفق.")
            }
            return
        }
        val now = System.currentTimeMillis()
        if (now < smartGraceUntil) return
        val failed = when (current.kind) {
            SmartKind.SSH_TLS -> SshTunnelState.phase == SshPhase.ERROR ||
                (smartConnectedOnce && SshTunnelState.phase == SshPhase.IDLE)
            SmartKind.XRAY -> XrayTunnelState.phase == XrayPhase.ERROR ||
                (smartConnectedOnce && XrayTunnelState.phase == XrayPhase.IDLE)
            SmartKind.OPENVPN -> OpenVpnTunnelState.phase == OpenVpnPhase.ERROR ||
                (smartConnectedOnce && OpenVpnTunnelState.phase == OpenVpnPhase.IDLE) ||
                // شبكة أمان: خدمة توقفت ومسحت ERROR إلى IDLE قبل
                // النبضة؛ بعد فترة السماح IDLE في سلسلة حرة فشل
                // محاولة، والفصل اليدوي يلغي الجلسة قبل ذلك
                (smartFreeChain && OpenVpnTunnelState.phase == OpenVpnPhase.IDLE)
        }
        when {
            failed -> smartFailover(
                if (smartConnectedOnce) {
                    L10n.t("سقط نفق «${current.name}»")
                } else {
                    L10n.t("فشل الاتصال بـ «${current.name}»")
                }
            )
            !smartConnectedOnce &&
                now - smartAttemptStartedAt > smartTimeoutMs ->
                smartFailover(L10n.t("انتهت مهلة الاتصال بـ «${current.name}»"))
        }
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode = mode
        settings.themeMode = mode
    }

    fun updateAutoConnectOnLaunch(enabled: Boolean) {
        autoConnectOnLaunch = enabled
        settings.autoConnectOnLaunch = enabled
    }

    fun updateAutoConnectOnBoot(enabled: Boolean) {
        autoConnectOnBoot = enabled
        settings.autoConnectOnBoot = enabled
    }

    /**
     * تغيير مزود DNS: يُحفظ فوراً، وإن تغيّرت الخوادم الفعّالة أثناء
     * اتصال قائم يُعاد الاتصال بالوضع الحالي لتطبيقها. يُرجع true
     * إن حدثت إعادة اتصال.
     */
    fun updateDnsProvider(provider: DnsProvider): Boolean {
        val before = currentEffectiveDns()
        dnsProvider = provider
        settings.dnsProvider = provider
        return if (currentEffectiveDns() != before) {
            reconnectForSettingsChange(L10n.t("تطبيق إعدادات DNS"))
        } else {
            false
        }
    }

    /** حفظ DNS المخصص؛ إعادة اتصال إن كان المزود CUSTOM وتغيّرت القيم الفعّالة. */
    fun updateCustomDns(primary: String, secondary: String): Boolean {
        val before = currentEffectiveDns()
        customDnsPrimary = primary.trim()
        customDnsSecondary = secondary.trim()
        settings.customDnsPrimary = customDnsPrimary
        settings.customDnsSecondary = customDnsSecondary
        return if (currentEffectiveDns() != before) {
            reconnectForSettingsChange(L10n.t("تطبيق إعدادات DNS"))
        } else {
            false
        }
    }

    /** تغيير وضع MTU؛ إعادة اتصال إن تغيّرت القيمة الفعّالة أثناء اتصال قائم. */
    fun updateMtuMode(mode: MtuMode): Boolean {
        val before = effectiveMtu(mtuMode, customMtu)
        mtuMode = mode
        settings.mtuMode = mode
        return if (effectiveMtu(mtuMode, customMtu) != before) {
            reconnectForSettingsChange(L10n.t("تطبيق إعدادات MTU"))
        } else {
            false
        }
    }

    /** حفظ MTU المخصص؛ إعادة اتصال إن كان الوضع CUSTOM وتغيّرت القيمة الفعّالة. */
    fun updateCustomMtu(mtu: Int): Boolean {
        val before = effectiveMtu(mtuMode, customMtu)
        customMtu = mtu
        settings.customMtu = mtu
        return if (effectiveMtu(mtuMode, customMtu) != before) {
            reconnectForSettingsChange(L10n.t("تطبيق إعدادات MTU"))
        } else {
            false
        }
    }

    private fun currentEffectiveDns(): List<String> =
        effectiveDnsServers(dnsProvider, customDnsPrimary, customDnsSecondary)

    /**
     * إعادة اتصال فورية بالوضع الحالي إن كان المستخدم يريد الاتصال
     * وهناك نفق قائم أو في طريقه (نفس شرط Split Tunneling).
     */
    private fun reconnectForSettingsChange(reason: String): Boolean =
        if (userWantsConnection && (connectedConfirmed || heroServiceActive)) {
            reconnectAttempt = 0
            scheduleReconnect(immediate = true, reason = reason)
            true
        } else {
            false
        }

    /**
     * حفظ اختيار Split Tunneling. إن كان هناك اتصال قائم يُعاد الاتصال
     * تلقائياً لتطبيق الاختيار فوراً. يُرجع true إن حدثت إعادة اتصال.
     */
    fun updateSplitTunnel(config: SplitTunnelConfig): Boolean {
        val clean = config.sanitized(getApplication<Application>().packageName)
        splitTunnel = clean
        settings.splitTunnel = clean
        return reconnectForSettingsChange(L10n.t("تطبيق إعدادات Split Tunneling"))
    }

    /**
     * حفظ آخر وضع/بروفايل مختار (تستدعيها الواجهة عند الاختيار،
     * ويُحفظ تلقائياً أيضاً عند كل اتصال) للاتصال التلقائي لاحقاً.
     */
    fun rememberSelection(mode: VpnMode, profileId: String) {
        if (profileId.isBlank()) return
        ConnectGuard.guard({ e -> logGuardFailure(mode, e) }) {
            lastConnectionStore.save(mode, profileId)
            lastConnection = LastConnection(mode, profileId)
            restoredProfileId = profileId
        }
    }

    private var autoConnectAttempted = false

    /**
     * اتصال تلقائي عند فتح التطبيق: تستدعيها الواجهة مرة عند البدء.
     * تتصل بآخر وضع/بروفايل إن فعّلها المستخدم وكان إذن VPN قائماً
     * ولا يوجد اتصال جارٍ؛ وإلا لا تفعل شيئاً بصمت آمن.
     * تُرجع true إن بدأت اتصالاً.
     */
    fun autoConnectOnLaunchIfEnabled(): Boolean {
        if (autoConnectAttempted) return false
        autoConnectAttempted = true
        if (!autoConnectOnLaunch) return false
        if (userWantsConnection || connectedConfirmed || heroServiceActive) {
            return false
        }
        // إذن VPN غير قائم: لا نطلب إذناً تلقائياً عند الفتح
        if (permissionIntent() != null) return false
        val last = lastConnection ?: return false
        val context = getApplication<Application>()
        suppressManualMark = true
        try {
            return when (last.mode) {
                VpnMode.SSH_TLS -> LastConnectionResolver
                    .sshProfile(context, last.profileId)
                    ?.also { connectSsh(it) } != null
                VpnMode.XRAY -> LastConnectionResolver
                    .xrayProfile(context, last.profileId)
                    ?.also { connectXray(it) } != null
                VpnMode.OPENVPN -> LastConnectionResolver
                    .openVpnProfile(context, last.profileId)
                    ?.also { connectOpenVpn(it) } != null
                VpnMode.DNS_ONLY -> {
                    connectDnsOnly()
                    true
                }
            }
        } finally {
            suppressManualMark = false
        }
    }


    private var restoreAttempted = false

    /**
     * استعادة اتصال كان ناجحاً ثم قُتلت العملية: خدمة Hero تستعيد
     * أوضاعها بنفسها عند إعادة تشغيلها اللاصقة، وهنا نغطي أي وضع
     * لم تعد خدمته بعد. لا استعادة بعد فصل يدوي/خارجي
     * أو مع تعطيل إعادة الاتصال أو دون إذن VPN قائم.
     */
    fun restoreDesiredIfNeeded(): Boolean {
        if (restoreAttempted) return false
        restoreAttempted = true
        // userWantsConnection قد تكون «رغبة مستعادة» من desired نفسه
        // (restoreSelectionFromStores) لا نفقاً قائماً؛ الحارس الحقيقي
        // هو نشاط الخدمة/الاتصال المؤكد فقط
        if (connectedConfirmed || heroServiceActive || smartProbing) {
            return false
        }
        if (permissionIntent() != null) return false
        val desired = desiredStore.load() ?: return false
        if (!ServiceReconnectCore.shouldRestore(
                desired = desired,
                autoReconnect = autoReconnect,
                externalStopAtMs = settings.externalStopAtMs
            )
        ) {
            return false
        }
        val context = getApplication<Application>()
        ConnectionLog.add(
            "استقرار",
            L10n.t("استعادة الاتصال الذي كان قائماً قبل إغلاق التطبيق…")
        )
        return when (desired.mode) {
            DesiredMode.SSH ->
                LastConnectionResolver.sshProfile(context, desired.profileId)
                    ?.also { connectSsh(it) } != null
            DesiredMode.XRAY ->
                LastConnectionResolver.xrayProfile(context, desired.profileId)
                    ?.also { connectXray(it) } != null
            DesiredMode.OPENVPN ->
                LastConnectionResolver.openVpnProfile(context, desired.profileId)
                    ?.also { connectOpenVpn(it) } != null
            DesiredMode.DNS -> {
                connectDnsOnly()
                true
            }
            else -> false
        }
    }

    private fun registerNetworkWatcher(app: Application) {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // الشبكة الافتراضية فقط، وليست شبكة VPN نفسها
                val caps = cm.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                    return
                }
                val previous = lastNetwork
                lastNetwork = network
                if (previous != null && previous != network && userWantsConnection &&
                    (connectedConfirmed || heroServiceActive)
                ) {
                    if (smartActive && !smartProbing) {
                        // جلسة ذكية: إعادة اتصال فورية بنفس المرشح،
                        // وإن فشلت يبدّل مراقب الجلسة للتالي.
                        // أوضاع خدمة Hero تعيد الاتصال من داخل الخدمة
                        // نفسها عند تبديل الشبكة خارج جلسة ذكية.
                        scheduleReconnect(immediate = true, reason = L10n.t("تغيّرت الشبكة"))
                    }
                }
            }

            override fun onLost(network: Network) {
                if (network == lastNetwork) {
                    lastNetwork = null
                    if (userWantsConnection && autoReconnect) {
                        reconnectStatus = L10n.t("انقطعت الشبكة — بانتظار شبكة جديدة لإعادة الاتصال…")
                    }
                }
            }
        }
        networkCallback = callback
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    /** مراقبة سقوط نفق كان متصلاً فعلياً، ونجاح/فشل محاولات إعادة الاتصال. */
    private fun startDropMonitor() {
        viewModelScope.launch {
            while (isActive) {
                delay(1_000L)
                ConnectGuard.guardSuspend({ e -> logGuardFailure(mode, e) }) {
                if (!userWantsConnection) {
                    wasConnected = false
                    return@guardSuspend
                }
                if (handleExternalStopIfNeeded()) return@guardSuspend
                if (smartActive && !smartProbing) {
                    // الاتصال الذكي يملك الفشل/السقوط (failover للتالي)،
                    // فلا تعمل إعادة الاتصال التلقائية بالتوازي معه
                    smartMonitorTick()
                    return@guardSuspend
                }
                // كل الأوضاع تديرها خدمة Hero: إعادة الاتصال داخل
                // الخدمة نفسها (تعمل ولو قُتلت الواجهة)؛ نعرض حالتها
                // فقط هنا، إلا أثناء إعادة اتصال بدأتها الواجهة
                // (إعدادات/شبكة/ذكي) فنتابع نتيجتها أسفل.
                if (!reconnecting) {
                    if (connectedConfirmed) {
                        wasConnected = true
                        reconnectStatus = null
                    } else {
                        reconnectStatus = desiredStore.status
                    }
                    return@guardSuspend
                }
                if (connectedConfirmed) {
                    if (reconnecting) {
                        reconnecting = false
                        reconnectAttempt = 0
                        reconnectStatus = null
                    }
                    wasConnected = true
                    return@guardSuspend
                }
                if (reconnecting) {
                    val failed = when (desiredMode ?: mode) {
                        VpnMode.SSH_TLS -> SshTunnelState.phase == SshPhase.ERROR
                        VpnMode.XRAY -> XrayTunnelState.phase == XrayPhase.ERROR
                        VpnMode.OPENVPN -> OpenVpnTunnelState.phase == OpenVpnPhase.ERROR
                        VpnMode.DNS_ONLY -> DnsOnlyState.phase == DnsOnlyPhase.ERROR
                    }
                    val timedOut =
                        System.currentTimeMillis() - reconnectStartedAt > 60_000L
                    if (failed || timedOut) {
                        reconnecting = false
                        if (autoReconnect) {
                            scheduleReconnect(immediate = false, reason = L10n.t("فشلت المحاولة"))
                        }
                    }
                    return@guardSuspend
                }
                if (wasConnected && autoReconnect) {
                    val dropped = when (desiredMode ?: mode) {
                        VpnMode.SSH_TLS -> SshTunnelState.phase == SshPhase.ERROR ||
                            SshTunnelState.phase == SshPhase.IDLE
                        VpnMode.XRAY -> XrayTunnelState.phase == XrayPhase.ERROR ||
                            XrayTunnelState.phase == XrayPhase.IDLE
                        VpnMode.OPENVPN -> OpenVpnTunnelState.phase == OpenVpnPhase.ERROR ||
                            OpenVpnTunnelState.phase == OpenVpnPhase.IDLE
                        VpnMode.DNS_ONLY -> DnsOnlyState.phase == DnsOnlyPhase.ERROR ||
                            DnsOnlyState.phase == DnsOnlyPhase.IDLE
                    }
                    if (dropped) {
                        wasConnected = false
                        scheduleReconnect(immediate = false, reason = L10n.t("سقط النفق"))
                    }
                }
                }
            }
        }
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnecting = false
        reconnectAttempt = 0
        reconnectStatus = null
    }

    private fun scheduleReconnect(immediate: Boolean, reason: String) {
        if (!userWantsConnection) return
        if (handleExternalStopIfNeeded()) return
        // أثناء جلسة اتصال ذكي، الفشل/السقوط مسؤولية الـ failover لا
        // إعادة الاتصال بنفس البروفايل؛ الفورية فقط (إعدادات/شبكة)
        // مسموحة وتعيد ضبط مؤقتات الجلسة حتى لا تبدّل أثناء إعادة البدء
        if (smartActive && !immediate) return
        if (!immediate && !autoReconnect) return
        if (smartActive && immediate) {
            smartConnectedOnce = false
            smartAttemptStartedAt = System.currentTimeMillis()
            smartGraceUntil = smartAttemptStartedAt + SmartConnect.ERROR_GRACE_MS
        }
        reconnectJob?.cancel()
        reconnectAttempt += 1
        val attempt = reconnectAttempt
        val delayMs = if (immediate) 300L else ReconnectPolicy.delayForAttempt(attempt)
        if (delayMs == null) {
            reconnectStatus =
                L10n.t("تعذّرت إعادة الاتصال بعد ${ReconnectPolicy.MAX_ATTEMPTS} محاولات. ") +
                    L10n.t("تحقق من الشبكة والسيرفر ثم اتصل يدوياً.")
            userWantsConnection = false
            reconnectAttempt = 0
            return
        }
        reconnectStatus = if (immediate) {
            L10n.t("$reason — جاري إعادة الاتصال…")
        } else {
            L10n.t("$reason — إعادة اتصال تلقائية بعد ${delayMs / 1000} ثوانٍ ") +
                L10n.t("(محاولة $attempt من ${ReconnectPolicy.MAX_ATTEMPTS})…")
        }
        reconnectJob = viewModelScope.launch {
            ConnectGuard.guardSuspend({ e ->
                reportConnectFailure(
                    desiredMode ?: mode, e, desiredProfileId(),
                    desiredProfileName(), fromReconnect = true
                )
            }) {
                delay(delayMs)
                if (!userWantsConnection) return@guardSuspend
                if (handleExternalStopIfNeeded()) return@guardSuspend
                reconnecting = true
                reconnectStartedAt = System.currentTimeMillis()
                reconnectStatus =
                    L10n.t("جاري إعادة الاتصال (محاولة $attempt)…")
                restartDesired()
            }
        }
    }

    private suspend fun restartDesired() {
        ConnectGuard.guardSuspend({ e ->
            reportConnectFailure(
                desiredMode ?: mode, e, desiredProfileId(),
                desiredProfileName(), fromReconnect = true
            )
        }) {
            when (desiredMode ?: mode) {
                VpnMode.SSH_TLS -> {
                    HeroVpnService.stop(getApplication())
                    delay(700L)
                    desiredSsh?.let { profile ->
                        startServiceOrReport(
                            VpnMode.SSH_TLS, profile.id, profile.name,
                            fromReconnect = true
                        ) {
                            HeroVpnService.startSsh(
                                getApplication(), profile.id
                            )
                        }
                    }
                }
                VpnMode.XRAY -> {
                    HeroVpnService.stop(getApplication())
                    delay(700L)
                    desiredXray?.let { profile ->
                        startServiceOrReport(
                            VpnMode.XRAY, profile.id, profile.name,
                            fromReconnect = true
                        ) {
                            HeroVpnService.startXray(
                                getApplication(), profile.id
                            )
                        }
                    }
                }
                VpnMode.OPENVPN -> {
                    HeroVpnService.stop(getApplication())
                    delay(700L)
                    desiredOpenVpn?.let { profile ->
                        startServiceOrReport(
                            VpnMode.OPENVPN, profile.id, profile.name,
                            fromReconnect = true
                        ) {
                            HeroVpnService.startOpenVpn(
                                getApplication(), profile.id
                            )
                        }
                    }
                }
                VpnMode.DNS_ONLY -> {
                    HeroVpnService.stop(getApplication())
                    delay(700L)
                    startServiceOrReport(
                        VpnMode.DNS_ONLY, DNS_ONLY_ID, null,
                        fromReconnect = true
                    ) { HeroVpnService.startDnsOnly(getApplication()) }
                }
            }
        }
    }

    // حالة وضع TLS/SSH من الخدمة (snapshot state يقرأه Compose مباشرة)
    val sshPhase: SshPhase get() = SshTunnelState.phase
    val sshError: String? get() = SshTunnelState.error
    val sshLog: List<String>
        get() = Diagnostics.visibleLogLines(SshTunnelState.logLines, clearedSshLog)
    val sshConnectedSince: Long get() = SshTunnelState.connectedSince

    // حالة وضع VMess/VLESS (Xray)
    val xrayPhase: XrayPhase get() = XrayTunnelState.phase
    val xrayError: String? get() = XrayTunnelState.error
    val xrayLog: List<String>
        get() = Diagnostics.visibleLogLines(XrayTunnelState.logLines, clearedXrayLog)
    val xrayConnectedSince: Long get() = XrayTunnelState.connectedSince

    // حالة وضع OpenVPN
    val openVpnPhase: OpenVpnPhase get() = OpenVpnTunnelState.phase
    val openVpnError: String? get() = OpenVpnTunnelState.error
    val openVpnLog: List<String>
        get() = Diagnostics.visibleLogLines(OpenVpnTunnelState.logLines, clearedOpenVpnLog)
    val openVpnConnectedSince: Long get() = OpenVpnTunnelState.connectedSince

    // حالة وضع DNS فقط
    val dnsOnlyPhase: DnsOnlyPhase get() = DnsOnlyState.phase
    val dnsOnlyError: String? get() = DnsOnlyState.error
    val dnsOnlyConnectedSince: Long get() = DnsOnlyState.connectedSince

    // مسح السجل: حالات النفق لا تملك دالة مسح، فنخفي ما كان ظاهراً
    // لحظة المسح ونعرض ما يُضاف بعده فقط (انظر Diagnostics.visibleLogLines)
    private var clearedSshLog by mutableStateOf<List<String>>(emptyList())
    private var clearedXrayLog by mutableStateOf<List<String>>(emptyList())
    private var clearedOpenVpnLog by mutableStateOf<List<String>>(emptyList())

    /** سجل الاتصال الموحد: أحداث كل الأوضاع بترتيب زمني مع اسم الوضع. */
    val logLines: List<String>
        get() = ConnectionLog.lines

    fun clearSshLog() {
        clearedSshLog = SshTunnelState.logLines
    }

    fun clearXrayLog() {
        clearedXrayLog = XrayTunnelState.logLines
    }

    fun clearOpenVpnLog() {
        clearedOpenVpnLog = OpenVpnTunnelState.logLines
    }

    /** مسح السجل الموحد كله. النسخ/المشاركة من الواجهة عبر [logLines]. */
    fun clearLog() {
        ConnectionLog.clear()
        clearSshLog(); clearXrayLog(); clearOpenVpnLog()
    }

    /**
     * فحص IP الحالي عبر HTTPS لمزود عام، بمهلة قصيرة ودون أي بيانات
     * اعتماد. النتيجة في [ipCheckResult] والحالة في [ipCheckStatus].
     * إن كان النفق متصلاً وحركة التطبيق داخله فهذا IP الخروج من النفق.
     */
    fun fetchCurrentIp() {
        if (ipCheckStatus == DiagnosticStatus.RUNNING) return
        ipCheckStatus = DiagnosticStatus.RUNNING
        ipCheckResult = L10n.t("جاري فحص عنوان IP الحالي…")
        viewModelScope.launch {
            val ip = runCatching {
                withContext(Dispatchers.IO) { Diagnostics.fetchCurrentIpBlocking() }
            }.getOrNull()
            if (ip != null) {
                ipCheckStatus = DiagnosticStatus.SUCCESS
                ipCheckResult = L10n.t("عنوان IP الحالي: $ip")
            } else {
                ipCheckStatus = DiagnosticStatus.FAILURE
                ipCheckResult =
                    L10n.t("تعذر فحص عنوان IP. تأكد من اتصالك بالإنترنت وحاول تاني.")
            }
        }
    }

    /**
     * فحص الدولة الحالية كما تراها خدمة خارجية عبر HTTPS، دون أي
     * بيانات اعتماد. إن كان النفق متصلاً فالنتيجة دولة الخروج منه
     * (إلا إن كان التطبيق مستثنى بـ Split Tunneling). الـ IP لا
     * يُكتب في سجل الاتصال أبداً.
     */
    fun checkCountry(connected: Boolean) {
        if (countryStatus == DiagnosticStatus.RUNNING) return
        countryStatus = DiagnosticStatus.RUNNING
        countryError = null
        viewModelScope.launch {
            val info = runCatching {
                withContext(Dispatchers.IO) { Diagnostics.fetchCountryBlocking() }
            }.getOrNull()
            if (info != null) {
                countryStatus = DiagnosticStatus.SUCCESS
                countryNow = info
                if (!connected) countryBefore = info
            } else {
                countryStatus = DiagnosticStatus.FAILURE
                countryError =
                    L10n.t("تعذر فحص الدولة. تأكد من اتصالك بالإنترنت وحاول تاني.")
            }
        }
    }

    /**
     * قياس زمن اتصال البروفايل المختار/المتصل به في الوضع الحالي.
     * الأوضاع عبر TCP: زمن اتصال TCP فعلي بعنوان/منفذ السيرفر.
     * بروفايلات UDP/QUIC لا تُقاس بـ TCP بصدق؛ نشرح ذلك بدل ادعاء.
     * النتيجة في [pingResult] والحالة في [pingStatus].
     */
    fun pingSelectedProfile() {
        if (pingStatus == DiagnosticStatus.RUNNING) return
        val context = getApplication<Application>()
        when (mode) {
            VpnMode.SSH_TLS -> {
                val profile = desiredSsh ?: lastConnection
                    ?.takeIf { it.mode == VpnMode.SSH_TLS }
                    ?.let { LastConnectionResolver.sshProfile(context, it.profileId) }
                if (profile == null) {
                    pingStatus = DiagnosticStatus.FAILURE
                    pingResult = L10n.t("اختر بروفايل TLS/SSH أولاً ثم أعد الفحص.")
                } else {
                    val port = if (profile.tlsEnabled) profile.tlsPort else profile.sshPort
                    pingEndpoint(profile.host, port)
                }
            }
            VpnMode.XRAY -> {
                val profile = desiredXray ?: lastConnection
                    ?.takeIf { it.mode == VpnMode.XRAY }
                    ?.let { LastConnectionResolver.xrayProfile(context, it.profileId) }
                val link = profile?.let { runCatching { it.parsed() }.getOrNull() }
                if (profile == null || link == null) {
                    pingStatus = DiagnosticStatus.FAILURE
                    pingResult = L10n.t("اختر بروفايل VMess/VLESS صالحاً أولاً ثم أعد الفحص.")
                } else if (link.protocol == XrayProtocol.HYSTERIA2 ||
                    link.protocol == XrayProtocol.TUIC
                ) {
                    // Hysteria2 وTUIC يعملان بـ UDP/QUIC: قياس TCP لا يثبت شيئاً
                    pingStatus = DiagnosticStatus.SUCCESS
                    pingResult = L10n.t("بروفايل ${link.protocol.label} يعمل بـ UDP/QUIC، فلا يُقاس بفحص TCP. ") +
                        L10n.t("اتصل وتحقق من تغيّر IP بدلاً من ذلك.")
                } else {
                    pingEndpoint(link.host, link.port)
                }
            }
            VpnMode.OPENVPN -> {
                val profile = desiredOpenVpn ?: lastConnection
                    ?.takeIf { it.mode == VpnMode.OPENVPN }
                    ?.let { LastConnectionResolver.openVpnProfile(context, it.profileId) }
                val info = profile?.let { runCatching { it.parsed() }.getOrNull() }
                if (profile == null || info == null) {
                    pingStatus = DiagnosticStatus.FAILURE
                    pingResult = L10n.t("اختر بروفايل OpenVPN صالحاً أولاً ثم أعد الفحص.")
                } else if (info.protocol == "udp") {
                    pingStatus = DiagnosticStatus.SUCCESS
                    pingResult = L10n.t("بروفايل OpenVPN هذا يعمل بـ UDP، فلا يُقاس بفحص TCP. ") +
                        L10n.t("اتصل وتحقق من تغيّر IP بدلاً من ذلك.")
                } else {
                    pingEndpoint(info.remoteHost, info.remotePort)
                }
            }
            VpnMode.DNS_ONLY -> {
                pingStatus = DiagnosticStatus.SUCCESS
                pingResult = L10n.t("وضع DNS فقط بلا سيرفر VPN لقياسه؛ جرّب فحص IP الحالي للتأكد أن IP لم يتغير.")
            }
        }
    }

    /** قياس زمن اتصال TCP لعنوان/منفذ محدد (لأي بروفايل تختاره الواجهة). */
    fun pingEndpoint(host: String, port: Int) {
        if (pingStatus == DiagnosticStatus.RUNNING) return
        if (host.isBlank() || port !in 1..65535) {
            pingStatus = DiagnosticStatus.FAILURE
            pingResult = L10n.t("عنوان أو منفذ البروفايل غير صالح للفحص.")
            return
        }
        pingStatus = DiagnosticStatus.RUNNING
        pingResult = L10n.t("جاري قياس زمن الاتصال بالسيرفر…")
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                Diagnostics.tcpPingBlocking(host, port)
            }
            if (result != null) {
                pingStatus = DiagnosticStatus.SUCCESS
                pingResult = L10n.t("زمن اتصال TCP بالسيرفر: ${result.first} مللي ثانية ") +
                    L10n.t("(نجحت ${result.second} من 3 محاولات)")
            } else {
                pingStatus = DiagnosticStatus.FAILURE
                pingResult = L10n.t("تعذر الاتصال بالسيرفر خلال المهلة. قد يكون متوقفاً ") +
                    L10n.t("أو الشبكة تحجب هذا المنفذ — جرّب شبكة أخرى.")
            }
        }
    }

    /**
     * اتصال مؤكد فعلياً في أي وضع، لا الوضع المعروض فقط: تصفح وضع
     * آخر أثناء قيام النفق لا يجعل التطبيق «غير متصل» ولا يوقف
     * بروكسي المشاركة أو مراقبة السقوط.
     */
    val connectedConfirmed: Boolean
        get() = SshTunnelState.phase == SshPhase.CONNECTED ||
            XrayTunnelState.phase == XrayPhase.CONNECTED ||
            OpenVpnTunnelState.phase == OpenVpnPhase.CONNECTED ||
            DnsOnlyState.phase == DnsOnlyPhase.CONNECTED

    /** وضع الأرقام المعروضة: النفق النشط فعلياً وإلا الوضع المعروض. */
    private val statsMode: VpnMode get() = activeTunnel()?.mode ?: mode

    val displayDownBps: Long
        get() = when (statsMode) {
            VpnMode.SSH_TLS -> SshTunnelState.downBps
            VpnMode.XRAY -> XrayTunnelState.downBps
            VpnMode.OPENVPN -> OpenVpnTunnelState.downBps
            VpnMode.DNS_ONLY -> DnsOnlyState.downBps
        }
    val displayUpBps: Long
        get() = when (statsMode) {
            VpnMode.SSH_TLS -> SshTunnelState.upBps
            VpnMode.XRAY -> XrayTunnelState.upBps
            VpnMode.OPENVPN -> OpenVpnTunnelState.upBps
            VpnMode.DNS_ONLY -> DnsOnlyState.upBps
        }
    val displayTotalRx: Long
        get() = when (statsMode) {
            VpnMode.SSH_TLS -> SshTunnelState.totalRx
            VpnMode.XRAY -> XrayTunnelState.totalRx
            VpnMode.OPENVPN -> OpenVpnTunnelState.totalRx
            VpnMode.DNS_ONLY -> DnsOnlyState.totalRx
        }
    val displayTotalTx: Long
        get() = when (statsMode) {
            VpnMode.SSH_TLS -> SshTunnelState.totalTx
            VpnMode.XRAY -> XrayTunnelState.totalTx
            VpnMode.OPENVPN -> OpenVpnTunnelState.totalTx
            VpnMode.DNS_ONLY -> DnsOnlyState.totalTx
        }

    /** هل خدمة Hero (SSH أو Xray) نشطة أو في طريقها للاتصال؟ */
    private val heroServiceActive: Boolean
        get() = (SshTunnelState.phase != SshPhase.IDLE &&
            SshTunnelState.phase != SshPhase.ERROR) ||
            (XrayTunnelState.phase != XrayPhase.IDLE &&
                XrayTunnelState.phase != XrayPhase.ERROR) ||
            (OpenVpnTunnelState.phase != OpenVpnPhase.IDLE &&
                OpenVpnTunnelState.phase != OpenVpnPhase.ERROR) ||
            DnsOnlyState.isActive

    /**
     * تبديل الوضع المعروض للتصفح فقط: لا فصل ولا إلغاء إعادة اتصال
     * أو جلسة ذكية. الفصل يحدث فقط عند اتصال صريح ببروفايل آخر
     * (الخدمة تستبدل النفق) أو فصل يدوي. الواجهة تعرض شريطاً
     * بالوضع/البروفايل المتصل فعلياً أثناء تصفح وضع آخر.
     */
    fun switchMode(newMode: VpnMode) {
        if (mode == newMode) return
        mode = newMode
        userBrowsedMode = activeTunnel() != null
        restoredProfileId = restoredProfileIdFor(newMode)
    }

    fun connectSsh(profile: SshProfile) {
        ConnectGuard.guard({ e ->
            reportConnectFailure(VpnMode.SSH_TLS, e, profile.id, profile.name)
        }) {
            if (!inSmartConnect) cancelSmartSession()
            markConnectionStarted()
            mode = VpnMode.SSH_TLS
            desiredMode = VpnMode.SSH_TLS
            userBrowsedMode = false
            desiredSsh = profile
            rememberSelection(VpnMode.SSH_TLS, profile.id)
            userWantsConnection = true
            reconnectAttempt = 0
            cancelReconnect()
            error = null
            viewModelScope.launch {
                ConnectGuard.guardSuspend({ e ->
                    reportConnectFailure(
                        VpnMode.SSH_TLS, e, profile.id, profile.name
                    )
                }) {
                    startServiceOrReport(
                        VpnMode.SSH_TLS, profile.id, profile.name
                    ) { HeroVpnService.startSsh(getApplication(), profile.id) }
                }
            }
        }
    }

    fun connectXray(profile: XrayProfile) {
        ConnectGuard.guard({ e ->
            reportConnectFailure(VpnMode.XRAY, e, profile.id, profile.name)
        }) {
            if (!inSmartConnect) cancelSmartSession()
            markConnectionStarted()
            mode = VpnMode.XRAY
            desiredMode = VpnMode.XRAY
            userBrowsedMode = false
            desiredXray = profile
            rememberSelection(VpnMode.XRAY, profile.id)
            userWantsConnection = true
            reconnectAttempt = 0
            cancelReconnect()
            error = null
            viewModelScope.launch {
                ConnectGuard.guardSuspend({ e ->
                    reportConnectFailure(VpnMode.XRAY, e, profile.id, profile.name)
                }) {
                    startServiceOrReport(VpnMode.XRAY, profile.id, profile.name) {
                        HeroVpnService.startXray(getApplication(), profile.id)
                    }
                }
            }
        }
    }

    fun disconnectSsh() {
        ConnectGuard.guard({ e -> reportDisconnectFailure(VpnMode.SSH_TLS, e) }) {
            cancelSmartSession()
            userWantsConnection = false
            wasConnected = false
            cancelReconnect()
            desiredStore.clear()
            HeroVpnService.stop(getApplication())
        }
    }

    fun disconnectXray() {
        ConnectGuard.guard({ e -> reportDisconnectFailure(VpnMode.XRAY, e) }) {
            cancelSmartSession()
            userWantsConnection = false
            wasConnected = false
            cancelReconnect()
            desiredStore.clear()
            HeroVpnService.stop(getApplication())
        }
    }

    fun connectOpenVpn(profile: OpenVpnProfile) {
        ConnectGuard.guard({ e ->
            reportConnectFailure(VpnMode.OPENVPN, e, profile.id, profile.name)
        }) {
            if (!inSmartConnect) cancelSmartSession()
            markConnectionStarted()
            mode = VpnMode.OPENVPN
            desiredMode = VpnMode.OPENVPN
            userBrowsedMode = false
            desiredOpenVpn = profile
            rememberSelection(VpnMode.OPENVPN, profile.id)
            userWantsConnection = true
            reconnectAttempt = 0
            cancelReconnect()
            error = null
            viewModelScope.launch {
                ConnectGuard.guardSuspend({ e ->
                    reportConnectFailure(
                        VpnMode.OPENVPN, e, profile.id, profile.name
                    )
                }) {
                    // تشخيص UDP قبل رفع النفق لبروفايلات OpenVPN UDP:
                    // يفرّق في السجل بين حجب UDP كلياً وبورت سيرفر
                    // مفلتر/صامت وفشل تحليل المضيف، دون تسجيل عنوان
                    // السيرفر. لا يمنع الاتصال أبداً؛ إرشادي فقط.
                    // يُتخطى إن كان نفق آخر قائماً (الفحوص ستدخله).
                    val info = runCatching { profile.parsed() }.getOrNull()
                    if (info?.protocol == "udp" && !heroServiceActive) {
                        val diagnosis = runCatching {
                            withContext(Dispatchers.IO) {
                                Diagnostics.udpDiagnosisBlocking(
                                    info.remoteHost, info.remotePort
                                )
                            }
                        }.getOrNull()
                        if (diagnosis != null) {
                            ConnectionLog.add("OpenVPN", diagnosis.summary)
                        }
                        if (!userWantsConnection || externalStopRequested()) {
                            return@guardSuspend
                        }
                    }
                    startServiceOrReport(
                        VpnMode.OPENVPN, profile.id, profile.name
                    ) {
                        HeroVpnService.startOpenVpn(getApplication(), profile.id)
                    }
                }
            }
        }
    }

    fun disconnectOpenVpn() {
        ConnectGuard.guard({ e -> reportDisconnectFailure(VpnMode.OPENVPN, e) }) {
            cancelSmartSession()
            userWantsConnection = false
            wasConnected = false
            cancelReconnect()
            desiredStore.clear()
            HeroVpnService.stop(getApplication())
        }
    }

    /**
     * تشغيل وضع DNS فقط: بلا بروفايل ولا سيرفر VPN، ولا يغيّر IP.
     * تشغيله يوقف أي نفق آخر (قيد VpnService واحد في أندرويد).
     */
    fun connectDnsOnly() {
        ConnectGuard.guard({ e ->
            reportConnectFailure(VpnMode.DNS_ONLY, e, DNS_ONLY_ID)
        }) {
            cancelSmartSession()
            markConnectionStarted()
            mode = VpnMode.DNS_ONLY
            desiredMode = VpnMode.DNS_ONLY
            userBrowsedMode = false
            rememberSelection(VpnMode.DNS_ONLY, DNS_ONLY_ID)
            userWantsConnection = true
            reconnectAttempt = 0
            cancelReconnect()
            error = null
            viewModelScope.launch {
                ConnectGuard.guardSuspend({ e ->
                    reportConnectFailure(VpnMode.DNS_ONLY, e, DNS_ONLY_ID)
                }) {
                    startServiceOrReport(VpnMode.DNS_ONLY, DNS_ONLY_ID, null) {
                        HeroVpnService.startDnsOnly(getApplication())
                    }
                }
            }
        }
    }

    fun disconnectDnsOnly() {
        ConnectGuard.guard({ e -> reportDisconnectFailure(VpnMode.DNS_ONLY, e) }) {
            cancelSmartSession()
            userWantsConnection = false
            wasConnected = false
            cancelReconnect()
            desiredStore.clear()
            HeroVpnService.stop(getApplication())
        }
    }

    /** تغيير خادم DNS فقط؛ إن كان الوضع يعمل يُعاد تطبيقه فوراً. */
    fun updateDnsOnlyProvider(provider: DnsProvider) {
        if (provider == DnsProvider.PROFILE) return
        dnsOnlyProvider = provider
        settings.dnsOnlyProvider = provider
        restartDnsOnlyIfRunning()
    }

    /** حفظ DNS مخصص لوضع DNS فقط؛ إعادة تطبيق فورية إن كان يعمل. */
    fun updateDnsOnlyCustomDns(primary: String, secondary: String) {
        dnsOnlyCustomPrimary = primary.trim()
        dnsOnlyCustomSecondary = secondary.trim()
        settings.dnsOnlyCustomPrimary = dnsOnlyCustomPrimary
        settings.dnsOnlyCustomSecondary = dnsOnlyCustomSecondary
        if (dnsOnlyProvider == DnsProvider.CUSTOM) restartDnsOnlyIfRunning()
    }

    private fun restartDnsOnlyIfRunning() {
        if (mode != VpnMode.DNS_ONLY || !DnsOnlyState.isActive) return
        // لا نعيد التشغيل أثناء كتابة DNS مخصص ناقص/غير صالح حتى لا
        // يسقط الوضع العامل مع كل ضغطة زر؛ يُطبَّق فور اكتمال عنوان صالح
        val resolved = DnsOnlyServers.resolve(
            dnsOnlyProvider, dnsOnlyCustomPrimary, dnsOnlyCustomSecondary
        )
        if (resolved.isEmpty() || resolved == DnsOnlyState.servers) return
        if (!HeroVpnService.startDnsOnly(getApplication())) {
            val message = genericModeError(VpnMode.DNS_ONLY)
            error = message
            reconnectStatus = message
        }
    }


    /** يُرجِع Intent موافقة النظام على إنشاء VPN، أو null لو الموافقة موجودة */
    fun permissionIntent(): Intent? =
        ConnectGuard.guard({ e -> logGuardFailure(mode, e) }) {
            VpnService.prepare(getApplication())
        }

    fun disconnect() {
        ConnectGuard.guard({ e -> reportDisconnectFailure(mode, e) }) {
            // فصل يدوي: إلغاء فوري لأي إعادة اتصال تلقائية أو جلسة اتصال ذكي،
            // ويلغي تنفيذ جدولة اتصال متأخرة أقدم من قرار المستخدم
            ExperienceSettingsStore(getApplication()).lastManualDisconnectAtMs =
                System.currentTimeMillis()
            cancelSmartSession()
            userWantsConnection = false
            wasConnected = false
            userBrowsedMode = false
            cancelReconnect()
            desiredStore.clear()
            when (desiredMode ?: mode) {
                VpnMode.SSH_TLS -> disconnectSsh()
                VpnMode.XRAY -> disconnectXray()
                VpnMode.OPENVPN -> disconnectOpenVpn()
                VpnMode.DNS_ONLY -> disconnectDnsOnly()
            }
            // نفق نشط في وضع غير المعروض (لا يجب أن يحدث بعد المزامنة)
            // يُفصل أيضاً حتى لا يبقى نفق بلا زر فصل ظاهر
            if (heroServiceActive) {
                HeroVpnService.stop(getApplication())
            }
        }
    }

    companion object {
        const val DNS_ONLY_ID = "dns-only"
    }

    override fun onCleared() {
        reconnectJob?.cancel()
        smartJob?.cancel()
        networkCallback?.let { callback ->
            runCatching {
                val cm = getApplication<Application>()
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(callback)
            }
        }
        super.onCleared()
    }
}
