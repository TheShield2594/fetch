package com.fetch.desktop.tracking

import com.fetch.tv.data.repository.EpisodeMappingEntry
import com.fetch.tv.data.repository.ShowNumberings
import com.fetch.tv.data.repository.remapTraktReads
import com.fetch.tv.data.repository.toEpisodeMappingEntries
import com.fetch.tv.data.repository.traktEpisodeFor
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.nextUp
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Which shows Next Up can offer: those watched in the last [days] (0 for any), by the furthest or the latest episode. */
data class NextUpWindow(val days: Int = 0, val fromFurthest: Boolean = true)

/**
 * Trakt numbers some shows' episodes unlike the addon they play from (anime above all). Episodes
 * go to Trakt by its numbers and come back by the addon's, by the rules the TV apps share
 * (`TraktEpisodeMapping.kt`, docs/architecture/watch-sync.md). An episode both number alike, or
 * with no sure match, keeps its numbers.
 *
 * Each show's two lists are kept for [KEPT_MS], then read again; a list that can't be read then
 * leaves the one held in use. The addons' are forgotten when the addons change.
 */
internal class TraktNumbering(
    /** A show's episodes as the profile's addons list them; null when none could say. */
    private val addonEpisodes: suspend (contentId: String, contentType: String) -> List<Video>?,
    private val traktEpisodes: suspend (TrackingTokens, imdb: String) -> List<EpisodeMappingEntry>,
    private val now: () -> Long = System::currentTimeMillis
) {
    private class Held(val episodes: List<EpisodeMappingEntry>, val at: Long)

    @Volatile private var addonHeld = ConcurrentHashMap<String, Held>()
    private val traktHeld = ConcurrentHashMap<String, Held>()

    /** Forgets the addons' lists, for when other addons may answer now. A read under way keeps its answer to itself. */
    fun forgetAddonLists() {
        addonHeld = ConcurrentHashMap()
    }

    /** One read per show at a time: marking a season asks for the same two lists once per episode. */
    private val reading = ConcurrentHashMap<String, Mutex>()

    /** An episode by Trakt's numbers. Not [sure] when Trakt's list couldn't be read: they are then still the addon's. */
    class OnTrakt(val item: TrackedItem, val sure: Boolean)

    /**
     * [item] by Trakt's numbers. [known] is the show's episode list where the caller has it;
     * without it the addons are asked. Null when they can't say, so it isn't known which episode
     * this is on Trakt.
     */
    suspend fun toTrakt(tokens: TrackingTokens, item: TrackedItem, contentType: String, videoId: String?, known: List<Video> = emptyList()): OnTrakt? {
        val same = OnTrakt(item, sure = true)
        val season = item.season ?: return same
        val episode = item.episode ?: return same
        // Specials are in neither list: they keep their numbers.
        if (!item.isEpisode || season <= 0) return same
        val addon = known.toEpisodeMappingEntries().ifEmpty { ofAddon(item.imdbId, contentType) }
        if (addon.isEmpty()) return null
        val trakt = ofTrakt(tokens, item.imdbId).ifEmpty { return OnTrakt(item, sure = false) }
        val mapped = traktEpisodeFor(season, episode, videoId, null, addon, trakt) ?: return same
        return OnTrakt(item.copy(season = mapped.season, episode = mapped.episode), sure = true)
    }

    /**
     * Trakt's resume points and history by the addon's numbers, for the shows Continue Watching
     * could show: those with a resume point and each Next Up seed inside [window], at most
     * [MAX_SHOWS]. A show whose lists can't be read keeps Trakt's numbers.
     */
    suspend fun toAddon(tokens: TrackingTokens, playback: List<RemotePlayback>, watched: RemoteWatched, window: NextUpWindow): Pair<List<RemotePlayback>, RemoteWatched> {
        val cutoff = if (window.days <= 0) Long.MIN_VALUE else now() - window.days * DAY_MS
        val shows = (playback.filter { !it.item.isMovie }.map { it.item.imdbId } +
            watched.nextUp(window.fromFurthest).filter { it.at >= cutoff }.map { it.contentId })
            .distinct().take(MAX_SHOWS)
        if (shows.isEmpty()) return playback to watched
        val numberings = coroutineScope {
            shows.map { imdb ->
                async {
                    val addon = ofAddon(imdb, "series").ifEmpty { return@async null }
                    val trakt = ofTrakt(tokens, imdb).ifEmpty { return@async null }
                    imdb to ShowNumberings(addon, trakt)
                }
            }.awaitAll().filterNotNull().toMap()
        }
        return remapTraktReads(playback, watched, numberings)
    }

    private suspend fun ofAddon(imdb: String, contentType: String) =
        held(addonHeld, "addon:$imdb", imdb) { addonEpisodes(imdb, contentType).orEmpty().toEpisodeMappingEntries() }

    private suspend fun ofTrakt(tokens: TrackingTokens, imdb: String) =
        held(traktHeld, "trakt:$imdb", imdb) { traktEpisodes(tokens, imdb) }

    private suspend fun held(
        lists: ConcurrentHashMap<String, Held>,
        key: String,
        imdb: String,
        read: suspend () -> List<EpisodeMappingEntry>
    ): List<EpisodeMappingEntry> = reading.getOrPut(key) { Mutex() }.withLock {
        val current = lists[imdb]
        if (current != null && now() - current.at < KEPT_MS) return@withLock current.episodes
        val episodes = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (episodes.isEmpty()) return@withLock current?.episodes.orEmpty()
        lists[imdb] = Held(episodes, now())
        episodes
    }

    companion object {
        /** At most this many shows are put in the addon's numbering per read, as on the Apple TV. */
        const val MAX_SHOWS = 20
        private const val KEPT_MS = 6 * 60 * 60 * 1000L
        private const val DAY_MS = 86_400_000L
    }
}
