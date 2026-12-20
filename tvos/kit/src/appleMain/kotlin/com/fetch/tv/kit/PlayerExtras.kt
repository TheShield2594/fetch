package com.fetch.tv.kit

import com.fetch.tv.core.player.Chapter
import com.fetch.tv.core.player.ChapterRules
import com.fetch.tv.core.player.FileSubtitle
import com.fetch.tv.core.player.NextEpisodeCardRules
import com.fetch.tv.core.player.PostPlayRules
import com.fetch.tv.core.player.PlayerExtrasSettings
import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.core.player.SubtitlePick
import com.fetch.tv.core.player.SubtitlePicks
import com.fetch.tv.core.player.SubtitlePreferences
import com.fetch.tv.core.player.SyncedPlayerExtras
import com.fetch.tv.data.remote.addon.SourcedSubtitle
import com.fetch.tv.ui.util.languageCodeToName
import com.fetch.tv.data.skip.PlaybackExtras
import com.fetch.tv.data.skip.SkipMarkerRules
import com.fetch.tv.data.skip.SkipSegment

/** The profile's Up Next settings, synced from the website as on the Android TV app. */
class PlayerExtrasSummary(
    /** The next episode starts by itself when the Up Next countdown runs out. */
    val autoPlayNextEpisode: Boolean,
    /** How long the countdown runs, 3 to 15 seconds. */
    val countdownSeconds: Int,
)

/**
 * The switches on Settings › Playback, as the profile's website settings hold them (the Android
 * TV's defaults while unpaired). Saved with [FetchKit.savePlaybackSettings].
 */
data class PlaybackSettingsSummary(
    /** The Skip button shows over intros, recaps and credits. */
    val skipButton: Boolean,
    val autoSkipIntro: Boolean,
    val autoSkipRecap: Boolean,
    /** An episode's ending. */
    val autoSkipOutro: Boolean,
    /** A movie's credits, keeping scenes after them. */
    val autoSkipMovieCredits: Boolean,
    val autoPlayNextEpisode: Boolean,
    /** 3 to 15 seconds. */
    val countdownSeconds: Int,
    val stillWatching: Boolean,
    /** 2 to 6 episodes. */
    val stillWatchingAfter: Int,
    val postPlay: Boolean,
    val bestMatchPreview: Boolean,
    val readyCheck: Boolean,
    /** Up Next shows by how much has played ([thresholdPercent]), else by [thresholdMinutes] before the end. */
    val thresholdByPercent: Boolean = false,
    /** 97 to 100, in half steps. */
    val thresholdPercent: Float = 99f,
    /** 0 to 3.5, in half steps. */
    val thresholdMinutes: Float = 2f,
    /** How much of a movie plays before its recommendation shows, without credits known: 80 to 100. */
    val postPlayMovieThresholdPercent: Int = PostPlayRules.DEFAULT_MOVIE_THRESHOLD_PERCENT,
) {
    companion object {
        const val MIN_COUNTDOWN_SECONDS = SyncedPlayerExtras.MIN_COUNTDOWN_SECONDS
        const val MAX_COUNTDOWN_SECONDS = SyncedPlayerExtras.MAX_COUNTDOWN_SECONDS
        const val MIN_STILL_WATCHING_AFTER = SyncedPlayerExtras.MIN_STILL_WATCHING_AFTER
        const val MAX_STILL_WATCHING_AFTER = SyncedPlayerExtras.MAX_STILL_WATCHING_AFTER
        const val MIN_THRESHOLD_PERCENT = NextEpisodeCardRules.MIN_PERCENT
        const val MAX_THRESHOLD_PERCENT = NextEpisodeCardRules.MAX_PERCENT
        const val MAX_THRESHOLD_MINUTES = NextEpisodeCardRules.MAX_MINUTES_BEFORE_END
        const val MIN_MOVIE_THRESHOLD_PERCENT = PostPlayRules.MIN_MOVIE_THRESHOLD_PERCENT
        const val MAX_MOVIE_THRESHOLD_PERCENT = PostPlayRules.MAX_MOVIE_THRESHOLD_PERCENT
    }
}

/**
 * Settings › Playback's values. [thresholds]: both Up Next thresholds as stored
 * ([SyncedPlayerExtras.thresholds]), so the one not chosen keeps its value on screen.
 */
internal fun PlayerExtrasSettings.toPlaybackSummary(
    thresholds: Pair<NextEpisodeCardRules.Threshold.Percent, NextEpisodeCardRules.Threshold.MinutesBeforeEnd> = Pair(
        threshold as? NextEpisodeCardRules.Threshold.Percent ?: NextEpisodeCardRules.Threshold.Percent(99f),
        threshold as? NextEpisodeCardRules.Threshold.MinutesBeforeEnd ?: NextEpisodeCardRules.Threshold.MinutesBeforeEnd(2f),
    ),
) = PlaybackSettingsSummary(
    skipButton = skipButton,
    autoSkipIntro = SkipSegmentKind.INTRO in autoSkip,
    autoSkipRecap = SkipSegmentKind.RECAP in autoSkip,
    autoSkipOutro = SkipSegmentKind.OUTRO in autoSkip,
    autoSkipMovieCredits = SkipSegmentKind.MOVIE_CREDITS in autoSkip,
    autoPlayNextEpisode = autoPlayNextEpisode,
    countdownSeconds = countdownSeconds,
    stillWatching = stillWatching,
    stillWatchingAfter = stillWatchingAfter,
    postPlay = postPlay,
    bestMatchPreview = bestMatchPreview,
    readyCheck = readyCheck,
    thresholdByPercent = threshold is NextEpisodeCardRules.Threshold.Percent,
    thresholdPercent = thresholds.first.percent,
    thresholdMinutes = thresholds.second.minutes,
    postPlayMovieThresholdPercent = postPlayMovieThresholdPercent,
)

/** These settings with [summary]'s switches and timings; the rest (Anime-Skip, the source rules, …) as they are. */
internal fun PlayerExtrasSettings.with(summary: PlaybackSettingsSummary) = copy(
    skipButton = summary.skipButton,
    autoSkip = buildSet {
        if (summary.autoSkipIntro) add(SkipSegmentKind.INTRO)
        if (summary.autoSkipRecap) add(SkipSegmentKind.RECAP)
        if (summary.autoSkipOutro) add(SkipSegmentKind.OUTRO)
        if (summary.autoSkipMovieCredits) add(SkipSegmentKind.MOVIE_CREDITS)
    },
    autoPlayNextEpisode = summary.autoPlayNextEpisode,
    countdownSeconds = summary.countdownSeconds,
    stillWatching = summary.stillWatching,
    stillWatchingAfter = summary.stillWatchingAfter,
    postPlay = summary.postPlay,
    bestMatchPreview = summary.bestMatchPreview,
    readyCheck = summary.readyCheck,
    threshold = if (summary.thresholdByPercent) NextEpisodeCardRules.Threshold.Percent(summary.thresholdPercent)
    else NextEpisodeCardRules.Threshold.MinutesBeforeEnd(summary.thresholdMinutes),
    postPlayMovieThresholdPercent = summary.postPlayMovieThresholdPercent,
)

/**
 * One playback's skip segments and Up Next timing. The player asks [at] every time the position
 * moves and does what it says.
 */
class PlaybackExtrasSession internal constructor(
    private val extras: PlaybackExtras,
    private val hasNext: Boolean,
    private val isMovie: Boolean,
) {
    /** How many skippable parts were found (0 when none of the providers knows the title). */
    val segmentCount: Int get() = extras.segments.size

    /**
     * This session with skippable parts named by the file's chapters ("Intro", "Recap", "End
     * Credits"), for when IntroDB, AniSkip and Anime-Skip have nothing, as the Android TV's
     * `chapterSkipFallback` does: the lowest-priority source. [starts] are in seconds, with
     * [titles] beside them ("" for an unnamed chapter); [durationSec] is the file's length. Null
     * when the providers found parts, the Skip button is off, or no chapter names one.
     */
    fun withChapters(starts: List<Double>, titles: List<String>, durationSec: Double): PlaybackExtrasSession? {
        if (extras.segments.isNotEmpty() || !extras.settings.skipButton || durationSec <= 0.0) return null
        val durationMs = (durationSec * 1_000).toLong()
        val chapters = starts.mapIndexed { index, start ->
            Chapter(startMs = (start * 1_000).toLong(), title = titles.getOrNull(index)?.takeIf { it.isNotBlank() })
        }
        val segments = ChapterRules.skipParts(ChapterRules.normalize(chapters, durationMs), durationMs, isMovie).mapNotNull { part ->
            SkipSegment.kindOf(part.type)?.let { SkipSegment(it, part.startSec, part.endSec, ChapterRules.SKIP_PROVIDER) }
        }
        if (segments.isEmpty()) return null
        return PlaybackExtrasSession(PlaybackExtras(segments, extras.settings, hasNext, isMovie), hasNext, isMovie)
    }

    /** This playback ends on a recommendation: a movie, or a show's last aired episode, with the profile's recommendations on. */
    val usesPostPlay: Boolean get() = extras.usesPostPlay

    fun at(positionSec: Double, durationSec: Double): PlaybackMoment {
        val state = extras.at(positionSec, durationSec)
        val button = state.button
        return PlaybackMoment(
            autoSkip = state.autoSkipTo != null,
            autoSkipTarget = state.autoSkipTo ?: 0.0,
            autoSkipNote = state.autoSkipped?.let { "Skipped ${noun(it.kind)}" } ?: "",
            hasButton = button != null,
            buttonLabel = button?.label ?: "",
            buttonTarget = button?.targetSec ?: 0.0,
            buttonStart = button?.segment?.startSec ?: 0.0,
            buttonAutoHideMs = button?.autoHideMs ?: 0,
            upNext = state.upNext,
            countdownMayStart = state.countdownMayStart,
            postPlayPrefetch = state.postPlayPrefetch,
            postPlay = state.postPlay,
            preloadNext = state.preloadNext,
            buttonReportId = button?.segment?.takeIf(SkipMarkerRules::canReport)?.sourceId.orEmpty(),
        )
    }

    private fun noun(kind: SkipSegmentKind): String = when (kind) {
        SkipSegmentKind.INTRO -> "intro"
        SkipSegmentKind.RECAP -> "recap"
        SkipSegmentKind.OUTRO -> "ending"
        SkipSegmentKind.MOVIE_CREDITS -> "credits"
        SkipSegmentKind.POST_CREDITS, SkipSegmentKind.OTHER -> "segment"
    }
}

/** What the player does at one position. */
class PlaybackMoment(
    /** Seek to [autoSkipTarget] now: a segment the profile skips automatically began. */
    val autoSkip: Boolean,
    val autoSkipTarget: Double,
    /** "Skipped intro", to show briefly. */
    val autoSkipNote: String,
    /** The Skip button shows (until it hides itself after [buttonAutoHideMs]). */
    val hasButton: Boolean,
    val buttonLabel: String,
    val buttonTarget: Double,
    /** Where its segment starts: a new value is a new segment, whose button shows afresh. */
    val buttonStart: Double,
    val buttonAutoHideMs: Int,
    /** The Up Next card shows. */
    val upNext: Boolean,
    /** Its countdown may run (with autoplay on). */
    val countdownMayStart: Boolean,
    /** Look up the recommendation that ends a movie now (`FetchKit.postPlay`), so it's ready when it shows. */
    val postPlayPrefetch: Boolean,
    /** The recommendation shows. */
    val postPlay: Boolean,
    /**
     * Ask for the next episode's sources now, so it starts sooner (the profile's "Preload next
     * episode sources", as on the Android TV).
     */
    val preloadNext: Boolean,
    /**
     * The Skip button's marker can be reported as wrong with [FetchKit.reportSkipMarker] (an
     * AniSkip one, by its id); empty when it can't, or there's no button.
     */
    val buttonReportId: String = "",
)

/** A subtitle an addon offers for the playing video. */
class AddonSubtitleSummary internal constructor(internal val source: SourcedSubtitle) {
    val url: String get() = source.url
    /** As the addon sent it ("eng", "pt-BR"). */
    val language: String get() = source.language
    /** "English", in the device's language; "Unknown" when the addon didn't say. */
    val languageName: String get() = source.language.takeIf { it.isNotBlank() }?.let(::languageCodeToName) ?: "Unknown"
    val addonName: String get() = source.addon
}

/** A subtitle track in the playing file, as the player lists it. */
class FileSubtitleTrack(val id: Int, val language: String?, val forced: Boolean)

/** What the player does with subtitles: wait, turn them off, show a file's track or load an addon's. */
class SubtitleDecision internal constructor(
    /** Ask again once the addons have answered. */
    val wait: Boolean,
    val off: Boolean,
    /** The file's track to show, when neither [wait], [off] nor [addon]. */
    val fileTrackId: Int,
    val addon: AddonSubtitleSummary?,
)

/**
 * One playback's subtitle choices: the profile's synced subtitle languages and "Subtitles turn
 * on" (the Android TV's), with this Apple TV's language for "Same as the TV".
 */
class SubtitleSession internal constructor(internal val preferences: SubtitlePreferences) {
    /** The profile wants a full subtitle list (not "list only these languages"). */
    val listsEveryLanguage: Boolean get() = !preferences.showOnlyPreferred

    /** The automatic choice, made once the file's tracks are known. */
    fun decide(fileTracks: List<FileSubtitleTrack>, audioLanguage: String?, addons: List<AddonSubtitleSummary>, addonsLoaded: Boolean): SubtitleDecision {
        val pick = SubtitlePicks.pick(
            preferences,
            fileTracks.map { FileSubtitle(it.id, it.language, it.forced) },
            audioLanguage,
            addons.map { it.source },
            addonsLoaded,
        )
        return when (pick) {
            SubtitlePick.Wait -> SubtitleDecision(wait = true, off = false, fileTrackId = 0, addon = null)
            SubtitlePick.Off -> SubtitleDecision(wait = false, off = true, fileTrackId = 0, addon = null)
            is SubtitlePick.File -> SubtitleDecision(wait = false, off = false, fileTrackId = pick.id, addon = null)
            is SubtitlePick.Addon -> SubtitleDecision(wait = false, off = false, fileTrackId = 0, addon = addons.first { it.source == pick.subtitle })
        }
    }

    internal fun order(subtitles: List<SourcedSubtitle>): List<AddonSubtitleSummary> =
        SubtitlePicks.order(subtitles, preferences).map(::AddonSubtitleSummary)
}
