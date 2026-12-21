package com.fetch.tv.core.player

/**
 * The player's aspect modes and how far each scales the video's surface, as the Android TV's
 * `PlayerAspectScaleUtils` does for both its players (it scales the surface view, mpv's
 * included). The Android TV keeps its own copy in `ui/screens/player`; this one is for the
 * Apple TV, whose mpv surface and AVPlayer layer are scaled the same way.
 */
object AspectScale {
    enum class Mode { ORIGINAL, FULL_SCREEN, STRETCH, SLIGHT_ZOOM, CINEMA_ZOOM, VERTICAL_STRETCH, HORIZONTAL_STRETCH }

    /** How far to scale across and down: 1 and 1 leave the fitted video as it is. */
    data class Scale(val x: Double, val y: Double)

    private val NONE = Scale(1.0, 1.0)

    /**
     * The scale for [mode] on a surface [viewAspect] wide for each unit of height, showing a
     * video [videoAspect] wide (null or 0 while it isn't known: the modes that need it wait).
     */
    fun of(mode: Mode, viewAspect: Double, videoAspect: Double?): Scale {
        if (viewAspect <= 0.0) return NONE
        val video = videoAspect?.takeIf { it > 0.0 }
        return when (mode) {
            Mode.ORIGINAL -> NONE
            Mode.FULL_SCREEN -> {
                video ?: return NONE
                val uniform = if (video > viewAspect) video / viewAspect else viewAspect / video
                Scale(uniform, uniform)
            }
            Mode.STRETCH -> {
                video ?: return NONE
                if (video > viewAspect) Scale(1.0, video / viewAspect) else Scale(viewAspect / video, 1.0)
            }
            Mode.SLIGHT_ZOOM -> Scale(1.15, 1.15)
            Mode.CINEMA_ZOOM -> Scale(1.33, 1.33)
            Mode.VERTICAL_STRETCH -> {
                video ?: return NONE
                if (video > viewAspect) (video / viewAspect).let { Scale(it, it) } else NONE
            }
            Mode.HORIZONTAL_STRETCH -> {
                video ?: return NONE
                if (video < viewAspect) (viewAspect / video).let { Scale(it, it) } else NONE
            }
        }
    }
}
