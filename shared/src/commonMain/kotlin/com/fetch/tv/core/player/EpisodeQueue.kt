package com.fetch.tv.core.player

import com.fetch.tv.data.history.episodeTag
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** How an item got into the queue (the Android TV's `QueueItemOrigin`). */
@Serializable
enum class EpisodeQueueOrigin {
    /** Put there by next-episode autoplay; replaced when autoplay moves on. */
    AUTOPLAY,
    /** Added by hand. */
    MANUAL
}

/**
 * One title or episode waiting to play: the Android TV's `QueueItem`, in the same JSON so the
 * queue syncs between devices (`episode_queue.items` in the profile's settings).
 */
@Serializable
data class EpisodeQueueItem(
    val contentId: String,
    val contentType: String,
    val videoId: String,
    val name: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val origin: EpisodeQueueOrigin = EpisodeQueueOrigin.MANUAL,
    val addedAtMs: Long = 0L
) {
    /** "S2 E5 · The Title" for an episode, null for a movie. */
    val subtitle: String?
        get() = if (season == null && episode == null) null
        else listOfNotNull(episodeTag(season, episode), episodeTitle?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { null }
}

/**
 * The Android TV's queue rules (`EpisodeQueueStore`), as pure functions over the list, and its
 * place in the profile's synced settings. The desktop keeps its own copy (`PlaybackQueue`).
 */
object EpisodeQueue {
    const val MAX_ITEMS = 100
    const val FEATURE = "episode_queue"
    const val KEY = "items"

    /** Adds [item] at the end unless that video is queued; adding by hand keeps an autoplay pick but stops it being replaced. */
    fun added(queue: List<EpisodeQueueItem>, item: EpisodeQueueItem): List<EpisodeQueueItem> {
        val existing = queue.firstOrNull { it.videoId == item.videoId }
        return when {
            existing == null -> (queue + item).take(MAX_ITEMS)
            existing.origin == EpisodeQueueOrigin.AUTOPLAY && item.origin == EpisodeQueueOrigin.MANUAL ->
                queue.map { if (it.videoId == item.videoId) it.copy(origin = EpisodeQueueOrigin.MANUAL) else it }
            else -> queue
        }
    }

    fun removed(queue: List<EpisodeQueueItem>, videoId: String): List<EpisodeQueueItem> = queue.filterNot { it.videoId == videoId }

    /** One place up (sooner) or down. */
    fun moved(queue: List<EpisodeQueueItem>, videoId: String, up: Boolean): List<EpisodeQueueItem> {
        val index = queue.indexOfFirst { it.videoId == videoId }
        if (index < 0) return queue
        val target = if (up) index - 1 else index + 1
        if (target !in queue.indices) return queue
        return queue.toMutableList().apply { add(target, removeAt(index)) }
    }

    /** Undo: [item] back where it was. */
    fun restored(queue: List<EpisodeQueueItem>, item: EpisodeQueueItem, index: Int): List<EpisodeQueueItem> {
        if (queue.any { it.videoId == item.videoId }) return queue
        return queue.toMutableList().apply { add(index.coerceIn(0, size), item) }.take(MAX_ITEMS)
    }

    /** The episode autoplay will play next goes first, replacing its older pick for the same show. */
    fun seeded(queue: List<EpisodeQueueItem>, item: EpisodeQueueItem): List<EpisodeQueueItem> {
        if (queue.any { it.videoId == item.videoId }) return queue
        val seed = item.copy(origin = EpisodeQueueOrigin.AUTOPLAY)
        return (listOf(seed) + queue.filterNot { it.origin == EpisodeQueueOrigin.AUTOPLAY && it.contentId == item.contentId }).take(MAX_ITEMS)
    }

    /** What plays after the video on now. */
    fun upcoming(queue: List<EpisodeQueueItem>, currentVideoId: String?): List<EpisodeQueueItem> = queue.filterNot { it.videoId == currentVideoId }

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val listSerializer = ListSerializer(EpisodeQueueItem.serializer())

    /** The Android TV's stored form: one JSON array. */
    fun encode(items: List<EpisodeQueueItem>): String = json.encodeToString(listSerializer, items)

    /** Reads the Android TV's JSON; entries without an id are dropped, and each video appears once. */
    fun decode(raw: String?): List<EpisodeQueueItem> {
        if (raw.isNullOrBlank()) return emptyList()
        val parsed = runCatching { json.decodeFromString(ListSerializer(LenientItem.serializer()), raw) }.getOrNull() ?: return emptyList()
        return parsed.mapNotNull { it.toItem() }.distinctBy { it.videoId }
    }

    /** The queue in the profile's synced [settings] (`features.episode_queue.items`). */
    fun from(settings: JsonObject): List<EpisodeQueueItem> {
        val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        return decode(((feature?.get(KEY) as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull)
    }

    /** [settings] with [items] as the queue, stored as the Android TV stores it. */
    fun with(settings: JsonObject, items: List<EpisodeQueueItem>): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val feature = features[FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val edited = JsonObject(feature + (KEY to buildJsonObject { put("type", "string"); put("value", encode(items)) }))
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to edited))))
    }

    /** Every field optional, so one odd entry doesn't lose the rest. */
    @Serializable
    private data class LenientItem(
        val contentId: String? = null,
        val contentType: String? = null,
        val videoId: String? = null,
        val name: String? = null,
        val season: Int? = null,
        val episode: Int? = null,
        val episodeTitle: String? = null,
        val poster: String? = null,
        val backdrop: String? = null,
        val logo: String? = null,
        val origin: String? = null,
        val addedAtMs: Long? = null
    ) {
        fun toItem(): EpisodeQueueItem? {
            val id = contentId?.takeIf { it.isNotBlank() } ?: return null
            val video = videoId?.takeIf { it.isNotBlank() } ?: return null
            return EpisodeQueueItem(
                contentId = id,
                contentType = contentType.orEmpty(),
                videoId = video,
                name = name.orEmpty(),
                season = season,
                episode = episode,
                episodeTitle = episodeTitle?.takeIf { it.isNotBlank() },
                poster = poster?.takeIf { it.isNotBlank() },
                backdrop = backdrop?.takeIf { it.isNotBlank() },
                logo = logo?.takeIf { it.isNotBlank() },
                origin = EpisodeQueueOrigin.entries.firstOrNull { it.name == origin } ?: EpisodeQueueOrigin.MANUAL,
                addedAtMs = addedAtMs ?: 0L
            )
        }
    }
}
