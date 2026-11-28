package com.fetch.tv.data.youtube

import com.fetch.tv.core.profile.ProfileManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The videos queued to play next on YouTube ("Play next", "Add to queue"). Held for the app
 * session rather than by the YouTube screen, so leaving YouTube and coming back keeps the queue;
 * it is each profile's own, and is gone when the app closes.
 */
@Singleton
class YouTubeQueueStore @Inject constructor(
    private val profileManager: ProfileManager
) {
    @Volatile
    private var held: Pair<Int, List<YouTubeVideo>>? = null

    /** The active profile's queue; empty when the queue held is another profile's. */
    fun get(): List<YouTubeVideo> =
        held?.takeIf { it.first == profileManager.currentProfileId() }?.second.orEmpty()

    fun set(queue: List<YouTubeVideo>) {
        held = profileManager.currentProfileId() to queue
    }
}
