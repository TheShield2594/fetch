package com.fetch.tv.data.anime

import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** What Simkl knows of an entry: its own id and type ("anime", "tv", "movies"), the anime ids, its TVDB season, its IMDb id. */
data class SimklAnimeEntryIds(
    val simklId: Long,
    val type: String,
    val mal: Long? = null,
    val anilist: Long? = null,
    val kitsu: Long? = null,
    val tvdbSeason: Int? = null,
    val imdb: String? = null
)

/** An anime entry's own episode [animeEpisode], and where TVDB (and so IMDb catalogs) put it. */
data class SimklAnimeEpisode(val animeEpisode: Int, val tvdbSeason: Int, val tvdbEpisode: Int)

/**
 * Simkl's public id lookups, as the Android TV's `SimklIdResolver` makes them, with only the
 * build's client id (no sign-in): which entry an id names, and an anime's episode mapping. The
 * Android TV finds the entry through Simkl's redirect; this asks `search/id`, which answers with
 * the same id in JSON (the Apple TV's transport follows redirects). Answers are kept for the
 * session; a failure is null or empty, and asked again next time.
 */
class SimklAnimeIds(
    private val http: HttpTransport,
    private val clientId: String,
    private val appVersion: String,
    baseUrl: String = "https://api.simkl.com/"
) {
    private val base = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
    private val ids = HashMap<String, SimklAnimeEntryIds?>()
    private val episodes = HashMap<Long, List<SimklAnimeEpisode>>()
    private val seasons = HashMap<Long, Map<Int, Long>>()

    val available: Boolean get() = clientId.isNotBlank()

    /** The entry [source] id [id] names ("imdb", "tt0388629"); [movie] narrows an IMDb id to films. */
    suspend fun entry(source: String, id: String, movie: Boolean = false): SimklAnimeEntryIds? {
        val key = "$source:$id:$movie"
        if (key in ids) return ids[key]
        if (!available) return null
        val hits = get("search/id", mapOf(source to id) + (if (movie) mapOf("type" to "movie") else emptyMap())) as? JsonArray ?: return null
        val hit = hits.firstNotNullOfOrNull { element ->
            val obj = element as? JsonObject ?: return@firstNotNullOfOrNull null
            val simkl = (obj["ids"] as? JsonObject)?.long("simkl") ?: return@firstNotNullOfOrNull null
            simkl to pathOf(obj.string("type"))
        }
        val found = hit?.let { (simkl, type) -> details(simkl, type) }
        // An answer with no entry is kept; a failed read isn't.
        if (found != null || hits.isEmpty()) ids[key] = found
        return found
    }

    /**
     * The entry that owns TVDB season [season] of the show IMDb id [imdb] names: the show's own
     * entry when it is that season's, else the sibling Simkl maps to it, else the show's entry.
     */
    suspend fun entryForImdbEpisode(imdb: String, season: Int): SimklAnimeEntryIds? {
        val base = entry("imdb", imdb) ?: return null
        if (base.type != "anime" || base.tvdbSeason == season) return base
        val sibling = seasonEntries(base.simklId)[season]
        if (sibling != null && sibling != base.simklId) details(sibling, base.type)?.let { return it }
        return base
    }

    /** The TVDB season and episode of anime [episode] of the entry [source] id [id] names. */
    suspend fun episodeTvdb(source: String, id: String, episode: Int): Pair<Int, Int>? {
        val entry = entry(source, id) ?: return null
        return episodeMapping(entry.simklId, entry.type).firstOrNull { it.animeEpisode == episode }?.let { it.tvdbSeason to it.tvdbEpisode }
    }

    /** How anime entry [simklId] numbers its episodes against TVDB's seasons. */
    suspend fun episodeMapping(simklId: Long, type: String = "anime"): List<SimklAnimeEpisode> {
        episodes[simklId]?.let { return it }
        if (!available) return emptyList()
        val list = get("$type/episodes/$simklId", emptyMap()) as? JsonArray ?: return emptyList()
        val mapping = list.mapNotNull { element ->
            val episode = element as? JsonObject ?: return@mapNotNull null
            val number = episode.int("episode")?.takeIf { it > 0 } ?: return@mapNotNull null
            val tvdb = episode["tvdb"] as? JsonObject ?: return@mapNotNull null
            val tvdbSeason = tvdb.int("season")?.takeIf { it > 0 } ?: return@mapNotNull null
            val tvdbEpisode = tvdb.int("episode")?.takeIf { it > 0 } ?: return@mapNotNull null
            SimklAnimeEpisode(number, tvdbSeason, tvdbEpisode)
        }
        episodes[simklId] = mapping
        return mapping
    }

    private suspend fun seasonEntries(simklId: Long): Map<Int, Long> {
        seasons[simklId]?.let { return it }
        val detail = get("anime/$simklId", mapOf("extended" to "full_anime_seasons")) as? JsonObject ?: return emptyMap()
        val mapped = (detail["mapped_tvdb_seasons"] as? JsonArray).orEmpty().mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val id = entry.long("simkl_id")?.takeIf { it > 0 } ?: return@mapNotNull null
            val season = entry.int("tvdb_season")?.takeIf { it > 0 } ?: return@mapNotNull null
            season to id
        }.toMap()
        seasons[simklId] = mapped
        return mapped
    }

    private suspend fun details(simklId: Long, type: String): SimklAnimeEntryIds? {
        val key = "simkl:$simklId"
        if (key in ids) return ids[key]
        val detail = get("$type/$simklId", mapOf("extended" to "full")) as? JsonObject ?: return null
        val known = detail["ids"] as? JsonObject
        return SimklAnimeEntryIds(
            simklId = simklId,
            type = type,
            mal = known?.idOf("mal"),
            anilist = known?.idOf("anilist"),
            kitsu = known?.idOf("kitsu"),
            tvdbSeason = detail.int("season")?.takeIf { it > 0 },
            imdb = known?.string("imdb")?.trim()?.takeIf { it.startsWith("tt") }
        ).also { ids[key] = it }
    }

    private suspend fun get(path: String, query: Map<String, String>): JsonElement? {
        val params = query + mapOf("client_id" to clientId, "app-name" to "fetch", "app-version" to appVersion)
        val url = base + path + "?" + params.entries.joinToString("&") { (k, v) -> formUrlEncode(k) + "=" + formUrlEncode(v) }
        return try {
            val response = http.execute(
                HttpRequest("GET", url, mapOf("Accept" to "application/json", "simkl-api-key" to clientId, "User-Agent" to "Fetch/$appVersion"))
            )
            if (!response.isSuccessful) null else json.parseToJsonElement(response.body.ifBlank { "null" })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        /** search/id's type as the path its details are read at. */
        fun pathOf(type: String?): String = when (type?.lowercase()) {
            "movie", "movies" -> "movies"
            "anime" -> "anime"
            else -> "tv"
        }
    }
}

private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
private fun JsonObject.string(key: String): String? = primitive(key)?.contentOrNull
private fun JsonObject.long(key: String): Long? = primitive(key)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }
private fun JsonObject.int(key: String): Int? = primitive(key)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }

/** Simkl gives anime ids as strings or numbers; blank and zero are none. */
private fun JsonObject.idOf(key: String): Long? = long(key)?.takeIf { it > 0 }
