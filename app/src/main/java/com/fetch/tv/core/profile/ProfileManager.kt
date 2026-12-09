package com.fetch.tv.core.profile

import android.content.Context
import android.util.Log
import com.fetch.tv.R
import com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
import com.fetch.tv.data.local.ProfileDataStore
import com.fetch.tv.data.local.ProfileDataStoreFactory
import com.fetch.tv.data.local.ProfileLockStateDataStore
import com.fetch.tv.data.local.ProfileRestrictionsDataStore
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.domain.model.UserProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProfileManager @Inject constructor(
    private val profileDataStore: ProfileDataStore,
    private val factory: ProfileDataStoreFactory,
    private val credentialStores: Set<@JvmSuppressWildcards ProfileScopedCredentialStore>,
    private val profileLockStateDataStore: ProfileLockStateDataStore,
    private val profileRestrictionsDataStore: ProfileRestrictionsDataStore,
    private val screenTimeStore: com.fetch.tv.core.parental.ScreenTimeStore,
    private val profileDatabaseData: com.fetch.tv.data.local.db.ProfileDatabaseData,
    private val pendingPushes: com.fetch.tv.core.sync.PendingPushTracker,
    private val pendingCleanup: PendingProfileCleanup,
    @ApplicationContext private val context: Context
) {
    companion object {
        const val MAX_PROFILES = 6
        private const val PROFILE_LIST_UPDATE_TIMEOUT_MS = 5_000L
        private const val TAG = "ProfileManager"
    }

    private val cleanupMutex = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val activeProfileId: StateFlow<Int> = profileDataStore.activeProfileId
        .stateIn(scope, SharingStarted.Eagerly, 1)

    val activeProfileReady: StateFlow<Boolean> = profileDataStore.activeProfileId
        .map { true }
        .stateIn(scope, SharingStarted.Eagerly, false)

    val hasEverSelectedProfile: StateFlow<Boolean> = profileDataStore.hasEverSelectedProfile
        .stateIn(scope, SharingStarted.Eagerly, false)

    val rememberLastProfileEnabled: StateFlow<Boolean> = profileDataStore.rememberLastProfileEnabled
        .stateIn(scope, SharingStarted.Eagerly, false)

    val confirmExitEnabled: StateFlow<Boolean> = profileDataStore.confirmExitEnabled
        .stateIn(scope, SharingStarted.Eagerly, false)

    val startupSplashEnabled: StateFlow<Boolean> = profileDataStore.startupSplashEnabled
        .stateIn(scope, SharingStarted.Eagerly, true)

    val profiles: StateFlow<List<UserProfile>> = profileDataStore.profilesList
        .stateIn(scope, SharingStarted.Eagerly, listOf(
            UserProfile(id = 1, name = context.getString(R.string.profile_default_name, 1), avatarColorHex = "#1E88E5")
        ))

    /**
     * The profile list read from disk, or null before it has been read. Unlike [profiles] there is
     * no placeholder, and readiness and value arrive together as one state, so a decision that
     * depends on every profile (such as whether a sibling is restricted) can't see "loaded" paired
     * with the primary-only placeholder.
     */
    val loadedProfiles: StateFlow<List<UserProfile>?> = profileDataStore.profilesList
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** The active profile id read from disk, or null before it has been read (see [loadedProfiles]). */
    val loadedActiveProfileId: StateFlow<Int?> = profileDataStore.activeProfileId
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** True while the active profile is a Simple profile; see [UserProfile.isSimple]. */
    val activeProfileSimple: StateFlow<Boolean> = combine(profileDataStore.profilesList, profileDataStore.activeProfileId) { list, id ->
        list.find { it.id == id }?.isSimple == true
    }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val sessionRef = java.util.concurrent.atomic.AtomicReference(ProfileSession(activeProfileId.value))

    /**
     * The active profile's [ProfileSession]. A new session (with empty caches) replaces the old
     * one on every change of active profile and when the profile is deleted, so per-profile
     * in-memory state is dropped with the profile it belongs to rather than cleared by hand.
     */
    val activeSession: ProfileSession
        get() {
            val id = activeProfileId.value
            while (true) {
                val current = sessionRef.get()
                if (current.profileId == id) return current
                val next = ProfileSession(id)
                if (sessionRef.compareAndSet(current, next)) return next
            }
        }

    /**
     * The active profile id, read once by the caller at the start of an operation and passed
     * down explicitly. Stores and repositories take the id as a parameter instead of reading
     * the active profile themselves part way through.
     */
    fun currentProfileId(): Int = activeProfileId.value

    val activeProfile: UserProfile?
        get() = profiles.value.find { it.id == activeProfileId.value }

    val isPrimaryProfileActive: Boolean
        get() = activeProfileId.value == 1

    /** [isPrimaryProfileActive] as a flow, for screens that follow a profile switch. */
    val primaryProfileActive: kotlinx.coroutines.flow.Flow<Boolean> =
        activeProfileId.map { it == 1 }.distinctUntilChanged()

    val canCreateProfile: Boolean
        get() = profiles.value.size < MAX_PROFILES

    init {
        // A delete whose cleanup didn't finish last time is finished now, before anyone can be
        // given its slot.
        scope.launch {
            runSuspendCatching { retryPendingCleanups() }
                .onFailure { Log.w(TAG, "Couldn't retry unfinished profile cleanups", it) }
        }
        // A fresh session on every change of active profile, including A -> B -> A, so a session
        // never carries over from an earlier period of the same profile.
        scope.launch {
            profileDataStore.activeProfileId.distinctUntilChanged().collect { id -> sessionRef.set(ProfileSession(id)) }
        }
        // A deleted profile's stores are refused by the factory until the id is reused.
        // createProfile says so for a profile made here; a profile that comes back another way
        // (a sync pull re-adding the id) is noticed here: once the list has been seen without a
        // deleted id, the id showing up again means it is a profile again.
        scope.launch {
            val goneDeletedIds = mutableSetOf<Int>()
            profileDataStore.profilesList.collect { list ->
                val ids = list.mapTo(mutableSetOf()) { it.id }
                for (id in 2..MAX_PROFILES) {
                    when {
                        !factory.isProfileDeleted(id) -> goneDeletedIds.remove(id)
                        id !in ids -> goneDeletedIds.add(id)
                        goneDeletedIds.remove(id) -> factory.markProfileCreated(id)
                    }
                }
            }
        }
    }

    /**
     * The stored profile list, waiting for it to load. [profiles] starts as a primary-only
     * placeholder, so a change made right after start (a website sync, say) must not decide
     * from it: a delete would miss the profile and a create would reuse a taken slot.
     */
    private suspend fun storedProfiles(): List<UserProfile> = loadedProfiles.filterNotNull().first()

    suspend fun setActiveProfile(id: Int) {
        val exists = storedProfiles().any { it.id == id }
        if (exists) {
            profileDataStore.setActiveProfile(id)
        }
    }

    suspend fun setRememberLastProfileEnabled(enabled: Boolean) {
        profileDataStore.setRememberLastProfileEnabled(enabled)
    }

    suspend fun setConfirmExitEnabled(enabled: Boolean) {
        profileDataStore.setConfirmExitEnabled(enabled)
    }

    suspend fun setStartupSplashEnabled(enabled: Boolean) {
        profileDataStore.setStartupSplashEnabled(enabled)
    }

    suspend fun createProfile(
        name: String,
        avatarColorHex: String,
        usesPrimaryAddons: Boolean = false,
        avatarId: String? = null,
        isSimple: Boolean = false
    ): UserProfile? {
        val current = storedProfiles()
        if (current.size >= MAX_PROFILES) return null

        // A slot whose last profile's data isn't all gone yet isn't given out: the new profile
        // would inherit what's left of it.
        val unfinished = retryPendingCleanups()
        val usedIds = current.map { it.id }.toSet()
        val nextId = (2..MAX_PROFILES).firstOrNull { it !in usedIds && it !in unfinished } ?: return null

        val profile = UserProfile(
            id = nextId,
            name = name.trim().ifEmpty { context.getString(R.string.profile_default_name, nextId) },
            avatarColorHex = avatarColorHex,
            usesPrimaryAddons = usesPrimaryAddons,
            avatarId = avatarId,
            isSimple = isSimple
        )
        factory.markProfileCreated(nextId)
        profileDataStore.upsertProfile(profile)
        // The same list the next id was chosen from: a create right after this one must see it.
        loadedProfiles.filterNotNull().first { entries -> entries.any { it.id == nextId } }
        return profile
    }

    /**
     * Deletes the profile in [id] and everything this TV keeps for it. Its slot is marked in
     * [PendingProfileCleanup] first and unmarked only once every step has succeeded, so a cleanup
     * cut short (an error, a file that won't delete, the app killed) is finished by
     * [retryPendingCleanups] before the slot is given to anyone else.
     */
    suspend fun deleteProfile(id: Int): Boolean {
        if (id == 1) return false
        if (storedProfiles().none { it.id == id }) return false
        pendingCleanup.mark(id)
        // Its id can be given to a new profile: nothing cached for the old one may carry over.
        sessionRef.updateAndGet { current -> if (current.profileId == id) ProfileSession(id) else current }
        val wiped = wipeProfileData(id)
        profileDataStore.deleteProfile(id)
        // A Continue Watching save that started before the cleanup above (while this
        // was still the active profile) can recreate its snapshot. Once the profile is
        // gone from the list, saves for it are skipped, so delete the snapshots again.
        withTimeoutOrNull(PROFILE_LIST_UPDATE_TIMEOUT_MS) {
            loadedProfiles.filterNotNull().first { entries -> entries.none { it.id == id } }
        }
        val snapshotsGone = withContext(Dispatchers.IO) {
            ContinueWatchingEnrichmentCache.deleteProfileFiles(context.filesDir, id)
        }
        if (wiped && snapshotsGone) {
            pendingCleanup.clear(id)
        } else {
            Log.w(TAG, "Profile $id is deleted but some of its data is still on disk; retrying later")
        }
        return true
    }

    /**
     * Finishes the cleanup of every deleted profile whose data isn't all gone yet, and answers the
     * slots still unfinished afterwards; those aren't given to a new profile. A marked slot that is
     * a profile again (its delete failed before the profile left the list) is left alone: deleting
     * it again finishes the job, and its data is in use until then.
     */
    suspend fun retryPendingCleanups(): Set<Int> = cleanupMutex.withLock {
        val pending = pendingCleanup.slots
        if (pending.isEmpty()) return@withLock emptySet()
        val listed = loadedProfiles.filterNotNull().first().mapTo(HashSet()) { it.id }
        pending.filter { it != 1 && it !in listed }.forEach { slot ->
            val done = runSuspendCatching { wipeProfileData(slot) }
                .onFailure { Log.w(TAG, "Retrying the cleanup of deleted profile $slot failed", it) }
                .getOrDefault(false)
            if (done) {
                pendingCleanup.clear(slot)
                Log.i(TAG, "Finished removing the data of deleted profile $slot")
            }
        }
        pendingCleanup.slots
    }

    /** Turns Simple on or off for one profile, without touching anything else stored for it. */
    suspend fun setSimple(profileId: Int, simple: Boolean): Boolean =
        profileDataStore.updateStoredProfile(profileId) { it.copy(isSimple = simple) }

    suspend fun updateProfile(profile: UserProfile): Boolean {
        if (storedProfiles().none { it.id == profile.id }) return false
        profileDataStore.upsertProfile(profile)
        return true
    }

    /**
     * Everything this TV keeps for [profileId] apart from its entry in the profile list. True only
     * when all of it is gone; a step that throws is left for the caller.
     */
    private suspend fun wipeProfileData(profileId: Int): Boolean {
        credentialStores.forEach { store -> store.removeProfile(profileId) }
        // A new profile can reuse this id, so its PIN and limits must not survive.
        profileLockStateDataStore.removeProfile(profileId)
        profileRestrictionsDataStore.deleteProfile(profileId)
        screenTimeStore.deleteProfile(profileId)
        return deleteProfileDataAsync(profileId)
    }

    private suspend fun deleteProfileDataAsync(profileId: Int): Boolean = withContext(Dispatchers.IO) {
        if (profileId == 1) return@withContext true

        factory.clearProfile(profileId)
        val filesGone = factory.deleteProfileFiles(profileId)
        // Unsent changes of a deleted profile must not be pushed into whoever gets its slot next.
        pendingPushes.clearProfile(profileId)
        // Its watched items, kept in the database rather than DataStore. After clearProfile, so a
        // sync still running for the profile is already refused and can't add rows back.
        profileDatabaseData.deleteProfile(profileId)

        // Continue Watching snapshots are keyed by profile id too. A new profile
        // that reuses this id must not show the deleted profile's titles on Home
        // or in the launcher's Play Next row.
        val snapshotsGone = ContinueWatchingEnrichmentCache.deleteProfileFiles(context.filesDir, profileId)

        // Left behind by versions that still ran plugins.
        val pluginCodeDir = File(context.filesDir, "plugin_code_p${profileId}")
        val pluginCodeGone = !pluginCodeDir.exists() || pluginCodeDir.deleteRecursively()

        filesGone && snapshotsGone && pluginCodeGone
    }
}
