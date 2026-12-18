package com.auravpn.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.auravpn.app.data.AppSettings
import com.auravpn.app.data.ShizukuPackSettings
import com.auravpn.app.shizuku.ShizukuLogic
import com.auravpn.app.shizuku.ShizukuManager
import com.auravpn.app.shizuku.ShizukuPackMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * حزمة Shizuku الاختيارية داخل قسم Shizuku: Private DNS حسب الشبكة،
 * حارس Kill Switch، استهلاك لكل تطبيق، تقييد خلفية، إعفاء Data
 * Saver، صلاحيات التطبيق، وSoftAP بحدوده الصريحة.
 */
@Composable
internal fun ShizukuPackSection(
    busy: Boolean,
    runOp: (String, suspend () -> Boolean) -> Unit,
    onNotice: (String, Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsStore = remember { AppSettings(context) }
    var pack by remember { mutableStateOf(settingsStore.shizukuPack) }
    var dataSaverExempt by remember { mutableStateOf<Boolean?>(null) }
    var usageRows by remember { mutableStateOf<List<Pair<String, Long>>?>(null) }
    var usageLoading by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var showApps by remember { mutableStateOf(false) }
    var softApSsid by remember { mutableStateOf("HeroVPN") }
    var softApPass by remember { mutableStateOf("") }

    fun save(next: ShizukuPackSettings) {
        pack = next.sanitized()
        settingsStore.shizukuPack = pack
        if (pack.needsMonitor) {
            com.auravpn.app.vpn.NetworkRulesMonitor.start(context)
            com.auravpn.app.vpn.NetworkRulesMonitor.evaluateNow(context)
        }
    }

    LaunchedEffect(Unit) {
        dataSaverExempt = ShizukuManager.dataSaverExempt(context)
    }

    Spacer(Modifier.height(18.dp))
    Text(
        text = L10n.t("Private DNS حسب الشبكة"),
        style = MaterialTheme.typography.titleSmall,
        color = hero.textHi
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = L10n.t("يبدّل Private DNS النظامي تلقائياً بين Wi-Fi وبيانات الموبايل. إعداد نظام يبقى حتى تغيّره، والرجوع للتلقائي من هنا دائماً."),
        style = MaterialTheme.typography.bodySmall,
        color = hero.textLo
    )
    Spacer(Modifier.height(8.dp))
    ToggleRow(
        icon = Icons.Rounded.Wifi,
        title = L10n.t("تفعيل القاعدة"),
        subtitle = L10n.t("تُطبق عند تغيّر الشبكة ما دامت عملية التطبيق حية"),
        checked = pack.dnsByNetwork,
        onCheckedChange = { save(pack.copy(dnsByNetwork = it)) }
    )
    if (pack.dnsByNetwork) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Wi-Fi",
            style = MaterialTheme.typography.bodyMedium,
            color = hero.textHi
        )
        DnsHostChoices(
            selected = pack.wifiDnsHost,
            onSelect = { save(pack.copy(wifiDnsHost = it)) }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = L10n.t("بيانات الموبايل"),
            style = MaterialTheme.typography.bodyMedium,
            color = hero.textHi
        )
        DnsHostChoices(
            selected = pack.cellularDnsHost,
            onSelect = { save(pack.copy(cellularDnsHost = it)) }
        )
        Spacer(Modifier.height(8.dp))
        ToggleRow(
            icon = Icons.Rounded.Wifi,
            title = L10n.t("رجوع للتلقائي عند فصل النفق"),
            subtitle = L10n.t("عند غياب نفق نشط يرجع Private DNS لوضع أندرويد التلقائي"),
            checked = pack.dnsRevertOnDisconnect,
            onCheckedChange = { save(pack.copy(dnsRevertOnDisconnect = it)) }
        )
    }

    Spacer(Modifier.height(18.dp))
    Text(
        text = L10n.t("حارس Kill Switch"),
        style = MaterialTheme.typography.titleSmall,
        color = hero.textHi
    )
    Spacer(Modifier.height(8.dp))
    ToggleRow(
        icon = Icons.Rounded.Lock,
        title = L10n.t("تنبيه عند تغيّر VPN الدائم خارج التطبيق"),
        subtitle = L10n.t("يراقب الحالة التي ضبطتها من هنا وينبّهك مرة واحدة إن تغيّرت، دون فرض تلقائي"),
        checked = pack.killSwitchGuard,
        onCheckedChange = { save(pack.copy(killSwitchGuard = it)) }
    )
    if (pack.killSwitchGuard &&
        (pack.expectedAlwaysOn || pack.expectedLockdown)
    ) {
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                runOp(L10n.t("أُعيد تفعيل VPN الدائم كما ضبطته.")) {
                    ShizukuPackMonitor.reapplyExpected(context)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
        ) { Text(L10n.t("إعادة تفعيل الحالة المضبوطة"), maxLines = 1) }
    }

    Spacer(Modifier.height(18.dp))
    Text(
        text = L10n.t("استهلاك البيانات لكل تطبيق"),
        style = MaterialTheme.typography.titleSmall,
        color = hero.textHi
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = L10n.t("من إحصاءات النظام لآخر 30 يوماً، محلياً فقط. قد تختلف النسبة داخل النفق حسب الجهاز."),
        style = MaterialTheme.typography.bodySmall,
        color = hero.textLo
    )
    Spacer(Modifier.height(8.dp))
    RowChoiceGb(
        selected = pack.dataAlertGb,
        onSelect = { save(pack.copy(dataAlertGb = it)) }
    )
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = {
            if (usageLoading) return@OutlinedButton
            usageLoading = true
            scope.launch {
                val usage = ShizukuManager.uidUsage(context)
                usageRows = usage?.let { rows ->
                    withContext(Dispatchers.IO) {
                        rows.take(15).map { row ->
                            val label = context.packageManager
                                .getPackagesForUid(row.uid)
                                ?.firstOrNull()
                                ?.let { pkg ->
                                    runCatching {
                                        val info = context.packageManager
                                            .getApplicationInfo(pkg, 0)
                                        context.packageManager
                                            .getApplicationLabel(info).toString()
                                    }.getOrDefault(pkg)
                                } ?: "UID ${row.uid}"
                            label to row.totalBytes
                        }
                    }
                }
                usageLoading = false
                if (usage == null) {
                    onNotice(
                        L10n.t("تعذّرت قراءة إحصاءات الاستهلاك عبر Shizuku."),
                        true
                    )
                }
            }
        },
        enabled = !usageLoading,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
    ) {
        Text(
            if (usageLoading) {
                L10n.t("جاري القراءة…")
            } else {
                L10n.t("عرض أعلى التطبيقات استهلاكاً")
            },
            maxLines = 1
        )
    }
    usageRows?.forEach { (label, bytes) ->
        val over = pack.dataAlertGb > 0 &&
            bytes >= pack.dataAlertGb.toLong() * 1024 * 1024 * 1024
        Spacer(Modifier.height(6.dp))
        Text(
            text = "$label — ${formatUsageBytes(bytes)}" +
                if (over) " ⚠" else "",
            style = MaterialTheme.typography.bodySmall,
            color = if (over) hero.danger else hero.textLo
        )
    }

    Spacer(Modifier.height(18.dp))
    Text(
        text = L10n.t("تقييد بيانات الخلفية"),
        style = MaterialTheme.typography.titleSmall,
        color = hero.textHi
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = L10n.t("يمنع خلفية التطبيق على الشبكات المقيدة فقط، وقد يؤخر إشعاراته ومزامنته. الإلغاء من هنا في أي وقت."),
        style = MaterialTheme.typography.bodySmall,
        color = hero.gold
    )
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = {
            showApps = !showApps
            if (showApps && apps == null) {
                scope.launch {
                    apps = withContext(Dispatchers.IO) {
                        loadInstalledApps(context)
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
    ) {
        Text(
            if (showApps) {
                L10n.t("إخفاء التطبيقات")
            } else {
                L10n.t("اختيار تطبيقات للتقييد")
            },
            maxLines = 1
        )
    }
    if (showApps) {
        val list = apps
        if (list == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = L10n.t("جاري القراءة…"),
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
        } else {
            list.take(60).forEach { app ->
                val restricted = app.packageName in pack.restrictedPackages
                Spacer(Modifier.height(6.dp))
                ToggleRow(
                    icon = Icons.Rounded.DataUsage,
                    title = app.label,
                    subtitle = app.packageName,
                    checked = restricted,
                    onCheckedChange = { restrict ->
                        runOp(
                            if (restrict) {
                                L10n.t("قُيّدت بيانات خلفية التطبيق.")
                            } else {
                                L10n.t("أُلغي تقييد بيانات خلفية التطبيق.")
                            }
                        ) {
                            val ok = ShizukuManager.setBackgroundRestricted(
                                context, app.packageName, restrict
                            )
                            if (ok) {
                                save(
                                    pack.copy(
                                        restrictedPackages = if (restrict) {
                                            pack.restrictedPackages + app.packageName
                                        } else {
                                            pack.restrictedPackages - app.packageName
                                        }
                                    )
                                )
                            }
                            ok
                        }
                    }
                )
            }
        }
    }

    Spacer(Modifier.height(18.dp))
    Text(
        text = L10n.t("صلاحيات وإعفاءات Hero VPN"),
        style = MaterialTheme.typography.titleSmall,
        color = hero.textHi
    )
    Spacer(Modifier.height(8.dp))
    ToggleRow(
        icon = Icons.Rounded.DataUsage,
        title = L10n.t("إعفاء من موفّر البيانات"),
        subtitle = L10n.t("يبقي خلفية النفق تعمل وData Saver مشغّل"),
        checked = dataSaverExempt == true,
        onCheckedChange = { exempt ->
            runOp(
                if (exempt) {
                    L10n.t("أُعفي Hero VPN من موفّر البيانات.")
                } else {
                    L10n.t("أُلغي إعفاء موفّر البيانات.")
                }
            ) {
                val ok = ShizukuManager.setDataSaverExempt(context, exempt)
                if (ok) dataSaverExempt = exempt
                ok
            }
        }
    )
    Spacer(Modifier.height(8.dp))
    ActionRow(
        icon = Icons.Rounded.Notifications,
        title = L10n.t("إذن الإشعارات"),
        subtitle = L10n.t("منح فوري عبر Shizuku دون شاشات وسيطة"),
        actionLabel = L10n.t("منح"),
        enabled = !busy,
        onClick = {
            runOp(L10n.t("مُنح إذن الإشعارات.")) {
                ShizukuManager.grantOwnNotifications(context)
            }
        }
    )

    Spacer(Modifier.height(18.dp))
    Text(
        text = L10n.t("نقطة وصول SoftAP"),
        style = MaterialTheme.typography.titleSmall,
        color = hero.textHi
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = L10n.t("حد صريح: Shizuku يرفع نقطة وصول فقط، لا يفعّل مشاركة إنترنت النظام ولا يمرر ترافيك العملاء داخل النفق؛ ذلك يحتاج روت. للمشاركة الفعلية استخدم مشاركة الكمبيوتر بالبروكسي."),
        style = MaterialTheme.typography.bodySmall,
        color = hero.gold
    )
    Spacer(Modifier.height(8.dp))
    SettingsTextField(
        value = softApSsid,
        onValueChange = { softApSsid = it },
        label = "SSID"
    )
    Spacer(Modifier.height(8.dp))
    SettingsTextField(
        value = softApPass,
        onValueChange = { softApPass = it },
        label = L10n.t("كلمة مرور WPA2 (8 أحرف فأكثر)")
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            if (!ShizukuLogic.isSafeSoftApSsid(softApSsid.trim()) ||
                !ShizukuLogic.isSafeSoftApPassphrase(softApPass)
            ) {
                onNotice(
                    L10n.t("اسم الشبكة أو كلمة المرور بصيغة غير مقبولة."),
                    true
                )
            } else {
                runOp(L10n.t("بدأت نقطة الوصول SoftAP.")) {
                    ShizukuManager.startSoftAp(
                        context, softApSsid.trim(), softApPass
                    )
                }
            }
        },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = hero.primary,
            contentColor = hero.onPrimary
        ),
        shape = RoundedCornerShape(14.dp)
    ) { Text(L10n.t("تشغيل SoftAP"), maxLines = 1) }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = {
            runOp(L10n.t("أُوقفت نقطة الوصول SoftAP.")) {
                ShizukuManager.stopSoftAp(context)
            }
        },
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
    ) { Text(L10n.t("إيقاف SoftAP"), maxLines = 1) }
}

@Composable
private fun DnsHostChoices(selected: String, onSelect: (String) -> Unit) {
    ChoiceRow(
        title = L10n.t("تلقائي"),
        subtitle = L10n.t("وضع أندرويد الافتراضي"),
        selected = selected.isEmpty(),
        onClick = { onSelect("") }
    )
    ShizukuLogic.PRIVATE_DNS_PROVIDERS.forEach { (name, host) ->
        ChoiceRow(
            title = name,
            subtitle = host,
            selected = selected == host,
            onClick = { onSelect(host) }
        )
    }
}

@Composable
private fun RowChoiceGb(selected: Int, onSelect: (Int) -> Unit) {
    listOf(0, 1, 5, 10, 50).forEach { gb ->
        ChoiceRow(
            title = if (gb == 0) {
                L10n.t("بلا حد تنبيه")
            } else {
                L10n.t("تنبيه عند %1\$s جيجا").replace("%1\$s", gb.toString())
            },
            subtitle = L10n.t("يُعلَّم التطبيق المتجاوز في القائمة"),
            selected = selected == gb,
            onClick = { onSelect(gb) }
        )
    }
}

private fun formatUsageBytes(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024 * 1024)
    if (gb >= 0.1) return String.format(Locale.US, "%.2f GB", gb)
    val mb = bytes / (1024.0 * 1024)
    return String.format(Locale.US, "%.1f MB", mb)
}
