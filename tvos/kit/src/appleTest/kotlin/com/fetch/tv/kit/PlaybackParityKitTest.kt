package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import com.fetch.tv.core.streams.ranking.PreferNextTime
import com.fetch.tv.core.streams.ranking.PreferenceSuggestion
import com.fetch.tv.core.streams.ranking.StreamLanguage
import com.fetch.tv.core.streams.ranking.StreamResolution
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Play's own pick, the player's controls and audio, and the stall watchdog on the Apple TV. */
class PlaybackParityKitTest {

    private fun kit(scope: TestScope) = FetchKit(
        AddonClient(AddonTransport { AddonHttpResponse(503, "{}") }),
        scope, MemoryFiles(), MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
    )

    @Test
    fun `unpaired - Play picks the best match after three seconds - and a change is kept on this Apple TV`() {
        val scope = TestScope()
        val kit = kit(scope)
        val settings = kit.autoPlaySettings()
        assertEquals(AutoPlaySettingsSummary.BEST, settings.mode)
        assertEquals(3, settings.timeoutSeconds)
        assertEquals(emptyList(), settings.selectedAddons)
        assertEquals(3_000L, kit.autoPlayWaitMs)
        assertTrue(kit.autoPlayActive("tt1", "tt1"))
        var saved: Boolean? = null
        kit.saveAutoPlaySettings(settings.copy(mode = AutoPlaySettingsSummary.MANUAL)) { result, _ -> saved = result }
        scope.testScheduler.advanceUntilIdle()
        // Not signed in, the Apple TV keeps its own settings (DeviceSettings), as the Android TV does.
        assertEquals(true, saved)
        assertEquals(AutoPlaySettingsSummary.MANUAL, kit.autoPlaySettings().mode)
        assertFalse(kit.autoPlayActive("tt1", "tt1"))
    }

    @Test
    fun `every preset runs - and a lookbehind does not`() {
        val kit = kit(TestScope())
        assertTrue(kit.autoPlayRegexPresets().all { kit.isUsableAutoPlayRegex(it.pattern) })
        assertFalse(kit.isUsableAutoPlayRegex("(?<=x)1080p"))
        assertTrue(kit.isUsableAutoPlayRegex("4K|2160p|Remux"))
    }

    @Test
    fun `with nothing answered yet Play waits - with every addon answered and nothing found the list shows`() {
        val kit = kit(TestScope())
        val waiting = kit.autoPlayDecision("movie", emptyList(), "tt1", "tt1", finished = false, elapsedMs = 0)
        assertTrue(waiting.waiting)
        assertNull(waiting.source)
        val done = kit.autoPlayDecision("movie", emptyList(), "tt1", "tt1", finished = true, elapsedMs = 100)
        assertFalse(done.waiting)
        assertNull(done.source)
    }

    @Test
    fun `the controls are the Android TV's defaults while unpaired`() {
        val controls = kit(TestScope()).playerControls()
        assertEquals(10, controls.seekBackSeconds)
        assertEquals(30, controls.seekForwardSeconds)
        assertEquals(4, controls.controlsAutoHideSeconds)
        assertEquals(1_500, controls.seekFeedbackLingerMs)
        assertEquals(PlayerControlsSummary.AUDIO_DEVICE, controls.preferredAudioLanguage)
        assertEquals(listOf("fr", "en"), controls.audioLanguages(listOf("fr", "en"), null))
    }

    @Test
    fun `the audio track is the first preferred language a track has`() {
        val kit = kit(TestScope())
        assertEquals(1, kit.audioTrackIndex(listOf("ja", "en"), listOf("eng", "jpn")))
        assertEquals(0, kit.audioTrackIndex(listOf("de", "en"), listOf("eng", "")))
        assertEquals(-1, kit.audioTrackIndex(listOf("de"), listOf("eng", "")))
    }

    @Test
    fun `night mode puts the compressor in and takes it out`() {
        val kit = kit(TestScope())
        val on = kit.audioDynamicsCommands(nightMode = true, boostDb = 0)
        assertEquals(2, on.size)
        assertTrue(on[1].last().contains("acompressor"))
        assertEquals(listOf(listOf("af", "remove", "@fetchdynamics")), kit.audioDynamicsCommands(nightMode = false, boostDb = 0))
    }

    @Test
    fun `the volume boost goes through the limiter - with or without night mode - and stops at ten dB`() {
        val kit = kit(TestScope())
        val boosted = kit.audioDynamicsCommands(nightMode = false, boostDb = 6)[1].last()
        assertTrue(boosted.contains("alimiter=level_in=1.99"))
        assertFalse(boosted.contains("acompressor"))
        assertTrue(kit.audioDynamicsCommands(nightMode = true, boostDb = 6)[1].last().contains("acompressor"))
        assertEquals(kit.audioDynamicsCommands(false, 10), kit.audioDynamicsCommands(false, 40))
        assertEquals(1f, NightModeDynamics.boostGain(0))
        assertEquals(NightModeDynamics.boostGain(10), NightModeDynamics.boostGain(40))
    }

    @Test
    fun `a source mpv gave up on is left after four seconds - an end well short of the length is no end`() {
        val watchdog = PlayerWatchdog()
        val answers = (1..8).map { watchdog.startup(idleActive = true, cacheSec = -1.0, cacheIdle = false, fileLoaded = false) }
        assertEquals(List(7) { null } + "idle", answers)
        assertTrue(watchdog.isEarlyEnd(positionMs = 10_000, durationMs = 100_000))
        assertFalse(watchdog.isEarlyEnd(positionMs = 95_000, durationMs = 100_000))
    }

    @Test
    fun `a wait on the network that never moves is a stall - a pause of yours is not`() {
        val watchdog = PlayerWatchdog()
        repeat(100) {
            assertNull(watchdog.midPlayback(userPaused = true, pausedForCache = false, eofReached = false, cacheSec = 1.0, positionMs = 5_000, durationMs = 100_000))
        }
        // The first poll sees the cache grow from nothing; forty without growth after it are a stall.
        val answers = (1..41).map {
            watchdog.midPlayback(userPaused = false, pausedForCache = true, eofReached = false, cacheSec = 1.0, positionMs = 5_000, durationMs = 100_000)
        }
        assertEquals("stall", answers.last())
        assertTrue(answers.dropLast(1).all { it == null })
    }

    @Test
    fun `Prefer this next time names each suggestion as the Android TV does`() {
        assertEquals("group|FLUX", preferenceSummary(PreferenceSuggestion.ReleaseGroup("FLUX")).let { it.kind + "|" + it.value })
        assertEquals("resolution|1080p", preferenceSummary(PreferenceSuggestion.Resolution(StreamResolution.FHD_1080)).let { it.kind + "|" + it.value })
        assertEquals("size|8", preferenceSummary(PreferenceSuggestion.SizeUpTo(8.0)).let { it.kind + "|" + it.value })
        assertEquals("language", preferenceSummary(PreferenceSuggestion.Language(StreamLanguage.SPANISH)).kind)
    }

    @Test
    fun `unpaired - nothing to prefer and nothing saved`() {
        val scope = TestScope()
        val kit = kit(scope)
        PreferNextTime.clear()
        assertTrue(kit.takePreferenceSuggestions().isEmpty())
        var saved: Boolean? = null
        kit.applyPreferenceSuggestion(0) { result, _ -> saved = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(false, saved)
    }
}
