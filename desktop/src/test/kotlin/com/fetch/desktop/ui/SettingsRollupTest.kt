package com.fetch.desktop.ui

import com.fetch.desktop.FilterRowFilters
import com.fetch.desktop.data.AppearanceSettings
import com.fetch.tv.domain.model.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings' low-severity fixes (#895). */
class SettingsRollupTest {
    @Test
    fun `filter row years must run from earlier to later`() {
        assertTrue(filterRowYearsInOrder(FilterRowFilters()))
        assertTrue(filterRowYearsInOrder(FilterRowFilters(yearFrom = 2020)))
        assertTrue(filterRowYearsInOrder(FilterRowFilters(yearTo = 1990)))
        assertTrue(filterRowYearsInOrder(FilterRowFilters(yearFrom = 2000, yearTo = 2000)))
        assertFalse(filterRowYearsInOrder(FilterRowFilters(yearFrom = 2010, yearTo = 2000)))
    }

    @Test
    fun `a saved genre stays offered while genres load or fail`() {
        assertEquals(listOf("Drama"), filterRowGenreChoices(emptyList(), "Drama"))
        assertEquals(listOf("Comedy", "Drama"), filterRowGenreChoices(listOf("Comedy", "Drama"), "Drama"))
        assertEquals(listOf("Comedy"), filterRowGenreChoices(listOf("Comedy"), null))
    }

    @Test
    fun `the Custom swatch selects a saved theme first, then edits it`() {
        val saved = AppearanceSettings(customThemeColors = "#112233,#445566,#778899")
        assertEquals(CustomSwatchClick.SELECT, customSwatchClick(AppTheme.FETCH, saved))
        assertEquals(CustomSwatchClick.EDIT, customSwatchClick(AppTheme.CUSTOM, saved))
        // Nothing saved yet: straight to the editor.
        assertEquals(CustomSwatchClick.EDIT, customSwatchClick(AppTheme.FETCH, AppearanceSettings()))
    }

    @Test
    fun `catalog arrows follow the catalog order, folder rows the list`() {
        val list = listOf("a", "folder:1", "b", "folder:2")
        val catalogs = listOf("a", "b")
        // The last catalog can't move down, though a folder row follows it.
        assertEquals(true to false, homeCatalogMoveBounds(list, catalogs, "b", isCatalog = true))
        assertEquals(false to true, homeCatalogMoveBounds(list, catalogs, "a", isCatalog = true))
        assertEquals(true to true, homeCatalogMoveBounds(list, catalogs, "folder:1", isCatalog = false))
        assertEquals(true to false, homeCatalogMoveBounds(list, catalogs, "folder:2", isCatalog = false))
        assertEquals(false to false, homeCatalogMoveBounds(list, catalogs, "gone", isCatalog = false))
    }
}
