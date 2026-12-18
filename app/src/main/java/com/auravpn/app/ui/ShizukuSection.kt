package com.auravpn.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.auravpn.app.data.Hostname
import com.auravpn.app.shizuku.ShizukuLogic
import com.auravpn.app.shizuku.ShizukuManager
import com.auravpn.app.shizuku.ShizukuState
import kotlinx.coroutines.launch

/**
 * قسم Shizuku الاختياري في الإعدادات (1.11.0).
 *
 * Shizuku يمنح التطبيق صلاحية shell دون روت إن ثبّته المستخدم وفعّله
 * ومنح الصلاحية؛ بدونه يعمل التطبيق كاملاً كما هو. المزايا هنا:
 * Private DNS على مستوى النظام، Always-on/Kill Switch من داخل
 * التطبيق، وإعفاء بطارية بضغطة. قراءة SSID دون موقع تتم في قواعد
 * الشبكة عبر ShizukuManager تلقائياً عند توفره.
 */
@Composable
internal fun ShizukuSection(onNotice: (String, Boolean) -> Unit) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var state by remember { mutableStateOf(ShizukuManager.state(context)) }
    var busy by remember { mutableStateOf(false) }
    var privateDns by remember { mutableStateOf<ShizukuLogic.PrivateDnsState?>(null) }
    var alwaysOn by remember { mutableStateOf<ShizukuLogic.AlwaysOnState?>(null) }
    var customHost by remember { mutableStateOf("") }
    var customError by remember { mutableStateOf<String?>(null) }
    var batteryExempt by remember { mutableStateOf(isBatteryExemptNow(context)) }
    // تحذير صريح قبل تفعيل Always-on/Lockdown: true = Kill Switch
    var pendingAlwaysOnWarning by remember { mutableStateOf<Boolean?>(null) }

    fun refresh() {
        state = ShizukuManager.state(context)
        batteryExempt = isBatteryExemptNow(context)
        if (state == ShizukuState.READY) {
            scope.launch {
                privateDns = ShizukuManager.privateDnsState(context)
                alwaysOn = ShizukuManager.alwaysOnState(context)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) { refresh() }

    fun runOp(successMessage: String, block: suspend () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val ok = block()
            busy = false
            if (ok) {
                onNotice(successMessage, false)
            } else {
                onNotice(
                    L10n.t("تعذّر تنفيذ العملية عبر Shizuku. تأكد أن خدمته ") +
                        L10n.t("مشغّلة وأن الصلاحية ممنوحة، ثم حاول تاني."),
                    true
                )
            }
            refresh()
        }
    }

    // تحديث الحالة المتوقعة لحارس Kill Switch عند ضبطها من التطبيق،
    // حتى لا ينبّه الحارس على تغيير مقصود من أحمد نفسه.
    fun rememberExpected(alwaysOn: Boolean, lockdown: Boolean) {
        val settings = com.auravpn.app.data.AppSettings(context)
        settings.shizukuPack = settings.shizukuPack.copy(
            expectedAlwaysOn = alwaysOn,
            expectedLockdown = lockdown
        )
    }

    SectionCard(title = "Shizuku", icon = Icons.Rounded.Terminal) {
        Text(
            text = L10n.t("Shizuku اختياري تماماً: يمنح Hero VPN صلاحية نظام ") +
                L10n.t("محدودة دون روت لضبط Private DNS وVPN الدائم وقراءة اسم ") +
                L10n.t("شبكة Wi-Fi دون إذن موقع. التطبيق يعمل كاملاً بدونه."),
            style = MaterialTheme.typography.bodySmall,
            color = hero.textLo
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = L10n.t("الحالة: ") + when (state) {
                ShizukuState.NOT_INSTALLED -> L10n.t("Shizuku غير مثبّت")
                ShizukuState.NOT_RUNNING ->
                    L10n.t("مثبّت لكن خدمته غير مشغّلة — افتح Shizuku وفعّله")
                ShizukuState.NO_PERMISSION ->
                    L10n.t("الخدمة مشغّلة، بانتظار منح الصلاحية")
                ShizukuState.READY -> L10n.t("متصل والصلاحية ممنوحة")
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (state == ShizukuState.READY) hero.primary else hero.textHi
        )
        Spacer(Modifier.height(10.dp))
        when (state) {
            ShizukuState.NOT_INSTALLED -> {
                Text(
                    text = L10n.t("ثبّت Shizuku من متجر Play أو من صفحته الرسمية، ") +
                        L10n.t("ثم فعّله من داخل تطبيقه (عبر Wi-Fi أو كمبيوتر ") +
                        L10n.t("حسب إصدار أندرويد)، وارجع هنا لمنح الصلاحية."),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.textLo
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    Button(
                        onClick = { openUrl(context, SHIZUKU_PLAY_URL) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = hero.primary,
                            contentColor = hero.onPrimary
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text(L10n.t("تثبيت Shizuku"), maxLines = 1) }
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(
                        onClick = { openUrl(context, SHIZUKU_GUIDE_URL) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = hero.textHi
                        )
                    ) { Text(L10n.t("دليل التفعيل"), maxLines = 1) }
                }
            }
            ShizukuState.NOT_RUNNING -> {
                Row {
                    Button(
                        onClick = { openShizukuApp(context) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = hero.primary,
                            contentColor = hero.onPrimary
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) { Text(L10n.t("فتح Shizuku"), maxLines = 1) }
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(
                        onClick = { refresh() },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = hero.textHi
                        )
                    ) { Text(L10n.t("تحديث الحالة"), maxLines = 1) }
                }
            }
            ShizukuState.NO_PERMISSION -> {
                Button(
                    onClick = {
                        val started = ShizukuManager.requestPermission { granted ->
                            if (granted) {
                                onNotice(L10n.t("مُنحت صلاحية Shizuku."), false)
                            } else {
                                onNotice(
                                    L10n.t("لم تُمنح صلاحية Shizuku؛ المزايا ") +
                                        L10n.t("الاختيارية ستبقى متوقفة."),
                                    true
                                )
                            }
                            refresh()
                        }
                        if (!started) {
                            onNotice(
                                L10n.t("تعذّر طلب الصلاحية. تأكد أن خدمة ") +
                                    L10n.t("Shizuku مشغّلة ومحدّثة."),
                                true
                            )
                            refresh()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    ),
                    shape = RoundedCornerShape(14.dp)
                ) { Text(L10n.t("طلب صلاحية Shizuku"), maxLines = 1) }
            }
            ShizukuState.READY -> Unit
        }

        if (state == ShizukuState.READY) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Private DNS",
                style = MaterialTheme.typography.titleSmall,
                color = hero.textHi
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = L10n.t("DNS مشفّر على مستوى النظام كله، يعمل حتى دون VPN. ") +
                    L10n.t("تنبيه: هذا إعداد نظام يبقى بعد إغلاق التطبيق حتى ") +
                    L10n.t("تغيّره أنت من هنا أو من إعدادات أندرويد."),
                style = MaterialTheme.typography.bodySmall,
                color = hero.gold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = L10n.t("الحالي: ") + when {
                    privateDns == null -> L10n.t("جاري القراءة…")
                    privateDns!!.isHostnameMode -> privateDns!!.hostname ?: ""
                    privateDns!!.isOff -> L10n.t("مغلق")
                    else -> L10n.t("تلقائي")
                },
                style = MaterialTheme.typography.bodySmall,
                color = hero.textLo
            )
            Spacer(Modifier.height(8.dp))
            ChoiceRow(
                title = L10n.t("تلقائي"),
                subtitle = L10n.t("وضع أندرويد الافتراضي"),
                selected = privateDns?.isAutomatic == true,
                onClick = {
                    runOp(L10n.t("رجع Private DNS للوضع التلقائي.")) {
                        ShizukuManager.setPrivateDns(context, null)
                    }
                }
            )
            ShizukuLogic.PRIVATE_DNS_PROVIDERS.forEach { (name, host) ->
                ChoiceRow(
                    title = name,
                    subtitle = host + if (name == "AdGuard") {
                        L10n.t(" — يحجب الإعلانات")
                    } else {
                        ""
                    },
                    selected = privateDns?.isHostnameMode == true &&
                        privateDns?.hostname == host,
                    onClick = {
                        runOp(L10n.t("تم ضبط Private DNS على $name.")) {
                            ShizukuManager.setPrivateDns(context, host)
                        }
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            SettingsTextField(
                value = customHost,
                onValueChange = { customHost = it; customError = null },
                label = L10n.t("خادم Private DNS مخصص (hostname)")
            )
            customError?.let { message ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.danger
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    val host = customHost.trim().lowercase()
                    if (!Hostname.isValid(host)) {
                        customError = L10n.t(
                            "اسم مضيف غير صالح: اكتبه كاسم نطاق مثل dns.example.com"
                        )
                    } else {
                        runOp(L10n.t("تم ضبط Private DNS المخصص.")) {
                            ShizukuManager.setPrivateDns(context, host)
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = hero.textHi)
            ) { Text(L10n.t("تطبيق الخادم المخصص"), maxLines = 1) }

            Spacer(Modifier.height(16.dp))
            Text(
                text = L10n.t("VPN الدائم وحظر التسريب"),
                style = MaterialTheme.typography.titleSmall,
                color = hero.textHi
            )
            Spacer(Modifier.height(8.dp))
            ToggleRow(
                icon = Icons.Rounded.PowerSettingsNew,
                title = "Always-on VPN",
                subtitle = L10n.t("أندرويد يبقي Hero VPN متصلاً ويعيد تشغيله ") +
                    L10n.t("تلقائياً. يحتاج بروفايلاً يعمل وبطارية مستثناة"),
                checked = alwaysOn?.app == context.packageName,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        pendingAlwaysOnWarning = false
                    } else {
                        runOp(L10n.t("تم إيقاف VPN الدائم.")) {
                            rememberExpected(false, false)
                            ShizukuManager.setAlwaysOn(context, false)
                        }
                    }
                }
            )
            Spacer(Modifier.height(10.dp))
            ToggleRow(
                icon = Icons.Rounded.Lock,
                title = "Kill Switch",
                subtitle = L10n.t("حظر كل الاتصالات إن سقط النفق، فلا يتسرب ") +
                    L10n.t("ترافيك خارج VPN. يفعّل VPN الدائم معه"),
                checked = alwaysOn?.lockdown == true &&
                    alwaysOn?.app == context.packageName,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        pendingAlwaysOnWarning = true
                    } else {
                        runOp(L10n.t("تم إيقاف Kill Switch.")) {
                            rememberExpected(alwaysOn?.app == context.packageName, false)
                            ShizukuManager.setLockdown(context, false)
                        }
                    }
                }
            )
            Spacer(Modifier.height(10.dp))
            ActionRow(
                icon = Icons.Rounded.BatteryFull,
                title = L10n.t("استثناء البطارية"),
                subtitle = if (batteryExempt) {
                    L10n.t("مفعّل: النظام لن يوقف النفق لتوفير البطارية")
                } else {
                    L10n.t("تفعيل فوري عبر Shizuku دون شاشات وسيطة")
                },
                actionLabel = if (batteryExempt) L10n.t("مفعّل") else L10n.t("تفعيل"),
                enabled = !batteryExempt && !busy,
                onClick = {
                    runOp(L10n.t("تم استثناء Hero VPN من تحسين البطارية.")) {
                        ShizukuManager.requestBatteryWhitelist(context)
                    }
                }
            )
            ShizukuPackSection(
                busy = busy,
                runOp = { message, block -> runOp(message, block) },
                onNotice = onNotice
            )
            if (busy) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = hero.primary,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = L10n.t("جاري التنفيذ عبر Shizuku…"),
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
            }
        }
    }

    pendingAlwaysOnWarning?.let { lockdown ->
        AlertDialog(
            onDismissRequest = { pendingAlwaysOnWarning = null },
            containerColor = hero.surface,
            title = {
                Text(
                    if (lockdown) {
                        L10n.t("تحذير قبل تفعيل Kill Switch")
                    } else {
                        L10n.t("تحذير قبل تفعيل VPN الدائم")
                    },
                    color = hero.textHi
                )
            },
            text = {
                Text(
                    text = if (lockdown) {
                        L10n.t("Kill Switch يحظر كل اتصالات الجهاز إن سقط النفق أو فصلته يدوياً، ") +
                            L10n.t("فقد يبقى الجهاز بلا إنترنت تماماً حتى يعود النفق أو توقف الحظر. ") +
                            L10n.t("للتراجع: أوقف Kill Switch من هنا، أو من إعدادات أندرويد ← الشبكة ← VPN ← Hero VPN وأوقف «حظر الاتصالات دون VPN». ") +
                            L10n.t("تفعيله يفعّل VPN الدائم معه.")
                    } else {
                        L10n.t("VPN الدائم يجعل أندرويد يعيد تشغيل Hero VPN تلقائياً، ") +
                            L10n.t("فالفصل اليدوي قد لا يبقى مفصولاً، وإن تعذر الاتصال بالسيرفر قد يتأثر الإنترنت حتى ينجح النفق. ") +
                            L10n.t("للتراجع: أوقفه من هنا، أو من إعدادات أندرويد ← الشبكة ← VPN ← Hero VPN وأوقف «VPN دائم التشغيل».")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = hero.textHi
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingAlwaysOnWarning = null
                        if (lockdown) {
                            runOp(L10n.t("تم تفعيل Kill Switch.")) {
                                rememberExpected(true, true)
                                ShizukuManager.setLockdown(context, true)
                            }
                        } else {
                            runOp(L10n.t("تم تفعيل VPN الدائم لـ Hero VPN.")) {
                                rememberExpected(true, alwaysOn?.lockdown == true)
                                ShizukuManager.setAlwaysOn(context, true)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.danger,
                        contentColor = hero.onPrimary
                    )
                ) { Text(L10n.t("تفعيل رغم ذلك")) }
            },
            dismissButton = {
                TextButton(onClick = { pendingAlwaysOnWarning = null }) {
                    Text(L10n.t("إلغاء"), color = hero.textLo)
                }
            }
        )
    }
}

private const val SHIZUKU_PLAY_URL =
    "https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api"
private const val SHIZUKU_GUIDE_URL = "https://shizuku.rikka.app/guide/setup/"

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun openShizukuApp(context: Context) {
    val intent = context.packageManager
        .getLaunchIntentForPackage(ShizukuLogic.MANAGER_PACKAGE)
    if (intent != null) {
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    } else {
        openUrl(context, SHIZUKU_GUIDE_URL)
    }
}

private fun isBatteryExemptNow(context: Context): Boolean {
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}
