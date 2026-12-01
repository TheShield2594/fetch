package com.fetch.tv.ui.screens.player

import java.net.URI

/**
 * Debrid addons often answer with a short stand-in clip instead of the file ("downloading",
 * "not cached", "403", "no matching file"). It plays like a real stream, so it has to be told
 * apart by its name or by its length against the title's runtime (#969).
 */
internal object PlaceholderClipPolicy {

    /** A clip longer than this is never taken for a placeholder by its length. */
    const val MAX_PLACEHOLDER_DURATION_MS = 5 * 60_000L

    /** File names (without extension) addons use for their stand-in clips. */
    private val PLACEHOLDER_NAMES = setOf(
        "downloading",
        "not_cached",
        "notcached",
        "uncached",
        "no_matching_file",
        "nomatchingfile",
        "no_file",
        "failed",
        "failed_download",
        "download_failed",
        "error",
        "403",
        "404",
        "500",
        "access_denied",
        "forbidden",
        "unavailable",
        "limit_reached",
        "queued",
        "magnet_error",
        "infringing_file",
    )

    enum class Verdict {
        /** The stream is a stand-in clip. */
        PLACEHOLDER,
        /** The stream is the title (or as good as known: its length rules a placeholder out). */
        REAL,
        /** Not decided yet: the duration isn't known. */
        UNKNOWN,
    }

    /**
     * Whether the stream at [url] is a placeholder: by the stand-in name of its file, or by a
     * [durationMs] of at most five minutes that is at most a third of the title's [runtimeMs].
     * The length test is skipped while the runtime is unknown, so a short special or a short
     * film isn't misjudged.
     */
    fun classify(url: String?, durationMs: Long, runtimeMs: Long?): Verdict {
        if (hasPlaceholderName(url)) return Verdict.PLACEHOLDER
        if (durationMs <= 0L) return Verdict.UNKNOWN
        if (durationMs > MAX_PLACEHOLDER_DURATION_MS) return Verdict.REAL
        val runtime = runtimeMs?.takeIf { it > 0L } ?: return Verdict.REAL
        return if (durationMs * 3 <= runtime) Verdict.PLACEHOLDER else Verdict.REAL
    }

    /** The last path segment, without its extension, is one of the known stand-in names. */
    fun hasPlaceholderName(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val path = runCatching { URI(url).rawPath }.getOrNull() ?: url.substringBefore('?').substringBefore('#')
        val segment = path.trimEnd('/').substringAfterLast('/')
        if (segment.isBlank()) return false
        val decoded = runCatching { java.net.URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
        // "not-cached", "not cached" (an encoded space) and "not_cached" are one name.
        val name = decoded.substringBeforeLast('.').trim().lowercase().replace('-', '_').replace(' ', '_')
        // A clip has a video extension; "/403" alone is a page, not a stream this player opens.
        val extension = decoded.substringAfterLast('.', "").lowercase()
        if (extension !in VIDEO_EXTENSIONS) return false
        return name in PLACEHOLDER_NAMES
    }

    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "m4v", "mov", "ts")
}
