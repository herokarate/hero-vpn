package com.auravpn.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.auravpn.app.data.DataCapLogic
import com.auravpn.app.data.DataCapStatus
import com.auravpn.app.data.ExperienceSettingsStore
import com.auravpn.app.data.ExpiryLogic
import com.auravpn.app.data.HealthState
import com.auravpn.app.data.ProfileHealthLogic
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.ScheduleAction
import com.auravpn.app.data.ScheduleLogic
import com.auravpn.app.data.ScheduleRule
import com.auravpn.app.data.ScheduleStore
import com.auravpn.app.data.SmartProbeResult
import com.auravpn.app.data.Subscription
import com.auravpn.app.data.SubscriptionStore
import com.auravpn.app.vpn.ConnectionSchedule
import com.auravpn.app.vpn.ExperienceAlerts
import com.auravpn.app.vpn.ProfileCatalog
import com.auravpn.app.vpn.ProfileRef
import com.auravpn.app.vpn.ProfileShortcuts
import com.auravpn.app.vpn.TunnelControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * أقسام حزمة تحسينات التجربة في الإعدادات: فحص صحة البروفايلات،
 * تنبيهات الانتهاء، حد الاستهلاك الشهري، اختصارات الشاشة
 * الرئيسية، وجدولة الاتصال.
 */
@Composable
fun ExperienceSections(
    onNotice: (String, Boolean) -> Unit,
    onDisconnectTunnel: () -> Unit,
    onProfilesChanged: () -> Unit
) {
    val context = LocalContext.current
    var refs by remember { mutableStateOf<List<ProfileRef>>(emptyList()) }
    var refreshKey by remember { mutableStateOf(0) }

    LaunchedEffect(refreshKey) {
        refs = withContext(Dispatchers.IO) { ProfileCatalog.load(context) }
    }

    HealthSection(
        refs = refs,
        onNotice = onNotice,
        onDisconnectTunnel = onDisconnectTunnel,
        onProfilesChanged = {
            refreshKey++
            onProfilesChanged()
        }
    )
    Spacer(Modifier.height(12.dp))
    ExpirySection(
        refs = refs,
        refreshKey = refreshKey,
        onNotice = onNotice,
        onChanged = { refreshKey++ }
    )
    Spacer(Modifier.height(12.dp))
    DataCapSection(
        refreshKey = refreshKey,
        onNotice = onNotice,
        onDisconnectTunnel = onDisconnectTunnel
    )
    Spacer(Modifier.height(12.dp))
    ShortcutsSection(refs = refs, onNotice = onNotice)
    Spacer(Modifier.height(12.dp))
    ScheduleSection(
        refs = refs,
        refreshKey = refreshKey,
        onNotice = onNotice,
        onChanged = { refreshKey++ }
    )
}

/** شريط تنبيه داخل التطبيق عند اقتراب انتهاء أو بلوغ 80% من الحد. */
@Composable
fun ExperienceAlertBanner(onClick: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        text = withContext(Dispatchers.IO) {
            val alerts = ExperienceAlerts.expiryAlerts(context)
            val cap = ExperienceAlerts.dataCapStatus(context)
            when {
                alerts.isNotEmpty() -> {
                    val first = alerts.first()
                    if (first.expired) {
                        L10n.t("انتهى «${first.name}» — اضغط للتفاصيل")
                    } else {
                        L10n.t(
                            "«${first.name}» ينتهي قريباً — فاضل " +
                                "${first.daysRemaining} يوم. اضغط للتفاصيل"
                        )
                    }
                }
                cap.reached80 -> L10n.t(
                    "وصل استهلاكك داخل Hero VPN إلى ${cap.percent}% " +
                        "من حدك الشهري — اضغط للتفاصيل"
                )
                else -> null
            }
        }
    }
    val current = text ?: return
    val hero = LocalHeroColors.current
    Column {
    Text(
        text = current,
        style = MaterialTheme.typography.bodyMedium,
        color = hero.gold,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(hero.gold.copy(alpha = 0.10f))
            .border(1.dp, hero.gold.copy(alpha = 0.40f), RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    )
    Spacer(Modifier.height(12.dp))
    }
}

// ---------------------------------------------------------------------------
// فحص صحة البروفايلات
// ---------------------------------------------------------------------------

@Composable
private fun HealthSection(
    refs: List<ProfileRef>,
    onNotice: (String, Boolean) -> Unit,
    onDisconnectTunnel: () -> Unit,
    onProfilesChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hero = LocalHeroColors.current
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<SmartProbeResult>>(emptyList()) }
    var showDisconnectConfirm by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    fun runHealthCheck() {
        if (running) return
        running = true
        results = emptyList()
        scope.launch {
            try {
                val currentRefs = withContext(Dispatchers.IO) {
                    ProfileCatalog.load(context)
                }
                if (currentRefs.isEmpty()) {
                    onNotice(L10n.t("لا توجد بروفايلات لفحصها بعد."), true)
                    return@launch
                }
                val checked = ProfileCatalog.probeAll(currentRefs) { partial ->
                    results = partial
                }
                results = checked
                withContext(Dispatchers.IO) {
                    val meta = ProfileMetaStore(context)
                    checked.forEach { result ->
                        result.latencyMs?.let { latency ->
                            meta.setLatencyMs(
                                ProfileMetaStore.key(
                                    result.candidate.kind.name, result.candidate.id
                                ),
                                latency
                            )
                        }
                    }
                }
                val reachable = ProfileHealthLogic.count(
                    checked, HealthState.REACHABLE
                )
                val dead = ProfileHealthLogic.count(
                    checked, HealthState.NO_TCP_REPLY
                )
                val unknown = ProfileHealthLogic.count(
                    checked, HealthState.UNKNOWN_UDP
                )
                onNotice(
                    L10n.t(
                        "اكتمل الفحص: $reachable يرد، $dead لا يرد على TCP، " +
                            "$unknown لا يمكن الحكم عليه بـ TCP."
                    ),
                    false
                )
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    onNotice(L10n.t("تعذر فحص البروفايلات. حاول تاني."), true)
                }
            } finally {
                running = false
            }
        }
    }

    SectionCard(
        title = L10n.t("فحص صحة البروفايلات"),
        icon = Icons.Rounded.HealthAndSafety
    ) {
        Text(
            text = L10n.t(
                "يختبر كل بروفايلاتك بفحص TCP خفيف ويعرضها مرتبة بزمن " +
                    "الاستجابة. رد TCP لا يضمن صحة بيانات الدخول، وبروفايلات " +
                    "UDP/QUIC مثل OpenVPN UDP وHysteria2 وTUIC لا يمكن الحكم " +
                    "عليها بهذا الفحص فتظهر «غير معروفة» ولا تُحذف بسببه."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                if (TunnelControl.isActive(context)) {
                    showDisconnectConfirm = true
                } else {
                    runHealthCheck()
                }
            },
            enabled = !running,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(17.dp),
                    color = hero.onPrimary,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
                Text(L10n.t("جارٍ فحص البروفايلات…"))
            } else {
                Text(L10n.t("فحص كل البروفايلات (${refs.size})"))
            }
        }
        results.forEach { result ->
            Spacer(Modifier.height(8.dp))
            val state = ProfileHealthLogic.stateOf(result)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(hero.surfaceHi.copy(alpha = 0.6f))
                    .border(1.dp, hero.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = result.candidate.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = hero.textHi,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = result.candidate.kind.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
                Text(
                    text = when (state) {
                        HealthState.REACHABLE ->
                            L10n.t("يرد · ${result.latencyMs} مللي ثانية")
                        HealthState.NO_TCP_REPLY -> L10n.t("لا يرد على TCP")
                        HealthState.UNKNOWN_UDP -> L10n.t("UDP/QUIC — غير معروف")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = when (state) {
                        HealthState.REACHABLE -> hero.connected
                        HealthState.NO_TCP_REPLY -> MaterialTheme.colorScheme.error
                        HealthState.UNKNOWN_UDP -> hero.gold
                    }
                )
            }
        }
        val dead = ProfileHealthLogic.deadResults(results)
        if (dead.isNotEmpty() && !running) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { showDeleteConfirm = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(L10n.t("حذف البروفايلات التي لا ترد (${dead.size})"))
            }
        }
    }

    if (showDisconnectConfirm) {
        AlertDialog(
            onDismissRequest = { showDisconnectConfirm = false },
            title = { Text(L10n.t("قطع الاتصال الحالي للفحص؟")) },
            text = {
                Text(
                    L10n.t(
                        "الفحص الصادق يحتاج شبكتك الحقيقية لا داخل النفق، " +
                            "فسيُقطع الاتصال الحالي أولاً. يمكنك الاتصال " +
                            "مجدداً بعد الفحص."
                    )
                )
            },
            confirmButton = {
                Button(onClick = {
                    showDisconnectConfirm = false
                    onDisconnectTunnel()
                    TunnelControl.disconnect(context, manual = true)
                    scope.launch {
                        delay(900L)
                        if (TunnelControl.isActive(context)) {
                            onNotice(
                                L10n.t(
                                    "ما زال هناك نفق نشط، فتوقف الفحص حتى " +
                                        "لا تكون النتائج مضللة."
                                ),
                                true
                            )
                        } else {
                            runHealthCheck()
                        }
                    }
                }) { Text(L10n.t("قطع وفحص")) }
            },
            dismissButton = {
                TextButton(onClick = { showDisconnectConfirm = false }) {
                    Text(L10n.t("إلغاء"))
                }
            }
        )
    }

    if (showDeleteConfirm) {
        val dead = ProfileHealthLogic.deadResults(results)
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(L10n.t("حذف البروفايلات التي لا ترد؟")) },
            text = {
                val names = dead.joinToString("، ") { it.candidate.name }
                Text(
                    L10n.t(
                        "سيُحذف ${dead.size} بروفايل لم يرد على TCP: $names. " +
                            "بروفايلات UDP/QUIC غير المعروفة لن تُمس. " +
                            "الحذف لا يمكن التراجع عنه."
                    )
                )
            },
            confirmButton = {
                Button(onClick = {
                    showDeleteConfirm = false
                    scope.launch {
                        val deadKeys = dead.map { it.candidate.key }.toSet()
                        val deleted = withContext(Dispatchers.IO) {
                            val currentRefs = ProfileCatalog.load(context)
                                .filter { it.candidate.key in deadKeys }
                            ProfileCatalog.delete(context, currentRefs)
                        }
                        results = results.filterNot { it.candidate.key in deadKeys }
                        onProfilesChanged()
                        onNotice(
                            L10n.t("تم حذف $deleted بروفايل لا يرد."),
                            false
                        )
                    }
                }) { Text(L10n.t("حذف")) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(L10n.t("إلغاء"))
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// تنبيهات الانتهاء
// ---------------------------------------------------------------------------

@Composable
private fun ExpirySection(
    refs: List<ProfileRef>,
    refreshKey: Int,
    onNotice: (String, Boolean) -> Unit,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hero = LocalHeroColors.current
    val settings = remember { ExperienceSettingsStore(context) }
    var alertDays by remember { mutableStateOf(settings.expiryAlertDays) }
    var subscriptions by remember { mutableStateOf<List<Subscription>>(emptyList()) }
    var expiries by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var editing by remember { mutableStateOf<ProfileRef?>(null) }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> notificationsGranted = granted }

    LaunchedEffect(refreshKey, alertDays) {
        val loaded = withContext(Dispatchers.IO) {
            SubscriptionStore(context).loadAll() to
                ProfileMetaStore(context).expiries()
        }
        subscriptions = loaded.first
        expiries = loaded.second
    }

    SectionCard(
        title = L10n.t("تنبيهات الانتهاء"),
        icon = Icons.Rounded.CalendarMonth
    ) {
        Text(
            text = L10n.t(
                "ضع تاريخ انتهاء لأي بروفايل، خصوصاً حسابات SSH المؤقتة، " +
                    "وسينبهك التطبيق داخلياً وبإشعار قبل الانتهاء. انتهاء " +
                    "الاشتراكات واستهلاكها يظهران تلقائياً إن أبلغهما المزوّد " +
                    "عند التحديث. كل شيء محلي على جهازك."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = L10n.t("التنبيه قبل الانتهاء بـ:"),
            style = MaterialTheme.typography.bodyMedium,
            color = hero.textHi
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ExpiryLogic.ALERT_DAY_OPTIONS.forEach { days ->
                val selected = alertDays == days
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) hero.primary
                            else hero.surfaceHi.copy(alpha = 0.6f)
                        )
                        .border(1.dp, hero.line, RoundedCornerShape(10.dp))
                        .clickable {
                            alertDays = days
                            settings.expiryAlertDays = days
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    ExperienceAlerts.checkAndNotify(context)
                                }
                            }
                        }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = L10n.t("$days يوم"),
                        color = if (selected) hero.onPrimary else hero.textLo,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        if (!notificationsGranted) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        notificationLauncher.launch(
                            Manifest.permission.POST_NOTIFICATIONS
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(L10n.t("تفعيل إشعارات الانتهاء")) }
        }
        subscriptions.filter { it.hasUsageInfo }.forEach { subscription ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = subscription.name + " · " +
                    subscriptionUsageLabel(subscription),
                style = MaterialTheme.typography.bodySmall,
                color = hero.primary
            )
        }
        if (refs.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = L10n.t("لا توجد بروفايلات بعد."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }
        refs.forEach { ref ->
            val expiresAt = expiries[ref.key] ?: 0L
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(hero.surfaceHi.copy(alpha = 0.6f))
                    .border(1.dp, hero.line, RoundedCornerShape(14.dp))
                    .clickable { editing = ref }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ref.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = hero.textHi,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = ref.kindLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
                Text(
                    text = if (expiresAt > 0L) {
                        L10n.t(
                            "ينتهي ${ExpiryLogic.formatExpiryDate(expiresAt)}"
                        )
                    } else {
                        L10n.t("بلا تاريخ انتهاء")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (
                        expiresAt in 1..System.currentTimeMillis()
                    ) MaterialTheme.colorScheme.error else hero.textLo
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    Icons.Rounded.Edit,
                    contentDescription = L10n.t("تعديل تاريخ الانتهاء"),
                    tint = hero.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    editing?.let { ref ->
        var dateText by remember(ref.key, expiries[ref.key]) {
            mutableStateOf(ExpiryLogic.formatExpiryDate(expiries[ref.key] ?: 0L))
        }
        var error by remember(ref.key) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(L10n.t("تاريخ انتهاء «${ref.name}»")) },
            text = {
                Column {
                    Text(
                        L10n.t(
                            "اكتب التاريخ بصيغة سنة-شهر-يوم، مثل 2026-12-31. " +
                                "سيصلك التنبيه قبل هذا اليوم بالمدة المختارة."
                        )
                    )
                    Spacer(Modifier.height(10.dp))
                    SettingsTextField(
                        value = dateText,
                        onValueChange = { dateText = it; error = null },
                        label = L10n.t("تاريخ الانتهاء"),
                        keyboardType = KeyboardType.Number
                    )
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val parsed = ExpiryLogic.parseExpiryDate(dateText)
                    if (parsed == null) {
                        error = L10n.t(
                            "التاريخ غير صالح. استخدم صيغة 2026-12-31."
                        )
                    } else {
                        ProfileMetaStore(context).setExpiryAtMs(ref.key, parsed)
                        editing = null
                        onChanged()
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                ExperienceAlerts.checkAndNotify(context)
                            }
                        }
                        onNotice(
                            L10n.t("تم حفظ تاريخ انتهاء «${ref.name}»."),
                            false
                        )
                    }
                }) { Text(L10n.t("حفظ")) }
            },
            dismissButton = {
                Row {
                    if ((expiries[ref.key] ?: 0L) > 0L) {
                        TextButton(onClick = {
                            ProfileMetaStore(context).setExpiryAtMs(ref.key, 0L)
                            editing = null
                            onChanged()
                        }) { Text(L10n.t("حذف التاريخ")) }
                    }
                    TextButton(onClick = { editing = null }) {
                        Text(L10n.t("إلغاء"))
                    }
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// حد الاستهلاك الشهري
// ---------------------------------------------------------------------------

@Composable
private fun DataCapSection(
    refreshKey: Int,
    onNotice: (String, Boolean) -> Unit,
    onDisconnectTunnel: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hero = LocalHeroColors.current
    val settings = remember { ExperienceSettingsStore(context) }
    var config by remember { mutableStateOf(settings.dataCap) }
    var gbText by remember {
        mutableStateOf(
            if (config.limitBytes > 0L) {
                DataCapLogic.formatGigabytes(config.limitBytes)
            } else {
                ""
            }
        )
    }
    var cycleDayText by remember { mutableStateOf(config.cycleStartDay.toString()) }
    var status by remember { mutableStateOf<DataCapStatus?>(null) }

    fun refreshStatus() {
        scope.launch {
            status = withContext(Dispatchers.IO) {
                ExperienceAlerts.dataCapStatus(context)
            }
        }
    }
    LaunchedEffect(refreshKey) { refreshStatus() }

    SectionCard(
        title = L10n.t("حد الاستهلاك الشهري"),
        icon = Icons.Rounded.DataUsage
    ) {
        Text(
            text = L10n.t(
                "عدّاد من استهلاك Hero VPN المسجل داخل التطبيق فقط، " +
                    "وليس عدّاد شركة الاتصالات ولا يشمل تطبيقات خارج النفق. " +
                    "تنبيه عند 80% و100%، والقطع عند بلوغ الحد اختياري."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.DataUsage,
            title = L10n.t("تفعيل حد الاستهلاك"),
            subtitle = L10n.t("متابعة الاستهلاك داخل دورة شهرية تختار يوم بدئها"),
            checked = config.enabled,
            onCheckedChange = { config = config.copy(enabled = it) }
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(modifier = Modifier.weight(1f)) {
                SettingsTextField(
                    value = gbText,
                    onValueChange = { gbText = it },
                    label = L10n.t("الحد بالجيجابايت"),
                    keyboardType = KeyboardType.Decimal
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                SettingsTextField(
                    value = cycleDayText,
                    onValueChange = { cycleDayText = it.filter { c -> c.isDigit() } },
                    label = L10n.t("يوم بدء الدورة"),
                    keyboardType = KeyboardType.Number
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            icon = Icons.Rounded.DataUsage,
            title = L10n.t("قطع الاتصال عند بلوغ الحد"),
            subtitle = L10n.t("مطفأ افتراضياً؛ بدونه يصلك تنبيه فقط"),
            checked = config.disconnectAtLimit,
            onCheckedChange = { config = config.copy(disconnectAtLimit = it) }
        )
        status?.takeIf { it.config.isUsable }?.let { current ->
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { current.fraction.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            val dateFormat = SimpleDateFormat("dd/MM/yyyy", Locale("ar", "EG"))
            val usedText = formatBytesShort(current.usedBytes)
            val limitText = formatBytesShort(current.config.limitBytes)
            val cycleStartText = dateFormat.format(Date(current.cycle.startMs))
            val cycleEndText = dateFormat.format(Date(current.cycle.endMs))
            Text(
                text = L10n.t(
                    "المستخدم $usedText من $limitText " +
                        "(${current.percent}%) · الدورة " +
                        "$cycleStartText إلى $cycleEndText"
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (current.reached100) {
                    MaterialTheme.colorScheme.error
                } else {
                    hero.textLo
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                val limit = DataCapLogic.parseGigabytes(gbText)
                val cycleDay = cycleDayText.toIntOrNull()
                if (config.enabled && limit == null) {
                    onNotice(
                        L10n.t("اكتب حداً صحيحاً بالجيجابايت، مثل 20 أو 2.5."),
                        true
                    )
                    return@Button
                }
                if (cycleDay == null || cycleDay !in 1..31) {
                    onNotice(
                        L10n.t("يوم بدء الدورة لازم يكون من 1 إلى 31."),
                        true
                    )
                    return@Button
                }
                val saved = config.copy(
                    limitBytes = limit ?: config.limitBytes,
                    cycleStartDay = cycleDay
                ).sanitized()
                config = saved
                settings.dataCap = saved
                scope.launch {
                    val current = withContext(Dispatchers.IO) {
                        ExperienceAlerts.checkAndNotify(context)
                    }
                    status = current
                    if (current.reached100 && current.config.disconnectAtLimit &&
                        TunnelControl.isActive(context)
                    ) {
                        onDisconnectTunnel()
                        TunnelControl.disconnect(context, manual = true)
                        onNotice(
                            L10n.t(
                                "بلغت حدك الشهري داخل Hero VPN — تم قطع الاتصال"
                            ),
                            true
                        )
                    } else {
                        onNotice(L10n.t("تم حفظ حد الاستهلاك الشهري."), false)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(L10n.t("حفظ حد الاستهلاك")) }
    }
}

// ---------------------------------------------------------------------------
// اختصارات الشاشة الرئيسية
// ---------------------------------------------------------------------------

@Composable
private fun ShortcutsSection(
    refs: List<ProfileRef>,
    onNotice: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val hero = LocalHeroColors.current
    SectionCard(
        title = L10n.t("اختصارات الشاشة الرئيسية"),
        icon = Icons.Rounded.Home
    ) {
        Text(
            text = L10n.t(
                "أضف اختصاراً لأي بروفايل على الشاشة الرئيسية؛ ضغطة " +
                    "واحدة تفتح Hero VPN وتتصل به مباشرة. الاختصار لا " +
                    "يحمل أي سر، فقط اسم البروفايل ومعرّفه داخل التطبيق."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        if (refs.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = L10n.t("لا توجد بروفايلات بعد."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        }
        refs.forEach { ref ->
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(hero.surfaceHi.copy(alpha = 0.6f))
                    .border(1.dp, hero.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ref.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = hero.textHi,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = ref.kindLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
                OutlinedButton(onClick = {
                    val result = ProfileShortcuts.requestPin(context, ref)
                    val message = when (result) {
                        ProfileShortcuts.Result.REQUESTED -> L10n.t(
                            "وافق على إضافة اختصار «${ref.name}» إن طلب المشغّل ذلك."
                        )
                        ProfileShortcuts.Result.UNSUPPORTED_ANDROID -> L10n.t(
                            "الاختصارات المثبتة تحتاج Android 8 أو أحدث."
                        )
                        ProfileShortcuts.Result.UNSUPPORTED_LAUNCHER -> L10n.t(
                            "مشغّل الشاشة الرئيسية عندك لا يدعم إضافة الاختصارات."
                        )
                        ProfileShortcuts.Result.FAILED -> L10n.t(
                            "تعذرت إضافة الاختصار. حاول تاني."
                        )
                    }
                    onNotice(
                        message,
                        result != ProfileShortcuts.Result.REQUESTED
                    )
                }) { Text(L10n.t("إضافة اختصار")) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// جدولة الاتصال
// ---------------------------------------------------------------------------

@Composable
private fun ScheduleSection(
    refs: List<ProfileRef>,
    refreshKey: Int,
    onNotice: (String, Boolean) -> Unit,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hero = LocalHeroColors.current
    var rules by remember { mutableStateOf<List<ScheduleRule>>(emptyList()) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var action by remember { mutableStateOf(ScheduleAction.CONNECT) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var hourText by remember { mutableStateOf("9") }
    var minuteText by remember { mutableStateOf("00") }
    var daysMask by remember { mutableStateOf(ScheduleLogic.ALL_DAYS) }
    var enabled by remember { mutableStateOf(true) }

    LaunchedEffect(refreshKey) {
        rules = withContext(Dispatchers.IO) { ScheduleStore(context).loadAll() }
        if (selectedKey == null) selectedKey = refs.firstOrNull()?.key
    }
    LaunchedEffect(refs) {
        if (refs.none { it.key == selectedKey }) {
            selectedKey = refs.firstOrNull()?.key
        }
    }

    fun persist(updated: List<ScheduleRule>) {
        rules = updated
        scope.launch {
            withContext(Dispatchers.IO) {
                ScheduleStore(context).saveAll(updated)
                ConnectionSchedule.reschedule(context)
            }
            onChanged()
        }
    }

    SectionCard(
        title = L10n.t("جدولة الاتصال"),
        icon = Icons.Rounded.Schedule
    ) {
        Text(
            text = L10n.t(
                "اتصال ببروفايل محدد أو فصل في وقت وأيام تختارها. " +
                    "المنبهات غير دقيقة توفيراً للبطارية، فقد يتأخر التنفيذ " +
                    "دقائق، وإن غاب إذن VPN يصلك إشعار للضغط والاتصال. " +
                    "الفصل اليدوي يلغي تنفيذ الجدولة الجارية دون مسح " +
                    "القواعد المستقبلية."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                ScheduleAction.CONNECT to L10n.t("اتصال"),
                ScheduleAction.DISCONNECT to L10n.t("فصل")
            ).forEach { (option, label) ->
                val selected = action == option
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) hero.primary
                            else hero.surfaceHi.copy(alpha = 0.6f)
                        )
                        .border(1.dp, hero.line, RoundedCornerShape(12.dp))
                        .clickable { action = option }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selected) hero.onPrimary else hero.textLo,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        if (action == ScheduleAction.CONNECT) {
            Spacer(Modifier.height(10.dp))
            if (refs.isEmpty()) {
                Text(
                    text = L10n.t("أضف بروفايلاً أولاً لجدولة الاتصال به."),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
            }
            refs.forEach { ref ->
                val selected = selectedKey == ref.key
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) hero.primary.copy(alpha = 0.12f)
                            else hero.surfaceHi.copy(alpha = 0.45f)
                        )
                        .border(
                            1.dp,
                            if (selected) hero.primary else hero.line,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { selectedKey = ref.key }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = ref.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = hero.textHi,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = ref.kindLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(modifier = Modifier.weight(1f)) {
                SettingsTextField(
                    value = hourText,
                    onValueChange = {
                        hourText = it.filter { c -> c.isDigit() }.take(2)
                    },
                    label = L10n.t("الساعة (0-23)"),
                    keyboardType = KeyboardType.Number
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                SettingsTextField(
                    value = minuteText,
                    onValueChange = {
                        minuteText = it.filter { c -> c.isDigit() }.take(2)
                    },
                    label = L10n.t("الدقيقة (0-59)"),
                    keyboardType = KeyboardType.Number
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val dayLabels = listOf(
            L10n.t("الاثنين"), L10n.t("الثلاثاء"), L10n.t("الأربعاء"),
            L10n.t("الخميس"), L10n.t("الجمعة"), L10n.t("السبت"),
            L10n.t("الأحد")
        )
        dayLabels.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { label ->
                    val bit = dayLabels.indexOf(label)
                    val selected = daysMask and (1 shl bit) != 0
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) hero.primary
                                else hero.surfaceHi.copy(alpha = 0.6f)
                            )
                            .border(1.dp, hero.line, RoundedCornerShape(10.dp))
                            .clickable {
                                daysMask = if (selected) {
                                    daysMask and (1 shl bit).inv()
                                } else {
                                    daysMask or (1 shl bit)
                                }
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) hero.onPrimary else hero.textLo,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1
                        )
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(6.dp))
        }
        ToggleRow(
            icon = Icons.Rounded.Schedule,
            title = L10n.t("تفعيل القاعدة"),
            subtitle = L10n.t("القاعدة المعطلة تبقى محفوظة ولا تُنفَّذ"),
            checked = enabled,
            onCheckedChange = { enabled = it }
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                val hour = hourText.toIntOrNull()
                val minute = minuteText.toIntOrNull()
                val ref = refs.firstOrNull { it.key == selectedKey }
                when {
                    hour == null || hour !in 0..23 ||
                        minute == null || minute !in 0..59 ->
                        onNotice(L10n.t("اكتب وقتاً صحيحاً بنظام 24 ساعة."), true)
                    daysMask == 0 ->
                        onNotice(L10n.t("اختر يوماً واحداً على الأقل."), true)
                    action == ScheduleAction.CONNECT && ref == null ->
                        onNotice(L10n.t("اختر بروفايلاً للاتصال المجدول."), true)
                    else -> {
                        val rule = ScheduleRule(
                            id = editingId ?: UUID.randomUUID().toString(),
                            enabled = enabled,
                            action = action,
                            modeName = if (action == ScheduleAction.CONNECT) {
                                ref!!.mode.name
                            } else {
                                ""
                            },
                            profileId = if (action == ScheduleAction.CONNECT) {
                                ref!!.id
                            } else {
                                ""
                            },
                            profileName = if (action == ScheduleAction.CONNECT) {
                                ref!!.name
                            } else {
                                ""
                            },
                            hour = hour,
                            minute = minute,
                            daysMask = daysMask
                        )
                        val updated = if (editingId == null) {
                            rules + rule
                        } else {
                            rules.map { if (it.id == rule.id) rule else it }
                        }
                        editingId = null
                        persist(updated)
                        onNotice(L10n.t("تم حفظ قاعدة الجدولة."), false)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (editingId == null) L10n.t("إضافة قاعدة جدولة")
                else L10n.t("حفظ تعديل الجدولة")
            )
        }
        if (editingId != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { editingId = null },
                modifier = Modifier.fillMaxWidth()
            ) { Text(L10n.t("إلغاء التعديل")) }
        }
        rules.forEach { rule ->
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(hero.surfaceHi.copy(alpha = 0.6f))
                    .border(1.dp, hero.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = scheduleRuleLabel(rule),
                        style = MaterialTheme.typography.titleSmall,
                        color = hero.textHi
                    )
                    Text(
                        text = scheduleDaysLabel(rule.daysMask),
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = { value ->
                        persist(
                            rules.map {
                                if (it.id == rule.id) it.copy(enabled = value) else it
                            }
                        )
                    }
                )
                IconButton(onClick = {
                    editingId = rule.id
                    action = rule.action
                    selectedKey = refs.firstOrNull {
                        it.mode.name == rule.modeName && it.id == rule.profileId
                    }?.key ?: selectedKey
                    hourText = rule.hour.toString()
                    minuteText = "%02d".format(rule.minute)
                    daysMask = rule.daysMask
                    enabled = rule.enabled
                }) {
                    Icon(
                        Icons.Rounded.Edit,
                        contentDescription = L10n.t("تعديل قاعدة الجدولة"),
                        tint = hero.primary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(onClick = {
                    if (editingId == rule.id) editingId = null
                    persist(rules.filterNot { it.id == rule.id })
                    onNotice(L10n.t("تم حذف قاعدة الجدولة."), false)
                }) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = L10n.t("حذف قاعدة الجدولة"),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

private fun scheduleRuleLabel(rule: ScheduleRule): String {
    val time = "%02d:%02d".format(rule.hour, rule.minute)
    return if (rule.action == ScheduleAction.CONNECT) {
        L10n.t("اتصال بـ «${rule.profileName}» الساعة $time")
    } else {
        L10n.t("فصل الاتصال الساعة $time")
    }
}

private fun scheduleDaysLabel(daysMask: Int): String {
    if (daysMask == ScheduleLogic.ALL_DAYS) return L10n.t("كل يوم")
    val labels = listOf(
        L10n.t("الاثنين"), L10n.t("الثلاثاء"), L10n.t("الأربعاء"),
        L10n.t("الخميس"), L10n.t("الجمعة"), L10n.t("السبت"),
        L10n.t("الأحد")
    )
    return labels.filterIndexed { index, _ ->
        daysMask and (1 shl index) != 0
    }.joinToString("، ")
}
