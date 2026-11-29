package com.fetch.tv.ui.screens.settings

import com.fetch.tv.R

/**
 * The titles in each playback section, the section's own heading first. A playback page lists the
 * sections it holds one after another, so its titles are theirs under the page's own title.
 */
private val playbackSectionSearchTitles: Map<PlaybackSection, List<Int>> = mapOf(
    PlaybackSection.PLAYER to listOf(
        R.string.playback_section_player_title,
        R.string.playback_default_player,
        R.string.playback_internal_player_engine,
        R.string.playback_auto_switch_internal_player_on_error,
        R.string.playback_external_forward_subtitles,
        R.string.playback_external_send_skip_segments
    ),
    PlaybackSection.STREAM_SELECTION to listOf(
        R.string.playback_section_stream_selection,
        R.string.autoplay_stream_selection,
        R.string.autoplay_start_early_title,
        R.string.best_match_preview_title,
        R.string.ready_check_title,
        R.string.autoplay_regex_title,
        R.string.autoplay_allowed_addons,
        R.string.autoplay_next_source_on_failure_title,
        R.string.autoplay_timeout_title,
        R.string.autoplay_preload_next_episode,
        R.string.autoplay_reuse_last_link,
        R.string.autoplay_last_link_cache,
        R.string.ranking_preferred_quality,
        R.string.ranking_preferred_codec,
        R.string.ranking_preferred_size,
        R.string.ranking_preferred_languages,
        R.string.ranking_preferred_groups,
        R.string.ranking_skip_dv5,
        R.string.ranking_prefer_cached,
        R.string.ranking_prefer_library,
        R.string.ranking_max_quality,
        R.string.ranking_max_size,
        R.string.ranking_min_size,
        R.string.ranking_excluded_languages,
        R.string.ranking_excluded_sources,
        R.string.ranking_excluded_audio,
        R.string.ranking_excluded_groups,
        R.string.ranking_max_results,
        R.string.ranking_max_per_resolution,
        R.string.ranking_hide_cam,
        R.string.ranking_drop_undecodable,
        R.string.ranking_prefer_hdr,
        R.string.ranking_preferred_audio,
        R.string.ranking_preferred_keywords,
        R.string.ranking_preferred_addons,
        R.string.ranking_skip_dolby_vision,
        R.string.ranking_skip_hdr,
        R.string.ranking_skip_3d,
        R.string.ranking_excluded_keywords,
        R.string.ranking_required_languages
    ),
    PlaybackSection.UP_NEXT to listOf(
        R.string.playback_section_up_next,
        R.string.autoplay_next_episode,
        R.string.autoplay_next_episode_fallback,
        R.string.autoplay_countdown_title,
        R.string.autoplay_threshold_mode,
        R.string.autoplay_threshold_pct_title,
        R.string.autoplay_threshold_min_title,
        R.string.still_watching_setting_title,
        R.string.still_watching_threshold_title,
        R.string.autoplay_prefer_binge_group,
        R.string.autoplay_reuse_binge_group,
        R.string.autoplay_post_play_recommendations,
        R.string.autoplay_post_play_movie_threshold
    ),
    PlaybackSection.SKIP_SEGMENTS to listOf(
        R.string.playback_section_skip,
        R.string.playback_skip_intro,
        R.string.auto_skip_intro,
        R.string.auto_skip_recap,
        R.string.auto_skip_outro,
        R.string.auto_skip_movie_credits,
        R.string.advanced_introdb_server,
        R.string.advanced_introdb_api_key
    ),
    PlaybackSection.PLAYER_INTERFACE to listOf(
        R.string.playback_section_interface,
        R.string.playback_loading_overlay,
        R.string.playback_show_loading_status,
        R.string.playback_pause_overlay,
        R.string.playback_osd_clock,
        R.string.playback_seek_back_step,
        R.string.playback_seek_forward_step,
        R.string.playback_controls_auto_hide,
        R.string.playback_seek_feedback_linger,
        R.string.playback_pause_overlay_delay,
        R.string.playback_parental_guide
    ),
    PlaybackSection.AUDIO to listOf(
        R.string.audio_section,
        R.string.audio_preferred_lang,
        R.string.audio_secondary_lang,
        R.string.audio_skip_silence,
        R.string.audio_remember_delay_per_device,
        R.string.audio_decoder_priority,
        R.string.audio_enable_downmix_title,
        R.string.audio_number_of_channels,
        R.string.audio_maintain_original_audio_on_downmix_title,
        R.string.audio_tunneled,
        R.string.audio_force_optical_passthrough
    ),
    PlaybackSection.SUBTITLES to listOf(
        R.string.playback_section_subtitles,
        R.string.sub_show_subtitles,
        R.string.sub_preferred_lang,
        R.string.sub_secondary_lang,
        R.string.sub_use_forced_subtitles,
        R.string.sub_show_only_preferred_languages,
        R.string.sub_strip_sdh,
        R.string.sub_size,
        R.string.sub_vertical_offset,
        R.string.sub_bold,
        R.string.sub_use_system_caption_style,
        R.string.sub_text_color,
        R.string.sub_bg_color,
        R.string.sub_outline,
        R.string.sub_outline_color,
        R.string.sub_hdr_style,
        R.string.sub_hdr_text_color,
        R.string.sub_hdr_brightness,
        R.string.sub_libass,
        R.string.sub_libass_mode
    ),
    PlaybackSection.VIDEO to listOf(
        R.string.video_section,
        R.string.playback_afr_mode,
        R.string.playback_resolution_matching,
        R.string.dv7_handling_title,
        R.string.audio_dv7_preserve_mapping_title,
        R.string.audio_dv5_to_dv81_title,
        R.string.audio_strip_hdr10plus_title,
        R.string.playback_true_black_letterbox,
        R.string.audio_mpv_hwdec_title,
        R.string.audio_mpv_hi10p_gnext_sw_title
    ),
    PlaybackSection.BUFFER_NETWORK to listOf(
        R.string.playback_section_buffer_network,
        R.string.playback_net_fetch_performance_mode,
        R.string.playback_buffer_custom,
        R.string.playback_net_custom,
        R.string.playback_buffer_min,
        R.string.playback_buffer_max,
        R.string.playback_buffer_initial,
        R.string.playback_buffer_after_rebuffer,
        R.string.playback_buffer_back,
        R.string.playback_buffer_managed,
        R.string.playback_buffer_target,
        R.string.playback_buffer_allow_large,
        R.string.playback_cache_vod,
        R.string.playback_cache_auto_size,
        R.string.playback_cache_vod_size,
        R.string.playback_net_parallel,
        R.string.playback_net_connection_count,
        R.string.playback_net_chunk_size
    )
)

private fun playbackPageSearchTitles(page: PlaybackPage): List<Int> =
    (listOf(page.title) + page.sections.flatMap { playbackSectionSearchTitles.getValue(it) }).distinct()

/**
 * This index without the titles only [hidden] playback sections show, for when the player engine
 * hides a section (Buffer & network with libmpv) while the page it is on stays.
 */
internal fun Map<SettingsCategory, List<Int>>.withoutPlaybackSections(
    hidden: Collection<PlaybackSection>
): Map<SettingsCategory, List<Int>> {
    if (hidden.isEmpty()) return this
    val shown = PlaybackSection.entries.filterNot { it in hidden }
        .flatMapTo(HashSet()) { playbackSectionSearchTitles.getValue(it) }
    val dropped = hidden.flatMap { playbackSectionSearchTitles.getValue(it) }.filterNot { it in shown }.toSet()
    return mapValues { (category, titles) ->
        if (category.playbackPage == null) titles else titles.filterNot { it in dropped }
    }
}

/**
 * The titles of the settings on each page, which settings search looks through. A title is also its
 * row's key: opening a result focuses the row on that page with the same title. Taken from the
 * `title = stringResource(...)` rows of each page's files, and for a playback page from the
 * composables of the sections it holds; SettingsSearchIndexTest fails when a page gains or loses a title without this list
 * following.
 */
internal val settingsSearchIndex: Map<SettingsCategory, List<Int>> = mapOf(
    SettingsCategory.PROFILES to listOf(
        R.string.profile_title,
        R.string.profile_manage_button,
        R.string.stats_title,
        R.string.profile_section_startup,
        R.string.profile_remember_last_profile,
        R.string.parental_lock_profiles_title
    ),
    SettingsCategory.PLAYBACK to listOf(
        R.string.essential_playback_header_title,
        R.string.essential_playback_basics,
        R.string.essential_stream_selection,
        R.string.essential_autoplay_next_episode,
        R.string.autoplay_post_play_recommendations,
        R.string.essential_subtitles_and_audio,
        R.string.essential_subtitle_language,
        R.string.sub_use_forced_subtitles,
        R.string.essential_audio_language,
        R.string.sub_show_subtitles,
        R.string.audio_decoder_priority,
        R.string.playback_afr_mode
    ),
    SettingsCategory.PLAYBACK_PLAYER to playbackPageSearchTitles(PlaybackPage.PLAYER_NETWORK),
    SettingsCategory.PLAYBACK_STREAMS to playbackPageSearchTitles(PlaybackPage.STREAMS_AUTO_PLAY),
    SettingsCategory.PLAYBACK_AUDIO_SUBTITLES to playbackPageSearchTitles(PlaybackPage.AUDIO_SUBTITLES),
    SettingsCategory.PLAYBACK_VIDEO to playbackPageSearchTitles(PlaybackPage.VIDEO_DISPLAY),
    SettingsCategory.ANIME_SKIP to listOf(
        R.string.animeskip_title,
        R.string.animeskip_enable_title,
        R.string.animeskip_client_id_title,
        R.string.animeskip_dialog_title
    ),
    SettingsCategory.ADDONS to listOf(
        R.string.addon_title,
        R.string.settings_addons_manage
    ),
    SettingsCategory.CUSTOMISE_HOME to listOf(
        R.string.customise_home_title,
        R.string.customise_home_rows,
        R.string.customise_home_add_catalog,
        R.string.customise_home_add_filter,
        R.string.customise_home_add_folder,
        R.string.customise_home_edit_filter_rows,
        R.string.customise_home_edit_folders
    ),
    SettingsCategory.CONTENT_DISCOVERY to listOf(
        R.string.settings_content_discovery,
        R.string.settings_media_servers,
        R.string.servers_enabled,
        R.string.servers_catalog_metadata,
        R.string.servers_import_watch_state,
        R.string.servers_refresh_libraries,
        R.string.servers_sign_in_again,
        R.string.servers_remove,
        R.string.servers_remove_confirm_title
    ),
    SettingsCategory.TMDB to listOf(
        R.string.tmdb_title,
        R.string.tmdb_enable_title,
        R.string.tmdb_modern_home_title,
        R.string.tmdb_enrich_continue_watching_title,
        R.string.tmdb_language_title,
        R.string.tmdb_artwork_title,
        R.string.tmdb_basic_info_title,
        R.string.tmdb_details_title,
        R.string.tmdb_credits_title,
        R.string.tmdb_productions_title,
        R.string.tmdb_networks_title,
        R.string.tmdb_episodes_title,
        R.string.tmdb_trailers_title,
        R.string.tmdb_more_like_this_title,
        R.string.tmdb_collections_title,
        R.string.tmdb_language_dialog_title
    ),
    SettingsCategory.MDBLIST to listOf(
        R.string.mdblist_title,
        R.string.mdblist_enable_title,
        R.string.mdblist_api_key_title,
        R.string.mdblist_show_on_hero_title,
        R.string.mdblist_dialog_title
    ),
    SettingsCategory.APPEARANCE to listOf(
        R.string.appearance_title,
        R.string.appearance_color_theme,
        R.string.appearance_high_contrast,
        R.string.appearance_reduce_motion,
        R.string.appearance_amoled_mode,
        R.string.appearance_amoled_surfaces_mode,
        R.string.appearance_launcher_artwork,
        R.string.appearance_app_icon_and_banner,
        R.string.appearance_font_and_language,
        R.string.appearance_font,
        R.string.appearance_language,
        R.string.appearance_font_dialog_title,
        R.string.appearance_language_dialog_title,
        R.string.ambient_mode_title,
        R.string.ambient_mode_timeout,
        R.string.ambient_mode_face,
        R.string.ambient_mode_catalogs,
        R.string.appearance_app_icon_picker_title,
        R.string.appearance_app_icon_confirmation_title,
        R.string.custom_theme_title,
        R.string.custom_theme_solid_title
    ),
    SettingsCategory.LAYOUT to listOf(
        R.string.layout_title,
        R.string.layout_cw_enabled,
        R.string.layout_cw_card_style,
        R.string.layout_use_episode_thumbnails_cw,
        R.string.layout_blur_cw_next_up,
        R.string.layout_next_up_furthest_episode,
        R.string.layout_show_unaired_next_up,
        R.string.layout_cw_sort_mode,
        R.string.layout_hidden_next_up,
        R.string.layout_expand_focused_card,
        R.string.layout_expand_delay,
        R.string.layout_autoplay_trailer,
        R.string.layout_trailer_muted,
        R.string.layout_trailer_target,
        R.string.layout_trailer_crop_to_fill,
        R.string.layout_card_width,
        R.string.layout_card_radius,
        R.string.layout_landscape_posters,
        R.string.layout_always_show_landscape_clearlogo,
        R.string.layout_custom_poster_qr,
        R.string.layout_custom_poster_clear,
        R.string.layout_episode_options_overlay,
        R.string.random_episode_title,
        R.string.layout_blur_unwatched,
        R.string.layout_episode_ratings,
        R.string.audio_autoplay_trailers,
        R.string.layout_trailer_play_in_background,
        R.string.layout_trailer_pause_on_scroll,
        R.string.audio_trailer_delay,
        R.string.layout_trailer_4k,
        R.string.layout_trailer_button,
        R.string.layout_prefer_external_meta,
        R.string.layout_show_full_release_date,
        R.string.settings_stream_size_badges_title,
        R.string.settings_stream_badge_position_title,
        R.string.settings_stream_badge_urls_title,
        R.string.settings_stream_addon_logo_title,
        R.string.settings_stream_badge_position_dialog_title,
        R.string.layout_hero_section,
        R.string.layout_fullscreen_hero_backdrop,
        R.string.layout_poster_labels,
        R.string.layout_browse_hero,
        R.string.layout_addon_name,
        R.string.layout_catalog_type,
        R.string.layout_search_system_keyboard,
        R.string.layout_hide_unreleased,
        R.string.layout_overall_ratings,
        R.string.layout_collapse_sidebar,
        R.string.layout_live_tv,
        R.string.layout_section_home,
        R.string.layout_section_content,
        R.string.layout_section_sidebar,
        R.string.layout_section_continue_watching,
        R.string.layout_section_focused,
        R.string.layout_section_card_style,
        R.string.layout_custom_poster_title,
        R.string.layout_section_detail,
        R.string.layout_section_streams
    ),
    SettingsCategory.ACCOUNT to listOf(
        R.string.sync_backend_title,
        R.string.sync_backend_switch_title,
        R.string.website_name,
        R.string.website_sign_in_title
    ),
    SettingsCategory.YOUTUBE to listOf(
        R.string.youtube_name,
        R.string.youtube_sign_in_title,
        R.string.youtube_account_title,
        R.string.youtube_sponsor_block_title,
        R.string.youtube_sponsor_block_categories_title,
        R.string.youtube_quality_title,
        R.string.youtube_autoplay_title,
        R.string.youtube_watch_history_title,
        R.string.youtube_show_shorts_title,
        R.string.youtube_show_live_title,
        R.string.youtube_hide_watched_title,
        R.string.youtube_home_row_title,
        R.string.youtube_dearrow_title,
        R.string.youtube_return_dislike_title,
        R.string.youtube_sign_out_title,
        R.string.youtube_sign_out_confirm_title,
        R.string.youtube_channel_picker_title
    ),
    SettingsCategory.TRACKING to listOf(
        R.string.settings_tracking_title,
        R.string.trakt_disconnect_title,
        R.string.simkl_disconnect_title,
        R.string.mdblist_disconnect_title,
        R.string.trakt_library_source_dialog_title,
        R.string.trakt_watch_progress_dialog_title,
        R.string.trakt_cw_window_title,
        R.string.trakt_more_like_this_source_dialog_title,
        R.string.tracking_simkl_anime_id_title,
        R.string.tracking_accounts_title,
        R.string.trakt_name,
        R.string.simkl_name,
        R.string.mdblist_name,
        R.string.anilist_name,
        R.string.mal_name,
        R.string.tracking_sources_title,
        R.string.trakt_library_source_title,
        R.string.trakt_watch_progress_title,
        R.string.trakt_more_like_this_source_title,
        R.string.tracking_trakt_features_title,
        R.string.trakt_continue_watching_window,
        R.string.trakt_comments_title,
        R.string.tracking_simkl_features_title,
        R.string.tracking_mdblist_features_title,
        R.string.mdblist_library_lists,
        R.string.tracking_import_title,
        R.string.tracking_import_dialog_title,
        R.string.tracking_import_done_title,
        R.string.tracking_import_failed_title
    ),
    SettingsCategory.PHONE to listOf(
        R.string.phone_hub_title,
        R.string.phone_hub_open
    ),
    SettingsCategory.ADVANCED to listOf(
        R.string.settings_advanced,
        R.string.experience_mode_group_title,
        R.string.experience_mode_switch_to_essential,
        R.string.advanced_section_performance,
        R.string.advanced_fast_horizontal_navigation,
        R.string.advanced_fetch_focus_scroll,
        R.string.advanced_rgb565,
        R.string.advanced_hardware_bitmaps,
        R.string.advanced_section_addons,
        R.string.advanced_skip_slow_addons,
        R.string.advanced_addon_timeout,
        R.string.advanced_section_startup,
        R.string.appearance_startup_splash,
        R.string.advanced_confirm_exit,
        R.string.advanced_section_diagnostics,
        R.string.advanced_player_stats_hud,
        R.string.advanced_section_network_tests,
        R.string.stream_test_btn_running,
        R.string.stream_test_card_title,
        R.string.advanced_section_cache,
        R.string.advanced_clear_cw_cache,
        R.string.advanced_clear_cw_cache_confirm_title,
        R.string.advanced_section_dv_diagnostics,
        R.string.dv7_libdovi_mode_row_title
    ),
    SettingsCategory.ABOUT to listOf(
        R.string.about_title,
        R.string.about_privacy_policy,
        R.string.about_licenses_attributions,
        R.string.about_update_channel_title,
        R.string.about_update_banner_title,
        R.string.about_check_updates,
        R.string.about_whats_new_in,
        R.string.about_links_title,
        R.string.update_channel_stable,
        R.string.update_channel_beta
    )
)
