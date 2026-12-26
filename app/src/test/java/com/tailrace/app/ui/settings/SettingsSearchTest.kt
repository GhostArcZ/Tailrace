package com.tailrace.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test
    fun hyphensAccentsAndCapitalsDontMatter() {
        assertEquals("wifi only", searchable("Wi-Fi only"))
        assertEquals("limite de velocite", searchable("Limite de vélocité"))
        assertEquals("التنزيل", searchable("التنزيل"))
    }

    @Test
    fun eachPageHasSettingsToFindAndEachSettingOnePlace() {
        assertEquals(SettingsPage.entries.toSet(), SearchableSettings.mapNotNull { it.page }.toSet())
        assertEquals(SearchableSettings.size, SearchableSettings.map { it.title }.distinct().size)
        // The proxy is a sheet of its own: the only one without a page.
        assertTrue(SearchableSettings.count { it.page == null } == 1)
    }
}
