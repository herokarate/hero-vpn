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
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.auravpn.app.data.readBytesBounded
import com.auravpn.app.data.FeedbackEvent
import com.auravpn.app.vpn.Feedback
import com.auravpn.app.data.editWillClearFreeFlags
import com.auravpn.app.data.ProfileListLogic
import com.auravpn.app.vpn.ProfileCatalog
import com.auravpn.app.vpn.VpnMode
import com.auravpn.app.vpn.ProfileConnectState
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.OpenVpnProfile
import com.auravpn.app.data.ProfileExporter
import com.auravpn.app.data.withEditedConfig
import com.auravpn.app.data.OpenVpnProfileStore
import com.auravpn.app.data.TlsTunnelFile
import com.auravpn.app.openvpn.OpenVpnPhase
import com.auravpn.app.openvpn.OpenVpnTunnelState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * قسم وضع OpenVPN: استيراد ملف .ovpn (شهادات مضمّنة inline) أو لصق نصه،
 * واسم مستخدم/كلمة مرور اختيارية تُحفظ مشفّرة مع البروفايل.
 * نص الـ config لا يظهر إلا في حوار التعديل الذي يفتحه المستخدم
 * بنفسه، وكلمة المرور لا تظهر في السجل أبداً.
 */
@Composable
fun OpenVpnSection(
    profiles: List<OpenVpnProfile>,
    selected: OpenVpnProfile?,
    phase: OpenVpnPhase,
    onProfilesChange: (List<OpenVpnProfile>) -> Unit,
    onSelect: (OpenVpnProfile) -> Unit,
    connectStateFor: (OpenVpnProfile) -> ProfileConnectState,
    onConnectToggle: (OpenVpnProfile) -> Unit,
    onMessage: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { OpenVpnProfileStore(context) }
    var showPaste by remember { mutableStateOf(false) }
    var credentialsFor by remember { mutableStateOf<OpenVpnProfile?>(null) }
    var exportProfile by remember { mutableStateOf<OpenVpnProfile?>(null) }
    var editProfile by remember { mutableStateOf<OpenVpnProfile?>(null) }
    var deleteProfile by remember { mutableStateOf<OpenVpnProfile?>(null) }
    val colors = MaterialTheme.colorScheme

    val metaStore = remember { ProfileMetaStore(context) }
    var profileQuery by remember { mutableStateOf("") }
    var profileSort by remember { mutableStateOf(metaStore.sortFor("OPENVPN")) }
    var favoritesVersion by remember { mutableStateOf(0) }
    val displayedProfiles = remember(
        profiles, profileQuery, profileSort, favoritesVersion
    ) {
        ProfileListLogic.searchAndSort(
            profiles, profileQuery, profileSort,
            idOf = { it.id },
            nameOf = { it.name },
            createdAtOf = {
                metaStore.createdAtMs(ProfileMetaStore.key("OPENVPN", it.id))
            },
            latencyOf = {
                metaStore.latencyMs(ProfileMetaStore.key("OPENVPN", it.id))
            },
            favoriteOf = {
                metaStore.isFavorite(ProfileMetaStore.key("OPENVPN", it.id))
            }
        )
    }
    val active = phase != OpenVpnPhase.IDLE && phase != OpenVpnPhase.ERROR

    fun importConfig(name: String, text: String) {
        scope.launch {
            try {
                val profile = withContext(Dispatchers.IO) {
                    val created = OpenVpnProfile.fromConfig(name, text)
                    store.upsert(created)
                    created
                }
                onProfilesChange(store.loadAll())
                onSelect(profile)
                val needsAuth = runCatching { profile.parsed().needsUsernamePassword }
                    .getOrDefault(false)
                if (needsAuth && profile.username.isEmpty()) {
                    credentialsFor = profile
                    onMessage(
                        L10n.t("تم استيراد ${profile.name}. السيرفر يطلب اسم مستخدم وكلمة مرور — أدخلهما الآن."),
                        false
                    )
                } else {
                    onMessage(L10n.t("تم استيراد البروفايل: ${profile.name} — اضغط زر الاتصال."), false)
                    Feedback.emit(context, FeedbackEvent.SUCCESS)
                }
            } catch (e: IllegalArgumentException) {
                onMessage(e.message ?: L10n.t("ملف OpenVPN غير صالح."), true)
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر استيراد ملف OpenVPN. تأكد من الملف وحاول تاني."), true)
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
                val text = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        it.readBytesBounded(512 * 1024)
                    } ?: throw IllegalStateException("unreadable")
                    require(bytes.size <= 512 * 1024) { "too large" }
                    bytes.toString(Charsets.UTF_8)
                }
                val name = displayName
                    ?.replace(Regex("(?i)\\.ovpn$"), "")
                    ?.trim()
                    .orEmpty()
                importConfig(name, text)
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر قراءة ملف OpenVPN المختار."), true)
            }
        }
    }


    // ---- التراجع عن حذف بروفايل (Undo) ----
    var pendingUndo by remember { mutableStateOf<PendingProfileDelete<OpenVpnProfile>?>(null) }

    fun finalizePendingDelete(
        pending: PendingProfileDelete<OpenVpnProfile>,
        force: Boolean = false
    ) {
        if (!force && pendingUndo !== pending) return
        pendingUndo = pendingDeleteAfterExpiry(pendingUndo, pending)
        scope.launch {
            withContext(Dispatchers.IO) {
                ProfileDeleteUndo.finalizeDelete(context, VpnMode.OPENVPN, pending.profileId)
            }
        }
    }

    fun undoDelete(pending: PendingProfileDelete<OpenVpnProfile>) {
        if (pendingUndo !== pending) return
        pendingUndo = null
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                store.upsert(pending.profile)
                ProfileDeleteUndo.restore(
                    context, VpnMode.OPENVPN, pending.profileId, pending.associations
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
                text = L10n.t("بروفايلات OpenVPN"),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (profiles.isEmpty())
                L10n.t("استورد ملف .ovpn واحداً كاملاً (الشهادات مضمّنة inline) من مزوّدك، وهيتحفظ مشفّراً على جهازك بس — متبعتوش لحد.")
            else
                L10n.t("محفوظة مشفّرة على الجهاز. اختر بروفايلاً واضغط زر الاتصال."),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        SniNotApplicableNote("OpenVPN")

        if (profiles.size > 1) {
            Spacer(Modifier.height(10.dp))
            ProfileListControls(
                query = profileQuery,
                onQueryChange = { profileQuery = it },
                sort = profileSort,
                onSortChange = {
                    profileSort = it
                    metaStore.setSortFor("OPENVPN", it)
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
                        text = profile.summary,
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = 15.sp
                        ),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FavoriteButton(
                    isFavorite = metaStore.isFavorite(
                        ProfileMetaStore.key("OPENVPN", profile.id)
                    ),
                    onToggle = {
                        metaStore.toggleFavorite(
                            ProfileMetaStore.key("OPENVPN", profile.id)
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
                    enabled = !active,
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
                // أيقونة بدل نص حتى يتسع صف الحالة؛ نفس الوظيفة والوصف
                IconButton(
                    onClick = { credentialsFor = profile },
                    enabled = !active,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VpnKey,
                        contentDescription = L10n.t("بيانات الدخول"),
                        tint = colors.primary,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(
                    onClick = { deleteProfile = profile },
                    enabled = !active,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = L10n.t("حذف البروفايل"),
                        tint = colors.error,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.UploadFile, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(L10n.t("استيراد .ovpn"))
            }
            OutlinedButton(
                onClick = { showPaste = true },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(L10n.t("لصق config"))
            }
        }

        val log = OpenVpnTunnelState.logLines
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
                log.takeLast(15).forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 16.sp),
                        color = if (phase == OpenVpnPhase.ERROR && line == log.last())
                            colors.error else colors.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }

    if (showPaste) {
        var name by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPaste = false },
            title = { Text(L10n.t("لصق config OpenVPN")) },
            text = {
                Column {
                    Text(
                        L10n.t("الصق نص ملف .ovpn كاملاً بالشهادات المضمّنة. هيتحفظ مشفّراً على جهازك بس."),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(L10n.t("اسم البروفايل (اختياري)")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text("client\ndev tun\nremote …") },
                        minLines = 6,
                        maxLines = 10,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPaste = false
                        importConfig(name, text)
                    },
                    enabled = text.isNotBlank()
                ) { Text(L10n.t("استيراد")) }
            },
            dismissButton = {
                TextButton(onClick = { showPaste = false }) { Text(L10n.t("إلغاء")) }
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
                    val associations = withContext(Dispatchers.IO) {
                        val captured = ProfileDeleteUndo.capture(
                            context, VpnMode.OPENVPN, profile.id
                        )
                        store.delete(profile.id).also {
                            ProfileCatalog.onProfileDeleted(context, VpnMode.OPENVPN, profile.id)
                        }
                        captured
                    }
                    onProfilesChange(store.loadAll())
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
        var name by remember(profile.id) { mutableStateOf(profile.name) }
        var config by remember(profile.id) { mutableStateOf(profile.config) }
        var dnsText by remember(profile.id) {
            mutableStateOf(profile.dns.joinToString(", "))
        }
        var error by remember(profile.id) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { editProfile = null },
            title = { Text(L10n.t("تعديل بروفايل OpenVPN")) },
            text = {
                Column {
                    Text(
                        L10n.t("نص الـ config يحتوي شهادات ومفاتيح اتصال — عدّله هنا فقط ولا تشاركه. ") +
                            L10n.t("الحفظ يبقي نفس البروفايل وبيانات الدخول، وأي <auth-user-pass> تضيفه يُنقل لحقليه المشفرين."),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    if (profile.editWillClearFreeFlags(config)) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            L10n.t("ده بروفايل مجاني: لو غيّرت نص الـ config هيبقى بروفايل خاص، وهيتشال علم «مجاني» (المهلات القصيرة والحذف التلقائي) وتوافق TLS القديم، إلا لو النص الجديد فيه علامة التوافق صراحة. تغيير الاسم أو DNS بس بيخليه مجاني زي ما هو."),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(L10n.t("اسم البروفايل")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = config,
                        onValueChange = { config = it },
                        label = { Text(L10n.t("نص ملف .ovpn")) },
                        minLines = 8,
                        maxLines = 14,
                        textStyle = TextStyle(
                            textDirection = TextDirection.Ltr,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = dnsText,
                        onValueChange = { dnsText = it },
                        label = { Text(L10n.t("خوادم DNS (بفواصل)")) },
                        singleLine = true,
                        textStyle = TextStyle(
                            textDirection = TextDirection.Ltr, fontSize = 14.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            it, color = colors.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        try {
                            val updated = profile.withEditedConfig(
                                name, config, dnsText
                            )
                            editProfile = null
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        store.upsert(updated)
                                    }
                                    onProfilesChange(store.loadAll())
                                    onSelect(updated)
                                    onMessage(
                                        L10n.t("تم حفظ تعديل البروفايل: %1\$s").replace("%1\$s", updated.name),
                                        false
                                    )
                                    Feedback.emit(context, FeedbackEvent.SUCCESS)
                                } catch (e: IllegalArgumentException) {
                                    onMessage(
                                        e.message ?: L10n.t("بيانات غير صالحة."),
                                        true
                                    )
                                }
                            }
                        } catch (e: IllegalArgumentException) {
                            error = e.message
                        }
                    },
                    enabled = config.isNotBlank()
                ) { Text(L10n.t("حفظ")) }
            },
            dismissButton = {
                TextButton(onClick = { editProfile = null }) {
                    Text(L10n.t("إلغاء"))
                }
            }
        )
    }

    exportProfile?.let { profile ->
        ProfileExportDialog(
            request = ProfileExportRequest(
                profileName = profile.name,
                kindLabel = "OpenVPN",
                buildFile = { include ->
                    ProfileExporter.openVpn(profile, include)
                },
                showIncludeCredentials =
                    ProfileExporter.openVpnHasCredentials(profile),
                extraNote = L10n.t("ملف .ovpn قياسي يعمل في Hero VPN وبرامج ") +
                    L10n.t("OpenVPN الأخرى.")
            ),
            onDismiss = { exportProfile = null },
            onMessage = onMessage
        )
    }

    credentialsFor?.let { profile ->
        var username by remember(profile.id) { mutableStateOf(profile.username) }
        var password by remember(profile.id) { mutableStateOf(profile.password) }
        AlertDialog(
            onDismissRequest = { credentialsFor = null },
            title = { Text(L10n.t("بيانات دخول OpenVPN")) },
            text = {
                Column {
                    Text(
                        L10n.t("لبروفايل «${profile.name}». تُحفظ مشفّرة على الجهاز ولا تُرسل إلا لسيرفر OpenVPN نفسه عند الاتصال. اتركهما فارغين إن لم يطلبهما السيرفر."),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text(L10n.t("اسم المستخدم")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(L10n.t("كلمة المرور")) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val updated = profile.copy(
                        username = username.trim(),
                        password = password
                    )
                    credentialsFor = null
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) { store.upsert(updated) }
                            onProfilesChange(store.loadAll())
                            onSelect(updated)
                        }.onSuccess {
                            onMessage(L10n.t("تم حفظ بيانات الدخول مشفّرة."), false)
                        }.onFailure { e ->
                            onMessage(
                                e.message ?: L10n.t("تعذّر حفظ بيانات الدخول."),
                                true
                            )
                        }
                    }
                }) { Text(L10n.t("حفظ")) }
            },
            dismissButton = {
                TextButton(onClick = { credentialsFor = null }) { Text(L10n.t("إلغاء")) }
            }
        )
    }
}
