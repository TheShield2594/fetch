package com.fetch.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.desktop.data.VideoFit
import com.fetch.desktop.player.embedded.EmbeddedMpv
import com.fetch.desktop.skip.Segment
import com.fetch.desktop.skip.SegmentType
import com.fetch.tv.core.streams.ranking.RankedStream
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.Video

/** The side panel open in the built-in player, as on the TV's player overlay. */
enum class PlayerPanel(val label: String) {
    AUDIO("Audio"),
    SUBTITLES("Subtitles"),
    SOURCES("Sources"),
    EPISODES("Episodes"),
    /** The live channels to step through, while one plays. */
    CHANNELS("Channels")
}

/** What the player's buttons and keys do: straight to mpv ([MpvControls]). */
interface PlayerControls {
    val speed: Double
    fun togglePause()
    fun seekTo(seconds: Double)
    fun seekBy(seconds: Double)
    fun changeSpeed(value: Double)
}

class MpvControls(private val mpv: EmbeddedMpv) : PlayerControls {
    override val speed: Double get() = mpv.speed
    override fun togglePause() = mpv.togglePause()
    override fun seekTo(seconds: Double) = mpv.seekTo(seconds)
    override fun seekBy(seconds: Double) = mpv.seekBy(seconds)
    override fun changeSpeed(value: Double) = mpv.changeSpeed(value)
}

/** A subtitle file an addon offers for what's playing. */
data class AddonSubtitle(val language: String, val url: String, val addon: String)

/** The built-in player while it's on screen: libmpv, what's playing and its skippable parts. */
class PlayerSession(val mpv: EmbeddedMpv) {
    var title by mutableStateOf("")
    var segments by mutableStateOf<List<Segment>>(emptyList())
    var autoSkip by mutableStateOf<Set<SegmentType>>(emptySet())
    /** How many files this session has loaded; Up Next loads the next one into the same player. */
    @Volatile var loads = 0

    /** What's playing, its stream and the other sources for it (for switching mid-playback). */
    var target: PlaybackTarget? by mutableStateOf(null)
    /** The live channel playing; null for a title. */
    var channel: com.fetch.tv.domain.livetv.LiveChannel? by mutableStateOf(null)
    /** A channel is being tuned or picked up again: a stream failing meanwhile isn't an error to show yet. */
    var tuning by mutableStateOf(false)
    var stream: Stream? by mutableStateOf(null)
    var sources by mutableStateOf<List<RankedStream>>(emptyList())
    var sourcesLoading by mutableStateOf(false)
    /**
     * The aired episode after this one, autoplay on or off (#764): the card, the Next button and
     * the N key offer it; only with autoplay does it start by itself.
     */
    var nextEpisode: Video? by mutableStateOf(null)
    /** The load ([loads]) Up Next moved on from to the next episode: that file counts as finished. */
    @Volatile var upNextMovedOnFrom = 0
    /** The credits' start (ms) the file of a load ([loads]) counts as finished at; kept current as markers are reported. */
    @Volatile var creditsOfLoad: Pair<Int, java.util.concurrent.atomic.AtomicReference<Long?>>? = null
    /** The user said no to Up Next for this episode. */
    var upNextDismissed by mutableStateOf(false)
    /** Where this file resumed from, for the player's Start over (#763); null when it started at the top. */
    var resumedFromSec: Double? by mutableStateOf(null)
    var panel: PlayerPanel? by mutableStateOf(null)
    var addonSubtitles by mutableStateOf<List<AddonSubtitle>?>(null)
    /** The subtitle files the playing title's media server gave with it. */
    var serverSubtitles: List<com.fetch.tv.data.mediaserver.client.ServerSubtitle> = emptyList()
    var addonSubtitlesLoading by mutableStateOf(false)
    var showInfo by mutableStateOf(false)
    var fit by mutableStateOf(VideoFit.FIT)
    /** Whether to show the Skip button for segments that aren't skipped automatically. */
    var skipButton by mutableStateOf(true)
    var description: String? by mutableStateOf(null)
    /** The title's cast, for the pause overlay. */
    var cast by mutableStateOf<List<String>>(emptyList())

    /** Pause, seek and speed for the buttons and keys. */
    var controls: PlayerControls by mutableStateOf(MpvControls(mpv))
    /** A YouTube video's seek bar marks, actions and menus; see [com.fetch.desktop.youtube.youTubeExtras]. */
    var youTube: com.fetch.desktop.youtube.YouTubePlayerExtras? by mutableStateOf(null)

    /**
     * The Up Next card: at the next-episode threshold the app set ([upNextAt], which also holds it
     * back for a post-credits scene), counting down only when [advancesAutomatically]. Null when
     * there's nothing next.
     */
    fun upNextCard(position: Double, duration: Double): com.fetch.desktop.playback.UpNextCardRules.Card? {
        // From the next-episode threshold (Settings › Up Next), as on TV.
        val threshold = upNextAt
        return com.fetch.desktop.playback.UpNextCardRules.card(
            hasNext = nextEpisode != null,
            dismissed = upNextDismissed,
            thresholdReached = threshold != null && threshold(position, duration),
            advancesAutomatically = advancesAutomatically(),
            positionSec = position,
            durationSec = duration
        )
    }

    /** Whether the next-episode threshold is reached at (position, duration); set by the app. */
    var upNextAt: ((Double, Double) -> Boolean)? = null

    /** Whether the next episode starts by itself (autoplay on, no "end of this title" sleep timer); set by the app. */
    var advancesAutomatically: () -> Boolean = { false }

    /** Watches for a file that never starts or stalls mid-file (#764); reset by each load. */
    val watchdog = com.fetch.desktop.player.PlaybackWatchdog()
}

/** "Are you still watching?" before Up Next starts another episode. */
data class StillWatchingPrompt(val label: String, val onContinue: () -> Unit)
