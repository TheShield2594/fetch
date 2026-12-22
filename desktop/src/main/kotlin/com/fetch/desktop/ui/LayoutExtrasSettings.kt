package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fetch.desktop.AppState
import com.fetch.desktop.data.LayoutPrefs
import com.fetch.desktop.data.TmdbSettings
import com.fetch.desktop.home.HomeLayout
import com.fetch.desktop.poster.CustomPosterScreen
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.DetailImdbRatingsVisibility
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.domain.model.HomeImdbRatingsVisibility
import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS

private fun AppState.updateLayout(change: (LayoutPrefs) -> LayoutPrefs) = updateSettings { it.copy(layout = change(it.layout)) }

/**
 * Layout's sections beyond Home basics, as the TV's Layout settings (`LayoutHomeSettings`,
 * `LayoutCardSettings`, `LayoutDetailSettings` and the trailer settings), one section per
 * subject (#894): Continue Watching, the hero, Poster Card, Focused Poster, Trailers, Detail
 * Page and Custom Poster Source.
 */
@Composable
fun LayoutExtrasSections(state: AppState) {
    val s = state.settings
    val l = s.layout
    val update = state::updateLayout
    SettingsSection("Continue Watching") {
        SettingsToggle("Show Continue Watching", "The row of titles you started, first on Home.", s.showContinueWatching) { v ->
            state.updateSettings { it.copy(showContinueWatching = v) }
        }
        if (s.showContinueWatching) {
            SettingsToggle("Show unaired Next Up episodes", "Include upcoming episodes in Continue Watching before they air.", s.showUnairedNextUp) { v ->
                state.updateSettings { it.copy(showUnairedNextUp = v) }
            }
            SettingsToggle(
                "Up Next from furthest episode",
                "Show the episode after the furthest one watched. Turn off for rewatches, to follow the most recent one instead.",
                s.nextUpFromFurthest
            ) { v -> state.updateSettings { it.copy(nextUpFromFurthest = v) } }
            HiddenNextUpRow(state)
            SettingsSegmented(
                "Sort order",
                when (s.continueWatchingSort) {
                    com.fetch.tv.domain.model.ContinueWatchingSortMode.DEFAULT -> "Sort all items by recency."
                    com.fetch.tv.domain.model.ContinueWatchingSortMode.STREAMING_STYLE -> "Released items first, upcoming at the end."
                    com.fetch.tv.domain.model.ContinueWatchingSortMode.SPLIT_UPCOMING -> "Move unaired episodes to a separate Upcoming row."
                },
                s.continueWatchingSort,
                listOf(
                    DropdownOption(com.fetch.tv.domain.model.ContinueWatchingSortMode.DEFAULT, "Default"),
                    DropdownOption(com.fetch.tv.domain.model.ContinueWatchingSortMode.STREAMING_STYLE, "Streaming style"),
                    DropdownOption(com.fetch.tv.domain.model.ContinueWatchingSortMode.SPLIT_UPCOMING, "Separate Upcoming row")
                )
            ) { v -> state.updateSettings { it.copy(continueWatchingSort = v) } }
        }
        SettingsSegmented(
            "Card style",
            when (l.continueWatchingCardStyle) {
                ContinueWatchingCardStyle.CARD -> "Landscape cards with the title underneath."
                ContinueWatchingCardStyle.WIDE -> "Wider cards with the title on the artwork."
                ContinueWatchingCardStyle.POSTER -> "Posters, like the catalog rows."
            },
            l.continueWatchingCardStyle,
            listOf(
                DropdownOption(ContinueWatchingCardStyle.CARD, "Card"),
                DropdownOption(ContinueWatchingCardStyle.WIDE, "Wide"),
                DropdownOption(ContinueWatchingCardStyle.POSTER, "Poster")
            )
        ) { v -> update { it.copy(continueWatchingCardStyle = v) } }
        SettingsToggle(
            "Use episode thumbnails in Continue Watching",
            "Use episode thumbnails as default image. When disabled, uses backdrop.",
            l.episodeThumbnailsInContinueWatching
        ) { v -> update { it.copy(episodeThumbnailsInContinueWatching = v) } }
        SettingsToggle(
            "Blur unwatched in Continue Watching",
            "Blur unwatched episode thumbnails in Continue Watching to avoid spoilers.",
            l.blurContinueWatchingNextUp
        ) { v -> update { it.copy(blurContinueWatchingNextUp = v) } }
        SettingsToggle(
            "Check what's ready in the background",
            "Asks your addons about up to 6 titles from Continue Watching and your Watchlist, each at most every 12 hours, " +
                "so Ready tonight can show the ones that start instantly. Needs Best match as the Play mode; skipped on metered or mobile connections.",
            l.readyCheckEnabled
        ) { v -> update { it.copy(readyCheckEnabled = v) } }
    }
    SettingsSection("Hero") {
        SettingsToggle("Show hero", "The large title at the top of Home.", l.heroEnabled) { v -> update { it.copy(heroEnabled = v) } }
        if (l.heroEnabled) {
            SettingsToggle("Fullscreen hero backdrop", "Expand the hero backdrop to fill the entire screen.", l.fullScreenHeroBackdrop) { v ->
                update { it.copy(fullScreenHeroBackdrop = v) }
            }
            SettingsRow("Hero catalogs", "The hero cycles through titles from these rows. None: Continue Watching, then the first row.")
            ChipPicker(
                options = state.rows.filter { it.filter == null }.map { DropdownOption(it.tvKey(), "${state.homeRowTitle(it)} · ${it.addon.displayName}") },
                selected = l.heroCatalogKeys,
                onChange = { keys -> update { it.copy(heroCatalogKeys = keys) } },
                ordered = true
            )
        }
        SettingsSegmented(
            "Overall ratings",
            if (l.homeRatings.showRatings) "Standard and TMDB ratings are shown." else "Standard and TMDB ratings are hidden on Home.",
            l.homeRatings,
            listOf(DropdownOption(HomeImdbRatingsVisibility.SHOW_ALL, "Show"), DropdownOption(HomeImdbRatingsVisibility.HIDE_ALL, "Hide"))
        ) { v -> update { it.copy(homeRatings = v) } }
        SettingsToggle("Show full release date", "For movies, show full release date instead of year only.", l.showFullReleaseDate) { v ->
            update { it.copy(showFullReleaseDate = v) }
        }
    }
    SettingsSection("Poster card") {
        SettingsToggle("Show poster labels", "Title and year under each poster.", s.showPosterLabels) { v ->
            state.updateSettings { it.copy(showPosterLabels = v) }
        }
        SettingsToggle("Landscape poster mode", "Use landscape cards everywhere.", l.landscapePosters) { v -> update { it.copy(landscapePosters = v) } }
        SettingsToggle(
            "Always backdrop with logo for landscape posters",
            "Ignore landscape poster from addon and use backdrop with clearlogo overlay instead.",
            l.alwaysShowLandscapeLogo
        ) { v -> update { it.copy(alwaysShowLandscapeLogo = v) } }
        SettingsStepper(
            "Card width",
            "Poster cards' width (TV sizes; 126 is the default).",
            l.posterCardWidthDp,
            (listOf(104, 114, 126, 138, 150, 164) + l.posterCardWidthDp).distinct().sorted().map { DropdownOption(it, if (it == LayoutPrefs.TV_POSTER_WIDTH_DP) "$it (default)" else "$it") }
        ) { v -> update { it.copy(posterCardWidthDp = v) } }
        SettingsStepper(
            "Card height",
            "Poster cards' height (189 is the default).",
            l.posterCardHeightDp,
            (listOf(156, 171, 189, 207, 225, 246) + l.posterCardHeightDp).distinct().sorted().map { DropdownOption(it, if (it == LayoutPrefs.TV_POSTER_HEIGHT_DP) "$it (default)" else "$it") }
        ) { v -> update { it.copy(posterCardHeightDp = v) } }
        SettingsStepper(
            "Corner radius",
            null,
            l.posterCardCornerRadiusDp,
            (listOf(THEME_CARD_CORNER_RADIUS, 0, 4, 8, 12, 16) + l.posterCardCornerRadiusDp).distinct()
                .map { DropdownOption(it, if (it == THEME_CARD_CORNER_RADIUS) "Theme" else "$it") }
        ) { v -> update { it.copy(posterCardCornerRadiusDp = v) } }
    }
    SettingsSection("Focused poster") {
        SettingsToggle("Expand focused poster to backdrop", "Expand the poster under the pointer after a pause.", l.expandFocusedPoster) { v ->
            update { it.copy(expandFocusedPoster = v) }
        }
        if (l.expandFocusedPoster) {
            SettingsStepper(
                "Backdrop expand delay",
                "How long to wait before expanding a card.",
                l.expandFocusedPosterDelaySeconds,
                (listOf(1, 2, 3, 5, 8) + l.expandFocusedPosterDelaySeconds).distinct().sorted().map { DropdownOption(it, tr("%1\$s s", it)) }
            ) { v -> update { it.copy(expandFocusedPosterDelaySeconds = v) } }
        }
    }
    TrailerSettings(state)
    SettingsSection("Detail page") {
        SettingsSegmented(
            "Episode options overlay",
            when (l.episodeOptionsOverlay) {
                EpisodeOptionsOverlayStyle.BLUR -> "Blurred episode artwork behind an episode's sources."
                EpisodeOptionsOverlayStyle.ARTWORK -> "The episode's artwork behind its sources."
                EpisodeOptionsOverlayStyle.NONE -> "A plain dark scrim behind an episode's sources."
            },
            l.episodeOptionsOverlay,
            listOf(
                DropdownOption(EpisodeOptionsOverlayStyle.BLUR, "Blur"),
                DropdownOption(EpisodeOptionsOverlayStyle.ARTWORK, "Artwork"),
                DropdownOption(EpisodeOptionsOverlayStyle.NONE, "None")
            )
        ) { v -> update { it.copy(episodeOptionsOverlay = v) } }
        SettingsToggle("Shuffle", "Shuffle episodes from any series. Turning this off pauses shuffle.", l.randomEpisodeEnabled) { v ->
            update { it.copy(randomEpisodeEnabled = v) }
        }
        SettingsToggle("Blur unwatched episodes", "Blur episode thumbnails until watched to avoid spoilers.", l.blurUnwatchedEpisodes) { v ->
            update { it.copy(blurUnwatchedEpisodes = v) }
        }
        SettingsSegmented(
            "Episode ratings",
            "Choose which episode ratings are visible.",
            l.detailRatings,
            listOf(
                DropdownOption(DetailImdbRatingsVisibility.SHOW_ALL, "Show"),
                DropdownOption(DetailImdbRatingsVisibility.HIDE_UNWATCHED_EPISODES, "Hide unwatched"),
                DropdownOption(DetailImdbRatingsVisibility.HIDE_EPISODES, "Hide")
            )
        ) { v -> update { it.copy(detailRatings = v) } }
        SettingsToggle("Show trailer button", "Show trailer button on detail page (only when trailer is available).", l.detailTrailerButton) { v ->
            update { it.copy(detailTrailerButton = v) }
        }
        SettingsToggle("Prefer meta from external addon", "Use metadata from external addon instead of catalog addon.", l.preferExternalMeta) { v ->
            update { it.copy(preferExternalMeta = v) }
        }
    }
    SettingsSection("Custom poster source") {
        TextRow(
            "URL pattern",
            "A poster URL pattern from an external service. If a placeholder has no value for a title, its own poster is used.",
            l.customPosterUrlPattern,
            width = SettingsFieldWidth.Wide
        ) { v -> update { it.copy(customPosterUrlPattern = v) } }
        SettingsRow(
            "Placeholders",
            "{id}, {id_type}, {typed_id}, {type}, {shape}, {imdb_id}, {tmdb_id}, {tvdb_id}, {kitsu_id}. {imdb_id|tmdb_id} takes the first a title has; " +
                "add ? for optional ({imdb_id?}). Landscape cards only get custom art with {shape}."
        )
        if (l.customPosterUrlPattern.isNotBlank()) {
            SettingsRow("Apply to", null)
            val selected = CustomPosterScreen.shown.filter { l.customPosterScreens == null || it.key in l.customPosterScreens }
            ChipPicker(
                options = CustomPosterScreen.shown.map { DropdownOption(it, it.label) },
                selected = selected,
                onChange = { picked ->
                    update { it.copy(customPosterScreens = CustomPosterScreen.applyTo(l.customPosterScreens, picked)) }
                }
            )
        }
    }
}

/** TMDB's switches for Home: the hero and cards ("modern Home") and Continue Watching. */
@Composable
fun TmdbHomeToggles(state: AppState) {
    val t = state.settings.tmdb
    val update: ((TmdbSettings) -> TmdbSettings) -> Unit = { change -> state.updateSettings { it.copy(tmdb = change(it.tmdb)) } }
    SettingsToggle("Enable on Home", "Also apply TMDB enrichment to Home's hero.", t.modernHomeEnabled) { v -> update { it.copy(modernHomeEnabled = v) } }
    SettingsToggle("Enrich Continue Watching", "Apply TMDB enrichment to Continue Watching items.", t.enrichContinueWatching) { v ->
        update { it.copy(enrichContinueWatching = v) }
    }
}

/**
 * Home catalogs, as the TV's catalog order page: every row and collection in Home's order, to
 * pin, move, rename or hide. Collections can go anywhere among the rows; with "Follow addons
 * order" the catalogs keep their addons' order and only collections move.
 */
@Composable
fun HomeCatalogsList(state: AppState) {
    val s = state.settings
    val l = s.layout
    val disabled = s.disabledCatalogs.toSet()
    val catalogs = state.homeRows
    val collections = state.collections.collections.filter { it.folders.isNotEmpty() }
    // Home's order of the movable rows (collections pinned in their editor lead apart, as on Home):
    // the pins, then the rest.
    val aliases = catalogs.filter { it.filter == null }.associate { it.tvKey() to it.key }
    val builtIns = HomeLayout.BUILT_INS.filter { it !in disabled && (it != HomeLayout.LIVE_NOW || state.liveTv.shown) }
    val pinKey: (String) -> String = { key -> catalogs.firstOrNull { it.key == key }?.ordered?.tvKey ?: key }
    val arranged = HomeLayout.middle(
        catalogs.map { it.key },
        collections.filter { !it.pinToTop && HomeLayout.collectionKey(it.id) !in disabled }.map { it.id },
        l.homeOrder,
        // Catalogs are already in their (synced) order; the saved Home order places the others.
        followAddonsOrder = true,
        aliases = aliases,
        builtIns = builtIns
    )
    val pins = l.pinnedHomeRows.map { aliases[it] ?: it }.filter { it in arranged }.distinct()
    val current = pins + (arranged - pins.toSet())
    val rowByKey = catalogs.associateBy { it.key }
    val collectionByKey = collections.associateBy { HomeLayout.collectionKey(it.id) }
    SettingsSection(null) {
        SettingsToggle(
            "Follow addons order",
            "Catalogs follow addon manifest order. Folder rows can still be moved between addons.",
            l.followAddonsOrder
        ) { v -> state.updateLayout { it.copy(followAddonsOrder = v) } }
    }
    var renaming by remember { mutableStateOf<String?>(null) }
    SettingsSection(null) {
        collections.filter { it.pinToTop }.forEach { c ->
            val key = HomeLayout.collectionKey(c.id)
            val on = key !in disabled
            SettingsRow(c.title, listOfNotNull("Folder row · pinned to the top", "Hidden from Home".takeIf { !on }).joinToString(" · ")) {
                SecondaryButton(if (on) "Hide" else "Show", onClick = { state.setCatalogEnabled(key, !on) })
            }
        }
        val free = arranged - pins.toSet()
        val freeCatalogs = catalogs.filter { it.key !in pins }
        val catalogKeys = freeCatalogs.map { it.key }
        current.forEach { key ->
            val row = rowByKey[key]
            val collection = collectionByKey[key]
            val pinned = key in pins
            val movable = pinned || row == null || !l.followAddonsOrder
            // A catalog moves in the catalog order, a folder row in the list: each arrow is
            // enabled only where it moves something (#895).
            val (canUp, canDown) = if (pinned) homeCatalogMoveBounds(pins, emptyList(), key, isCatalog = false)
            else homeCatalogMoveBounds(free, catalogKeys, key, isCatalog = row != null)
            val move: (Int) -> Unit = { delta ->
                if (pinned) {
                    state.updateSettings { com.fetch.desktop.addons.HomeCatalogOrder.movePin(it, pins.map(pinKey), pinKey(key), delta) }
                } else if (row != null) {
                    // A catalog moves in the catalog order the TV shares; collections stay after their catalog.
                    val shown = freeCatalogs.map { it.ordered }
                    state.updateSettings { com.fetch.desktop.addons.HomeCatalogOrder.move(it, shown, row.ordered, delta) }
                } else state.updateLayout { it.copy(homeOrder = HomeLayout.moveAmong(arranged, free, key, delta)) }
            }
            when {
                row != null -> {
                    val chart = row.ordered.tvKey in s.chartCatalogs
                    val custom = l.customCatalogTitles[row.tvKey()]
                    if (renaming == key) {
                        // Enter, a blur or Esc ends the rename, changed or not; Esc keeps the old name (#892).
                        TextRow(
                            "Rename",
                            tr("Leave empty for the catalog's own name (%1\$s).", row.title(s.showCatalogType)),
                            custom.orEmpty(),
                            autoFocus = true,
                            onFinish = { renaming = null }
                        ) { title ->
                            state.updateLayout { p ->
                                p.copy(customCatalogTitles = if (title.isBlank()) p.customCatalogTitles - row.tvKey() else p.customCatalogTitles + (row.tvKey() to title))
                            }
                        }
                    } else {
                        SettingsRow(
                            state.homeRowTitle(row),
                            listOfNotNull(row.addon.displayName, "Renamed".takeIf { custom != null }, "Pinned to the top of Home".takeIf { pinned }, "Top 10".takeIf { chart }).joinToString(" · ")
                        ) {
                            RowButtons(movable, canUp, canDown, move) {
                                PinButton(state, pinKey(key), pinned)
                                MoreButton(
                                    "Rename" to { renaming = key },
                                    (if (chart) "Show as a plain row" else "Show as a Top 10 chart") to { state.setCatalogChart(row.ordered.tvKey, !chart) },
                                    "Disable" to { state.setCatalogEnabled(key, false) }
                                )
                            }
                        }
                    }
                }
                key in HomeLayout.BUILT_INS -> SettingsRow(
                    builtInRowTitle(key),
                    listOfNotNull(tr(builtInRowNote(key)), tr("Pinned to the top of Home").takeIf { pinned }).joinToString(" · ")
                ) {
                    RowButtons(movable, canUp, canDown, move) {
                        PinButton(state, key, pinned)
                        SecondaryButton("Hide", onClick = { state.setCatalogEnabled(key, false) })
                    }
                }
                collection != null -> SettingsRow(
                    collection.title,
                    if (collection.folders.size == 1) tr("Folder row · 1 folder") else tr("Folder row · %1\$d folders", collection.folders.size)
                ) {
                    RowButtons(movable, canUp, canDown, move) {
                        PinButton(state, key, pinned)
                        SecondaryButton("Hide", onClick = { state.setCatalogEnabled(key, false) })
                    }
                }
            }
        }
    }
    // Hidden rows and collections, to bring back.
    val hiddenRows = state.rows.filter { com.fetch.desktop.addons.HomeCatalogOrder.isDisabled(s, it.ordered) }
    val hiddenCollections = collections.filter { !it.pinToTop && HomeLayout.collectionKey(it.id) in disabled }
    val hiddenBuiltIns = HomeLayout.BUILT_INS.filter { it in disabled }
    if (hiddenRows.isNotEmpty() || hiddenCollections.isNotEmpty() || hiddenBuiltIns.isNotEmpty()) {
        SettingsSection("Hidden from Home") {
            hiddenBuiltIns.forEach { key ->
                SettingsRow(builtInRowTitle(key), builtInRowNote(key)) {
                    SecondaryButton("Show", onClick = { state.setCatalogEnabled(key, true) })
                }
            }
            hiddenRows.forEach { row ->
                SettingsRow(state.homeRowTitle(row), row.addon.displayName) {
                    SecondaryButton("Enable", onClick = { state.setCatalogEnabled(row.key, true) })
                }
            }
            hiddenCollections.forEach { c ->
                SettingsRow(c.title, "Folder row") {
                    SecondaryButton("Show", onClick = { state.setCatalogEnabled(HomeLayout.collectionKey(c.id), true) })
                }
            }
        }
    }
}

@Composable
private fun PinButton(state: AppState, tvKey: String, pinned: Boolean) =
    SecondaryButton(if (pinned) "Unpin" else "Pin to top", onClick = { state.setRowPinned(tvKey, !pinned) })

/** A row's less common actions, in a menu so its name keeps its room. */
@Composable
private fun MoreButton(vararg actions: Pair<String, () -> Unit>) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        SecondaryButton("More", onClick = { open = true })
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = FetchPalette.SurfaceHigh) {
            actions.forEach { (label, run) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { androidx.compose.material3.Text(tr(label), color = FetchPalette.TextPrimary) },
                    onClick = { open = false; run() }
                )
            }
        }
    }
}

private fun builtInRowTitle(key: String): String = when (key) {
    HomeLayout.LIVE_NOW -> "Live now"
    HomeLayout.WATCHLIST -> "Watchlist"
    else -> "New episodes"
}

/** As the TV's Customise Home describes them. */
private fun builtInRowNote(key: String): String = when (key) {
    HomeLayout.LIVE_NOW -> "Built-in row: sports on now on your Live TV channels, from their guides. Shows only while a game is on"
    HomeLayout.WATCHLIST -> "Built-in row: your watchlist, most recently added first"
    else -> "Built-in row: episodes of shows you follow that came out in the last 7 days and you haven't watched"
}

@Composable
private fun RowButtons(movable: Boolean, canUp: Boolean, canDown: Boolean, move: (Int) -> Unit, actions: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (movable) {
            CircleIconButton(FetchIcons.ArrowUp, "Move up", onClick = { move(-1) }, size = SettingsIconButtonSize, enabled = canUp)
            CircleIconButton(FetchIcons.ArrowDown, "Move down", onClick = { move(1) }, size = SettingsIconButtonSize, enabled = canDown)
        }
        actions()
    }
}

/**
 * Whether [key]'s up and down arrows move anything. A catalog ([isCatalog]) moves among
 * [catalogs], in their own order, whatever folder rows sit between them in [list]; a folder row
 * moves within [list].
 */
internal fun homeCatalogMoveBounds(list: List<String>, catalogs: List<String>, key: String, isCatalog: Boolean): Pair<Boolean, Boolean> {
    val order = if (isCatalog) catalogs else list
    val at = order.indexOf(key)
    if (at < 0) return false to false
    return (at > 0) to (at < order.lastIndex)
}
