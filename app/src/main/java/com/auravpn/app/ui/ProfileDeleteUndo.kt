package com.auravpn.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.auravpn.app.data.ProfileMetaStore
import com.auravpn.app.data.ScheduleRule
import com.auravpn.app.data.ScheduleStore
import com.auravpn.app.data.SubscriptionStore
import com.auravpn.app.vpn.ConnectionSchedule
import com.auravpn.app.vpn.LastConnectionStore
import com.auravpn.app.vpn.VpnMode

/**
 * التراجع عن حذف بروفايل (Undo) فوق تأكيد الحذف الموجود:
 * قبل الحذف نلتقط ارتباطات البروفايل، وبعد الحذف يظهر صف
 * استرجاع صغير في موضع بطاقته نفسه داخل القائمة لثوانٍ؛
 * التراجع يعيد البروفايل بنفس معرّفه وارتباطاته.
 *
 * ما يُستعاد: البروفايل نفسه (من القسم)، المفضلة/القياس/تاريخ
 * الظهور/الانتهاء، قواعد الجدولة، آخر اتصال مختار، وعضوية
 * الاشتراك (Xray). ما لا يُستعاد بصدق: اتصال كان قائماً وفُصل
 * عند الحذف (لا إعادة اتصال تلقائية)، إحصاءات الاستهلاك
 * المحذوفة، واختصار مثبت عُطّل (إعادة تثبيته تحتاج تأكيد
 * اللانشر من جديد).
 */

/** مهلة التراجع بعد الحذف قبل أن يصبح نهائياً. */
const val DELETE_UNDO_TIMEOUT_MS = 8_000L

/** ارتباطات بروفايل لحظة ما قبل حذفه. */
data class ProfileAssociations(
    val favorite: Boolean,
    val latencyMs: Long?,
    val createdAtMs: Long,
    val expiryAtMs: Long,
    val scheduleRules: List<ScheduleRule>,
    val wasLastConnection: Boolean,
    val subscriptionIds: List<String>
)

/** حذف معلّق بانتظار تراجع أو انتهاء مهلة. */
data class PendingProfileDelete<T>(
    val profile: T,
    val profileId: String,
    val profileName: String,
    val associations: ProfileAssociations,
    val wasSelected: Boolean,
    /** موضع البروفايل في القائمة المعروضة لحظة تأكيد الحذف. */
    val displayedIndex: Int = 0,
    /** جارا البروفايل في القائمة المعروضة لتثبيت موضع الاسترجاع. */
    val previousProfileId: String? = null,
    val nextProfileId: String? = null
)

/**
 * موضع صف الاسترجاع داخل القائمة المعروضة حالياً. الجار التالي
 * هو المرساة الأقوى (الصف يحل محل البطاقة قبله مباشرة)، ثم
 * السابق، ثم الموضع الأصلي مقصوصاً لحدود القائمة — فيعمل حتى
 * لو فرغت القائمة أو كان المحذوف آخر عنصر أو تغيّر البحث/الفرز
 * أثناء مهلة التراجع. نقي وقابل للاختبار.
 */
internal fun inlineUndoInsertionIndex(
    currentProfileIds: List<String>,
    displayedIndex: Int,
    previousProfileId: String?,
    nextProfileId: String?
): Int {
    val nextIndex = nextProfileId?.let { currentProfileIds.indexOf(it) } ?: -1
    if (nextIndex >= 0) return nextIndex
    val previousIndex = previousProfileId?.let {
        currentProfileIds.indexOf(it)
    } ?: -1
    if (previousIndex >= 0) return previousIndex + 1
    return displayedIndex.coerceIn(0, currentProfileIds.size)
}

/** ترتيب صفوف القائمة مع علامة صف الاسترجاع. نقي وقابل للاختبار. */
internal fun profileRowsWithInlineUndo(
    currentProfileIds: List<String>,
    insertionIndex: Int?
): List<String> {
    if (insertionIndex == null) return currentProfileIds
    val at = insertionIndex.coerceIn(0, currentProfileIds.size)
    return currentProfileIds.toMutableList().apply {
        add(at, INLINE_UNDO_ROW_KEY)
    }
}

internal const val INLINE_UNDO_ROW_KEY = "__hero_inline_undo__"

/**
 * استبدال حذف معلّق بآخر: الجديد يحل محل القديم، والقديم يُعاد
 * ليثبّته المستدعي نهائياً. نقي وقابل للاختبار.
 */
internal fun <T> replacePendingDelete(
    current: PendingProfileDelete<T>?,
    candidate: PendingProfileDelete<T>
): Pair<PendingProfileDelete<T>, PendingProfileDelete<T>?> =
    candidate to current?.takeIf { it !== candidate }

/**
 * انتهاء مهلة حذف معلّق: لا يمسح إلا نفسه، فمؤقّت قديم لا يقتل
 * حذفاً أحدث حلّ محله. نقي وقابل للاختبار.
 */
internal fun <T> pendingDeleteAfterExpiry(
    current: PendingProfileDelete<T>?,
    expired: PendingProfileDelete<T>
): PendingProfileDelete<T>? = if (current === expired) null else current

/** قواعد جدولة تخص بروفايلاً بعينه. نقي وقابل للاختبار. */
internal fun scheduleRulesFor(
    rules: List<ScheduleRule>,
    modeName: String,
    profileId: String
): List<ScheduleRule> = rules.filter {
    it.modeName == modeName && it.profileId == profileId
}

/** إعادة معرّف لقائمة بروفايلات اشتراك دون تكرار. نقي وقابل للاختبار. */
internal fun withProfileId(profileIds: List<String>, profileId: String): List<String> =
    if (profileId in profileIds) profileIds else profileIds + profileId

/** إزالة معرّف من قائمة بروفايلات اشتراك. نقي وقابل للاختبار. */
internal fun withoutProfileId(profileIds: List<String>, profileId: String): List<String> =
    profileIds - profileId

object ProfileDeleteUndo {

    /**
     * التقاط الارتباطات قبل الحذف. يُستدعى من خيط خلفي قبل
     * store.delete وProfileCatalog.onProfileDeleted حصراً.
     */
    fun capture(context: Context, mode: VpnMode, profileId: String): ProfileAssociations {
        val app = context.applicationContext
        val meta = ProfileMetaStore(app)
        val key = ProfileMetaStore.key(mode.name, profileId)
        val last = LastConnectionStore(app).load()
        return ProfileAssociations(
            favorite = meta.isFavorite(key),
            latencyMs = meta.latencyMs(key),
            // القائمة المعروضة سجّلت تاريخ الظهور أصلاً؛ النداء هنا
            // يقرأه كما هو ولا يغيّر ترتيب «الأحدث»
            createdAtMs = meta.createdAtMs(key),
            expiryAtMs = meta.expiryAtMs(key),
            scheduleRules = scheduleRulesFor(
                ScheduleStore(app).loadAll(), mode.name, profileId
            ),
            wasLastConnection = last?.mode == mode && last.profileId == profileId,
            subscriptionIds = if (mode == VpnMode.XRAY) {
                SubscriptionStore(app).loadAll()
                    .filter { profileId in it.profileIds }
                    .map { it.id }
            } else {
                emptyList()
            }
        )
    }

    /**
     * استعادة الارتباطات بعد إعادة البروفايل نفسه إلى مخزنه.
     * يُستدعى من خيط خلفي.
     */
    fun restore(
        context: Context,
        mode: VpnMode,
        profileId: String,
        associations: ProfileAssociations
    ) {
        val app = context.applicationContext
        ProfileMetaStore(app).restoreProfile(
            key = ProfileMetaStore.key(mode.name, profileId),
            favorite = associations.favorite,
            latencyMs = associations.latencyMs,
            createdAtMs = associations.createdAtMs,
            expiryAtMs = associations.expiryAtMs
        )
        if (associations.scheduleRules.isNotEmpty()) {
            val schedules = ScheduleStore(app)
            associations.scheduleRules.forEach { schedules.upsert(it) }
            ConnectionSchedule.reschedule(app)
        }
        if (associations.wasLastConnection) {
            LastConnectionStore(app).save(mode, profileId)
        }
        if (associations.subscriptionIds.isNotEmpty()) {
            val subscriptions = SubscriptionStore(app)
            associations.subscriptionIds.forEach { subscriptionId ->
                subscriptions.byId(subscriptionId)?.let { subscription ->
                    subscriptions.upsert(
                        subscription.copy(
                            profileIds = withProfileId(
                                subscription.profileIds, profileId
                            )
                        )
                    )
                }
            }
        }
    }

    /**
     * تثبيت الحذف بعد انتهاء مهلة التراجع: إزالة معرّف Xray
     * المعلّق من اشتراكاته (بقية الارتباطات نظّفها الحذف نفسه).
     * يُستدعى من خيط خلفي.
     */
    fun finalizeDelete(context: Context, mode: VpnMode, profileId: String) {
        if (mode != VpnMode.XRAY) return
        val app = context.applicationContext
        val subscriptions = SubscriptionStore(app)
        subscriptions.loadAll()
            .filter { profileId in it.profileIds }
            .forEach { subscription ->
                subscriptions.upsert(
                    subscription.copy(
                        profileIds = withoutProfileId(
                            subscription.profileIds, profileId
                        )
                    )
                )
            }
    }
}

/**
 * صف استرجاع صغير مدمج في القائمة في موضع البروفايل المحذوف
 * نفسه (طلب أحمد: لا رسالة كبيرة بعيدة عن مكان الحذف). اسم
 * البروفايل وزر «تراجع» واضح وإغلاق، بارتفاع بطاقة مدمجة قصيرة.
 * انتهاء المهلة مسؤولية القسم (LaunchedEffect على الحذف المعلّق).
 */
@Composable
fun DeleteUndoInlineRow(
    profileName: String,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hero = LocalHeroColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(hero.danger.copy(alpha = 0.10f))
                .border(
                    1.dp,
                    hero.danger.copy(alpha = 0.45f),
                    RoundedCornerShape(16.dp)
                )
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
        ) {
            Text(
                text = L10n.t("تم حذف بروفايل $profileName."),
                style = MaterialTheme.typography.bodyMedium,
                color = hero.textHi,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onUndo,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = hero.primary,
                    contentColor = hero.onPrimary
                ),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(L10n.t("تراجع"), fontWeight = FontWeight.Bold)
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = L10n.t("إغلاق"),
                    tint = hero.textLo,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}
