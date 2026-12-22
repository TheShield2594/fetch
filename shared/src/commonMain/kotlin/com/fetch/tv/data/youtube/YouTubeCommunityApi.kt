package com.fetch.tv.data.youtube

import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

private val communityApiJson = Json { ignoreUnknownKeys = true }

/**
 * DeArrow as every app asks it: by the hash prefix of the video id, like [SponsorBlockApi]. The
 * JVM apps' DeArrowClient and the Apple TV share this.
 */
object DeArrowApi {
    const val BRANDING_URL = "https://sponsor.ajay.app/api/branding"
    const val THUMBNAIL_URL = "https://dearrow-thumb.ajay.app/api/v1/getThumbnail"

    fun url(videoId: String): String = "$BRANDING_URL/${SponsorBlockApi.hashPrefixOf(videoId)}"

    /**
     * The video's entry from a branding response: the top title and thumbnail that aren't the
     * originals and that voters haven't sunk (a locked one always counts), as DeArrow's own
     * extension picks them.
     */
    fun parseBranding(root: JsonElement, videoId: String): YouTubeBranding? {
        val video = (root as? JsonObject)?.get(videoId) as? JsonObject ?: return null
        fun JsonObject.trusted(): Boolean {
            val original = (this["original"] as? JsonPrimitive)?.booleanOrNull == true
            val locked = (this["locked"] as? JsonPrimitive)?.booleanOrNull == true
            val votes = (this["votes"] as? JsonPrimitive)?.intOrNull ?: 0
            return !original && (locked || votes >= 0)
        }
        val title = (video["titles"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.trusted() }
            ?.let { (it["title"] as? JsonPrimitive)?.contentOrNull }
            // A leading ">" asks for the title as written, without DeArrow's case formatting.
            ?.removePrefix(">")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val time = (video["thumbnails"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.trusted() }
            ?.let { (it["timestamp"] as? JsonPrimitive)?.doubleOrNull }
        val thumbnail = time?.let { "$THUMBNAIL_URL?videoID=${formUrlEncode(videoId)}&time=$it" }
        if (title == null && thumbnail == null) return null
        return YouTubeBranding(title, thumbnail)
    }

    /** [videoId]'s branding over [http], null when DeArrow has none. Throws when it can't be read. */
    suspend fun branding(http: HttpTransport, videoId: String): YouTubeBranding? {
        val answer = http.execute(HttpRequest.get(url(videoId)))
        // 404 means no video with this prefix has branding.
        if (answer.code == 404) return null
        if (!answer.isSuccessful) error("DeArrow returned ${answer.code}")
        return parseBranding(communityApiJson.parseToJsonElement(answer.body), videoId)
    }
}

/**
 * Return YouTube Dislike as every app asks it. Its API takes the video id, so it is only asked
 * when the profile turned it on. The JVM apps' ReturnYouTubeDislikeClient and the Apple TV share this.
 */
object ReturnYouTubeDislikeApi {
    const val VOTES_URL = "https://returnyoutubedislikeapi.com/votes"

    fun url(videoId: String): String = "$VOTES_URL?videoId=${formUrlEncode(videoId)}"

    fun parseVotes(root: JsonElement): YouTubeVoteCounts? {
        val obj = root as? JsonObject ?: return null
        val likes = (obj["likes"] as? JsonPrimitive)?.longOrNull ?: return null
        val dislikes = (obj["dislikes"] as? JsonPrimitive)?.longOrNull ?: return null
        return YouTubeVoteCounts(likes = likes, dislikes = dislikes)
    }

    /** [videoId]'s counts over [http]; null when they can't be read. */
    suspend fun votes(http: HttpTransport, videoId: String): YouTubeVoteCounts? =
        try {
            http.execute(HttpRequest.get(url(videoId))).takeIf { it.isSuccessful }
                ?.let { parseVotes(communityApiJson.parseToJsonElement(it.body)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}
