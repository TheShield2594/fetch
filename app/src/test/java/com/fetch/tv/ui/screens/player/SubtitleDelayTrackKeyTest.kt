package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #928: a subtitle delay is stored per subtitle of a stream, not once per stream. */
class SubtitleDelayTrackKeyTest {
    private val streamKey = "tt1:1:1|Show.S01E01.1080p.mkv"

    private fun addon(id: String, url: String = "https://subs.example/$id.srt") =
        PlayerRuntimeController.RememberedSubtitleSelection.Addon(
            id = id, url = url, language = "en", addonName = "Subs"
        )

    private fun embedded(trackId: String?, language: String? = "en", name: String? = "English") =
        PlayerRuntimeController.RememberedSubtitleSelection.Internal(
            PlayerRuntimeController.RememberedTrackSelection(language = language, name = name, trackId = trackId)
        )

    @Test
    fun `an add-on subtitle and an embedded track of one stream have different keys`() {
        val addonKey = subtitleDelayTrackKey(streamKey, addon("a"))
        val embeddedKey = subtitleDelayTrackKey(streamKey, embedded("3"))

        assertNotEquals(addonKey, embeddedKey)
        assertNotEquals(addonKey, subtitleDelayTrackKey(streamKey, addon("b")))
        assertNotEquals(embeddedKey, subtitleDelayTrackKey(streamKey, embedded("4")))
    }

    @Test
    fun `the key is stable for the same subtitle and starts with the stream key`() {
        val key = subtitleDelayTrackKey(streamKey, addon("a"))

        assertEquals(key, subtitleDelayTrackKey(streamKey, addon("a")))
        assertEquals(true, key!!.startsWith("$streamKey|sub|"))
    }

    @Test
    fun `an add-on subtitle with no id is told apart by its link`() {
        assertNotEquals(
            subtitleDelayTrackKey(streamKey, addon("", url = "https://subs.example/1.srt")),
            subtitleDelayTrackKey(streamKey, addon("", url = "https://subs.example/2.srt"))
        )
    }

    @Test
    fun `an embedded track with no id is told apart by language and name`() {
        assertNotEquals(
            subtitleDelayTrackKey(streamKey, embedded(null, "en", "English")),
            subtitleDelayTrackKey(streamKey, embedded(null, "en", "English SDH"))
        )
    }

    @Test
    fun `no subtitle choice, subtitles off or no stream key gives no track key`() {
        assertNull(subtitleDelayTrackKey(streamKey, null))
        assertNull(subtitleDelayTrackKey(streamKey, PlayerRuntimeController.RememberedSubtitleSelection.Disabled))
        assertNull(subtitleDelayTrackKey(null, addon("a")))
    }
}
