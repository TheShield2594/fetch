package com.fetch.tv.ui.screens.player

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.fetch.tv.R
import com.fetch.tv.data.history.ResumeChoices
import com.fetch.tv.domain.model.WatchProgress
import java.util.concurrent.ConcurrentHashMap

/** Where a synced resume position came from, named in the resume prompt (#937). */
enum class ResumeOrigin(@StringRes val labelRes: Int) {
    TRAKT(R.string.resume_choice_origin_trakt),
    SIMKL(R.string.resume_choice_origin_simkl),
    MEDIA_SERVER(R.string.resume_choice_origin_server),
    OTHER(R.string.resume_choice_origin_other)
}

/**
 * Two resume positions far enough apart to ask about: this device's own, and the synced one
 * playback opened at.
 */
@Immutable
data class ResumeChoicePrompt(
    val devicePositionMs: Long,
    val otherPositionMs: Long,
    val otherOrigin: ResumeOrigin
)

/**
 * When to ask which position to resume from (#937). Synced progress wins on its timestamp, so a
 * further position from a phone moves the TV on, and an older one that synced late moves it back.
 * When this device's own position differs from it by more than [MIN_DIFFERENCE_MS], both are offered.
 */
internal object ResumeConflictPolicy {
    const val MIN_DIFFERENCE_MS = ResumeChoices.MIN_DIFFERENCE_MS

    /** Where progress with [source] came from; null for this device's own. */
    fun originOf(source: String): ResumeOrigin? = when (source) {
        WatchProgress.SOURCE_LOCAL -> null
        WatchProgress.SOURCE_TRAKT_PLAYBACK,
        WatchProgress.SOURCE_TRAKT_HISTORY,
        WatchProgress.SOURCE_TRAKT_SHOW_PROGRESS -> ResumeOrigin.TRAKT
        WatchProgress.SOURCE_SIMKL_PLAYBACK -> ResumeOrigin.SIMKL
        else -> ResumeOrigin.OTHER
    }

    /**
     * [progress]'s position in ms, preferring the saved position as resuming does; a percentage
     * alone is placed with [fallbackDurationMs]. Null when unknown.
     */
    fun positionMs(progress: WatchProgress, fallbackDurationMs: Long): Long? {
        if (progress.position > 0L) return progress.position
        val percent = progress.progressPercent ?: return null
        val duration = progress.duration.takeIf { it > 0L } ?: fallbackDurationMs.takeIf { it > 0L } ?: return null
        return (duration * (percent.coerceIn(0f, 100f) / 100f)).toLong().takeIf { it > 0L }
    }

    /**
     * The prompt for playback that opened at [other] (from [origin]) while this device saved
     * [device], or null when there is nothing worth asking: no position here, either one finished,
     * or the two are within [MIN_DIFFERENCE_MS].
     */
    fun prompt(device: WatchProgress?, other: WatchProgress, origin: ResumeOrigin): ResumeChoicePrompt? {
        // A position under the "started" mark still counts here: only a finished side is left out.
        if (device == null || device.isCompleted() || other.isCompleted()) return null
        val devicePosition = positionMs(device, other.duration) ?: return null
        val otherPosition = positionMs(other, device.duration) ?: return null
        if (!ResumeChoices.differ(devicePosition, otherPosition)) return null
        return ResumeChoicePrompt(devicePosition, otherPosition, origin)
    }
}

/** The answer given for a title, kept for the rest of the app session so it is asked once (#937). */
internal object ResumeChoiceMemory {
    private val useThisDevice = ConcurrentHashMap<String, Boolean>()

    fun key(profileId: Int, contentId: String, season: Int?, episode: Int?): String =
        "$profileId|$contentId|${season ?: ""}|${episode ?: ""}"

    /** True: this device's position was chosen; false: the synced one; null: not asked yet. */
    fun get(key: String): Boolean? = useThisDevice[key]

    fun remember(key: String, chooseThisDevice: Boolean) {
        useThisDevice[key] = chooseThisDevice
    }

    internal fun clearForTest() = useThisDevice.clear()
}
