package com.fetch.tv.core.home

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The last Best match found for one video, kept so Home can tell, without asking any addon,
 * which titles will start at once: the Android TV's `CachedBestMatch`.
 */
@Serializable
data class BestMatchPick(
    /** Picture, HDR, sound, size, most important first ("4K", "DV", "Atmos"). */
    val labels: List<String> = emptyList(),
    /** On a debrid service already, so it starts without waiting. */
    val isCached: Boolean = false,
    val savedAtMs: Long = 0L
)

/**
 * The rules behind Home's ready dot and "Ready tonight" row, from the Android TV's
 * `ReadyTonight.kt` and `BestMatchCacheDataStore.kt`: a video is ready while its Best match is a
 * debrid-cached copy confirmed in the last day. A background check asks the addons about a few
 * Continue Watching titles, then watchlist movies, so their picks stay fresh.
 */
object ReadyRules {
    /** A pick confirmed this recently is shown as is: [isReady] holds for a cached one. */
    const val READY_WINDOW_MS = 24L * 60L * 60L * 1000L

    /** An unchanged pick is saved again at most this often, only to record that it was checked again. */
    const val RECHECK_TOUCH_MS = 60L * 60L * 1000L

    /** How long a title waits between background checks, whether or not the last one found a pick. */
    const val CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    /** How long Continue Watching must stay unchanged before a background check starts. */
    const val CHECK_SETTLE_MS = 5_000L

    /** The most titles one Home load checks in the background. */
    const val CHECK_MAX_TITLES = 6

    /** How long one background lookup may take: a slow addon isn't waited for. */
    const val LOOKUP_TIMEOUT_MS = 60_000L

    /** How many watchlist movies, newest first, Ready tonight considers. */
    const val WATCHLIST_MAX_MOVIES = 20

    /** How often Home reads readiness again, so a pick past its window loses its dot. */
    const val REFRESH_MS = 30L * 60L * 1000L

    /** How long a title page stays open before it asks the addons what Play would start (the Android TV's DWELL_MS). */
    const val PREVIEW_DWELL_MS = 8_000L

    /** How long Play keeps focus before the title page asks anyway (the Android TV's PLAY_HOLD_MS). */
    const val PREVIEW_PLAY_HOLD_MS = 3_000L

    /** The key a pick is kept under: the type (lowercase) and the video id. */
    fun key(type: String, videoId: String): String = "${type.lowercase()}|$videoId"

    /** True when [pick] was confirmed in the last [READY_WINDOW_MS]. */
    fun isFresh(pick: BestMatchPick, nowMs: Long): Boolean = nowMs - pick.savedAtMs in 0..READY_WINDOW_MS

    /** True when [pick] is cached on a debrid service and fresh, so Play starts it at once. */
    fun isReady(pick: BestMatchPick, nowMs: Long): Boolean = pick.isCached && isFresh(pick, nowMs)

    /** The keys of every pick that is ready now. */
    fun readyKeys(picks: Map<String, BestMatchPick>, nowMs: Long): Set<String> =
        picks.filterValues { isReady(it, nowMs) }.keys

    /**
     * [current] after saving [pick] under [key], or null when nothing needs writing: the pick is
     * unchanged and was confirmed less than [RECHECK_TOUCH_MS] ago. An unchanged pick older than
     * that is saved again so its time records the latest check, which [isReady] reads.
     */
    fun merge(current: Map<String, BestMatchPick>, key: String, pick: BestMatchPick): Map<String, BestMatchPick>? {
        val existing = current[key]
        val unchanged = existing != null && existing.labels == pick.labels && existing.isCached == pick.isCached
        // A pick saved "in the future" (the clock was set back) is replaced, not kept: it wouldn't read as fresh.
        if (unchanged && pick.savedAtMs - existing!!.savedAtMs in 0 until RECHECK_TOUCH_MS) return null
        return current + (key to pick)
    }

    /** What a background check asks the addons about. */
    data class Request(val key: String, val type: String, val videoId: String)

    /**
     * The [requests] (Continue Watching first, then the watchlist) a background check should ask
     * about now: those with no pick confirmed and no attempt made in the last
     * [CHECK_INTERVAL_MS], at most [max]. [lastAttemptMs] holds when each key was last asked
     * about, found or not.
     */
    fun candidates(
        requests: List<Request>,
        picks: Map<String, BestMatchPick>,
        lastAttemptMs: Map<String, Long>,
        nowMs: Long,
        max: Int = CHECK_MAX_TITLES
    ): List<Request> = requests.asSequence()
        .distinctBy { it.key }
        .filter { request ->
            val confirmedRecently = picks[request.key]?.let { nowMs - it.savedAtMs in 0 until CHECK_INTERVAL_MS } == true
            val askedRecently = lastAttemptMs[request.key]?.let { nowMs - it in 0 until CHECK_INTERVAL_MS } == true
            !confirmedRecently && !askedRecently
        }
        .take(max)
        .toList()

    /**
     * The Ready tonight row: the watchlist movies (newest first) whose Best match is ready,
     * leaving out those already in Continue Watching ([exceptKeys]), where the dot marks them.
     */
    fun <T> readyTonight(movies: List<T>, movieKey: (T) -> String, readyKeys: Set<String>, exceptKeys: Set<String>): List<T> =
        movies.filter { movieKey(it).let { key -> key in readyKeys && key !in exceptKeys } }

    /** The picks as kept on the device, with the profile they belong to ([owner]). */
    @Serializable
    private data class Saved(val owner: String, val picks: Map<String, BestMatchPick> = emptyMap())

    private val json = Json { ignoreUnknownKeys = true }

    /** [picks] as [owner]'s (the website profile's id, or a name for a profile only on this device). */
    fun encode(picks: Map<String, BestMatchPick>, owner: String): String = json.encodeToString(Saved.serializer(), Saved(owner, picks))

    /**
     * The picks in [raw] when they are [owner]'s; none when they belong to another profile (one
     * the website replaced in the same place), are missing or can't be read.
     */
    fun decode(raw: String?, owner: String): Map<String, BestMatchPick> {
        if (raw.isNullOrBlank()) return emptyMap()
        val saved = runCatching { json.decodeFromString(Saved.serializer(), raw) }.getOrNull() ?: return emptyMap()
        return if (saved.owner == owner) saved.picks else emptyMap()
    }
}
