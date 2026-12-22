package com.fetch.tv.data.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest

// The community services both apps' YouTube players use: SponsorBlock, DeArrow and Return YouTube
// Dislike. Each takes the app's HTTP client and an optional [log] for failures, which never throw.

private val communityJson = Json { ignoreUnknownKeys = true }

/**
 * The parts of a video SponsorBlock users marked (sponsors, self-promotion, subscribe reminders…),
 * so playback can skip them, as SmartTube does (block/SponsorBlockService). It asks by the first
 * characters of the video id's hash, not the id, so SponsorBlock doesn't learn which video is being
 * watched; the matching video is picked out here.
 */
class SponsorBlockClient(
    private val http: OkHttpClient,
    private val log: (String) -> Unit = {}
) {
    companion object {
        const val API_URL = "https://sponsor.ajay.app/api/skipSegments"
        const val HASH_PREFIX_LENGTH = 4

        /** What was asked before categories could be chosen; still the default. */
        val DEFAULT_CATEGORIES: List<String> =
            SponsorBlockCategory.entries.filter { it.defaultMode != SponsorBlockMode.OFF }.map { it.apiName }

        /** The first characters of the video id's SHA-256, which SponsorBlock and DeArrow are asked by. */
        fun hashPrefixOf(videoId: String): String = SponsorBlockApi.hashPrefixOf(videoId)

        fun parseSegments(root: JsonElement, videoId: String): List<YouTubeSkipSegment> = SponsorBlockApi.parseSegments(root, videoId)
    }

    /** The segments of [videoId] in [categories] (SponsorBlock's names); empty when there are none or it can't be read. */
    suspend fun segments(videoId: String, categories: Collection<String> = DEFAULT_CATEGORIES): List<YouTubeSkipSegment> =
        withContext(Dispatchers.IO) {
            if (categories.isEmpty()) return@withContext emptyList()
            runCatching {
                val encodedCategories = URLEncoder.encode(categories.joinToString(",", "[", "]") { "\"$it\"" }, "UTF-8")
                val actionTypes = URLEncoder.encode("[\"skip\"]", "UTF-8")
                val request = Request.Builder()
                    .url("$API_URL/${hashPrefixOf(videoId)}?categories=$encodedCategories&actionTypes=$actionTypes")
                    .get()
                    .build()
                http.newCall(request).execute().use { response ->
                    // 404 means no video with this prefix has segments.
                    if (response.code == 404) return@runCatching emptyList()
                    if (!response.isSuccessful) error("SponsorBlock returned ${response.code}")
                    parseSegments(communityJson.parseToJsonElement(response.body?.string().orEmpty()), videoId)
                }
            }.onFailure { log("No SponsorBlock segments for $videoId: ${it.message}") }
                .getOrDefault(emptyList())
        }
}

/**
 * The titles and thumbnails DeArrow users wrote for videos, in place of clickbait. Made by
 * SponsorBlock's author, and asked the same private way: by the hash prefix of the video id.
 */
class DeArrowClient(
    private val http: OkHttpClient,
    private val log: (String) -> Unit = {}
) {
    companion object {
        const val BRANDING_URL = DeArrowApi.BRANDING_URL
        const val THUMBNAIL_URL = DeArrowApi.THUMBNAIL_URL
        const val MAX_PARALLEL = 6
        const val CACHE_SIZE = 500

        /** The video's entry from a branding response, as [DeArrowApi.parseBranding] picks it. */
        fun parseBranding(root: JsonElement, videoId: String): YouTubeBranding? = DeArrowApi.parseBranding(root, videoId)
    }

    private val noBranding = YouTubeBranding(null, null)
    private val cache = object : LinkedHashMap<String, YouTubeBranding>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, YouTubeBranding>?) = size > CACHE_SIZE
    }

    private fun cached(id: String): YouTubeBranding? = synchronized(cache) { cache[id] }

    /** Branding for each of [videoIds] that has any; the rest are left out. */
    suspend fun branding(videoIds: Collection<String>): Map<String, YouTubeBranding> = withContext(Dispatchers.IO) {
        val limit = Semaphore(MAX_PARALLEL)
        coroutineScope {
            videoIds.distinct().map { id -> async { id to (cached(id) ?: limit.withPermit { fetch(id) }) } }.awaitAll()
        }.filter { (_, branding) -> branding != noBranding }.toMap()
    }

    private fun fetch(videoId: String): YouTubeBranding {
        val branding = runCatching {
            val request = Request.Builder().url("$BRANDING_URL/${SponsorBlockClient.hashPrefixOf(videoId)}").get().build()
            http.newCall(request).execute().use { response ->
                if (response.code == 404) return@runCatching noBranding
                if (!response.isSuccessful) error("DeArrow returned ${response.code}")
                parseBranding(communityJson.parseToJsonElement(response.body?.string().orEmpty()), videoId) ?: noBranding
            }
        }.onFailure { log("No DeArrow branding for $videoId: ${it.message}") }
            // A failure isn't cached, so the video is asked again next time.
            .getOrElse { return noBranding }
        synchronized(cache) { cache[videoId] = branding }
        return branding
    }
}

/**
 * Like and dislike counts from Return YouTube Dislike, which estimates the dislikes YouTube hides
 * from its archive and its users' votes. Its API takes the video id; it's only asked when the
 * profile turned it on.
 */
class ReturnYouTubeDislikeClient(
    private val http: OkHttpClient,
    private val log: (String) -> Unit = {}
) {
    companion object {
        const val VOTES_URL = ReturnYouTubeDislikeApi.VOTES_URL

        fun parseVotes(root: JsonElement): YouTubeVoteCounts? = ReturnYouTubeDislikeApi.parseVotes(root)
    }

    suspend fun votes(videoId: String): YouTubeVoteCounts? = withContext(Dispatchers.IO) {
        runCatching {
            val url = VOTES_URL.toHttpUrl().newBuilder().addQueryParameter("videoId", videoId).build()
            http.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (!response.isSuccessful) error("Return YouTube Dislike returned ${response.code}")
                parseVotes(communityJson.parseToJsonElement(response.body?.string().orEmpty()))
            }
        }.onFailure { log("No vote counts for $videoId: ${it.message}") }.getOrNull()
    }
}
