package com.fetch.desktop.sync

import com.fetch.tv.core.sync.PendingNextUpDismissals
import com.fetch.tv.core.sync.SyncedNextUpDismissals
import com.fetch.tv.data.hidden.HiddenTitles
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.util.JsonThreeWayMerge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** One blob entry to write, as (feature, key, typed value); a null value removes the key. */
private typealias Edit = Triple<String, String, JsonObject?>

/**
 * Reads and edits the TV app's profile settings blob (`ProfileSettingsSyncService` there):
 *
 * ```
 * {"version":1,
 *  "features":{"layout_settings":{"poster_labels_enabled":{"type":"boolean","value":true}, ...}, ...},
 *  "parental":{"isKidsProfile":false,"maxRating":"TEENS","allowUnrated":true}}
 * ```
 *
 * Each feature is one of the TV's DataStore files and each entry one typed preference
 * (`string`, `boolean`, `int`, `long`, `float`, `double`, `string_set`). When the TV applies a
 * blob it clears every feature the blob has and keeps only the keys in it, so a writer must send
 * the whole blob back: [withSharedSettings] and [withParentalLimits] change only their own keys of
 * the blob they are given and keep everything else. A key's type must be the one the TV stores,
 * or the TV can't read it.
 */
object SyncSettingsBlob {
    /** The settings platform the TV app reads and writes; the desktop shares its blob. */
    const val PLATFORM_TV = "tv"

    const val FEATURES = "features"
    const val PARENTAL = "parental"

    const val THEME = "theme_settings"
    const val LAYOUT = "layout_settings"
    const val PLAYER = "player_settings"
    const val TMDB = "tmdb_settings"

    /** The TV's `tmdb_settings` switches the desktop has, by key. */
    val TMDB_FLAGS = listOf(
        "tmdb_enabled", "tmdb_use_artwork", "tmdb_use_basic_info", "tmdb_use_details", "tmdb_use_credits",
        "tmdb_use_productions", "tmdb_use_networks", "tmdb_use_episodes", "tmdb_use_trailers",
        "tmdb_use_more_like_this", "tmdb_use_collections", "tmdb_modern_home_enabled", "tmdb_enrich_continue_watching"
    )

    const val MDBLIST = "mdblist_settings"

    /**
     * The TV's `mdblist_settings` switches, by key. As on TV, `mdblist_api_key` never goes in the
     * blob: it syncs separately and encrypted, as a provider key ([ProviderKeySync]).
     */
    val MDBLIST_FLAGS = listOf(
        "mdblist_enabled", "mdblist_show_trakt", "mdblist_show_imdb", "mdblist_show_tmdb", "mdblist_show_letterboxd",
        "mdblist_show_tomatoes", "mdblist_show_audience", "mdblist_show_metacritic", "mdblist_show_mal", "mdblist_show_on_hero"
    )

    const val TRACKING = "trakt_settings"

    /** The TV's `trakt_settings` the desktop has (Settings › Tracking), by type. */
    val TRACKING_STRINGS = listOf("library_source_mode", "watch_progress_source", "more_like_this_source", "simkl_anime_id_preference")
    val TRACKING_INTS = listOf("continue_watching_days_cap")
    val TRACKING_FLAGS = listOf("show_meta_comments")

    /** The TV's `stream_badge_settings` (`StreamBadgeSettingsDataStore` there). */
    const val STREAM_BADGES = "stream_badge_settings"
    private const val BADGE_RULES_KEY = "stream_badge_rules"

    private val rankingJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** As the TV writes badge rules: defaults left out, nulls dropped. */
    private val badgeJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** The shared settings in [blob]; fields the blob doesn't have are null. */
    fun sharedSettings(blob: JsonObject?): RemoteSharedSettings {
        val features = blob?.get(FEATURES) as? JsonObject
        fun value(feature: String, key: String): Pair<String, JsonElement>? {
            val entry = (features?.get(feature) as? JsonObject)?.get(key) as? JsonObject ?: return null
            val type = (entry["type"] as? JsonPrimitive)?.contentOrNull ?: return null
            return type to (entry["value"] ?: JsonNull)
        }
        fun string(feature: String, key: String): String? =
            value(feature, key)?.takeIf { it.first == "string" }?.second?.let { (it as? JsonPrimitive)?.takeUnless { p -> p is JsonNull }?.contentOrNull }
        fun boolean(feature: String, key: String): Boolean? =
            value(feature, key)?.takeIf { it.first == "boolean" }?.second?.let { (it as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() }
        fun int(feature: String, key: String): Int? =
            value(feature, key)?.takeIf { it.first == "int" || it.first == "long" }?.second?.let { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }
        fun stringSet(feature: String, key: String): Set<String>? =
            value(feature, key)?.takeIf { it.first == "string_set" }?.second?.let { element ->
                (element as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
            }

        return RemoteSharedSettings(
            theme = string(THEME, "selected_theme"),
            showContinueWatching = boolean(LAYOUT, "continue_watching_enabled"),
            showCatalogType = boolean(LAYOUT, "catalog_type_suffix_enabled"),
            showAddonName = boolean(LAYOUT, "catalog_addon_name_enabled"),
            showPosterLabels = boolean(LAYOUT, "poster_labels_enabled"),
            discoverLocation = string(LAYOUT, "discover_location"),
            audioLanguage = string(PLAYER, "preferred_audio_language"),
            subtitleLanguage = string(PLAYER, "subtitle_preferred_language"),
            rankingRules = string(PLAYER, "stream_ranking_rules")?.let { raw ->
                runCatching { rankingJson.decodeFromString(StreamRankingRules.serializer(), raw) }.getOrNull()
            },
            autoplayNextEpisode = boolean(PLAYER, "stream_auto_play_next_episode_enabled"),
            autoSkipSegments = stringSet(PLAYER, "auto_skip_segment_types"),
            autoPlayAddons = stringSet(PLAYER, AutoPlaySync.ALLOWED_ADDONS_KEY),
            showUnairedNextUp = boolean(LAYOUT, "show_unaired_next_up"),
            nextUpFromFurthest = boolean(LAYOUT, "next_up_from_furthest_episode"),
            continueWatchingSort = string(LAYOUT, "continue_watching_sort_mode"),
            tmdbFlags = TMDB_FLAGS.mapNotNull { key -> boolean(TMDB, key)?.let { key to it } }.toMap().takeIf { it.isNotEmpty() },
            tmdbLanguage = string(TMDB, "tmdb_language"),
            mdblistFlags = MDBLIST_FLAGS.mapNotNull { key -> boolean(MDBLIST, key)?.let { key to it } }.toMap().takeIf { it.isNotEmpty() },
            mdblistRatingOrder = string(MDBLIST, "mdblist_rating_order"),
            appearance = AppearanceExperienceSync.appearance(blob),
            experience = AppearanceExperienceSync.experience(blob),
            playerExtras = RemotePlayerExtras.read(features),
            autoPlay = AutoPlaySync.read(features?.get(PLAYER) as? JsonObject),
            episodeQueue = AutoPlaySync.readQueue(features?.get(AutoPlaySync.QUEUE_FEATURE)),
            layoutValues = com.fetch.desktop.data.LayoutSync.ids.mapNotNull { id ->
                val (feature, key) = com.fetch.desktop.data.LayoutSync.split(id)
                ((features?.get(feature) as? JsonObject)?.get(key) as? JsonObject)?.let { id to it }
            }.toMap().takeIf { it.isNotEmpty() },
            hiddenTitles = (features?.get(HiddenTitles.FEATURE) as? JsonObject)?.let { feature ->
                feature.keys.filter(HiddenTitles::isKnownKey).mapNotNull { key -> (feature[key] as? JsonObject)?.let { key to it } }.toMap()
            },
            nextUpDismissals = nextUpDismissals(blob),
            streamBadges = RemoteStreamBadges(
                rules = string(STREAM_BADGES, BADGE_RULES_KEY)?.let { raw ->
                    runCatching { badgeJson.decodeFromString(StreamBadgeRules.serializer(), raw).normalized() }.getOrNull()
                },
                showFileSizeBadges = boolean(STREAM_BADGES, "show_file_size_badges"),
                showAddonLogo = boolean(STREAM_BADGES, "show_addon_logo"),
                placement = string(STREAM_BADGES, "stream_badge_placement"),
            ).takeUnless { it == RemoteStreamBadges() },
            trackingStrings = TRACKING_STRINGS.mapNotNull { key -> string(TRACKING, key)?.let { key to it } }.toMap().takeIf { it.isNotEmpty() },
            trackingInts = TRACKING_INTS.mapNotNull { key -> int(TRACKING, key)?.let { key to it } }.toMap().takeIf { it.isNotEmpty() },
            trackingFlags = TRACKING_FLAGS.mapNotNull { key -> boolean(TRACKING, key)?.let { key to it } }.toMap().takeIf { it.isNotEmpty() },
        )
    }

    /** [blob] (or a new one) with every non-null field of [settings] set, and everything else kept. */
    fun withSharedSettings(blob: JsonObject?, settings: RemoteSharedSettings): JsonObject =
        PendingNextUpDismissals(settings.nextUpDismissals.orEmpty()).applyTo(withEntries(blob, edits(settings)))

    /** The shows [blob] has removed from Next Up, by id; null when it says nothing of them. */
    private fun nextUpDismissals(blob: JsonObject?): Map<String, String>? {
        if (entry(blob?.get(FEATURES) as? JsonObject, SyncedNextUpDismissals.FEATURE, SyncedNextUpDismissals.KEY) == null) return null
        return SyncedNextUpDismissals.from(blob).byContentId.mapValues { it.value.encode() }
    }

    /**
     * The shared settings [blob] holds, as this computer would write them: what a sync agreed on,
     * kept as the base of the next push ([mergeSharedSettings]). Read and written back through
     * [RemoteSharedSettings], so a value the desktop holds unchanged compares equal to it.
     */
    fun sharedSlice(blob: JsonObject?): JsonObject = withSharedSettings(null, sharedSettings(blob))

    /** What a push writes ([blob]), the base to keep for the next one ([base]), and whether it wrote anything. */
    data class SharedSettingsMerge(val blob: JsonObject, val base: JsonObject, val changed: Boolean)

    /**
     * [remote] with this computer's shared settings merged in against [base], what the last sync
     * with that website profile agreed on ([sharedSlice]), as the TV's `mergeSettings` does:
     *
     * - A key this computer holds as [base] has it wasn't changed here, so [remote]'s value stays,
     *   whatever a website or TV set meanwhile (#1187).
     * - A key changed here is written, except `stream_ranking_rules` and `stream_badge_rules` when
     *   [remote] changed them too: then the two documents are merged field by field
     *   ([JsonThreeWayMerge]), so a ranking or badge edit made on the website isn't lost to one
     *   made here. Badge rules left with no packs, here or by the merge, are no key at all.
     * - With no base yet (a first push from this computer to that profile, e.g. right after an
     *   update, before the first pull has recorded one), every non-null field is written whole,
     *   as before: the fields given are the ones that changed here, or a whole profile meant to
     *   replace the website's (an empty blob, or "Copy settings").
     *
     * The base kept afterwards holds, for each key written, the value this computer has, so the
     * next push sees it as unchanged here and keeps what the website then holds (a merged ranking
     * document included); keys left to [remote] keep their old base until the next pull.
     */
    fun mergeSharedSettings(remote: JsonObject?, settings: RemoteSharedSettings, base: JsonObject?): SharedSettingsMerge {
        val merged = mergeEntries(remote, settings, base)
        // One list for every show: merged show by show, so one removed on a TV meanwhile stays.
        val agreed = nextUpDismissals(base).orEmpty()
        val there = nextUpDismissals(remote).orEmpty()
        val changed = settings.nextUpDismissals.orEmpty().filter { (id, entry) -> entry != agreed[id] }
        val writes = changed.filter { (id, entry) -> entry != there[id] }
        return SharedSettingsMerge(
            PendingNextUpDismissals(writes).applyTo(merged.blob),
            PendingNextUpDismissals(changed).applyTo(merged.base),
            changed = merged.changed || writes.isNotEmpty()
        )
    }

    private fun mergeEntries(remote: JsonObject?, settings: RemoteSharedSettings, base: JsonObject?): SharedSettingsMerge {
        val local = edits(settings)
        if (base == null) {
            return SharedSettingsMerge(withEntries(remote, local), withEntries(null, local), changed = local.isNotEmpty())
        }
        val baseFeatures = base[FEATURES] as? JsonObject
        val remoteFeatures = remote?.get(FEATURES) as? JsonObject
        val writes = mutableListOf<Edit>()
        val agreed = mutableListOf<Edit>()
        local.forEach { edit ->
            val (feature, key, value) = edit
            val baseEntry = entry(baseFeatures, feature, key)
            if (value == baseEntry) return@forEach
            val remoteEntry = entry(remoteFeatures, feature, key)
            // No badge packs here is "no key" when stored, but merges as an empty document, so a
            // pack the website added meanwhile isn't removed with the ones removed here.
            val mergeable = value ?: EMPTY_BADGE_RULES_ENTRY.takeIf { feature == STREAM_BADGES && key == BADGE_RULES_KEY }
            val written = if (mergeable != null && (feature to key) in JSON_DOCUMENT_KEYS && remoteEntry != null && remoteEntry != baseEntry) {
                val merged = mergeJsonDocument(baseEntry, mergeable, remoteEntry)
                if (merged == null) value else normalizedDocument(feature, key, merged)
            } else {
                value
            }
            // Nothing to remove when the website has no such key either.
            if (written == null && remoteEntry == null) {
                agreed += edit
                return@forEach
            }
            writes += Triple(feature, key, written)
            agreed += edit
        }
        return SharedSettingsMerge(withEntries(remote, writes), withEntries(base, agreed), changed = writes.isNotEmpty())
    }

    /**
     * Shared settings whose value is a whole JSON document in a string, merged field by field
     * when both sides changed them, as the TV does.
     */
    private val JSON_DOCUMENT_KEYS = setOf(PLAYER to "stream_ranking_rules", STREAM_BADGES to BADGE_RULES_KEY)

    /**
     * A merged document as it is stored: badge rules the merge left with no packs mean no key at
     * all, as on TV; anything else is kept as merged.
     */
    private fun normalizedDocument(feature: String, key: String, merged: JsonObject): JsonObject? {
        if (feature != STREAM_BADGES || key != BADGE_RULES_KEY) return merged
        val raw = (merged["value"] as? JsonPrimitive)?.contentOrNull ?: return merged
        val rules = runCatching { badgeJson.decodeFromString(StreamBadgeRules.serializer(), raw) }.getOrNull() ?: return merged
        return merged.takeIf { rules.normalized().hasImport }
    }

    private val EMPTY_BADGE_RULES_ENTRY: JsonObject = stringValue("""{"imports":[]}""")

    /**
     * [slice] (a new base) with its badge rules put back as [previous] had them, or taken out
     * when [previous] had none: while a badge change here is still on its way, the base must keep
     * the badge rules that change was made against, or the website's packs read in by a pull
     * would look removed here when the change is pushed.
     */
    fun withBadgeRulesOf(slice: JsonObject, previous: JsonObject?): JsonObject {
        val kept = entry(previous?.get(FEATURES) as? JsonObject, STREAM_BADGES, BADGE_RULES_KEY)
        return withEntries(slice, listOf(Triple(STREAM_BADGES, BADGE_RULES_KEY, kept)))
    }

    private fun entry(features: JsonObject?, feature: String, key: String): JsonObject? =
        (features?.get(feature) as? JsonObject)?.get(key) as? JsonObject

    /**
     * [local] and [remote] (`{"type":"string","value":"<json>"}`) merged against [base], which may
     * be absent; null when either isn't a JSON object in a string, so the caller writes [local].
     * The TV's `FetchWebsiteTvMappings.mergeJsonDocument`.
     */
    private fun mergeJsonDocument(base: JsonObject?, local: JsonObject, remote: JsonObject): JsonObject? {
        fun document(entry: JsonObject): JsonObject? {
            if ((entry["type"] as? JsonPrimitive)?.contentOrNull != "string") return null
            val raw = (entry["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        }
        val localDocument = document(local) ?: return null
        val remoteDocument = document(remote) ?: return null
        val baseDocument = if (base == null) null else document(base) ?: return null
        val merged = JsonThreeWayMerge.merge(baseDocument, localDocument, remoteDocument) ?: return null
        return buildJsonObject {
            local.forEach { (key, value) -> if (key != "value") put(key, value) }
            put("value", JsonPrimitive(merged.toString()))
        }
    }

    /**
     * The blob entries [settings] sets, as (feature, key, typed value): one per non-null field. A
     * null value removes the key (badge rules with no packs).
     */
    private fun edits(settings: RemoteSharedSettings): List<Edit> {
        val edits = mutableListOf<Edit>()
        fun set(feature: String, key: String, encoded: JsonObject?) {
            if (encoded != null) edits += Triple(feature, key, encoded)
        }
        set(THEME, "selected_theme", settings.theme?.let(::stringValue))
        set(LAYOUT, "continue_watching_enabled", settings.showContinueWatching?.let(::booleanValue))
        set(LAYOUT, "catalog_type_suffix_enabled", settings.showCatalogType?.let(::booleanValue))
        set(LAYOUT, "catalog_addon_name_enabled", settings.showAddonName?.let(::booleanValue))
        set(LAYOUT, "poster_labels_enabled", settings.showPosterLabels?.let(::booleanValue))
        set(LAYOUT, "discover_location", settings.discoverLocation?.let(::stringValue))
        set(PLAYER, "preferred_audio_language", settings.audioLanguage?.let(::stringValue))
        set(PLAYER, "subtitle_preferred_language", settings.subtitleLanguage?.let(::stringValue))
        set(PLAYER, "stream_ranking_rules", settings.rankingRules?.let {
            stringValue(rankingJson.encodeToString(StreamRankingRules.serializer(), it))
        })
        set(PLAYER, "stream_auto_play_next_episode_enabled", settings.autoplayNextEpisode?.let(::booleanValue))
        set(PLAYER, "auto_skip_segment_types", settings.autoSkipSegments?.let(::stringSetValue))
        set(PLAYER, AutoPlaySync.ALLOWED_ADDONS_KEY, settings.autoPlayAddons?.let(::stringSetValue))
        set(LAYOUT, "show_unaired_next_up", settings.showUnairedNextUp?.let(::booleanValue))
        set(LAYOUT, "next_up_from_furthest_episode", settings.nextUpFromFurthest?.let(::booleanValue))
        set(LAYOUT, "continue_watching_sort_mode", settings.continueWatchingSort?.let(::stringValue))
        settings.tmdbFlags?.forEach { (key, value) -> if (key in TMDB_FLAGS) set(TMDB, key, booleanValue(value)) }
        set(TMDB, "tmdb_language", settings.tmdbLanguage?.let(::stringValue))
        settings.mdblistFlags?.forEach { (key, value) -> if (key in MDBLIST_FLAGS) set(MDBLIST, key, booleanValue(value)) }
        set(MDBLIST, "mdblist_rating_order", settings.mdblistRatingOrder?.let(::stringValue))
        AppearanceExperienceSync.edits(settings).forEach { (feature, key, value) -> set(feature, key, value) }
        settings.playerExtras?.edits()?.forEach { (feature, key, encoded) -> set(feature, key, encoded) }
        settings.autoPlay?.forEach { (key, value) -> set(PLAYER, key, AutoPlaySync.encode(key, value)) }
        set(AutoPlaySync.QUEUE_FEATURE, AutoPlaySync.QUEUE_KEY, settings.episodeQueue?.let(AutoPlaySync::encodeQueue))
        settings.layoutValues?.forEach { (id, entry) ->
            if (id in com.fetch.desktop.data.LayoutSync.ids) {
                val (feature, key) = com.fetch.desktop.data.LayoutSync.split(id)
                set(feature, key, entry)
            }
        }
        // A null entry removes its key: a title brought back, or "Hide watched" off.
        settings.hiddenTitles?.forEach { (key, entry) -> edits += Triple(HiddenTitles.FEATURE, key, entry) }
        settings.trackingStrings?.forEach { (key, value) -> if (key in TRACKING_STRINGS) set(TRACKING, key, stringValue(value)) }
        settings.trackingInts?.forEach { (key, value) -> if (key in TRACKING_INTS) set(TRACKING, key, intValue(value)) }
        settings.trackingFlags?.forEach { (key, value) -> if (key in TRACKING_FLAGS) set(TRACKING, key, booleanValue(value)) }
        settings.streamBadges?.let { badges ->
            badges.rules?.let { rules -> edits += Triple(STREAM_BADGES, BADGE_RULES_KEY, badgeRulesValue(rules)) }
            set(STREAM_BADGES, "show_file_size_badges", badges.showFileSizeBadges?.let(::booleanValue))
            set(STREAM_BADGES, "show_addon_logo", badges.showAddonLogo?.let(::booleanValue))
            set(STREAM_BADGES, "stream_badge_placement", badges.placement?.let(::stringValue))
        }
        return edits
    }

    /** The entry for [rules]; null, no key at all, for "no badge packs", as the TV keeps it. */
    private fun badgeRulesValue(rules: StreamBadgeRules): JsonObject? =
        rules.normalized().takeIf { it.hasImport }?.let { stringValue(badgeJson.encodeToString(StreamBadgeRules.serializer(), it)) }

    /** [blob] (or a new one) with [edits] set (a null value removes the key), and everything else kept. */
    private fun withEntries(blob: JsonObject?, edits: List<Edit>): JsonObject {
        val base = blob ?: JsonObject(emptyMap())
        val features = (base[FEATURES] as? JsonObject).orEmpty().toMutableMap()
        edits.groupBy { it.first }.forEach { (feature, entries) ->
            val current = (features[feature] as? JsonObject).orEmpty().toMutableMap()
            entries.forEach { (_, key, encoded) -> if (encoded != null) current[key] = encoded else current.remove(key) }
            if (current.isNotEmpty() || feature in features) features[feature] = JsonObject(current)
        }
        return base.with(FEATURES, JsonObject(features))
    }

    /**
     * The parental limits in [blob], or null when it has none (written by a client that doesn't
     * sync them). As on TV, a rating this build doesn't know reads as the strictest one, so an
     * unreadable limit can't loosen anything, and "allow unrated" means nothing without a limit.
     */
    fun parentalLimits(blob: JsonObject?): RemoteParentalLimits? {
        val parental = blob?.get(PARENTAL) as? JsonObject ?: return null
        fun bool(key: String): Boolean? = (parental[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.booleanOrNull
        val rawRating = (parental["maxRating"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
        val level = rawRating?.let { CertificationLevel.fromName(it) ?: CertificationLevel.ALL_AGES }
        val allowUnrated = bool("allowUnrated") ?: true
        return RemoteParentalLimits(
            isKidsProfile = bool("isKidsProfile") ?: false,
            maxRating = level?.name,
            allowUnrated = level == null || allowUnrated,
        )
    }

    /**
     * [blob] (or a new one) with its `parental` limits set to [limits], everything else kept,
     * including keys of `parental` the desktop doesn't edit (the TV's `kidsRules`).
     */
    fun withParentalLimits(blob: JsonObject?, limits: RemoteParentalLimits): JsonObject {
        val base = blob ?: JsonObject(emptyMap())
        val existing = (base[PARENTAL] as? JsonObject).orEmpty()
        return base.with(PARENTAL, buildJsonObject {
            existing.forEach { (key, value) -> put(key, value) }
            put("isKidsProfile", limits.isKidsProfile)
            put("maxRating", limits.maxRating)
            put("allowUnrated", limits.allowUnrated)
        })
    }

    private fun JsonObject.with(key: String, value: JsonElement): JsonObject {
        val map = toMutableMap()
        if ("version" !in map) map["version"] = JsonPrimitive(1)
        map[key] = value
        return JsonObject(map)
    }

    private fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())

    private fun stringValue(value: String) = buildJsonObject { put("type", "string"); put("value", value) }

    private fun intValue(value: Int) = buildJsonObject { put("type", "int"); put("value", value) }

    private fun booleanValue(value: Boolean) = buildJsonObject { put("type", "boolean"); put("value", value) }

    /** Sorted, as the TV app writes them. */
    private fun stringSetValue(values: Set<String>) = buildJsonObject {
        put("type", "string_set")
        put("value", JsonArray(values.sorted().map { JsonPrimitive(it) }))
    }
}
