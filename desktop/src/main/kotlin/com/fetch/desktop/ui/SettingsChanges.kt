package com.fetch.desktop.ui

import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.skip.SegmentType

/**
 * The part of the settings each searchable desktop row edits, by its catalogue key, for Settings
 * search's "Changed only" (#899, as on TV). A row counts as changed when that part differs between
 * the profile's settings and a fresh [DesktopSettings]. Rows whose value lives outside
 * [DesktopSettings] (accounts, addons, lists, per-device state) are left out, so they never show
 * as changed; SettingsSearchIndexTest checks every key here is a desktop row.
 */
internal val desktopSettingsChanges: Map<String, (DesktopSettings) -> Any?> = mapOf(
    // Playback basics and Player
    "essential_stream_selection" to { it.autoPlayMode },
    "essential_autoplay_next_episode" to { it.player.autoplayNextEpisode },
    "essential_subtitle_language" to { it.player.subtitleLanguage },
    "essential_audio_language" to { it.player.audioLanguage },
    "default_player" to { it.player.builtInPlayer to it.player.askPlayer },
    "subtitle_size" to { it.player.subtitleScale },
    "playback_default_player" to { it.player.builtInPlayer to it.player.askPlayer },
    "playback_pause_overlay" to { it.player.pauseOverlay },
    "playback_parental_guide" to { it.autoPlay.parentalGuide },
    "start_in_fullscreen" to { it.player.fullscreen },
    "cache_size" to { it.player.cacheMb },
    "extra_mpv_options" to { it.player.extraMpvArgs },
    // Streams
    "autoplay_stream_selection" to { it.autoPlayMode },
    "autoplay_regex_title" to { it.autoPlayRegex },
    "autoplay_timeout_title" to { it.addonTimeoutSeconds },
    "autoplay_start_early_title" to { it.autoPlay.startEarly },
    "best_match_preview_title" to { it.autoPlay.bestMatchPreview },
    "limit_autoplay_to_chosen_addons" to { it.autoPlay.allowedAddons.isNotEmpty() },
    "autoplay_allowed_addons" to { it.autoPlay.allowedAddons },
    "autoplay_next_source_on_failure_title" to { it.autoPlay.nextSourceOnFailure },
    "autoplay_reuse_last_link" to { it.autoPlay.reuseLastLink },
    "autoplay_last_link_cache" to { it.autoPlay.reuseLastLinkCacheHours },
    "ranking_preferred_quality" to { it.rankingRules.preferredResolution },
    "ranking_max_quality" to { it.rankingRules.maxResolution },
    "ranking_preferred_codec" to { it.rankingRules.preferredCodecs },
    "ranking_preferred_size" to { it.rankingRules.preferredMaxSizeGb },
    "ranking_max_size" to { it.rankingRules.maxSizeGb },
    "ranking_min_size" to { it.rankingRules.minSizeGb },
    "ranking_preferred_languages" to { it.rankingRules.preferredLanguages },
    "ranking_excluded_languages" to { it.rankingRules.excludedLanguages },
    "ranking_excluded_sources" to { it.rankingRules.excludedSources },
    "ranking_excluded_audio" to { it.rankingRules.excludedAudio },
    "ranking_hide_cam" to { it.rankingRules.excludeCamAndTelesync },
    "ranking_skip_dv5" to { 5 in it.rankingRules.excludedDolbyVisionProfiles },
    "ranking_preferred_addons" to { it.rankingRules.preferredAddons },
    "ranking_preferred_groups" to { it.rankingRules.preferredReleaseGroups },
    "ranking_excluded_groups" to { it.rankingRules.excludedReleaseGroups },
    "ranking_prefer_library" to { it.rankingRules.preferOwnLibrary },
    "ranking_prefer_cached" to { it.rankingRules.preferCachedDebrid },
    "ranking_max_results" to { it.rankingRules.maxResults },
    "ranking_max_per_resolution" to { it.rankingRules.maxPerResolution },
    // Up Next
    "autoplay_next_episode" to { it.player.autoplayNextEpisode },
    "still_watching_setting_title" to { it.player.stillWatching },
    "still_watching_threshold_title" to { it.player.stillWatchingEpisodes },
    "autoplay_threshold_mode" to { it.autoPlay.nextEpisodeThresholdMode },
    "autoplay_threshold_pct_title" to { it.autoPlay.nextEpisodeThresholdPercent },
    "autoplay_threshold_min_title" to { it.autoPlay.nextEpisodeThresholdMinutesBeforeEnd },
    "preload_next_episode_sources" to { it.autoPlay.preloadNextEpisode },
    "autoplay_prefer_binge_group" to { it.autoPlay.preferBingeGroup },
    "autoplay_reuse_binge_group" to { it.autoPlay.reuseBingeGroup },
    "autoplay_next_episode_fallback" to { it.autoPlay.nextEpisodeFallback },
    "autoplay_post_play_recommendations" to { it.autoPlay.postPlayRecommendations },
    "autoplay_post_play_movie_threshold" to { it.autoPlay.postPlayMovieThresholdPercent },
    // Audio
    "audio_preferred_lang" to { it.player.audioLanguage },
    "audio_secondary_lang" to { it.player.secondaryAudioLanguage },
    "audio_passthrough" to { it.player.audioPassthrough },
    "audio_number_of_channels" to { it.player.audioChannels },
    "normalize_downmix" to { it.player.normalizeDownmix },
    "volume_boost" to { it.player.volumeBoostDb },
    // Subtitles
    "sub_show_subtitles" to { it.player.subtitleMode },
    "sub_preferred_lang" to { it.player.subtitleLanguage },
    "sub_secondary_lang" to { it.player.secondarySubtitleLanguage },
    "forward_subtitles_to_external_player" to { it.player.forwardAddonSubtitles },
    "sub_use_forced_subtitles" to { it.player.useForcedSubtitles },
    "sub_strip_sdh" to { it.player.stripSdh },
    "sub_size" to { it.player.subtitleScale },
    "sub_bold" to { it.player.subtitleBold },
    "sub_text_color" to { it.player.subtitleColor },
    "sub_bg_color" to { it.player.subtitleBackground },
    "sub_outline" to { it.player.subtitleOutline },
    "sub_outline_color" to { it.player.subtitleOutlineColor },
    "outline_width" to { it.player.subtitleOutlineSize },
    "sub_vertical_offset" to { it.player.subtitlePosition },
    "sub_libass" to { it.player.assOverride },
    // Video
    "draw_with_the_graphics_card" to { it.player.builtInGpu },
    "video_mpv_hwdec_title" to { it.player.hwdec },
    "picture" to { it.player.videoFit },
    "playback_afr_mode" to { it.player.matchFrameRate },
    // Skip segments
    "playback_skip_intro" to { it.player.skipButton },
    "auto_skip_intro" to { SegmentType.INTRO in it.player.autoSkip },
    "auto_skip_recap" to { SegmentType.RECAP in it.player.autoSkip },
    "auto_skip_outro" to { SegmentType.OUTRO in it.player.autoSkip },
    "auto_skip_movie_credits" to { SegmentType.MOVIE_CREDITS in it.player.autoSkip },
    "advanced_introdb_server" to { it.player.introDbUrl },
    "advanced_introdb_api_key" to { it.player.introDbApiKey },
    // Media servers
    "media_server_quality" to { it.player.serverMaxBitrateKbps },
    // Layout
    "layout_cw_enabled" to { it.showContinueWatching },
    "layout_show_unaired_next_up" to { it.showUnairedNextUp },
    "layout_next_up_furthest_episode" to { it.nextUpFromFurthest },
    "layout_cw_sort_mode" to { it.continueWatchingSort },
    "layout_catalog_type" to { it.showCatalogType },
    "layout_addon_name" to { it.showAddonName },
    "layout_poster_labels" to { it.showPosterLabels },
    "layout_hide_unreleased" to { it.hideUnreleased },
    "discover_location" to { it.discoverInSidebar },
    // Appearance
    "appearance_color_theme" to { it.theme },
    "appearance_reduce_motion" to { it.appearance.reduceMotion },
    "appearance_text_size" to { it.appearance.textSize },
    // About
    "about_check_updates" to { it.checkForUpdates },
    "include_beta_releases" to { it.betaUpdates }
)

private val defaultSettings by lazy { DesktopSettings() }

/** Whether [entry]'s row differs from the default in [settings]. */
internal fun isChangedFromDefault(entry: SettingsSearchEntry, settings: DesktopSettings): Boolean {
    val value = desktopSettingsChanges[entry.key] ?: return false
    return value(settings) != value(defaultSettings)
}
