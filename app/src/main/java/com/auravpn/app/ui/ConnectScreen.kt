package com.auravpn.app.ui

import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ConnectionLogCore
import com.auravpn.app.data.flagEmoji
import com.auravpn.app.data.sanitizeLog
import com.auravpn.app.data.EphemeralProfiles
import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.proxy.ShareProxyState
import com.auravpn.app.vpn.Feedback
import com.auravpn.app.vpn.DiagnosticStatus
import com.auravpn.app.vpn.Diagnostics
import com.auravpn.app.data.ProfileExporter
import com.auravpn.app.data.SmartConnect
import com.auravpn.app.data.SmartProbeResult
import com.auravpn.app.data.QrPayload
import com.auravpn.app.data.QrPayloadClassifier
import com.auravpn.app.data.XrayLinkParser
import com.auravpn.app.data.SshProfile
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.ScheduleStore
import com.auravpn.app.vpn.LastConnectionStore
import com.auravpn.app.data.TlsTunnelFile
import com.auravpn.app.data.XrayProfile
import com.auravpn.app.data.XrayProfileStore
import com.auravpn.app.data.ThemeMode
import com.auravpn.app.ssh.SshPhase
import com.auravpn.app.ssh.SshTunnelState
import com.auravpn.app.openvpn.OpenVpnChallengeState
import com.auravpn.app.openvpn.OpenVpnPhase
import com.auravpn.app.xray.XrayPhase
import com.auravpn.app.vpn.LinkState
import com.auravpn.app.vpn.ProfileConnectState
import com.auravpn.app.vpn.RestoredModeLogic
import com.auravpn.app.vpn.VpnMode
import com.auravpn.app.vpn.VpnViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ConnectScreen(vm: VpnViewModel = viewModel()) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // التحديث التلقائي من GitHub Releases: فحص عند الفتح مرة كل
    // 24 ساعة كحد أقصى، وحوار عربي عند وجود إصدار أحدث
    val updateController = remember { UpdateController(context, scope) }
    LaunchedEffect(Unit) { updateController.maybeAutoCheck() }

    var showSettings by remember { mutableStateOf(false) }
    var settingsInitialGroup by remember { mutableStateOf<String?>(null) }
    // الرئيسية دائماً أول ما يفتح التطبيق؛ البروفايلات تبويب بجانبها وبجانب الخوادم المجانية
    var homeTab by remember { mutableStateOf(HomeTab.HOME) }
    var sshManualSignal by remember { mutableIntStateOf(0) }
    var showSplit by remember { mutableStateOf(false) }
    var showQrScan by remember { mutableStateOf(false) }
    var qrShare by remember { mutableStateOf<Pair<String, String>?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var importIsError by remember { mutableStateOf(false) }
    var pendingSmartConnect by remember { mutableStateOf(false) }
    var pendingFreeChain by remember {
        mutableStateOf<List<OpenVpnProfile>?>(null)
    }
    val sshStore = remember { SshProfileStore(context) }
    val xrayStore = remember { XrayProfileStore(context) }
    val openVpnStore = remember { OpenVpnProfileStore(context) }
    // فك تشفير البروفايلات وتحليلها خارج الخيط الرئيسي (اقتراح 4):
    // اشتراكات كبيرة كانت تجمّد أول إطار. القوائم فارغة لحظياً ثم
    // تصل، والاختيار المستعاد يُطبَّق عند الوصول إن لم يختر المستخدم.
    // مخزن تالف: لا نعطّل الشاشة ولا نكتب فوقه؛ الخطأ يظهر للمستخدم
    // وأي حفظ لاحق سيفشل في loadAll داخل upsert قبل الكتابة.
    var sshProfiles by remember { mutableStateOf<List<SshProfile>>(emptyList()) }
    var selectedSsh by remember { mutableStateOf<SshProfile?>(null) }
    var xrayProfiles by remember { mutableStateOf<List<XrayProfile>>(emptyList()) }
    var selectedXray by remember { mutableStateOf<XrayProfile?>(null) }
    var openVpnProfiles by remember {
        mutableStateOf<List<OpenVpnProfile>>(emptyList())
    }
    var selectedOpenVpn by remember { mutableStateOf<OpenVpnProfile?>(null) }
    LaunchedEffect(Unit) {
        val loads = withContext(Dispatchers.IO) {
            Triple(
                runCatching { sshStore.loadAll() },
                runCatching { xrayStore.loadAll() },
                runCatching { openVpnStore.loadAll() }
            )
        }
        sshProfiles = loads.first.getOrDefault(emptyList())
        if (selectedSsh == null) {
            selectedSsh = RestoredModeLogic.pickInitial(
                sshProfiles, vm.restoredProfileIdFor(VpnMode.SSH_TLS)
            ) { it.id }
        }
        xrayProfiles = loads.second.getOrDefault(emptyList())
        if (selectedXray == null) {
            selectedXray = RestoredModeLogic.pickInitial(
                xrayProfiles, vm.restoredProfileIdFor(VpnMode.XRAY)
            ) { it.id }
        }
        openVpnProfiles = loads.third.getOrDefault(emptyList())
        if (selectedOpenVpn == null) {
            selectedOpenVpn = RestoredModeLogic.pickInitial(
                openVpnProfiles, vm.restoredProfileIdFor(VpnMode.OPENVPN)
            ) { it.id }
        }
        val failure = listOf(loads.first, loads.second, loads.third)
            .firstOrNull { it.isFailure }?.exceptionOrNull()
        if (failure != null) {
            importMessage = failure.message
                ?: L10n.t("hero1150_store_corrupt")
            importIsError = true
        }
    }
    val sshMode = vm.mode == VpnMode.SSH_TLS
    val xrayMode = vm.mode == VpnMode.XRAY
    val openVpnMode = vm.mode == VpnMode.OPENVPN
    val dnsMode = vm.mode == VpnMode.DNS_ONLY
    val dnsPhase = vm.dnsOnlyPhase
    val dnsActive = dnsPhase == com.auravpn.app.dns.DnsOnlyPhase.STARTING ||
        dnsPhase == com.auravpn.app.dns.DnsOnlyPhase.CONNECTED
    val sshPhase = vm.sshPhase
    val xrayPhase = vm.xrayPhase
    val openVpnPhase = vm.openVpnPhase
    val sshActive = sshPhase != SshPhase.IDLE && sshPhase != SshPhase.ERROR
    val xrayActive = xrayPhase != XrayPhase.IDLE && xrayPhase != XrayPhase.ERROR
    val openVpnActive = openVpnPhase != OpenVpnPhase.IDLE &&
        openVpnPhase != OpenVpnPhase.ERROR
    // النفق النشط فعلياً قد يختلف عن الوضع المعروض للتصفح
    val activeTunnel = vm.activeTunnel()
    val activeProfileName = when (activeTunnel?.mode) {
        VpnMode.SSH_TLS -> sshProfiles.firstOrNull { it.id == activeTunnel.profileId }?.name
        VpnMode.XRAY -> xrayProfiles.firstOrNull { it.id == activeTunnel.profileId }?.name
        VpnMode.OPENVPN -> openVpnProfiles.firstOrNull { it.id == activeTunnel.profileId }?.name
        else -> null
    }
    val browsingOtherMode = activeTunnel != null && activeTunnel.mode != vm.mode
    var elapsed by remember { mutableLongStateOf(0L) }
    var downSamples by remember { mutableStateOf(listOf<Float>()) }
    var upSamples by remember { mutableStateOf(listOf<Float>()) }

    // «متصل» مؤكد فقط بعد نجاح مرحلة الاتصال في الخدمة
    val connected = vm.connectedConfirmed
    val busy = when (vm.mode) {
        VpnMode.SSH_TLS -> sshPhase == SshPhase.CONNECTING_TCP ||
            sshPhase == SshPhase.TLS_HANDSHAKE ||
            sshPhase == SshPhase.SSH_AUTH || sshPhase == SshPhase.STARTING_TUNNEL
        VpnMode.XRAY -> xrayPhase == XrayPhase.STARTING_CORE ||
            xrayPhase == XrayPhase.CHECKING || xrayPhase == XrayPhase.STARTING_TUNNEL
        VpnMode.OPENVPN -> openVpnPhase == OpenVpnPhase.CONNECTING ||
            openVpnPhase == OpenVpnPhase.AUTHENTICATING ||
            openVpnPhase == OpenVpnPhase.STARTING_TUNNEL
        VpnMode.DNS_ONLY ->
            dnsPhase == com.auravpn.app.dns.DnsOnlyPhase.STARTING
    }

    // اسم البروفايل المختار لعرضه في تشخيص الإعدادات (القياس نفسه في الـ ViewModel)
    val pingTargetLabel: String? = when (vm.mode) {
        VpnMode.SSH_TLS -> selectedSsh?.name
        VpnMode.XRAY -> selectedXray?.name
        VpnMode.OPENVPN -> selectedOpenVpn?.name
        VpnMode.DNS_ONLY -> null
    }

    // آخر اختيار يُحفظ فقط عند اختيار صريح (onSelect) أو اتصال،
    // لا تلقائياً عند فتح الواجهة حتى لا يُكتب فوق lastConnection
    LaunchedEffect(Unit) {
        vm.restoreDesiredIfNeeded()
        vm.autoConnectOnLaunchIfEnabled()
    }

    // أثناء سلسلة خوادم مجانية/اتصال ذكي: البروفايل المعروض
    // يتبع المرشح الحالي فعلياً عند الانتقال التلقائي للتالي
    LaunchedEffect(vm.smartCurrentKey, openVpnProfiles) {
        val key = vm.smartCurrentKey ?: return@LaunchedEffect
        if (key.startsWith("OPENVPN:")) {
            openVpnProfiles.firstOrNull {
                it.id == key.removePrefix("OPENVPN:")
            }?.let { selectedOpenVpn = it }
        }
    }

    fun showImportError(message: String) {
        importMessage = message
        importIsError = true
    }

    // استيراد محتوى QR (مسح كاميرا أو صورة) وتوجيهه للوضع المناسب
    fun onQrText(text: String) {
        showQrScan = false
        when (val payload = QrPayloadClassifier.classify(text)) {
            is QrPayload.XrayLink -> scope.launch {
                try {
                    val profile = withContext(Dispatchers.IO) {
                        val parsed = XrayLinkParser.parse(payload.text)
                        val created = XrayProfile.fromLink(parsed, payload.text)
                        xrayStore.upsert(created)
                        created
                    }
                    xrayProfiles = withContext(Dispatchers.IO) { xrayStore.loadAll() }
                    selectedXray = profile
                    vm.rememberSelection(VpnMode.XRAY, profile.id)
                    vm.switchMode(VpnMode.XRAY)
                    importMessage = L10n.t("تم استيراد بروفايل VMess/VLESS من QR — اضغط زر الاتصال.")
                    importIsError = false
                    Feedback.emit(context, FeedbackEvent.SUCCESS)
                } catch (e: Exception) {
                    showImportError(e.message ?: L10n.t("رابط QR غير صالح."))
                }
            }
            is QrPayload.SshJson -> scope.launch {
                try {
                    val profile = withContext(Dispatchers.IO) {
                        val parsed = SshProfile.parse(payload.text)
                        sshStore.upsert(parsed)
                        parsed
                    }
                    sshProfiles = withContext(Dispatchers.IO) { sshStore.loadAll() }
                    selectedSsh = profile
                    vm.rememberSelection(VpnMode.SSH_TLS, profile.id)
                    vm.switchMode(VpnMode.SSH_TLS)
                    importMessage = L10n.t("تم استيراد بروفايل TLS/SSH من QR — اضغط زر الاتصال.")
                    importIsError = false
                    Feedback.emit(context, FeedbackEvent.SUCCESS)
                } catch (e: Exception) {
                    showImportError(e.message ?: L10n.t("بروفايل QR غير صالح."))
                }
            }
            is QrPayload.Unknown -> showImportError(payload.reason)
        }
    }

    val qrImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { decodeQrFromUri(context, uri) }.getOrNull()
            }
            if (text == null) {
                showImportError(L10n.t("لم يُعثر على رمز QR صالح في الصورة المختارة."))
            } else {
                onQrText(text)
            }
        }
    }

    fun shareCurrentQr() {
        qrShare = when (vm.mode) {
            VpnMode.XRAY -> selectedXray?.let { L10n.t("مشاركة بروفايل Xray/TUIC") to it.link }
            VpnMode.OPENVPN -> null
            VpnMode.DNS_ONLY -> null
            VpnMode.SSH_TLS -> selectedSsh?.let { L10n.t("مشاركة بروفايل TLS/SSH") to it.toJson() }
        }
        if (qrShare == null) {
            showImportError(L10n.t("لا يوجد بروفايل مختار لمشاركته بـ QR في هذا الوضع."))
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (pendingSmartConnect) {
            pendingSmartConnect = false
            if (result.resultCode == Activity.RESULT_OK) vm.startSmartConnect()
        } else if (pendingFreeChain != null) {
            val chain = pendingFreeChain
            pendingFreeChain = null
            if (result.resultCode == Activity.RESULT_OK && chain != null) {
                vm.startFreeOpenVpnChain(chain)
            }
        } else if (result.resultCode == Activity.RESULT_OK) {
            when (vm.mode) {
                VpnMode.SSH_TLS -> selectedSsh?.let { vm.connectSsh(it) }
                VpnMode.XRAY -> selectedXray?.let { vm.connectXray(it) }
                VpnMode.OPENVPN -> selectedOpenVpn?.let { vm.connectOpenVpn(it) }
                VpnMode.DNS_ONLY -> vm.connectDnsOnly()
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* الإشعار اختياري لعمل النفق */ }

    fun startSshConnect(profile: SshProfile) {
        selectedSsh = profile
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val intent = vm.permissionIntent()
        if (intent != null) permissionLauncher.launch(intent) else vm.connectSsh(profile)
    }

    fun startXrayConnect(profile: XrayProfile) {
        selectedXray = profile
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val intent = vm.permissionIntent()
        if (intent != null) permissionLauncher.launch(intent) else vm.connectXray(profile)
    }

    fun startOpenVpnConnect(profile: OpenVpnProfile) {
        selectedOpenVpn = profile
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val intent = vm.permissionIntent()
        if (intent != null) permissionLauncher.launch(intent) else vm.connectOpenVpn(profile)
    }

    fun startSmartConnect() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val intent = vm.permissionIntent()
        if (intent != null) {
            pendingSmartConnect = true
            permissionLauncher.launch(intent)
        } else {
            vm.startSmartConnect()
        }
    }

    fun startDnsConnect() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val intent = vm.permissionIntent()
        if (intent != null) permissionLauncher.launch(intent) else vm.connectDnsOnly()
    }

    // زر اتصال/فصل بطاقة كل بروفايل في «بروفايلاتي»: اتصال مباشر
    // بذلك البروفايل من مكانه دون الرجوع للرئيسية، بنفس مسارات
    // الاتصال وإذن VPN، والضغط أثناء توصيل/اتصال نفس البروفايل يفصل
    fun toggleSshConnect(profile: SshProfile) {
        selectedSsh = profile
        if (vm.profileConnectState(VpnMode.SSH_TLS, profile.id) !=
            ProfileConnectState.DISCONNECTED
        ) {
            vm.disconnectSsh()
        } else {
            startSshConnect(profile)
        }
    }

    fun toggleXrayConnect(profile: XrayProfile) {
        selectedXray = profile
        if (vm.profileConnectState(VpnMode.XRAY, profile.id) !=
            ProfileConnectState.DISCONNECTED
        ) {
            vm.disconnectXray()
        } else {
            startXrayConnect(profile)
        }
    }

    fun toggleOpenVpnConnect(profile: OpenVpnProfile) {
        selectedOpenVpn = profile
        if (vm.profileConnectState(VpnMode.OPENVPN, profile.id) !=
            ProfileConnectState.DISCONNECTED
        ) {
            vm.disconnectOpenVpn()
        } else {
            startOpenVpnConnect(profile)
        }
    }

    /**
     * اتصال بسلسلة خوادم OpenVPN مجانية: المرشحات مؤقتة في
     * الذاكرة فقط ولا تُحفظ في «بروفايلاتي» — كان كل مرشح
     * يُحفظ قبل المحاولة فامتلأت القائمة بخوادم لم يضغطها
     * أحمد ولم تنجح. الناجح وحده يُحفظ مرة واحدة عند تأكيد
     * اتصاله (VpnViewModel). الموجود محفوظاً أصلاً بنفس
     * config يُستخدم كما هو بلا نسخة ثانية.
     */
    fun connectFreeOpenVpn(chain: List<OpenVpnProfile>) {
        if (chain.isEmpty()) return
        scope.launch {
            val targets = withContext(Dispatchers.IO) {
                val existing = openVpnStore.loadAll()
                chain.map { profile ->
                    existing.firstOrNull { it.config == profile.config }
                        ?: profile.also {
                            EphemeralProfiles.registerOpenVpn(it)
                        }
                }
            }
            selectedOpenVpn = targets.first()
            vm.switchMode(VpnMode.OPENVPN)
            homeTab = HomeTab.HOME
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                notificationPermissionLauncher.launch(
                    android.Manifest.permission.POST_NOTIFICATIONS
                )
            }
            val intent = vm.permissionIntent()
            if (intent != null) {
                pendingFreeChain = targets
                permissionLauncher.launch(intent)
            } else {
                vm.startFreeOpenVpnChain(targets)
            }
        }
    }

    /**
     * اتصال بخادم V2Ray حر: مؤقت في الذاكرة كـ OpenVPN،
     * ولا يُحفظ إلا إن نجح اتصاله فعلاً. الموجود بنفس
     * الرابط يُستخدم كما هو.
     */
    fun connectFreeXray(profile: XrayProfile) {
        val existing = xrayProfiles.firstOrNull { it.link == profile.link }
        val target = existing ?: profile.also {
            EphemeralProfiles.registerXray(it)
        }
        selectedXray = target
        vm.switchMode(VpnMode.XRAY)
        homeTab = HomeTab.HOME
        startXrayConnect(target)
    }

    val onOrbClick: () -> Unit = {
        Feedback.emit(context, FeedbackEvent.TAP)
        when {
            vm.smartProbing -> vm.disconnect()
            sshMode && sshActive -> vm.disconnectSsh()
            sshMode && selectedSsh != null -> startSshConnect(selectedSsh!!)
            sshMode -> {
                importMessage = L10n.t("أضف أو استورد بروفايل TLS/SSH الأول.")
                importIsError = true
            }
            xrayMode && xrayActive -> vm.disconnectXray()
            xrayMode && selectedXray != null -> startXrayConnect(selectedXray!!)
            xrayMode -> {
                importMessage = L10n.t("الصق رابط VMess/VLESS الأول.")
                importIsError = true
            }
            openVpnMode && openVpnActive -> vm.disconnectOpenVpn()
            openVpnMode && selectedOpenVpn != null -> startOpenVpnConnect(selectedOpenVpn!!)
            openVpnMode -> {
                importMessage = L10n.t("استورد ملف .ovpn الأول.")
                importIsError = true
            }
            dnsMode && dnsActive -> vm.disconnectDnsOnly()
            dnsMode -> startDnsConnect()
        }
    }

    // بروفايل حر نجح فحُفظ (أو تنظيف متراكم): إعادة تحميل القوائم
    LaunchedEffect(vm.profilesSavedVersion) {
        if (vm.profilesSavedVersion == 0) return@LaunchedEffect
        val ovpn = withContext(Dispatchers.IO) { openVpnStore.loadAll() }
        openVpnProfiles = ovpn
        selectedOpenVpn?.let { current ->
            selectedOpenVpn = ovpn.firstOrNull { it.id == current.id }
                ?: ovpn.firstOrNull { it.config == current.config }
                ?: current
        }
        val xray = withContext(Dispatchers.IO) { xrayStore.loadAll() }
        xrayProfiles = xray
        selectedXray?.let { current ->
            selectedXray = xray.firstOrNull { it.id == current.id }
                ?: xray.firstOrNull { it.link == current.link }
                ?: current
        }
    }

    // بصمات TOFU تحفظها الخدمة في بروفايل الاتصال نفسه فور تعلمها؛
    // هنا نعيد تحميل القائمة فقط لتعكس البصمة الجديدة في الواجهة
    LaunchedEffect(
        SshTunnelState.learnedHostKeyFingerprint,
        SshTunnelState.learnedTlsCertFingerprint
    ) {
        if (SshTunnelState.learnedHostKeyFingerprint != null ||
            SshTunnelState.learnedTlsCertFingerprint != null
        ) {
            val loaded = withContext(Dispatchers.IO) { sshStore.loadAll() }
            sshProfiles = loaded
            selectedSsh?.let { current ->
                selectedSsh = loaded.firstOrNull { it.id == current.id }
                    ?: current
            }
        }
    }

    // عيّنات الرسم البياني: نقطة كل ثانية من الأرقام الحقيقية
    LaunchedEffect(vm.displayDownBps) {
        downSamples = (downSamples + vm.displayDownBps.toFloat()).takeLast(42)
    }
    LaunchedEffect(vm.displayUpBps) {
        upSamples = (upSamples + vm.displayUpBps.toFloat()).takeLast(42)
    }

    // مؤقّت الجلسة
    LaunchedEffect(
        sshPhase, vm.sshConnectedSince,
        xrayPhase, vm.xrayConnectedSince,
        openVpnPhase, vm.openVpnConnectedSince,
        dnsPhase, vm.dnsOnlyConnectedSince, vm.mode
    ) {
        val timerMode = activeTunnel?.mode ?: vm.mode
        val since = when (timerMode) {
            VpnMode.SSH_TLS -> vm.sshConnectedSince
            VpnMode.XRAY -> vm.xrayConnectedSince
            VpnMode.OPENVPN -> vm.openVpnConnectedSince
            VpnMode.DNS_ONLY -> vm.dnsOnlyConnectedSince
        }
        val sessionActive = when (timerMode) {
            VpnMode.SSH_TLS -> sshPhase == SshPhase.CONNECTED
            VpnMode.XRAY -> xrayPhase == XrayPhase.CONNECTED
            VpnMode.OPENVPN -> openVpnPhase == OpenVpnPhase.CONNECTED
            VpnMode.DNS_ONLY ->
                dnsPhase == com.auravpn.app.dns.DnsOnlyPhase.CONNECTED
        }
        if (sessionActive) {
            while (true) {
                elapsed = System.currentTimeMillis() - since
                delay(1000L)
            }
        } else {
            elapsed = 0L
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(hero.backgroundBrush())
    ) {
        // توهج سماوي خفيف أعلى الشاشة
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(420.dp)
                .background(
                    Brush.radialGradient(
                        listOf(hero.primary.copy(alpha = 0.16f), Color.Transparent)
                    )
                )
        )
        androidx.compose.runtime.CompositionLocalProvider(
            LocalLayoutDirection provides if (L10n.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
            ) {
                Spacer(Modifier.height(10.dp))

                Header(
                    isDark = hero.isDark,
                    onToggleTheme = {
                        vm.updateThemeMode(
                            if (hero.isDark) ThemeMode.LIGHT else ThemeMode.DARK_AMOLED
                        )
                    },
                    onScanQr = { showQrScan = true },
                    shareRunning = ShareProxyState.running ||
                        ShareProxyState.suspended,
                    onShareComputer = {
                        settingsInitialGroup = "share"
                        showSettings = true
                    }
                )

                // مشاركة الكمبيوتر تبقى بعد إعادة الاتصال (اقتراح 3):
                // سقوط مؤقت يعلّقها (الخادم يقف فوراً) وتعود بنفس
                // بيانات الجلسة عند رجوع نفق مؤهل؛ الفصل اليدوي/
                // النهائي (wantsConnection=false) يوقفها نهائياً
                // ويمسح البيانات. لا تشغيل أبداً دون نفق VPN مؤهل
                // (لا DNS فقط ولا Split Tunneling).
                val shareTunnelEligible = connected &&
                    activeTunnel?.mode != null &&
                    activeTunnel.mode != VpnMode.DNS_ONLY &&
                    !vm.splitTunnel.isActive
                LaunchedEffect(connected, vm.wantsConnection, shareTunnelEligible) {
                    val settings = AppSettings(context)
                    ShareProxyState.configure(
                        autoRestart = settings.shareAutoRestart,
                        autoStopMinutes = settings.shareAutoStopMinutes
                    )
                    if (shareTunnelEligible) {
                        ShareProxyState.onTunnelRestored(tunnelEligible = true)
                    } else if (!connected) {
                        ShareProxyState.onTunnelLost(
                            finalDisconnect = !vm.wantsConnection
                        )
                    } else if (ShareProxyState.suspended) {
                        // متصل لكن غير مؤهل (DNS فقط/Split): تبقى معلّقة
                        ShareProxyState.onTunnelRestored(tunnelEligible = false)
                    }
                }
                // فحص دوري أثناء جلسة مشاركة: إيقاف تلقائي، مهلة
                // تعليق، وتغيّر عنوان LAN (إعادة ربط/تعليق)
                val shareSessionActive =
                    ShareProxyState.running || ShareProxyState.suspended
                LaunchedEffect(shareSessionActive, shareTunnelEligible) {
                    if (!shareSessionActive) return@LaunchedEffect
                    while (true) {
                        delay(5_000L)
                        ShareProxyState.periodicCheck(shareTunnelEligible)
                    }
                }

                // فحص الدولة تلقائياً بعد الاتصال/الفصل
                LaunchedEffect(connected) {
                    delay(1500)
                    vm.checkCountry(connected)
                }

                Spacer(Modifier.height(18.dp))

                Text(
                    text = when (homeTab) {
                        HomeTab.HOME -> L10n.t("الرئيسية")
                        HomeTab.FREE -> L10n.t("خوادم مجانية")
                        HomeTab.PROFILES -> L10n.t("بروفايلاتي")
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )

                Spacer(Modifier.height(14.dp))

                if (homeTab == HomeTab.HOME) {
                if (browsingOtherMode) {
                    ActiveTunnelBanner(
                        activeMode = activeTunnel!!.mode,
                        profileName = activeProfileName,
                        browsingMode = vm.mode,
                        onShowActive = { vm.switchMode(activeTunnel.mode) },
                        onDisconnect = { vm.disconnect() }
                    )
                    Spacer(Modifier.height(12.dp))
                }
                StatusBlock(
                    activeMode = activeTunnel?.mode,
                    connected = connected,
                    busy = busy,
                    elapsed = elapsed,
                    hasImported = when (vm.mode) {
                        VpnMode.SSH_TLS -> selectedSsh != null
                        VpnMode.XRAY -> selectedXray != null
                        VpnMode.OPENVPN -> selectedOpenVpn != null
                        VpnMode.DNS_ONLY -> true
                    },
                    mode = vm.mode,
                    sshPhase = sshPhase,
                    xrayPhase = xrayPhase,
                    openVpnPhase = openVpnPhase,
                    dnsPhase = dnsPhase
                )

                Spacer(Modifier.height(6.dp))

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    ConnectOrb(
                        state = when (vm.mode) {
                            VpnMode.SSH_TLS -> when (sshPhase) {
                                SshPhase.CONNECTED -> LinkState.UP
                                SshPhase.ERROR -> LinkState.ERROR
                                SshPhase.IDLE -> LinkState.IDLE
                                else -> LinkState.CONNECTING
                            }
                            VpnMode.XRAY -> when (xrayPhase) {
                                XrayPhase.CONNECTED -> LinkState.UP
                                XrayPhase.ERROR -> LinkState.ERROR
                                XrayPhase.IDLE -> LinkState.IDLE
                                else -> LinkState.CONNECTING
                            }
                            VpnMode.OPENVPN -> when (openVpnPhase) {
                                OpenVpnPhase.CONNECTED -> LinkState.UP
                                OpenVpnPhase.ERROR -> LinkState.ERROR
                                OpenVpnPhase.IDLE -> LinkState.IDLE
                                else -> LinkState.CONNECTING
                            }
                            VpnMode.DNS_ONLY -> when (dnsPhase) {
                                com.auravpn.app.dns.DnsOnlyPhase.CONNECTED ->
                                    LinkState.UP
                                com.auravpn.app.dns.DnsOnlyPhase.ERROR ->
                                    LinkState.ERROR
                                com.auravpn.app.dns.DnsOnlyPhase.IDLE ->
                                    LinkState.IDLE
                                else -> LinkState.CONNECTING
                            }
                        },
                        awaitingHandshake = false,
                        onClick = onOrbClick
                    )
                }

                Spacer(Modifier.height(18.dp))

                ExperienceAlertBanner(onClick = { showSettings = true })

                if (!dnsMode) SmartConnectCard(
                    enabled = vm.smartEnabled,
                    probing = vm.smartProbing,
                    active = vm.smartActive,
                    status = vm.smartStatus,
                    results = vm.smartResults,
                    currentKey = vm.smartCurrentKey,
                    onEnabledChange = { vm.updateSmartEnabled(it) },
                    onStart = { startSmartConnect() },
                    onStop = { vm.disconnect() }
                )

                Spacer(Modifier.height(12.dp))

                CurrentProfileCard(
                    mode = vm.mode,
                    profileName = when (vm.mode) {
                        VpnMode.SSH_TLS -> selectedSsh?.name
                        VpnMode.XRAY -> selectedXray?.name
                        VpnMode.OPENVPN -> selectedOpenVpn?.name
                        VpnMode.DNS_ONLY -> L10n.t("DNS فقط — بلا تغيير IP")
                                    },
                    onClick = { homeTab = HomeTab.PROFILES }
                )

                Spacer(Modifier.height(12.dp))

                }

                if (homeTab == HomeTab.HOME) {
                    Spacer(Modifier.height(12.dp))
                    CountryCard(
                        connected = connected,
                        status = vm.countryStatus,
                        before = vm.countryBefore,
                        now = vm.countryNow,
                        error = vm.countryError,
                        onCheck = { vm.checkCountry(connected) }
                    )
                }

                if (homeTab == HomeTab.FREE) {
                    FreeServersSection(
                        onConnectOpenVpn = { connectFreeOpenVpn(it) },
                        onConnectXray = { connectFreeXray(it) },
                        onAddSshManual = {
                            vm.switchMode(VpnMode.SSH_TLS)
                            homeTab = HomeTab.PROFILES
                            sshManualSignal++
                        },
                        autoProbeEnabled = activeTunnel == null,
                        onMessage = { message, isError ->
                            importMessage = message
                            importIsError = isError
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                }

                if (homeTab != HomeTab.PROFILES) {
                    importMessage?.let { message ->
                        HeroBanner(text = message, isError = importIsError)
                        Spacer(Modifier.height(12.dp))
                    }
                }

                if (homeTab == HomeTab.PROFILES) {
                Spacer(Modifier.height(12.dp))
                ModeSwitch(
                    mode = vm.mode,
                    activeMode = activeTunnel?.mode,
                    onModeChange = { vm.switchMode(it) }
                )
                if (browsingOtherMode) {
                    Spacer(Modifier.height(12.dp))
                    ActiveTunnelBanner(
                        activeMode = activeTunnel!!.mode,
                        profileName = activeProfileName,
                        browsingMode = vm.mode,
                        onShowActive = { vm.switchMode(activeTunnel.mode) },
                        onDisconnect = { vm.disconnect() }
                    )
                }
                Spacer(Modifier.height(14.dp))
                if (xrayMode) {
                    XraySection(
                        profiles = xrayProfiles,
                        selected = selectedXray,
                        phase = xrayPhase,
                        onProfilesChange = { list ->
                            xrayProfiles = list
                            if (selectedXray != null && list.none { it.id == selectedXray!!.id }) {
                                selectedXray = list.firstOrNull()
                            }
                        },
                        onSelect = {
                            selectedXray = it
                            vm.rememberSelection(VpnMode.XRAY, it.id)
                        },
                        connectStateFor = {
                            vm.profileConnectState(VpnMode.XRAY, it.id)
                        },
                        onConnectToggle = { toggleXrayConnect(it) },
                        onMessage = { message, isError ->
                            importMessage = message
                            importIsError = isError
                        }
                    )
                } else if (openVpnMode) {
                    OpenVpnSection(
                        profiles = openVpnProfiles,
                        selected = selectedOpenVpn,
                        phase = openVpnPhase,
                        onProfilesChange = { list ->
                            openVpnProfiles = list
                            if (selectedOpenVpn != null &&
                                list.none { it.id == selectedOpenVpn!!.id }
                            ) {
                                selectedOpenVpn = list.firstOrNull()
                            }
                        },
                        onSelect = {
                            selectedOpenVpn = it
                            vm.rememberSelection(VpnMode.OPENVPN, it.id)
                        },
                        connectStateFor = {
                            vm.profileConnectState(VpnMode.OPENVPN, it.id)
                        },
                        onConnectToggle = { toggleOpenVpnConnect(it) },
                        onMessage = { message, isError ->
                            importMessage = message
                            importIsError = isError
                        }
                    )
                } else if (dnsMode) {
                    DnsOnlySection(
                        provider = vm.dnsOnlyProvider,
                        customPrimary = vm.dnsOnlyCustomPrimary,
                        customSecondary = vm.dnsOnlyCustomSecondary,
                        onProviderChange = { vm.updateDnsOnlyProvider(it) },
                        onCustomDnsChange = { primary, secondary ->
                            vm.updateDnsOnlyCustomDns(primary, secondary)
                        }
                    )
                } else {
                    SshSection(
                        manualSignal = sshManualSignal,
                        profiles = sshProfiles,
                        selected = selectedSsh,
                        phase = sshPhase,
                        onProfilesChange = { list ->
                            sshProfiles = list
                            if (selectedSsh != null && list.none { it.id == selectedSsh!!.id }) {
                                selectedSsh = list.firstOrNull()
                            }
                        },
                        onSelect = {
                            selectedSsh = it
                            vm.rememberSelection(VpnMode.SSH_TLS, it.id)
                        },
                        connectStateFor = {
                            vm.profileConnectState(VpnMode.SSH_TLS, it.id)
                        },
                        onConnectToggle = { toggleSshConnect(it) },
                        onMessage = { message, isError ->
                            importMessage = message
                            importIsError = isError
                        }
                    )
                }

                importMessage?.let { message ->
                    Spacer(Modifier.height(10.dp))
                    HeroBanner(text = message, isError = importIsError)
                }

                Spacer(Modifier.height(12.dp))

                }

                if (homeTab == HomeTab.HOME) {
                Spacer(Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SpeedCard(
                        label = L10n.t("تنزيل"),
                        reading = formatSpeed(vm.displayDownBps),
                        samples = downSamples,
                        color = hero.connected,
                        icon = Icons.Rounded.ArrowDownward,
                        modifier = Modifier.weight(1f)
                    )
                    SpeedCard(
                        label = L10n.t("رفع"),
                        reading = formatSpeed(vm.displayUpBps),
                        samples = upSamples,
                        color = hero.primary,
                        icon = Icons.Rounded.ArrowUpward,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(12.dp))

                SessionStrip(
                    connected = when (vm.mode) {
                        VpnMode.SSH_TLS -> sshPhase == SshPhase.CONNECTED
                        VpnMode.XRAY -> xrayPhase == XrayPhase.CONNECTED
                        VpnMode.OPENVPN -> openVpnPhase == OpenVpnPhase.CONNECTED
                        VpnMode.DNS_ONLY ->
                            dnsPhase == com.auravpn.app.dns.DnsOnlyPhase.CONNECTED
                                },
                    elapsed = elapsed,
                    total = vm.displayTotalRx + vm.displayTotalTx,
                    protocol = when (vm.mode) {
                        VpnMode.SSH_TLS -> "TLS/SSH"
                        VpnMode.XRAY -> "Xray"
                        VpnMode.OPENVPN -> "OpenVPN"
                        VpnMode.DNS_ONLY -> "DNS"
                    }
                )

                Spacer(Modifier.height(12.dp))

                Spacer(Modifier.height(12.dp))

                HomeLogCard(
                    logLines = vm.logLines,
                    onClearLog = { vm.clearLog() },
                    onCopied = {
                        importMessage = L10n.t("تم نسخ السجل المنقّى.")
                        importIsError = false
                    }
                )

                }

                (when (vm.mode) {
                    VpnMode.SSH_TLS -> vm.sshError
                    VpnMode.XRAY -> vm.xrayError
                    VpnMode.OPENVPN -> vm.openVpnError
                    VpnMode.DNS_ONLY -> vm.dnsOnlyError
                })?.let { message ->
                    Spacer(Modifier.height(10.dp))
                    HeroBanner(text = message, isError = true)
                }

                Spacer(Modifier.height(110.dp))
            }
        }

        // شريط تنقل Material 3 سفلي: الرئيسية، خوادم مجانية، بروفايلاتي، الإعدادات
        CompositionLocalProvider(
            LocalLayoutDirection provides if (L10n.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            NavigationBar(
                modifier = Modifier.align(Alignment.BottomCenter),
                containerColor = hero.surfaceHi
            ) {
                NavigationBarItem(
                    selected = homeTab == HomeTab.HOME && !showSettings,
                    onClick = { homeTab = HomeTab.HOME },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text(L10n.t("الرئيسية"), maxLines = 1) }
                )
                NavigationBarItem(
                    selected = homeTab == HomeTab.FREE && !showSettings,
                    onClick = { homeTab = HomeTab.FREE },
                    icon = { Icon(Icons.Rounded.Public, contentDescription = null) },
                    label = { Text(L10n.t("خوادم مجانية"), maxLines = 1) }
                )
                NavigationBarItem(
                    selected = homeTab == HomeTab.PROFILES && !showSettings,
                    onClick = { homeTab = HomeTab.PROFILES },
                    icon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                    label = { Text(L10n.t("بروفايلاتي"), maxLines = 1) }
                )
                NavigationBarItem(
                    selected = showSettings,
                    onClick = { settingsInitialGroup = null; showSettings = true },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    label = { Text(L10n.t("الإعدادات"), maxLines = 1) }
                )
            }
        }
    }

    if (showSettings) {
        SettingsScreen(
            themeMode = vm.themeMode,
            onThemeModeChange = { vm.updateThemeMode(it) },
            autoReconnect = vm.autoReconnect,
            onAutoReconnectChange = { vm.updateAutoReconnect(it) },
            feedback = vm.feedback,
            onFeedbackChange = { vm.updateFeedback(it) },
            autoConnectOnLaunch = vm.autoConnectOnLaunch,
            onAutoConnectOnLaunchChange = { vm.updateAutoConnectOnLaunch(it) },
            autoConnectOnBoot = vm.autoConnectOnBoot,
            onAutoConnectOnBootChange = { vm.updateAutoConnectOnBoot(it) },
            dnsProvider = vm.dnsProvider,
            onDnsProviderChange = { vm.updateDnsProvider(it) },
            customDnsPrimary = vm.customDnsPrimary,
            customDnsSecondary = vm.customDnsSecondary,
            onCustomDnsChange = { primary, secondary ->
                vm.updateCustomDns(primary, secondary)
            },
            mtuMode = vm.mtuMode,
            onMtuModeChange = { vm.updateMtuMode(it) },
            customMtu = vm.customMtu,
            onCustomMtuChange = { vm.updateCustomMtu(it) },
            splitTunnel = vm.splitTunnel,
            onSplitTunnelChange = { vm.updateSplitTunnel(it) },
            reconnectStatus = vm.reconnectStatus,
            canShareQr = when (vm.mode) {
                VpnMode.XRAY -> selectedXray != null
                VpnMode.OPENVPN -> false
                VpnMode.DNS_ONLY -> false
                VpnMode.SSH_TLS -> selectedSsh != null
            },
            ipCheckStatus = vm.ipCheckStatus,
            ipCheckResult = vm.ipCheckResult,
            onFetchIp = { vm.fetchCurrentIp() },
            countryStatus = vm.countryStatus,
            countryBefore = vm.countryBefore,
            countryNow = vm.countryNow,
            countryError = vm.countryError,
            onCheckCountry = { vm.checkCountry(connected) },
            pingStatus = vm.pingStatus,
            pingResult = vm.pingResult,
            pingTargetLabel = pingTargetLabel,
            onPing = { vm.pingSelectedProfile() },
            logLines = vm.logLines,
            onClearLog = { vm.clearLog() },
            onScanQr = { showQrScan = true },
            onImportQrImage = { qrImageLauncher.launch("image/*") },
            onShareQr = { shareCurrentQr() },
            onBackupRestored = { restoredSettings ->
                // تطبيق إعدادات النسخة عبر دوال الـ ViewModel: حفظ فوري
                // وإعادة اتصال عند تغيّر DNS/MTU/Split أثناء اتصال قائم
                restoredSettings?.let { restored ->
                    vm.updateThemeMode(restored.themeMode)
                    vm.updateAutoReconnect(restored.autoReconnect)
                    vm.updateAutoConnectOnLaunch(restored.autoConnectOnLaunch)
                    vm.updateAutoConnectOnBoot(restored.autoConnectOnBoot)
                    vm.updateCustomDns(
                        restored.customDnsPrimary, restored.customDnsSecondary
                    )
                    vm.updateDnsProvider(restored.dnsProvider)
                    vm.updateCustomMtu(restored.customMtu)
                    vm.updateMtuMode(restored.mtuMode)
                    vm.updateSplitTunnel(restored.splitTunnel)
                    vm.updateBatterySaver(restored.batterySaver)
                    vm.updateFeedback(restored.feedback)
                    vm.updateDnsOnlyCustomDns(
                        restored.dnsOnlyCustomPrimary,
                        restored.dnsOnlyCustomSecondary
                    )
                    vm.updateDnsOnlyProvider(restored.dnsOnlyProvider)
                    com.auravpn.app.data.AppSettings(context).shizukuPack =
                        restored.shizukuPack
                    if (restored.language != vm.language) {
                        vm.updateLanguage(restored.language)
                        (context as? android.app.Activity)?.recreate()
                    }
                }
                sshProfiles = sshStore.loadAll()
                if (selectedSsh == null ||
                    sshProfiles.none { it.id == selectedSsh!!.id }
                ) {
                    selectedSsh = sshProfiles.firstOrNull()
                }
                xrayProfiles = xrayStore.loadAll()
                if (selectedXray == null ||
                    xrayProfiles.none { it.id == selectedXray!!.id }
                ) {
                    selectedXray = xrayProfiles.firstOrNull()
                }
            },
            updateController = updateController,
            language = vm.language,
            onLanguageChange = { code ->
                vm.updateLanguage(code)
                (context as? android.app.Activity)?.recreate()
            },
            batterySaver = vm.batterySaver,
            onBatterySaverChange = { vm.updateBatterySaver(it) },
            tunnelConnected = vm.connectedConfirmed,
            shareSplitActive = vm.splitTunnel.isActive,
            shareDnsOnly = dnsMode,
            onDisconnectTunnel = { vm.disconnect() },
            onProfilesChanged = {
                sshProfiles = sshStore.loadAll()
                if (selectedSsh == null ||
                    sshProfiles.none { it.id == selectedSsh!!.id }
                ) {
                    selectedSsh = sshProfiles.firstOrNull()
                }
                xrayProfiles = xrayStore.loadAll()
                if (selectedXray == null ||
                    xrayProfiles.none { it.id == selectedXray!!.id }
                ) {
                    selectedXray = xrayProfiles.firstOrNull()
                }
                openVpnProfiles = openVpnStore.loadAll()
                if (selectedOpenVpn == null ||
                    openVpnProfiles.none { it.id == selectedOpenVpn!!.id }
                ) {
                    selectedOpenVpn = openVpnProfiles.firstOrNull()
                }
            },
            initialGroup = settingsInitialGroup,
            onClose = { showSettings = false; settingsInitialGroup = null }
        )
    }

    if (showSplit) {
        SplitTunnelDialog(
            initial = vm.splitTunnel,
            onDismiss = { showSplit = false },
            onSave = { config ->
                showSplit = false
                val reconnected = vm.updateSplitTunnel(config)
                importMessage = if (reconnected) {
                    L10n.t("تم حفظ Split Tunneling — جاري إعادة الاتصال لتطبيقه.")
                } else {
                    L10n.t("تم حفظ إعدادات Split Tunneling، وستسري عند الاتصال التالي.")
                }
                importIsError = false
            }
        )
    }

    if (showQrScan) {
        QrScanDialog(
            onDismiss = { showQrScan = false },
            onScanned = { text -> onQrText(text) }
        )
    }

    qrShare?.let { (title, payload) ->
        QrShareDialog(title = title, payload = payload, onDismiss = { qrShare = null })
    }

    // حوار رمز تحقق OpenVPN ‏(2FA): يظهر وقت الاتصال فقط،
    // والرمز يُسلَّم للمحرك مرة واحدة ولا يُحفظ ولا يُسجَّل
    OpenVpnChallengeState.prompt?.let { challengePrompt ->
        var code by remember(challengePrompt) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { OpenVpnChallengeState.cancel() },
            containerColor = hero.surface,
            title = {
                Text(
                    L10n.t("رمز التحقق (2FA)"),
                    color = hero.textHi
                )
            },
            text = {
                Column {
                    Text(
                        challengePrompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.textHi
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        L10n.t("الرمز يُستخدم مرة واحدة لإكمال هذا الاتصال، ولا يُحفظ ولا يُسجَّل."),
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.take(64) },
                        singleLine = true,
                        label = { Text(L10n.t("رمز التحقق")) },
                        visualTransformation = if (OpenVpnChallengeState.echo) {
                            androidx.compose.ui.text.input.VisualTransformation.None
                        } else {
                            androidx.compose.ui.text.input.PasswordVisualTransformation()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val entered = code
                        code = ""
                        OpenVpnChallengeState.submit(entered)
                    },
                    enabled = code.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    )
                ) { Text(L10n.t("إرسال الرمز")) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { OpenVpnChallengeState.cancel() }
                ) { Text(L10n.t("إلغاء"), color = hero.textLo) }
            }
        )
    }

    // حوار التحديث المتاح ورسائل نتيجة الفحص اليدوي
    UpdateDialogs(updateController)
}

private const val MAX_CONFIG_BYTES = 512 * 1024

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

@Composable
private fun Header(
    isDark: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onScanQr: () -> Unit = {},
    shareRunning: Boolean = false,
    onShareComputer: () -> Unit = {}
) {
    val hero = LocalHeroColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(hero.heroBrush()),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.Bolt,
                contentDescription = null,
                tint = hero.onPrimary,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                text = "HERO VPN",
                style = MaterialTheme.typography.labelSmall,
                color = hero.textLo
            )
            Text(
                text = L10n.t("اتصال آمن وسريع"),
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi
            )
        }
        Spacer(Modifier.weight(1f))
        // تبديل سريع فاتح/داكن AMOLED دون فتح الإعدادات
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(hero.surface)
                .border(1.dp, hero.line, CircleShape)
                .clickable { onToggleTheme() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                contentDescription = if (isDark) {
                    L10n.t("التبديل إلى المظهر الفاتح")
                } else {
                    L10n.t("التبديل إلى المظهر الداكن AMOLED")
                },
                tint = hero.gold,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        // اختصار مشاركة الكمبيوتر: يفتح قسمها المستقل في
        // الإعدادات (يبقى مكانه هناك كما هو)، ونقطة خضراء
        // وإطار ملوّن إن كانت المشاركة شغالة فعلاً
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(hero.surface)
                .border(
                    1.dp,
                    if (shareRunning) hero.connected else hero.line,
                    CircleShape
                )
                .clickable { onShareComputer() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.Computer,
                contentDescription = if (shareRunning) {
                    L10n.t("المشاركة شغالة")
                } else {
                    L10n.t("مشاركة الاتصال مع كمبيوتر")
                },
                tint = if (shareRunning) hero.connected else hero.textLo,
                modifier = Modifier.size(18.dp)
            )
            if (shareRunning) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 6.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(hero.connected)
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(hero.surface)
                .border(1.dp, hero.line, CircleShape)
                .clickable { onScanQr() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.QrCodeScanner,
                contentDescription = L10n.t("مسح QR لاستيراد بروفايل"),
                tint = hero.textLo,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * شريط يظهر أثناء تصفح وضع آخر بينما نفق قائم: يسمّي الوضع
 * والبروفايل المتصلين فعلياً، ويوضح أن الاتصال ببروفايل من
 * الوضع المتصفَّح سيبدّل النفق، مع زر لعرض الوضع النشط وزر فصل.
 */
@Composable
private fun ActiveTunnelBanner(
    activeMode: VpnMode,
    profileName: String?,
    browsingMode: VpnMode,
    onShowActive: () -> Unit,
    onDisconnect: () -> Unit
) {
    val hero = LocalHeroColors.current
    fun label(m: VpnMode) = when (m) {
        VpnMode.SSH_TLS -> "TLS/SSH"
        VpnMode.XRAY -> "Xray"
        VpnMode.OPENVPN -> "OpenVPN"
        VpnMode.DNS_ONLY -> "DNS"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(hero.connected.copy(alpha = 0.12f))
            .border(1.dp, hero.connected.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = L10n.t("متصل فعلياً بـ ${label(activeMode)}"),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        profileName?.let { name ->
            Text(
                text = name,
                style = MaterialTheme.typography.titleLarge,
                color = hero.textHi,
                fontWeight = FontWeight.Bold,
                maxLines = 2
            )
        }
        Text(
            text = L10n.t("أنت تتصفح ${label(browsingMode)}؛ التصفح لا يفصل النفق، ") +
                L10n.t("والاتصال ببروفايل من هنا سيبدّل الاتصال إليه."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onShowActive,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) { Text(L10n.t("عرض الوضع المتصل"), maxLines = 1) }
            Spacer(Modifier.width(10.dp))
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.danger)
            ) { Text(L10n.t("فصل الاتصال"), maxLines = 1) }
        }
    }
}

@Composable
private fun StatusBlock(
    activeMode: VpnMode? = null,
    connected: Boolean,
    busy: Boolean,
    elapsed: Long,
    hasImported: Boolean,
    mode: VpnMode = VpnMode.SSH_TLS,
    sshPhase: SshPhase = SshPhase.IDLE,
    xrayPhase: XrayPhase = XrayPhase.IDLE,
    openVpnPhase: OpenVpnPhase = OpenVpnPhase.IDLE,
    dnsPhase: com.auravpn.app.dns.DnsOnlyPhase =
        com.auravpn.app.dns.DnsOnlyPhase.IDLE
) {
    val hero = LocalHeroColors.current
    // نصوص «متصل» تصف النفق النشط فعلياً لا الوضع المتصفَّح
    val shownMode = if (connected && activeMode != null) activeMode else mode
    val sshMode = shownMode == VpnMode.SSH_TLS
    val xrayMode = shownMode == VpnMode.XRAY
    val openVpnMode = shownMode == VpnMode.OPENVPN
    val dnsMode = shownMode == VpnMode.DNS_ONLY
    val pillColor = when {
        connected -> hero.connected
        busy -> hero.gold
        else -> hero.textLo
    }
    val pillText = when {
        connected && dnsMode -> L10n.t("DNS فقط يعمل — IP لم يتغير")
        connected -> L10n.t("متصل — الترافيك مشفّر")
        sshMode && busy -> when (sshPhase) {
            SshPhase.CONNECTING_TCP -> L10n.t("اتصال TCP بالسيرفر…")
            SshPhase.TLS_HANDSHAKE -> "TLS handshake…"
            SshPhase.SSH_AUTH -> L10n.t("مصادقة SSH…")
            SshPhase.STARTING_TUNNEL -> L10n.t("تشغيل النفق…")
            else -> L10n.t("جاري الاتصال…")
        }
        xrayMode && busy -> when (xrayPhase) {
            XrayPhase.STARTING_CORE -> L10n.t("بدء النواة…")
            XrayPhase.CHECKING -> L10n.t("فحص الاتصال بالسيرفر…")
            XrayPhase.STARTING_TUNNEL -> L10n.t("تشغيل النفق…")
            else -> L10n.t("جاري الاتصال…")
        }
        openVpnMode && busy -> when (openVpnPhase) {
            OpenVpnPhase.CONNECTING -> L10n.t("اتصال بسيرفر OpenVPN…")
            OpenVpnPhase.AUTHENTICATING -> L10n.t("مصادقة OpenVPN…")
            OpenVpnPhase.STARTING_TUNNEL -> L10n.t("تشغيل النفق…")
            else -> L10n.t("جاري الاتصال…")
        }
        dnsMode && busy -> L10n.t("فحص خادم DNS…")
        busy -> L10n.t("جاري إنشاء النفق…")
        else -> L10n.t("غير متصل")
    }
    val title = when {
        connected && dnsMode -> L10n.t("DNS يعمل")
        connected -> L10n.t("أنت محمي")
        busy -> L10n.t("لحظات…")
        else -> L10n.t("اتصال بضغطة")
    }
    val subtitle = when {
        connected && sshMode -> formatDuration(elapsed) + L10n.t(" · نفق TLS/SSH قائم")
        connected && xrayMode -> formatDuration(elapsed) + L10n.t(" · نفق Xray/TUIC قائم")
        connected && openVpnMode -> formatDuration(elapsed) + L10n.t(" · نفق OpenVPN قائم")
        connected && dnsMode ->
            formatDuration(elapsed) + L10n.t(" · DNS فقط، من غير VPN")
        connected -> formatDuration(elapsed)
        busy -> L10n.t("نبني النفق ونفحص الاستجابة")
        hasImported && (sshMode || xrayMode || openVpnMode) -> L10n.t("اضغط الزر للاتصال بالبروفايل المختار")
        sshMode -> L10n.t("أضف بروفايل TLS/SSH الأول، وبعدين اضغط الزر للاتصال")
        xrayMode -> L10n.t("الصق رابط VMess/VLESS/Hysteria2/TUIC الأول، وبعدين اضغط الزر للاتصال")
        openVpnMode -> L10n.t("استورد ملف .ovpn الأول، وبعدين اضغط الزر للاتصال")
        dnsMode -> L10n.t("اختر خادم DNS ثم اضغط الزر للتشغيل — IP لن يتغير")
        else -> L10n.t("أضف بروفايلاً الأول، وبعدين اضغط الزر للاتصال")
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StatusPill(text = pillText, color = pillColor)
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            color = hero.textHi,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo,
            textAlign = TextAlign.Center,
            fontWeight = if (connected) FontWeight.Medium else FontWeight.Normal,
            fontSize = if (connected) 17.sp else 12.sp
        )
    }
}

@Composable
private fun SessionStrip(connected: Boolean, elapsed: Long, total: Long, protocol: String = "TLS/SSH") {
    val hero = LocalHeroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(hero.surface)
            .border(1.dp, hero.line, RoundedCornerShape(24.dp))
            .padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        InfoItem(L10n.t("المدة"), if (connected) formatDuration(elapsed) else "--:--")
        InfoItem(L10n.t("الترافيك"), if (connected) formatBytes(total) else "0 MB")
        InfoItem(L10n.t("البروتوكول"), protocol)
    }
}

@Composable
private fun InfoItem(label: String, value: String) {
    val hero = LocalHeroColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = hero.textHi
        )
    }
}


@Composable
private fun ModeSwitch(mode: VpnMode, activeMode: VpnMode? = null, onModeChange: (VpnMode) -> Unit) {
    val hero = LocalHeroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(hero.surfaceHi)
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        listOf(
            VpnMode.SSH_TLS to "TLS/SSH",
            VpnMode.XRAY to "Xray",
            VpnMode.OPENVPN to "OpenVPN",
            VpnMode.DNS_ONLY to "DNS"
        ).forEach { (value, label) ->
            val active = mode == value
            val segmentColor by animateColorAsState(
                targetValue = if (active) hero.primary else Color.Transparent,
                animationSpec = tween(durationMillis = 300),
                label = "modeSegment"
            )
            val labelColor by animateColorAsState(
                targetValue = if (active) hero.onPrimary else hero.textLo,
                animationSpec = tween(durationMillis = 300),
                label = "modeLabel"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(segmentColor)
                    .clickable { onModeChange(value) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 12.sp,
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(Modifier.height(3.dp))
                    // نقطة ذهبية = وضع النفق النشط فعلياً، حتى أثناء
                    // تصفح وضع آخر (المختار مميز بخلفية الزر)
                    Box(
                        Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(
                                if (value == activeMode) hero.gold
                                else Color.Transparent
                            )
                    )
                }
            }
        }
    }
}


/**
 * بطاقة الاتصال الذكي في الشاشة الرئيسية: مفتاح تشغيل/إيقاف، زر بدء
 * يختبر بروفايلات المستخدم عبر الأوضاع ويتصل بالأفضل، حالة الجلسة،
 * ونتائج الاختبار (اسم البروفايل ونوعه وزمنه فقط — دون أي عناوين).
 */
@Composable
private fun SmartConnectCard(
    enabled: Boolean,
    probing: Boolean,
    active: Boolean,
    status: String?,
    results: List<SmartProbeResult>,
    currentKey: String?,
    onEnabledChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val hero = LocalHeroColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(hero.surface)
            .border(
                width = 1.dp,
                color = if (active) hero.primary.copy(alpha = 0.55f) else hero.line,
                shape = RoundedCornerShape(24.dp)
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(hero.gold.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    tint = hero.gold,
                    modifier = Modifier.size(21.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = L10n.t("الاتصال الذكي"),
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi
                )
                Text(
                    text = L10n.t("يختبر بروفايلاتك عبر كل الأوضاع، يتصل بالأسرع، ") +
                        L10n.t("ويبدّل تلقائياً للتالي عند الفشل أو سقوط النفق"),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = enabled, onCheckedChange = onEnabledChange)
        }

        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onStart,
                enabled = enabled && !probing,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                if (probing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(17.dp),
                        color = hero.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(L10n.t("جاري اختبار البروفايلات…"), maxLines = 1, softWrap = false)
                } else {
                    Icon(
                        Icons.Rounded.Bolt,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (active) L10n.t("إعادة الاختبار والاتصال بالأفضل") else L10n.t("اتصال ذكي"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            if (probing) {
                OutlinedButton(
                    onClick = onStop,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.danger)
                ) {
                    Text(L10n.t("إلغاء"), maxLines = 1, softWrap = false)
                }
            }
        }

        status?.let { text ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(hero.primary.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }

        if (results.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            // مطوية افتراضياً بطلب أحمد: البروفايل الشغال/المختار
            // فقط ظاهر ومعلَّم، وبقية المفحوصين (خصوصاً من لا
            // يعمل) مخفيون داخل الطية حتى لا تأخذ القائمة مكاناً
            var expanded by remember { mutableStateOf(false) }
            val current = results.firstOrNull {
                it.candidate.key == currentKey
            } ?: results.first()
            val visible = if (expanded) results else listOf(current)
            visible.forEach { result ->
                val index = results.indexOf(result)
                val isCurrent = result.candidate.key == currentKey
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isCurrent) hero.connected.copy(alpha = 0.12f)
                            else hero.surfaceHi
                        )
                        .border(
                            width = if (isCurrent) 1.5.dp else 0.dp,
                            color = if (isCurrent) hero.connected
                            else Color.Transparent,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (index == 0) hero.gold else hero.textLo
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        // اسم البروفايل واضح كاملاً: سطران عند
                        // الحاجة بدل قصّ يخفي معناه
                        Text(
                            text = result.candidate.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = hero.textHi,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2
                        )
                        Text(
                            text = result.candidate.kind.label +
                                if (isCurrent) {
                                    L10n.t(" · الشغال الآن")
                                } else if (index == 0) {
                                    L10n.t(" · الأفضل")
                                } else {
                                    ""
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isCurrent) hero.connected
                            else hero.textLo,
                            fontWeight = if (isCurrent) FontWeight.Bold
                            else FontWeight.Normal
                        )
                    }
                    if (isCurrent) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = L10n.t("المرشح الحالي"),
                            tint = hero.connected,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = SmartConnect.latencyLabel(result),
                        style = MaterialTheme.typography.bodyMedium,
                        color = when {
                            result.latencyMs != null -> hero.connected
                            result.candidate.probeable -> hero.danger
                            else -> hero.textLo
                        }
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            if (results.size > 1) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (expanded) {
                            L10n.t("طي القائمة — إظهار الشغال فقط")
                        } else {
                            L10n.t("عرض كل البروفايلات ونتائج الفحص (${results.size})")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.primary,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess
                        else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = hero.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

/** تبويبات التنقل السفلي Material 3: الرئيسية، خوادم مجانية، بروفايلاتي. */
private enum class HomeTab { HOME, FREE, PROFILES }

/** بطاقة الخادم/البروفايل الحالي في الرئيسية؛ ضغطة تفتح «بروفايلاتي». */
@Composable
private fun CurrentProfileCard(
    mode: VpnMode,
    profileName: String?,
    onClick: () -> Unit
) {
    val hero = LocalHeroColors.current
    val modeLabel = when (mode) {
        VpnMode.SSH_TLS -> "TLS/SSH"
        VpnMode.XRAY -> "Xray"
        VpnMode.OPENVPN -> "OpenVPN"
        VpnMode.DNS_ONLY -> "DNS"
    }
    HeroCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    L10n.t("البروفايل الحالي"),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    profileName ?: L10n.t("لا يوجد بروفايل مختار — اضغط للاختيار أو الاستيراد"),
                    style = MaterialTheme.typography.titleLarge,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(hero.primary.copy(alpha = 0.14f))
                    .border(1.dp, hero.primary.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    modeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.primary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/**
 * بطاقة سجل الاتصال في الرئيسية (1.13.1): مختصرة مطوية تعرض أحدث
 * السطور المنقّاة، وتتوسع لعرض المزيد مع نسخ/مسح. السجل الكامل
 * وفحوص التشخيص تبقى في الإعدادات.
 */
@Composable
private fun HomeLogCard(
    logLines: List<String>,
    onClearLog: () -> Unit,
    onCopied: () -> Unit
) {
    val hero = LocalHeroColors.current
    val clipboard = LocalClipboardManager.current
    var expanded by remember { mutableStateOf(false) }
    val sanitized = remember(logLines) { sanitizeLog(logLines) }
    val shown = if (expanded) sanitized.takeLast(30) else sanitized.takeLast(3)

    HeroCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
        ) {
            Text(
                L10n.t("سجل الاتصال"),
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Icon(
                if (expanded) Icons.Rounded.ExpandLess
                else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = hero.textLo,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (expanded) {
                        Modifier
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                    } else {
                        Modifier
                    }
                )
                .clip(RoundedCornerShape(14.dp))
                .background(hero.surfaceHi.copy(alpha = 0.6f))
                .border(1.dp, hero.line, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = if (shown.isEmpty()) {
                    L10n.t("لا يوجد سجل بعد. اتصل بأي وضع وسيظهر تقدم الاتصال هنا.")
                } else {
                    shown.joinToString("\n")
                },
                style = MaterialTheme.typography.bodySmall.copy(
                    textDirection = TextDirection.Ltr
                ),
                color = hero.textLo
            )
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(
                            AnnotatedString(ConnectionLogCore.exportText(logLines))
                        )
                        onCopied()
                    },
                    enabled = sanitized.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = hero.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(L10n.t("نسخ"), color = hero.textHi, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onClearLog,
                    enabled = sanitized.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        Icons.Rounded.DeleteSweep,
                        contentDescription = null,
                        tint = hero.danger,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(L10n.t("مسح"), color = hero.danger, maxLines = 1)
                }
            }
        }
    }
}

/** بطاقة الدولة الحالية: قبل/بعد الاتصال، لمعرفة أن النفق يعمل. */
@Composable
private fun CountryCard(
    connected: Boolean,
    status: DiagnosticStatus,
    before: Diagnostics.CountryInfo?,
    now: Diagnostics.CountryInfo?,
    error: String?,
    onCheck: () -> Unit
) {
    val hero = LocalHeroColors.current
    HeroCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    L10n.t("دولتي الآن"),
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        status == DiagnosticStatus.RUNNING ->
                            L10n.t("جاري فحص الدولة…")
                        now != null && now.countryCode.isNotEmpty() ->
                            "${flagEmoji(now.countryCode)} ${now.displayCountry}" +
                                (if (now.city.isNotEmpty()) " · ${now.city}" else "") +
                                "\nIP: ${now.ip}"
                        now != null -> "IP: ${now.ip}"
                        error != null -> error
                        else -> L10n.t("اضغط لمعرفة دولتك وIP الظاهر الآن")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (connected && now != null) {
                        hero.connected
                    } else {
                        hero.textLo
                    }
                )
                if (before != null && now != null &&
                    before.countryCode.isNotEmpty() &&
                    now.countryCode.isNotEmpty()
                ) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (before.countryCode != now.countryCode) {
                            L10n.t("تغيّرت الدولة: ${before.displayCountry} ← ${now.displayCountry} — النفق يعمل ✓")
                        } else if (connected) {
                            L10n.t("الدولة لم تتغير عن قبل الاتصال (${before.displayCountry}) — تأكد أن الخادم في دولة أخرى وأن التطبيق غير مستثنى بـ Split Tunneling")
                        } else {
                            L10n.t("قبل الاتصال: ${before.displayCountry}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (before.countryCode != now.countryCode) {
                            hero.connected
                        } else {
                            hero.gold
                        }
                    )
                }
                now?.provider?.takeIf { it.isNotEmpty() }?.let { provider ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        provider,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = onCheck,
                enabled = status != DiagnosticStatus.RUNNING,
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(L10n.t("اعرف دولتي الآن"), maxLines = 1)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            L10n.t("الفحص يطلب خدمة خارجية (ipapi.co) لعرض الـ IP الظاهر فقط، دون أي بيانات اعتماد. إن كان التطبيق مستثنى بـ Split Tunneling فالنتيجة هي IP شبكتك الحقيقي."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
    }
}
