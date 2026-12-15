package com.fetch.desktop.player.mpris

import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.episodeTag

/**
 * What the desktop's "now playing" entry shows for the playback Fetch is running (#762), in the
 * app's terms; [MprisModel] turns it into MPRIS2 properties. The position isn't part of it: MPRIS
 * clients read that when they want it ([MprisControls.positionSec]), and a change in it is no
 * PropertiesChanged.
 */
data class NowPlaying(
    /** Identifies the file: a new one is a new `mpris:trackid` (the next episode, a reload). */
    val trackKey: String,
    val title: String,
    /** The show, for an episode. */
    val artist: String? = null,
    val album: String? = null,
    /** The poster, else the backdrop or the episode's still. */
    val artUrl: String? = null,
    /** Seconds; 0 while unknown. */
    val durationSec: Double = 0.0,
    val paused: Boolean = false,
    /** Waiting for the network: shown as paused, as the TV's media session does. */
    val buffering: Boolean = false,
    val rate: Double = 1.0,
    /** 1.0 is mpv's 100 % (it goes to 1.3); null when unknown. */
    val volume: Double? = null,
    /** Next plays the next episode. */
    val canGoNext: Boolean = false,
    /** Seek and SetPosition do something (a stream with a known length). */
    val canSeek: Boolean = true
)

/** What media keys and the desktop's controls do to the playback that published a [NowPlaying]. */
interface MprisControls {
    fun positionSec(): Double
    fun playPause()
    fun play()
    fun pause()
    fun stop()
    fun seekBy(seconds: Double)
    fun seekTo(seconds: Double)
    fun next() {}
    /** [value] is 1.0 for mpv's 100 %. */
    fun setVolume(value: Double) {}
}

/** The MPRIS2 side of [NowPlaying], free of D-Bus types so it can be tested (#762). */
object MprisModel {
    const val BUS_NAME = "org.mpris.MediaPlayer2.fetch"
    const val OBJECT_PATH = "/org/mpris/MediaPlayer2"
    const val ROOT_INTERFACE = "org.mpris.MediaPlayer2"
    const val PLAYER_INTERFACE = "org.mpris.MediaPlayer2.Player"
    const val IDENTITY = "Fetch"
    /** The installed launcher (fetch.desktop), so the desktop shows Fetch's icon. */
    const val DESKTOP_ENTRY = "fetch"
    const val NO_TRACK = "/org/mpris/MediaPlayer2/TrackList/NoTrack"

    /** MPRIS's PlaybackStatus: "Playing", "Paused" or "Stopped" (nothing loaded). */
    fun playbackStatus(now: NowPlaying?): String = when {
        now == null -> "Stopped"
        now.paused || now.buffering -> "Paused"
        else -> "Playing"
    }

    /**
     * A D-Bus object path for [trackKey]: `/com/fetch/track/` and the key with every character
     * outside `[A-Za-z0-9]` written as `_` and its hex code, so different keys never share a path
     * (a Stremio id such as `tt0903747:1:2` has colons, which a path can't hold).
     */
    fun trackId(trackKey: String): String {
        if (trackKey.isEmpty()) return "/com/fetch/track/_"
        val encoded = buildString {
            trackKey.toByteArray(Charsets.UTF_8).forEach { byte ->
                val c = byte.toInt() and 0xff
                val ch = c.toChar()
                if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9') append(ch) else append('_').append("%02x".format(c))
            }
        }
        return "/com/fetch/track/$encoded"
    }

    /** Seconds to MPRIS's microseconds, never negative. */
    fun micros(seconds: Double): Long =
        if (seconds.isNaN() || seconds <= 0.0) 0L else (seconds * 1_000_000).toLong()

    /**
     * The `Metadata` map, as plain values: `mpris:trackid` (a path, as a String), `mpris:length`
     * (Long µs, when known), `xesam:title`, `xesam:artist` (a list), `xesam:album` and
     * `mpris:artUrl`. Empty with nothing playing.
     */
    fun metadata(now: NowPlaying?): Map<String, Any> {
        if (now == null) return emptyMap()
        return buildMap {
            put("mpris:trackid", trackId(now.trackKey))
            if (now.durationSec > 0) put("mpris:length", micros(now.durationSec))
            put("xesam:title", now.title)
            now.artist?.takeIf { it.isNotBlank() }?.let { put("xesam:artist", listOf(it)) }
            now.album?.takeIf { it.isNotBlank() }?.let { put("xesam:album", it) }
            now.artUrl?.takeIf { isArtUrl(it) }?.let { put("mpris:artUrl", it) }
        }
    }

    /** Only links a desktop can load: http(s) and file. */
    private fun isArtUrl(url: String): Boolean =
        url.startsWith("https://") || url.startsWith("http://") || url.startsWith("file://")

    /** The Player interface's properties, Position aside. */
    fun playerProperties(now: NowPlaying?): Map<String, Any> = buildMap {
        put("PlaybackStatus", playbackStatus(now))
        put("LoopStatus", "None")
        put("Rate", now?.rate?.takeIf { it > 0 } ?: 1.0)
        put("Shuffle", false)
        put("Metadata", metadata(now))
        put("Volume", now?.volume?.coerceAtLeast(0.0) ?: 1.0)
        put("MinimumRate", 1.0)
        put("MaximumRate", 1.0)
        put("CanGoNext", now?.canGoNext == true)
        put("CanGoPrevious", false)
        put("CanPlay", now != null)
        put("CanPause", now != null)
        put("CanSeek", canSeek(now))
        put("CanControl", true)
    }

    /** The root interface's properties. */
    fun rootProperties(): Map<String, Any> = mapOf(
        "CanQuit" to false,
        "CanRaise" to true,
        "HasTrackList" to false,
        "Identity" to IDENTITY,
        "DesktopEntry" to DESKTOP_ENTRY,
        "SupportedUriSchemes" to emptyList<String>(),
        "SupportedMimeTypes" to emptyList<String>()
    )

    /** The properties whose value differs between [before] and [after], with the new values: one PropertiesChanged. */
    fun changed(before: Map<String, Any>, after: Map<String, Any>): Map<String, Any> =
        after.filter { (name, value) -> before[name] != value }

    /**
     * Where `SetPosition(trackId, position)` goes, in seconds, or null when the spec says to
     * ignore it: another track's id, a position before the start or past the end.
     */
    /** Whether Seek and SetPosition act on [now]: the same answer as the CanSeek property. */
    fun canSeek(now: NowPlaying?): Boolean = now != null && now.canSeek && now.durationSec > 0

    fun setPositionTarget(requestedTrackId: String, now: NowPlaying?, positionUs: Long): Double? {
        if (now == null || !canSeek(now) || requestedTrackId != trackId(now.trackKey)) return null
        if (positionUs < 0) return null
        if (now.durationSec > 0 && positionUs > micros(now.durationSec)) return null
        return positionUs / 1_000_000.0
    }

    /**
     * Whether the position moved other than by playing: from [beforeSec] read [elapsedMs] ago to
     * [afterSec], at [rate] while [playing]. A jump of more than [toleranceSec] either way is a
     * seek, for the Seeked signal.
     */
    /** How long a seek asked over the bus may take to land before Seeked reports it anyway. */
    const val ASKED_SEEK_TIMEOUT_MS = 3_000L

    /**
     * The start of a seek asked with no known position, from the first sample after it
     * ([positionSec], [elapsedMs] later): where the player was then, less what it has played
     * since. A seek that had already landed by then is reported at the timeout instead.
     */
    fun startFromSample(positionSec: Double, elapsedMs: Long, playing: Boolean, rate: Double): Double =
        positionSec - if (playing) elapsedMs.coerceAtLeast(0) / 1000.0 * rate.coerceAtLeast(0.0) else 0.0

    /**
     * Whether a seek asked for over the bus from [fromSec] to [targetSec] can be reported with
     * Seeked: the position has got there (allowing for play since it was asked) and is nearer
     * the target than where it started, so a seek of a fraction of a second isn't taken as
     * landed before it moves; or [timeoutMs] has passed and it is reported where it is.
     * [fromSec] is null when the position wasn't known when it was asked: then only the timeout
     * counts, until [startFromSample] gives it a start.
     */
    fun askedSeekDue(
        fromSec: Double?,
        targetSec: Double,
        positionSec: Double,
        elapsedMs: Long,
        playing: Boolean,
        rate: Double,
        timeoutMs: Long = ASKED_SEEK_TIMEOUT_MS
    ): Boolean {
        if (elapsedMs >= timeoutMs) return true
        if (targetSec.isNaN()) return false
        val played = if (playing) elapsedMs.coerceAtLeast(0) / 1000.0 * rate.coerceAtLeast(0.0) else 0.0
        val toTarget = kotlin.math.abs(positionSec - (targetSec + played))
        if (toTarget > 0.5) return false
        // With no start to compare with, nothing tells a landed seek from one that hasn't moved:
        // the service takes its first sample as the start ([startFromSample]) or the timeout
        // reports it where the player is.
        if (fromSec == null) return false
        return toTarget < kotlin.math.abs(positionSec - (fromSec + played)) || targetSec == fromSec
    }

    fun isSeek(beforeSec: Double, afterSec: Double, elapsedMs: Long, playing: Boolean, rate: Double, toleranceSec: Double = 1.5): Boolean {
        val expected = beforeSec + if (playing) elapsedMs.coerceAtLeast(0) / 1000.0 * rate.coerceAtLeast(0.0) else 0.0
        return kotlin.math.abs(afterSec - expected) > toleranceSec
    }

    /**
     * [NowPlaying]'s text and art for [target], as the TV's media session builds them
     * (`PlayerMediaSessionMetadata.kt`): an episode is "S1 E2 · Title" by the show (artist and
     * album), a movie its name; the poster, else the backdrop or the episode's still.
     * Without a target (a trailer, a link) it's [label].
     */
    fun describe(target: PlaybackTarget?, label: String): Triple<String, String?, String?> {
        val artUrl = target?.let { t -> listOf(t.poster, t.backdrop, t.video?.thumbnail).firstOrNull { !it.isNullOrBlank() } }
        val video = target?.video
        if (target == null) return Triple(label.ifBlank { MprisModel.IDENTITY }, null, null)
        if (video == null) return Triple(target.name.ifBlank { label }, null, artUrl)
        val episode = listOfNotNull(episodeTag(video.season, video.episode), video.title.takeIf { it.isNotBlank() })
            .joinToString(" · ")
            .ifBlank { label.ifBlank { target.name } }
        return Triple(episode, target.name.takeIf { it.isNotBlank() }, artUrl)
    }

    /** A [NowPlaying] for [target] (or a bare [label]), with the given playback state. */
    fun nowPlaying(
        trackKey: String,
        target: PlaybackTarget?,
        label: String,
        durationSec: Double,
        paused: Boolean,
        buffering: Boolean = false,
        rate: Double = 1.0,
        volume: Double? = null,
        canGoNext: Boolean = false
    ): NowPlaying {
        val (title, show, art) = describe(target, label)
        return NowPlaying(
            trackKey = trackKey,
            title = title,
            artist = show,
            album = show,
            artUrl = art,
            durationSec = durationSec.takeIf { it.isFinite() && it > 0 } ?: 0.0,
            paused = paused,
            buffering = buffering,
            rate = rate,
            volume = volume,
            canGoNext = canGoNext
        )
    }
}
