package com.fetch.desktop.ui

import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.DesktopSettings
import com.fetch.tv.domain.settings.SettingsPreviewDefault
import com.fetch.tv.domain.settings.SettingsPreviewSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The desktop's Settings preview panel (#898): a row's default and changed state come from the catalogue. */
class SettingsPreviewPanelTest {

    private val bold = SettingsPreviewSource("Bold", "Heavier subtitle text.", checked = false)

    @Test
    fun `an unchanged row shows its default`() {
        val preview = desktopRowPreview(bold, SettingsPage.SUBTITLES, DesktopSettings())
        assertEquals(SettingsPreviewDefault.Switch(on = false), preview.default)
        assertFalse(preview.changed)
        assertEquals("Heavier subtitle text.", preview.description)
    }

    @Test
    fun `a changed row says so and shows the default it left`() {
        val settings = DesktopSettings().let { it.copy(player = it.player.copy(subtitleBold = true)) }
        val preview = desktopRowPreview(bold.copy(checked = true), SettingsPage.SUBTITLES, settings)
        assertTrue(preview.changed)
        assertEquals(SettingsPreviewDefault.Switch(on = false), preview.default)
    }

    @Test
    fun `a row the catalogue doesn't track has no default`() {
        val preview = desktopRowPreview(SettingsPreviewSource("Not a setting", checked = true), SettingsPage.SUBTITLES, DesktopSettings())
        assertNull(preview.default)
        assertFalse(preview.changed)
    }
}
