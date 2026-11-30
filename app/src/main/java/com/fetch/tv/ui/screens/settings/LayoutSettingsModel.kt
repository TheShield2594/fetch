package com.fetch.tv.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.automirrored.filled.ViewSidebar
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RoundedCorner
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.ui.graphics.vector.ImageVector
import com.fetch.tv.R

internal enum class LayoutSection(
    @param:StringRes val title: Int,
    @param:StringRes val description: Int,
    val icon: ImageVector
) {
    HOME_LAYOUT(R.string.layout_section_home, R.string.layout_section_home_desc, Icons.Default.Dashboard),
    HOME_CONTENT(R.string.layout_section_content, R.string.layout_section_content_desc, Icons.Default.ViewAgenda),
    SIDEBAR(R.string.layout_section_sidebar, R.string.layout_section_sidebar_desc, Icons.AutoMirrored.Filled.ViewSidebar),
    CONTINUE_WATCHING(R.string.layout_section_continue_watching, R.string.layout_section_continue_watching_desc, Icons.Default.History),
    FOCUSED_POSTER(R.string.layout_section_focused, R.string.layout_section_focused_desc, Icons.Default.CenterFocusStrong),
    POSTER_CARD(R.string.layout_section_card_style, R.string.layout_section_card_style_desc, Icons.Default.RoundedCorner),
    CUSTOM_POSTERS(R.string.layout_custom_poster_title, R.string.layout_section_custom_poster_desc, Icons.Default.PhotoLibrary),
    DETAIL_PAGE(R.string.layout_section_detail, R.string.layout_section_detail_desc, Icons.Default.Description),
    STREAMS(R.string.layout_section_streams, R.string.layout_section_streams_desc, Icons.AutoMirrored.Filled.ViewList)
}

internal fun visibleLayoutSections(
    essentialMode: Boolean,
    focusedPosterHasOptions: Boolean
): List<LayoutSection> =
    // Essential mode has no sections: its page is the flat LayoutEssentialSection.
    if (essentialMode) {
        emptyList()
    } else {
        LayoutSection.entries.filter { section ->
            section != LayoutSection.FOCUSED_POSTER || focusedPosterHasOptions
        }
    }

internal object LayoutSettingsTestTags {
    fun section(section: LayoutSection): String = "layout_section_${section.name.lowercase()}"
}

/**
 * The rows on each section's sub-page that settings search lists (#896), so a result naming one
 * opens its section. Each section's own title is its drill-in row on the Layout page.
 */
internal val layoutSectionSearchTitles: Map<LayoutSection, List<Int>> = mapOf(
    LayoutSection.HOME_LAYOUT to listOf(R.string.layout_hero_section, R.string.layout_fullscreen_hero_backdrop),
    LayoutSection.HOME_CONTENT to listOf(
        R.string.layout_poster_labels,
        R.string.layout_browse_hero,
        R.string.layout_addon_name,
        R.string.layout_catalog_type,
        R.string.layout_search_system_keyboard,
        R.string.layout_hide_unreleased,
        R.string.layout_overall_ratings
    ),
    LayoutSection.SIDEBAR to listOf(R.string.layout_collapse_sidebar, R.string.layout_live_tv),
    LayoutSection.CONTINUE_WATCHING to listOf(
        R.string.layout_cw_enabled,
        R.string.layout_cw_card_style,
        R.string.layout_use_episode_thumbnails_cw,
        R.string.layout_blur_cw_next_up,
        R.string.layout_next_up_furthest_episode,
        R.string.layout_show_unaired_next_up,
        R.string.layout_cw_sort_mode,
        R.string.layout_hidden_next_up
    ),
    LayoutSection.FOCUSED_POSTER to listOf(
        R.string.layout_expand_focused_card,
        R.string.layout_expand_delay,
        R.string.layout_autoplay_trailer,
        R.string.layout_trailer_muted,
        R.string.layout_trailer_target,
        R.string.layout_trailer_crop_to_fill
    ),
    LayoutSection.POSTER_CARD to listOf(
        R.string.layout_card_width,
        R.string.layout_card_radius,
        R.string.layout_landscape_posters,
        R.string.layout_always_show_landscape_clearlogo
    ),
    LayoutSection.CUSTOM_POSTERS to listOf(R.string.layout_custom_poster_qr, R.string.layout_custom_poster_clear),
    LayoutSection.DETAIL_PAGE to listOf(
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
        R.string.layout_show_full_release_date
    ),
    LayoutSection.STREAMS to listOf(
        R.string.settings_stream_size_badges_title,
        R.string.settings_stream_badge_position_title,
        R.string.settings_stream_badge_urls_title,
        R.string.settings_stream_addon_logo_title,
        R.string.settings_stream_badge_position_dialog_title
    )
)

/** What a Layout section's drill-in row says is set inside it (#896), in place of "Open"/"Closed". */
internal sealed interface LayoutSectionSummary {
    data class OnOff(val on: Boolean) : LayoutSectionSummary
    /** [on] of the section's [total] switches are on. */
    data class Switches(val on: Int, val total: Int) : LayoutSectionSummary
    data class CardSize(val widthDp: Int, val cornerRadiusDp: Int) : LayoutSectionSummary
    /** Custom posters on [screens] screens; none when there is no pattern. */
    data class Screens(val screens: Int) : LayoutSectionSummary
}

internal fun layoutSectionSummary(
    section: LayoutSection,
    state: LayoutSettingsUiState,
    streamBadges: StreamBadgeSettingsUiState
): LayoutSectionSummary {
    fun switches(vararg on: Boolean) = LayoutSectionSummary.Switches(on.count { it }, on.size)
    return when (section) {
        LayoutSection.HOME_LAYOUT -> LayoutSectionSummary.OnOff(state.heroSectionEnabled)
        LayoutSection.HOME_CONTENT -> switches(
            state.posterLabelsEnabled,
            state.browseHeroEnabled,
            state.catalogAddonNameEnabled,
            state.catalogTypeSuffixEnabled,
            state.searchSystemKeyboard,
            state.hideUnreleasedContent,
            state.homeImdbRatingsVisibility.showRatings
        )
        LayoutSection.SIDEBAR -> switches(state.sidebarCollapsedByDefault, state.liveTvEnabled)
        LayoutSection.CONTINUE_WATCHING -> LayoutSectionSummary.OnOff(state.continueWatchingEnabled)
        LayoutSection.FOCUSED_POSTER -> LayoutSectionSummary.OnOff(state.focusedPosterBackdropTrailerEnabled)
        LayoutSection.POSTER_CARD -> LayoutSectionSummary.CardSize(state.posterCardWidthDp, state.posterCardCornerRadiusDp)
        LayoutSection.CUSTOM_POSTERS -> LayoutSectionSummary.Screens(
            if (state.customPosterUrlPattern.isBlank()) 0 else state.customPosterEnabledScreens.size
        )
        LayoutSection.DETAIL_PAGE -> switches(
            state.randomEpisodeEnabled,
            state.blurUnwatchedEpisodes,
            state.detailPageTrailerButtonEnabled,
            state.detailPageTrailerAutoplayEnabled,
            state.detailPageTrailerPlayInBackground,
            state.detailPageTrailerPauseOnScroll,
            state.trailer4kEnabled,
            state.preferExternalMetaAddonDetail,
            state.showFullReleaseDate
        )
        LayoutSection.STREAMS -> switches(streamBadges.showFileSizeBadges, streamBadges.showAddonLogo)
    }
}
