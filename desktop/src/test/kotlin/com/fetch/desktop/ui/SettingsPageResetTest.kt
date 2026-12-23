package com.fetch.desktop.ui

import com.fetch.desktop.SettingsPage
import com.fetch.tv.domain.model.AppTheme
import com.fetch.desktop.data.AssOverride
import com.fetch.desktop.data.AudioChannels
import com.fetch.desktop.data.AutoPlayMode
import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.data.HwDec
import com.fetch.desktop.data.NextEpisodeThresholdMode
import com.fetch.desktop.data.SubtitleMode
import com.fetch.desktop.data.SubtitleOrganization
import com.fetch.desktop.data.VideoFit
import com.fetch.desktop.skip.SegmentType
import com.fetch.tv.core.streams.ranking.AudioFormat
import com.fetch.tv.core.streams.ranking.ReleaseSource
import com.fetch.tv.core.streams.ranking.StreamLanguage
import com.fetch.tv.core.streams.ranking.StreamResolution
import com.fetch.tv.core.streams.ranking.VideoCodec
import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.settings.SettingsCatalog
import com.fetch.tv.domain.settings.SettingsPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Reset this page" (#900): exactly what a page shows goes back to its default, and nothing else. */
class SettingsPageResetTest {
    private val defaults = DesktopSettings()

    /** Every setting Settings search knows as changeable, changed from its default. */
    private val tuned: DesktopSettings = defaults.let { d ->
        val p = d.player
        d.copy(
            autoPlayMode = AutoPlayMode.REGEX_MATCH,
            autoPlayRegex = "2160p",
            addonTimeoutSeconds = 30,
            showContinueWatching = false,
            showUnairedNextUp = false,
            nextUpFromFurthest = false,
            continueWatchingSort = ContinueWatchingSortMode.SPLIT_UPCOMING,
            showCatalogType = false,
            showAddonName = false,
            showPosterLabels = false,
            hideUnreleased = true,
            discoverInSidebar = true,
            theme = AppTheme.entries.first { it.name != d.theme && it != AppTheme.CUSTOM }.name,
            checkForUpdates = false,
            betaUpdates = true,
            tmdbApiKey = "my-tmdb-key",
            rankingRules = d.rankingRules.copy(
                preferredResolution = StreamResolution.FHD_1080,
                maxResolution = StreamResolution.FHD_1080,
                preferredCodecs = listOf(VideoCodec.AV1),
                preferredMaxSizeGb = 10.0,
                maxSizeGb = 40.0,
                minSizeGb = 1.0,
                preferredLanguages = listOf(StreamLanguage.entries.last()),
                excludedLanguages = setOf(StreamLanguage.entries.last()),
                excludedSources = setOf(ReleaseSource.entries.first { it != ReleaseSource.UNKNOWN }),
                excludedAudio = setOf(AudioFormat.entries.first()),
                excludeCamAndTelesync = !d.rankingRules.excludeCamAndTelesync,
                excludedDolbyVisionProfiles = setOf(5),
                preferredAddons = listOf("Torrentio"),
                preferredReleaseGroups = listOf("FLUX"),
                excludedReleaseGroups = listOf("YIFY"),
                preferOwnLibrary = !d.rankingRules.preferOwnLibrary,
                preferCachedDebrid = !d.rankingRules.preferCachedDebrid,
                maxResults = d.rankingRules.maxResults + 7,
                maxPerResolution = d.rankingRules.maxPerResolution + 3
            ),
            autoPlay = d.autoPlay.copy(
                parentalGuide = !d.autoPlay.parentalGuide,
                startEarly = !d.autoPlay.startEarly,
                bestMatchPreview = !d.autoPlay.bestMatchPreview,
                allowedAddons = setOf("Torrentio"),
                nextSourceOnFailure = !d.autoPlay.nextSourceOnFailure,
                reuseLastLink = !d.autoPlay.reuseLastLink,
                reuseLastLinkCacheHours = 6,
                nextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                nextEpisodeThresholdPercent = 97.5f,
                nextEpisodeThresholdMinutesBeforeEnd = 3f,
                preloadNextEpisode = !d.autoPlay.preloadNextEpisode,
                preferBingeGroup = !d.autoPlay.preferBingeGroup,
                reuseBingeGroup = !d.autoPlay.reuseBingeGroup,
                nextEpisodeFallback = !d.autoPlay.nextEpisodeFallback,
                postPlayRecommendations = !d.autoPlay.postPlayRecommendations,
                postPlayMovieThresholdPercent = d.autoPlay.postPlayMovieThresholdPercent + 2
            ),
            player = p.copy(
                builtInPlayer = true, askPlayer = true, autoplayNextEpisode = false, fullscreen = false, pauseOverlay = false,
                cacheMb = 600, extraMpvArgs = "--no-sub-ass", subtitleLanguage = "de", useForcedSubtitles = false,
                subtitleScale = 1.5, audioLanguage = "fr", stillWatching = false, stillWatchingEpisodes = 5,
                secondaryAudioLanguage = "es", audioPassthrough = true, audioChannels = AudioChannels.STEREO,
                normalizeDownmix = true, volumeBoostDb = 6, subtitleMode = SubtitleMode.OFF, secondarySubtitleLanguage = "it",
                forwardAddonSubtitles = false, stripSdh = false, subtitleBold = true, subtitleColor = "#FFFF00",
                subtitleBackground = true, subtitleOutline = false, subtitleOutlineColor = "#FFFFFF", subtitleOutlineSize = 5.0,
                subtitlePosition = 90, assOverride = AssOverride.FORCE, builtInGpu = false, hwdec = HwDec.OFF,
                videoFit = VideoFit.CROP, matchFrameRate = true, skipButton = false, autoSkip = setOf(SegmentType.INTRO, SegmentType.RECAP, SegmentType.OUTRO, SegmentType.MOVIE_CREDITS),
                introDbUrl = "https://introdb.example", introDbApiKey = "idb_secret", serverMaxBitrateKbps = 4_000,
                extras = p.extras.copy(
                    statsHudButton = true, skipSilence = true, centerMixLevelDb = 6, subtitleOrganization = SubtitleOrganization.NONE,
                    autoSync = true, animeSkipEnabled = true, animeSkipClientId = "anime-id", trailer4k = !p.extras.trailer4k
                )
            ),
            tmdb = d.tmdb.copy(enabled = true, useArtwork = false),
            mdblist = d.mdblist.copy(enabled = true, apiKey = "mdb-key", showOnHero = true),
            appearance = d.appearance.copy(highContrast = true, reduceMotion = true, textSize = 150, amoledMode = true, customThemeColors = "custom-colors"),
            layout = d.layout.copy(heroEnabled = false, homeOrder = listOf("row"), followAddonsOrder = true, trailerDelaySeconds = 3),
            youtube = d.youtube.copy(showShorts = false),
            tracking = d.tracking.copy(showComments = false)
        )
    }

    private val rows = SettingsCatalog.rows(SettingsPlatform.DESKTOP)

    /** The keys [page] shows that "Changed only" can compare. */
    private fun keysOn(page: SettingsPage) = rows.filter { it.page == page.id && it.key in desktopSettingsChanges && it.key !in SettingsPageReset.keptKeys }.map { it.key }

    @Test
    fun `every page's own settings go back to their defaults`() {
        for (page in SettingsPageReset.pages) {
            val reset = SettingsPageReset.reset(page, tuned)
            for (key in keysOn(page)) {
                val value = desktopSettingsChanges.getValue(key)
                assertNotEquals("the fixture doesn't change $key", value(defaults), value(tuned))
                assertEquals("$page leaves $key changed", value(defaults), value(reset))
            }
        }
    }

    @Test
    fun `other pages' settings stay as they are`() {
        for (page in SettingsPageReset.pages) {
            val reset = SettingsPageReset.reset(page, tuned)
            val own = keysOn(page).map { desktopSettingsChanges.getValue(it) }
            desktopSettingsChanges.filterKeys { it !in keysOn(page) }.forEach { (key, value) ->
                if (value(reset) == value(tuned)) return@forEach
                // Only a setting this page shows too (the subtitle language on Subtitles and Playback basics).
                assertTrue(
                    "$page changes $key, another page's setting",
                    own.any { it(tuned) == value(tuned) && it(reset) == value(reset) }
                )
            }
        }
    }

    @Test
    fun `keys, client IDs, saved colours and Home's order are kept`() {
        val all = SettingsPageReset.pages.fold(tuned) { s, page -> SettingsPageReset.reset(page, s) }
        assertEquals("my-tmdb-key", all.tmdbApiKey)
        assertEquals("mdb-key", all.mdblist.apiKey)
        assertEquals("idb_secret", all.player.introDbApiKey)
        assertEquals("anime-id", all.player.extras.animeSkipClientId)
        assertEquals("custom-colors", all.appearance.customThemeColors)
        assertEquals(listOf("row"), all.layout.homeOrder)
        assertTrue(all.layout.followAddonsOrder)
        // Everything else is back to the defaults.
        assertEquals(defaults.layout.copy(homeOrder = listOf("row"), followAddonsOrder = true), all.layout)
        assertEquals(defaults.rankingRules, all.rankingRules)
        assertEquals(defaults.autoPlay, all.autoPlay)
    }

    @Test
    fun `essential pages reset only what Essential shows`() {
        val layout = SettingsPageReset.reset(SettingsPage.LAYOUT, tuned, essential = true)
        assertEquals(defaults.showContinueWatching, layout.showContinueWatching)
        assertEquals(defaults.discoverInSidebar, layout.discoverInSidebar)
        // Not on Essential's Layout.
        assertEquals(tuned.showAddonName, layout.showAddonName)
        assertEquals(tuned.layout, layout.layout)
        val tmdb = SettingsPageReset.reset(SettingsPage.TMDB, tuned, essential = true)
        assertEquals(defaults.tmdb.enabled, tmdb.tmdb.enabled)
        assertEquals(tuned.tmdb.useArtwork, tmdb.tmdb.useArtwork)
    }

    @Test
    fun `pages without tuned values have no reset`() {
        val unchanged = SettingsPage.entries - SettingsPageReset.pages
        unchanged.forEach { assertEquals(tuned, SettingsPageReset.reset(it, tuned)) }
        assertTrue(SettingsPage.ADDONS !in SettingsPageReset.pages)
    }
}
