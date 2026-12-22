package com.fetch.tv.kit

import com.fetch.tv.data.mdblist.MdbListAccount
import com.fetch.tv.data.mdblist.MdbListAccountClient
import com.fetch.tv.data.mdblist.MdbListAuth
import com.fetch.tv.data.mdblist.MdbListException
import com.fetch.tv.data.mdblist.MdbListItem
import com.fetch.tv.data.mdblist.MdbListList
import com.fetch.tv.data.mdblist.MdbListPoll
import com.fetch.tv.data.mdblist.sync.MDBLIST_COMPLETION_PERCENT
import com.fetch.tv.data.mdblist.sync.MdbListDropped
import com.fetch.tv.data.mdblist.sync.MdbListIds
import com.fetch.tv.data.mdblist.sync.MdbListPlayback
import com.fetch.tv.data.mdblist.sync.MdbListSyncClient
import com.fetch.tv.data.mdblist.sync.MdbListTarget
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import com.fetch.tv.data.website.device.DeviceSecrets
import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.RottenTomatoesStatus

/**
 * One MDBList rating as a title page shows it: [label] ("IMDb") and [text] ("8.1", "93%"), in the
 * profile's order. [status] is Rotten Tomatoes' verdict for its two scores ("Certified Fresh",
 * "Rotten", "Verified Hot"…), else null.
 */
class RatingBadge(val provider: String, val label: String, val text: String, val status: String?)

internal fun MDBListRatings.statusOf(provider: String): String? = when (provider) {
    "tomatoes" -> tomatoesStatus
    "audience" -> audienceStatus
    else -> null
}?.let {
    when (it) {
        RottenTomatoesStatus.CERTIFIED_FRESH -> "Certified Fresh"
        RottenTomatoesStatus.FRESH -> "Fresh"
        RottenTomatoesStatus.ROTTEN -> "Rotten"
        RottenTomatoesStatus.VERIFIED_HOT -> "Verified Hot"
        RottenTomatoesStatus.HOT -> "Hot"
        RottenTomatoesStatus.STALE -> "Stale"
    }
}

/**
 * MDBList for each profile, as on the Android TV app: an OAuth device sign-in (`MDBLIST_CLIENT_ID`
 * when the app was built) kept as `mdblist.<slot>`, refreshed before it expires. MDBList's 401s
 * become [TrackingAuthException], so a token it refuses is refreshed once, and a refresh it
 * refuses signs the profile out.
 *
 * It is a tracker too, as on the desktop: scrobbles, watched history and resume points by
 * MDBList's sync API ([sync]), for titles with an IMDb id. Resume points at 80% or past, and
 * those in a show (or season) dropped on MDBList, stay out of Continue Watching, as on TV.
 */
internal class MdbListLink(
    client: MdbListAccountClient,
    private val sync: MdbListSyncClient,
    available: Boolean,
    secrets: DeviceSecrets,
    private val clock: () -> Long,
    profileIdOf: (Int) -> String?
) : TrackerLink<MdbListAccountClient>(client, WatchProgressSourceOption.MDBLIST, available, secrets, clock, profileIdOf) {
    /** A minute, as the Android TV and desktop apps: MDBList's access tokens are short-lived. */
    override val refreshMarginSec: Long = 60L

    override suspend fun startAuth(): DeviceCode = mdb { client.startDeviceAuth() }.let {
        DeviceCode(it.userCode, it.verificationUrl, it.deviceCode, it.intervalSec, it.expiresInSec.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    override suspend fun poll(code: DeviceCode): TokenPoll = when (val poll = mdb { client.pollDeviceAuth(code.deviceCode, clock()) }) {
        MdbListPoll.Pending -> TokenPoll.Pending
        MdbListPoll.SlowDown -> TokenPoll.SlowDown
        MdbListPoll.Expired -> TokenPoll.Expired
        MdbListPoll.Denied -> TokenPoll.Denied
        is MdbListPoll.Authorized -> TokenPoll.Success(TrackingTokens(poll.accessToken, poll.refreshToken, poll.expiresAt / 1000))
    }

    override suspend fun userName(tokens: TrackingTokens): String =
        call(tokens) { auth -> client.user(auth) }.let { it.name ?: "MDBList user ${it.id}" }

    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens {
        val account = MdbListAccount(0, accessToken = tokens.accessToken, refreshToken = tokens.refreshToken, expiresAt = (tokens.expiresAtEpochSec ?: 0L) * 1000)
        val fresh = mdb { client.refresh(account, clock()) }
        return TrackingTokens(fresh.accessToken ?: tokens.accessToken, fresh.refreshToken, fresh.expiresAt / 1000)
    }

    override suspend fun revoke(tokens: TrackingTokens) = client.revoke(MdbListAccount(0, refreshToken = tokens.refreshToken))

    override suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, percent: Float) {
        val target = item.toTarget() ?: return
        call(tokens) { auth -> sync.scrobble(auth, action, target, percent.toDouble()) }
    }

    override suspend fun playback(tokens: TrackingTokens): List<RemotePlayback> = call(tokens) { auth ->
        val points = sync.playback(auth).filter { it.ids.imdb != null && it.progress < MDBLIST_COMPLETION_PERCENT }
        // Dropped shows are only read when there is a show's resume point they could hide.
        val dropped = if (points.any { !it.isMovie }) sync.dropped(auth) else emptyList()
        points.filterNot { !it.isMovie && it.isDropped(dropped) }.mapNotNull { it.toRemote() }
    }

    override suspend fun watched(tokens: TrackingTokens): RemoteWatched = call(tokens) { auth ->
        val movies = linkedSetOf<String>()
        val episodes = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()
        for (item in sync.watched(auth).items) {
            val imdb = item.ids.imdb ?: continue
            val season = item.season
            val episode = item.episode
            if (item.isMovie) movies += imdb
            else if (season != null && episode != null) episodes.getOrPut(imdb) { linkedSetOf() } += season to episode
        }
        // MDBList's history doesn't say when each was watched: no Next Up from it, as on the desktop.
        RemoteWatched(movies, episodes)
    }

    override suspend fun setHistory(tokens: TrackingTokens, item: TrackedItem, watched: Boolean) {
        val target = item.toTarget() ?: return
        call(tokens) { auth -> sync.setWatched(auth, listOf(target), watched, clock()) }
    }

    override suspend fun recordPlay(tokens: TrackingTokens, item: TrackedItem, watchedAtMs: Long) {
        val target = item.toTarget() ?: return
        call(tokens) { auth -> sync.setWatched(auth, listOf(target), true, watchedAtMs) }
    }

    /** MDBList's resume points have no id: each is cleared by its title (POST /scrobble/clear), as on the Android TV. */
    override suspend fun forgetPlayback(tokens: TrackingTokens, imdb: String, beforeMs: Long?) = call(tokens) { auth ->
        sync.playback(auth)
            .filter { it.ids.imdb == imdb && (beforeMs == null || it.updatedAtMs <= beforeMs + TrackerLink.FORGET_CLOCK_SKEW_MS) }
            .forEach { point -> sync.clearPlayback(auth, MdbListTarget(point.ids, point.isMovie, point.season.takeIf { !point.isMovie }, point.episode.takeIf { !point.isMovie }, point.title)) }
    }

    /** [block] with [tokens] as MDBList takes them. */
    suspend fun <T> call(tokens: TrackingTokens, block: suspend (MdbListAuth) -> T): T = mdb { block(MdbListAuth.Bearer(tokens.accessToken)) }

    private suspend fun <T> mdb(block: suspend () -> T): T = try {
        block()
    } catch (e: MdbListException) {
        if (e.status == 401) throw TrackingAuthException("MDBList signed this profile out") else throw e
    }
}

/** A movie or one episode, by its IMDb id; null for a whole show (MDBList's calls name episodes). */
internal fun TrackedItem.toTarget(): MdbListTarget? {
    if (!isMovie && !isEpisode) return null
    return MdbListTarget(MdbListIds(imdb = imdbId), isMovie, season.takeIf { !isMovie }, episode.takeIf { !isMovie }, title)
}

private fun MdbListPlayback.isDropped(dropped: List<MdbListDropped>): Boolean =
    dropped.any { it.ids.matches(ids) && (it.season == null || it.season == season) }

private fun MdbListPlayback.toRemote(): RemotePlayback? {
    val imdb = ids.imdb ?: return null
    if (!isMovie && (season == null || episode == null)) return null
    return RemotePlayback(
        item = TrackedItem(imdb, if (isMovie) TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES, season, episode, title),
        progressPercent = progress,
        pausedAtEpochMs = updatedAtMs,
        showTitle = title.takeIf { !isMovie },
        episodeTitle = episodeTitle
    )
}

/**
 * The open profile's MDBList watchlist and lists with their titles, as last read, for Home's rows
 * and the detail page's buttons. Changes made here edit it at once, so it needn't be read again.
 * Only its own static lists can be changed from here (dynamic, external and liked lists are
 * MDBList's to fill).
 */
internal class MdbListShelf(
    val watchlist: List<MdbListItem>,
    val lists: List<Pair<MdbListList, List<MdbListItem>>>
) {
    fun membership(item: MdbListItem) = ListMembership(
        watchlisted = watchlist.any { it.matches(item) },
        lists = lists.filter { (list, _) -> list.writable }.map { (list, items) -> ListChoice(list.id, list.name, items.any { it.matches(item) }) }
    )

    /** Without the lists [hidden] by the profile (their keys), wherever lists show; the watchlist always does. */
    fun without(hidden: Set<String>): MdbListShelf =
        if (hidden.isEmpty()) this else MdbListShelf(watchlist, lists.filterNot { (list, _) -> list.key in hidden })

    fun list(id: Long): MdbListList? = lists.firstOrNull { (list, _) -> list.id == id && list.writable }?.first

    fun withWatchlisted(item: MdbListItem, on: Boolean) = MdbListShelf(watchlist.toggled(item, on), lists)

    fun withListed(id: Long, item: MdbListItem, on: Boolean) =
        MdbListShelf(watchlist, lists.map { (list, items) -> if (list.id == id && list.writable) list to items.toggled(item, on) else list to items })

    private fun List<MdbListItem>.toggled(item: MdbListItem, on: Boolean): List<MdbListItem> {
        val rest = filterNot { it.matches(item) }
        return if (on) listOf(item) + rest else rest
    }
}

/** One of the account's lists in Settings › MDBList › Library lists: whether Home, the Library and the list buttons show it. */
class MdbListLibraryListSummary(val key: String, val name: String, val shown: Boolean)
