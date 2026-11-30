package com.fetch.tv.data.simkl

import android.util.Log
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.tracking.TrackingRefreshIntent
import com.fetch.tv.core.util.runSuspendCatching
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class SimklSyncRepository @Inject constructor(
    private val engine: SimklSyncEngine,
    private val storage: SimklSyncStorage,
    private val authRepository: SimklAuthRepository,
    private val authStorage: SimklAuthStorage,
    private val profileManager: ProfileManager
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadMutex = Mutex()
    private val snapshotMutex = Mutex()
    private val refreshGate = SimklRefreshGate()
    private val _state = MutableStateFlow(SimklSyncState())
    private val _projection = MutableStateFlow(SimklSnapshotProjection.Empty)
    /**
     * [_projection] and the profile it was loaded for, as one value (#905): a reader never sees
     * one profile's projection under another's id. The profile is null while a switch loads.
     */
    private val ownedProjection = MutableStateFlow<Pair<Int?, SimklSnapshotProjection>>(null to SimklSnapshotProjection.Empty)
    private val loadedProfileId: Int?
        get() = ownedProjection.value.first

    /**
     * [profileId] as the owner of a projection built from its saved snapshot, when it is the
     * profile loaded; otherwise nobody's, and the pending load of the active profile replaces it.
     */
    private fun ownerIfLoaded(profileId: Int): Int? = profileId.takeIf { loadedProfileId == it }

    /** Shows [projection] as [owner]'s: the two are published together, in one value. */
    private fun publishProjection(projection: SimklSnapshotProjection, owner: Int?) {
        _projection.value = projection
        ownedProjection.value = owner to projection
    }
    private var profileGeneration = 0L

    /**
     * Held while [_state] and [_projection] are published together, by the profile-switch reset
     * as well as every write. A publish checks that its profile is still active inside this lock,
     * so a switch can't land between its two writes and leave one profile's data on another.
     */
    private val publishLock = Any()

    val state: StateFlow<SimklSyncState> = _state.asStateFlow()
    internal val projection: StateFlow<SimklSnapshotProjection> = _projection.asStateFlow()

    /** [projection] with the profile it was loaded for (#905); nothing while a switch loads the next. */
    internal val projectionByProfile: Flow<Pair<Int, SimklSnapshotProjection>> =
        ownedProjection.map { (profileId, projection) -> profileId?.let { it to projection } }.filterNotNull()

    /**
     * The active profile's projection (#911). [projection] is reset for a new profile by the
     * collector below, in this repository's own scope, so a reader that restarts on the same
     * switch can subscribe first and be handed the previous profile's projection as the new
     * one's. This flow is silent from the switch until the new profile's projection is loaded.
     */
    internal val activeProjection: Flow<SimklSnapshotProjection> =
        combine(ownedProjection, profileManager.activeProfileId) { (owner, projection), active ->
            projection.takeIf { owner == active }
        }.filterNotNull()

    /** The active profile's projection now; empty while a switch loads the next one. */
    internal fun activeProjectionNow(): SimklSnapshotProjection {
        val (owner, projection) = ownedProjection.value
        return if (owner == profileManager.activeProfileId.value) projection else SimklSnapshotProjection.Empty
    }

    init {
        scope.launch {
            profileManager.activeProfileId.collect { profileId ->
                if (loadedProfileId != profileId) {
                    synchronized(publishLock) {
                        profileGeneration += 1L
                        _state.value = SimklSyncState()
                        publishProjection(SimklSnapshotProjection.Empty, owner = null)
                    }
                    loadProfile(profileId)
                }
            }
        }
    }

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        val profileId = profileManager.activeProfileId.value
        if (loadedProfileId != profileId) loadProfile(profileId)
    }

    fun refreshAsync(intent: TrackingRefreshIntent) {
        scope.launch { refresh(intent) }
    }

    suspend fun refresh(intent: TrackingRefreshIntent) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        refreshGate.runIfNeeded(
            profileGeneration = generation,
            shouldRun = {
                val current = _state.value
                profileId == profileManager.activeProfileId.value &&
                    generation == profileGeneration &&
                    authStorage.state.value.isAuthenticated &&
                    shouldRunSimklRefresh(
                        intent = intent,
                        lastCheckedAtEpochMs = current.snapshot.lastCheckedAtEpochMs,
                        nowEpochMs = System.currentTimeMillis(),
                        hasError = current.errorMessage != null
                    )
            }
        ) {
            refreshSnapshot(profileId, generation)
        }
    }

    suspend fun clearCurrentProfile() = withContext(Dispatchers.IO) {
        val profileId = profileManager.activeProfileId.value
        profileGeneration += 1L
        storage.remove(profileId)
        synchronized(publishLock) {
            if (profileId == profileManager.activeProfileId.value) {
                publishProjection(SimklSnapshotProjection.Empty, owner = profileId)
                _state.value = SimklSyncState(hasLoaded = true)
            }
        }
    }

    suspend fun removeProfile(profileId: Int) = withContext(Dispatchers.IO) {
        if (profileId == profileManager.activeProfileId.value) {
            clearCurrentProfile()
        } else {
            storage.remove(profileId)
        }
    }

    /** With [profileId], nothing changes unless that profile is still the active one (#837). */
    suspend fun removePlaybackSessions(sessionIds: Set<Long>, profileId: Int? = null) = withContext(Dispatchers.IO) {
        if (sessionIds.isEmpty()) return@withContext
        ensureLoaded()
        snapshotMutex.withLock {
            val activeProfileId = profileManager.activeProfileId.value
            if (profileId != null && profileId != activeProfileId) return@withLock
            val profileId = activeProfileId
            val base = persistedSnapshot(profileId)
            val playback = base.playback.filterNot { session -> session.id in sessionIds }
            if (playback.size == base.playback.size) return@withLock
            val snapshot = base.copy(playback = playback)
            val projection = buildProjection(snapshot)
            storage.save(profileId, encodeSnapshot(snapshot))
            publishIfCurrent(profileId, null, snapshot, projection)
        }
    }

    /**
     * [expectedProfileId] is the profile the scrobble was sent for: when another one is active
     * by the time the answer arrives, the result belongs to neither and is dropped.
     */
    internal suspend fun commitScrobble(
        result: SimklScrobbleResult,
        expectedProfileId: Int? = null
    ) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        snapshotMutex.withLock {
            if (expectedProfileId != null && profileId != expectedProfileId) return@withLock
            if (!isCurrent(profileId, generation)) return@withLock
            val base = persistedSnapshot(profileId)
            val snapshot = base.applyScrobbleResult(
                result = result,
                committedAtEpochMs = System.currentTimeMillis()
            )
            if (snapshot == base) return@withLock
            val projection = buildProjection(snapshot)
            storage.save(profileId, encodeSnapshot(snapshot))
            publishIfCurrent(profileId, generation, snapshot, projection)
        }
    }

    internal suspend fun commitMutation(receipt: SimklMutationReceipt) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        snapshotMutex.withLock {
            if (!isCurrent(profileId, generation)) return@withLock
            val base = persistedSnapshot(profileId)
            val snapshot = base.applyMutationReceipt(
                receipt = receipt,
                committedAtEpochMs = System.currentTimeMillis()
            )
            if (snapshot == base) return@withLock
            val projection = buildProjection(snapshot)
            storage.save(profileId, encodeSnapshot(snapshot))
            publishIfCurrent(profileId, generation, snapshot, projection)
        }
    }

    private suspend fun loadProfile(profileId: Int) = loadMutex.withLock {
        if (loadedProfileId == profileId) return@withLock
        val snapshot = persistedSnapshot(profileId)
        val projection = buildProjection(snapshot)
        synchronized(publishLock) {
            if (profileId == profileManager.activeProfileId.value) {
                publishProjection(projection, owner = profileId)
                _state.value = SimklSyncState(snapshot = snapshot, hasLoaded = true)
            }
        }
    }

    private suspend fun refreshSnapshot(profileId: Int, generation: Long) = snapshotMutex.withLock {
        synchronized(publishLock) {
            if (!isCurrent(profileId, generation)) return@withLock
            _state.value = _state.value.copy(isLoading = true, errorMessage = null)
        }
        // Like the commits, sync from this profile's saved snapshot, never from the shown state.
        val previous = persistedSnapshot(profileId)
        val result = try {
            engine.synchronize(previous)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(TAG, "Simkl sync failed", error)
            synchronized(publishLock) {
                if (isCurrent(profileId, generation)) {
                    _state.value = _state.value.copy(
                        isLoading = false,
                        hasLoaded = true,
                        errorMessage = error.message ?: "Unable to sync Simkl"
                    )
                }
            }
            return@withLock
        }
        if (!isCurrent(profileId, generation)) return@withLock
        // Simkl publishes a new position on /sync/playback a moment after it answers a stop or a
        // pause, so a read that follows the user's own write can still describe the previous viewing.
        // Keep our own newer rows over the fetched ones; the account stays authoritative for the rest.
        val merged = result.copy(
            playback = mergeFetchedPlayback(result.playback, previous.playback)
        )
        // Null when nothing the projection reads changed: the one already shown is kept.
        val projection = if (
            merged.entries === previous.entries &&
            merged.playback === previous.playback
        ) {
            null
        } else {
            buildProjection(merged)
        }
        authRepository.synchronizeUserSettings(merged.activities?.settings?.all)
        if (!isCurrent(profileId, generation)) return@withLock
        storage.save(profileId, encodeSnapshot(merged))
        synchronized(publishLock) {
            if (isCurrent(profileId, generation)) {
                if (projection != null) publishProjection(projection, owner = ownerIfLoaded(profileId))
                _state.value = SimklSyncState(snapshot = merged, hasLoaded = true)
            }
        }
    }

    private fun isCurrent(profileId: Int, generation: Long): Boolean =
        profileId == profileManager.activeProfileId.value && generation == profileGeneration

    /**
     * The snapshot saved for [profileId]. Writes start from this rather than from [_state]: a
     * profile switch replaces [_state] without taking [snapshotMutex], so reading it could
     * start one profile's write from another profile's snapshot. Every change is saved before
     * it is published, so the saved copy is never behind the in-memory one.
     */
    private suspend fun persistedSnapshot(profileId: Int): SimklSyncSnapshot =
        storage.load(profileId)
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { payload ->
                runSuspendCatching { decodeSnapshot(payload) }
                    .onFailure { error -> Log.w(TAG, "Unable to decode Simkl snapshot", error) }
                    .getOrNull()
            }
            ?: SimklSyncSnapshot()

    /** Shows a saved [snapshot] only while [profileId] (and [generation], when given) is still active. */
    private fun publishIfCurrent(
        profileId: Int,
        generation: Long?,
        snapshot: SimklSyncSnapshot,
        projection: SimklSnapshotProjection
    ) {
        synchronized(publishLock) {
            val stillCurrent = if (generation == null) {
                profileId == profileManager.activeProfileId.value
            } else {
                isCurrent(profileId, generation)
            }
            if (!stillCurrent) return
            publishProjection(projection, owner = ownerIfLoaded(profileId))
            _state.value = _state.value.copy(snapshot = snapshot)
        }
    }

    fun invalidateProjections(animeIdPreference: SimklAnimeIdPreference? = null) {
        animeIdPreference?.let { preference -> SimklAnimeIdPreferenceHolder.current = preference }
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        scope.launch {
            snapshotMutex.withLock {
                if (!isCurrent(profileId, generation)) return@withLock
                val current = _state.value
                val projection = buildProjection(current.snapshot)
                synchronized(publishLock) {
                    if (!isCurrent(profileId, generation) || current.snapshot !== _state.value.snapshot) {
                        return@withLock
                    }
                    publishProjection(projection, owner = ownerIfLoaded(profileId))
                    _state.value = current.copy(projectionVersion = current.projectionVersion + 1L)
                }
            }
        }
    }

    private suspend fun buildProjection(snapshot: SimklSyncSnapshot): SimklSnapshotProjection =
        withContext(Dispatchers.Default) { SimklSnapshotProjection.create(snapshot) }

    private suspend fun decodeSnapshot(payload: String): SimklSyncSnapshot =
        withContext(Dispatchers.Default) { json.decodeFromString(payload) }

    private suspend fun encodeSnapshot(snapshot: SimklSyncSnapshot): String =
        withContext(Dispatchers.Default) { json.encodeToString(snapshot) }

    private companion object {
        const val TAG = "SimklSync"
    }
}
