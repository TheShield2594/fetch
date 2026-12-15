package com.fetch.tv.data.website

import com.fetch.tv.core.util.epochMillisToIsoInstant
import java.util.concurrent.ConcurrentHashMap

/** A title finished on this TV, shown as watched on slot [slot] until the website shows it too. */
data class PendingWebsiteWatch(
    val slot: Int,
    val target: FetchWebsiteTarget,
    val watchedAtMs: Long,
    val name: String?,
    val poster: String?,
    val expiresAtMs: Long
)

/**
 * Titles this TV finished whose watch the website may not have recorded yet, by slot and title.
 *
 * The player's stop scrobble records the watch, but a read that lands before it (the minute's
 * poll, a retry after a conflict) would take the watched mark back off screen, and with it Next
 * Up's step to the following episode, until the read after. Each read keeps these on top of what
 * it got until the website shows the watch, or [ttlMs] passes: longer than the scrobble outbox
 * takes to try a failed stop again (15 minutes), and the TV's outbox adds the watch again on each
 * try (#1523), so a play kept there stays watched on screen until it lands; a watch the website
 * never takes is gone from this TV's next read once the outbox gives up on it.
 */
class PendingWebsiteWatches(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockSkewMs: Long = DEFAULT_CLOCK_SKEW_MS
) {
    private val pending = ConcurrentHashMap<String, PendingWebsiteWatch>()

    fun add(slot: Int, target: FetchWebsiteTarget, watchedAtMs: Long, name: String?, poster: String?, nowMs: Long): PendingWebsiteWatch {
        val watch = PendingWebsiteWatch(slot, target, watchedAtMs, name, poster, nowMs + ttlMs)
        pending[key(slot, target)] = watch
        return watch
    }

    fun clear(slot: Int, targets: Collection<FetchWebsiteTarget>) {
        targets.forEach { target -> pending.remove(key(slot, target)) }
    }

    /** [read] with the watches it doesn't show yet put back; those it shows, or that expired, are dropped. */
    fun applyTo(read: FetchWebsiteTrackingSnapshot, nowMs: Long): FetchWebsiteTrackingSnapshot {
        var result = read
        pending.forEach { (key, watch) ->
            when {
                watch.expiresAtMs <= nowMs -> pending.remove(key, watch)
                watch.slot != read.slot -> Unit
                read.shows(watch) -> pending.remove(key, watch)
                else -> result = result.withPendingWatch(watch)
            }
        }
        return result
    }

    /** Whether the website has this watch: the title, at or after it was finished here, give or take [clockSkewMs]. */
    private fun FetchWebsiteTrackingSnapshot.shows(watch: PendingWebsiteWatch): Boolean {
        val target = watch.target
        val earliest = watch.watchedAtMs - clockSkewMs
        return if (target.season == null || target.episode == null) {
            watchState.movies.any { it.imdbId.equals(target.contentId, ignoreCase = true) && fetchWebsiteTimestamp(it.watchedAt) >= earliest }
        } else {
            watchState.episodes.any {
                it.imdbId.equals(target.contentId, ignoreCase = true) && it.season == target.season &&
                    it.episode == target.episode && fetchWebsiteTimestamp(it.watchedAt) >= earliest
            }
        }
    }

    private fun key(slot: Int, target: FetchWebsiteTarget) =
        "$slot|${target.contentId.lowercase()}|${target.season ?: -1}|${target.episode ?: -1}"

    companion object {
        const val DEFAULT_TTL_MS = 20L * 60 * 1000

        /** How far the website's clock may trail this TV's and still count as recording this watch. */
        const val DEFAULT_CLOCK_SKEW_MS = 10L * 60_000L
    }
}

fun FetchWebsiteTrackingSnapshot.withPendingWatch(watch: PendingWebsiteWatch): FetchWebsiteTrackingSnapshot =
    withWatchedTargets(
        listOf(
            WatchedTargetEdit(
                target = watch.target,
                watchedAt = epochMillisToIsoInstant(watch.watchedAtMs),
                name = watch.name,
                poster = watch.poster
            )
        )
    )
