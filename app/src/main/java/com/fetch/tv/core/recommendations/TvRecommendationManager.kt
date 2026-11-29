package com.fetch.tv.core.recommendations

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.fetch.tv.core.poster.CustomPosterScreen
import com.fetch.tv.core.poster.patternForScreen
import com.fetch.tv.core.poster.withCustomPosterArt
import com.fetch.tv.core.profile.LauncherExposureGate
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.domain.model.WatchProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

@Singleton
class TvRecommendationManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val programBuilder: ProgramBuilder,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val launcherExposureGate: LauncherExposureGate,
    private val watchNextDismissals: WatchNextDismissals
) {

    private val mutex = Mutex()
    private val syncedFingerprints = ConcurrentHashMap<String, ProgramFingerprint>()
    private val deferScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Latest progress seen while frames are on screen. Leanback IPC is deferred until playback
    // stops so the provider write does not hitch the player, and so the position is not dropped.
    private var pendingWatchNext: WatchProgress? = null

    init {
        deferScope.launch {
            isPlaybackActive.collect { active ->
                if (!active) flushPendingWatchNext()
            }
        }
    }

    private data class ProgramFingerprint(
        val title: String?,
        val position: Long,
        val duration: Long,
        val poster: String?,
        val backdrop: String?,
        val season: Int?,
        val episode: Int?,
        val watchNextType: Int
    )

    companion object {
        const val TAG = "TvRecommendation"
        val isPlaybackActive = MutableStateFlow(false)
        private val playbackActiveOwner = java.util.concurrent.atomic.AtomicReference<Any?>(null)

        /**
         * Marks playback active for [owner]. Clearing only takes effect when [owner] is the one that
         * last set it, so a player released after the next one started can't clear the flag.
         */
        fun setPlaybackActive(owner: Any, active: Boolean) {
            if (active) {
                playbackActiveOwner.set(owner)
                isPlaybackActive.value = true
            } else if (playbackActiveOwner.compareAndSet(owner, null)) {
                isPlaybackActive.value = false
            }
        }
    }

    /**
     * [newEpisodeIds] holds the [ProgramBuilder.watchNextId]s of release alerts (new episodes of
     * followed shows), which the launcher shows as "New" rather than "Next".
     */
    suspend fun updateWatchNext(items: List<WatchProgress>, newEpisodeIds: Set<String> = emptySet()) {
        if (!isTvDevice()) return
        // Watch Next is on the launcher for anyone holding the remote: on a TV with a PIN-protected
        // active profile or parental limits, publish nothing (and so clear what's there).
        mutex.withLock {
            // Decided under the lock, so an allowed update can't land after a clear that ran in between.
            val published = if (launcherExposureGate.mayExposeActiveProfile()) items else emptyList()
            withContext(Dispatchers.IO) {
                try {
                    val posterPattern = recommendationPosterPattern()
                    val existingRows = programBuilder.getAllWatchNextRows()
                    // A row the user removed from the launcher stays with browsable = 0. Remember
                    // the title and stop publishing it until it is played again in Fetch (#738).
                    watchNextDismissals.addAll(removedWatchNextContentIds(existingRows))
                    val dismissed = watchNextDismissals.all()
                    val decorated = published
                        .filter { it.contentId !in dismissed }
                        .withCustomPosterArt(posterPattern)
                    val currentInternalIds = decorated.map { programBuilder.watchNextId(it) }.toSet()
                    val existingInternalIds = existingRows.mapTo(mutableSetOf()) { it.internalId }

                    // Remove only stale programs that are no longer in CW
                    (existingInternalIds - currentInternalIds).forEach { staleId ->
                        programBuilder.removeWatchNextProgram(staleId)
                        syncedFingerprints.remove(staleId)
                    }

                    // Upsert current CW programs only if they actually changed
                    decorated.forEach { p ->
                        val id = programBuilder.watchNextId(p)
                        val isNewEpisode = id in newEpisodeIds
                        val newFingerprint = ProgramFingerprint(
                            title = p.name,
                            position = p.position,
                            duration = p.duration,
                            poster = p.poster,
                            backdrop = p.backdrop,
                            season = p.season,
                            episode = p.episode,
                            watchNextType = watchNextTypeFor(p, isNewEpisode)
                        )
                        val oldFingerprint = syncedFingerprints[id]
                        if (oldFingerprint != null &&
                            oldFingerprint.title == newFingerprint.title &&
                            oldFingerprint.poster == newFingerprint.poster &&
                            oldFingerprint.backdrop == newFingerprint.backdrop &&
                            oldFingerprint.season == newFingerprint.season &&
                            oldFingerprint.episode == newFingerprint.episode &&
                            oldFingerprint.duration == newFingerprint.duration &&
                            oldFingerprint.watchNextType == newFingerprint.watchNextType &&
                            abs(oldFingerprint.position - newFingerprint.position) < 2_000L
                        ) {
                            // No meaningful change: skip database update to prevent waking up launcher
                            return@forEach
                        }

                        val program = programBuilder.buildWatchNextProgram(p, isNewEpisode)
                        programBuilder.upsertWatchNextProgram(program, id)
                        syncedFingerprints[id] = newFingerprint
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "updateWatchNext failed", e)
                }
            }
        }
    }

    suspend fun updateSingleWatchNextProgram(progress: WatchProgress) {
        if (!isTvDevice()) return
        mutex.withLock {
            pendingWatchNext = progress
            if (isPlaybackActive.value) return@withLock
            pendingWatchNext = null
            upsertSingleWatchNextLocked(progress)
        }
    }

    private suspend fun flushPendingWatchNext() {
        if (!isTvDevice()) return
        mutex.withLock {
            if (isPlaybackActive.value) return@withLock
            val progress = pendingWatchNext ?: return@withLock
            pendingWatchNext = null
            upsertSingleWatchNextLocked(progress)
        }
    }

    private suspend fun upsertSingleWatchNextLocked(progress: WatchProgress) {
        withContext(Dispatchers.IO) {
            if (isPlaybackActive.value) {
                pendingWatchNext = progress
                return@withContext
            }
            try {
                if (!launcherExposureGate.mayExposeActiveProfile()) {
                    // Locked or restricted since the rows went up: clear them rather than leave them.
                    programBuilder.getAllWatchNextInternalIds().forEach { staleId ->
                        programBuilder.removeWatchNextProgram(staleId)
                        syncedFingerprints.remove(staleId)
                    }
                    return@withContext
                }
                val decorated = progress.withCustomPosterArt(recommendationPosterPattern())
                val id = programBuilder.watchNextId(decorated)
                // Playing a title again in Fetch is what brings back a row the user removed
                // from the launcher (#738).
                if (watchNextDismissals.remove(decorated.contentId)) {
                    syncedFingerprints.remove(id)
                }
                val newFingerprint = ProgramFingerprint(
                    title = decorated.name,
                    position = decorated.position,
                    duration = decorated.duration,
                    poster = decorated.poster,
                    backdrop = decorated.backdrop,
                    season = decorated.season,
                    episode = decorated.episode,
                    watchNextType = watchNextTypeFor(decorated, isNewEpisode = false)
                )
                val oldFingerprint = syncedFingerprints[id]
                if (oldFingerprint != null &&
                    oldFingerprint.title == newFingerprint.title &&
                    oldFingerprint.poster == newFingerprint.poster &&
                    oldFingerprint.backdrop == newFingerprint.backdrop &&
                    oldFingerprint.season == newFingerprint.season &&
                    oldFingerprint.episode == newFingerprint.episode &&
                    oldFingerprint.duration == newFingerprint.duration &&
                    oldFingerprint.watchNextType == newFingerprint.watchNextType &&
                    abs(oldFingerprint.position - newFingerprint.position) < 2_000L
                ) {
                    return@withContext
                }

                val program = programBuilder.buildWatchNextProgram(decorated)
                programBuilder.upsertWatchNextProgram(program, id, replaceRemoved = true)
                syncedFingerprints[id] = newFingerprint
                // One row per title: the previous episode's row goes when the next one goes up,
                // instead of both showing until the next full sync prunes it.
                programBuilder.removeWatchNextByContentId(decorated.contentId, exceptInternalId = id)
                    .forEach { syncedFingerprints.remove(it) }
            } catch (e: Exception) {
                Log.w(TAG, "updateSingleWatchNextProgram failed", e)
            }
        }
    }

    private suspend fun recommendationPosterPattern(): String {
        val pattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
        val screens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
        return patternForScreen(pattern, CustomPosterScreen.TV_RECOMMENDATIONS, screens)
    }

    suspend fun onProgressRemoved(contentId: String) {
        if (!isTvDevice()) return
        mutex.withLock {
            pendingWatchNext?.let { pending ->
                if (watchNextIdMatchesContentId(programBuilder.watchNextId(pending), contentId)) {
                    pendingWatchNext = null
                }
            }
            withContext(Dispatchers.IO) {
                try {
                    programBuilder.removeWatchNextByContentId(contentId)
                    syncedFingerprints.keys.removeAll { watchNextIdMatchesContentId(it, contentId) }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun isTvDevice(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}
