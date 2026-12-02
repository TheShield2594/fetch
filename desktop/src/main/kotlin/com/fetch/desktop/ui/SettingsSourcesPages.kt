package com.fetch.desktop.ui

import androidx.compose.ui.input.key.key
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.ratings.TmdbCredentials
import com.fetch.desktop.data.TmdbSettings
import com.fetch.desktop.data.ExperiencePolicy

// Settings › Sources: TMDB, Content & Discovery and Home catalogs.

@Composable
internal fun TmdbPage(state: AppState) {
    val builtIn = remember { TmdbCredentials.load() != null }
    val own = state.settings.tmdbApiKey?.takeIf { it.isNotBlank() }
    val t = state.settings.tmdb
    val update: ((TmdbSettings) -> TmdbSettings) -> Unit = { change ->
        state.updateSettings { it.copy(tmdb = change(it.tmdb)) }
    }
    PageHeader("TMDB", subtitle = "The Movie Database: richer title pages, More like this, people and studios, and ratings for profile limits.")
    SettingsSection(null) {
        SettingsRow(
            "Status",
            when {
                own != null -> "Using your key."
                builtIn -> "Using this build's key."
                else -> "No key: TMDB features are off, and rating limits only know ratings your addons give. Add a free key from themoviedb.org."
            }
        )
        TextRow("Your TMDB key", "An API key (v3) or read access token (v4). Leave empty to use the build's.", own.orEmpty(), masked = true) { key ->
            state.updateSettings { it.copy(tmdbApiKey = key.ifBlank { null }) }
        }
    }
    SettingsSection("Enrichment") {
        SettingsToggle(
            "Use TMDB",
            "Fill title pages in from TMDB: artwork, details, cast and crew, episodes, trailers, More like this and collections. Ratings for profile limits work either way.",
            t.enabled
        ) { v -> update { it.copy(enabled = v) } }
        if (t.enabled) {
            SettingsChoice("Language", "For titles, descriptions, episode names and logos.", t.language, TmdbLanguages) { v -> update { it.copy(language = v) } }
            TmdbHomeToggles(state)
        }
    }
    if (t.enabled) {
        SettingsSection("What TMDB fills in") {
            SettingsToggle("Artwork", "Backdrops and title logos.", t.useArtwork) { v -> update { it.copy(useArtwork = v) } }
            SettingsToggle("Title, description and genres", "In the language above. Also shows TMDB's rating.", t.useBasicInfo) { v -> update { it.copy(useBasicInfo = v) } }
            SettingsToggle("Details", "Runtime, status, country and language.", t.useDetails) { v -> update { it.copy(useDetails = v) } }
            SettingsToggle("Cast and crew", "With photos; click someone for their page.", t.useCredits) { v -> update { it.copy(useCredits = v) } }
            SettingsToggle("Production companies", "Logos that open a studio's titles.", t.useProductions) { v -> update { it.copy(useProductions = v) } }
            SettingsToggle("Networks", "Logos that open a network's shows.", t.useNetworks) { v -> update { it.copy(useNetworks = v) } }
            SettingsToggle("Episodes", "Episode names, descriptions, stills and ratings.", t.useEpisodes) { v -> update { it.copy(useEpisodes = v) } }
            SettingsToggle("Trailers", null, t.useTrailers) { v -> update { it.copy(useTrailers = v) } }
            SettingsToggle("More like this", "On title pages, and Because you watched on Home.", t.useMoreLikeThis) { v -> update { it.copy(useMoreLikeThis = v) } }
            SettingsToggle("Collections", "The other films in a series, such as a trilogy.", t.useCollections) { v -> update { it.copy(useCollections = v) } }
        }
    }
}

// --- Sources › Metadata ---

/** Sources › Metadata (#899): TMDB and MDBList, each a page of its own, as on TV. */
@Composable
internal fun MetadataPage(state: AppState) {
    PageHeader("Metadata", subtitle = "Pick a page to open")
    SettingsSection(null) {
        SettingsRow(
            "TMDB",
            "The Movie Database: richer title pages, More like this, people and studios.",
            onClick = { state.navigate(Screen.Settings(SettingsPage.TMDB)) }
        ) { Chevron() }
        SettingsRow(
            "MDBList",
            "Ratings from IMDb, Rotten Tomatoes, Metacritic, Letterboxd and more.",
            onClick = { state.navigate(Screen.Settings(SettingsPage.MDBLIST)) }
        ) { Chevron() }
    }
}

// --- Home › Home ---

/** Home › Home (#899): the rows Home shows, each kind a page of its own. */
@Composable
internal fun HomePage(state: AppState) {
    PageHeader("Home", subtitle = "The rows Home shows: catalogs, folders and filter rows.")
    // Essential hides Home folders and Filter rows; their rows go with them.
    val mode = state.settings.experience.mode
    fun shown(page: SettingsPage) = ExperiencePolicy.isVisible(page, mode)
    SettingsSection(null) {
        SettingsRow(
            "Home catalogs",
            "Reorder home catalogs: pin rows to the top or hide them.",
            onClick = { state.navigate(Screen.Settings(SettingsPage.HOME_CATALOGS)) }
        ) { Chevron() }
        if (shown(SettingsPage.COLLECTIONS)) SettingsRow(
            "Home folders",
            tr("Rows of folders on Home, each folder a page of catalogs, TMDB, Trakt and your lists. %1\$d made.", state.collections.collections.size),
            onClick = { state.navigate(Screen.Settings(SettingsPage.COLLECTIONS)) }
        ) { Chevron() }
        if (shown(SettingsPage.FILTER_ROWS)) SettingsRow(
            "Filter rows",
            tr("Home rows filtered from a server library (genre, years, watched, rating) or an addon catalog's genre. %1\$d made.", state.filterRows.size),
            onClick = { state.navigate(Screen.Settings(SettingsPage.FILTER_ROWS)) }
        ) { Chevron() }
    }
}

@Composable
internal fun Chevron() {
    Icon(FetchIcons.ChevronRight, contentDescription = null, tint = FetchPalette.TextMuted)
}

@Composable
internal fun HomeCatalogsPage(state: AppState) {
    SubPageHeader(tr("Home catalogs"), onBack = state::back)
    Text(
        tr("Pinned rows lead Home in the order you pin them; move rows and folder rows to place them, rename or hide them."),
        color = FetchPalette.TextSecondary
    )
    if (state.rows.isEmpty() && state.collections.collections.isEmpty()) {
        Text(tr("No home catalogs available yet."), color = FetchPalette.TextMuted)
        return
    }
    HomeCatalogsList(state)
}

/** The TV's TMDB languages (`AVAILABLE_TMDB_LANGUAGES`), so a synced choice reads the same. */
private val TmdbLanguages = listOf(
    "af" to "Afrikaans",
    "sq" to "Albanian",
    "am" to "Amharic",
    "ar" to "Arabic",
    "hy" to "Armenian",
    "az" to "Azerbaijani",
    "eu" to "Basque",
    "be" to "Belarusian",
    "bn" to "Bengali",
    "bs" to "Bosnian",
    "bg" to "Bulgarian",
    "my" to "Burmese",
    "ca" to "Catalan",
    "zh" to "Chinese",
    "zh-CN" to "Chinese (Simplified)",
    "zh-TW" to "Chinese (Traditional)",
    "hr" to "Croatian",
    "cs" to "Czech",
    "da" to "Danish",
    "nl" to "Dutch",
    "en" to "English",
    "et" to "Estonian",
    "tl" to "Filipino",
    "fi" to "Finnish",
    "fr" to "French",
    "gl" to "Galician",
    "ka" to "Georgian",
    "de" to "German",
    "el" to "Greek",
    "gu" to "Gujarati",
    "he" to "Hebrew",
    "hi" to "Hindi",
    "hu" to "Hungarian",
    "is" to "Icelandic",
    "id" to "Indonesian",
    "ga" to "Irish",
    "it" to "Italian",
    "ja" to "Japanese",
    "kn" to "Kannada",
    "kk" to "Kazakh",
    "km" to "Khmer",
    "ko" to "Korean",
    "lo" to "Lao",
    "lv" to "Latvian",
    "lt" to "Lithuanian",
    "mk" to "Macedonian",
    "ms" to "Malay",
    "ml" to "Malayalam",
    "mt" to "Maltese",
    "mr" to "Marathi",
    "mn" to "Mongolian",
    "ne" to "Nepali",
    "no" to "Norwegian",
    "pa" to "Punjabi",
    "fa" to "Persian",
    "pl" to "Polish",
    "pt" to "Portuguese (Portugal)",
    "pt-br" to "Portuguese (Brazil)",
    "ro" to "Romanian",
    "ru" to "Russian",
    "sr" to "Serbian",
    "si" to "Sinhala",
    "sk" to "Slovak",
    "sl" to "Slovenian",
    "es" to "Spanish",
    "es-419" to "Spanish (Latin America)",
    "sw" to "Swahili",
    "sv" to "Swedish",
    "ta" to "Tamil",
    "te" to "Telugu",
    "th" to "Thai",
    "tr" to "Turkish",
    "uk" to "Ukrainian",
    "ur" to "Urdu",
    "uz" to "Uzbek",
    "vi" to "Vietnamese",
    "cy" to "Welsh",
    "zu" to "Zulu",
    "en-AU" to "English (Australia)",
    "en-CA" to "English (Canada)",
    "en-GB" to "English (United Kingdom)"
).sortedBy { it.second }.map { DropdownOption(it.first, it.second) }
