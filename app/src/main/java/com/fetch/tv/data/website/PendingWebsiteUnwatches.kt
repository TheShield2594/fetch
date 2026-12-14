package com.fetch.tv.data.website

import java.util.concurrent.ConcurrentHashMap

/** A title unmarked on this TV, kept off slot [slot]'s watched marks until the website has it unmarked too. */
data class PendingWebsiteUnwatch(
    val slot: Int,
    val target: FetchWebsiteTarget,
    val removedAtMs: Long,
    val expiresAtMs: Long
)

/**
 * Titles this TV unmarked whose unmark the website may not have yet (#1523): it failed and waits
 * in the scrobble outbox, which holds it here again on each retry. The counterpart of
 * [PendingWebsiteWatches]. Each read keeps these off what it got until the website no longer
 * shows the title, shows a watch made after the unmark (it was marked again elsewhere), or
 * [ttlMs] passes without the outbox holding it again.
 */
class PendingWebsiteUnwatches(
    private val ttlMs: Long = PendingWebsiteWatches.DEFAULT_TTL_MS,
    private val clockSkewMs: Long = PendingWebsiteWatches.DEFAULT_CLOCK_SKEW_MS
) {
    private val pending = ConcurrentHashMap<String, PendingWebsiteUnwatch>()

    fun add(slot: Int, target: FetchWebsiteTarget, removedAtMs: Long, nowMs: Long): PendingWebsiteUnwatch {
        val unwatch = PendingWebsiteUnwatch(slot, target, removedAtMs, nowMs + ttlMs)
        pending[key(slot, target)] = unwatch
        return unwatch
    }

    fun clear(slot: Int, targets: Collection<FetchWebsiteTarget>) {
        targets.forEach { target -> pending.remove(key(slot, target)) }
    }

    /** [read] without the titles still unmarked here; those the website has unmarked, or that expired, are dropped. */
    fun applyTo(read: FetchWebsiteTrackingSnapshot, nowMs: Long): FetchWebsiteTrackingSnapshot {
        val kept = mutableListOf<FetchWebsiteTarget>()
        pending.forEach { (key, unwatch) ->
            when {
                unwatch.expiresAtMs <= nowMs -> pending.remove(key, unwatch)
                unwatch.slot != read.slot -> Unit
                read.settles(unwatch) -> pending.remove(key, unwatch)
                else -> kept += unwatch.target
            }
        }
        return if (kept.isEmpty()) read else read.withoutWatched(kept)
    }

    /** Whether the website has caught up: the title isn't watched there, or was watched again after the unmark. */
    private fun FetchWebsiteTrackingSnapshot.settles(unwatch: PendingWebsiteUnwatch): Boolean {
        val target = unwatch.target
        val latest = if (target.season == null || target.episode == null) {
            watchState.movies.filter { it.imdbId.equals(target.contentId, ignoreCase = true) }.map { it.watchedAt }
        } else {
            watchState.episodes.filter {
                it.imdbId.equals(target.contentId, ignoreCase = true) && it.season == target.season && it.episode == target.episode
            }.map { it.watchedAt }
        }.maxOfOrNull(::fetchWebsiteTimestamp) ?: return true
        return latest > unwatch.removedAtMs + clockSkewMs
    }

    private fun key(slot: Int, target: FetchWebsiteTarget) =
        "$slot|${target.contentId.lowercase()}|${target.season ?: -1}|${target.episode ?: -1}"
}
