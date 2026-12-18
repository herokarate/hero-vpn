package com.auravpn.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.auravpn.app.data.ProfileExporter
import java.io.File

/**
 * طلب تصدير بروفايل واحد كملف مستقل لمشاركته مع شخص آخر.
 * [buildFile] يبني الملف حسب اختيار تضمين بيانات الدخول
 * (OpenVPN فقط؛ بقية البروتوكولات تتجاهل الوسيط)، ونصه نفسه
 * هو ما يُنسخ/يُشارك كنص لكل الأنواع (SSH JSON وOpenVPN
 * config ورابط Xray/TUIC).
 */
data class ProfileExportRequest(
    val profileName: String,
    val kindLabel: String,
    val buildFile: (includeCredentials: Boolean) -> ProfileExporter.ExportFile,
    val showIncludeCredentials: Boolean = false,
    val extraNote: String? = null
)

/**
 * حوار تصدير بروفايل: تحذير واضح أولاً، ثم مشاركة الملف عبر
 * Sharesheet أو حفظه في ملف أو نسخ نصه/مشاركته كنص.
 * محتوى الملف لا يُسجَّل في أي سجل.
 */
@Composable
fun ProfileExportDialog(
    request: ProfileExportRequest,
    onDismiss: () -> Unit,
    onMessage: (String, Boolean) -> Unit
) {
    val hero = LocalHeroColors.current
    val context = LocalContext.current
    // الافتراضي دائماً: لا تضمين لبيانات الدخول المحفوظة
    var includeCredentials by remember { mutableStateOf(false) }
    var pendingSave by remember {
        mutableStateOf<ProfileExporter.ExportFile?>(null)
    }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val file = pendingSave
        pendingSave = null
        if (uri == null || file == null) return@rememberLauncherForActivityResult
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(file.content.toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("unwritable")
            onMessage(L10n.t("تم حفظ ملف البروفايل: ${file.fileName}"), false)
            onDismiss()
        } catch (e: Exception) {
            onMessage(L10n.t("تعذر حفظ ملف البروفايل. جرّب تاني."), true)
        }
    }

    fun buildOrReport(): ProfileExporter.ExportFile? = try {
        request.buildFile(includeCredentials)
    } catch (e: IllegalArgumentException) {
        onMessage(e.message ?: L10n.t("تعذر تجهيز ملف التصدير."), true)
        null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = hero.surface,
        title = {
            Text(
                L10n.t("تصدير بروفايل ${request.kindLabel}"),
                color = hero.textHi
            )
        },
        text = {
            Column {
                Text(
                    request.profileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = hero.textHi
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    ProfileExporter.WARNING,
                    style = MaterialTheme.typography.bodyMedium,
                    color = hero.warning
                )
                request.extraNote?.let { note ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = hero.textLo
                    )
                }
                if (request.showIncludeCredentials) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                L10n.t("تضمين اسم المستخدم وكلمة المرور"),
                                style = MaterialTheme.typography.titleSmall,
                                color = hero.textHi
                            )
                            Text(
                                L10n.t("الافتراضي لا. فعّله فقط إن كنت تثق تماماً ") +
                                    L10n.t("بمن سيرسل إليه الملف؛ من يملكه سيتصل ") +
                                    L10n.t("ببيانات دخولك مباشرة."),
                                style = MaterialTheme.typography.bodySmall,
                                color = hero.textLo
                            )
                        }
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Switch(
                            checked = includeCredentials,
                            onCheckedChange = { includeCredentials = it }
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val file = buildOrReport() ?: return@Button
                        if (shareExportFile(context, file)) {
                            onDismiss()
                        } else {
                            onMessage(L10n.t("تعذر فتح المشاركة. جرّب الحفظ في ملف."), true)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = hero.primary,
                        contentColor = hero.onPrimary
                    )
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null)
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    Text(L10n.t("مشاركة الملف"))
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val file = buildOrReport() ?: return@OutlinedButton
                        pendingSave = file
                        saveLauncher.launch(file.fileName)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = hero.textHi
                    )
                ) {
                    Icon(
                        Icons.Rounded.SaveAlt,
                        contentDescription = null,
                        tint = hero.primary
                    )
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    Text(L10n.t("حفظ في ملف"))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    L10n.t("نسخ النص يضع بيانات الاتصال الحساسة في الحافظة — الصقه فقط حيث تثق، وامسحه بعدها."),
                    style = MaterialTheme.typography.bodySmall,
                    color = hero.warning
                )
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            val file = buildOrReport() ?: return@OutlinedButton
                            val clipboard = context.getSystemService(
                                Context.CLIPBOARD_SERVICE
                            ) as ClipboardManager
                            val clip = ClipData.newPlainText(
                                "Hero VPN", file.content.trimEnd()
                            )
                            // وسم حساسية: أندرويد 13+ يخفي المعاينة
                            if (android.os.Build.VERSION.SDK_INT >= 33) {
                                clip.description.extras =
                                    android.os.PersistableBundle().apply {
                                        putBoolean(
                                            android.content.ClipDescription
                                                .EXTRA_IS_SENSITIVE, true
                                        )
                                    }
                            }
                            clipboard.setPrimaryClip(clip)
                            onMessage(
                                L10n.t("تم نسخ نص التصدير. الصقه فقط لمن تثق به وامسح الحافظة بعدها."),
                                false
                            )
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = hero.textHi
                        )
                    ) {
                        Icon(
                            Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = hero.primary
                        )
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Text(L10n.t("نسخ نص التصدير"))
                    }
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    OutlinedButton(
                        onClick = {
                            val file = buildOrReport() ?: return@OutlinedButton
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, file.content.trimEnd())
                            }
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(
                                        intent, L10n.t("مشاركة نص البروفايل")
                                    )
                                )
                            }.onSuccess { onDismiss() }
                                .onFailure {
                                    onMessage(L10n.t("تعذر فتح المشاركة."), true)
                                }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = hero.textHi
                        )
                    ) {
                        Icon(
                            Icons.Rounded.Share,
                            contentDescription = null,
                            tint = hero.primary
                        )
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Text(L10n.t("مشاركة كنص"))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(L10n.t("إلغاء"), color = hero.textLo)
            }
        }
    )
}

/**
 * يكتب ملف التصدير في كاش التطبيق ويشاركه عبر Sharesheet
 * بـ FileProvider. الملف في مجلد خاص لا يراه غير التطبيق
 * ومن يختاره المستخدم في المشاركة.
 */
private fun shareExportFile(
    context: Context,
    file: ProfileExporter.ExportFile
): Boolean = runCatching {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    // تنظيف صادرات سابقة حتى لا تبقى ملفات بيانات اعتماد في الكاش
    dir.listFiles()?.forEach { runCatching { it.delete() } }
    val target = File(dir, file.fileName)
    target.writeText(file.content, Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        target
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = file.mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.fileName)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, L10n.t("مشاركة ملف البروفايل")))
    true
}.getOrDefault(false)
