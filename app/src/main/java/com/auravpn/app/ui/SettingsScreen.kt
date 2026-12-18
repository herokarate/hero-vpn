package com.auravpn.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.auravpn.app.data.readBytesBounded
import com.auravpn.app.data.BackupCrypto
import com.auravpn.app.data.DnsProvider
import com.auravpn.app.data.MtuMode
import com.auravpn.app.data.MTU_MAX
import com.auravpn.app.data.MTU_MIN
import com.auravpn.app.data.SplitMode
import com.auravpn.app.data.SplitTunnelConfig
import com.auravpn.app.data.isValidIpv4
import com.auravpn.app.data.AppSettings
import com.auravpn.app.proxy.ShareProxyState
import com.auravpn.app.vpn.DiagnosticStatus
import com.auravpn.app.vpn.Diagnostics
import com.auravpn.app.vpn.NetworkKind
import com.auravpn.app.vpn.NetworkRulesConfig
import com.auravpn.app.vpn.NetworkRulesMonitor
import com.auravpn.app.vpn.TunnelControl
import com.auravpn.app.vpn.TunnelUiState
import com.auravpn.app.vpn.normalizeSsid
import com.auravpn.app.data.FeedbackSettings
import com.auravpn.app.data.ThemeMode
import com.auravpn.app.data.VibrationStrength
import com.auravpn.app.vpn.Feedback
import com.auravpn.app.data.ConnectionLogCore
import com.auravpn.app.data.flagEmoji
import com.auravpn.app.data.sanitizeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * شاشة إعدادات Hero VPN الكاملة.
 *
 * الشاشة لا تحفظ شيئاً بنفسها: القيم ودوال التحديث تأتي من VpnViewModel
 * عبر ConnectScreen، وكل تغيير يُحفظ فوراً في AppSettings ويُطبق (المظهر
 * فوراً، وDNS/MTU/Split بإعادة اتصال عند الحاجة). أدوات QR تأتي من
 * ConnectScreen لأنه صاحب البروفايلات المختارة.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    autoReconnect: Boolean,
    onAutoReconnectChange: (Boolean) -> Unit,
    feedback: FeedbackSettings = FeedbackSettings(),
    onFeedbackChange: (FeedbackSettings) -> Unit = {},
    autoConnectOnLaunch: Boolean,
    onAutoConnectOnLaunchChange: (Boolean) -> Unit,
    autoConnectOnBoot: Boolean,
    onAutoConnectOnBootChange: (Boolean) -> Unit,
    dnsProvider: DnsProvider,
    onDnsProviderChange: (DnsProvider) -> Boolean,
    customDnsPrimary: String,
    customDnsSecondary: String,
    onCustomDnsChange: (String, String) -> Boolean,
    mtuMode: MtuMode,
    onMtuModeChange: (MtuMode) -> Boolean,
    customMtu: Int,
    onCustomMtuChange: (Int) -> Boolean,
    splitTunnel: SplitTunnelConfig,
    onSplitTunnelChange: (SplitTunnelConfig) -> Boolean,
    reconnectStatus: String?,
    canShareQr: Boolean,
    ipCheckStatus: DiagnosticStatus,
    ipCheckResult: String?,
    onFetchIp: () -> Unit,
    countryStatus: DiagnosticStatus = DiagnosticStatus.IDLE,
    countryBefore: Diagnostics.CountryInfo? = null,
    countryNow: Diagnostics.CountryInfo? = null,
    countryError: String? = null,
    onCheckCountry: () -> Unit = {},
    pingStatus: DiagnosticStatus,
    pingResult: String?,
    pingTargetLabel: String?,
    onPing: () -> Unit,
    logLines: List<String>,
    onClearLog: () -> Unit,
    onScanQr: () -> Unit,
    onImportQrImage: () -> Unit,
    onShareQr: () -> Unit,
    onBackupRestored: (BackupManager.SettingsSnapshot?) -> Unit,
    updateController: UpdateController,
    language: String = "system",
    onLanguageChange: (String) -> Unit = {},
    batterySaver: Boolean = false,
    onBatterySaverChange: (Boolean) -> Unit = {},
    tunnelConnected: Boolean = false,
    shareSplitActive: Boolean = false,
    shareDnsOnly: Boolean = false,
    onDisconnectTunnel: () -> Unit = {},
    onProfilesChanged: () -> Unit = {},
    initialGroup: String? = null,
    onClose: () -> Unit
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var showSplit by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    var showExportPassword by remember { mutableStateOf(false) }
    var showImportPassword by remember { mutableStateOf(false) }
    var backupBusy by remember { mutableStateOf(false) }
    var pendingExportPassword by remember { mutableStateOf<CharArray?>(null) }
    var pendingImportBytes by remember { mutableStateOf<ByteArray?>(null) }
    var settingsQuery by remember { mutableStateOf("") }
    val groupExpanded = remember {
        mutableStateMapOf<String, Boolean>().apply {
            initialGroup?.let { put(it, true) }
        }
    }
    val initialGroupRequester = remember {
        androidx.compose.foundation.relocation.BringIntoViewRequester()
    }
    LaunchedEffect(initialGroup) {
        if (initialGroup != null) {
            kotlinx.coroutines.delay(350)
            runCatching { initialGroupRequester.bringIntoView() }
        }
    }

    BackHandler { onClose() }

    // ---- النسخة الاحتياطية عبر SAF ----
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val password = pendingExportPassword
        pendingExportPassword = null
        if (uri == null || password == null) {
            password?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        backupBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val json = BackupManager.buildJson(context)
                    val encrypted = BackupCrypto.encrypt(
                        json.toByteArray(Charsets.UTF_8), password
                    )
                    context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        out.write(encrypted)
                    } ?: throw IllegalStateException("unwritable")
                }
                notice = L10n.t("تم تصدير النسخة الاحتياطية المشفرة. احفظ كلمة المرور في مكان آمن؛ ") +
                    L10n.t("بدونها لا يمكن استعادة النسخة.") to false
            } catch (e: Exception) {
                notice = L10n.t("تعذر تصدير النسخة الاحتياطية. حاول تاني.") to true
            } finally {
                password.fill('\u0000')
                backupBusy = false
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupBusy = true
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.readBytesBounded(MAX_BACKUP_BYTES)
                    } ?: throw IllegalStateException("unreadable")
                }
                require(bytes.size in 1..MAX_BACKUP_BYTES) { "bad size" }
                pendingImportBytes = bytes
                showImportPassword = true
            } catch (e: Exception) {
                notice = L10n.t("تعذر قراءة ملف النسخة الاحتياطية المختار.") to true
            } finally {
                backupBusy = false
            }
        }
    }

    fun restoreBackup(password: CharArray) {
        val bytes = pendingImportBytes
        pendingImportBytes = null
        if (bytes == null) {
            password.fill('\u0000')
            return
        }
        backupBusy = true
        scope.launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    val plain = BackupCrypto.decrypt(bytes, password)
                    BackupManager.restore(context, plain.toString(Charsets.UTF_8))
                }
                onBackupRestored(restored.settings)
                notice = buildString {
                    append(L10n.t("تمت الاستعادة: "))
                    append(L10n.t("${restored.sshCount} بروفايل TLS/SSH، "))
                    append(L10n.t("${restored.xrayCount} بروفايل Xray/TUIC، "))
                    append(L10n.t("${restored.openVpnCount} بروفايل OpenVPN"))
                    append(L10n.t(". البروفايلات دُمجت مع الموجود دون حذف."))
                } to false
            } catch (e: IllegalArgumentException) {
                notice = (e.message ?: L10n.t("ملف النسخة الاحتياطية غير صالح.")) to true
            } catch (e: Exception) {
                notice = L10n.t("تعذر فك النسخة الاحتياطية — تأكد من كلمة المرور ومن الملف.") to true
            } finally {
                password.fill('\u0000')
                backupBusy = false
            }
        }
    }

    val shizukuBadge = when (
        com.auravpn.app.shizuku.ShizukuManager.state(context)
    ) {
        com.auravpn.app.shizuku.ShizukuState.READY ->
            L10n.t("جاهز")
        com.auravpn.app.shizuku.ShizukuState.NOT_INSTALLED ->
            L10n.t("غير مثبّت")
        com.auravpn.app.shizuku.ShizukuState.NOT_RUNNING ->
            L10n.t("غير مشغّل")
        com.auravpn.app.shizuku.ShizukuState.NO_PERMISSION ->
            L10n.t("بانتظار الصلاحية")
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(hero.backgroundBrush())
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides if (L10n.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
            ) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(hero.surface)
                            .border(1.dp, hero.line, CircleShape)
                            .clickable { onClose() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = L10n.t("رجوع"),
                            tint = hero.textHi,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = L10n.t("الإعدادات"),
                            style = MaterialTheme.typography.titleLarge,
                            color = hero.textHi
                        )
                        Text(
                            text = "Hero VPN " + remember {
                                runCatching {
                                    context.packageManager
                                        .getPackageInfo(context.packageName, 0)
                                        .versionName
                                }.getOrNull().orEmpty()
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = hero.textLo
                        )
                    }
                }

                notice?.let { (message, isError) ->
                    Spacer(Modifier.height(14.dp))
                    HeroBanner(text = message, isError = isError)
                }

                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = settingsQuery,
                    onValueChange = { settingsQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(L10n.t("ابحث في الإعدادات…"), color = hero.textLo)
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            tint = hero.textLo
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(50),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = hero.primary,
                        unfocusedBorderColor = hero.line,
                        focusedTextColor = hero.textHi,
                        unfocusedTextColor = hero.textHi,
                        cursorColor = hero.primary
                    )
                )

                // أقسام رئيسية مرتبة حسب الاستخدام، بعنوان ووصف
                // يوضحان المحتوى قبل الفتح؛ Shizuku مستقل تماماً

                SettingsGroup(
                    info = settingsGroup("connection"),
                    icon = Icons.Rounded.Bolt,
                    bringIntoViewRequester =
                        if (initialGroup == "connection") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    ConnectionSection(
                        autoReconnect = autoReconnect,
                        onAutoReconnectChange = onAutoReconnectChange,
                        autoConnectOnLaunch = autoConnectOnLaunch,
                        onAutoConnectOnLaunchChange = onAutoConnectOnLaunchChange,
                        autoConnectOnBoot = autoConnectOnBoot,
                        onAutoConnectOnBootChange = onAutoConnectOnBootChange,
                        reconnectStatus = reconnectStatus
                    )
                    Spacer(Modifier.height(12.dp))
                    BatterySaverSection(
                        enabled = batterySaver,
                        onChange = onBatterySaverChange
                    )
                }

                SettingsGroup(
                    info = settingsGroup("network"),
                    icon = Icons.Rounded.Dns,
                    bringIntoViewRequester =
                        if (initialGroup == "network") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    NetworkSection(
                        dnsProvider = dnsProvider,
                        onDnsProviderChange = onDnsProviderChange,
                        customDnsPrimary = customDnsPrimary,
                        customDnsSecondary = customDnsSecondary,
                        onCustomDnsChange = onCustomDnsChange,
                        mtuMode = mtuMode,
                        onMtuModeChange = onMtuModeChange,
                        customMtu = customMtu,
                        onCustomMtuChange = onCustomMtuChange,
                        splitTunnel = splitTunnel,
                        onSplitClick = { showSplit = true },
                        onNotice = { message, isError -> notice = message to isError }
                    )
                    Spacer(Modifier.height(12.dp))
                    NetworkRulesSection(
                        onNotice = { message, isError -> notice = message to isError }
                    )
                }

                // مشاركة الكمبيوتر قسم مستقل بعنوانه (طلب أحمد)،
                // لا داخل مجموعة أخرى
                SettingsGroup(
                    info = settingsGroup("share"),
                    icon = Icons.Rounded.Computer,
                    bringIntoViewRequester =
                        if (initialGroup == "share") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    ShareProxySection(
                        connected = tunnelConnected,
                        splitActive = shareSplitActive,
                        dnsOnly = shareDnsOnly
                    )
                }

                SettingsGroup(
                    info = settingsGroup("appearance"),
                    icon = Icons.Rounded.Palette,
                    bringIntoViewRequester =
                        if (initialGroup == "appearance") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    AppearanceSection(
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange
                    )
                    Spacer(Modifier.height(12.dp))
                    LanguageSection(
                        language = language,
                        onLanguageChange = onLanguageChange
                    )
                }

                SettingsGroup(
                    info = settingsGroup("feedback"),
                    icon = Icons.Rounded.Vibration,
                    bringIntoViewRequester =
                        if (initialGroup == "feedback") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    FeedbackSection(
                        feedback = feedback,
                        onFeedbackChange = onFeedbackChange
                    )
                }

                SettingsGroup(
                    info = settingsGroup("tools"),
                    icon = Icons.Rounded.QrCode2,
                    bringIntoViewRequester =
                        if (initialGroup == "tools") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    ExperienceSections(
                        onNotice = { message, isError ->
                            notice = message to isError
                        },
                        onDisconnectTunnel = onDisconnectTunnel,
                        onProfilesChanged = onProfilesChanged
                    )
                    Spacer(Modifier.height(12.dp))
                    QrToolsSection(
                        canShareQr = canShareQr,
                        onScanQr = onScanQr,
                        onImportQrImage = onImportQrImage,
                        onShareQr = onShareQr
                    )
                }

                SettingsGroup(
                    info = settingsGroup("security"),
                    icon = Icons.Rounded.Shield,
                    bringIntoViewRequester =
                        if (initialGroup == "security") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    AppLockSection(
                        onNotice = { message, isError -> notice = message to isError }
                    )
                    Spacer(Modifier.height(12.dp))
                    SecuritySection(
                        backupBusy = backupBusy,
                        onExportBackup = { showExportPassword = true },
                        onImportBackup = { importLauncher.launch(arrayOf("*/*")) }
                    )
                }

                SettingsGroup(
                    info = settingsGroup("shizuku"),
                    icon = Icons.Rounded.Terminal,
                    badge = shizukuBadge,
                    bringIntoViewRequester =
                        if (initialGroup == "shizuku") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    ShizukuSection(
                        onNotice = { message, isError -> notice = message to isError }
                    )
                }

                SettingsGroup(
                    info = settingsGroup("diagnostics"),
                    icon = Icons.Rounded.Speed,
                    bringIntoViewRequester =
                        if (initialGroup == "diagnostics") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    DiagnosticsSection(
                        ipCheckStatus = ipCheckStatus,
                        ipCheckResult = ipCheckResult,
                        onFetchIp = onFetchIp,
                        countryStatus = countryStatus,
                        countryBefore = countryBefore,
                        countryNow = countryNow,
                        countryError = countryError,
                        onCheckCountry = onCheckCountry,
                        pingStatus = pingStatus,
                        pingResult = pingResult,
                        pingTargetLabel = pingTargetLabel,
                        onPing = onPing,
                        logLines = logLines,
                        onClearLog = onClearLog,
                        onCopyLog = { text ->
                            clipboard.setText(AnnotatedString(text))
                            notice = L10n.t("تم نسخ السجل المنقّى.") to false
                        },
                        onShareLog = { text ->
                            shareText(context, L10n.t("سجل Hero VPN"), text)
                        },
                        tunnelConnected = tunnelConnected,
                        onCopyReport = { text ->
                            clipboard.setText(AnnotatedString(text))
                            notice = L10n.t("تم نسخ تقرير التشخيص المنقّى.") to false
                        },
                        onShareReport = { text ->
                            shareText(context, L10n.t("تقرير تشخيص Hero VPN"), text)
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                    SpeedTestSection(connected = tunnelConnected)
                    Spacer(Modifier.height(12.dp))
                    UsageSection()
                }

                SettingsGroup(
                    info = settingsGroup("about"),
                    icon = Icons.Rounded.Info,
                    bringIntoViewRequester =
                        if (initialGroup == "about") initialGroupRequester else null,
                    query = settingsQuery,
                    expandedState = groupExpanded
                ) {
                    UpdateSettingsSection(updateController)
                    Spacer(Modifier.height(12.dp))
                    AboutSection(
                        onLicenses = { showLicenses = true },
                        onPrivacy = { showPrivacy = true }
                    )
                }


                if (settingsQuery.isNotBlank() &&
                    !anySettingsGroupMatches(settingsQuery)
                ) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = L10n.t("لا توجد إعدادات مطابقة لبحثك."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.textLo
                    )
                }

                Spacer(Modifier.height(28.dp))
            }
        }
    }

    if (showSplit) {
        SplitTunnelDialog(
            initial = splitTunnel,
            onDismiss = { showSplit = false },
            onSave = { config ->
                showSplit = false
                val reconnected = onSplitTunnelChange(config)
                notice = if (reconnected) {
                    L10n.t("تم حفظ Split Tunneling — جاري إعادة الاتصال لتطبيقه.")
                } else {
                    L10n.t("تم حفظ إعدادات Split Tunneling، وستسري عند الاتصال التالي.")
                } to false
            }
        )
    }

    if (showExportPassword) {
        BackupPasswordDialog(
            title = L10n.t("تصدير نسخة احتياطية مشفرة"),
            confirmLabel = L10n.t("اختيار مكان الحفظ"),
            requireConfirm = true,
            onDismiss = { showExportPassword = false },
            onConfirm = { password ->
                showExportPassword = false
                pendingExportPassword = password
                exportLauncher.launch(BackupManager.SUGGESTED_FILE_NAME)
            }
        )
    }

    if (showImportPassword) {
        BackupPasswordDialog(
            title = L10n.t("استيراد نسخة احتياطية"),
            confirmLabel = L10n.t("فك واستعادة"),
            requireConfirm = false,
            onDismiss = {
                showImportPassword = false
                pendingImportBytes = null
            },
            onConfirm = { password ->
                showImportPassword = false
                restoreBackup(password)
            }
        )
    }

    if (showLicenses) {
        val notices = remember {
            runCatching {
                context.assets.open("NOTICES.txt").bufferedReader().readText()
            }.getOrDefault(L10n.t("تعذر قراءة ملف التراخيص."))
        }
        InfoDialog(
            title = L10n.t("تراخيص المكتبات"),
            body = notices,
            ltr = true,
            onDismiss = { showLicenses = false }
        )
    }

    if (showPrivacy) {
        InfoDialog(
            title = L10n.t("الخصوصية باختصار"),
            body = PRIVACY_TEXT,
            ltr = false,
            onDismiss = { showPrivacy = false }
        )
    }
}

private const val MAX_BACKUP_BYTES = 8 * 1024 * 1024

private val PRIVACY_TEXT = """
Hero VPN لا يطلب حساباً ولا يجمع تحليلات، ولا يرسل بياناتك لأي خادم تابع لنا.

• البروفايلات والـ configs محفوظة مشفرة على جهازك فقط (AES-GCM بمفتاح Android Keystore)، ولا تظهر كلمات المرور أو المفاتيح في السجلات.
• حركة مرورك تمر عبر السيرفر الذي اخترته أنت (سيرفرك أو حسابك لدى مزود آخر)، وسياسة ذلك السيرفر هي ما ينطبق عليها.
• مزود DNS الذي تختاره يرى استعلامات أسماء المواقع اللازمة للتصفح؛ اختر مزوداً تثق به.
• فحص IP الحالي لا يعمل إلا بضغطتك، ويرسل طلباً واحداً لخدمة ipify لعرض عنوانك كما تراه. فحص تسريب IP/DNS بضغطتك أيضاً، ويضيف سؤال DNS ‏whoami عاماً لعرض الـ resolver الظاهر؛ لا تُرسَل أي بيانات اعتماد لأي منهما.
• إذن الموقع لا يُطلب إلا إن فعّلت شبكات Wi-Fi موثوقة بالاسم، لأن أندرويد لا يكشف اسم الشبكة (SSID) بدونه. لا يُستخدم لتتبع موقعك، ولا يُحفظ إلا أسماء الشبكات التي تضيفها أنت.
• النسخة الاحتياطية تحتوي بيانات اعتماد بروفايلاتك، لكنها مشفرة بكلمة مرورك ولا يستطيع التطبيق فكها بدونها. عامل ملفها وكلمة مرورها كأسرار.
• رمز QR للمشاركة يحتوي بيانات اعتماد البروفايل كاملة؛ لا تشاركه إلا مع من تثق به.
• فحص التحديثات يرسل طلباً عاماً واحداً إلى GitHub عند فتح التطبيق (مرة كل 24 ساعة كحد أقصى) لمعرفة أحدث إصدار، دون أي بيانات عنك أو عن بروفايلاتك. يمكنك إيقافه من الإعدادات ← التحديثات.
""".trimIndent()

private fun shareText(context: Context, title: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, title))
    }
}

// ---------------------------------------------------------------------------
// أقسام الشاشة
// ---------------------------------------------------------------------------

@Composable
private fun AppearanceSection(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit
) {
    val hero = LocalHeroColors.current
    SectionCard(title = L10n.t("المظهر"), icon = Icons.Rounded.Palette) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(hero.surfaceHi.copy(alpha = 0.6f))
                .border(1.dp, hero.line, RoundedCornerShape(16.dp))
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            listOf(
                ThemeMode.SYSTEM to "Material You",
                ThemeMode.LIGHT to L10n.t("فاتح"),
                ThemeMode.DARK_AMOLED to L10n.t("داكن AMOLED")
            ).forEach { (mode, label) ->
                val active = themeMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) hero.primary else hero.surface.copy(alpha = 0f))
                        .clickable { onThemeModeChange(mode) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (active) hero.onPrimary else hero.textLo,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = L10n.t("الداكن أسود صافي #000000 لشاشات AMOLED. التغيير يُحفظ ويُطبق فوراً، ") +
                L10n.t("ويمكن التبديل السريع بين الفاتح والداكن من الشاشة الرئيسية."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
    }
}

@Composable
private fun ConnectionSection(
    autoReconnect: Boolean,
    onAutoReconnectChange: (Boolean) -> Unit,
    autoConnectOnLaunch: Boolean,
    onAutoConnectOnLaunchChange: (Boolean) -> Unit,
    autoConnectOnBoot: Boolean,
    onAutoConnectOnBootChange: (Boolean) -> Unit,
    reconnectStatus: String?
) {
    val hero = LocalHeroColors.current
    SectionCard(title = L10n.t("الاتصال"), icon = Icons.Rounded.Bolt) {
        ToggleRow(
            icon = Icons.Rounded.RestartAlt,
            title = L10n.t("إعادة الاتصال التلقائية"),
            subtitle = L10n.t("عند تغيّر الشبكة أو سقوط النفق، بحد أقصى 6 محاولات، ") +
                L10n.t("وتُلغى فوراً عند الفصل اليدوي"),
            checked = autoReconnect,
            onCheckedChange = onAutoReconnectChange
        )
        reconnectStatus?.let { status ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = hero.connected,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(hero.connected.copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.PowerSettingsNew,
            title = L10n.t("الاتصال عند فتح التطبيق"),
            subtitle = L10n.t("يتصل تلقائياً بالبروفايل المختار في الوضع الحالي عند فتح ") +
                L10n.t("التطبيق، بشرط أن يكون إذن VPN ممنوحاً من قبل"),
            checked = autoConnectOnLaunch,
            onCheckedChange = onAutoConnectOnLaunchChange
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.RestartAlt,
            title = L10n.t("الاتصال عند إقلاع الجهاز"),
            subtitle = L10n.t("يحاول الاتصال بعد إعادة تشغيل الجهاز. قيد Android: لا يمكن ") +
                L10n.t("بدء VPN بعد الإقلاع دون إذن VPN سابق، والأضمن تفعيل Always-on VPN ") +
                L10n.t("من إعدادات النظام (قسم الأمان)؛ بدونها قد يحتاج الأمر فتح التطبيق ") +
                L10n.t("مرة بعد الإقلاع"),
            checked = autoConnectOnBoot,
            onCheckedChange = onAutoConnectOnBootChange
        )
    }
}

/**
 * قسم الأصوات والاهتزاز: تفاعل ملموس يؤكد الأحداث المهمة دون
 * النظر للشاشة. مفاتيح منفصلة لكل مجموعة، وقوة اهتزاز عامة
 * بثلاث درجات مع معاينة فورية عند تغييرها. الأصوات تحترم
 * صامت/اهتزاز الهاتف دائماً؛ الاهتزاز يبقى في وضع الاهتزاز
 * ولا يحدث إن أوقفته من هنا.
 */
@Composable
private fun FeedbackSection(
    feedback: FeedbackSettings,
    onFeedbackChange: (FeedbackSettings) -> Unit
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    SectionCard(title = L10n.t("الأصوات والاهتزاز"), icon = Icons.Rounded.Vibration) {
        ToggleRow(
            icon = Icons.Rounded.VolumeUp,
            title = L10n.t("أصوات الاتصال والفصل"),
            subtitle = L10n.t("نغمة قصيرة عند نجاح الاتصال وأخرى عند الفصل النهائي، ") +
                L10n.t("وتحترم وضع الصامت أو الاهتزاز في الهاتف."),
            checked = feedback.connectionSounds,
            onCheckedChange = {
                onFeedbackChange(feedback.copy(connectionSounds = it))
            }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.Vibration,
            title = L10n.t("اهتزاز الاتصال والفصل"),
            subtitle = L10n.t("اهتزاز مميز عند نجاح الاتصال وعند الفصل النهائي، ") +
                L10n.t("لا مع إعادة المحاولات أو السقوط المؤقت."),
            checked = feedback.connectionVibration,
            onCheckedChange = {
                onFeedbackChange(feedback.copy(connectionVibration = it))
            }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.Delete,
            title = L10n.t("صوت واهتزاز الحذف والاسترجاع"),
            subtitle = L10n.t("صوت حذف معروف عند تأكيد حذف بروفايل، ") +
                L10n.t("وصوت ناعم مختلف عند استرجاعه بالتراجع."),
            checked = feedback.deleteFeedback,
            onCheckedChange = {
                onFeedbackChange(feedback.copy(deleteFeedback = it))
            }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.Computer,
            title = L10n.t("صوت واهتزاز مشاركة الكمبيوتر"),
            subtitle = L10n.t("عند تشغيل المشاركة وإيقافها النهائي، ") +
                L10n.t("لا عند تعليقها المؤقت أو عودتها بعد إعادة الاتصال."),
            checked = feedback.shareFeedback,
            onCheckedChange = {
                onFeedbackChange(feedback.copy(shareFeedback = it))
            }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.TouchApp,
            title = L10n.t("نبضات اللمس الخفيفة"),
            subtitle = L10n.t("نبضة خفيفة عند ضغط زر الاتصال، وعند نجاح ") +
                L10n.t("استيراد QR أو حفظ بروفايل، وتنبيه عند فشل نهائي."),
            checked = feedback.touchFeedback,
            onCheckedChange = {
                onFeedbackChange(feedback.copy(touchFeedback = it))
            }
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = L10n.t("قوة الاهتزاز"),
            style = MaterialTheme.typography.titleSmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = L10n.t("تطبق على كل اهتزاز التطبيق. اضغط درجة لمعاينتها فوراً."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                VibrationStrength.LIGHT to L10n.t("خفيف"),
                VibrationStrength.MEDIUM to L10n.t("متوسط"),
                VibrationStrength.STRONG to L10n.t("قوي")
            ).forEach { (strength, label) ->
                FilterChip(
                    selected = feedback.vibrationStrength == strength,
                    onClick = {
                        onFeedbackChange(
                            feedback.copy(vibrationStrength = strength)
                        )
                        Feedback.previewVibration(context, strength)
                    },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/**
 * قواعد الشبكة: اتصال تلقائي على بيانات الموبايل أو Wi-Fi غير موثوق،
 * وعدم اتصال/فصل على Wi-Fi موثوق بالاسم. القسم يدير حالته بنفسه عبر
 * AppSettings وNetworkRulesMonitor حتى لا يتغير توقيع SettingsScreen
 * الذي تستدعيه ConnectScreen.
 *
 * قيد SSID: أندرويد الحديث لا يكشف اسم شبكة Wi-Fi إلا بإذن موقع دقيق
 * مع تشغيل خدمات الموقع، فلا يُطلب الإذن إلا عند الحاجة، ويمكن كتابة
 * الاسم يدوياً؛ لكن التعرف على الشبكة لاحقاً يظل محتاجاً الإذن، وبدونه
 * تُعامل كل Wi-Fi كغير موثوقة (اتصال احتياطي، ولا فصل أبداً).
 */
@Composable
private fun NetworkRulesSection(onNotice: (String, Boolean) -> Unit) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val settings = remember { AppSettings(context) }
    var config by remember { mutableStateOf(settings.networkRules) }
    var newSsid by remember { mutableStateOf("") }
    var ssidError by remember { mutableStateOf<String?>(null) }
    var locationGranted by remember {
        mutableStateOf(NetworkRulesMonitor.hasLocationPermission(context))
    }
    var snapshot by remember {
        mutableStateOf(NetworkRulesMonitor.currentSnapshot(context))
    }

    fun save(updated: NetworkRulesConfig) {
        config = updated.sanitized()
        settings.networkRules = config
        if (config.isEnabled) {
            NetworkRulesMonitor.start(context)
            NetworkRulesMonitor.evaluateNow(context)
        } else {
            NetworkRulesMonitor.stop(context)
        }
        snapshot = NetworkRulesMonitor.currentSnapshot(context)
    }

    fun addTrusted(raw: String) {
        val ssid = normalizeSsid(raw)
        when {
            ssid == null -> ssidError = L10n.t("أدخل اسم شبكة Wi-Fi صحيحاً.")
            ssid.length > 32 -> ssidError = L10n.t("اسم الشبكة أطول من 32 حرفاً.")
            ssid in config.trustedSsids ->
                ssidError = L10n.t("هذه الشبكة موجودة أصلاً في الموثوقة.")
            config.trustedSsids.size >= 20 ->
                ssidError = L10n.t("وصلت للحد الأقصى (20 شبكة موثوقة).")
            else -> {
                ssidError = null
                newSsid = ""
                save(config.copy(trustedSsids = config.trustedSsids + ssid))
                onNotice(L10n.t("أُضيفت «$ssid» إلى شبكات Wi-Fi الموثوقة."), false)
            }
        }
    }

    val rulesScope = rememberCoroutineScope()

    fun addCurrentWifi() {
        val ssid = NetworkRulesMonitor.currentWifiSsid(context)
        if (ssid != null) {
            addTrusted(ssid)
        } else if (com.auravpn.app.shizuku.ShizukuManager.isReady(context)) {
            // بديل Shizuku: قراءة الاسم بصلاحية shell دون إذن موقع
            rulesScope.launch {
                val viaShizuku =
                    com.auravpn.app.shizuku.ShizukuManager.wifiSsid(context)
                if (viaShizuku != null) {
                    addTrusted(viaShizuku)
                } else {
                    onNotice(
                        L10n.t("تعذر قراءة اسم الشبكة الحالية حتى عبر Shizuku. ") +
                            L10n.t("تأكد أنك متصل بـ Wi-Fi أو اكتب الاسم يدوياً."),
                        true
                    )
                }
            }
        } else {
            onNotice(
                L10n.t("تعذر قراءة اسم الشبكة الحالية. تأكد أنك متصل بـ Wi-Fi، ") +
                    L10n.t("وأن إذن الموقع ممنوح وخدمات الموقع مشغّلة، أو اكتب ") +
                    L10n.t("الاسم يدوياً بالأسفل."),
                true
            )
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        locationGranted = granted
        snapshot = NetworkRulesMonitor.currentSnapshot(context)
        if (granted) {
            addCurrentWifi()
        } else {
            onNotice(
                L10n.t("بدون إذن الموقع لا يستطيع أندرويد إخبار التطبيق باسم ") +
                    L10n.t("شبكة Wi-Fi، فستُعامل كل الشبكات كغير موثوقة. يمكنك ") +
                    L10n.t("كتابة الاسم يدوياً، لكن التعرف عليه لاحقاً يحتاج الإذن."),
                true
            )
        }
    }

    // إيقاظ المراقب عند فتح الإعدادات إن كانت القواعد مفعّلة
    LaunchedEffect(Unit) {
        if (config.isEnabled) NetworkRulesMonitor.start(context)
        snapshot = NetworkRulesMonitor.currentSnapshot(context)
    }

    SectionCard(title = L10n.t("قواعد الشبكة"), icon = Icons.Rounded.Wifi) {
        Text(
            text = L10n.t("الشبكة الحالية: ") + when (snapshot.kind) {
                NetworkKind.WIFI ->
                    "Wi-Fi" + (snapshot.ssid?.let { " «$it»" }
                        ?: L10n.t(" (الاسم غير معروف — يحتاج إذن موقع)"))
                NetworkKind.CELLULAR -> L10n.t("بيانات موبايل")
                NetworkKind.ETHERNET -> L10n.t("Ethernet (لا قاعدة لها)")
                NetworkKind.OTHER -> L10n.t("أخرى (لا قاعدة لها)")
                NetworkKind.NONE -> L10n.t("لا شبكة")
            },
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.SignalCellularAlt,
            title = L10n.t("اتصال تلقائي على بيانات الموبايل"),
            subtitle = L10n.t("يتصل بآخر بروفايل عند الانتقال لبيانات الموبايل. ") +
                L10n.t("الفصل اليدوي على الشبكة نفسها لا يُلغى حتى تتغير الشبكة"),
            checked = config.autoConnectOnCellular,
            onCheckedChange = { save(config.copy(autoConnectOnCellular = it)) }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.WifiOff,
            title = L10n.t("اتصال تلقائي على Wi-Fi غير موثوق"),
            subtitle = L10n.t("أي Wi-Fi ليست في قائمة الموثوقة بالأسفل. إن تعذر ") +
                L10n.t("معرفة الاسم (بلا إذن موقع) تُعامل كغير موثوقة احتياطاً"),
            checked = config.autoConnectOnUntrustedWifi,
            onCheckedChange = {
                save(config.copy(autoConnectOnUntrustedWifi = it))
            }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.Home,
            title = L10n.t("فصل على Wi-Fi موثوق"),
            subtitle = L10n.t("عند الوصول لشبكة موثوقة: لا اتصال تلقائي أبداً، ") +
                L10n.t("ويُفصل النفق القائم إن فعّلت هذا الخيار"),
            checked = config.disconnectOnTrustedWifi,
            onCheckedChange = {
                save(config.copy(disconnectOnTrustedWifi = it))
            }
        )

        Spacer(Modifier.height(16.dp))
        Text(
            text = L10n.t("شبكات Wi-Fi الموثوقة"),
            style = MaterialTheme.typography.titleSmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = L10n.t("قيد أندرويد: اسم الشبكة (SSID) لا يظهر للتطبيقات إلا ") +
                L10n.t("بإذن موقع دقيق مع تشغيل خدمات الموقع — لا لتتبعك، بل ") +
                L10n.t("لأن الاسم قد يكشف مكانك. لن يُطلب الإذن إلا بضغطك زر ") +
                L10n.t("«الشبكة الحالية»، ويمكنك كتابة الاسم يدوياً بدلاً من ذلك؛ ") +
                L10n.t("لكن التعرف على الشبكة عند الوصول إليها يظل محتاجاً الإذن، ") +
                L10n.t("وبدونه لن تُفصل على شبكة موثوقة أبداً."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        if (config.trustedSsids.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = L10n.t("لا شبكات موثوقة بعد."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        } else {
            config.trustedSsids.forEach { ssid ->
                Spacer(Modifier.height(8.dp))
                ActionRow(
                    icon = Icons.Rounded.Wifi,
                    title = ssid,
                    subtitle = L10n.t("شبكة موثوقة — لا اتصال تلقائي عليها"),
                    actionLabel = L10n.t("حذف"),
                    onClick = {
                        save(config.copy(trustedSsids = config.trustedSsids - ssid))
                    }
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsTextField(
            value = newSsid,
            onValueChange = { newSsid = it; ssidError = null },
            label = L10n.t("اسم شبكة موثوقة (SSID) — كتابة يدوية")
        )
        ssidError?.let { message ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = hero.danger
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { addTrusted(newSsid) },
                modifier = Modifier.weight(1f).height(48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) { Text(L10n.t("إضافة يدوياً"), maxLines = 1) }
            OutlinedButton(
                onClick = {
                    if (locationGranted ||
                        com.auravpn.app.shizuku.ShizukuManager.isReady(context)
                    ) {
                        addCurrentWifi()
                    } else {
                        locationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                    }
                },
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = hero.textHi
                )
            ) { Text(L10n.t("الشبكة الحالية"), maxLines = 1) }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = L10n.t("القواعد تعمل أثناء حياة عملية التطبيق وتُوقَظ بفتح ") +
                L10n.t("التطبيق أو بلاطة الإعدادات السريعة أو الـ Widget؛ إن قتل ") +
                L10n.t("النظام العملية توقفت حتى تُوقَظ. الاتصال يكون بآخر بروفايل، ") +
                L10n.t("وإن غاب إذن VPN أو حظر النظام البدء من الخلفية يصلك تنبيه ") +
                L10n.t("يفتح التطبيق. أضف بلاطة Hero VPN من تعديل الإعدادات ") +
                L10n.t("السريعة، أو الـ Widget من شاشة الهاتف الرئيسية، للتشغيل ") +
                L10n.t("والفصل بلمسة."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
    }
}

@Composable
private fun NetworkSection(
    dnsProvider: DnsProvider,
    onDnsProviderChange: (DnsProvider) -> Boolean,
    customDnsPrimary: String,
    customDnsSecondary: String,
    onCustomDnsChange: (String, String) -> Boolean,
    mtuMode: MtuMode,
    onMtuModeChange: (MtuMode) -> Boolean,
    customMtu: Int,
    onCustomMtuChange: (Int) -> Boolean,
    splitTunnel: SplitTunnelConfig,
    onSplitClick: () -> Unit,
    onNotice: (String, Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    SectionCard(title = L10n.t("الشبكة"), icon = Icons.Rounded.Dns) {
        Text(
            text = L10n.t("خوادم DNS"),
            style = MaterialTheme.typography.titleSmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = L10n.t("يسري عند الاتصال التالي. مزود DNS يرى استعلامات أسماء المواقع، ") +
                L10n.t("فاختر من تثق به."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(8.dp))
        listOf(
            DnsProvider.PROFILE to (L10n.t("حسب البروفايل") to L10n.t("قيم DNS داخل الـ config أو البروفايل نفسه")),
            DnsProvider.CLOUDFLARE to ("Cloudflare" to "1.1.1.1 · 1.0.0.1"),
            DnsProvider.GOOGLE to ("Google" to "8.8.8.8 · 8.8.4.4"),
            DnsProvider.QUAD9 to ("Quad9" to "9.9.9.9 · 149.112.112.112"),
            DnsProvider.ADGUARD to ("AdGuard" to L10n.t("94.140.14.14 · 94.140.15.15 — يحجب الإعلانات")),
            DnsProvider.CUSTOM to (L10n.t("مخصص") to L10n.t("عنوانان من اختيارك"))
        ).forEach { (provider, labels) ->
            ChoiceRow(
                title = labels.first,
                subtitle = labels.second,
                selected = dnsProvider == provider,
                onClick = {
                    if (onDnsProviderChange(provider)) {
                        onNotice(L10n.t("جاري إعادة الاتصال لتطبيق إعدادات DNS."), false)
                    }
                }
            )
        }

        if (dnsProvider == DnsProvider.CUSTOM) {
            CustomDnsEditor(
                customDnsPrimary = customDnsPrimary,
                customDnsSecondary = customDnsSecondary,
                onCustomDnsChange = onCustomDnsChange,
                onNotice = onNotice
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "MTU",
            style = MaterialTheme.typography.titleSmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(8.dp))
        listOf(
            MtuMode.AUTO to (L10n.t("تلقائي") to L10n.t("يختار التطبيق قيمة آمنة حسب الشبكة")),
            MtuMode.DEFAULT_1280 to ("1280" to L10n.t("قيمة آمنة لمعظم الشبكات (الافتراضية سابقاً)")),
            MtuMode.CUSTOM to (L10n.t("مخصص") to L10n.t("قيمة بين $MTU_MIN و$MTU_MAX"))
        ).forEach { (mode, labels) ->
            ChoiceRow(
                title = labels.first,
                subtitle = labels.second,
                selected = mtuMode == mode,
                onClick = {
                    if (onMtuModeChange(mode)) {
                        onNotice(L10n.t("جاري إعادة الاتصال لتطبيق إعدادات MTU."), false)
                    }
                }
            )
        }
        if (mtuMode == MtuMode.CUSTOM) {
            CustomMtuEditor(
                customMtu = customMtu,
                onCustomMtuChange = onCustomMtuChange,
                onNotice = onNotice
            )
        }

        Spacer(Modifier.height(16.dp))
        ActionRow(
            icon = Icons.Rounded.CallSplit,
            title = "Split Tunneling",
            subtitle = when (splitTunnel.mode) {
                SplitMode.OFF -> L10n.t("كل التطبيقات تمر عبر النفق")
                SplitMode.EXCLUDE ->
                    L10n.t("${splitTunnel.packages.size} تطبيق مستثنى من النفق")
                SplitMode.ONLY ->
                    L10n.t("${splitTunnel.packages.size} تطبيق فقط يمر عبر النفق")
            },
            actionLabel = L10n.t("تعديل"),
            onClick = onSplitClick
        )
    }
}

@Composable
private fun CustomDnsEditor(
    customDnsPrimary: String,
    customDnsSecondary: String,
    onCustomDnsChange: (String, String) -> Boolean,
    onNotice: (String, Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    var primary by remember { mutableStateOf(customDnsPrimary) }
    var secondary by remember { mutableStateOf(customDnsSecondary) }
    var error by remember { mutableStateOf<String?>(null) }
    // مزامنة عند استعادة نسخة احتياطية غيّرت القيم من الخارج
    LaunchedEffect(customDnsPrimary, customDnsSecondary) {
        if (primary != customDnsPrimary) primary = customDnsPrimary
        if (secondary != customDnsSecondary) secondary = customDnsSecondary
    }
    Spacer(Modifier.height(8.dp))
    SettingsTextField(
        value = primary,
        onValueChange = { primary = it; error = null },
        label = L10n.t("DNS الأساسي (مثال: 1.1.1.1)")
    )
    Spacer(Modifier.height(8.dp))
    SettingsTextField(
        value = secondary,
        onValueChange = { secondary = it; error = null },
        label = L10n.t("DNS الاحتياطي (اختياري)")
    )
    error?.let { message ->
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = hero.danger
        )
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            val cleanPrimary = primary.trim()
            val cleanSecondary = secondary.trim()
            error = when {
                !isValidIpv4(cleanPrimary) ->
                    L10n.t("عنوان DNS الأساسي غير صالح؛ أدخل عنوان IPv4 صحيحاً مثل 1.1.1.1.")
                cleanSecondary.isNotEmpty() && !isValidIpv4(cleanSecondary) ->
                    L10n.t("عنوان DNS الاحتياطي غير صالح؛ أدخل عنوان IPv4 صحيحاً أو اتركه فارغاً.")
                else -> null
            }
            if (error == null) {
                val reconnected = onCustomDnsChange(cleanPrimary, cleanSecondary)
                onNotice(
                    if (reconnected) {
                        L10n.t("تم حفظ DNS المخصص — جاري إعادة الاتصال لتطبيقه.")
                    } else {
                        L10n.t("تم حفظ خوادم DNS المخصصة، وستسري عند الاتصال التالي.")
                    },
                    false
                )
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = hero.primary,
            contentColor = hero.onPrimary
        ),
        shape = RoundedCornerShape(14.dp)
    ) { Text(L10n.t("حفظ DNS المخصص")) }
}

@Composable
private fun CustomMtuEditor(
    customMtu: Int,
    onCustomMtuChange: (Int) -> Boolean,
    onNotice: (String, Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    var text by remember { mutableStateOf(customMtu.toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(customMtu) {
        if (text.toIntOrNull() != customMtu) text = customMtu.toString()
    }
    Spacer(Modifier.height(8.dp))
    SettingsTextField(
        value = text,
        onValueChange = { value ->
            text = value.filter { it.isDigit() }.take(4)
            error = null
        },
        label = L10n.t("قيمة MTU (بين $MTU_MIN و$MTU_MAX)"),
        keyboardType = KeyboardType.Number
    )
    error?.let { message ->
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = hero.danger
        )
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            val value = text.toIntOrNull()
            if (value == null || value !in MTU_MIN..MTU_MAX) {
                error = L10n.t("قيمة MTU يجب أن تكون رقماً بين $MTU_MIN و$MTU_MAX. ") +
                    L10n.t("القيم الأصغر أكثر أماناً على الشبكات المقيدة، والأكبر قد تقطع الاتصال.")
            } else {
                val reconnected = onCustomMtuChange(value)
                onNotice(
                    if (reconnected) {
                        L10n.t("تم حفظ MTU المخصص ($value) — جاري إعادة الاتصال لتطبيقه.")
                    } else {
                        L10n.t("تم حفظ MTU المخصص ($value)، وسيسري عند الاتصال التالي.")
                    },
                    false
                )
            }
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = hero.primary,
            contentColor = hero.onPrimary
        ),
        shape = RoundedCornerShape(14.dp)
    ) { Text(L10n.t("حفظ MTU")) }
}

@Composable
private fun SecuritySection(
    backupBusy: Boolean,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    var batteryExempt by remember { mutableStateOf(isBatteryExempt(context)) }
    var showKillSwitchGuide by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryExempt = isBatteryExempt(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SectionCard(title = L10n.t("الأمان"), icon = Icons.Rounded.Shield) {
        ActionRow(
            icon = Icons.Rounded.Lock,
            title = "Kill Switch ‏(Always-on VPN)",
            subtitle = L10n.t("يفتح إعدادات VPN في Android: اختر Hero VPN ثم فعّل ") +
                L10n.t("«VPN دائم التشغيل» و«حظر الاتصالات بدون VPN» حتى لا يتسرب أي ") +
                L10n.t("ترافيك خارج النفق إذا سقط. Android يدير هذا بنفسه، فلا يمكن ") +
                L10n.t("تفعيله من داخل التطبيق") + ". " +
                L10n.t("اضغط لعرض الخطوات والتحذير وطريقة التراجع قبل الفتح."),
            actionLabel = L10n.t("فتح"),
            onClick = { showKillSwitchGuide = true }
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.BatteryFull,
            title = L10n.t("استثناء البطارية"),
            subtitle = if (batteryExempt) {
                L10n.t("مفعّل: النظام لن يوقف النفق لتوفير البطارية")
            } else {
                L10n.t("غير مفعّل: قد يوقف النظام النفق في الخلفية على بعض الأجهزة. ") +
                    L10n.t("اطلب الاستثناء لاتصال أكثر ثباتاً")
            },
            actionLabel = if (batteryExempt) L10n.t("مفعّل") else L10n.t("طلب"),
            enabled = !batteryExempt,
            onClick = { requestBatteryExemption(context) }
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = L10n.t("النسخة الاحتياطية المشفرة"),
            style = MaterialTheme.typography.titleSmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = L10n.t("تشمل بروفايلات TLS/SSH وXray/TUIC وOpenVPN والإعدادات، ") +
                L10n.t("مشفّرة بكلمة مرور تختارها. تحذير: النسخة تحتوي بيانات اعتماد ") +
                L10n.t("بروفايلاتك؛ من يحصل على الملف وكلمة المرور يستطيع استخدامها، ") +
                L10n.t("فاحفظهما كأسرار ولا تشاركهما."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.gold
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onExportBackup,
                enabled = !backupBusy,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.CloudUpload,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("تصدير"), maxLines = 1)
            }
            OutlinedButton(
                onClick = onImportBackup,
                enabled = !backupBusy,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.CloudDownload,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("استيراد"), maxLines = 1)
            }
        }
        if (backupBusy) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = hero.primary,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = L10n.t("جاري تنفيذ عملية النسخة الاحتياطية…"),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
        }
    }

    if (showKillSwitchGuide) {
        AlertDialog(
            onDismissRequest = { showKillSwitchGuide = false },
            title = { Text(L10n.t("تفعيل Kill Switch من إعدادات Android")) },
            text = {
                Column {
                    Text(
                        L10n.t("الخطوات: في إعدادات VPN اضغط ⚙ بجانب Hero VPN، ثم فعّل ") +
                            L10n.t("«VPN دائم التشغيل» وبعده «حظر الاتصالات بدون VPN»."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.textLo
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        L10n.t("تحذير: مع الحظر لن يعمل الإنترنت إطلاقاً إذا سقط النفق أو ") +
                            L10n.t("فصلته يدوياً حتى يعيد الاتصال. بعض الأجهزة تخفي خيار ") +
                            L10n.t("الحظر أو تسمح بتطبيق Always-on واحد فقط."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.gold
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        L10n.t("للتراجع: ارجع لنفس المكان وأوقف «حظر الاتصالات بدون VPN» ") +
                            L10n.t("أولاً، ثم أوقف «VPN دائم التشغيل»."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.textLo
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        L10n.t("التطبيق لا يستطيع تفعيل هذا بنفسه دون Shizuku؛ Android ") +
                            L10n.t("يطلب تأكيدك أنت في إعداداته."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.textLo
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showKillSwitchGuide = false
                        openVpnSettings(context)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    )
                ) { Text(L10n.t("فتح إعدادات VPN")) }
            },
            dismissButton = {
                TextButton(onClick = { showKillSwitchGuide = false }) {
                    Text(L10n.t("إلغاء"), color = hero.textLo)
                }
            }
        )
    }
}

private fun openVpnSettings(context: Context) {
    val vpnSettings = Intent(Settings.ACTION_VPN_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { context.startActivity(vpnSettings) }.isSuccess
    if (!opened) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

private fun isBatteryExempt(context: Context): Boolean {
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestBatteryExemption(context: Context) {
    // يتطلب إذن REQUEST_IGNORE_BATTERY_OPTIMIZATIONS في الـ Manifest؛
    // إن لم يكن معلناً أو رفض النظام، نفتح قائمة إعدادات البطارية العامة.
    val request = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:" + context.packageName)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { context.startActivity(request) }.isSuccess
    if (!opened) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

@Composable
private fun DiagnosticsSection(
    ipCheckStatus: DiagnosticStatus,
    ipCheckResult: String?,
    onFetchIp: () -> Unit,
    countryStatus: DiagnosticStatus,
    countryBefore: Diagnostics.CountryInfo?,
    countryNow: Diagnostics.CountryInfo?,
    countryError: String?,
    onCheckCountry: () -> Unit,
    pingStatus: DiagnosticStatus,
    pingResult: String?,
    pingTargetLabel: String?,
    onPing: () -> Unit,
    logLines: List<String>,
    onClearLog: () -> Unit,
    onCopyLog: (String) -> Unit,
    onShareLog: (String) -> Unit,
    tunnelConnected: Boolean = false,
    onCopyReport: (String) -> Unit = onCopyLog,
    onShareReport: (String) -> Unit = onShareLog
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var leakRunning by remember { mutableStateOf(false) }
    var leakResult by remember { mutableStateOf<String?>(null) }
    val sanitizedLog = remember(logLines) { sanitizeLog(logLines) }
    // النسخ/المشاركة: تقنيع العناوين أيضاً فوق تنقية الأسرار
    val logText = remember(logLines) { ConnectionLogCore.exportText(logLines) }
    // تقرير واحد آمن: حالة النفق/الشبكة وآخر الأخطاء والسجل المنقّى
    val reportText = remember(logLines, tunnelConnected) {
        Diagnostics.buildReport(
            appVersion = runCatching {
                context.packageManager
                    .getPackageInfo(context.packageName, 0).versionName
            }.getOrNull().orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            androidSdk = Build.VERSION.SDK_INT,
            deviceModel = listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { !it.isNullOrBlank() }.joinToString(" "),
            tunnelState = TunnelControl.state(context).name,
            network = Diagnostics.networkSnapshot(context),
            logLines = logLines,
            generatedAt = java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", java.util.Locale.US
            ).format(java.util.Date()),
            labels = Diagnostics.ReportLabels(
                title = L10n.t("تقرير تشخيص Hero VPN"),
                tunnelState = L10n.t("حالة النفق"),
                network = L10n.t("الشبكة"),
                lastErrors = L10n.t("آخر الأخطاء"),
                lastLogLines = L10n.t("آخر سطور السجل"),
                noErrors = L10n.t("لا أخطاء مسجلة"),
                noLog = L10n.t("لا يوجد سجل بعد")
            )
        )
    }

    SectionCard(title = L10n.t("التشخيص"), icon = Icons.Rounded.Speed) {
        ActionRow(
            icon = Icons.Rounded.Public,
            title = L10n.t("اعرف دولتي الآن"),
            subtitle = when {
                countryStatus == DiagnosticStatus.RUNNING ->
                    L10n.t("جاري فحص الدولة…")
                countryNow != null && countryNow.countryCode.isNotEmpty() ->
                    "${flagEmoji(countryNow.countryCode)} ${countryNow.displayCountry}" +
                        (if (countryNow.city.isNotEmpty()) {
                            " · ${countryNow.city}"
                        } else {
                            ""
                        }) +
                        "\nIP: ${countryNow.ip}" +
                        (if (countryBefore != null &&
                            countryBefore.countryCode.isNotEmpty() &&
                            countryBefore.countryCode != countryNow.countryCode
                        ) {
                            "\n" + L10n.t(
                                "تغيّرت الدولة: ${countryBefore.displayCountry} ← ${countryNow.displayCountry} — النفق يعمل ✓"
                            )
                        } else {
                            ""
                        })
                countryNow != null -> "IP: ${countryNow.ip}"
                countryError != null -> countryError
                else -> L10n.t(
                    "يعرض الدولة وIP الظاهر كما تراه خدمة خارجية (ipapi.co) بضغطتك، قبل الاتصال وبعده للمقارنة. دون أي بيانات اعتماد، ولا يُسجَّل الـ IP في السجل."
                )
            },
            actionLabel = if (countryStatus == DiagnosticStatus.RUNNING) {
                "…"
            } else {
                L10n.t("فحص")
            },
            enabled = countryStatus != DiagnosticStatus.RUNNING,
            onClick = onCheckCountry
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.Public,
            title = L10n.t("فحص IP الحالي"),
            subtitle = ipCheckResult
                ?: L10n.t("يعرض عنوان IP كما تراه خدمة خارجية (ipify) بطلب واحد ") +
                L10n.t("بضغطتك. إن كان النفق متصلاً وحركة التطبيق داخله فهذا IP ") +
                L10n.t("الخروج، وإن كان التطبيق مستثنى بـ Split Tunneling فهو IP ") +
                L10n.t("شبكتك الحقيقي"),
            actionLabel = if (ipCheckStatus == DiagnosticStatus.RUNNING) "…" else L10n.t("فحص"),
            enabled = ipCheckStatus != DiagnosticStatus.RUNNING,
            onClick = onFetchIp
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.Speed,
            title = L10n.t("Ping للبروفايل المختار"),
            subtitle = pingResult ?: pingTargetLabel?.let {
                L10n.t("قياس زمن اتصال TCP بـ $it")
            } ?: L10n.t("لا يوجد بروفايل مختار في الوضع الحالي للقياس عليه"),
            actionLabel = if (pingStatus == DiagnosticStatus.RUNNING) "…" else L10n.t("قياس"),
            enabled = pingStatus != DiagnosticStatus.RUNNING && pingTargetLabel != null,
            onClick = onPing
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.WaterDrop,
            title = L10n.t("فحص تسريب IP/DNS"),
            subtitle = leakResult
                ?: L10n.t("IP العام وDNS resolver الظاهر خارجياً وDNS المضبوط على ") +
                L10n.t("النفق، ومقارنتها بـ DNS المختار في الإعدادات. بلا أي بيانات ") +
                L10n.t("اعتماد: طلب ipify وسؤال DNS ‏whoami عام فقط. الأفضل تشغيله ") +
                L10n.t("والنفق متصل، ثم مقارنته بخط أساس والنفق مفصول"),
            actionLabel = if (leakRunning) "…" else L10n.t("فحص"),
            enabled = !leakRunning,
            onClick = {
                leakRunning = true
                leakResult = L10n.t("جاري فحص التسريب…")
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        Diagnostics.leakCheckBlocking(
                            context = context,
                            expectedDns = AppSettings(context).effectiveDnsServers(),
                            tunnelConnected =
                                TunnelControl.state(context) == TunnelUiState.CONNECTED
                        )
                    }
                    leakResult = result.assessment.summary + "\n" +
                        result.assessment.details.joinToString("\n")
                    leakRunning = false
                }
            }
        )

        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.Description,
            title = L10n.t("تقرير تشخيص آمن للمشاركة"),
            subtitle = L10n.t("نص واحد بضغطة: حالة النفق والشبكة وآخر الأخطاء والسجل ") +
                L10n.t("المنقّى، دون عناوين IP أو أسماء مضيفين أو بيانات اعتماد. ") +
                L10n.t("راجعه قبل الإرسال."),
            actionLabel = L10n.t("مشاركة"),
            onClick = { onShareReport(reportText) }
        )
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = { onCopyReport(reportText) },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
        ) {
            Icon(
                Icons.Rounded.ContentCopy,
                contentDescription = null,
                tint = hero.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(L10n.t("نسخ تقرير التشخيص"), maxLines = 1)
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = L10n.t("سجل الاتصال الموحد — كل الأوضاع (منقّى من الأسرار)"),
            style = MaterialTheme.typography.titleSmall,
            color = hero.textHi
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(230.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(hero.surfaceHi.copy(alpha = 0.6f))
                .border(1.dp, hero.line, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = if (sanitizedLog.isEmpty()) {
                    L10n.t("لا يوجد سجل بعد. اتصل بأي وضع وسيظهر تقدم الاتصال هنا.")
                } else {
                    sanitizedLog.takeLast(60).joinToString("\n")
                },
                style = MaterialTheme.typography.bodySmall.copy(
                    textDirection = TextDirection.Ltr
                ),
                color = hero.textLo
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { onCopyLog(logText) },
                enabled = sanitizedLog.isNotEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("نسخ"), maxLines = 1)
            }
            OutlinedButton(
                onClick = { onShareLog(logText) },
                enabled = sanitizedLog.isNotEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.Share,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("مشاركة"), maxLines = 1)
            }
            OutlinedButton(
                onClick = onClearLog,
                enabled = sanitizedLog.isNotEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.danger)
            ) {
                Icon(
                    Icons.Rounded.DeleteSweep,
                    contentDescription = null,
                    tint = hero.danger,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("مسح"), maxLines = 1)
            }
        }
    }
}

@Composable
private fun QrToolsSection(
    canShareQr: Boolean,
    onScanQr: () -> Unit,
    onImportQrImage: () -> Unit,
    onShareQr: () -> Unit
) {
    val hero = LocalHeroColors.current
    SectionCard(title = L10n.t("أدوات QR"), icon = Icons.Rounded.QrCode2) {
        Text(
            text = L10n.t("استورد بروفايلاً بمسح QR أو من صورة، أو شارك البروفايل المختار ") +
                L10n.t("كـ QR. تنبيه: رمز المشاركة يحتوي بيانات اعتماد البروفايل كاملة."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onScanQr,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.QrCodeScanner,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("مسح QR"), maxLines = 1)
            }
            OutlinedButton(
                onClick = onImportQrImage,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("صورة QR"), maxLines = 1)
            }
            OutlinedButton(
                onClick = onShareQr,
                enabled = canShareQr,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) {
                Icon(
                    Icons.Rounded.QrCode2,
                    contentDescription = null,
                    tint = if (canShareQr) hero.primary
                    else hero.textLo.copy(alpha = 0.5f),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("مشاركة QR"), maxLines = 1)
            }
        }
    }
}

@Composable
private fun AboutSection(onLicenses: () -> Unit, onPrivacy: () -> Unit) {
    SectionCard(title = L10n.t("حول"), icon = Icons.Rounded.Info) {
        ActionRow(
            icon = Icons.Rounded.Bolt,
            title = "Hero VPN",
            subtitle = L10n.t("TLS/SSH وXray/TUIC وOpenVPN وDNS في تطبيق واحد"),
            actionLabel = "",
            enabled = false,
            onClick = {}
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.Description,
            title = L10n.t("تراخيص المكتبات مفتوحة المصدر"),
            subtitle = L10n.t("إشعارات تراخيص المكونات المستخدمة داخل التطبيق"),
            actionLabel = L10n.t("عرض"),
            onClick = onLicenses
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.Shield,
            title = L10n.t("الخصوصية"),
            subtitle = L10n.t("ماذا يُحفظ على جهازك وماذا يخرج منه، باختصار"),
            actionLabel = L10n.t("عرض"),
            onClick = onPrivacy
        )
    }
}

/**
 * مشاركة الاتصال مع كمبيوتر عبر بروكسي محلي محمي بكلمة مرور.
 * قسم مستقل في الإعدادات بطلب أحمد (كانت بطاقة مطوية آخر
 * الرئيسية). الوظيفة والأمان كما هما: بيانات اعتماد لكل
 * جلسة، والبروكسي يقف فور فصل النفق، وقد يُعلَّق اختيارياً
 * ليرجع بنفس البيانات عند عودة النفق، ولا يبدأ إلا والنفق متصل وبلا
 * Split Tunneling ولا في وضع DNS فقط. حالة المشاركة
 * والنفق ظاهرة أعلى القسم حتى تُفهم من الإعدادات مباشرة.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareProxySection(
    connected: Boolean,
    splitActive: Boolean,
    dnsOnly: Boolean
) {
    val hero = LocalHeroColors.current
    val clipboard = LocalClipboardManager.current
    val running = ShareProxyState.running
    val suspended = ShareProxyState.suspended
    val canStart = connected && !splitActive && !dnsOnly
    val shareContext = LocalContext.current
    val shareSettings = remember { AppSettings(shareContext) }
    var autoRestart by remember { mutableStateOf(shareSettings.shareAutoRestart) }
    var autoStopMinutes by remember { mutableStateOf(shareSettings.shareAutoStopMinutes) }
    LaunchedEffect(Unit) {
        ShareProxyState.configure(autoRestart, autoStopMinutes)
    }

    // العنوان في رأس المجموعة نفسه؛ البطاقة تبدأ بالحالة مباشرة
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(hero.surface)
            .padding(horizontal = 16.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                text = when {
                    running -> L10n.t("المشاركة شغالة")
                    suspended -> L10n.t("المشاركة بانتظار رجوع النفق…")
                    canStart -> L10n.t("النفق متصل — جاهز للتشغيل")
                    connected -> L10n.t("متصل")
                    else -> L10n.t("النفق غير متصل")
                },
                color = when {
                    running -> hero.connected
                    suspended -> hero.gold
                    canStart -> hero.primary
                    connected -> hero.gold
                    else -> hero.textLo
                }
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (running) {
                    "SOCKS5/HTTP · ${ShareProxyState.address}:${ShareProxyState.port}"
                } else {
                    L10n.t("بروكسي محلي يمرّر كمبيوترك عبر نفق التليفون")
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (running) hero.connected else hero.textLo,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            L10n.t("نقطة اتصال الواي فاي نفسها يتحكم فيها أندرويد وغالباً لا تمر عبر VPN التطبيق، لذا الحل هو البروكسي: وصّل الكمبيوتر بنفس شبكة التليفون (واي فاي أو نقطة اتصال)، ثم ضع في إعدادات بروكسي النظام أو المتصفح العنوان والمنفذ واسم المستخدم وكلمة المرور أدناه (SOCKS5 أو HTTP). أجهزة الشبكة المتصلة ستخرج من نفق التليفون، لذا لا تشارك كلمة المرور إلا مع جهازك، وأوقف البروكسي عند الانتهاء."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        when {
            dnsOnly -> Text(
                L10n.t("وضع DNS فقط لا يغيّر IP ولا يصلح للمشاركة؛ اتصل بوضع VPN أولاً."),
                style = MaterialTheme.typography.bodyMedium,
                color = hero.gold
            )
            !connected -> Text(
                L10n.t("اتصل بالنفق أولاً ثم شغّل المشاركة."),
                style = MaterialTheme.typography.bodyMedium,
                color = hero.gold
            )
            splitActive -> Text(
                L10n.t("أوقف Split Tunneling أولاً: عند تفعيله يُستثنى التطبيق نفسه من النفق، فسيخرج البروكسي خارج النفق."),
                style = MaterialTheme.typography.bodyMedium,
                color = hero.gold
            )
        }
        ShareProxyState.notice?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = hero.gold)
        }
        ShareProxyState.error?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = hero.danger
            )
        }
        if (running || suspended) {
            Spacer(Modifier.height(10.dp))
            ProxyFactRow(
                L10n.t("العنوان والمنفذ"),
                "${ShareProxyState.address}:${ShareProxyState.port}"
            )
            ProxyFactRow(L10n.t("اسم المستخدم"), ShareProxyState.username)
            ProxyFactRow(L10n.t("كلمة المرور"), ShareProxyState.password)
            ProxyFactRow(
                L10n.t("الاتصالات والبيانات"),
                "${ShareProxyState.connections} · " +
                    "↑ ${formatBytes(ShareProxyState.bytesUp)} · " +
                    "↓ ${formatBytes(ShareProxyState.bytesDown)}"
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(
                            AnnotatedString(
                                "${ShareProxyState.address}:${ShareProxyState.port} " +
                                    "${ShareProxyState.username} " +
                                    ShareProxyState.password
                            )
                        )
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(L10n.t("نسخ البيانات"), color = hero.textHi, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { ShareProxyState.renewCredentials() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(L10n.t("تجديد كلمة المرور"), color = hero.textHi, maxLines = 1)
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { ShareProxyState.stop() },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.danger,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) { Text(L10n.t("إيقاف المشاركة")) }
        } else {
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { ShareProxyState.start() },
                enabled = canStart,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                shape = RoundedCornerShape(14.dp)
            ) { Text(L10n.t("تشغيل البروكسي")) }
        }
        Spacer(Modifier.height(12.dp))
        ToggleRow(
            icon = Icons.Rounded.Public,
            title = L10n.t("إعادة تشغيل المشاركة تلقائياً بعد رجوع النفق"),
            subtitle = L10n.t("بنفس اسم المستخدم وكلمة المرور؛ تقف فوراً عند الفصل اليدوي ولا تعمل أبداً دون نفق."),
            checked = autoRestart,
            onCheckedChange = {
                autoRestart = it
                shareSettings.shareAutoRestart = it
                ShareProxyState.configure(it, autoStopMinutes)
            }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            L10n.t("إيقاف المشاركة تلقائياً"),
            style = MaterialTheme.typography.titleMedium,
            color = hero.textHi
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                0 to "بدون إيقاف تلقائي",
                30 to "بعد 30 دقيقة",
                60 to "بعد 60 دقيقة",
                120 to "بعد 120 دقيقة"
            ).forEach { (minutes, label) ->
                FilterChip(
                    selected = autoStopMinutes == minutes,
                    onClick = {
                        autoStopMinutes = minutes
                        shareSettings.shareAutoStopMinutes = minutes
                        ShareProxyState.configure(autoRestart, minutes)
                    },
                    label = { Text(L10n.t(label)) }
                )
            }
        }
    }
}

@Composable
private fun ProxyFactRow(label: String, value: String) {
    val hero = LocalHeroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium.copy(
                textDirection = TextDirection.Ltr
            ),
            color = hero.textHi,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
        )
    }
}

// ---------------------------------------------------------------------------
// عناصر مشتركة وحوارات
// ---------------------------------------------------------------------------

/**
 * قسم إعدادات رئيسي قابل للطي: أيقونة وعنوان ووصف قصير يوضح
 * المحتوى قبل الفتح، وشارة حالة اختيارية. مطوي افتراضياً؛
 * البحث يفتح الأقسام المطابقة فقط.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SettingsGroup(
    info: SettingsGroupInfo,
    icon: ImageVector,
    badge: String? = null,
    bringIntoViewRequester:
        androidx.compose.foundation.relocation.BringIntoViewRequester? = null,
    query: String,
    expandedState: MutableMap<String, Boolean>,
    content: @Composable () -> Unit
) {
    val hero = LocalHeroColors.current
    if (!info.matches(query)) return
    val expanded = settingsGroupExpanded(info.id, query, expandedState)
    Spacer(Modifier.height(14.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .then(
                if (bringIntoViewRequester != null) {
                    Modifier.bringIntoViewRequester(bringIntoViewRequester)
                } else {
                    Modifier
                }
            )
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(hero.surfaceHi)
            .clickable { expandedState[info.id] = !expanded }
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(hero.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = hero.primary,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = L10n.t(info.title),
                    style = MaterialTheme.typography.titleMedium,
                    color = hero.textHi,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = hero.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(hero.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = L10n.t(info.subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = hero.textLo,
            modifier = Modifier.size(22.dp)
        )
    }
    if (expanded) {
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
internal fun SectionCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    val hero = LocalHeroColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(hero.surface)
            .padding(horizontal = 16.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(hero.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = hero.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi
            )
        }
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun rowModifier(): Modifier {
    val hero = LocalHeroColors.current
    return Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(hero.surfaceHi.copy(alpha = 0.6f))
        .border(1.dp, hero.line, RoundedCornerShape(16.dp))
}

private val rowPadding = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)

@Composable
internal fun ToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    Row(modifier = rowModifier().then(rowPadding), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = hero.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val hero = LocalHeroColors.current
    Row(
        modifier = rowModifier().clickable(enabled = enabled) { onClick() }.then(rowPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = hero.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = hero.textHi
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }
        if (actionLabel.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) hero.primary else hero.textLo
            )
        }
    }
}

@Composable
internal fun ChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val hero = LocalHeroColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) hero.primary.copy(alpha = 0.10f)
                else hero.surfaceHi.copy(alpha = 0.35f)
            )
            .border(
                1.dp,
                if (selected) hero.primary.copy(alpha = 0.45f) else hero.line,
                RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = hero.textHi
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }
    }
    Spacer(Modifier.height(6.dp))
}

@Composable
internal fun SettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    val hero = LocalHeroColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = hero.textHi,
            unfocusedTextColor = hero.textHi,
            focusedBorderColor = hero.primary,
            unfocusedBorderColor = hero.line,
            focusedLabelColor = hero.primary,
            unfocusedLabelColor = hero.textLo,
            cursorColor = hero.primary
        )
    )
}

/**
 * حوار كلمة مرور النسخة الاحتياطية. كلمة المرور تخرج كـ CharArray ليتم
 * مسحها بعد الاستخدام، ولا تُعرض أو تُسجَّل أبداً.
 */
@Composable
private fun BackupPasswordDialog(
    title: String,
    confirmLabel: String,
    requireConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CharArray) -> Unit
) {
    val hero = LocalHeroColors.current
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = hero.surface,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title, color = hero.textHi) },
        text = {
            Column {
                Text(
                    text = if (requireConfirm) {
                        L10n.t("اختر كلمة مرور قوية (8 أحرف على الأقل). النسخة تحتوي بيانات ") +
                            L10n.t("اعتماد بروفايلاتك مشفّرة بهذه الكلمة؛ إن نسيتها لا يمكن ") +
                            L10n.t("استعادة النسخة أبداً.")
                    } else {
                        L10n.t("أدخل كلمة مرور النسخة الاحتياطية لفكها واستعادة محتواها. ") +
                            L10n.t("البروفايلات ستُدمج مع الموجود دون حذف.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; error = null },
                    label = { Text(L10n.t("كلمة المرور")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = hero.textHi,
                        unfocusedTextColor = hero.textHi,
                        focusedBorderColor = hero.primary,
                        unfocusedBorderColor = hero.line,
                        focusedLabelColor = hero.primary,
                        unfocusedLabelColor = hero.textLo,
                        cursorColor = hero.primary
                    )
                )
                if (requireConfirm) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { confirmation = it; error = null },
                        label = { Text(L10n.t("تأكيد كلمة المرور")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = hero.textHi,
                            unfocusedTextColor = hero.textHi,
                            focusedBorderColor = hero.primary,
                            unfocusedBorderColor = hero.line,
                            focusedLabelColor = hero.primary,
                            unfocusedLabelColor = hero.textLo,
                            cursorColor = hero.primary
                        )
                    )
                }
                error?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.danger
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    error = when {
                        requireConfirm && password.length < 8 ->
                            L10n.t("كلمة المرور قصيرة؛ استخدم 8 أحرف على الأقل.")
                        password.isEmpty() -> L10n.t("أدخل كلمة المرور.")
                        requireConfirm && password != confirmation ->
                            L10n.t("كلمتا المرور غير متطابقتين.")
                        else -> null
                    }
                    if (error == null) {
                        val chars = password.toCharArray()
                        password = ""
                        confirmation = ""
                        onConfirm(chars)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                )
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("إلغاء")) }
        }
    )
}

@Composable
private fun InfoDialog(
    title: String,
    body: String,
    ltr: Boolean,
    onDismiss: () -> Unit
) {
    val hero = LocalHeroColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = hero.surface,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title, color = hero.textHi) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(380.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall.copy(
                        textDirection = if (ltr) TextDirection.Ltr else TextDirection.Rtl
                    ),
                    color = hero.textLo
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("إغلاق")) }
        }
    )
}
