package com.fetch.tv.core.player

import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DirectAutoPlayTest {
    private val auto = DirectAutoPlay(StreamAutoPlaySelection(isPlayable = { it.url != null }))
    private val rules = StreamRankingRules()

    private fun stream(name: String, addon: String = "Addon", url: String? = "https://cdn.example/$name.mkv") = Stream(
        name = name,
        title = name,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(notWebReady = null, bingeGroup = null, countryWhitelist = null, proxyHeaders = null, filename = null),
        addonName = addon,
        addonLogo = null
    )

    private fun decide(
        streams: List<Stream>,
        settings: StreamAutoPlaySettings = StreamAutoPlaySettings(),
        answered: Set<String> = streams.map { it.addonName }.toSet(),
        needed: Set<String>? = null,
        all: Boolean = false,
        elapsedMs: Long = 0,
        remembered: Stream? = null,
    ) = auto.decide(streams, settings, setOf("A", "B", "Addon"), remembered, answered, needed, all, elapsedMs, rules)

    private val sd = stream("Movie 480p", "A")
    private val uhd = stream("Movie 2160p WEB-DL", "B")

    @Test
    fun `best match waits for slower addons until the wait is up, then plays the best so far`() {
        val waiting = StreamAutoPlaySettings(timeoutSeconds = 10, startEarly = false)
        assertEquals(DirectAutoPlay.Decision.Wait, decide(listOf(sd), waiting, elapsedMs = 2_000))
        assertEquals(DirectAutoPlay.Decision.Play(sd, false), decide(listOf(sd), waiting, elapsedMs = 10_000))
        assertEquals(DirectAutoPlay.Decision.Play(uhd, false), decide(listOf(sd, uhd), waiting, all = true))
    }

    @Test
    fun `start without waiting plays a source that is good enough at once`() {
        val early = StreamAutoPlaySettings(timeoutSeconds = 30, startEarly = true)
        assertEquals(DirectAutoPlay.Decision.Play(uhd, false), decide(listOf(uhd), early, elapsedMs = 100))
        // Below the preferred quality it waits for more.
        assertEquals(DirectAutoPlay.Decision.Wait, decide(listOf(sd), early, elapsedMs = 100))
    }

    @Test
    fun `first source plays in the addons' order`() {
        val first = StreamAutoPlaySettings(mode = StreamAutoPlayMode.FIRST_STREAM)
        assertEquals(DirectAutoPlay.Decision.Play(sd, false), decide(listOf(sd, uhd), first, all = true))
    }

    @Test
    fun `regex match plays the first source its pattern allows, else the list shows`() {
        val regex = StreamAutoPlaySettings(mode = StreamAutoPlayMode.REGEX_MATCH, regex = "2160p")
        assertEquals(DirectAutoPlay.Decision.Play(uhd, false), decide(listOf(sd, uhd), regex, all = true))
        assertEquals(DirectAutoPlay.Decision.ShowList, decide(listOf(sd), regex, all = true))
    }

    @Test
    fun `a broken pattern or manual mode doesn't pick by itself`() {
        assertFalse(auto.isActive(StreamAutoPlaySettings(mode = StreamAutoPlayMode.REGEX_MATCH, regex = "(unclosed"), false))
        assertFalse(auto.isActive(StreamAutoPlaySettings(mode = StreamAutoPlayMode.MANUAL), false))
        // A show's remembered release plays even in Manual.
        assertTrue(auto.isActive(StreamAutoPlaySettings(mode = StreamAutoPlayMode.MANUAL), true))
        assertTrue(auto.isActive(StreamAutoPlaySettings(), false))
    }

    @Test
    fun `the remembered binge group plays as soon as it shows up`() {
        val manual = StreamAutoPlaySettings(mode = StreamAutoPlayMode.MANUAL, timeoutSeconds = 30)
        assertEquals(DirectAutoPlay.Decision.Play(sd, true), decide(listOf(sd, uhd), manual, remembered = sd))
        // Without it, Manual shows the list once the addons have answered.
        assertEquals(DirectAutoPlay.Decision.Wait, decide(listOf(sd), manual, elapsedMs = 1_000))
        assertEquals(DirectAutoPlay.Decision.ShowList, decide(listOf(sd), manual, all = true))
    }

    @Test
    fun `limited to some addons it picks once those have answered`() {
        val limited = StreamAutoPlaySettings(selectedAddons = setOf("A"), timeoutSeconds = 30, startEarly = false)
        assertEquals(DirectAutoPlay.Decision.Play(sd, false), decide(listOf(sd), limited, answered = setOf("A"), needed = setOf("A")))
        assertEquals(DirectAutoPlay.Decision.Wait, decide(listOf(uhd), limited, answered = setOf("B"), needed = setOf("A")))
    }

    @Test
    fun `instant and bounded waits show the list when nothing fits, unlimited keeps waiting`() {
        val unplayable = stream("Movie 1080p", "A", url = null)
        val instant = StreamAutoPlaySettings(timeoutSeconds = 0)
        assertEquals(DirectAutoPlay.Decision.ShowList, decide(listOf(unplayable), instant))
        val unlimited = StreamAutoPlaySettings(timeoutSeconds = StreamAutoPlaySettings.UNLIMITED)
        assertEquals(DirectAutoPlay.Decision.Wait, decide(listOf(unplayable), unlimited, elapsedMs = 30_000))
        assertEquals(DirectAutoPlay.Decision.ShowList, decide(listOf(unplayable), unlimited, elapsedMs = DirectAutoPlay.HARD_TIMEOUT_MS))
        // No answer yet: the wait goes on whatever the timeout.
        assertEquals(DirectAutoPlay.Decision.Wait, decide(emptyList(), instant, answered = emptySet()))
    }

    @Test
    fun `the stored wait is read as the Android TV reads it`() {
        assertEquals(3, StreamAutoPlaySettings.timeoutFromStored(null))
        assertEquals(StreamAutoPlaySettings.UNLIMITED, StreamAutoPlaySettings.timeoutFromStored(11))
        assertEquals(15, StreamAutoPlaySettings.timeoutFromStored(14))
        assertEquals(30, StreamAutoPlaySettings.timeoutFromStored(400))
    }

    private fun settings(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `the synced auto-play settings read and write as the Android TV stores them`() {
        assertEquals(StreamAutoPlaySettings(), SyncedStreamAutoPlay.from(JsonObject(emptyMap())))
        val before = settings(
            """{"features":{"player_settings":{
              "stream_auto_play_mode":{"type":"string","value":"REGEX_MATCH"},
              "stream_auto_play_regex":{"type":"string","value":"2160p"},
              "stream_auto_play_selected_addons":{"type":"string_set","value":["Torrentio"]},
              "stream_auto_play_timeout_seconds":{"type":"int","value":11},
              "stream_auto_play_start_early":{"type":"boolean","value":false},
              "skip_intro_enabled":{"type":"boolean","value":false}
            }}}"""
        )
        val read = SyncedStreamAutoPlay.from(before)
        assertEquals(
            StreamAutoPlaySettings(StreamAutoPlayMode.REGEX_MATCH, "2160p", setOf("Torrentio"), StreamAutoPlaySettings.UNLIMITED, false),
            read
        )
        val wanted = read.copy(mode = StreamAutoPlayMode.FIRST_STREAM, selectedAddons = emptySet(), timeoutSeconds = 5)
        val after = SyncedStreamAutoPlay.with(before, wanted)
        assertEquals(wanted, SyncedStreamAutoPlay.from(after))
        // Other keys stay; nothing changed writes nothing.
        assertEquals(SyncedPlayerExtras.from(before).skipButton, SyncedPlayerExtras.from(after).skipButton)
        assertEquals(before, SyncedStreamAutoPlay.with(before, read))
        // An unknown mode reads as Best match, as on the Android TV.
        assertEquals(
            StreamAutoPlayMode.BEST_MATCH,
            SyncedStreamAutoPlay.from(settings("""{"features":{"player_settings":{"stream_auto_play_mode":{"type":"string","value":"WHAT"}}}}""")).mode
        )
    }
}
