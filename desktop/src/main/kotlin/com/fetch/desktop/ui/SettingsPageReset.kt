package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import com.fetch.desktop.AppState
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.i18n.tr

/**
 * "Reset this page" (#900): each page with tuned values puts back exactly the settings it shows,
 * at the defaults of the settings classes, and leaves every other page alone. Keys, client IDs,
 * accounts and the custom theme's saved colours are kept: they're entered, not tuned. Pure, for
 * tests.
 */
internal object SettingsPageReset {
    /** The pages "Reset this page" is on. */
    val pages: Set<SettingsPage> = setOf(
        SettingsPage.PLAYBACK_BASICS, SettingsPage.PLAYER, SettingsPage.STREAM_SELECTION, SettingsPage.UP_NEXT,
        SettingsPage.AUDIO, SettingsPage.SUBTITLES, SettingsPage.VIDEO, SettingsPage.SKIP_SEGMENTS,
        SettingsPage.MEDIA_SERVERS, SettingsPage.TMDB, SettingsPage.MDBLIST, SettingsPage.LAYOUT,
        SettingsPage.APPEARANCE, SettingsPage.TRACKING, SettingsPage.YOUTUBE
    )

    /** The rows a reset keeps: keys and client IDs are entered, not tuned. */
    val keptKeys: Set<String> = setOf("advanced_introdb_api_key", "client_id", "your_tmdb_key", "mdblist_api_key_title")

    /** [s] with [page]'s settings back at their defaults; in [essential] mode, only the rows Essential shows. */
    fun reset(page: SettingsPage, s: DesktopSettings, essential: Boolean = false, d: DesktopSettings = DesktopSettings()): DesktopSettings {
        val p = s.player
        val dp = d.player
        val e = p.extras
        val de = dp.extras
        val ap = s.autoPlay
        val dap = d.autoPlay
        return when (page) {
            SettingsPage.PLAYBACK_BASICS -> s.copy(
                autoPlayMode = d.autoPlayMode,
                player = p.copy(
                    builtInPlayer = dp.builtInPlayer, askPlayer = dp.askPlayer, autoplayNextEpisode = dp.autoplayNextEpisode,
                    subtitleLanguage = dp.subtitleLanguage, useForcedSubtitles = dp.useForcedSubtitles,
                    subtitleScale = dp.subtitleScale, audioLanguage = dp.audioLanguage
                )
            )
            SettingsPage.PLAYER -> s.copy(
                player = p.copy(
                    builtInPlayer = dp.builtInPlayer, askPlayer = dp.askPlayer, fullscreen = dp.fullscreen,
                    pauseOverlay = dp.pauseOverlay, cacheMb = dp.cacheMb, extraMpvArgs = dp.extraMpvArgs,
                    extras = e.copy(statsHudButton = de.statsHudButton)
                ),
                autoPlay = ap.copy(parentalGuide = dap.parentalGuide)
            )
            SettingsPage.STREAM_SELECTION -> s.copy(
                rankingRules = d.rankingRules,
                autoPlayMode = d.autoPlayMode,
                autoPlayRegex = d.autoPlayRegex,
                addonTimeoutSeconds = d.addonTimeoutSeconds,
                autoPlay = ap.copy(
                    startEarly = dap.startEarly, allowedAddons = dap.allowedAddons, reuseLastLink = dap.reuseLastLink,
                    reuseLastLinkCacheHours = dap.reuseLastLinkCacheHours, bestMatchPreview = dap.bestMatchPreview,
                    nextSourceOnFailure = dap.nextSourceOnFailure
                )
            )
            SettingsPage.UP_NEXT -> s.copy(
                player = p.copy(
                    autoplayNextEpisode = dp.autoplayNextEpisode, stillWatching = dp.stillWatching,
                    stillWatchingEpisodes = dp.stillWatchingEpisodes
                ),
                autoPlay = ap.copy(
                    nextEpisodeThresholdMode = dap.nextEpisodeThresholdMode,
                    nextEpisodeThresholdPercent = dap.nextEpisodeThresholdPercent,
                    nextEpisodeThresholdMinutesBeforeEnd = dap.nextEpisodeThresholdMinutesBeforeEnd,
                    preloadNextEpisode = dap.preloadNextEpisode, preferBingeGroup = dap.preferBingeGroup,
                    reuseBingeGroup = dap.reuseBingeGroup, nextEpisodeFallback = dap.nextEpisodeFallback,
                    postPlayRecommendations = dap.postPlayRecommendations,
                    postPlayMovieThresholdPercent = dap.postPlayMovieThresholdPercent
                )
            )
            SettingsPage.AUDIO -> s.copy(
                player = p.copy(
                    audioLanguage = dp.audioLanguage, secondaryAudioLanguage = dp.secondaryAudioLanguage,
                    audioPassthrough = dp.audioPassthrough, audioChannels = dp.audioChannels,
                    normalizeDownmix = dp.normalizeDownmix, volumeBoostDb = dp.volumeBoostDb,
                    extras = e.copy(
                        skipSilence = de.skipSilence, rememberAudioDelayPerDevice = de.rememberAudioDelayPerDevice,
                        centerMixLevelDb = de.centerMixLevelDb
                    )
                )
            )
            SettingsPage.SUBTITLES -> s.copy(
                player = p.copy(
                    subtitleLanguage = dp.subtitleLanguage, secondarySubtitleLanguage = dp.secondarySubtitleLanguage,
                    subtitleMode = dp.subtitleMode, forwardAddonSubtitles = dp.forwardAddonSubtitles,
                    useForcedSubtitles = dp.useForcedSubtitles, stripSdh = dp.stripSdh, subtitleScale = dp.subtitleScale,
                    subtitleBold = dp.subtitleBold, subtitleColor = dp.subtitleColor, subtitleBackground = dp.subtitleBackground,
                    subtitleOutline = dp.subtitleOutline, subtitleOutlineColor = dp.subtitleOutlineColor,
                    subtitleOutlineSize = dp.subtitleOutlineSize, subtitlePosition = dp.subtitlePosition,
                    assOverride = dp.assOverride,
                    extras = e.copy(
                        subtitleOnlyPreferredLanguages = de.subtitleOnlyPreferredLanguages,
                        subtitleOrganization = de.subtitleOrganization, subtitleHdrStyle = de.subtitleHdrStyle,
                        subtitleHdrColor = de.subtitleHdrColor, subtitleHdrBrightness = de.subtitleHdrBrightness,
                        autoSync = de.autoSync, autoSyncToleranceMs = de.autoSyncToleranceMs, autoSyncThorough = de.autoSyncThorough
                    )
                )
            )
            SettingsPage.VIDEO -> s.copy(
                player = p.copy(builtInGpu = dp.builtInGpu, hwdec = dp.hwdec, videoFit = dp.videoFit, matchFrameRate = dp.matchFrameRate)
            )
            // The IntroDB key and the Anime Skip client ID stay.
            SettingsPage.SKIP_SEGMENTS -> s.copy(
                player = p.copy(
                    autoSkip = dp.autoSkip, skipButton = dp.skipButton, introDbUrl = dp.introDbUrl,
                    extras = e.copy(animeSkipEnabled = de.animeSkipEnabled)
                )
            )
            SettingsPage.MEDIA_SERVERS -> s.copy(player = p.copy(serverMaxBitrateKbps = dp.serverMaxBitrateKbps))
            // The TMDB key stays.
            SettingsPage.TMDB -> s.copy(tmdb = if (essential) s.tmdb.copy(enabled = d.tmdb.enabled) else d.tmdb)
            // The API key stays; the account and its lists are kept too.
            SettingsPage.MDBLIST -> s.copy(
                mdblist = if (essential) s.mdblist.copy(enabled = d.mdblist.enabled) else d.mdblist.copy(apiKey = s.mdblist.apiKey)
            )
            SettingsPage.LAYOUT -> if (essential) {
                s.copy(
                    showContinueWatching = d.showContinueWatching, continueWatchingSort = d.continueWatchingSort,
                    hideUnreleased = d.hideUnreleased, discoverInSidebar = d.discoverInSidebar
                )
            } else {
                s.copy(
                    showCatalogType = d.showCatalogType, showAddonName = d.showAddonName, hideUnreleased = d.hideUnreleased,
                    showContinueWatching = d.showContinueWatching, showUnairedNextUp = d.showUnairedNextUp,
                    nextUpFromFurthest = d.nextUpFromFurthest, continueWatchingSort = d.continueWatchingSort,
                    showPosterLabels = d.showPosterLabels, discoverInSidebar = d.discoverInSidebar,
                    // Home catalogs' order, renames and Follow addons order are that page's.
                    layout = d.layout.copy(
                        followAddonsOrder = s.layout.followAddonsOrder,
                        homeOrder = s.layout.homeOrder,
                        customCatalogTitles = s.layout.customCatalogTitles
                    ),
                    player = p.copy(extras = e.copy(trailer4k = de.trailer4k))
                )
            }
            // The custom theme's saved colours stay, for picking it again.
            SettingsPage.APPEARANCE -> s.copy(
                theme = d.theme,
                appearance = if (essential) s.appearance.copy(highContrast = d.appearance.highContrast, reduceMotion = d.appearance.reduceMotion, textSize = d.appearance.textSize)
                else d.appearance.copy(customThemeColors = s.appearance.customThemeColors),
                ambient = d.ambient
            )
            SettingsPage.TRACKING -> s.copy(tracking = d.tracking)
            SettingsPage.YOUTUBE -> s.copy(youtube = d.youtube)
            else -> s
        }
    }
}

/**
 * The "Reset this page" button at the foot of a page with tuned values (#900). It asks first,
 * then puts back what the page shows ([SettingsPageReset]).
 */
@Composable
internal fun ResetPageButton(state: AppState, page: SettingsPage) {
    if (page !in SettingsPageReset.pages) return
    val essential = state.settings.experience.isEssential
    val current = state.settings
    val changed = SettingsPageReset.reset(page, current, essential) != current
    val confirm = rememberConfirm()
    Row {
        SecondaryButton("Reset this page", enabled = changed, onClick = {
            confirm.ask(
                tr("Reset %1\$s?", tr(page.label)),
                tr("The settings on this page go back to their defaults. Keys and accounts are kept. You can’t undo this."),
                "Reset"
            ) { state.updateSettings { SettingsPageReset.reset(page, it, essential) } }
        })
    }
}
