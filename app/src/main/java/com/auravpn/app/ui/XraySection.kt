package com.auravpn.app.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import com.auravpn.app.data.Subscription
import com.auravpn.app.data.SubscriptionFetcher
import com.auravpn.app.data.SubscriptionMerge
import com.auravpn.app.data.SubscriptionStore
import com.auravpn.app.data.OpenVpnFile
import com.auravpn.app.data.TlsTunnelFile
import com.auravpn.app.data.XrayLinkParser
import com.auravpn.app.data.ProfileExporter
import com.auravpn.app.data.withEditedLink
import com.auravpn.app.data.XrayProfile
import com.auravpn.app.data.XrayProfileStore
import com.auravpn.app.xray.XrayPhase
import com.auravpn.app.xray.XrayTunnelState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.auravpn.app.vpn.ExperienceAlerts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * قسم وضع VMess/VLESS (Xray): بروفايلات محفوظة مشفّرة، استيراد رابط
 * أو عدة روابط (لصق/ملف نصي)، وروابط اشتراك HTTPS تجلب مجموعة
 * بروفايلات موسومة باسم الاشتراك وتحدّثها، وسجل اتصال مختصر.
 * الروابط لا تُعرض كاملة إلا في حوار التعديل الذي يفتحه المستخدم
 * بنفسه (تحتوي بيانات اعتماد)، ورابط الاشتراك نفسه لا يُعرض ولا
 * يُسجَّل في اللوغ أبداً.
 */
@Composable
fun XraySection(
    profiles: List<XrayProfile>,
    selected: XrayProfile?,
    phase: XrayPhase,
    onProfilesChange: (List<XrayProfile>) -> Unit,
    onSelect: (XrayProfile) -> Unit,
    connectStateFor: (XrayProfile) -> ProfileConnectState,
    onConnectToggle: (XrayProfile) -> Unit,
    onMessage: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { XrayProfileStore(context) }
    val subscriptionStore = remember { SubscriptionStore(context) }
    var showPaste by remember { mutableStateOf(false) }
    var exportProfile by remember { mutableStateOf<XrayProfile?>(null) }
    var editProfile by remember { mutableStateOf<XrayProfile?>(null) }
    var deleteProfile by remember { mutableStateOf<XrayProfile?>(null) }
    var subscriptions by remember {
        mutableStateOf(runCatching { subscriptionStore.loadAll() }.getOrDefault(emptyList()))
    }
    var showAddSubscription by remember { mutableStateOf(false) }
    var subscriptionToDelete by remember { mutableStateOf<Subscription?>(null) }
    var busySubscriptionIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val latestSelected by rememberUpdatedState(selected)
    val colors = MaterialTheme.colorScheme

    val metaStore = remember { ProfileMetaStore(context) }
    var profileQuery by remember { mutableStateOf("") }
    var profileSort by remember { mutableStateOf(metaStore.sortFor("XRAY")) }
    var favoritesVersion by remember { mutableStateOf(0) }
    val displayedProfiles = remember(
        profiles, profileQuery, profileSort, favoritesVersion
    ) {
        ProfileListLogic.searchAndSort(
            profiles, profileQuery, profileSort,
            idOf = { it.id },
            nameOf = { it.name },
            createdAtOf = {
                metaStore.createdAtMs(ProfileMetaStore.key("XRAY", it.id))
            },
            latencyOf = {
                metaStore.latencyMs(ProfileMetaStore.key("XRAY", it.id))
            },
            favoriteOf = {
                metaStore.isFavorite(ProfileMetaStore.key("XRAY", it.id))
            }
        )
    }

    /** وسم كل بروفايل اشتراك باسم اشتراكه (profileId -> اسم الاشتراك). */
    val subscriptionTagByProfileId = remember(subscriptions) {
        buildMap {
            subscriptions.forEach { subscription ->
                subscription.profileIds.forEach { put(it, subscription.name) }
            }
        }
    }

    /**
     * تحديث اشتراك: جلب وتحليل أولاً، فلا يُمس أي بروفايل عند الفشل.
     * عند النجاح تُستبدل بروفايلات هذا الاشتراك فقط (اليدوية سليمة)،
     * مع الحفاظ على معرّف وتجاوز SNI وDNS لأي رابط باقٍ كما هو.
     */
    suspend fun refreshSubscription(subscriptionId: String, automatic: Boolean): Boolean {
        if (subscriptionId in busySubscriptionIds) return false
        busySubscriptionIds = busySubscriptionIds + subscriptionId
        try {
            val outcome = withContext(Dispatchers.IO) {
                val subscription = subscriptionStore.byId(subscriptionId)
                    ?: return@withContext null
                val fetched = SubscriptionFetcher.fetch(subscription.url)
                val result = fetched.parsed
                val allProfiles = store.loadAll()
                val oldProfiles = allProfiles
                    .filter { it.id in subscription.profileIds }
                val otherProfiles = allProfiles
                    .filter { it.id !in subscription.profileIds }
                // دمج بلا تكرار دلالي، مع بقاء معرّف/مفضلة الباقي
                val mergePlan = SubscriptionMerge.plan(
                    oldSubscriptionProfiles = oldProfiles,
                    otherProfiles = otherProfiles,
                    links = result.links,
                    favoriteIds = oldProfiles
                        .filter {
                            metaStore.isFavorite(
                                ProfileMetaStore.key("XRAY", it.id)
                            )
                        }
                        .map { it.id }
                        .toSet()
                )
                val newProfiles = mergePlan.profiles
                val list = store.replaceByIds(
                    subscription.profileIds.toSet(), newProfiles
                )
                val withUsage = fetched.usageInfo?.applyTo(subscription)
                    ?: subscription
                val updated = withUsage.copy(
                    profileIds = newProfiles.map { it.id },
                    lastUpdatedAtMillis = System.currentTimeMillis()
                )
                subscriptionStore.upsert(updated)
                runCatching { ExperienceAlerts.checkAndNotify(context) }
                Triple(list, updated, result to mergePlan.skippedExistingDuplicates)
            } ?: return false
            val (list, updated, resultAndSkipped) = outcome
            val (result, skippedDuplicates) = resultAndSkipped
            subscriptions = subscriptionStore.loadAll()
            val selectedId = latestSelected?.id
            onProfilesChange(list)
            // إن كان المختار من هذا الاشتراك واختفى رابطه، اختر أول جديد
            if (selectedId != null && selectedId in updated.profileIds) {
                list.firstOrNull { it.id == selectedId }?.let { onSelect(it) }
            } else if (selectedId != null &&
                subscriptions.none { selectedId in it.profileIds } &&
                list.none { it.id == selectedId }
            ) {
                list.firstOrNull { it.id in updated.profileIds }?.let { onSelect(it) }
            }
            if (!automatic) {
                onMessage(
                    buildString {
                        append(L10n.t("تم تحديث اشتراك «${updated.name}»: "))
                        append(L10n.t("${updated.profileIds.size} بروفايل"))
                        if (result.failedCount > 0) {
                            append(L10n.t("، وتجاهل ${result.failedCount} رابطاً/سطراً غير صالح"))
                        }
                        val duplicateTotal =
                            result.duplicateCount + skippedDuplicates
                        if (duplicateTotal > 0) {
                            append(L10n.t("، وأزال $duplicateTotal رابطاً مكرراً"))
                        }
                        if (result.ignoredExtraCount > 0) {
                            append(L10n.t("، وتجاهل ${result.ignoredExtraCount} رابطاً زائداً عن الحد الأقصى (200)"))
                        }
                        append(".")
                    },
                    false
                )
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            if (!automatic) {
                onMessage(
                    (e.message ?: L10n.t("تعذر تحديث الاشتراك.")) +
                        L10n.t(" البروفايلات الحالية زي ما هي."),
                    true
                )
            }
            return false
        } catch (e: Exception) {
            if (!automatic) {
                onMessage(
                    L10n.t("تعذر تحديث الاشتراك. البروفايلات الحالية زي ما هي — جرّب تاني."),
                    true
                )
            }
            return false
        } finally {
            busySubscriptionIds = busySubscriptionIds - subscriptionId
        }
    }

    /**
     * إضافة اشتراك: يُجلب ويُحلَّل قبل الحفظ، فلا يُحفظ اشتراك ميت.
     * ترجع رسالة خطأ عربية أو null عند النجاح (للحوار).
     */
    suspend fun addSubscription(
        name: String,
        rawUrl: String,
        autoUpdateHours: Int
    ): String? {
        val subscription = try {
            Subscription.create(name, rawUrl, autoUpdateHours)
        } catch (e: IllegalArgumentException) {
            return e.message ?: L10n.t("بيانات الاشتراك غير صالحة.")
        }
        if (subscriptionStore.loadAll().any { it.url == subscription.url }) {
            return L10n.t("الاشتراك ده مضاف قبل كده. حدّثه من القائمة بدل إضافة نسخة تانية.")
        }
        return try {
            val outcome = withContext(Dispatchers.IO) {
                val fetched = SubscriptionFetcher.fetch(subscription.url)
                val result = fetched.parsed
                val mergePlan = SubscriptionMerge.plan(
                    oldSubscriptionProfiles = emptyList(),
                    otherProfiles = store.loadAll(),
                    links = result.links
                )
                val newProfiles = mergePlan.profiles
                val list = store.replaceByIds(emptySet(), newProfiles)
                val withUsage = fetched.usageInfo?.applyTo(subscription)
                    ?: subscription
                val saved = withUsage.copy(
                    profileIds = newProfiles.map { it.id },
                    lastUpdatedAtMillis = System.currentTimeMillis()
                )
                subscriptionStore.upsert(saved)
                runCatching { ExperienceAlerts.checkAndNotify(context) }
                Triple(list, saved, result to mergePlan.skippedExistingDuplicates)
            }
            val (list, saved, resultAndSkipped) = outcome
            val (result, skippedDuplicates) = resultAndSkipped
            subscriptions = subscriptionStore.loadAll()
            onProfilesChange(list)
            list.firstOrNull { it.id in saved.profileIds }?.let { onSelect(it) }
            onMessage(
                buildString {
                    append(L10n.t("تمت إضافة اشتراك «${saved.name}» واستيراد "))
                    append(L10n.t("${saved.profileIds.size} بروفايل موسوم باسمه"))
                    if (result.failedCount > 0) {
                        append(L10n.t("، وتجاهل ${result.failedCount} رابطاً/سطراً غير صالح"))
                    }
                    val duplicateTotal =
                        result.duplicateCount + skippedDuplicates
                    if (duplicateTotal > 0) {
                        append(L10n.t("، وأزال $duplicateTotal رابطاً مكرراً"))
                    }
                    if (result.ignoredExtraCount > 0) {
                        append(L10n.t("، وتجاهل ${result.ignoredExtraCount} رابطاً زائداً عن الحد الأقصى (200)"))
                    }
                    append(L10n.t(" — اضغط زر الاتصال."))
                },
                false
            )
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            e.message ?: L10n.t("تعذر جلب الاشتراك.")
        } catch (e: Exception) {
            L10n.t("تعذر جلب الاشتراك. تأكد من الرابط والاتصال وجرّب تاني.")
        }
    }

    fun deleteSubscription(subscription: Subscription) {
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    val remaining = store.deleteByIds(subscription.profileIds.toSet()).also { subscription.profileIds.forEach { pid -> ProfileCatalog.onProfileDeleted(context, VpnMode.XRAY, pid) } }
                    subscriptionStore.delete(subscription.id)
                    remaining
                }
                subscriptions = subscriptionStore.loadAll()
                onProfilesChange(list)
                onMessage(
                    L10n.t("تم حذف اشتراك «${subscription.name}» وبروفايلاته. ") +
                        L10n.t("بروفايلاتك اليدوية زي ما هي."),
                    false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر حذف الاشتراك. جرّب تاني."), true)
            }
        }
    }

    // تحديث تلقائي اختياري: عند فتح القسم، ثم إعادة فحص دورية أثناء
    // بقائه مفتوحاً حسب الفاصل المحفوظ لكل اشتراك (بدون WorkManager).
    // المحاولة الفاشلة لا تُعاد تلقائياً قبل ساعة حتى لا تتكرر الرسائل.
    val lastAutoAttempt = remember { mutableMapOf<String, Long>() }
    LaunchedEffect(Unit) {
        while (true) {
            val now = System.currentTimeMillis()
            val due = subscriptionStore.loadAll().filter { subscription ->
                subscription.isDue(now) &&
                    now - (lastAutoAttempt[subscription.id] ?: 0L) >= 3_600_000L
            }
            var updatedCount = 0
            var failedCount = 0
            for (subscription in due) {
                lastAutoAttempt[subscription.id] = System.currentTimeMillis()
                if (refreshSubscription(subscription.id, automatic = true)) {
                    updatedCount++
                } else {
                    failedCount++
                }
            }
            if (updatedCount > 0) {
                onMessage(L10n.t("تم تحديث $updatedCount اشتراك تلقائياً."), false)
            }
            if (failedCount > 0) {
                onMessage(
                    L10n.t("تعذر التحديث التلقائي لـ $failedCount اشتراك — ") +
                        L10n.t("البروفايلات الحالية زي ما هي. جرّب التحديث اليدوي."),
                    true
                )
            }
            delay(15 * 60 * 1000L)
        }
    }

    fun importText(text: String) {
        scope.launch {
            try {
                val (imported, failed) = withContext(Dispatchers.IO) {
                    val result = XrayLinkParser.parseMany(text)
                    // ربط كل رابط محلَّل بنصه الأصلي: نعيد التحليل سطراً بسطر
                    // حتى يُحفظ النص كما هو (parseMany قد فكّ اشتراك base64)
                    val rawLines = text.lineSequence().map { it.trim() }
                        .filter { it.contains("://") }.toList()
                    val profiles = if (rawLines.size == result.links.size + result.failedCount) {
                        rawLines.mapNotNull { raw ->
                            runCatching {
                                XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
                            }.getOrNull()
                        }
                    } else {
                        // اشتراك base64: أعد بناء رابط قابل للحفظ من الحقول المحلَّلة
                        // عبر حفظ النص المفكوك سطراً بسطر
                        val decoded = runCatching {
                            String(
                                XrayLinkParser.decodeBase64(
                                    text.trim().replace(Regex("\\s"), "")
                                ), Charsets.UTF_8
                            )
                        }.getOrDefault("")
                        decoded.lineSequence().map { it.trim() }
                            .filter { it.contains("://") }
                            .mapNotNull { raw ->
                                runCatching {
                                    XrayProfile.fromLink(XrayLinkParser.parse(raw), raw)
                                }.getOrNull()
                            }.toList()
                    }
                    profiles.forEach { store.upsert(it) }
                    profiles to result.failedCount
                }
                onProfilesChange(store.loadAll())
                imported.firstOrNull()?.let { onSelect(it) }
                onMessage(
                    buildString {
                        append(L10n.t("تم استيراد ${imported.size} بروفايل Xray"))
                        if (failed > 0) append(L10n.t(" وتجاهل $failed رابطاً غير صالح"))
                        append(L10n.t(" — اضغط زر الاتصال."))
                    },
                    false
                )
            } catch (e: IllegalArgumentException) {
                onMessage(e.message ?: L10n.t("رابط غير صالح."), true)
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر استيراد الرابط. تأكد أنه رابط vmess:// أو vless:// أو hysteria2:// أو tuic:// كامل."), true)
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val displayName = queryDisplayName(context, uri)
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
                importText(text)
            } catch (e: Exception) {
                onMessage(L10n.t("تعذر قراءة الملف المختار. اختر ملفاً نصياً فيه الروابط."), true)
            }
        }
    }


    // ---- التراجع عن حذف بروفايل (Undo) ----
    var pendingUndo by remember { mutableStateOf<PendingProfileDelete<XrayProfile>?>(null) }

    fun finalizePendingDelete(
        pending: PendingProfileDelete<XrayProfile>,
        force: Boolean = false
    ) {
        if (!force && pendingUndo !== pending) return
        pendingUndo = pendingDeleteAfterExpiry(pendingUndo, pending)
        scope.launch {
            withContext(Dispatchers.IO) {
                ProfileDeleteUndo.finalizeDelete(context, VpnMode.XRAY, pending.profileId)
            }
            subscriptions = subscriptionStore.loadAll()
        }
    }

    fun undoDelete(pending: PendingProfileDelete<XrayProfile>) {
        if (pendingUndo !== pending) return
        pendingUndo = null
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                store.upsert(pending.profile)
                ProfileDeleteUndo.restore(
                    context, VpnMode.XRAY, pending.profileId, pending.associations
                )
                store.loadAll()
            }
            favoritesVersion++
            subscriptions = subscriptionStore.loadAll()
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
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = L10n.t("بروفايلات Xray"),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (profiles.isEmpty())
                L10n.t("الصق رابط vmess:// أو vless:// أو hysteria2:// أو tuic:// بتاعك (يدعم Trojan وShadowsocks أيضاً)، وهيتحفظ مشفّراً على جهازك بس — متبعتوش لحد.")
            else
                L10n.t("محفوظة مشفّرة على الجهاز. اختر بروفايلاً واضغط زر الاتصال."),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )

        Spacer(Modifier.height(14.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.background)
                .border(1.dp, colors.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.CloudDownload,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = L10n.t("روابط الاشتراك"),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { showAddSubscription = true },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = colors.onSurface
                    )
                ) {
                    Icon(
                        Icons.Rounded.Add,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(L10n.t("إضافة اشتراك"), maxLines = 1)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = L10n.t("رابط HTTPS واحد بيجيب مجموعة سيرفرات ويحدّثها. ") +
                    L10n.t("الرابط نفسه سرّ: بيتحفظ مشفّراً، ومش بيظهر بعد الحفظ ولا بيتسجل في اللوغ."),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
            subscriptions.forEach { subscription ->
                Spacer(Modifier.height(10.dp))
                SubscriptionRow(
                    subscription = subscription,
                    presentCount = profiles.count { it.id in subscription.profileIds },
                    busy = subscription.id in busySubscriptionIds,
                    onRefresh = {
                        scope.launch {
                            refreshSubscription(subscription.id, automatic = false)
                        }
                    },
                    onDelete = { subscriptionToDelete = subscription }
                )
            }
        }

        if (profiles.size > 1) {
            Spacer(Modifier.height(10.dp))
            ProfileListControls(
                query = profileQuery,
                onQueryChange = { profileQuery = it },
                sort = profileSort,
                onSortChange = {
                    profileSort = it
                    metaStore.setSortFor("XRAY", it)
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
                        text = profile.summary +
                                if (profile.sniOverride.isNotBlank())
                                    " · SNI: ${profile.sniOverride}" else "",
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineHeight = 15.sp,
                            textDirection = TextDirection.Ltr
                        ),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    subscriptionTagByProfileId[profile.id]?.let { tag ->
                        Text(
                            text = L10n.t("اشتراك: $tag"),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                FavoriteButton(
                    isFavorite = metaStore.isFavorite(
                        ProfileMetaStore.key("XRAY", profile.id)
                    ),
                    onToggle = {
                        metaStore.toggleFavorite(
                            ProfileMetaStore.key("XRAY", profile.id)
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
                                context, VpnMode.XRAY, profile.id
                            )
                            val remaining = store.delete(profile.id).also {
                                ProfileCatalog.onProfileDeleted(context, VpnMode.XRAY, profile.id)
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
            EditXrayDialog(
                profile = profile,
                subscriptionTag = subscriptionTagByProfileId[profile.id],
                onDismiss = { editProfile = null },
                onSave = { updated ->
                    editProfile = null
                    scope.launch {
                        try {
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

        exportProfile?.let { profile ->
            ProfileExportDialog(
                request = ProfileExportRequest(
                    profileName = profile.name,
                    kindLabel = "Xray/TUIC",
                    buildFile = { ProfileExporter.xray(profile) },
                    extraNote = L10n.t("ملف نصي فيه رابط المشاركة الأصلي، يعمل في ") +
                        L10n.t("Hero VPN وأي برنامج يدعم نفس البروتوكول.") +
                        if (profile.sniOverride.isNotBlank())
                            L10n.t(" ملحوظة: تجاوز SNI المحلي (${profile.sniOverride}) ") +
                                L10n.t("لا يُضمَّن في الرابط المصدَّر.")
                        else ""
                ),
                onDismiss = { exportProfile = null },
                onMessage = onMessage
            )
        }

        selected?.let { sel ->
            Spacer(Modifier.height(14.dp))
            SniOverrideEditor(
                profile = sel,
                onSave = { updated ->
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { store.upsert(updated) }
                            onProfilesChange(store.loadAll())
                            onSelect(updated)
                            onMessage(
                                if (updated.sniOverride.isBlank())
                                    L10n.t("رجع المضيف SNI لقيمة الرابط الأصلية.")
                                else L10n.t("تم حفظ المضيف SNI: ${updated.sniOverride}"),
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
                onClick = { showPaste = true },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("لصق رابط"), maxLines = 1)
            }
            OutlinedButton(
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface)
            ) {
                Icon(
                    Icons.Rounded.UploadFile,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(L10n.t("استيراد ملف"), maxLines = 1)
            }
        }

        val log = XrayTunnelState.logLines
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
                        color = if (phase == XrayPhase.ERROR && line == log.last())
                            colors.error else colors.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }

    if (showPaste) {
        PasteLinkDialog(
            onDismiss = { showPaste = false },
            onImport = { text ->
                showPaste = false
                importText(text)
            }
        )
    }

    if (showAddSubscription) {
        AddSubscriptionDialog(
            onDismiss = { showAddSubscription = false },
            onAdd = { name, url, hours -> addSubscription(name, url, hours) }
        )
    }

    subscriptionToDelete?.let { subscription ->
        val colors = MaterialTheme.colorScheme
        AlertDialog(
            onDismissRequest = { subscriptionToDelete = null },
            containerColor = colors.surface,
            shape = RoundedCornerShape(24.dp),
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(26.dp)
                )
            },
            title = {
                Text(
                    L10n.t("حذف الاشتراك؟"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface
                )
            },
            text = {
                Text(
                    text = L10n.t("هيتحذف اشتراك «${subscription.name}» ورابطه المحفوظ ") +
                        L10n.t("وكل بروفايلاته (${subscription.profileIds.size}). ") +
                        L10n.t("بروفايلاتك اليدوية مش هتتأثر."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        subscriptionToDelete = null
                        deleteSubscription(subscription)
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.error,
                        contentColor = colors.onError
                    )
                ) { Text(L10n.t("حذف الاشتراك وبروفايلاته")) }
            },
            dismissButton = {
                TextButton(onClick = { subscriptionToDelete = null }) {
                    Text(L10n.t("إلغاء"))
                }
            }
        )
    }
}

/** صف اشتراك واحد: الاسم والعدد وآخر تحديث — الرابط لا يظهر أبداً. */
@Composable
private fun SubscriptionRow(
    subscription: Subscription,
    presentCount: Int,
    busy: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceVariant.copy(alpha = 0.55f))
            .border(1.dp, colors.outline.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = subscription.name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = L10n.t("$presentCount بروفايل · آخر تحديث: ") +
                    formatSubscriptionUpdate(subscription.lastUpdatedAtMillis),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (subscription.autoUpdateHours > 0)
                    L10n.t("تحديث تلقائي كل ${subscription.autoUpdateHours} ساعة عند فتح القسم")
                else L10n.t("تحديث يدوي بس"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subscription.hasUsageInfo) {
                Text(
                    text = subscriptionUsageLabel(subscription),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (
                        subscription.expiresAtMillis in 1..System.currentTimeMillis()
                    ) colors.error else colors.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (busy) {
            Box(
                modifier = Modifier.size(38.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = colors.primary,
                    strokeWidth = 2.dp
                )
            }
        } else {
            IconButton(onClick = onRefresh, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Sync,
                    contentDescription = L10n.t("تحديث الاشتراك الآن"),
                    tint = colors.primary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
        IconButton(
            onClick = onDelete,
            enabled = !busy,
            modifier = Modifier.size(38.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Delete,
                contentDescription = L10n.t("حذف الاشتراك وبروفايلاته"),
                tint = colors.error.copy(alpha = 0.85f),
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

/** سطر استهلاك/انتهاء الاشتراك كما أبلغه المزوّد، أو فارغ. */
internal fun subscriptionUsageLabel(subscription: Subscription): String {
    val parts = mutableListOf<String>()
    if (subscription.usageTotalBytes > 0L) {
        val used = formatBytesShort(subscription.usageUsedBytes)
        val total = formatBytesShort(subscription.usageTotalBytes)
        parts += L10n.t("الاستهلاك: $used من $total")
    } else if (subscription.usageUsedBytes > 0L) {
        parts += L10n.t(
            "الاستهلاك: ${formatBytesShort(subscription.usageUsedBytes)}"
        )
    }
    if (subscription.expiresAtMillis > 0L) {
        val date = SimpleDateFormat("dd/MM/yyyy", Locale("ar", "EG"))
            .format(Date(subscription.expiresAtMillis))
        parts += if (subscription.expiresAtMillis <= System.currentTimeMillis()) {
            L10n.t("انتهى الاشتراك في $date")
        } else {
            L10n.t("ينتهي الاشتراك في $date")
        }
    }
    return parts.joinToString(" · ")
}

internal fun formatBytesShort(bytes: Long): String = when {
    bytes >= 1_000_000_000L ->
        "%.2f GB".format(Locale.US, bytes / 1_000_000_000.0)
    bytes >= 1_000_000L ->
        "%.1f MB".format(Locale.US, bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.1f KB".format(Locale.US, bytes / 1_000.0)
    else -> "$bytes B"
}

private fun formatSubscriptionUpdate(millis: Long): String {
    if (millis <= 0L) return L10n.t("لسه ما اتحدّثش")
    return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("ar", "EG"))
        .format(Date(millis))
}

/**
 * إضافة اشتراك برابط HTTPS. الرابط مخفي أثناء الكتابة افتراضياً،
 * ويُجلب ويُتحقق منه قبل الحفظ؛ عند الفشل يبقى الحوار مفتوحاً
 * برسالة عربية ولا يُحفظ شيء.
 */
@Composable
private fun AddSubscriptionDialog(
    onDismiss: () -> Unit,
    onAdd: suspend (String, String, Int) -> String?
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var autoUpdateHours by remember { mutableStateOf(0) }
    var showUrl by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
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

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = colors.surface,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.CloudDownload,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(26.dp)
            )
        },
        title = {
            Text(
                L10n.t("إضافة اشتراك"),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L10n.t("الصق رابط الاشتراك https:// من المزوّد. هيتجلب دلوقتي ") +
                        L10n.t("للتحقق منه، وبروفايلاته هتتوسم باسم الاشتراك. الرابط ") +
                        L10n.t("هيتحفظ مشفّراً ومش هيظهر تاني ولا هيتسجل في اللوغ — متبعتوش لحد."),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(L10n.t("اسم الاشتراك (اختياري)")) },
                    placeholder = {
                        Text(
                            L10n.t("اشتراكي"),
                            color = colors.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    },
                    singleLine = true,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; error = null },
                    label = { Text(L10n.t("رابط الاشتراك https://")) },
                    placeholder = {
                        Text(
                            "https://…",
                            color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp
                        )
                    },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = if (showUrl) VisualTransformation.None
                    else PasswordVisualTransformation(),
                    textStyle = TextStyle(
                        textDirection = TextDirection.Ltr,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
                    ),
                    trailingIcon = {
                        TextButton(
                            onClick = { showUrl = !showUrl },
                            enabled = !busy
                        ) {
                            Text(if (showUrl) L10n.t("إخفاء") else L10n.t("إظهار"))
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = L10n.t("التحديث التلقائي عند فتح القسم:"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Subscription.AUTO_UPDATE_OPTIONS.forEach { hours ->
                        val selectedOption = autoUpdateHours == hours
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selectedOption) colors.primary
                                    else colors.surfaceVariant.copy(alpha = 0.55f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selectedOption) colors.primary
                                    else colors.outline.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable(enabled = !busy) {
                                    autoUpdateHours = hours
                                }
                                .padding(horizontal = 2.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (hours == 0) L10n.t("يدوي بس") else L10n.t("$hours ساعة"),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selectedOption) colors.onPrimary
                                else colors.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                }
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = it,
                        color = colors.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        val failure = onAdd(name, url, autoUpdateHours)
                        busy = false
                        if (failure == null) onDismiss() else error = failure
                    }
                },
                enabled = url.isNotBlank() && !busy,
                shape = RoundedCornerShape(12.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = colors.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(L10n.t("جارٍ الجلب…"))
                } else {
                    Text(L10n.t("جلب وحفظ"))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(L10n.t("إلغاء")) }
        }
    )
}

/** تعديل تجاوز المضيف SNI لبروفايل VMess/VLESS دون لمس الرابط الأصلي. */
@Composable
private fun SniOverrideEditor(profile: XrayProfile, onSave: (XrayProfile) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var sni by remember(profile.id, profile.sniOverride) {
        mutableStateOf(profile.sniOverride)
    }
    var error by remember(profile.id) { mutableStateOf<String?>(null) }
    val linkSni = remember(profile.id, profile.link) {
        runCatching { profile.parsed().sni }.getOrDefault("")
    }
    val security = remember(profile.id, profile.link) {
        runCatching { profile.parsed().security }.getOrDefault("none")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.background)
            .border(1.dp, colors.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Text(
            L10n.t("المضيف SNI — ${profile.name}"),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = when {
                security == "none" ->
                    L10n.t("الرابط ده من غير TLS/REALITY، فالمضيف SNI مش هيأثر على الاتصال.")
                linkSni.isNotBlank() ->
                    L10n.t("قيمة الرابط الأصلية: $linkSni — اكتب اسماً تاني للتجاوز، أو سيبه فاضي لاستخدامها.")
                else ->
                    L10n.t("الرابط من غير SNI — اكتب اسم مضيف لاستخدامه في TLS/REALITY، أو سيبه فاضي.")
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = sni,
            onValueChange = { sni = it },
            label = { Text(L10n.t("المضيف SNI (اختياري)")) },
            placeholder = {
                Text(
                    linkSni.ifBlank { "example.com" },
                    color = colors.onSurfaceVariant.copy(alpha = 0.7f)
                )
            },
            singleLine = true,
            textStyle = TextStyle(textDirection = TextDirection.Ltr, fontSize = 14.sp),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.primary,
                unfocusedBorderColor = colors.outline.copy(alpha = 0.55f),
                focusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
                unfocusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
                focusedTextColor = colors.onSurface,
                unfocusedTextColor = colors.onSurface,
                focusedLabelColor = colors.primary,
                unfocusedLabelColor = colors.onSurfaceVariant,
                cursorColor = colors.primary
            ),
            modifier = Modifier.fillMaxWidth()
        )
        error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    val updated = profile.copy(sniOverride = sni.trim())
                    try {
                        updated.validate()
                        error = null
                        onSave(updated)
                    } catch (e: IllegalArgumentException) {
                        error = e.message
                    }
                },
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(14.dp)
            ) { Text(L10n.t("حفظ المضيف SNI")) }
            if (profile.sniOverride.isNotBlank()) {
                OutlinedButton(
                    onClick = { sni = ""; onSave(profile.copy(sniOverride = "")) },
                    modifier = Modifier.height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface)
                ) { Text(L10n.t("إلغاء التجاوز")) }
            }
        }
    }
}


/** تعديل اسم ورابط وDNS بروفايل Xray/TUIC المحفوظ بنفس الـ id. */
@Composable
private fun EditXrayDialog(
    profile: XrayProfile,
    subscriptionTag: String?,
    onDismiss: () -> Unit,
    onSave: (XrayProfile) -> Unit
) {
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    var link by remember(profile.id) { mutableStateOf(profile.link) }
    var dnsText by remember(profile.id) {
        mutableStateOf(profile.dns.joinToString(", "))
    }
    var error by remember(profile.id) { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                L10n.t("تعديل بروفايل Xray/TUIC"),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L10n.t("الرابط يحتوي بيانات اتصال كاملة — عدّله هنا فقط ولا تشاركه. ") +
                        L10n.t("الحفظ يبقي نفس البروفايل بمفضلته وتجاوز SNI."),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                if (subscriptionTag != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = L10n.t("تنبيه: البروفايل ده من اشتراك «%1\$s»، وتحديث الاشتراك الجاي هيستبدل تعديلك.").replace("%1\$s", subscriptionTag),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(L10n.t("اسم البروفايل")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text(L10n.t("رابط البروفايل")) },
                    minLines = 3,
                    maxLines = 6,
                    textStyle = TextStyle(
                        textDirection = TextDirection.Ltr,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace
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
                    Text(it, color = colors.error,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    try {
                        onSave(profile.withEditedLink(name, link, dnsText))
                    } catch (e: IllegalArgumentException) {
                        error = e.message
                    }
                },
                enabled = link.isNotBlank(),
                shape = RoundedCornerShape(12.dp)
            ) { Text(L10n.t("حفظ")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("إلغاء")) }
        }
    )
}

@Composable
private fun PasteLinkDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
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
                L10n.t("لصق رابط Xray"),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
        },
        text = {
            Column {
                Text(
                    text = L10n.t("الصق رابطاً واحداً أو عدة روابط (كل رابط في سطر). ") +
                        L10n.t("هيتحفظ مشفّراً على جهازك بس، ومش هيظهر تاني كاملاً."),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    placeholder = {
                        Text(
                            L10n.t("vless://… أو vmess://… أو hysteria2://… أو tuic://…"),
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
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.primary,
                        unfocusedBorderColor = colors.outline.copy(alpha = 0.55f),
                        focusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
                        unfocusedContainerColor = colors.surfaceVariant.copy(alpha = 0.55f),
                        focusedTextColor = colors.onSurface,
                        unfocusedTextColor = colors.onSurface,
                        cursorColor = colors.primary
                    )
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

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
