package com.fetch.desktop.ui

import com.fetch.desktop.player.MpvArgs
import com.fetch.desktop.skip.SegmentType
import org.junit.Assert.assertEquals
import org.junit.Test

/** Settings' dead and duplicated code, folded together (#904). */
class SettingsCleanupTest {
    @Test
    fun `automatic skipping has a title for each skippable type and no other`() {
        assertEquals(SegmentType.autoSkippable.toSet(), AutoSkipTitles.keys)
        SegmentType.autoSkippable.forEach { type ->
            val (title, description) = autoSkipTitle(type)
            assert(title.isNotBlank() && description.isNotBlank()) { "$type has no title or description" }
        }
    }

    @Test
    fun `the sign-in dialog shows a URL without its scheme`() {
        assertEquals("trakt.tv/activate", displayHost("https://trakt.tv/activate"))
        assertEquals("plex.tv/link", displayHost("https://plex.tv/link/"))
        assertEquals("youtube.com/activate", displayHost("http://youtube.com/activate"))
        assertEquals("example.com", displayHost("example.com"))
    }

    @Test
    fun `one language list for Settings, Essential and profiles`() {
        assertEquals(MpvArgs.languages.map { it.code }, LanguageOptions.map { it.value })
    }
}
