package com.fetch.tv.core.recommendations

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Titles the user removed from the launcher's Watch Next row. Google's Watch Next rules say an
 * app must stop publishing a title the user removed, so these content ids are left out of every
 * update until the user plays the title again in Fetch (#738). Kept on disk so a restart doesn't
 * bring the row back.
 */
@Singleton
class WatchNextDismissals @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val lock = Any()

    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun all(): Set<String> = synchronized(lock) {
        prefs.getStringSet(KEY_CONTENT_IDS, emptySet()).orEmpty().toSet()
    }

    fun addAll(contentIds: Collection<String>) {
        if (contentIds.isEmpty()) return
        synchronized(lock) {
            val current = all()
            val updated = current + contentIds
            if (updated.size == current.size) return
            prefs.edit { putStringSet(KEY_CONTENT_IDS, updated) }
        }
    }

    /** Returns true when [contentId] was dismissed and is now publishable again. */
    fun remove(contentId: String): Boolean = synchronized(lock) {
        val current = all()
        if (contentId !in current) return false
        prefs.edit { putStringSet(KEY_CONTENT_IDS, current - contentId) }
        true
    }

    private companion object {
        const val PREFS_NAME = "watch_next_dismissals"
        const val KEY_CONTENT_IDS = "content_ids"
    }
}
