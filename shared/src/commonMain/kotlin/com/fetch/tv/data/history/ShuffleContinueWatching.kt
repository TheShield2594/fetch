package com.fetch.tv.data.history

import com.fetch.tv.domain.model.Video

/**
 * Continue Watching for shows that shuffle, as the Android TV's Home shows them
 * (`applyHomeShuffle`, `finishedShuffleSeeds`), on the Apple TV's saved progress (#1639).
 *
 * Only what shows changes, never what the progress holds: [withCards] and [withPick] give a copy
 * of the file for [WatchHistory.continueWatchingRows] to read, which nothing saves. So every watch
 * sync rule on the progress itself is unchanged.
 */
object ShuffleContinueWatching {

    /**
     * Cards for the [shuffling] shows that are caught up ([ProgressFile.caughtUp]), so they stay in
     * Continue Watching while they shuffle, as on the Android TV: a Next Up card at the last
     * episode watched, at the time it was. Left out: a show that already has an entry (in
     * progress, Next Up, or removed from Continue Watching), one last watched before [cutoffMs]
     * (the profile's Continue Watching window), one whose last video isn't a real episode
     * (specials, or an id without season and episode), and one removed from Continue Watching
     * since it was last watched ([removedAt], 0 for never; watching it again brings it back).
     */
    fun caughtUpCards(
        file: ProgressFile,
        shuffling: Set<String>,
        cutoffMs: Long,
        removedAt: (String) -> Long
    ): List<ProgressEntry> {
        if (shuffling.isEmpty()) return emptyList()
        val withEntry = file.entries.mapTo(HashSet()) { it.contentId }
        return file.caughtUp.mapNotNull { show ->
            if (show.contentId !in shuffling || show.contentType == "movie" || show.contentId in withEntry) return@mapNotNull null
            if (show.at < cutoffMs || removedAt(show.contentId) >= show.at) return@mapNotNull null
            val (season, episode) = seasonEpisodeOf(show.lastVideoId) ?: return@mapNotNull null
            if (season <= 0) return@mapNotNull null
            ProgressEntry(
                contentId = show.contentId,
                contentType = show.contentType,
                name = show.name,
                poster = show.poster,
                backdrop = show.backdrop,
                logo = show.logo,
                videoId = show.lastVideoId,
                season = season,
                episode = episode,
                positionMs = 0,
                durationMs = 0,
                lastWatched = show.at,
                upNext = true
            )
        }
    }

    /**
     * [file] without the Next Up entries of shuffling shows whose card was removed at or after
     * their last watch ([removedAt]): a removal holds until the show is watched again, even when
     * a newly listed episode makes a real Next Up of the caught-up show. Display only; never saved,
     * so a later watch (a newer lastWatched) brings the card back.
     */
    fun withoutRemoved(file: ProgressFile, shuffling: Set<String>, removedAt: (String) -> Long): ProgressFile {
        if (shuffling.isEmpty()) return file
        val kept = file.entries.filterNot { it.upNext && it.contentId in shuffling && it.contentType != "movie" && removedAt(it.contentId) >= it.lastWatched }
        return if (kept.size == file.entries.size) file else file.copy(entries = kept)
    }

    /** [file] as Continue Watching shows it: with [cards] among its entries. Never saved. */
    fun withCards(file: ProgressFile, cards: List<ProgressEntry>): ProgressFile =
        if (cards.isEmpty()) file else file.copy(entries = file.entries + cards)

    /**
     * A shuffling show's Next Up card with Home's own shuffled [pick] in place of its episode, as
     * the Android TV's: an episode that has aired, so never upcoming, with its title and still.
     */
    fun withPick(entry: ProgressEntry, pick: Video): ProgressEntry = entry.copy(
        videoId = pick.id,
        season = pick.season,
        episode = pick.episode,
        episodeTitle = pick.title.takeIf { it.isNotBlank() },
        airDate = null,
        episodeThumbnail = pick.thumbnail?.takeIf { it.isNotBlank() }
    )

    /** The watched episodes of [videos], as season and episode, for the shuffle picker. */
    fun watchedEpisodes(videos: List<Video>, watched: Set<String>): Set<Pair<Int, Int>> =
        videos.filter { it.id in watched && it.season != null && it.episode != null }
            .mapTo(HashSet()) { it.season!! to it.episode!! }

    /**
     * `tt1:2:3` and `tmdb:42:2:3` → 2 to 3; null for an id without both a season and an episode
     * after the title's id (`kitsu:7:3` has only an episode).
     */
    internal fun seasonEpisodeOf(videoId: String): Pair<Int, Int>? {
        val parts = videoId.split(':')
        val titleParts = if (!parts[0].startsWith("tt") && parts[0].isNotEmpty() && parts[0].none(Char::isDigit)) 2 else 1
        if (parts.size != titleParts + 2) return null
        val season = parts[parts.size - 2].toIntOrNull() ?: return null
        val episode = parts.last().toIntOrNull() ?: return null
        return season to episode
    }
}
