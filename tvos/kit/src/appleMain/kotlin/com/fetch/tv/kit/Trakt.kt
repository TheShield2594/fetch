package com.fetch.tv.kit

import com.fetch.tv.data.repository.EpisodeMappingEntry
import com.fetch.tv.data.repository.traktEpisodeFor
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    override suspend fun recordPlay(tokens: TrackingTokens, item: TrackedItem, watchedAtMs: Long) =
        client.addToHistory(tokens, item, watchedAtMs)
    override suspend fun deletePlayback(tokens: TrackingTokens, playbackId: Long) = client.deletePlayback(tokens, playbackId)

    /** Trakt's numbering of shows' episodes, by IMDb id, read once each while the app runs. */
    private val numbering = HashMap<String, List<EpisodeMappingEntry>>()
    private val numberingLock = Mutex()

    /**
     * Trakt's own numbering of [imdb]'s episodes; empty when Trakt couldn't say (asked again
     * next time). One request per show while the app runs.
     */
    suspend fun episodesOf(tokens: TrackingTokens, imdb: String): List<EpisodeMappingEntry> {
        numberingLock.withLock { numbering[imdb] }?.let { return it }
        val read = try {
            client.showEpisodes(tokens, imdb)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        }
        if (read.isNotEmpty()) numberingLock.withLock { numbering[imdb] = read }
        return read
    }

    /**
     * [item] with Trakt's episode numbers when the addon numbers the show another way (anime
     * above all), as the Android TV's scrobbles and marks are (`TraktEpisodeMappingService`); as
     * it is when both number it alike, or no match is sure.
     */
    override suspend fun serviceItem(tokens: TrackingTokens, item: TrackedItem, addonEpisodes: List<EpisodeMappingEntry>, videoId: String?): TrackedItem {
        val season = item.season ?: return item
        val episode = item.episode ?: return item
        if (!item.isEpisode || addonEpisodes.isEmpty()) return item
        val mapped = traktEpisodeFor(season, episode, videoId, null, addonEpisodes, episodesOf(tokens, item.imdbId)) ?: return item
        return item.copy(season = mapped.season, episode = mapped.episode)
    }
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
