package com.auravpn.app.ui

import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auravpn.app.data.readBytesBounded
import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.vpn.Feedback
import com.auravpn.app.data.ProfileListLogic
import com.auravpn.app.vpn.ProfileCatalog
import com.auravpn.app.vpn.VpnMode
import com.auravpn.app.vpn.ProfileConnectState
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.SshConnectionMethod
import com.auravpn.app.data.ProfileExporter
import com.auravpn.app.data.parseDnsList
import com.auravpn.app.data.withFingerprintsAfterEdit
import com.auravpn.app.data.SshProfile
import com.auravpn.app.data.SshProfileStore
import com.auravpn.app.data.OpenVpnFile
import com.auravpn.app.data.TlsTunnelFile
import com.auravpn.app.ssh.SshPhase
import com.auravpn.app.ssh.SshTunnelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * قسم وضع TLS/SSH: بروفايلات محفوظة مشفّرة، استيراد ملف/لصق JSON
 * (بروفايل سكربت السيرفر)، إضافة يدوية بحساب SSH/TLS جاهز
 * (host + بورت 443 + مستخدم + كلمة مرور تكفي)، وسجل اتصال مختصر.
 */
@Composable
fun SshSection(
    manualSignal: Int = 0,
    profiles: List<SshProfile>,
    selected: SshProfile?,
    phase: SshPhase,
    onProfilesChange: (List<SshProfile>) -> Unit,
    onSelect: (SshProfile) -> Unit,
    connectStateFor: (SshProfile) -> ProfileConnectState,
    onConnectToggle: (SshProfile) -> Unit,
    onMessage: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SshProfileStore(context) }
    var showPaste by remember { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(false) }
    // زر «SSH مجاني» يفتح نموذج الإضافة جاهزاً (443 + طريقة SNI)
    androidx.compose.runtime.LaunchedEffect(manualSignal) {
        if (manualSignal > 0) showManual = true
    }
    var exportProfile by remember { mutableStateOf<SshProfile?>(null) }
    var editProfile by remember { mutableStateOf<SshProfile?>(null) }
    var deleteProfile by remember { mutableStateOf<SshProfile?>(null) }
    val colors = MaterialTheme.colorScheme

    val metaStore = remember { ProfileMetaStore(context) }
    var profileQuery by remember { mutableStateOf("") }
    var profileSort by remember { mutableStateOf(metaStore.sortFor("SSH_TLS")) }
    var favoritesVersion by remember { mutableStateOf(0) }
    val displayedProfiles = remember(
        profiles, profileQuery, profileSort, favoritesVersion
    ) {
        ProfileListLogic.searchAndSort(
            profiles, profileQuery, profileSort,
            idOf = { it.id },
            nameOf = { it.name },
            createdAtOf = {
                metaStore.createdAtMs(ProfileMetaStore.key("SSH_TLS", it.id))
            },
            latencyOf = {
                metaStore.latencyMs(ProfileMetaStore.key("SSH_TLS", it.id))
            },
            favoriteOf = {
                metaStore.isFavorite(ProfileMetaStore.key("SSH_TLS", it.id))
            }
        )
    }

    fun importJson(text: String) {
        scope.launch {
            try {
                val profile = withContext(Dispatchers.IO) {
                    val parsed = SshProfile.parse(text)
                    store.upsert(parsed)
                    parsed
                }
                onProfilesChange(store.loadAll())
                onSelect(profile)
                onMessage(L10n.t("تم استيراد البروفايل: ${profile.name} — اضغط زر الاتصال."), false)
                Feedback.emit(context, FeedbackEvent.SUCCESS)
            } catch (e: IllegalArgumentException) {
                onMessage(e.message ?: L10n.t("بروفايل غير صالح."), true)
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر استيراد البروفايل. تأكد من صيغة JSON وحاول تاني."), true)
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val displayName = runCatching {
                    context.contentResolver.query(
                        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                }.getOrNull()
                if (TlsTunnelFile.isTlsTunnelFileName(displayName)) {
                    onMessage(TlsTunnelFile.MESSAGE, true)
                    return@launch
                }
                if (OpenVpnFile.isOpenVpnFileName(displayName)) {
                    onMessage(OpenVpnFile.MESSAGE, true)
                    return@launch
                }
                val text = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        it.readBytesBounded(512 * 1024)
                    } ?: throw IllegalStateException("unreadable")
                    require(bytes.size <= 512 * 1024) { "too large" }
                    bytes.toString(Charsets.UTF_8)
                }
                importJson(text)
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر قراءة ملف البروفايل المختار."), true)
            }
        }
    }


    // ---- التراجع عن حذف بروفايل (Undo) ----
    var pendingUndo by remember { mutableStateOf<PendingProfileDelete<SshProfile>?>(null) }

    fun finalizePendingDelete(
        pending: PendingProfileDelete<SshProfile>,
        force: Boolean = false
    ) {
        if (!force && pendingUndo !== pending) return
        pendingUndo = pendingDeleteAfterExpiry(pendingUndo, pending)
        scope.launch {
            withContext(Dispatchers.IO) {
                ProfileDeleteUndo.finalizeDelete(context, VpnMode.SSH_TLS, pending.profileId)
            }
        }
    }

    fun undoDelete(pending: PendingProfileDelete<SshProfile>) {
        if (pendingUndo !== pending) return
        pendingUndo = null
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                store.upsert(pending.profile)
                ProfileDeleteUndo.restore(
                    context, VpnMode.SSH_TLS, pending.profileId, pending.associations
                )
                store.loadAll()
            }
            favoritesVersion++
            onProfilesChange(list)
            if (pending.wasSelected) onSelect(pending.profile)
            onMessage(L10n.t("تمت استعادة بروفايل ${pending.profileName}."), false)
            Feedback.emit(context, FeedbackEvent.RESTORED)
        }
    }

    LaunchedEffect(pendingUndo) {
        val pending = pendingUndo ?: return@LaunchedEffect
        delay(DELETE_UNDO_TIMEOUT_MS)
        finalizePendingDelete(pending)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(colors.surface)
            .border(1.dp, colors.outline.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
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
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = L10n.t("بروفايلات TLS/SSH"),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (profiles.isEmpty())
                L10n.t("استورد بروفايل سيرفرك (JSON) أو أضف حساب SSH/TLS يدوياً — host وبورت 443 ومستخدم وكلمة مرور تكفي.")
            else
                L10n.t("محفوظة مشفّرة على الجهاز. اختر بروفايلاً واضغط زر الاتصال."),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )

        if (profiles.size > 1) {
            Spacer(Modifier.height(10.dp))
            ProfileListControls(
                query = profileQuery,
                onQueryChange = { profileQuery = it },
                sort = profileSort,
                onSortChange = {
                    profileSort = it
                    metaStore.setSortFor("SSH_TLS", it)
                }
            )
        }
        LazyProfileList(
            displayedProfiles,
            key = { it.id },
            undoIndex = pendingUndo?.let { pending ->
                inlineUndoInsertionIndex(
                    currentProfileIds = displayedProfiles.map { it.id },
                    displayedIndex = pending.displayedIndex,
                    previousProfileId = pending.previousProfileId,
                    nextProfileId = pending.nextProfileId
                )
            },
            undoContent = {
                pendingUndo?.let { pending ->
                    DeleteUndoInlineRow(
                        profileName = pending.profileName,
                        onUndo = { undoDelete(pending) },
                        onDismiss = { finalizePendingDelete(pending) }
                    )
                }
            }
        ) { profile ->
            val isSelected = profile.id == selected?.id
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        if (isSelected) colors.primary.copy(alpha = 0.10f)
                        else colors.surfaceVariant.copy(alpha = 0.55f)
                    )
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) colors.primary
                        else colors.outline.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .clickable { onSelect(profile) }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfilePowerButton(
                    state = connectStateFor(profile),
                    selected = isSelected,
                    onClick = { onConnectToggle(profile) }
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium.copy(
                            lineHeight = 21.sp
                        ),
                        color = colors.onSurface,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(profile.host)
                            append(":")
                            append(if (profile.tlsEnabled) profile.tlsPort else profile.sshPort)
                            append(if (profile.tlsEnabled) " · TLS/SSH" else " · SSH")
                            append(" · ${profile.effectiveMethod().label}")
                            if (profile.effectiveMethod() == SshConnectionMethod.SNI)
                                append(": ${profile.effectiveSni()}")
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = 15.sp,
                            textDirection = TextDirection.Ltr
                        ),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FavoriteButton(
                    isFavorite = metaStore.isFavorite(
                        ProfileMetaStore.key("SSH_TLS", profile.id)
                    ),
                    onToggle = {
                        metaStore.toggleFavorite(
                            ProfileMetaStore.key("SSH_TLS", profile.id)
                        )
                        favoritesVersion++
                    }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileConnectStatus(
                    state = connectStateFor(profile),
                    onClick = { onConnectToggle(profile) },
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { editProfile = profile },
                    enabled = connectStateFor(profile) ==
                        ProfileConnectState.DISCONNECTED,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = L10n.t("تعديل البروفايل"),
                        tint = colors.primary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    onClick = { exportProfile = profile },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = L10n.t("تصدير البروفايل كملف"),
                        tint = colors.primary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    onClick = { deleteProfile = profile },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = L10n.t("حذف البروفايل"),
                        tint = colors.error.copy(alpha = 0.85f),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            }
        }

        exportProfile?.let { profile ->
            ProfileExportDialog(
                request = ProfileExportRequest(
                    profileName = profile.name,
                    kindLabel = "TLS/SSH",
                    buildFile = { ProfileExporter.ssh(profile) },
                    extraNote = L10n.t("ملف JSON بصيغة Hero VPN، يستورده من يملكه ") +
                        L10n.t("في وضع TLS/SSH بزر استيراد ملف.")
                ),
                onDismiss = { exportProfile = null },
                onMessage = onMessage
            )
        }

        selected?.let { sel ->
            Spacer(Modifier.height(14.dp))
            SelectedMethodEditor(
                profile = sel,
                onSave = { updated ->
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { store.upsert(updated) }
                            onProfilesChange(store.loadAll())
                            onSelect(updated)
                            onMessage(
                                L10n.t("تم حفظ طريقة الاتصال: ${updated.effectiveMethod().label}") +
                                    if (updated.effectiveMethod() == SshConnectionMethod.SNI)
                                        L10n.t(" — المضيف SNI: ${updated.effectiveSni()}") else "",
                                false
                            )
                        } catch (e: IllegalArgumentException) {
                            onMessage(e.message ?: L10n.t("بيانات غير صالحة."), true)
                        }
                    }
                }
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("استيراد JSON"), maxLines = 1)
            }
            OutlinedButton(
                onClick = { showPaste = true },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface)
            ) {
                Icon(
                    Icons.Rounded.ContentPaste,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("لصق بروفايل"), maxLines = 1)
            }
            OutlinedButton(
                onClick = { showManual = true },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface)
            ) {
                Icon(
                    Icons.Rounded.Add,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("إضافة يدوية"), maxLines = 1)
            }
        }

        val log = SshTunnelState.logLines
        if (log.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.background)
                    .border(
                        1.dp,
                        colors.outline.copy(alpha = 0.35f),
                        RoundedCornerShape(16.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = L10n.t("سجل الاتصال"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(8.dp))
                log.takeLast(12).forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp),
                        color = when {
                            line.contains(L10n.t("تحذير")) || line.contains(L10n.t("تنبيه")) -> colors.tertiary
                            phase == SshPhase.ERROR && line == log.last() -> colors.error
                            else -> colors.onSurfaceVariant
                        },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }

    if (showPaste) {
        PasteProfileDialog(
            onDismiss = { showPaste = false },
            onImport = { text ->
                showPaste = false
                importJson(text)
            }
        )
    }

    deleteProfile?.let { profile ->
        DeleteProfileDialog(
            profileName = profile.name,
            onDismiss = { deleteProfile = null },
            onConfirm = {
                deleteProfile = null
                pendingUndo?.let { finalizePendingDelete(it) }
                val wasSelected = selected?.id == profile.id
                val displayedIndex = displayedProfiles
                    .indexOfFirst { it.id == profile.id }
                    .takeIf { it >= 0 } ?: displayedProfiles.size
                val previousProfileId = displayedProfiles
                    .getOrNull(displayedIndex - 1)?.id
                val nextProfileId = displayedProfiles
                    .getOrNull(displayedIndex + 1)?.id
                scope.launch {
                    val (list, associations) = withContext(Dispatchers.IO) {
                        val captured = ProfileDeleteUndo.capture(
                            context, VpnMode.SSH_TLS, profile.id
                        )
                        val remaining = store.delete(profile.id).also {
                            ProfileCatalog.onProfileDeleted(context, VpnMode.SSH_TLS, profile.id)
                        }
                        remaining to captured
                    }
                    onProfilesChange(list)
                    val candidate = PendingProfileDelete(
                        profile, profile.id, profile.name, associations, wasSelected,
                        displayedIndex = displayedIndex,
                        previousProfileId = previousProfileId,
                        nextProfileId = nextProfileId
                    )
                    val (nextPending, replacedPending) =
                        replacePendingDelete(pendingUndo, candidate)
                    pendingUndo = nextPending
                    Feedback.emit(context, FeedbackEvent.DELETED)
                    replacedPending?.let {
                        finalizePendingDelete(it, force = true)
                    }
                }
            }
        )
    }

    editProfile?.let { profile ->
        ManualProfileDialog(
            initial = profile,
            onDismiss = { editProfile = null },
            onSave = { edited ->
                editProfile = null
                scope.launch {
                    try {
                        val updated = profile.withFingerprintsAfterEdit(edited)
                        withContext(Dispatchers.IO) { store.upsert(updated) }
                        onProfilesChange(store.loadAll())
                        onSelect(updated)
                        onMessage(
                            L10n.t("تم حفظ تعديل البروفايل: %1\$s").replace("%1\$s", updated.name),
                            false
                        )
                        Feedback.emit(context, FeedbackEvent.SUCCESS)
                    } catch (e: IllegalArgumentException) {
                        onMessage(e.message ?: L10n.t("بيانات غير صالحة."), true)
                    }
                }
            }
        )
    }

    if (showManual) {
        ManualProfileDialog(
            onDismiss = { showManual = false },
            onSave = { profile ->
                showManual = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.upsert(profile) }
                        onProfilesChange(store.loadAll())
                        onSelect(profile)
                        onMessage(L10n.t("تم حفظ البروفايل: ${profile.name} — اضغط زر الاتصال."), false)
                        Feedback.emit(context, FeedbackEvent.SUCCESS)
                    } catch (e: IllegalArgumentException) {
                        onMessage(e.message ?: L10n.t("بيانات غير صالحة."), true)
                    }
                }
            }
        )
    }
}

@Composable
private fun PasteProfileDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.ContentPaste,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        },
        title = {
            Text(
                L10n.t("لصق بروفايل TLS/SSH"),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L10n.t("الصق JSON البروفايل كاملاً (نوع hero-ssh-tls). هيتحفظ مشفّراً على جهازك بس."),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    placeholder = {
                        Text(
                            "{\n  \"type\": \"hero-ssh-tls\",\n  \"host\": \"…\",\n  \"username\": \"…\",\n  \"password\": \"…\"\n}",
                            color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp
                        )
                    },
                    textStyle = TextStyle(
                        textDirection = TextDirection.Ltr,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onImport(text) },
                enabled = text.isNotBlank(),
                shape = RoundedCornerShape(12.dp)
            ) { Text(L10n.t("استيراد وحفظ")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("إلغاء")) }
        }
    )
}

@Composable
private fun ManualProfileDialog(
    initial: SshProfile? = null,
    onDismiss: () -> Unit,
    onSave: (SshProfile) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var host by remember { mutableStateOf(initial?.host ?: "") }
    var username by remember { mutableStateOf(initial?.username ?: "") }
    var password by remember { mutableStateOf(initial?.password ?: "") }
    var tlsEnabled by remember { mutableStateOf(initial?.tlsEnabled ?: true) }
    var tlsPort by remember { mutableStateOf((initial?.tlsPort ?: 443).toString()) }
    var sshPort by remember { mutableStateOf((initial?.sshPort ?: 22).toString()) }
    var sni by remember { mutableStateOf(initial?.sni ?: "") }
    var payload by remember { mutableStateOf(initial?.payload ?: "") }
    var privateKey by remember { mutableStateOf(initial?.privateKey ?: "") }
    var keyPassphrase by remember { mutableStateOf(initial?.keyPassphrase ?: "") }
    var udpgwHost by remember { mutableStateOf(initial?.udpgwHost ?: "127.0.0.1") }
    var udpgwPort by remember { mutableStateOf((initial?.udpgwPort ?: 7300).toString()) }
    var dnsText by remember {
        mutableStateOf(initial?.dns?.joinToString(", ") ?: "1.1.1.1, 9.9.9.9")
    }
    var method by remember {
        mutableStateOf(initial?.effectiveMethod() ?: SshConnectionMethod.SNI)
    }
    var showAdvanced by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        },
        title = {
            Text(
                if (initial == null) L10n.t("إضافة حساب TLS/SSH")
                else L10n.t("تعديل بروفايل TLS/SSH"),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(460.dp)
            ) {
                androidx.compose.foundation.lazy.LazyColumn {
                    item {
                        Text(
                            text = if (initial == null)
                                L10n.t("حساب SSH STunnel جاهز؟ الـ host وبورت TLS والمستخدم وكلمة المرور تكفي. ") +
                                    L10n.t("بصمات الشهادة ومفتاح المضيف ستُحفظ تلقائياً بعد أول اتصال (TOFU).")
                            else
                                L10n.t("عدّل أي حقل واحفظ — يبقى نفس البروفايل بمفضلته وبياناته. ") +
                                    L10n.t("تغيير الـ host أو البورت يمسح بصمة TOFU المرتبطة به لتُتعلَّم من جديد.") +
                                    " " + L10n.t("تنبيه: كلمة المرور والمفتاح الخاص يظهران هنا للتعديل — لا تشارك الشاشة."),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        Field(L10n.t("اسم البروفايل"), name, { name = it }, L10n.t("سيرفري"))
                        Field(L10n.t("الـ Host"), host, { host = it }, "example.com", ltr = true)
                        Field(L10n.t("اسم المستخدم"), username, { username = it }, "hero", ltr = true)
                        Field(
                            L10n.t("كلمة المرور"), password, { password = it }, "",
                            ltr = true, isPassword = true
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            L10n.t("طريقة الاتصال"),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurface
                        )
                        Spacer(Modifier.height(6.dp))
                        MethodSelector(method) {
                            method = it
                            if (it == SshConnectionMethod.SNI) tlsEnabled = true
                        }
                        if (method == SshConnectionMethod.SNI) {
                            Field(
                                L10n.t("المضيف SNI"), sni, { sni = it },
                                "example.com", ltr = true
                            )
                            Text(
                                L10n.t("هيتبعت الاسم ده في TLS handshake بدل عنوان السيرفر."),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                        if (method == SshConnectionMethod.PAYLOAD) {
                            Field(
                                "Payload", payload, { payload = it },
                                "GET / HTTP/1.1[crlf]Host: [host][crlf][crlf]", ltr = true
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.surfaceVariant.copy(alpha = 0.55f))
                                .border(
                                    1.dp,
                                    colors.outline.copy(alpha = 0.35f),
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = L10n.t("تغليف TLS (STunnel)"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = tlsEnabled,
                                onCheckedChange = { tlsEnabled = it }
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        if (tlsEnabled) {
                            Field(
                                L10n.t("بورت TLS"), tlsPort, { tlsPort = it.filter(Char::isDigit) },
                                "443", ltr = true, numeric = true
                            )
                            if (method != SshConnectionMethod.SNI) {
                                Field(
                                    L10n.t("المضيف SNI (اختياري — فارغ يعني الـ host نفسه)"),
                                    sni, { sni = it }, "example.com", ltr = true
                                )
                            }
                        } else {
                            Field(
                                L10n.t("بورت SSH"), sshPort, { sshPort = it.filter(Char::isDigit) },
                                "22", ltr = true, numeric = true
                            )
                        }
                        TextButton(onClick = { showAdvanced = !showAdvanced }) {
                            Text(if (showAdvanced) L10n.t("إخفاء المتقدم") else L10n.t("خيارات متقدمة"))
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = if (showAdvanced) Icons.Rounded.ExpandLess
                                else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (showAdvanced) {
                            Field(
                                L10n.t("مفتاح خاص PEM (اختياري)"), privateKey,
                                { privateKey = it }, "", ltr = true, minLines = 3
                            )
                            Field(
                                L10n.t("عبارة مرور المفتاح الخاص (اختياري)"),
                                keyPassphrase, { keyPassphrase = it }, "",
                                ltr = true, isPassword = true
                            )
                            Field(
                                L10n.t("مضيف udpgw (UDP)"), udpgwHost,
                                { udpgwHost = it }, "127.0.0.1", ltr = true
                            )
                            Field(
                                L10n.t("بورت udpgw"), udpgwPort,
                                { udpgwPort = it.filter(Char::isDigit) },
                                "7300", ltr = true, numeric = true
                            )
                            Field(
                                L10n.t("خوادم DNS (بفواصل)"), dnsText,
                                { dnsText = it }, "1.1.1.1, 9.9.9.9", ltr = true
                            )
                            if (tlsEnabled) {
                                Field(
                                    L10n.t("بورت SSH الداخلي"), sshPort,
                                    { sshPort = it.filter(Char::isDigit) },
                                    "22", ltr = true, numeric = true
                                )
                            }
                        }
                        error?.let {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.error.copy(alpha = 0.12f))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = colors.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    it,
                                    color = colors.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    try {
                    val profile = (initial ?: SshProfile(
                        id = UUID.randomUUID().toString(),
                        name = "", host = "", username = ""
                    )).copy(
                        id = initial?.id ?: UUID.randomUUID().toString(),
                        name = name.ifBlank { host.ifBlank { L10n.t("سيرفر TLS/SSH") } },
                        host = host.trim(),
                        sshPort = sshPort.toIntOrNull() ?: 22,
                        tlsEnabled = tlsEnabled,
                        tlsPort = tlsPort.toIntOrNull() ?: 443,
                        sni = sni.trim(),
                        payload = payload,
                        connectionMethod = method,
                        username = username.trim(),
                        password = password,
                        privateKey = privateKey.trim(),
                        keyPassphrase = keyPassphrase,
                        udpgwHost = udpgwHost.trim().ifBlank { "127.0.0.1" },
                        udpgwPort = udpgwPort.toIntOrNull() ?: 7300,
                        dns = parseDnsList(dnsText)
                    )
                        profile.validate()
                        onSave(profile)
                    } catch (e: IllegalArgumentException) {
                        error = e.message
                    }
                },
                shape = RoundedCornerShape(12.dp)
            ) { Text(L10n.t("حفظ")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("إلغاء")) }
        }
    )
}

/** مبدّل طريقة الاتصال: مباشر / Payload / المضيف SNI. */
@Composable
fun MethodSelector(
    selected: SshConnectionMethod,
    onSelect: (SshConnectionMethod) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceVariant.copy(alpha = 0.55f))
            .border(1.dp, colors.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SshConnectionMethod.entries.forEach { method ->
            val active = method == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) colors.primary else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onSelect(method) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = method.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

/** تحرير طريقة الاتصال والمضيف SNI للبروفايل المختار وحفظهما مشفّرين. */
@Composable
private fun SelectedMethodEditor(profile: SshProfile, onSave: (SshProfile) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var method by remember(profile.id, profile.connectionMethod, profile.payload, profile.sni) {
        mutableStateOf(profile.effectiveMethod())
    }
    var sni by remember(profile.id, profile.sni) { mutableStateOf(profile.sni) }
    var payload by remember(profile.id, profile.payload) { mutableStateOf(profile.payload) }
    var error by remember(profile.id) { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.background)
            .border(1.dp, colors.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Text(
            L10n.t("طريقة الاتصال — ${profile.name}"),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(8.dp))
        MethodSelector(method) { method = it }
        if (method == SshConnectionMethod.SNI) {
            Field(L10n.t("المضيف SNI"), sni, { sni = it }, "example.com", ltr = true)
            Text(
                L10n.t("هيتبعت الاسم ده في TLS handshake (server_name) بدل عنوان السيرفر، ") +
                    L10n.t("مع بقاء التحقق من بصمة الشهادة زي ما هو."),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        if (method == SshConnectionMethod.PAYLOAD) {
            Field(
                "Payload", payload, { payload = it },
                "GET / HTTP/1.1[crlf]Host: [host][crlf][crlf]", ltr = true
            )
            Field(
                L10n.t("المضيف SNI (اختياري)"), sni, { sni = it }, "example.com", ltr = true
            )
        }
        error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                val updated = profile.copy(
                    connectionMethod = method,
                    sni = sni.trim(),
                    payload = payload,
                    tlsEnabled = if (method == SshConnectionMethod.SNI) true
                    else profile.tlsEnabled
                )
                try {
                    updated.validate()
                    error = null
                    onSave(updated)
                } catch (e: IllegalArgumentException) {
                    error = e.message
                }
            },
            modifier = Modifier.fillMaxWidth().height(46.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text(L10n.t("حفظ طريقة الاتصال")) }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    ltr: Boolean = false,
    numeric: Boolean = false,
    isPassword: Boolean = false,
    minLines: Int = 1
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = {
            Text(
                placeholder,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        },
        singleLine = minLines == 1,
        minLines = minLines,
        visualTransformation = if (isPassword) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text
        ),
        textStyle = TextStyle(
            textDirection = if (ltr) TextDirection.Ltr else TextDirection.Rtl,
            fontSize = 14.sp
        ),
        shape = RoundedCornerShape(14.dp),
        colors = fieldColors(),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    )
}

@Composable
private fun fieldColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.primary,
        unfocusedBorderColor = colors.outline.copy(alpha = 0.55f),
        focusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
        unfocusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
        focusedTextColor = colors.onSurface,
        unfocusedTextColor = colors.onSurface,
        focusedLabelColor = colors.primary,
        unfocusedLabelColor = colors.onSurfaceVariant,
        cursorColor = colors.primary
    )
}
