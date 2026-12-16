package com.fetch.tv.kit

import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.RemoteList
import com.fetch.tv.data.tracking.RemoteListItem
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import com.fetch.tv.data.website.device.DeviceSecrets

internal typealias TraktAccount = TrackerAccount

/** Trakt for each profile: a device-code sign-in kept as `trakt.<slot>`, refreshed before it expires. */
internal class TraktLink(
    client: TraktClient,
    /** This build has a Trakt client id (`TRAKT_CLIENT_ID` when it was built). */
    available: Boolean,
    secrets: DeviceSecrets,
    now: () -> Long,
    profileIdOf: (Int) -> String?
) : TrackerLink<TraktClient>(client, WatchProgressSourceOption.TRAKT, available, secrets, now, profileIdOf) {
    override suspend fun startAuth(): DeviceCode = client.startDeviceAuth()
    override suspend fun poll(code: DeviceCode): TokenPoll = client.pollDeviceToken(code.deviceCode)
    override suspend fun userName(tokens: TrackingTokens): String = client.userName(tokens)
    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens = client.refresh(tokens)
    override suspend fun revoke(tokens: TrackingTokens) = client.revoke(tokens)
    override suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, percent: Float) =
        client.scrobble(tokens, action, item, percent)
    override suspend fun playback(tokens: TrackingTokens) = client.playback(tokens)
    override suspend fun watched(tokens: TrackingTokens) = client.watched(tokens)
    override suspend fun setHistory(tokens: TrackingTokens, item: TrackedItem, watched: Boolean) =
        if (watched) client.addToHistory(tokens, item) else client.removeFromHistory(tokens, item)
}

/** A Trakt comment, as the TV's comments row shows it. [rating] is out of 10, 0 for none. */
class TraktCommentSummary(
    val author: String,
    val text: String,
    val spoiler: Boolean,
    val review: Boolean,
    val likes: Int,
    val rating: Int,
    /** yyyy-MM-dd when Trakt said. */
    val date: String?
)

/**
 * The open profile's Trakt watchlist and lists with their titles, as last read, for Home's rows
 * and the detail page's buttons. Changes made here edit it at once, so it needn't be read again.
 */
internal class TraktShelf(
    val watchlist: List<RemoteListItem>,
    val lists: List<Pair<RemoteList, List<RemoteListItem>>>
) {
    fun membership(imdb: String) = ListMembership(
        watchlisted = watchlist.any { it.imdbId == imdb },
        lists = lists.map { (list, items) -> ListChoice(list.id, list.name, items.any { it.imdbId == imdb }) }
    )

    fun withWatchlisted(item: RemoteListItem, on: Boolean) =
        TraktShelf(watchlist.toggled(item, on), lists)

    fun withListed(listId: Long, item: RemoteListItem, on: Boolean) =
        TraktShelf(watchlist, lists.map { (list, items) -> if (list.id == listId) list to items.toggled(item, on) else list to items })

    private fun List<RemoteListItem>.toggled(item: RemoteListItem, on: Boolean): List<RemoteListItem> {
        val rest = filter { it.imdbId != item.imdbId }
        return if (on) listOf(item) + rest else rest
    }
}
