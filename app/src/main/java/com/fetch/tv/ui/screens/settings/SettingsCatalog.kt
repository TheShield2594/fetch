package com.fetch.tv.ui.screens.settings

import com.fetch.tv.domain.settings.SettingsGroup
import com.fetch.tv.domain.settings.SettingsPageId

/**
 * The TV's settings pages: one per page of the shared catalogue the TV has ([SettingsPageId]), in
 * its rail order, and Search, whose field leads the rail (#899). The catalogue says which group a
 * page is under, which hub it shares a rail entry with and which page's row opens it; this adds what
 * only the TV knows, such as which [playbackPage] draws a Playback page. Essential mode has the
 * single [PLAYBACK] page in place of the Playback group's pages.
 */
internal enum class SettingsCategory(
    val page: SettingsPageId?,
    val playbackPage: PlaybackPage? = null
) {
    SEARCH(null),
    PROFILES(SettingsPageId.PROFILES),
    PLAYBACK(SettingsPageId.PLAYBACK_BASICS),
    PLAYBACK_PLAYER(SettingsPageId.PLAYER, PlaybackPage.PLAYER),
    PLAYBACK_STREAMS(SettingsPageId.STREAMS, PlaybackPage.STREAMS),
    PLAYBACK_UP_NEXT(SettingsPageId.UP_NEXT, PlaybackPage.UP_NEXT),
    PLAYBACK_AUDIO(SettingsPageId.AUDIO, PlaybackPage.AUDIO),
    PLAYBACK_SUBTITLES(SettingsPageId.SUBTITLES, PlaybackPage.SUBTITLES),
    PLAYBACK_VIDEO(SettingsPageId.VIDEO, PlaybackPage.VIDEO),
    PLAYBACK_SKIP(SettingsPageId.SKIP_SEGMENTS, PlaybackPage.SKIP_SEGMENTS),
    ANIME_SKIP(SettingsPageId.ANIME_SKIP),
    ADDONS(SettingsPageId.ADDONS),
    MEDIA_SERVERS(SettingsPageId.MEDIA_SERVERS),
    LIVE_TV(SettingsPageId.LIVE_TV),
    TMDB(SettingsPageId.TMDB),
    MDBLIST(SettingsPageId.MDBLIST),
    CUSTOMISE_HOME(SettingsPageId.HOME),
    LAYOUT(SettingsPageId.LAYOUT),
    APPEARANCE(SettingsPageId.APPEARANCE),
    ACCOUNT(SettingsPageId.ACCOUNT),
    TRACKING(SettingsPageId.TRACKING),
    YOUTUBE(SettingsPageId.YOUTUBE),
    CHECK_EVERYTHING(SettingsPageId.CHECK_EVERYTHING),
    PHONE(SettingsPageId.PHONE),
    ADVANCED(SettingsPageId.ADVANCED),
    DEBUG(SettingsPageId.DEBUG),
    ABOUT(SettingsPageId.ABOUT);

    /** The heading this page is listed under; Search has none. */
    val group: SettingsGroup? get() = page?.group

    /**
     * The hub this page shares one rail entry with (#896), from the catalogue: Metadata's TMDB and
     * MDBList. The first visible page of a hub stands for it in the rail; a hub with only one
     * visible page opens that page straight away.
     */
    val hub: SettingsPageId? get() = page?.parent?.takeIf { it.isHub }

    /**
     * The page whose row opens this one, or null for a page the rail (or its hub) opens: Anime Skip
     * from Skip segments, so every skip setting is reached from one place (#902), and Debug from
     * Advanced.
     */
    val parentPage: SettingsCategory?
        get() = page?.parent?.takeIf { !it.isHub }?.let { parent -> entries.first { it.page == parent } }

    companion object {
        /** The TV's page for a catalogue page, or null for one only the desktop has. */
        fun of(page: SettingsPageId): SettingsCategory? = entries.firstOrNull { it.page == page }
    }
}

/**
 * The pages this profile can open, in rail order. Search looks through these; the rail itself
 * lists [settingsRailEntries] of them.
 */
internal fun visibleSettingsCategories(
    isPrimaryProfile: Boolean,
    isEssentialMode: Boolean,
    isDebugBuild: Boolean,
    isYouTubeAvailable: Boolean = false,
    playbackSections: List<PlaybackSection> = PlaybackSection.entries
): List<SettingsCategory> = SettingsCategory.entries.filter { category ->
    category.playbackPage?.let { page ->
        return@filter !isEssentialMode && page.sections.any { it in playbackSections }
    }
    when (category) {
        SettingsCategory.PLAYBACK -> isEssentialMode
        SettingsCategory.ACCOUNT -> isPrimaryProfile
        // Every profile has the page for its own stats; the profile tools on it are the main profile's.
        SettingsCategory.PROFILES -> true
        SettingsCategory.YOUTUBE -> isYouTubeAvailable && !isEssentialMode
        SettingsCategory.ANIME_SKIP -> !isEssentialMode
        // Folders and filter rows are Advanced mode's tools, as they were in the addon manager.
        SettingsCategory.CUSTOMISE_HOME -> !isEssentialMode
        SettingsCategory.DEBUG -> isDebugBuild && !isEssentialMode
        else -> true
    }
}

/**
 * The rail's entries for these visible pages: every page that is neither in a hub nor opened from
 * another page, and the first page of each hub standing for the rest of it.
 */
internal fun List<SettingsCategory>.settingsRailEntries(): List<SettingsCategory> =
    filter { it.openedFromPage(this) == null }.distinctBy { category -> category.hub ?: category }

/** The page whose row opens [this] among [visible], if it is opened from one that is showing. */
private fun SettingsCategory.openedFromPage(visible: List<SettingsCategory>): SettingsCategory? =
    parentPage?.takeIf { it in visible }

/** The rail entry that opens [page], among these visible pages. */
internal fun List<SettingsCategory>.railEntryFor(page: SettingsCategory): SettingsCategory {
    page.openedFromPage(this)?.let { return railEntryFor(it) }
    val hub = page.hub ?: return page
    return firstOrNull { it.hub == hub } ?: page
}

/**
 * The pages [entry]'s hub lists, in order: two or more, or none when [entry] is not in a hub or is
 * the only one of its hub showing, and so opens its own page.
 */
internal fun List<SettingsCategory>.hubPagesOf(entry: SettingsCategory): List<SettingsCategory> {
    val hub = entry.hub ?: return emptyList()
    return filter { it.hub == hub }.takeIf { it.size > 1 }.orEmpty()
}

/** The visible pages opened from a row on [page]. */
internal fun List<SettingsCategory>.childPagesOf(page: SettingsCategory): List<SettingsCategory> =
    filter { it.openedFromPage(this) == page }

/**
 * The drill-in levels between [page]'s rail entry and [page] itself, outermost first: empty for
 * the entry's own page, the page alone for one of a hub's pages, and the parent's path then the
 * page for one opened from another page.
 */
internal fun List<SettingsCategory>.drillInPathTo(page: SettingsCategory): List<SettingsCategory> {
    page.openedFromPage(this)?.let { parent -> return drillInPathTo(parent) + page }
    val entry = railEntryFor(page)
    return if (hubPagesOf(entry).isNotEmpty()) listOf(page) else emptyList()
}

/** Whether the entry at [index] is the first of its category, and so sits under its heading. */
internal fun List<SettingsCategory>.startsNewGroup(index: Int): Boolean {
    val group = this[index].group ?: return false
    return index == 0 || this[index - 1].group != group
}
