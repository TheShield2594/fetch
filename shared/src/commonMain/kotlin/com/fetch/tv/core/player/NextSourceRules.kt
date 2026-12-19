package com.fetch.tv.core.player

import com.fetch.tv.core.streams.ranking.RankedStream
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.domain.model.Stream

/**
 * Which source a player that picks by itself starts, for a player without auto-play rules of its
 * own (the Apple TV's): the next episode after Up Next, a show's remembered binge group, and the
 * source after one failed. The same rules and settings as the Android TV and the desktop app
 * (`stream_auto_play_*` in `player_settings`), on [StreamAutoPlaySelection].
 */
class NextSourceRules(private val selection: StreamAutoPlaySelection) {

    /** Why a pick was made, for the note the player shows. */
    enum class DecidedBy {
        /** The same addon group as the episode before ("binge group"). */
        SAME_GROUP,
        /** The next file of the same release, by its name. */
        SAME_RELEASE,
        /** The best match. */
        BEST_MATCH,
    }

    sealed interface Decision {
        data class Play(val stream: Stream, val decidedBy: DecidedBy) : Decision
        /** Keep listening: a slower addon could still change the pick. */
        data object Wait : Decision
        /**
         * Nothing to play. [onlySameGroup]: sources came back, but none from the episode
         * before's group, and the profile doesn't fall back to another.
         */
        data class Nothing(val onlySameGroup: Boolean) : Decision
    }

    /**
     * The next episode's source out of [ranked] (every source so far, ranked best first),
     * once [finished] or as soon as it can't change:
     *
     * - with "Prefer the same group" and a [group] to follow (the episode before's, or one
     *   remembered for the show), a source in that group, as soon as one shows up;
     *   without one and with "Fall back" off, nothing once every addon has answered;
     * - the next file of the same release by its name ([playingFilename]);
     * - with "Start early", a best match good enough to start without waiting;
     * - else the best match once every addon has answered.
     *
     * [current] and [next] are (season, episode) of the episode that played and the one wanted;
     * with no [current] they are read from the file name.
     */
    fun nextEpisode(
        ranked: List<RankedStream>,
        group: RememberedBingeGroup?,
        playingFilename: String?,
        current: Pair<Int?, Int>?,
        next: Pair<Int?, Int>?,
        settings: PlayerExtrasSettings,
        rankingRules: StreamRankingRules,
        finished: Boolean,
    ): Decision {
        val inAddonOrder = ranked.sortedBy { it.originalIndex }.map { it.stream }
        if (settings.preferBingeGroup && group != null) {
            val nextFilename = FilenameEpisodeMatcher.nextEpisodeFilename(group.filename, current, next)
            selection.bingeGroupMatch(inAddonOrder, group.group, nextFilename, group.infoHash)?.let {
                return Decision.Play(it, DecidedBy.SAME_GROUP)
            }
            if (!settings.nextEpisodeFallback) {
                return if (finished) Decision.Nothing(onlySameGroup = ranked.isNotEmpty()) else Decision.Wait
            }
        }
        val expected = FilenameEpisodeMatcher.nextEpisodeFilename(playingFilename ?: group?.filename, current, next)
        // Within the Stream Selection rules: a file the rules rule out isn't the same release's pick.
        selection.filenameMatch(ranked.filter { it.isEligible }.sortedBy { it.originalIndex }.map { it.stream }, expected)?.let {
            return Decision.Play(it, DecidedBy.SAME_RELEASE)
        }
        val best = ranked.firstOrNull { it.isEligible }
        if (!finished) {
            return if (settings.startEarly && best != null && selection.isGoodEnoughToStartEarly(best.stream, rankingRules)) {
                Decision.Play(best.stream, DecidedBy.BEST_MATCH)
            } else {
                Decision.Wait
            }
        }
        return best?.let { Decision.Play(it.stream, DecidedBy.BEST_MATCH) } ?: Decision.Nothing(onlySameGroup = false)
    }

    /**
     * The source Play best match starts for a show's episode with "Reuse binge group" on: one in
     * the group [remembered] for the show, when it's among [ranked]; null otherwise (the best
     * match then plays as usual). [episode] is the wanted (season, episode).
     */
    fun rememberedGroup(
        ranked: List<RankedStream>,
        remembered: RememberedBingeGroup?,
        episode: Pair<Int?, Int>?,
        settings: PlayerExtrasSettings,
    ): Stream? {
        if (remembered == null || !settings.reuseBingeGroup || !settings.preferBingeGroup) return null
        val inAddonOrder = ranked.sortedBy { it.originalIndex }.map { it.stream }
        val filename = FilenameEpisodeMatcher.nextEpisodeFilename(remembered.filename, null, episode)
        return selection.bingeGroupMatch(inAddonOrder, remembered.group, filename, remembered.infoHash)
    }
}
