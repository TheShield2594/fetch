package com.fetch.tv.data.youtube

import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.sha256
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * SponsorBlock as every app asks it: by the first characters of the video id's SHA-256, so the
 * service doesn't learn which video is being watched; the matching video is picked out here. The
 * JVM apps' [SponsorBlockClient] and the Apple TV share this.
 */
object SponsorBlockApi {
    const val API_URL = "https://sponsor.ajay.app/api/skipSegments"
    const val HASH_PREFIX_LENGTH = 4

    /** What was asked before categories could be chosen; still the default. */
    val DEFAULT_CATEGORIES: List<String> =
        SponsorBlockCategory.entries.filter { it.defaultMode != SponsorBlockMode.OFF }.map { it.apiName }

    private val json = Json { ignoreUnknownKeys = true }

    /** The first characters of the video id's SHA-256, which SponsorBlock and DeArrow are asked by. */
    fun hashPrefixOf(videoId: String): String =
        sha256(videoId.encodeToByteArray()).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            .take(HASH_PREFIX_LENGTH)

    /** The request for [videoId]'s segments in [categories]. */
    fun url(videoId: String, categories: Collection<String>): String {
        val encodedCategories = formUrlEncode(categories.joinToString(",", "[", "]") { "\"$it\"" })
        val actionTypes = formUrlEncode("[\"skip\"]")
        return "$API_URL/${hashPrefixOf(videoId)}?categories=$encodedCategories&actionTypes=$actionTypes"
    }

    fun parseSegments(root: JsonElement, videoId: String): List<YouTubeSkipSegment> {
        val video = (root as? JsonArray)?.firstOrNull {
            ((it as? JsonObject)?.get("videoID") as? JsonPrimitive)?.contentOrNull == videoId
        } as? JsonObject ?: return emptyList()
        return (video["segments"] as? JsonArray).orEmpty().mapNotNull { element ->
            val segment = element as? JsonObject ?: return@mapNotNull null
            val actionType = (segment["actionType"] as? JsonPrimitive)?.contentOrNull
            if (actionType != null && actionType != "skip") return@mapNotNull null
            val bounds = segment["segment"] as? JsonArray ?: return@mapNotNull null
            val start = (bounds.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val end = (bounds.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            if (end <= start) return@mapNotNull null
            YouTubeSkipSegment(
                startMs = (start * 1000).toLong(),
                endMs = (end * 1000).toLong(),
                category = (segment["category"] as? JsonPrimitive)?.contentOrNull ?: "sponsor"
            )
        }.sortedBy { it.startMs }
    }

    /** [videoId]'s segments in [categories] over [http]; empty when there are none or they can't be read. */
    suspend fun segments(http: HttpTransport, videoId: String, categories: Collection<String> = DEFAULT_CATEGORIES): List<YouTubeSkipSegment> {
        if (categories.isEmpty()) return emptyList()
        return try {
            val answer = http.execute(HttpRequest.get(url(videoId, categories)))
            // 404 means no video with this prefix has segments.
            if (!answer.isSuccessful) emptyList() else parseSegments(json.parseToJsonElement(answer.body), videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
}
