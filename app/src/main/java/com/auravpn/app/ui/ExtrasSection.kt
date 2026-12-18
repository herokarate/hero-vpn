package com.auravpn.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.auravpn.app.data.AppLockStore
import com.auravpn.app.data.LockTimeout
import com.auravpn.app.data.ProfileSort
import com.auravpn.app.data.UsageStatsStore
import com.auravpn.app.vpn.SpeedPhase
import com.auravpn.app.vpn.SpeedTestMath
import com.auravpn.app.vpn.SpeedTestProgress
import com.auravpn.app.vpn.SpeedTestResult
import com.auravpn.app.vpn.SpeedTester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** لغات الواجهة المدعومة: الرمز واسمها بلغتها. */
val HERO_LANGUAGES: List<Pair<String, String>> = listOf(
    "system" to L10n.t("حسب النظام"),
    "ar" to L10n.t("العربية"),
    "en" to "English",
    "fr" to "Français",
    "es" to "Español",
    "tr" to "Türkçe",
    "fa" to L10n.t("فارسی"),
    "ur" to L10n.t("اردو"),
    "ru" to "Русский"
)

@Composable
private fun ExtrasCard(
    icon: ImageVector,
    title: String,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(colors.surface)
            .padding(horizontal = 16.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = colors.primary,
                    modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface)
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
fun LanguageSection(language: String, onLanguageChange: (String) -> Unit) {
    ExtrasCard(Icons.Rounded.Language, L10n.t("لغة التطبيق")) {
        Text(
            L10n.t("تُطبق اللغة فوراً مع اتجاه الواجهة المناسب لها."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        HERO_LANGUAGES.chunked(3).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { (code, label) ->
                    val selected = language == code
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .clickable { onLanguageChange(code) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun BatterySaverSection(enabled: Boolean, onChange: (Boolean) -> Unit) {
    ExtrasCard(Icons.Rounded.BatterySaver, L10n.t("توفير البطارية")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(L10n.t("تقليل النشاط عند إطفاء الشاشة"),
                    style = MaterialTheme.typography.bodyLarge)
                Text(
                    L10n.t("عدادات السرعة والفحوصات الدورية تبطأ كثيراً والشاشة مطفأة، ") +
                        L10n.t("دون قطع النفق أو إطالة keepalive فوق حد آمن لشبكات UDP."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = enabled, onCheckedChange = onChange)
        }
    }
}

@Composable
fun SpeedTestSection(connected: Boolean) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<SpeedTestProgress?>(null) }
    var result by remember { mutableStateOf<SpeedTestResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    ExtrasCard(Icons.Rounded.Speed, L10n.t("اختبار السرعة")) {
        Text(
            if (connected) {
                L10n.t("يقيس البينج والتنزيل والرفع عبر النفق الحالي ") +
                    L10n.t("(نحو 15 MB بيانات، عبر Cloudflare).")
            } else {
                L10n.t("غير متصل الآن: القياس سيكون على شبكتك العادية دون نفق ") +
                    L10n.t("(نحو 15 MB بيانات، عبر Cloudflare).")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        progress?.takeIf { running }?.let { p ->
            Text(
                when (p.phase) {
                    SpeedPhase.PING -> L10n.t("قياس البينج…")
                    SpeedPhase.DOWNLOAD -> L10n.t("قياس التنزيل…") +
                        (p.currentMbps?.let { " ${SpeedTestMath.formatMbps(it)}" } ?: "")
                    SpeedPhase.UPLOAD -> L10n.t("قياس الرفع…") +
                        (p.currentMbps?.let { " ${SpeedTestMath.formatMbps(it)}" } ?: "")
                    SpeedPhase.DONE -> L10n.t("اكتمل القياس")
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(6.dp))
            val fraction = p.fraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(10.dp))
        }
        result?.let { r ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SpeedStat(L10n.t("البينج"), r.ping?.medianMs?.let { "$it ms" } ?: "—")
                SpeedStat(L10n.t("التنزيل"), SpeedTestMath.formatMbps(r.downloadMbps))
                SpeedStat(L10n.t("الرفع"), SpeedTestMath.formatMbps(r.uploadMbps))
            }
            Spacer(Modifier.height(10.dp))
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
        }
        if (running) {
            OutlinedButton(
                onClick = { job?.cancel(); running = false; progress = null },
                modifier = Modifier.fillMaxWidth()
            ) { Text(L10n.t("إلغاء القياس")) }
        } else {
            Button(
                onClick = {
                    running = true
                    error = null
                    result = null
                    job = scope.launch {
                        try {
                            result = SpeedTester().run { p -> progress = p }
                        } catch (e: Exception) {
                            if (e !is kotlinx.coroutines.CancellationException) {
                                error = e.message ?: L10n.t("تعذر قياس السرعة. حاول تاني.")
                            }
                        } finally {
                            running = false
                            progress = null
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(L10n.t("بدء اختبار السرعة")) }
        }
    }
}

@Composable
private fun SpeedStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun UsageSection() {
    val context = LocalContext.current
    var refresh by remember { mutableStateOf(0) }
    var summary by remember {
        mutableStateOf<com.auravpn.app.data.UsageSummary?>(null)
    }
    LaunchedEffect(refresh) {
        summary = withContext(Dispatchers.IO) {
            UsageStatsStore(context).summary(days = 30)
        }
    }
    ExtrasCard(Icons.Rounded.BarChart, L10n.t("إحصائيات الاستهلاك")) {
        val current = summary
        if (current == null) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp))
        } else if (current.isEmpty) {
            Text(
                L10n.t("لا استهلاك مسجلاً بعد. يبدأ التسجيل أثناء الاتصال."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SpeedStat(L10n.t("تنزيل 30 يوماً"),
                    SpeedTestMath.formatBytes(current.totalDownloadBytes))
                SpeedStat(L10n.t("رفع 30 يوماً"),
                    SpeedTestMath.formatBytes(current.totalUploadBytes))
                SpeedStat(L10n.t("المجموع"), SpeedTestMath.formatBytes(current.totalBytes))
            }
            Spacer(Modifier.height(12.dp))
            val days = current.perDay.takeLast(14)
            val peak = days.maxOfOrNull { it.totalBytes }?.coerceAtLeast(1L) ?: 1L
            val barColor = MaterialTheme.colorScheme.primary
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
            ) {
                if (days.isEmpty()) return@Canvas
                val slot = size.width / days.size
                days.forEachIndexed { index, day ->
                    val h = (day.totalBytes.toFloat() / peak) * size.height
                    drawRect(
                        color = barColor,
                        topLeft = Offset(index * slot + slot * 0.2f, size.height - h),
                        size = Size(slot * 0.6f, h.coerceAtLeast(2f))
                    )
                }
            }
            Text(
                L10n.t("آخر 14 يوماً — البيانات محلية على جهازك فقط."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            current.perMode.entries.sortedByDescending { it.value.totalBytes }
                .forEach { (mode, usage) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            SpeedTestMath.formatBytes(usage.totalBytes),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = {
                UsageStatsStore(context).clear()
                refresh++
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(L10n.t("مسح الإحصائيات")) }
    }
}

@Composable
fun AppLockSection(onNotice: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val store = remember { AppLockStore(context) }
    var enabled by remember { mutableStateOf(store.enabled) }
    var hasPin by remember { mutableStateOf(store.hasPin) }
    var showSetPin by remember { mutableStateOf(false) }

    ExtrasCard(Icons.Rounded.Lock, L10n.t("قفل التطبيق")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(L10n.t("قفل ببصمة أو PIN"),
                    style = MaterialTheme.typography.bodyLarge)
                Text(
                    L10n.t("يُطلب عند فتح التطبيق والعودة إليه بعد مهلة. ") +
                        L10n.t("لا يعطّل فصل النفق من الإشعار أو البلاطة."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = { value ->
                    if (value && !hasPin) {
                        showSetPin = true
                    } else {
                        enabled = value
                        store.enabled = value
                    }
                }
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showSetPin = true }) {
                Text(if (hasPin) L10n.t("تغيير PIN") else L10n.t("تعيين PIN"))
            }
            if (hasPin) {
                OutlinedButton(onClick = {
                    store.clearPin()
                    store.enabled = false
                    enabled = false
                    hasPin = false
                    onNotice(L10n.t("تم إيقاف قفل التطبيق وحذف PIN."), false)
                }) { Text(L10n.t("حذف PIN")) }
            }
        }
        Text(
            L10n.t("مهلة القفل بعد الخلفية: ${store.lockTimeout.label}"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LockTimeout.entries.forEach { timeout ->
                val selected = store.lockTimeout == timeout
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable { store.lockTimeout = timeout }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        timeout.label,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    if (showSetPin) {
        var pin by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showSetPin = false },
            title = { Text(L10n.t("تعيين PIN لقفل التطبيق")) },
            text = {
                Column {
                    Text(L10n.t("من 4 إلى 8 أرقام. يُحفظ مجزّأً ولا يمكن استرجاعه."))
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
                        label = { Text("PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = { confirm = it.filter { c -> c.isDigit() }.take(8) },
                        label = { Text(L10n.t("تأكيد PIN")) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true
                    )
                    pinError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        pin.length !in 4..8 ->
                            pinError = L10n.t("PIN لازم يكون من 4 إلى 8 أرقام.")
                        pin != confirm ->
                            pinError = L10n.t("PIN والتأكيد غير متطابقين.")
                        else -> {
                            runCatching { store.setPin(pin) }
                                .onSuccess {
                                    hasPin = true
                                    enabled = true
                                    store.enabled = true
                                    showSetPin = false
                                    onNotice(L10n.t("تم تفعيل قفل التطبيق."), false)
                                }
                                .onFailure {
                                    pinError = L10n.t("تعذر حفظ PIN. حاول تاني.")
                                }
                        }
                    }
                }) { Text(L10n.t("حفظ")) }
            },
            dismissButton = {
                TextButton(onClick = { showSetPin = false }) { Text(L10n.t("إلغاء")) }
            }
        )
    }
}

/** بحث فوري + ترتيب لقوائم البروفايلات. */
@Composable
fun ProfileListControls(
    query: String,
    onQueryChange: (String) -> Unit,
    sort: ProfileSort,
    onSortChange: (ProfileSort) -> Unit
) {
    Column {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text(L10n.t("بحث في البروفايلات")) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileSort.entries.forEach { option ->
                val selected = sort == option
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable { onSortChange(option) }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        option.label,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
fun FavoriteButton(isFavorite: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle) {
        Icon(
            if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
            contentDescription = if (isFavorite) L10n.t("إزالة من المفضلة") else L10n.t("إضافة للمفضلة"),
            tint = if (isFavorite) MaterialTheme.colorScheme.tertiary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** تنسيق زمن قياس للعرض بجانب البروفايل. */
fun formatLatency(latencyMs: Long?): String =
    latencyMs?.let { String.format(Locale.US, "%d ms", it) } ?: ""
