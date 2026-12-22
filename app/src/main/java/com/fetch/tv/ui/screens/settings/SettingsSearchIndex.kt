package com.fetch.tv.ui.screens.settings

import com.fetch.tv.R
import com.fetch.tv.domain.settings.SettingsCatalog
import com.fetch.tv.domain.settings.SettingsCatalogRow
import com.fetch.tv.domain.settings.SettingsGroup
import com.fetch.tv.domain.settings.SettingsPageId
import com.fetch.tv.domain.settings.SettingsPlatform

/**
 * What the TV calls each page of the shared catalogue, in the rail, on hub rows and in search
 * results. SettingsCatalogTitlesTest checks each one's English is the catalogue's name, so the two
 * apps' rails read the same.
 */
internal val tvSettingsPageTitles: Map<SettingsPageId, Int> = mapOf(
    SettingsPageId.PROFILES to R.string.settings_profiles,
    SettingsPageId.PLAYBACK_BASICS to R.string.essential_playback_basics,
    SettingsPageId.PLAYER to R.string.playback_section_player_title,
    SettingsPageId.STREAMS to R.string.layout_section_streams,
    SettingsPageId.UP_NEXT to R.string.playback_section_up_next,
    SettingsPageId.AUDIO to R.string.audio_section,
    SettingsPageId.SUBTITLES to R.string.playback_section_subtitles,
    SettingsPageId.VIDEO to R.string.video_section,
    SettingsPageId.SKIP_SEGMENTS to R.string.playback_section_skip,
    SettingsPageId.ANIME_SKIP to R.string.animeskip_title,
    SettingsPageId.ADDONS to R.string.addon_title,
    SettingsPageId.MEDIA_SERVERS to R.string.settings_media_servers,
    SettingsPageId.LIVE_TV to R.string.live_tv_title,
    SettingsPageId.METADATA to R.string.layout_detail_group_metadata,
    SettingsPageId.TMDB to R.string.settings_page_tmdb,
    SettingsPageId.MDBLIST to R.string.mdblist_name,
    SettingsPageId.HOME to R.string.nav_home,
    SettingsPageId.LAYOUT to R.string.settings_layout,
    SettingsPageId.APPEARANCE to R.string.appearance_title,
    SettingsPageId.ACCOUNT to R.string.settings_account,
    SettingsPageId.TRACKING to R.string.settings_tracking_title,
    SettingsPageId.YOUTUBE to R.string.youtube_name,
    SettingsPageId.CHECK_EVERYTHING to R.string.check_everything_title,
    SettingsPageId.PHONE to R.string.phone_hub_title,
    SettingsPageId.ADVANCED to R.string.settings_advanced,
    SettingsPageId.DEBUG to R.string.settings_debug,
    SettingsPageId.ABOUT to R.string.about_title
)

/** What the TV calls each of the rail's headings. */
internal val tvSettingsGroupTitles: Map<SettingsGroup, Int> = mapOf(
    SettingsGroup.PEOPLE to R.string.settings_group_people,
    SettingsGroup.PLAYBACK to R.string.settings_playback,
    SettingsGroup.SOURCES to R.string.sources_title,
    SettingsGroup.HOME to R.string.nav_home,
    SettingsGroup.ACCOUNTS to R.string.settings_group_accounts,
    SettingsGroup.SYSTEM to R.string.settings_group_system
)

/**
 * The rows settings search looks through on each TV page, from the shared catalogue (#899). A
 * row's title (its key's string in [tvSettingsTitles]) is also its key on the page: opening a
 * result focuses the row on that page with the same title. SettingsSearchIndexTest fails when a
 * page gains or loses a title without the catalogue following.
 */
internal val settingsSearchRows: Map<SettingsCategory, List<SettingsCatalogRow>> =
    SettingsCategory.entries.mapNotNull { category ->
        val page = category.page?.takeIf { it.searchable } ?: return@mapNotNull null
        category to SettingsCatalog.rows(SettingsPlatform.TV, page)
    }.toMap()

/**
 * What settings search looks through in Essential mode: the pages Essential mode shows, each with
 * every row, or on a page it shows only in part, the rows the catalogue keeps for it there.
 */
internal val essentialSettingsSearchRows: Map<SettingsCategory, List<SettingsCatalogRow>> =
    visibleSettingsCategories(
        isPrimaryProfile = true,
        isEssentialMode = true,
        isDebugBuild = false,
        isYouTubeAvailable = true
    ).mapNotNull { category ->
        val page = category.page?.takeIf { it.searchable } ?: return@mapNotNull null
        category to SettingsCatalog.essentialRows(SettingsPlatform.TV, page)
    }.toMap()

/** [settingsSearchRows] as each page's title ids. */
internal val settingsSearchIndex: Map<SettingsCategory, List<Int>> =
    settingsSearchRows.mapValues { (_, rows) -> rows.map { tvSettingsTitles.getValue(it.key) } }

/** The resource name of [section]'s heading, the key of its rows' section in the catalogue. */
private val PlaybackSection.headingKey: String
    get() = tvSettingsTitles.entries.first { it.value == title }.key

/**
 * These rows without those only [hidden] playback sections show, for when the player engine hides
 * a section (Buffer & network with libmpv) while the page it is on stays.
 */
internal fun Map<SettingsCategory, List<SettingsCatalogRow>>.withoutPlaybackSections(
    hidden: Collection<PlaybackSection>
): Map<SettingsCategory, List<SettingsCatalogRow>> {
    if (hidden.isEmpty()) return this
    val keys = hidden.mapTo(HashSet()) { it.headingKey }
    return mapValues { (category, rows) ->
        if (category.playbackPage == null) rows else rows.filterNot { it.key in keys || it.section in keys }
    }
}
