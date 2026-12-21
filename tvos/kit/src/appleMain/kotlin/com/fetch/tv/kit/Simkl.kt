package com.fetch.tv.kit

import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.RemoteListItem
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.SimklClient
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import com.fetch.tv.data.website.device.DeviceSecrets

/**
 * Simkl for each profile, as on the Android TV and desktop apps: a PIN sign-in (simkl.com/pin)
 * kept as `simkl.<slot>`. Simkl's tokens don't expire and it has no refresh: a 401 signs the
 * profile out.
 */
internal class SimklLink(
    client: SimklClient,
    /** This build has a Simkl client id (`SIMKL_CLIENT_ID` when it was built). */
    available: Boolean,
    secrets: DeviceSecrets,
    now: () -> Long,
    profileIdOf: (Int) -> String?
) : TrackerLink<SimklClient>(client, WatchProgressSourceOption.SIMKL, available, secrets, now, profileIdOf) {
    override suspend fun startAuth(): DeviceCode = client.startPinAuth()
    // The PIN is polled by the code people enter (Simkl's device code is the same).
    override suspend fun poll(code: DeviceCode): TokenPoll = client.pollPin(code.userCode)
    override suspend fun userName(tokens: TrackingTokens): String = client.userName(tokens)
    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens =
        throw TrackingAuthException("Simkl has no refresh token")
    override suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, percent: Float) =
        client.scrobble(tokens, action, item, percent)
    override suspend fun playback(tokens: TrackingTokens) = client.playback(tokens)
    override suspend fun watched(tokens: TrackingTokens) = client.watched(tokens)
    override suspend fun setHistory(tokens: TrackingTokens, item: TrackedItem, watched: Boolean) =
        if (watched) client.addToHistory(tokens, item) else client.removeFromHistory(tokens, item)
    override suspend fun recordPlay(tokens: TrackingTokens, item: TrackedItem, watchedAtMs: Long) =
        client.addToHistory(tokens, item, watchedAtMs)
    override suspend fun deletePlayback(tokens: TrackingTokens, playbackId: Long) = client.deletePlayback(tokens, playbackId)
}

/**
 * Simkl's lists, as the Android TV app's Library shows them (`simklLibraryStatusDefinitions`):
 * a title is on one at most. [ORDER] is the Library's order.
 */
object SimklStatuses {
    const val WATCHING = "watching"
    const val PLAN_TO_WATCH = "plantowatch"
    const val HOLD = "hold"
    const val COMPLETED = "completed"
    const val DROPPED = "dropped"

    internal val ORDER = listOf(WATCHING, PLAN_TO_WATCH, HOLD, COMPLETED, DROPPED)

    /** The list's name, in the Android TV app's English (its Library tabs). */
    fun name(status: String): String = when (status) {
        WATCHING -> "Watching"
        PLAN_TO_WATCH -> "Plan to watch"
        HOLD -> "On hold"
        COMPLETED -> "Completed"
        DROPPED -> "Dropped"
        else -> status
    }

    /**
     * The lists a title can be moved to here, as on the Android TV app: a movie to Plan to watch
     * or Dropped, a show to any but Completed (which Simkl fills as it's watched).
     */
    internal fun destinations(type: String): List<String> =
        if (type == "movie") listOf(PLAN_TO_WATCH, DROPPED) else listOf(WATCHING, PLAN_TO_WATCH, HOLD, DROPPED)
}

/** One of Simkl's lists a title can be moved to, and whether it's the one the title is on. */
class SimklStatusChoice(val status: String, val name: String, val selected: Boolean)

/**
 * Where a title is on Simkl: [status] (one of [SimklStatuses], "" when it's on none of its lists),
 * [name] for it, and the lists it can be moved to.
 */
class SimklPlacement(val status: String, val name: String, val choices: List<SimklStatusChoice>)

/**
 * The open profile's Simkl lists with their titles, by status, as last read: for the Library and
 * the title page. Changes made here edit it at once, so it needn't be read again.
 */
internal class SimklShelf(val byStatus: Map<String, List<RemoteListItem>>) {
    /** The list [ids] (a title's ids: its own and its IMDb id) is on, or null. */
    fun statusOf(ids: Collection<String>): String? =
        SimklStatuses.ORDER.firstOrNull { status -> byStatus[status].orEmpty().any { it.imdbId in ids } }
            ?: byStatus.entries.firstOrNull { (_, items) -> items.any { it.imdbId in ids } }?.key

    fun placement(ids: Collection<String>, type: String): SimklPlacement {
        val status = statusOf(ids).orEmpty()
        return SimklPlacement(
            status = status,
            name = if (status.isEmpty()) "" else SimklStatuses.name(status),
            choices = SimklStatuses.destinations(type).map { SimklStatusChoice(it, SimklStatuses.name(it), it == status) }
        )
    }

    /** [item] moved to [status], or off every list (null). */
    fun withStatus(item: RemoteListItem, ids: Collection<String>, status: String?): SimklShelf {
        val statuses = (SimklStatuses.ORDER + byStatus.keys).distinct()
        return SimklShelf(statuses.associateWith { key ->
            val rest = byStatus[key].orEmpty().filter { it.imdbId !in ids }
            if (key == status) listOf(item) + rest else rest
        })
    }
}
