package com.auravpn.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.auravpn.app.data.AppSettings
import com.auravpn.app.update.UpdateChecker
import com.auravpn.app.update.UpdateManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * متحكم التحديث التلقائي: حالة الفحص والتنزيل والتثبيت لتعرضها
 * الواجهة (حوار التحديث في الشاشة الرئيسية وقسم التحديثات في
 * الإعدادات). المنطق النقي في update/UpdateChecker والشبكة
 * والتنزيل في update/UpdateManager.
 *
 * الفحص التلقائي عند فتح التطبيق مرة كل 24 ساعة كحد أقصى وصامت
 * عند الفشل؛ الفحص اليدوي من الإعدادات يظهر نتيجته دائماً برسالة
 * عربية دقيقة (تحديث متاح/على الأحدث/إصدارك أحدث من المنشور).
 */
class UpdateController(
    context: Context,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val settings = AppSettings(appContext)

    /** إصدار التطبيق الحالي كما يعلنه النظام (مثل 1.9.0). */
    val currentVersion: UpdateChecker.AppVersion? =
        UpdateManager.currentVersion(appContext)

    var autoCheckEnabled by mutableStateOf(settings.autoUpdateCheck)
        private set
    var checking by mutableStateOf(false)
        private set
    var downloading by mutableStateOf(false)
        private set
    var downloadProgress by mutableStateOf<Float?>(null)
        private set
    var downloadedBytes by mutableStateOf(0L)
        private set
    var downloadTotalBytes by mutableStateOf(0L)
        private set

    /** تحديث متاح جاهز للعرض/التنزيل، أو null. */
    var available by mutableStateOf<UpdateChecker.CheckOutcome.UpdateAvailable?>(null)
        private set
    var showUpdateDialog by mutableStateOf(false)
        private set

    /** رسالة نتيجة فحص يدوي أو خطأ، تُعرض في حوار قصير. */
    var message by mutableStateOf<String?>(null)
        private set
    var messageIsError by mutableStateOf(false)
        private set

    /** التنزيل جاهز لكن إذن تثبيت التطبيقات غير ممنوح بعد. */
    var needsInstallPermission by mutableStateOf(false)
        private set

    /** ملف APK المنزَّل والمتحقق منه، جاهز لفتح المثبّت. */
    var downloadedFile by mutableStateOf<File?>(null)
        private set

    var lastCheckAtMs by mutableStateOf(settings.lastUpdateCheckAtMs)
        private set
    var lastCheckStatus by mutableStateOf(settings.lastUpdateCheckStatus)
        private set

    private var downloader: UpdateManager.ApkDownloader? = null
    private var downloadJob: Job? = null

    fun updateAutoCheckEnabled(enabled: Boolean) {
        autoCheckEnabled = enabled
        settings.autoUpdateCheck = enabled
    }

    /** فحص تلقائي عند فتح التطبيق إن حان موعده وكان مفعّلاً. */
    fun maybeAutoCheck() {
        if (UpdateChecker.shouldAutoCheck(
                enabled = settings.autoUpdateCheck,
                lastCheckAtMs = settings.lastUpdateCheckAtMs,
                nowMs = System.currentTimeMillis()
            )
        ) {
            check(manual = false)
        }
    }

    /** فحص يدوي فوري من الإعدادات؛ نتيجته تظهر دائماً. */
    fun checkNow() = check(manual = true)

    private fun check(manual: Boolean) {
        if (checking || downloading) return
        val current = currentVersion
        if (current == null) {
            if (manual) showMessage(
                L10n.t("تعذر قراءة إصدار التطبيق الحالي، فلا يمكن فحص التحديثات."),
                isError = true
            )
            return
        }
        checking = true
        scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val release = UpdateManager.fetchLatestRelease(
                        current.toString()
                    )
                    UpdateChecker.evaluate(
                        current, release, UpdateManager.supportedAbis()
                    )
                }
                recordCheck(outcomeStatus(outcome))
                when (outcome) {
                    is UpdateChecker.CheckOutcome.UpdateAvailable -> {
                        available = outcome
                        downloadedFile = null
                        needsInstallPermission = false
                        val snoozed = UpdateChecker.isSnoozed(
                            version = outcome.release.version,
                            snoozedVersion = settings.snoozedUpdateVersion,
                            snoozeUntilMs = settings.updateSnoozeUntilMs,
                            nowMs = System.currentTimeMillis()
                        )
                        // اليدوي يتجاهل التأجيل؛ التلقائي يحترمه
                        if (manual || !snoozed) showUpdateDialog = true
                    }
                    is UpdateChecker.CheckOutcome.UpToDate -> {
                        available = null
                        if (manual) showMessage(
                            L10n.t("أنت على أحدث إصدار (${outcome.current}). ") +
                                L10n.t("لا يوجد تحديث جديد."),
                            isError = false
                        )
                    }
                    is UpdateChecker.CheckOutcome.CurrentNewer -> {
                        available = null
                        if (manual) showMessage(
                            L10n.t("إصدارك الحالي (${outcome.current}) أحدث من أحدث ") +
                                L10n.t("إصدار منشور على GitHub (${outcome.published})، ") +
                                L10n.t("فلا يوجد تحديث لتنزيله. ستظهر التحديثات هنا ") +
                                L10n.t("بمجرد نشر إصدار أحدث من إصدارك."),
                            isError = false
                        )
                    }
                    is UpdateChecker.CheckOutcome.NoSuitableAsset -> {
                        available = null
                        if (manual) showMessage(
                            L10n.t("يوجد إصدار أحدث (${outcome.release.version}) لكن ") +
                                L10n.t("لا يحتوي ملف APK مناسباً لمعمارية جهازك. ") +
                                L10n.t("جرّب لاحقاً أو نزّله يدوياً من صفحة الإصدارات."),
                            isError = true
                        )
                    }
                }
            } catch (e: Exception) {
                val text = e.message
                    ?: L10n.t("تعذر فحص التحديثات. تأكد من الاتصال وجرّب تاني.")
                recordCheck(text)
                // الفشل التلقائي صامت؛ اليدوي يشرح السبب
                if (manual) showMessage(text, isError = true)
            } finally {
                checking = false
            }
        }
    }

    private fun outcomeStatus(outcome: UpdateChecker.CheckOutcome): String =
        when (outcome) {
            is UpdateChecker.CheckOutcome.UpdateAvailable ->
                L10n.t("يوجد تحديث جديد: ${outcome.release.version}")
            is UpdateChecker.CheckOutcome.UpToDate ->
                L10n.t("أنت على أحدث إصدار (${outcome.current})")
            is UpdateChecker.CheckOutcome.CurrentNewer ->
                L10n.t("إصدارك ${outcome.current} أحدث من المنشور ${outcome.published}")
            is UpdateChecker.CheckOutcome.NoSuitableAsset ->
                L10n.t("يوجد إصدار ${outcome.release.version} بلا APK مناسب لجهازك")
        }

    private fun recordCheck(status: String) {
        val now = System.currentTimeMillis()
        settings.lastUpdateCheckAtMs = now
        settings.lastUpdateCheckStatus = status
        lastCheckAtMs = now
        lastCheckStatus = status
    }

    private fun showMessage(text: String, isError: Boolean) {
        message = text
        messageIsError = isError
    }

    fun dismissMessage() {
        message = null
    }

    /** «لاحقاً»: إخفاء تنبيه هذا الإصدار ليوم كامل. */
    fun snooze() {
        available?.let { update ->
            settings.snoozedUpdateVersion = update.release.version.toString()
            settings.updateSnoozeUntilMs =
                System.currentTimeMillis() + UpdateChecker.SNOOZE_MS
        }
        showUpdateDialog = false
    }

    fun dismissUpdateDialog() {
        showUpdateDialog = false
    }

    /** فتح حوار التحديث من قسم الإعدادات إن كان متاحاً. */
    fun openUpdateDialog() {
        if (available != null) showUpdateDialog = true
    }

    /**
     * بدء تنزيل التحديث ثم فتح المثبّت. إن غاب إذن تثبيت
     * التطبيقات نعرض شرحه أولاً بدل الفشل الصامت.
     */
    fun startDownload() {
        val update = available ?: return
        if (downloading) return
        downloadedFile?.let { file ->
            // منزَّل ومتحقق منه من قبل: افتح المثبّت مباشرة
            launchInstaller(file)
            return
        }
        if (!UpdateManager.canRequestInstall(appContext)) {
            needsInstallPermission = true
            return
        }
        needsInstallPermission = false
        downloading = true
        downloadProgress = 0f
        downloadedBytes = 0L
        downloadTotalBytes = update.asset.sizeBytes
        val activeDownloader = UpdateManager.ApkDownloader()
        downloader = activeDownloader
        downloadJob = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    activeDownloader.download(
                        context = appContext,
                        release = update.release,
                        asset = update.asset,
                        onProgress = { downloaded, total ->
                            // تحديث الحالة من خيط التنزيل آمن في Compose
                            downloadedBytes = downloaded
                            downloadTotalBytes = total
                            downloadProgress =
                                if (total > 0) downloaded.toFloat() / total
                                else null
                        }
                    )
                }
                downloadedFile = file
                launchInstaller(file)
            } catch (e: UpdateManager.DownloadCancelledException) {
                showMessage(L10n.t("أُلغي تنزيل التحديث."), isError = false)
            } catch (e: Exception) {
                showMessage(
                    e.message ?: L10n.t("تعذر تنزيل التحديث. جرّب تاني."),
                    isError = true
                )
            } finally {
                downloading = false
                downloadProgress = null
                downloader = null
                downloadJob = null
            }
        }
    }

    fun cancelDownload() {
        downloader?.cancel()
    }

    /** فتح صفحة إذن «تثبيت تطبيقات غير معروفة» لهذا التطبيق. */
    fun openInstallPermissionSettings() {
        runCatching {
            appContext.startActivity(
                UpdateManager.installPermissionIntent(appContext)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            showMessage(
                L10n.t("تعذر فتح صفحة الإذن. افتح إعدادات الهاتف، ثم التطبيقات، ") +
                    L10n.t("ثم Hero VPN، واسمح بتثبيت التطبيقات غير المعروفة."),
                isError = true
            )
        }
    }

    private fun launchInstaller(file: File) {
        runCatching { UpdateManager.launchInstaller(appContext, file) }
            .onFailure {
                showMessage(
                    L10n.t("تم تنزيل التحديث والتحقق منه، لكن تعذر فتح المثبّت. ") +
                        L10n.t("اضغط «تنزيل وتثبيت» مرة تانية."),
                    isError = true
                )
            }
    }
}

/** حوارات التحديث: تنبيه الإصدار الجديد ورسائل نتيجة الفحص. */
@Composable
fun UpdateDialogs(controller: UpdateController) {
    val hero = LocalHeroColors.current
    val update = controller.available

    if (controller.showUpdateDialog && update != null) {
        val release = update.release
        val asset = update.asset
        AlertDialog(
            onDismissRequest = {
                if (!controller.downloading) controller.snooze()
            },
            containerColor = hero.surface,
            title = {
                Text(
                    L10n.t("يوجد تحديث جديد: ${release.version}"),
                    color = hero.textHi
                )
            },
            text = {
                Column {
                    Text(
                        L10n.t("إصدارك الحالي ${controller.currentVersion}، ") +
                            L10n.t("والجديد ${release.version} ") +
                            "(${formatUpdateBytes(asset.sizeBytes)}). " +
                            L10n.t("التثبيت يتم فوق النسخة الحالية وبياناتك وبروفايلاتك ") +
                            L10n.t("تفضل زي ما هي، وأندرويد نفسه يتحقق أن توقيع ") +
                            L10n.t("الملف يطابق توقيع نسختك قبل التثبيت."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = hero.textLo
                    )
                    if (release.notes.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            L10n.t("ما الجديد:"),
                            style = MaterialTheme.typography.titleSmall,
                            color = hero.textHi
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            release.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = hero.textLo,
                            modifier = Modifier
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState())
                        )
                    }
                    if (asset.sha256 != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            L10n.t("سيتم التحقق من بصمة SHA-256 للملف بعد التنزيل."),
                            style = MaterialTheme.typography.bodySmall,
                            color = hero.textLo
                        )
                    }
                    if (controller.needsInstallPermission) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            L10n.t("قبل التنزيل، أندرويد يحتاج إذنك مرة واحدة: ") +
                                L10n.t("اسمح لـ Hero VPN بتثبيت التطبيقات غير ") +
                                L10n.t("المعروفة من الصفحة التي ستفتح، ثم ارجع ") +
                                L10n.t("واضغط «تنزيل وتثبيت» مرة تانية."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = hero.warning
                        )
                    }
                    if (controller.downloading) {
                        Spacer(Modifier.height(12.dp))
                        val progress = controller.downloadProgress
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                                color = hero.primary
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = hero.primary
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            L10n.t("جاري التنزيل: ") +
                                L10n.t("${formatUpdateBytes(controller.downloadedBytes)} من ") +
                                formatUpdateBytes(controller.downloadTotalBytes),
                            style = MaterialTheme.typography.bodySmall,
                            color = hero.textLo
                        )
                    } else if (controller.downloadedFile != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            L10n.t("تم تنزيل التحديث والتحقق منه. أكمل التثبيت ") +
                                L10n.t("في شاشة النظام، أو اضغط «فتح المثبّت» ") +
                                L10n.t("إن أغلقتها."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = hero.connected
                        )
                    }
                }
            },
            confirmButton = {
                when {
                    controller.downloading -> TextButton(
                        onClick = { controller.cancelDownload() }
                    ) { Text(L10n.t("إلغاء التنزيل"), color = hero.danger) }
                    controller.needsInstallPermission -> Button(
                        onClick = { controller.openInstallPermissionSettings() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = hero.primary,
                            contentColor = hero.onPrimary
                        )
                    ) { Text(L10n.t("فتح إعدادات الإذن")) }
                    controller.downloadedFile != null -> Button(
                        onClick = { controller.startDownload() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = hero.primary,
                            contentColor = hero.onPrimary
                        )
                    ) { Text(L10n.t("فتح المثبّت")) }
                    else -> Button(
                        onClick = { controller.startDownload() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = hero.primary,
                            contentColor = hero.onPrimary
                        )
                    ) { Text(L10n.t("تنزيل وتثبيت")) }
                }
            },
            dismissButton = {
                if (!controller.downloading) {
                    TextButton(onClick = { controller.snooze() }) {
                        Text(L10n.t("لاحقاً"), color = hero.textLo)
                    }
                }
            }
        )
    }

    controller.message?.let { text ->
        AlertDialog(
            onDismissRequest = { controller.dismissMessage() },
            containerColor = hero.surface,
            title = {
                Text(
                    if (controller.messageIsError) L10n.t("التحديثات")
                    else L10n.t("التحديثات"),
                    color = hero.textHi
                )
            },
            text = {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = hero.textLo
                )
            },
            confirmButton = {
                Button(
                    onClick = { controller.dismissMessage() },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    )
                ) { Text(L10n.t("تمام")) }
            }
        )
    }
}

/** قسم «التحديثات» في الإعدادات: تفعيل تلقائي، فحص الآن، آخر حالة. */
@Composable
fun UpdateSettingsSection(controller: UpdateController) {
    SectionCard(title = L10n.t("التحديثات"), icon = Icons.Rounded.CloudDownload) {
        ToggleRow(
            icon = Icons.Rounded.RestartAlt,
            title = L10n.t("فحص التحديثات تلقائياً"),
            subtitle = L10n.t("عند فتح التطبيق، مرة كل 24 ساعة كحد أقصى، من ") +
                L10n.t("إصدارات GitHub الرسمية فقط ودون إرسال أي بيانات عنك"),
            checked = controller.autoCheckEnabled,
            onCheckedChange = { controller.updateAutoCheckEnabled(it) }
        )
        Spacer(Modifier.height(10.dp))
        ActionRow(
            icon = Icons.Rounded.CloudDownload,
            title = if (controller.checking) L10n.t("جاري فحص التحديثات…")
            else L10n.t("فحص التحديثات الآن"),
            subtitle = buildString {
                append(L10n.t("الإصدار الحالي: ${controller.currentVersion ?: L10n.t("غير معروف")}"))
                if (controller.lastCheckAtMs > 0) {
                    append(L10n.t("\nآخر فحص: ${formatCheckTime(controller.lastCheckAtMs)}"))
                    if (controller.lastCheckStatus.isNotBlank()) {
                        append(" — ${controller.lastCheckStatus}")
                    }
                } else {
                    append(L10n.t("\nلم يتم فحص التحديثات بعد"))
                }
            },
            actionLabel = if (controller.checking) "…" else L10n.t("فحص"),
            enabled = !controller.checking && !controller.downloading,
            onClick = { controller.checkNow() }
        )
        controller.available?.let { update ->
            Spacer(Modifier.height(10.dp))
            ActionRow(
                icon = Icons.Rounded.Info,
                title = L10n.t("تحديث متاح: ${update.release.version}"),
                subtitle = L10n.t("اضغط لعرض ملاحظات الإصدار وتنزيله وتثبيته"),
                actionLabel = L10n.t("عرض"),
                onClick = { controller.openUpdateDialog() }
            )
        }
    }
}

private fun formatUpdateBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> String.format(
        Locale.US, "%.1f MB", bytes / (1024.0 * 1024)
    )
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatCheckTime(atMs: Long): String =
    SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(atMs))
