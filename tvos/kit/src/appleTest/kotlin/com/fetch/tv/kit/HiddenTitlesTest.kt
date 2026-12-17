package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HiddenTitlesTest {

    private fun title(type: String, vararg ids: String, at: Long = 1L) = HiddenTitleSummary(ids.toList(), type, ids.first(), null, at)

    @Test
    fun `the Android TV's stored titles are read newest first and a damaged one is skipped`() {
        val feature = Json.parseToJsonElement(
            """{
              "title:movie:tt1":{"type":"string","value":"{\"ids\":[\"tt1\"],\"type\":\"movie\",\"name\":\"Old\",\"hiddenAt\":5}"},
              "title:series:tt2":{"type":"string","value":"{\"ids\":[\"tt2\",\"tmdb:2\"],\"type\":\"series\",\"name\":\"New\",\"hiddenAt\":9}"},
              "title:movie:bad":{"type":"string","value":"not json"},
              "hide_watched":{"type":"boolean","value":true}
            }"""
        ).jsonObject
        val state = HiddenTitles.read(feature)
        assertEquals(listOf("New", "Old"), state.titles.map { it.name })
        assertEquals(listOf("tt2", "tmdb:2"), state.titles.first().ids)
        assertTrue(state.hideWatched)
    }

    @Test
    fun `a movie and a show can share an id and only the same kind matches`() {
        val show = title("series", "tmdb:1")
        assertTrue(HiddenTitles.matches(show, "tmdb:1", "tv"))
        assertFalse(HiddenTitles.matches(show, "tmdb:1", "movie"))
    }

    @Test
    fun `hiding a title again under another id keeps one entry with both ids`() {
        val once = HiddenTitles.hide(JsonObject(emptyMap()), title("movie", "tt1", "tmdb:1"))
        val twice = HiddenTitles.hide(once, title("movie", "tmdb:1", at = 2L))
        val titles = HiddenTitles.read(twice).titles
        assertEquals(1, titles.size)
        assertEquals(setOf("tt1", "tmdb:1"), titles.single().ids.toSet())
        assertTrue(HiddenTitles.read(HiddenTitles.restore(twice, title("movie", "tt1"))).titles.isEmpty())
    }

    @Test
    fun `the oldest titles past the limit go`() {
        var feature = JsonObject(emptyMap())
        repeat(HiddenTitles.MAX_TITLES + 2) { feature = HiddenTitles.hide(feature, title("movie", "tt$it", at = it.toLong())) }
        val ids = HiddenTitles.read(feature).titles.map { it.ids.first() }
        assertEquals(HiddenTitles.MAX_TITLES, ids.size)
        assertFalse("tt0" in ids)
        assertFalse("tt1" in ids)
    }

    @Test
    fun `an edit whose save failed goes with the next and the last choice is kept`() {
        val pending = PendingHiddenEdits()
        val dune = title("movie", "tt1")
        val arrival = title("movie", "tt2")
        pending.add { HiddenTitles.hide(it, dune) }
        // That save failed: the next one sends both, on the website's copy.
        pending.add { HiddenTitles.hide(it, arrival) }
        pending.add { HiddenTitles.withHideWatched(it, true) }
        pending.add { HiddenTitles.withHideWatched(it, false) }
        val sent = pending.toSend()
        val website = applyHiddenEdits(JsonObject(emptyMap()), sent)
        val read = HiddenTitles.read(website)
        assertEquals(setOf("tt1", "tt2"), read.titles.flatMap { it.ids }.toSet())
        assertFalse(read.hideWatched)
        // An edit made while that save ran stays for the next one.
        pending.add { HiddenTitles.restore(it, dune) }
        assertFalse(pending.settled(sent.size))
        assertEquals(1, pending.toSend().size)
        assertTrue(pending.settled(1))
    }

    @Test
    fun `hide watched off is stored as no key`() {
        val on = HiddenTitles.withHideWatched(JsonObject(emptyMap()), true)
        assertTrue(HiddenTitles.read(on).hideWatched)
        assertEquals(emptySet<String>(), HiddenTitles.withHideWatched(on, false).keys)
    }

    @Test
    fun `unpaired not interested hides a title from suggestions at once and restores it`() {
        val scope = TestScope()
        val files = MemoryFiles()
        fun kit() = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
            scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
        )
        val kit = kit()
        val dune = MetaSummary("tt1", "movie", "Dune", null, null)
        val other = MetaSummary("tt2", "movie", "Other", null, null)
        kit.notInterested(dune) { _, _ -> }
        // Filtered before the change is saved anywhere.
        assertEquals(listOf("tt2"), kit.visibleSuggestions(listOf(dune, other)).map { it.id })
        assertEquals(listOf("tt2"), kit.visibleCatalogTitles(listOf(dune, other)).map { it.id })
        scope.testScheduler.advanceUntilIdle()
        // Kept on this device across a restart.
        assertEquals(listOf("Dune"), kit().hiddenTitles().map { it.name })

        kit.restoreHiddenTitle(kit.hiddenTitles().single()) { _, _ -> }
        assertEquals(2, kit.visibleSuggestions(listOf(dune, other)).size)
        kit.setHideWatched(true) { _, _ -> }
        assertTrue(kit.hideWatched())
    }
}
