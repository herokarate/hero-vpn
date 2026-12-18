package com.auravpn.app.data

import android.content.Context

/**
 * بيانات وصفية غير سرية للبروفايلات: مفضلة، ترتيب القائمة،
 * آخر زمن قياس، وتاريخ أول ظهور (لترتيب «الأحدث»).
 * المفتاح دائماً "mode:profileId" حتى لا تتصادم المعرفات بين الأوضاع.
 * تُحفظ في SharedPreferences عادية وتدخل النسخة الاحتياطية.
 */
class ProfileMetaStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun favorites(): Set<String> =
        prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun isFavorite(key: String): Boolean = key in favorites()

    fun toggleFavorite(key: String): Boolean {
        val current = favorites().toMutableSet()
        val nowFavorite = if (key in current) {
            current.remove(key); false
        } else {
            current.add(key); true
        }
        prefs.edit().putStringSet(KEY_FAVORITES, current).apply()
        return nowFavorite
    }

    fun sortFor(mode: String): ProfileSort =
        runCatching {
            ProfileSort.valueOf(prefs.getString(KEY_SORT_PREFIX + mode, null) ?: "")
        }.getOrDefault(ProfileSort.NAME)

    fun setSortFor(mode: String, sort: ProfileSort) {
        prefs.edit().putString(KEY_SORT_PREFIX + mode, sort.name).apply()
    }

    /** آخر زمن قياس معروف بالملي ثانية، أو null إن لم يُقَس. */
    fun latencyMs(key: String): Long? =
        prefs.getLong(KEY_LATENCY_PREFIX + key, -1L).takeIf { it >= 0L }

    fun setLatencyMs(key: String, latencyMs: Long?) {
        val editor = prefs.edit()
        if (latencyMs == null) editor.remove(KEY_LATENCY_PREFIX + key)
        else editor.putLong(KEY_LATENCY_PREFIX + key, latencyMs)
        editor.apply()
    }

    /**
     * تاريخ أول ظهور للبروفايل؛ يُسجَّل عند أول طلب ويبقى ثابتاً،
     * فيعمل ترتيب «الأحدث» حتى للبروفايلات القديمة بلا تاريخ إنشاء.
     */
    fun createdAtMs(key: String, nowMs: Long = System.currentTimeMillis()): Long {
        val existing = prefs.getLong(KEY_CREATED_PREFIX + key, 0L)
        if (existing > 0L) return existing
        prefs.edit().putLong(KEY_CREATED_PREFIX + key, nowMs).apply()
        return nowMs
    }

    /** تاريخ انتهاء اختياري للبروفايل بالمللي ثانية، أو 0 إن لم يُضبط. */
    fun expiryAtMs(key: String): Long =
        prefs.getLong(KEY_EXPIRY_PREFIX + key, 0L).coerceAtLeast(0L)

    fun setExpiryAtMs(key: String, expiresAtMs: Long) {
        val editor = prefs.edit()
        if (expiresAtMs <= 0L) editor.remove(KEY_EXPIRY_PREFIX + key)
        else editor.putLong(KEY_EXPIRY_PREFIX + key, expiresAtMs)
        editor.apply()
    }

    /** كل تواريخ الانتهاء المضبوطة: مفتاح البروفايل ← وقت الانتهاء. */
    fun expiries(): Map<String, Long> = prefs.all.entries
        .filter { it.key.startsWith(KEY_EXPIRY_PREFIX) }
        .mapNotNull { (k, v) ->
            (v as? Number)?.toLong()?.takeIf { it > 0L }
                ?.let { k.removePrefix(KEY_EXPIRY_PREFIX) to it }
        }
        .toMap()

    /**
     * استعادة بيانات بروفايل بعد التراجع عن حذفه (Undo): المفضلة
     * والقياس وتاريخ أول ظهور والانتهاء كما كانت قبل الحذف بالضبط.
     */
    fun restoreProfile(
        key: String,
        favorite: Boolean,
        latencyMs: Long?,
        createdAtMs: Long,
        expiryAtMs: Long
    ) {
        val favorites = if (favorite) favorites() + key else favorites() - key
        val editor = prefs.edit().putStringSet(KEY_FAVORITES, favorites)
        if (latencyMs == null) editor.remove(KEY_LATENCY_PREFIX + key)
        else editor.putLong(KEY_LATENCY_PREFIX + key, latencyMs)
        if (createdAtMs > 0L) editor.putLong(KEY_CREATED_PREFIX + key, createdAtMs)
        else editor.remove(KEY_CREATED_PREFIX + key)
        if (expiryAtMs > 0L) editor.putLong(KEY_EXPIRY_PREFIX + key, expiryAtMs)
        else editor.remove(KEY_EXPIRY_PREFIX + key)
        editor.apply()
    }

    /** مسح كل بيانات بروفايل محذوف الوصفية. */
    fun clearProfile(key: String) {
        val favorites = favorites() - key
        prefs.edit()
            .putStringSet(KEY_FAVORITES, favorites)
            .remove(KEY_LATENCY_PREFIX + key)
            .remove(KEY_CREATED_PREFIX + key)
            .remove(KEY_EXPIRY_PREFIX + key)
            .apply()
    }

    /** مسح بيانات وضع أُزيل كلياً (ترحيل WireGuard في 1.15.0). */
    fun clearMode(mode: String) {
        val prefix = "$mode:"
        val editor = prefs.edit()
        editor.putStringSet(
            KEY_FAVORITES, favorites().filterNot { it.startsWith(prefix) }.toSet()
        )
        prefs.all.keys.filter { key ->
            key == KEY_SORT_PREFIX + mode ||
                key.startsWith(KEY_LATENCY_PREFIX + prefix) ||
                key.startsWith(KEY_CREATED_PREFIX + prefix) ||
                key.startsWith(KEY_EXPIRY_PREFIX + prefix)
        }.forEach { editor.remove(it) }
        editor.apply()
    }

    /** تصدير للنسخة الاحتياطية: مفاتيح المفضلة والترتيب فقط (بلا قياسات). */
    fun exportState(): Pair<Set<String>, Map<String, String>> {
        val sorts = prefs.all.entries
            .filter { it.key.startsWith(KEY_SORT_PREFIX) }
            .mapNotNull { (k, v) -> (v as? String)?.let { k.removePrefix(KEY_SORT_PREFIX) to it } }
            .toMap()
        return favorites() to sorts
    }

    fun importState(favorites: Set<String>, sorts: Map<String, String>) {
        val editor = prefs.edit()
        editor.putStringSet(
            KEY_FAVORITES,
            favorites() + favorites.filterNot { it.startsWith("WIREGUARD:") }
        )
        sorts.forEach { (mode, sort) ->
            if (mode != "WIREGUARD" &&
                runCatching { ProfileSort.valueOf(sort) }.isSuccess
            ) {
                editor.putString(KEY_SORT_PREFIX + mode, sort)
            }
        }
        editor.apply()
    }

    companion object {
        private const val PREFS_NAME = "profile_meta"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_SORT_PREFIX = "sort_"
        private const val KEY_LATENCY_PREFIX = "latency_"
        private const val KEY_CREATED_PREFIX = "created_"
        private const val KEY_EXPIRY_PREFIX = "expiry_"

        fun key(mode: String, profileId: String): String = "$mode:$profileId"
    }
}
