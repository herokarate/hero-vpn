package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/**
 * بحث فوري وترتيب ومفضلة لقوائم البروفايلات — منطق نقي عام.
 *
 * لا يعتمد على أي نوع بروفايل بعينه: الدوال العامة تأخذ محدِّدات
 * (selectors) لاستخراج id/name/createdAt/lastLatency/favorite من
 * أي عنصر، فتخدم بروفايلات TLS/SSH وXray وOpenVPN
 * كما هي دون تعديلها. ولمن يفضّل واجهة جاهزة توجد
 * [ProfileListItem] و[ProfileListEntry] مع دوال مختصرة لهما.
 *
 * قواعد ثابتة في كل الترتيبات:
 * - المفضلة تثبت بالأعلى دائماً مهما كان معيار الترتيب.
 * - حسم التعادل بالاسم (بعد التطبيع) ثم المعرّف، فالترتيب
 *   حتمي ولا يقفز بين إعادة رسم وأخرى.
 * - في «الأسرع» العناصر بلا قياس زمن (null) تأتي أخيراً داخل
 *   طبقتها، لا تُعامَل كصفر.
 */

/** معيار ترتيب قائمة البروفايلات. */
enum class ProfileSort(val label: String) {
    /** أبجدي بالاسم بعد تطبيع الحروف العربية/اللاتينية. */
    NAME(L10n.t("الاسم")),
    /** الأحدث إنشاءً أولاً. */
    NEWEST(L10n.t("الأحدث")),
    /** الأسرع قياساً (أقل زمن استجابة) أولاً، وبلا قياس أخيراً. */
    FASTEST(L10n.t("الأسرع"))
}

/** واجهة اختيارية لعنصر قائمة بروفايلات لمن يريد ربطاً مباشراً. */
interface ProfileListItem {
    val id: String
    val name: String
    val createdAtMs: Long
    val lastLatencyMs: Long?
    val favorite: Boolean
}

/**
 * عنصر قائمة جاهز خفيف: الـ ViewModel يبنيه من أي بروفايل
 * (مع إبقاء مرجع البروفايل الأصلي عنده بالمعرّف)، والواجهة
 * تعرضه مباشرة. [extraText] نص إضافي قابل للبحث (نوع الوضع،
 * اسم الاشتراك…) لا يظهر بالضرورة في العنوان.
 */
data class ProfileListEntry(
    override val id: String,
    override val name: String,
    override val createdAtMs: Long = 0L,
    override val lastLatencyMs: Long? = null,
    override val favorite: Boolean = false,
    val extraText: String = ""
) : ProfileListItem

object ProfileListLogic {

    /**
     * تطبيع نص للبحث والترتيب: حروف صغيرة، قصّ وطيّ المسافات،
     * حذف التشكيل العربي والتطويل، وتوحيد صور الألف (إ أ آ ٱ ← ا)
     * والياء/الألف المقصورة (ى ← ي) والتاء المربوطة (ة ← ه) حتى
     * يجد المستخدم «المانيا» وهو يكتب «ألمانيا» أو العكس.
     */
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        var lastWasSpace = true // يقصّ المسافات البادئة أيضاً
        for (raw in text) {
            val ch = when (raw) {
                'إ', 'أ', 'آ', 'ٱ' -> 'ا'
                'ى' -> 'ي'
                'ة' -> 'ه'
                'ؤ' -> 'و'
                'ئ' -> 'ي'
                // التشكيل والتطويل: يُحذف
                in '\u064B'..'\u0652', '\u0670', '\u0640' -> continue
                else -> raw.lowercaseChar()
            }
            if (ch.isWhitespace()) {
                if (!lastWasSpace) out.append(' ')
                lastWasSpace = true
            } else {
                out.append(ch)
                lastWasSpace = false
            }
        }
        return out.toString().trim()
    }

    /**
     * هل يطابق النص بحث المستخدم؟ كل كلمات البحث (بعد التطبيع)
     * يجب أن تظهر كأجزاء داخل النص المطبّع، بأي ترتيب — فبحث
     * «ألمانيا سريع» يجد «سريع — ألمانيا». بحث فارغ يطابق الكل.
     */
    fun matches(searchableText: String, query: String): Boolean {
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isEmpty()) return true
        val haystack = normalize(searchableText)
        return normalizedQuery.split(' ').all { token -> token in haystack }
    }

    /**
     * ترتيب عام: المفضلة أولاً، ثم [sort]، ثم الاسم والمعرّف
     * لحسم التعادل. لا يُعدَّل الإدخال؛ تُرجع قائمة جديدة.
     */
    fun <T> sort(
        items: List<T>,
        sort: ProfileSort,
        idOf: (T) -> String,
        nameOf: (T) -> String,
        createdAtOf: (T) -> Long,
        latencyOf: (T) -> Long?,
        favoriteOf: (T) -> Boolean
    ): List<T> = items.sortedWith(
        compareByDescending<T> { favoriteOf(it) }
            .thenComparator { a, b ->
                when (sort) {
                    ProfileSort.NAME ->
                        normalize(nameOf(a)).compareTo(normalize(nameOf(b)))
                    ProfileSort.NEWEST ->
                        createdAtOf(b).compareTo(createdAtOf(a))
                    ProfileSort.FASTEST -> {
                        val latencyA = latencyOf(a)
                        val latencyB = latencyOf(b)
                        when {
                            latencyA == null && latencyB == null -> 0
                            latencyA == null -> 1 // بلا قياس أخيراً
                            latencyB == null -> -1
                            else -> latencyA.compareTo(latencyB)
                        }
                    }
                }
            }
            .thenBy { normalize(nameOf(it)) }
            .thenBy { idOf(it) }
    )

    /**
     * بحث + ترتيب في خطوة واحدة (ما تحتاجه الواجهة عند كل ضغطة
     * مفتاح). [extraTextOf] نص إضافي يدخل البحث مع الاسم
     * (نوع الوضع/الاشتراك) دون أن يؤثر في الترتيب.
     */
    fun <T> searchAndSort(
        items: List<T>,
        query: String,
        sort: ProfileSort,
        idOf: (T) -> String,
        nameOf: (T) -> String,
        createdAtOf: (T) -> Long,
        latencyOf: (T) -> Long?,
        favoriteOf: (T) -> Boolean,
        extraTextOf: (T) -> String = { "" }
    ): List<T> {
        val filtered = if (normalize(query).isEmpty()) {
            items
        } else {
            items.filter { matches(nameOf(it) + " " + extraTextOf(it), query) }
        }
        return sort(filtered, sort, idOf, nameOf, createdAtOf, latencyOf, favoriteOf)
    }

    // ---- دوال مختصرة لعناصر ProfileListItem / ProfileListEntry ----

    fun <T : ProfileListItem> sort(items: List<T>, sort: ProfileSort): List<T> =
        sort(
            items, sort,
            idOf = { it.id },
            nameOf = { it.name },
            createdAtOf = { it.createdAtMs },
            latencyOf = { it.lastLatencyMs },
            favoriteOf = { it.favorite }
        )

    fun searchAndSort(
        items: List<ProfileListEntry>,
        query: String,
        sort: ProfileSort
    ): List<ProfileListEntry> = searchAndSort(
        items, query, sort,
        idOf = { it.id },
        nameOf = { it.name },
        createdAtOf = { it.createdAtMs },
        latencyOf = { it.lastLatencyMs },
        favoriteOf = { it.favorite },
        extraTextOf = { it.extraText }
    )

    /**
     * قلب علامة المفضلة لعنصر واحد بالمعرّف وإرجاع قائمة جديدة
     * (بقية العناصر كما هي). معرّف غير موجود = القائمة نفسها.
     * الحفظ الفعلي مسؤولية المستدعي في مخزن البروفايل المعني.
     */
    fun toggledFavorite(
        items: List<ProfileListEntry>,
        id: String
    ): List<ProfileListEntry> = items.map { entry ->
        if (entry.id == id) entry.copy(favorite = !entry.favorite) else entry
    }

    /** عدد المفضلة (لعرضه في ترويسة القسم مثلاً). */
    fun favoriteCount(items: List<ProfileListItem>): Int =
        items.count { it.favorite }
}
