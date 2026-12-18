package com.auravpn.app.ui

import com.auravpn.app.data.ScheduleAction
import com.auravpn.app.data.ScheduleRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** منطق التراجع عن الحذف النقي: جدولة واشتراك وموضع الصف المدمج. */
class ProfileUndoLogicTest {

    @Test
    fun scheduleRulesForPicksOnlyThisProfile() {
        val mine = ScheduleRule(
            id = "a", action = ScheduleAction.CONNECT,
            modeName = "XRAY", profileId = "p1"
        )
        val otherProfile = ScheduleRule(
            id = "b", action = ScheduleAction.CONNECT,
            modeName = "XRAY", profileId = "p2"
        )
        val otherMode = ScheduleRule(
            id = "c", action = ScheduleAction.CONNECT,
            modeName = "OPENVPN", profileId = "p1"
        )
        assertEquals(
            listOf(mine),
            scheduleRulesFor(listOf(mine, otherProfile, otherMode), "XRAY", "p1")
        )
    }

    @Test
    fun subscriptionMembershipRoundTrip() {
        val ids = listOf("p1", "p2")
        assertEquals(ids, withProfileId(ids, "p1"))
        assertEquals(listOf("p1", "p2", "p3"), withProfileId(ids, "p3"))
        assertEquals(listOf("p2"), withoutProfileId(ids, "p1"))
        assertEquals(ids, withoutProfileId(ids, "missing"))
    }

    @Test
    fun undoTimeoutIsReasonable() {
        assertEquals(8_000L, DELETE_UNDO_TIMEOUT_MS)
    }

    @Test
    fun inlineUndoSitsWhereDeletedProfileWas() {
        // حذف الأوسط: الصف قبل الجار التالي مباشرة
        assertEquals(
            1,
            inlineUndoInsertionIndex(listOf("a", "c"), 1, "a", "c")
        )
        assertEquals(
            listOf("a", INLINE_UNDO_ROW_KEY, "c"),
            profileRowsWithInlineUndo(listOf("a", "c"), 1)
        )
        // حذف الأول
        assertEquals(
            0,
            inlineUndoInsertionIndex(listOf("b", "c"), 0, null, "b")
        )
        // حذف الأخير: بعد السابق في نهاية القائمة
        assertEquals(
            2,
            inlineUndoInsertionIndex(listOf("a", "b"), 2, "b", null)
        )
        assertEquals(
            listOf("a", "b", INLINE_UNDO_ROW_KEY),
            profileRowsWithInlineUndo(listOf("a", "b"), 2)
        )
        // فرغت القائمة: الصف وحده في مكانه المنطقي
        assertEquals(
            0,
            inlineUndoInsertionIndex(emptyList(), 0, null, null)
        )
        assertEquals(
            listOf(INLINE_UNDO_ROW_KEY),
            profileRowsWithInlineUndo(emptyList(), 0)
        )
    }

    @Test
    fun inlineUndoAnchorsSurviveFilterAndSortChanges() {
        // البحث أخفى الجار السابق وبقي التالي: يثبت قبل التالي
        assertEquals(
            0,
            inlineUndoInsertionIndex(listOf("c", "d"), 1, "a", "c")
        )
        // الفرز نقل الجارين: التالي مرساة أولى أينما صار
        assertEquals(
            2,
            inlineUndoInsertionIndex(listOf("a", "d", "c"), 1, "a", "c")
        )
        // اختفى الجاران (بحث جديد): الموضع الأصلي مقصوصاً للحدود
        assertEquals(
            1,
            inlineUndoInsertionIndex(listOf("x"), 5, "a", "c")
        )
        assertEquals(
            listOf("x"),
            profileRowsWithInlineUndo(listOf("x"), null)
        )
    }

    private fun pending(id: String) = PendingProfileDelete(
        profile = id,
        profileId = id,
        profileName = id,
        associations = ProfileAssociations(
            favorite = false,
            latencyMs = null,
            createdAtMs = 0L,
            expiryAtMs = 0L,
            scheduleRules = emptyList(),
            wasLastConnection = false,
            subscriptionIds = emptyList()
        ),
        wasSelected = false
    )

    @Test
    fun deletingAnotherReplacesPendingAndReturnsOldToFinalize() {
        val first = pending("p1")
        val second = pending("p2")
        val (next, replaced) = replacePendingDelete(first, second)
        assertSame(second, next)
        assertSame(first, replaced)
        val (only, none) = replacePendingDelete(null, first)
        assertSame(first, only)
        assertNull(none)
    }

    @Test
    fun expiryOnlyClearsItsOwnPendingDelete() {
        val first = pending("p1")
        val second = pending("p2")
        // مؤقّت الحذف الأول لا يقتل الثاني الذي حل محله
        assertSame(second, pendingDeleteAfterExpiry(second, first))
        assertNull(pendingDeleteAfterExpiry(first, first))
        assertNull(pendingDeleteAfterExpiry(null, first))
    }
}
