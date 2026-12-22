package com.fetch.tv.domain.settings

/** The two apps whose Settings follow this catalogue (#899). */
enum class SettingsPlatform { TV, DESKTOP }

/**
 * The rail's headings, in rail order. [englishName] is what both apps call the heading; each app
 * shows it in its own language (the TV from a string resource, the desktop through `tr`).
 */
enum class SettingsGroup(val englishName: String) {
    PEOPLE("People"),
    PLAYBACK("Playback"),
    SOURCES("Sources"),
    HOME("Home"),
    ACCOUNTS("Accounts"),
    SYSTEM("System")
}

private val BOTH = setOf(SettingsPlatform.TV, SettingsPlatform.DESKTOP)
private val TV_ONLY = setOf(SettingsPlatform.TV)
private val DESKTOP_ONLY = setOf(SettingsPlatform.DESKTOP)

/**
 * One page of Settings, in rail order under its [group] (#899): both apps list their pages from
 * this, so names and order match.
 *
 * - A page with a [parent] is opened from a row on that page rather than from the rail (Anime Skip
 *   from Skip segments, Home folders from Home), or, when the parent [isHub], from the hub's list.
 * - A hub holds no rows of its own: it lists its child pages.
 * - [platforms] are the apps that have the page; the other leaves it out.
 * - [essentialOnly] marks Essential mode's single Playback page, which stands in for the Playback
 *   group's pages there.
 * - [searchable] is false for a page search leaves out (the TV's Debug tools).
 * - [essentialReducedOn]: the apps whose Essential mode shows this page with only the rows marked
 *   [SettingsCatalogRow.essentialOn] for them; elsewhere Essential shows a page's every row.
 */
enum class SettingsPageId(
    val group: SettingsGroup,
    val englishName: String,
    val parent: SettingsPageId? = null,
    val isHub: Boolean = false,
    val platforms: Set<SettingsPlatform> = BOTH,
    val essentialOnly: Boolean = false,
    val searchable: Boolean = true,
    val essentialReducedOn: Set<SettingsPlatform> = emptySet()
) {
    PROFILES(SettingsGroup.PEOPLE, "Profiles"),
    PLAYBACK_BASICS(SettingsGroup.PLAYBACK, "Playback basics", essentialOnly = true),
    PLAYER(SettingsGroup.PLAYBACK, "Player"),
    STREAMS(SettingsGroup.PLAYBACK, "Streams"),
    STREAM_BADGES(SettingsGroup.PLAYBACK, "Stream badges", parent = STREAMS, platforms = DESKTOP_ONLY),
    UP_NEXT(SettingsGroup.PLAYBACK, "Up Next"),
    AUDIO(SettingsGroup.PLAYBACK, "Audio"),
    SUBTITLES(SettingsGroup.PLAYBACK, "Subtitles"),
    VIDEO(SettingsGroup.PLAYBACK, "Video"),
    SKIP_SEGMENTS(SettingsGroup.PLAYBACK, "Skip segments"),
    ANIME_SKIP(SettingsGroup.PLAYBACK, "Anime Skip", parent = SKIP_SEGMENTS, platforms = TV_ONLY),
    ADDONS(SettingsGroup.SOURCES, "Addons"),
    MEDIA_SERVERS(SettingsGroup.SOURCES, "Media servers"),
    LIVE_TV(SettingsGroup.SOURCES, "Live TV"),
    METADATA(SettingsGroup.SOURCES, "Metadata", isHub = true),
    TMDB(SettingsGroup.SOURCES, "TMDB", parent = METADATA, essentialReducedOn = BOTH),
    MDBLIST(SettingsGroup.SOURCES, "MDBList", parent = METADATA, essentialReducedOn = BOTH),
    HOME(SettingsGroup.HOME, "Home"),
    HOME_CATALOGS(SettingsGroup.HOME, "Home catalogs", parent = HOME, platforms = DESKTOP_ONLY),
    FILTER_ROWS(SettingsGroup.HOME, "Filter rows", parent = HOME, platforms = DESKTOP_ONLY),
    HOME_FOLDERS(SettingsGroup.HOME, "Home folders", parent = HOME, platforms = DESKTOP_ONLY),
    LAYOUT(SettingsGroup.HOME, "Layout", essentialReducedOn = BOTH),
    APPEARANCE(SettingsGroup.HOME, "Appearance", essentialReducedOn = BOTH),
    ACCOUNT(SettingsGroup.ACCOUNTS, "Account"),
    TRACKING(SettingsGroup.ACCOUNTS, "Tracking", essentialReducedOn = TV_ONLY),
    IMPORT(SettingsGroup.ACCOUNTS, "Import", parent = TRACKING, platforms = DESKTOP_ONLY),
    YOUTUBE(SettingsGroup.ACCOUNTS, "YouTube"),
    CHECK_EVERYTHING(SettingsGroup.SYSTEM, "Check everything"),
    PHONE(SettingsGroup.SYSTEM, "Configure from phone", platforms = TV_ONLY),
    ADVANCED(SettingsGroup.SYSTEM, "Advanced", essentialReducedOn = TV_ONLY),
    DEBUG(SettingsGroup.SYSTEM, "Debug", parent = ADVANCED, platforms = TV_ONLY, searchable = false),
    ABOUT(SettingsGroup.SYSTEM, "About", essentialReducedOn = BOTH);

    fun isOn(platform: SettingsPlatform): Boolean = platform in platforms

    /** The rail entry that leads here: this page, or the page (or hub) it is opened from. */
    val railPage: SettingsPageId get() = parent?.railPage ?: this

    /** Whether Essential mode shows only this page's rows marked for it, on [platform]. */
    fun isReducedInEssential(platform: SettingsPlatform): Boolean = platform in essentialReducedOn
}

/**
 * One row search can find on [page]: a setting, a section heading or the page's own heading.
 * [key] names the row on every platform it is [on]; each app maps it to the title its page shows.
 * [section] is the key of the heading it sits under, shown where that app has the heading.
 * [opens] is the page a drill-in row leads to, and the row is hidden with that page.
 */
class SettingsCatalogRow(
    val key: String,
    val page: SettingsPageId,
    val platforms: Set<SettingsPlatform>,
    val keywords: List<String> = emptyList(),
    val section: String? = null,
    val essentialOn: Set<SettingsPlatform> = emptySet(),
    val opens: SettingsPageId? = null
) {
    fun isOn(platform: SettingsPlatform): Boolean = platform in platforms

    override fun toString(): String = "$page/$key"
}

/** The shared settings catalogue (#899): its pages and the rows on them. */
object SettingsCatalog {
    val rows: List<SettingsCatalogRow> get() = settingsCatalogRows

    /** [platform]'s pages, in rail order. */
    fun pages(platform: SettingsPlatform): List<SettingsPageId> = SettingsPageId.entries.filter { it.isOn(platform) }

    /** The pages [platform]'s rail lists: those not opened from another page, in rail order. */
    fun railPages(platform: SettingsPlatform): List<SettingsPageId> = pages(platform).filter { it.parent == null }

    /** The pages opened from [page] (from its rows, or a hub's list) on [platform]. */
    fun childPages(page: SettingsPageId, platform: SettingsPlatform): List<SettingsPageId> =
        pages(platform).filter { it.parent == page }

    /** [platform]'s rows, page by page in rail order. */
    fun rows(platform: SettingsPlatform): List<SettingsCatalogRow> = settingsCatalogRows.filter { it.isOn(platform) }

    /** [platform]'s rows on [page], in page order. */
    fun rows(platform: SettingsPlatform, page: SettingsPageId): List<SettingsCatalogRow> =
        settingsCatalogRows.filter { it.page == page && it.isOn(platform) }

    /**
     * The rows [platform] shows on [page] in Essential mode: all of them, or on a page Essential
     * shows only in part, the ones marked for it.
     */
    fun essentialRows(platform: SettingsPlatform, page: SettingsPageId): List<SettingsCatalogRow> =
        rows(platform, page).filter { !page.isReducedInEssential(platform) || platform in it.essentialOn }
}

/** For a row's `essential`: the apps whose Essential mode keeps it on a page it shows in part. */
internal val ON_TV: Set<SettingsPlatform> = TV_ONLY
internal val ON_DESKTOP: Set<SettingsPlatform> = DESKTOP_ONLY
internal val ON_BOTH: Set<SettingsPlatform> = BOTH

private fun row(
    platforms: Set<SettingsPlatform>,
    page: SettingsPageId,
    key: String,
    keywords: Array<out String>,
    section: String?,
    essential: Set<SettingsPlatform>,
    opens: SettingsPageId?
) = SettingsCatalogRow(key, page, platforms, keywords.toList(), section, essential, opens)

/** A row both apps show. */
internal fun both(
    page: SettingsPageId,
    key: String,
    vararg keywords: String,
    section: String? = null,
    essential: Set<SettingsPlatform> = emptySet(),
    opens: SettingsPageId? = null
) = row(BOTH, page, key, keywords, section, essential, opens)

/** A row only the TV app shows. */
internal fun tv(
    page: SettingsPageId,
    key: String,
    vararg keywords: String,
    section: String? = null,
    essential: Set<SettingsPlatform> = emptySet(),
    opens: SettingsPageId? = null
) = row(TV_ONLY, page, key, keywords, section, essential, opens)

/** A row only the desktop app shows. */
internal fun desktop(
    page: SettingsPageId,
    key: String,
    vararg keywords: String,
    section: String? = null,
    essential: Set<SettingsPlatform> = emptySet(),
    opens: SettingsPageId? = null
) = row(DESKTOP_ONLY, page, key, keywords, section, essential, opens)
