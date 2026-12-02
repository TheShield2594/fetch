package com.fetch.tv.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPreviewTest {

    @Test
    fun `the panel keeps the whole description`() {
        val long = "A long explanation. ".repeat(20).trim()
        val preview = SettingsPreviews.row(SettingsPreviewSource("Bold", long), tracked = false, changed = false)
        assertEquals("Bold", preview.title)
        assertEquals(long, preview.description)
    }

    @Test
    fun `a blank description is left out`() {
        assertNull(SettingsPreviews.row(SettingsPreviewSource("Bold", " "), tracked = false, changed = false).description)
    }

    @Test
    fun `an unchanged switch's default is its state`() {
        val preview = SettingsPreviews.row(SettingsPreviewSource("Bold", checked = true), tracked = true, changed = false)
        assertEquals(SettingsPreviewDefault.Switch(on = true), preview.default)
        assertFalse(preview.changed)
    }

    @Test
    fun `a changed switch's default is the other state`() {
        val preview = SettingsPreviews.row(SettingsPreviewSource("Bold", checked = true), tracked = true, changed = true)
        assertEquals(SettingsPreviewDefault.Switch(on = false), preview.default)
        assertTrue(preview.changed)
    }

    @Test
    fun `an unchanged value is the default, a changed one is not guessed`() {
        val source = SettingsPreviewSource("Size", value = "120%")
        assertEquals(SettingsPreviewDefault.Value("120%"), SettingsPreviews.row(source, tracked = true, changed = false).default)
        val changed = SettingsPreviews.row(source, tracked = true, changed = true)
        assertNull(changed.default)
        assertTrue(changed.changed)
    }

    @Test
    fun `a row the app doesn't track shows no default and is never changed`() {
        val preview = SettingsPreviews.row(SettingsPreviewSource("Sign in", checked = false, value = "Off"), tracked = false, changed = true)
        assertNull(preview.default)
        assertFalse(preview.changed)
    }

    @Test
    fun `a row is found by its title on its page`() {
        val titles = mapOf("sub_size" to "Size", "sub_bold" to "Bold")
        assertEquals(
            "sub_bold",
            SettingsPreviews.keyOf(SettingsPlatform.DESKTOP, SettingsPageId.SUBTITLES, "Bold") { titles[it] }
        )
        assertNull(SettingsPreviews.keyOf(SettingsPlatform.DESKTOP, SettingsPageId.AUDIO, "Bold") { titles[it] })
    }
}
