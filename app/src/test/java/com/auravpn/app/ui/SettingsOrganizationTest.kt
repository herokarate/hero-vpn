package com.auravpn.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsOrganizationTest {
    @Test fun shizukuIsIndependentAndOrdered() {
        val ids = SETTINGS_GROUPS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("shizuku" in ids)
        assertTrue(ids.indexOf("security") < ids.indexOf("shizuku"))
        assertTrue(ids.indexOf("shizuku") < ids.indexOf("diagnostics"))
        assertFalse(settingsGroup("security").matches("shizuku"))
        assertTrue(settingsGroup("shizuku").matches("shizuku"))
        assertTrue(settingsGroup("shizuku").matches("SoftAP"))
    }

    @Test fun everyGroupExplainsItsContent() {
        SETTINGS_GROUPS.forEach {
            assertTrue(it.title.isNotBlank())
            assertTrue(it.subtitle.isNotBlank())
            assertTrue(it.keywords.isNotBlank())
        }
    }

    @Test fun searchOpensOnlyMatchingAndFoldStateIsKept() {
        assertTrue(settingsGroupExpanded("shizuku", "shizuku", emptyMap()))
        assertFalse(settingsGroupExpanded("security", "shizuku", emptyMap()))
        assertFalse(settingsGroupExpanded("share", "", emptyMap()))
        assertTrue(
            settingsGroupExpanded("share", "", mapOf("share" to true))
        )
        assertTrue(anySettingsGroupMatches("نسخة احتياطية"))
        assertFalse(anySettingsGroupMatches("zzzz-no-match"))
    }
}
