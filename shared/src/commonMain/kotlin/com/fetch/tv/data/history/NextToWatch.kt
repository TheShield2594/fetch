package com.fetch.tv.data.history

import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.datetime.LocalDate

/**
 * What a show's Play button starts on its page, and how it says it, as the Android TV's
 * `MetaDetailsViewModel.computeNextToWatch` decides it: an episode part-watched resumes ("Resume
 * S1 E3"), after the episode watched last comes the next one ("Next S1 E4"), and a show not
 * started plays its first episode, or the one the addon names (`behaviorHints.defaultVideoId`),
 * ("Play S1 E1"). Only listed episodes count (an addon's `available: false` doesn't, nor, given
 * [today], one whose release date is after it: no addon has it yet), and specials (season 0) only
 * when the show has nothing else.
 *
 * Worked out from the desktop's saved progress, which keeps one entry per show (its latest
 * episode) and the episodes watched to the end, rather than the TV's position for every episode,
 * so "the episode watched last" is the entry's when it's Next Up and otherwise the furthest one
 * watched. Display only: nothing here changes the progress.
 */
object NextToWatch {

    enum class Kind { PLAY, NEXT, RESUME }

    data class Pick(val video: Video, val kind: Kind)

    /**
     * The episode Play starts for a show with [episodes]; null when it lists none (Play then has
     * nothing to start). [entry] is the show's saved progress (hidden from Continue Watching or
     * not), [watched] the video ids watched to the end. With [fromFurthest] off (the profile's
     * "Next Up from furthest episode"), the episode after the one watched last comes next even
     * when it was watched before, for a rewatch.
     */
    fun pick(
        episodes: List<Video>,
        entry: ProgressEntry?,
        watched: Set<String>,
        defaultVideoId: String? = null,
        fromFurthest: Boolean = true,
        today: LocalDate? = null
    ): Pick? {
        val listed = episodes
            .filter { it.season != null && it.episode != null && it.available != false && !(today != null && airsAfter(it, today)) }
            .sortedWith(compareBy({ it.season }, { it.episode }))
        if (listed.isEmpty()) return null
        val pool = listed.filter { (it.season ?: 0) > 0 }.ifEmpty { listed }

        // An episode part-watched resumes, special or not, as long as the show lists it.
        if (entry != null && !entry.upNext && resumable(entry)) {
            listed.firstOrNull { it.id == entry.videoId || (it.season == entry.season && it.episode == entry.episode) }
                ?.let { return Pick(it, Kind.RESUME) }
        }

        // Next Up already named the episode after the one watched last (removed from Continue
        // Watching, say): it comes next while it isn't watched.
        if (entry != null && entry.upNext) {
            pool.firstOrNull { it.id == entry.videoId && it.id !in watched }?.let { return Pick(it, Kind.NEXT) }
        }

        val furthest = pool.filter { it.id in watched }.maxWithOrNull(compareBy({ it.season }, { it.episode }))
        if (furthest != null) {
            val index = pool.indexOf(furthest)
            val next = if (fromFurthest) {
                pool.drop(index + 1).firstOrNull { it.id !in watched }
            } else {
                pool.getOrNull(index + 1)
            }
            if (next != null) return Pick(next, Kind.NEXT)
        }

        val firstUnwatched = pool.firstOrNull { it.id !in watched }
        if (firstUnwatched != null) {
            val started = pool.any { it.id in watched }
            if (started) return Pick(firstUnwatched, Kind.NEXT)
            val preferred = defaultVideoId?.let { id -> pool.firstOrNull { it.id == id } } ?: firstUnwatched
            return Pick(preferred, Kind.PLAY)
        }
        // Every episode watched: from the start again.
        return Pick(pool.first(), Kind.PLAY)
    }

    private fun airsAfter(video: Video, today: LocalDate): Boolean =
        video.released?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { it > today } == true

    /**
     * Whether [entry] holds a point to resume from, as the TV's `shouldResumeProgress`: a
     * position kept here short of the end, or Trakt's or Simkl's percentage between started and
     * finished.
     */
    fun resumable(entry: ProgressEntry): Boolean {
        if (entry.durationMs > 0) {
            return entry.positionMs > 0 && !WatchProgress.isFinishedAt(entry.positionMs, entry.durationMs)
        }
        val percent = entry.remotePercent ?: return false
        return percent >= WatchProgress.STARTED_THRESHOLD * 100 && percent < WatchProgress.COMPLETED_THRESHOLD * 100
    }
}
