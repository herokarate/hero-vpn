package com.auravpn.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبار بحث وترتيب ومفضلة قوائم البروفايلات النقي. */
class ProfileListLogicTest {

    private fun entry(
        id: String,
        name: String = id,
        createdAtMs: Long = 0L,
        latencyMs: Long? = null,
        favorite: Boolean = false,
        extraText: String = ""
    ) = ProfileListEntry(id, name, createdAtMs, latencyMs, favorite, extraText)

    @Test
    fun `normalize unifies arabic letter forms and strips diacritics`() {
        assertEquals("المانيا", ProfileListLogic.normalize("ألمانيا"))
        assertEquals("المانيا", ProfileListLogic.normalize("  أَلْمَانِيَا  "))
        assertEquals("مدرسه", ProfileListLogic.normalize("مدرسة"))
        assertEquals("علي", ProfileListLogic.normalize("على"))
        assertEquals("frankfurt de", ProfileListLogic.normalize("Frankfurt   DE"))
        assertEquals("", ProfileListLogic.normalize("   "))
    }

    @Test
    fun `matches requires all tokens in any order`() {
        assertTrue(ProfileListLogic.matches("سريع — ألمانيا فرانكفورت", "المانيا سريع"))
        assertTrue(ProfileListLogic.matches("Netherlands Amsterdam", "amster"))
        assertTrue(ProfileListLogic.matches("أي شيء", ""))
        assertTrue(ProfileListLogic.matches("أي شيء", "   "))
        assertFalse(ProfileListLogic.matches("ألمانيا", "هولندا"))
        assertFalse(ProfileListLogic.matches("ألمانيا سريع", "المانيا بطيء"))
    }

    @Test
    fun `favorites pin to top in every sort`() {
        val items = listOf(
            entry("a", name = "Alpha", createdAtMs = 300, latencyMs = 10),
            entry("z", name = "Zulu", createdAtMs = 100, latencyMs = 900, favorite = true),
            entry("m", name = "Mike", createdAtMs = 200, latencyMs = 50)
        )
        for (sort in ProfileSort.values()) {
            val sorted = ProfileListLogic.sort(items, sort)
            assertEquals("z", sorted.first().id)
        }
        assertEquals(
            listOf("z", "a", "m"),
            ProfileListLogic.sort(items, ProfileSort.NAME).map { it.id }
        )
        assertEquals(
            listOf("z", "a", "m"),
            ProfileListLogic.sort(items, ProfileSort.NEWEST).map { it.id }
        )
        assertEquals(
            listOf("z", "a", "m"),
            ProfileListLogic.sort(items, ProfileSort.FASTEST).map { it.id }
        )
    }

    @Test
    fun `fastest puts unmeasured last within their tier`() {
        val items = listOf(
            entry("none1", latencyMs = null),
            entry("slow", latencyMs = 300),
            entry("fast", latencyMs = 40),
            entry("none2", latencyMs = null, favorite = true)
        )
        assertEquals(
            listOf("none2", "fast", "slow", "none1"),
            ProfileListLogic.sort(items, ProfileSort.FASTEST).map { it.id }
        )
    }

    @Test
    fun `ties break deterministically by name then id`() {
        val items = listOf(
            entry("b", name = "Same", createdAtMs = 100, latencyMs = 50),
            entry("a", name = "Same", createdAtMs = 100, latencyMs = 50),
            entry("c", name = "Another", createdAtMs = 100, latencyMs = 50)
        )
        for (sort in ProfileSort.values()) {
            assertEquals(
                listOf("c", "a", "b"),
                ProfileListLogic.sort(items, sort).map { it.id }
            )
        }
        assertEquals(
            emptyList<ProfileListEntry>(),
            ProfileListLogic.sort(emptyList(), ProfileSort.NAME)
        )
    }

    @Test
    fun `search and sort filters by name and extra text`() {
        val items = listOf(
            entry("1", name = "ألمانيا 1", extraText = "Xray اشتراكي"),
            entry("2", name = "هولندا", extraText = "WireGuard"),
            entry("3", name = "ألمانيا 2", extraText = "TLS/SSH", favorite = true)
        )
        assertEquals(
            listOf("3", "1"),
            ProfileListLogic.searchAndSort(items, "المانيا", ProfileSort.NAME)
                .map { it.id }
        )
        assertEquals(
            listOf("2"),
            ProfileListLogic.searchAndSort(items, "wireguard", ProfileSort.NAME)
                .map { it.id }
        )
        assertEquals(
            3,
            ProfileListLogic.searchAndSort(items, "", ProfileSort.NAME).size
        )
        assertEquals(
            emptyList<ProfileListEntry>(),
            ProfileListLogic.searchAndSort(items, "اليابان", ProfileSort.NAME)
        )
    }

    @Test
    fun `generic selectors work on foreign types`() {
        data class Foreign(
            val key: String,
            val title: String,
            val born: Long,
            val ping: Long?,
            val starred: Boolean
        )
        val items = listOf(
            Foreign("x", "Beta", 10, 100, false),
            Foreign("y", "Alpha", 20, 200, false)
        )
        val sorted = ProfileListLogic.searchAndSort(
            items, "", ProfileSort.NEWEST,
            idOf = { it.key },
            nameOf = { it.title },
            createdAtOf = { it.born },
            latencyOf = { it.ping },
            favoriteOf = { it.starred }
        )
        assertEquals(listOf("y", "x"), sorted.map { it.key })
    }

    @Test
    fun `toggled favorite flips only the target`() {
        val items = listOf(entry("1"), entry("2", favorite = true))
        val toggled = ProfileListLogic.toggledFavorite(items, "1")
        assertTrue(toggled[0].favorite)
        assertTrue(toggled[1].favorite)
        assertFalse(ProfileListLogic.toggledFavorite(toggled, "1")[0].favorite)
        assertEquals(items, ProfileListLogic.toggledFavorite(items, "missing"))
        assertEquals(1, ProfileListLogic.favoriteCount(items))
    }
}
