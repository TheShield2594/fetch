package com.fetch.tv.kit

import com.fetch.tv.data.tracking.TrackingTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * One of the open profile's lists on a service, and whether the title asked about is on it.
 * [key] is the service's own id for it: [id] as text for Trakt and MDBList, the list's id on the
 * Fetch website (where [id] only tells the lists apart).
 */
class ListChoice(val id: Long, val name: String, val contains: Boolean, val key: String = id.toString())

/** Where a title is on the open profile's service (Trakt, MDBList): its watchlist, and each of its lists. */
class ListMembership(val watchlisted: Boolean, val lists: List<ListChoice>)

/**
 * The open profile's watchlist and lists on a service ([S]), as last read, for Home's rows and
 * the detail page's buttons: read at most every five minutes (a read that failed, once a minute,
 * failing again until then), one read at a time for a connection, and edited in place by changes
 * made here so they show without reading again. What was read for one connection or profile is
 * never shown for another.
 */
internal class ShelfKeeper<S : Any>(
    private val scope: CoroutineScope,
    private val link: AccountLink<*>,
    private val now: () -> Long,
    private val slot: () -> Int,
    private val generation: () -> Int,
    private val read: suspend (TrackingTokens) -> S
) {
    /** The shelf as last read, or a read that failed (null). */
    private class Cache<S>(val at: Long, val connection: Int, val generation: Int, val shelf: S?)

    /** A read under way, which callers for the same connection share. */
    private class Read<S>(val connection: Int, val generation: Int, val edits: Int) {
        lateinit var answer: Deferred<Result<S?>>
    }

    private var cache: Cache<S>? = null
    private var pending: Read<S>? = null

    /** Bumped by every change made here, so a read begun before it isn't kept. */
    private var edits = 0

    private val notConnected get() = "Connect ${link.service} in Settings first"

    /** Another profile opened, or the service was disconnected: nothing read is kept. */
    fun clear() {
        cache = null
        pending = null
    }

    /**
     * The shelf: as last read unless [force] or five minutes old, else read now, sharing a read
     * already under way. Null while the profile isn't connected, or when it was connected to
     * another account (or another profile opened) as it was read.
     */
    suspend fun get(force: Boolean): S? {
        val slot = slot()
        if (link.account(slot) == null) return null
        val connection = link.revision(slot)
        val generation = generation()
        if (!force) {
            cache?.takeIf { it.connection == connection && it.generation == generation }?.let { cached ->
                val age = now() - cached.at
                if (cached.shelf != null && age < FetchKit.TRACKER_PULL_INTERVAL_MS) return cached.shelf
                if (cached.shelf == null && age < FetchKit.SHELF_RETRY_MS) error("${link.service} couldn't be reached. Try again in a minute.")
            }
        }
        val running = pending?.takeIf { it.connection == connection && it.generation == generation && it.edits == edits }
            ?: Read<S>(connection, generation, edits).also { read ->
                pending = read
                read.answer = scope.async { readFor(slot, read) }
            }
        val shelf = running.answer.await().getOrThrow() ?: return null
        // Changed here while it was read: what was read is older than what shows.
        return cache?.takeIf { it.connection == connection && it.generation == generation }?.shelf ?: shelf
    }

    /** Membership needs the shelf: null reads as not connected. */
    suspend fun require(): S = get(force = false) ?: error(notConnected)

    /** Reads the shelf for [running] and keeps it, unless the connection, profile or shelf changed meanwhile. */
    private suspend fun readFor(slot: Int, running: Read<S>): Result<S?> {
        val result = try {
            Result.success(link.withTokens(slot, read))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        if (pending === running) pending = null
        val current = running.generation == generation() && link.revision(slot) == running.connection
        if (!current) return Result.success(null)
        when {
            result.isFailure -> cache = Cache(now(), running.connection, running.generation, null)
            result.getOrNull() == null -> Unit
            running.edits == edits -> cache = Cache(now(), running.connection, running.generation, result.getOrNull())
        }
        return result
    }

    /**
     * Makes a watchlist or list change on the service with [write] (false: it didn't know the
     * title, and [unknownTitle] is the message), then [change]s the shelf as last read so it shows
     * without reading again. Fails if the profile or its connection changed before the answer came
     * (the change was made for the one that asked, so it isn't laid over another's).
     */
    suspend fun edit(write: suspend (TrackingTokens) -> Boolean, unknownTitle: String, change: (S) -> S): S {
        val slot = slot()
        val connection = link.revision(slot)
        val generation = generation()
        val known = link.withTokens(slot, write) ?: error(notConnected)
        if (!known) error(unknownTitle)
        edits++
        if (slot != slot() || generation != generation() || link.revision(slot) != connection) {
            error("${link.service} was disconnected, or the profile changed, while this was saved")
        }
        val cached = cache?.takeIf { it.connection == connection && it.generation == generation }
        val shelf = cached?.shelf ?: return get(force = true) ?: error(notConnected)
        val edited = change(shelf)
        cache = Cache(cached.at, connection, generation, edited)
        return edited
    }
}
