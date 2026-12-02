package com.fetch.tv.ui.screens.settings

import com.fetch.tv.R
import com.fetch.tv.domain.settings.SettingsPreviewDefault
import com.fetch.tv.domain.settings.SettingsPreviewSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.material.icons.filled.Star

/** The Settings preview panel (#898): what it shows for the focused row, or the page with focus on the rail. */
class SettingsPreviewStateTest {

    private val subtitles = SettingsCategory.PLAYBACK_SUBTITLES
    private val bold = SettingsPreviewSource("Bold", "Draws subtitles in bold.", checked = true)
    private val size = SettingsPreviewSource("Size", null, value = "120%")

    private fun focusOn(source: SettingsPreviewSource, owner: Any = Any()) =
        SettingsPreviewFocus(owner, source, subtitles)

    private fun content(
        paneFocused: Boolean,
        focus: SettingsPreviewFocus?,
        header: SettingsPreviewHeader? = SettingsPreviewHeader(Any(), "Subtitles", "Languages and style"),
        tracked: Set<String> = setOf("Bold", "Size"),
        changed: Set<String> = emptySet()
    ) = settingsPreviewContent(
        paneFocused = paneFocused,
        focus = focus,
        header = header,
        entryTitle = "Subtitles (rail)",
        tracked = { page, title -> page == subtitles && title in tracked },
        changed = { page, title -> page == subtitles && title in changed }
    )

    @Test
    fun `focus on the rail shows the page's hero`() {
        val shown = content(paneFocused = false, focus = focusOn(bold))
        assertEquals(SettingsPreviewContent.Page("Subtitles", "Languages and style"), shown)
    }

    @Test
    fun `the hero falls back to the rail entry when the page has no header`() {
        val shown = content(paneFocused = false, focus = null, header = null)
        assertEquals(SettingsPreviewContent.Page("Subtitles (rail)", null), shown)
    }

    @Test
    fun `a focused row shows its whole description and its default`() {
        val shown = content(paneFocused = true, focus = focusOn(bold)) as SettingsPreviewContent.Row
        assertEquals("Bold", shown.preview.title)
        assertEquals("Draws subtitles in bold.", shown.preview.description)
        assertEquals(SettingsPreviewDefault.Switch(on = true), shown.preview.default)
        assertFalse(shown.preview.changed)
    }

    @Test
    fun `a changed row says so`() {
        val switch = content(paneFocused = true, focus = focusOn(bold), changed = setOf("Bold")) as SettingsPreviewContent.Row
        assertTrue(switch.preview.changed)
        assertEquals(SettingsPreviewDefault.Switch(on = false), switch.preview.default)

        val value = content(paneFocused = true, focus = focusOn(size), changed = setOf("Size")) as SettingsPreviewContent.Row
        assertTrue(value.preview.changed)
        assertNull(value.preview.default)
    }

    @Test
    fun `a row with no stored value has no default`() {
        val shown = content(paneFocused = true, focus = focusOn(bold), tracked = emptySet()) as SettingsPreviewContent.Row
        assertNull(shown.preview.default)
        assertFalse(shown.preview.changed)
    }

    @Test
    fun `the sample of the focused row's group comes with it`() {
        val slot = SettingsPreviewSampleSlot()
        val shown = content(paneFocused = true, focus = SettingsPreviewFocus(Any(), size, subtitles, slot))
        assertSame(slot, (shown as SettingsPreviewContent.Row).sample)
    }

    @Test
    fun `only the focused row updates or clears the panel`() {
        val state = SettingsPreviewState()
        val first = Any()
        val second = Any()
        state.report(focusOn(bold, first))
        // Another row recomposing doesn't take the panel over.
        state.update(focusOn(size, second))
        assertEquals(bold, state.focused?.source)
        // The focused row's own change is followed.
        state.update(focusOn(bold.copy(checked = false), first))
        assertEquals(false, state.focused?.source?.checked)
        // A row losing focus after the next one took it leaves the next one showing.
        state.report(focusOn(size, second))
        state.clear(first)
        assertEquals(size, state.focused?.source)
        state.clear(second)
        assertNull(state.focused)
    }

    @Test
    fun `the page header is kept until its own page goes`() {
        val state = SettingsPreviewState()
        val page = Any()
        val next = Any()
        state.reportHeader(SettingsPreviewHeader(page, "Layout", null))
        state.reportHeader(SettingsPreviewHeader(next, "Poster card", "Width and corners"))
        state.clearHeader(page)
        assertEquals("Poster card", state.header?.title)
        state.clearHeader(next)
        assertNull(state.header)
    }

    @Test
    fun `changed-row flows say which rows they compare`() = runBlocking {
        val key = SettingsSearchKey(SettingsCategory.APPEARANCE, R.string.appearance_high_contrast)
        val single = flowOf(true).changedRow(key, default = false)
        assertEquals(setOf(key), single.keys)
        assertEquals(setOf(key), single.first())

        val rules = listOf(
            rule<Pair<Int, Int>>(subtitles, R.string.sub_size) { it.first },
            rule<Pair<Int, Int>>(subtitles, R.string.sub_bold) { it.second }
        )
        val rows = flowOf(1 to 2).changedRows(default = 1 to 0, rules = rules)
        assertEquals(rules.map { it.key }.toSet(), rows.keys)
        assertEquals(setOf(rules[1].key), rows.first())
    }

    @Test
    fun `every page's hero wears its rail icon`() {
        SettingsCategory.entries.forEach { page ->
            val icon = settingsPageIcon(page)
            assertTrue("$page needs one icon", (icon.icon != null) != (icon.rawIconRes != null))
            // A page on its own: the rail and the hero both show the page's icon.
            assertEquals(page.toString(), icon, settingsRailIcon(page, hubPages = emptyList()))
        }
        assertEquals(SettingsPageIcon(PlaybackPage.SUBTITLES.icon), settingsRailIcon(subtitles, emptyList()))
        // A hub's entry shows the hub's icon in the rail, and so in the hero.
        val hub = listOf(SettingsCategory.TMDB, SettingsCategory.MDBLIST)
        assertEquals(
            SettingsPageIcon(androidx.compose.material.icons.Icons.Default.Star),
            settingsRailIcon(SettingsCategory.TMDB, hub)
        )
    }
}
