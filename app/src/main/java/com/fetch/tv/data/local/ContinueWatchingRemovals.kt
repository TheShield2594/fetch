package com.fetch.tv.data.local

import androidx.compose.runtime.Immutable
import com.fetch.tv.domain.model.WatchProgress

/**
 * Titles the user removed from Continue Watching while part-watched, with when they did it.
 *
 * Removing deletes the progress here, on Trakt and on the website, but any of them can still
 * report the old resume point afterwards: a delete that didn't reach the service, or a sync that
 * read it back before the delete landed. The title then came back the next time Home rebuilt
 * Continue Watching. While a removal is stored, unfinished progress for the title that is no newer
 * than the removal stays hidden; watching it again saves newer progress, which shows as usual.
 */
@Immutable
data class ContinueWatchingRemovals(val removedAtMsByContentId: Map<String, Long> = emptyMap()) {

    /** Whether [progress] is a resume point the user already removed. */
    fun hides(progress: WatchProgress): Boolean {
        val removedAt = removedAtMsByContentId[progress.contentId.trim()] ?: return false
        return !progress.isCompleted() && progress.lastWatched <= removedAt
    }

    companion object {
        val EMPTY = ContinueWatchingRemovals()

        /** How long a removal is kept: a resume point older than this is past every Continue Watching window anyway. */
        const val KEEP_MS = 60L * 24L * 60L * 60L * 1000L

        private const val SEPARATOR = '|'

        internal fun encode(contentId: String, removedAtMs: Long): String = "${contentId.trim()}$SEPARATOR$removedAtMs"

        internal fun decode(raw: String): Pair<String, Long>? {
            val split = raw.lastIndexOf(SEPARATOR)
            if (split <= 0) return null
            val contentId = raw.substring(0, split).trim().takeIf { it.isNotEmpty() } ?: return null
            val removedAt = raw.substring(split + 1).toLongOrNull() ?: return null
            return contentId to removedAt
        }

        internal fun fromStored(raw: Set<String>): ContinueWatchingRemovals =
            ContinueWatchingRemovals(
                raw.mapNotNull(::decode)
                    .groupBy({ it.first }, { it.second })
                    .mapValues { (_, times) -> times.max() }
            )

        /** [current] with [contentId]'s removal at [removedAtMs], dropping its older entry and any past [KEEP_MS]. */
        internal fun added(current: Set<String>, contentId: String, removedAtMs: Long): Set<String> {
            val id = contentId.trim()
            return current.filterNot { stored ->
                val decoded = decode(stored) ?: return@filterNot true
                decoded.first == id || removedAtMs - decoded.second > KEEP_MS
            }.toSet() + encode(id, removedAtMs)
        }
    }
}
