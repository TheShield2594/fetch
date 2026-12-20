package com.fetch.tv.data.skip

import com.fetch.tv.core.player.SkipSegmentKind

/** The title a marker you record goes to on IntroDB; [season] and [episode] are null for a movie. */
data class SkipMarkerTarget(val imdbId: String, val season: Int?, val episode: Int?) {
    val isMovie: Boolean get() = season == null || episode == null
}

/**
 * The Android TV's marker submitting and "wrong marker" reports (PlayerRuntimeControllerSkipMarkers,
 * SkipIntroRepository), for the Apple TV: with an IntroDB API key, the player's Mark button records
 * a segment's start and then its end and sends it to IntroDB; an AniSkip marker can be reported as
 * wrong (a downvote). The desktop's `SkipMarkerRules` follows the same rules.
 */
object SkipMarkerRules {
    /**
     * Where a marker for this video goes: the IMDb id in [videoId] or [contentId] (`tt…:1:2`), else
     * the title's [metaImdbId]; a movie by its id alone, an episode only with its [season] and
     * [episode]. Null when there is no IMDb id or the episode isn't known.
     */
    fun target(contentId: String, videoId: String?, metaImdbId: String?, isMovie: Boolean, season: Int?, episode: Int?): SkipMarkerTarget? {
        val imdbId = listOfNotNull(videoId, contentId).filter { it.isNotBlank() }
            .firstNotNullOfOrNull { id -> id.substringBefore(':').takeIf(::isImdbId) }
            ?: metaImdbId?.takeIf(::isImdbId)
            ?: return null
        if (isMovie) return SkipMarkerTarget(imdbId, null, null)
        if (season == null || episode == null) return null
        return SkipMarkerTarget(imdbId, season, episode)
    }

    /** What the Mark button records: an episode's intro, a movie's end credits (as on the Android TV). */
    fun markedKind(isMovie: Boolean): SkipSegmentKind = if (isMovie) SkipSegmentKind.MOVIE_CREDITS else SkipSegmentKind.INTRO

    /** IntroDB's `segment_type` for [kind], or null when IntroDB has none for it (the Android TV's introDbSubmissionType). */
    fun submissionType(kind: SkipSegmentKind, isMovie: Boolean): String? = when (kind) {
        SkipSegmentKind.INTRO -> if (isMovie) null else "intro"
        SkipSegmentKind.RECAP -> if (isMovie) null else "recap"
        SkipSegmentKind.OUTRO, SkipSegmentKind.MOVIE_CREDITS -> "outro"
        SkipSegmentKind.POST_CREDITS -> if (isMovie) "post-credits" else null
        SkipSegmentKind.OTHER -> null
    }

    /** Only AniSkip takes reports, by the id it gave the segment (the Android TV's canReportSkipInterval). */
    fun canReport(segment: SkipSegment): Boolean = segment.provider == AniSkipSegments.PROVIDER && !segment.sourceId.isNullOrBlank()

    /** The Mark button's label: "Mark intro start", then "Mark intro end" once the start is set (credits for a movie). */
    fun markLabel(isMovie: Boolean, marking: Boolean): String {
        val what = if (isMovie) "credits" else "intro"
        return if (marking) "Mark $what end" else "Mark $what start"
    }

    /** What a press at a position does, given the start already recorded (or none). */
    sealed interface Press {
        data class Start(val atSec: Double) : Press
        data class Submit(val startSec: Double, val endSec: Double) : Press
    }

    /** As on the Android TV: the first press (or one at or before the recorded start) records the start; the next sends it. */
    fun press(recordedStartSec: Double?, positionSec: Double): Press =
        if (recordedStartSec == null || positionSec <= recordedStartSec) Press.Start(positionSec)
        else Press.Submit(recordedStartSec, positionSec)

    /**
     * An IntroDB server as typed in Settings, as the address its endpoints hang off (ending in `/`;
     * `https://` added when no scheme is given). Null for anything that isn't an http(s) address
     * with a host (the Android TV's normalizeIntroDbUrl), and for one with a query or fragment,
     * which the endpoint paths would land inside.
     */
    fun normalizeServer(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it == '?' || it == '#' }) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val scheme = withScheme.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = withScheme.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':')
        if (host.isBlank()) return null
        return withScheme.trimEnd('/') + "/"
    }
}
