package com.fetch.tv.ui.screens.settings

/** The six categories the rail is organised into, in rail order. Each has a heading. */
internal enum class SettingsRailGroup {
    PROFILES,
    PLAYBACK,
    SOURCES,
    HOME,
    ACCOUNTS,
    SYSTEM
}

/**
 * Pages that share one rail entry, which opens a page listing them as drill-in rows (#896): the
 * rail stays short without folding any page into another. The first visible page of a hub stands
 * for it in the rail. A hub with only one visible page opens that page straight away.
 */
internal enum class SettingsHub {
    ADDONS,
    METADATA,
    HOME,
    ACCOUNTS
}

/**
 * One page of settings, listed under its [group]'s heading. Search has none. Pages in a [hub] share
 * a rail entry with the rest of it (see [settingsRailEntries]); a page with a [parentPage] is opened
 * from a row on that page instead of from the rail. In advanced mode each [playbackPage] is a page
 * of its own, holding several playback sections; essential mode has the single [PLAYBACK] page
 * instead.
 */
internal enum class SettingsCategory(
    val group: SettingsRailGroup?,
    val playbackPage: PlaybackPage? = null,
    val hub: SettingsHub? = null
) {
    SEARCH(null),
    PROFILES(SettingsRailGroup.PROFILES),
    PLAYBACK(SettingsRailGroup.PLAYBACK),
    PLAYBACK_PLAYER(SettingsRailGroup.PLAYBACK, PlaybackPage.PLAYER_NETWORK),
    ANIME_SKIP(SettingsRailGroup.PLAYBACK),
    PLAYBACK_STREAMS(SettingsRailGroup.PLAYBACK, PlaybackPage.STREAMS_AUTO_PLAY),
    PLAYBACK_AUDIO_SUBTITLES(SettingsRailGroup.PLAYBACK, PlaybackPage.AUDIO_SUBTITLES),
    PLAYBACK_VIDEO(SettingsRailGroup.PLAYBACK, PlaybackPage.VIDEO_DISPLAY),
    ADDONS(SettingsRailGroup.SOURCES, hub = SettingsHub.ADDONS),
    CONTENT_DISCOVERY(SettingsRailGroup.SOURCES, hub = SettingsHub.ADDONS),
    TMDB(SettingsRailGroup.SOURCES, hub = SettingsHub.METADATA),
    MDBLIST(SettingsRailGroup.SOURCES, hub = SettingsHub.METADATA),
    CUSTOMISE_HOME(SettingsRailGroup.HOME, hub = SettingsHub.HOME),
    APPEARANCE(SettingsRailGroup.HOME),
    LAYOUT(SettingsRailGroup.HOME, hub = SettingsHub.HOME),
    ACCOUNT(SettingsRailGroup.ACCOUNTS, hub = SettingsHub.ACCOUNTS),
    TRACKING(SettingsRailGroup.ACCOUNTS, hub = SettingsHub.ACCOUNTS),
    YOUTUBE(SettingsRailGroup.ACCOUNTS, hub = SettingsHub.ACCOUNTS),
    PHONE(SettingsRailGroup.SYSTEM),
    ADVANCED(SettingsRailGroup.SYSTEM),
    ABOUT(SettingsRailGroup.SYSTEM),
    DEBUG(SettingsRailGroup.SYSTEM),
    EXPERIENCE(SettingsRailGroup.SYSTEM);

    /**
     * The page whose row opens this one, or null for a page the rail (or its hub) opens. Anime Skip
     * sits under Player's skip segments, so every skip setting is reached from one place (#902), and
     * Debug under Advanced.
     */
    val parentPage: SettingsCategory?
        get() = when (this) {
            ANIME_SKIP -> PLAYBACK_PLAYER
            DEBUG -> ADVANCED
            else -> null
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
        SettingsCategory.EXPERIENCE -> false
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
