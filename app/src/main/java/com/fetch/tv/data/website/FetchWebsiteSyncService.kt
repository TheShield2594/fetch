package com.fetch.tv.data.website

import android.util.Log
import androidx.annotation.VisibleForTesting
import com.fetch.tv.BuildConfig
import com.fetch.tv.core.lifecycle.AppForeground
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.sync.AddonSyncService
import com.fetch.tv.core.sync.CollectionSyncService
import com.fetch.tv.core.sync.HomeCatalogSettingsSyncService
import com.fetch.tv.core.sync.ProfileSettingsSyncService
import com.fetch.tv.core.sync.SyncHomeCatalogPayload
import com.fetch.tv.core.sync.backend.SyncAddon
import com.fetch.tv.core.sync.shouldExcludePreferenceFromProfileSettingsSync
import com.fetch.tv.data.local.ProfileDataStore
import com.fetch.tv.data.local.ProfileLockStateDataStore
import com.fetch.tv.data.local.ProfileRestrictionsDataStore
import com.fetch.tv.data.local.KidsRules
import com.fetch.tv.data.local.ProfileRestrictions
import com.fetch.tv.domain.model.UserProfile
import com.fetch.tv.data.repository.AddonRepositoryImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.core.util.runSuspendCatching

private const val TAG = "FetchWebsiteSync"

/** How long a profile token from the website is trusted here; the website issues them for 12 hours. */
private const val PROFILE_TOKEN_TTL_MS = 11L * 60 * 60 * 1000
/** The parent's profile, which has no kids rules. */
private const val PRIMARY_SLOT = 1
/** [FetchWebsiteStore.listBase] kinds. */
private const val ADDONS_BASE = "addons"
private const val HOME_BASE = "home"

/**
 * How often a TV on screen asks whether the active profile's settings changed on the website
 * (#1027). Unchanged, the answer is a bodiless 304, so this costs one small request a minute.
 */
private const val SETTINGS_CHECK_INTERVAL_MS = 60_000L

/** How long after the last change to an API key it is sent, so a key being typed goes up once. */
private const val KEY_PUSH_DELAY_MS = 2_000L

/**
 * The Fetch website's side of sync, for a TV signed in to one by pairing. It is reached
 * through [com.fetch.tv.core.sync.backend.FetchWebsiteSyncBackend], the website's
 * implementation of the TV's sync backend interface.
 *
 * While paired the website is where the account lives: profiles (with their colour, picture
 * and parental limit) are pulled from it and written back when edited here, and each
 * profile's collections are read and saved as one document, the way the TV stores them.
 * Parental limits are written into the TV's own restriction store, so they keep applying
 * when the website is out of reach. Kids rules (with the always-allowed titles) travel with
 * the profile too, and the copy that changed last wins (see [FetchWebsiteMappings.decideKidsRules]);
 * the screen time used today stays counted on each TV.
 *
 * Each profile's addons, Home row order and settings live there too. The TV's own sync
 * services ([AddonSyncService], [CollectionSyncService], [HomeCatalogSettingsSyncService],
 * [ProfileSettingsSyncService]) keep deciding when to push and what to apply, the same way for
 * every backend; this class is the transport. It also runs the website's own sync pass (on
 * start, on returning to the foreground, after a profile switch), which goes through those
 * services. After every pass the TV reports its build and the outcome, which is what the
 * website's overview shows for it.
 */
@Singleton
class FetchWebsiteSyncService @Inject constructor(
    private val store: FetchWebsiteStore,
    private val client: FetchWebsiteClient,
    private val profileManager: ProfileManager,
    private val profileDataStore: ProfileDataStore,
    private val restrictionsDataStore: ProfileRestrictionsDataStore,
    private val lockStateDataStore: ProfileLockStateDataStore,
    private val addonSyncService: dagger.Lazy<AddonSyncService>,
    private val collectionSync: dagger.Lazy<CollectionSyncService>,
    private val addonRepository: dagger.Lazy<AddonRepositoryImpl>,
    private val homeCatalogSync: dagger.Lazy<HomeCatalogSettingsSyncService>,
    private val profileSettingsSync: dagger.Lazy<ProfileSettingsSyncService>,
    private val providerKeySync: dagger.Lazy<ProviderKeySyncService>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var remoteProfiles: List<WebsiteSlottedProfile> = emptyList()
    private val profileTokens = ConcurrentHashMap<String, Pair<String, Long>>()

    private var watchJob: Job? = null
    private var settingsCheckJob: Job? = null

    /** The settings version this TV last read or wrote, per website profile id. */
    private val heldSettingsVersions = ConcurrentHashMap<String, Int>()
    private var profilesPushJob: Job? = null

    val isPaired: Boolean get() = store.isPaired

    /**
     * Checks the sign-in and pulls profiles and the active profile's collections. Safe to call
     * often (app start, returning to the foreground); does nothing when not paired.
     */
    fun requestSync() {
        if (!store.isPaired) return
        // Settings changes are pushed by the settings service's own observer, which only runs
        // once something has built it. Building it here, rather than late in a pass that may
        // fail first, is what makes a setting changed on the TV reach the website at all.
        profileSettingsSync.get()
        ensureWatching()
        scope.launch { syncNow() }
    }

    suspend fun syncNow(): Result<Unit> {
        // A change made here and not yet sent goes first, or the pull would undo it.
        profilesPushJob?.join()
        return syncMutex.withLock { syncLocked() }
    }

    private suspend fun syncLocked(): Result<Unit> {
        var signedIn = false
        // The profile active when the pass starts and once its pull is done. The pull's steps
        // each read the active profile themselves, so after a switch during the pass nobody can
        // say which profile's settings it pulled: then it claims none (see the report below).
        val startSlot = profileManager.activeProfileId.value
        var endSlot = startSlot
        val result = runSuspendCatching {
            val stillSignedIn = try {
                client.checkSession()
            } catch (error: FetchWebsiteIncompatibleException) {
                // Still signed in, just refused for its version: the report below goes through,
                // so the website's TV list can say this TV needs updating.
                signedIn = true
                throw error
            }
            if (!stillSignedIn) return@runSuspendCatching
            signedIn = true
            checkCompatibility()
            // Until this TV's profiles are on the website, the website's list isn't written over
            // them: that would drop the ones not pushed yet. The rest of the pass still runs, and
            // the push is tried again next time.
            val initialPush = if (store.needsInitialProfilePush) {
                runSuspendCatching { pushProfilesMissingFromWebsite() }
                    .onSuccess { store.markInitialProfilePushDone() }
                    .onFailure { Log.w(TAG, "Couldn't add this TV's profiles to the website", it) }
            } else {
                Result.success(Unit)
            }
            // Profile changes made here and not sent yet (offline, or the app closed first) go up
            // before the pull, which would otherwise replace them (#617). Until they get through,
            // the TV keeps its own profiles and limits; the rest of the pass still runs.
            val pendingSent = if (initialPush.isSuccess) {
                runSuspendCatching { sendPendingProfileChanges() }
                    .onFailure { Log.w(TAG, "Couldn't send this TV's profile changes; keeping its profiles", it) }
            } else {
                initialPush
            }
            if (pendingSent.isSuccess) pullProfiles()
            val pulled = runSuspendCatching { pullActiveProfileState() }
            endSlot = profileManager.activeProfileId.value
            // Both can fail: the push is the one the website's report names, since it is what
            // keeps the TV's profiles (or its changes to them) off the account; the pull's error
            // is in the log. pendingSent carries the initial push's failure when that came first,
            // and its own otherwise, so a TV whose edits keep failing doesn't report itself synced
            // (#1234).
            pendingSent.exceptionOrNull()?.let { pushError ->
                pulled.exceptionOrNull()?.let { Log.w(TAG, "Website sync step failed", it) }
                throw pushError
            }
            pulled.getOrThrow()
        }.onFailure { Log.w(TAG, "Website sync failed", it) }
        if (signedIn) reportPull(result, startSlot, endSlot)
        return result
    }

    /**
     * Tells the website how a pull of the active profile went, naming the profile when the pull
     * can only have been for it: the one active both when it started ([startSlot]) and when it
     * ended ([endSlot]). The pull's steps each read the active profile themselves, so after a
     * switch during it nobody can say which profile's settings it pulled.
     */
    private suspend fun reportPull(result: Result<Unit>, startSlot: Int, endSlot: Int) {
        when {
            endSlot == startSlot -> report(result, startSlot)
            // A failure is still told, naming no profile, so the website keeps the one it had.
            result.isFailure -> report(result, slot = null)
            // A success isn't: it would mark a profile as synced that may not have been. The
            // pull the switch queued behind this one follows, and reports for itself.
            else -> Log.i(TAG, "Profile switched during the sync; not reporting it")
        }
    }

    /**
     * Stops the pass, with a message saying which side to update, when the server is too old
     * for this TV (#639). The other way round, a server that no longer serves this TV answers
     * every call with a 426, which the client turns into the same kind of stop. A server that
     * doesn't answer `/version` at all is left for the calls below to report.
     */
    private suspend fun checkCompatibility() {
        val version = runSuspendCatching { client.serverVersion() }
            .onFailure { Log.w(TAG, "Couldn't read the server's version", it) }
            .getOrNull() ?: return
        val mismatch = FetchWebsiteCompatibility.check(version)
        store.setVersionMismatch(mismatch)
        if (mismatch != null) throw FetchWebsiteIncompatibleException(mismatch)
    }

    /**
     * The active profile's collections, addons, then its Home rows (which name the addons'
     * catalogs and the collections), then its settings and its API keys. Each goes through the TV's own sync
     * service, which decides what is applied and what is kept back while applying.
     */
    private suspend fun pullActiveProfileState() {
        // Each domain on its own, so one the website refuses (an addon link it can't read,
        // say) doesn't keep the rest from syncing. The first failure is what the pass reports.
        val failures = listOf(
            runSuspendCatching { pullCollections() },
            runSuspendCatching { pullAddons() },
            runSuspendCatching { homeCatalogSync.get().pullFromRemote().getOrThrow() },
            runSuspendCatching { profileSettingsSync.get().pullCurrentProfileFromRemote().getOrThrow() },
            runSuspendCatching { providerKeySync.get().syncActiveProfile() }
        ).mapNotNull { it.exceptionOrNull() }
        failures.drop(1).forEach { Log.w(TAG, "Website sync step failed", it) }
        failures.firstOrNull()?.let { throw it }
    }

    /** Best-effort: a website that can't take the report is no reason to fail the sync. */
    private suspend fun report(result: Result<Unit>, slot: Int?) {
        val error = result.exceptionOrNull()
        runSuspendCatching {
            client.reportSync(
                appVersion = BuildConfig.VERSION_NAME,
                // One build since the playstore flavour went (#431); the website still shows a label.
                flavor = "full",
                ok = error == null,
                error = error?.let { it.message ?: it.javaClass.simpleName },
                // The profile the pass pulled, from the list already read: no extra call here.
                profileId = slot?.let { synced -> remoteProfiles.firstOrNull { it.slot == synced }?.id }
            )
        }.onFailure { Log.w(TAG, "Couldn't report the sync to the website", it) }
    }

    // ─── Profiles ───

    /** Writes the website's profiles to this TV. False when the website has none yet. */
    suspend fun pullProfiles(): Boolean {
        val remote = client.profiles()
        if (remote.isEmpty()) return false
        remoteProfiles = remote
        if (!forgetProfilesDeletedOnWebsite(profileManager.profiles.value.mapTo(HashSet()) { it.id }, remote)) {
            // The slot stays in the list, so the next pass sees it missing again and retries.
            Log.w(TAG, "Keeping this TV's profiles until a website-deleted profile's data is removed")
            return false
        }
        // Read after the cleanup: a slot whose profile was replaced on the website keeps nothing.
        val local = profileManager.profiles.value.associateBy { it.id }
        profileDataStore.replaceAllProfiles(
            remote.map { FetchWebsiteMappings.toUserProfile(it, local[it.slot]) },
            keepSimple = true
        )

        // Parental limits come from the website while paired: it is where they are set.
        val slots = remote.map { it.slot }.toSet()
        remote.forEach { restrictionsDataStore.setRestrictions(it.slot, FetchWebsiteMappings.toRestrictions(it.parental)) }
        if (applyKidsRules(remote)) triggerProfilesPush()
        val stored = restrictionsDataStore.restrictions.first().keys + restrictionsDataStore.titleLists.first().keys
        stored.filter { it !in slots }.forEach {
            restrictionsDataStore.deleteProfile(it)
        }

        // Which profiles are locked. The PIN itself is only ever checked by the website; the
        // copy kept for offline unlocks goes when the website says a profile has no PIN.
        // Taken as the copy this TV holds: what a profile push compares its profiles with. Not
        // moved on by a push, whose answer can hold changes from elsewhere this TV hasn't taken.
        store.saveProfilesBase(json.encodeToString(WebsiteSlottedProfiles.serializer(), WebsiteSlottedProfiles(remote)))
        lockStateDataStore.replaceAll(remote.associate { it.slot to it.hasPin })
        remote.filter { !it.hasPin }.forEach { lockStateDataStore.setLocalPinHash(it.slot, null) }
        store.setSlotProfileIds(remote.associate { it.slot to it.id })
        Log.d(TAG, "Pulled ${remote.size} profiles from the website")
        return true
    }

    /**
     * A profile deleted on the website leaves the list on the pull, and its slot is the next one a
     * new profile gets. Without this its watch history, settings, sign-ins and lock state stayed in
     * the slot for that new profile to inherit (#670), so it gets the same cleanup as a delete made
     * on this TV. Done before the list is replaced, as a delete here is, so the slot is refused to
     * stale writers once it is gone and handed back when a profile takes it again.
     *
     * Skipped while this TV has profile changes the website hasn't had: a profile made here since
     * the last push isn't on the website yet, and its absence there doesn't mean it was deleted.
     *
     * False when a slot's cleanup failed, or when the website has a profile in a slot whose old
     * data isn't all gone yet. The caller then leaves the profile list as it is and the next pull
     * tries again. A cleanup that fails after the slot has left the list stays marked in
     * [com.fetch.tv.core.profile.PendingProfileCleanup] and is retried there; until it succeeds
     * no profile, made here or pulled from the website, is given that slot.
     */
    private suspend fun forgetProfilesDeletedOnWebsite(localSlots: Set<Int>, remote: List<WebsiteSlottedProfile>): Boolean {
        val remoteSlots = remote.mapTo(HashSet()) { it.slot }
        // A profile the website has in a slot whose previous profile's data isn't all gone from
        // this TV yet would inherit what's left; it waits until that cleanup has finished.
        val unfinished = profileManager.retryPendingCleanups()
        val blocked = remoteSlots.filter { it in unfinished && it !in localSlots }
        if (blocked.isNotEmpty()) {
            Log.w(TAG, "Not taking the website's profiles in slots $blocked until their old data is removed")
            return false
        }
        if (store.profilesRevision != 0L) return true
        // A slot whose profile was deleted on the website and given to another one since this TV
        // last looked: still in the list, but its data here is the deleted profile's (#1521).
        val known = store.slotProfileIds.orEmpty()
        val replaced = remote.filter { it.slot != PRIMARY_SLOT && it.slot in localSlots }
            .filter { known[it.slot]?.let { id -> id != it.id } == true }
            .mapTo(HashSet()) { it.slot }
        var allRemoved = true
        localSlots.filter { it != PRIMARY_SLOT && (it !in remoteSlots || it in replaced) }.forEach { slot ->
            runSuspendCatching { profileManager.deleteProfile(slot) }
                .onSuccess { Log.d(TAG, "Removed profile $slot's data: it was deleted on the website") }
                .onFailure {
                    allRemoved = false
                    Log.w(TAG, "Couldn't remove the data of profile $slot, deleted on the website", it)
                }
        }
        // Another profile takes a replaced slot next, so it waits until the old data is all gone.
        if (replaced.isNotEmpty() && profileManager.retryPendingCleanups().any { it in replaced }) return false
        return allRemoved
    }

    /**
     * Takes the website's kids rules where they changed after this TV's, keeping this TV's where
     * they're newer. True when this TV has rules the website should get.
     */
    private suspend fun applyKidsRules(remote: List<WebsiteSlottedProfile>): Boolean {
        val changedAt = restrictionsDataStore.kidsRulesChangedAt.first()
        val localRules = restrictionsDataStore.kidsRules.first()
        val localLists = restrictionsDataStore.titleLists.first()
        var sendLocal = false
        remote.filter { it.slot != PRIMARY_SLOT }.forEach { profile ->
            val slot = profile.slot
            val localChangedAt = changedAt[slot]
            val hasRules = (localRules[slot]?.copy(approvedListIds = emptyList()) ?: KidsRules.Default) != KidsRules.Default ||
                localLists[slot]?.allowed?.isNotEmpty() == true
            when (val decision = FetchWebsiteMappings.decideKidsRules(profile.parental.kidsRules, localChangedAt, hasRules)) {
                is FetchWebsiteMappings.KidsRulesSync.TakeWebsite -> restrictionsDataStore.applyWebsiteKidsRules(
                    profileId = slot,
                    rules = decision.rules,
                    allowed = decision.allowed,
                    changedAtMs = decision.changedAtMs,
                    expectedLocalChangedAtMs = localChangedAt
                )
                FetchWebsiteMappings.KidsRulesSync.SendLocal -> {
                    // Rules set here before this TV shared them: they count as changed now.
                    if (localChangedAt == null) restrictionsDataStore.markKidsRulesChanged(slot, System.currentTimeMillis())
                    sendLocal = true
                }
                FetchWebsiteMappings.KidsRulesSync.Keep -> Unit
            }
        }
        return sendLocal
    }

    /**
     * The website answers a push with the kids rules it kept: the ones sent, under its own
     * time, or newer ones set elsewhere. Taken unless a parent changed them here while the push
     * was out ([sentChangedAt] no longer matches).
     */
    private suspend fun takeKeptKidsRules(saved: WebsiteSlottedProfile, sentChangedAt: Long?) {
        if (saved.slot == PRIMARY_SLOT || sentChangedAt == null) return
        val kept = saved.parental.kidsRules ?: return
        val keptAt = kept.updatedAt?.let(FetchWebsiteMappings::parseInstantMs) ?: return
        restrictionsDataStore.applyWebsiteKidsRules(
            profileId = saved.slot,
            rules = FetchWebsiteMappings.fromWebsiteKidsRules(kept),
            allowed = FetchWebsiteMappings.fromWebsiteApprovedTitles(kept),
            changedAtMs = keptAt,
            expectedLocalChangedAtMs = sentChangedAt
        )
    }

    /**
     * The first sync after pairing: creates on the website every profile this TV has that the
     * website has no profile for in the same slot, so pairing adds the TV's profiles to the
     * account instead of the pull that follows replacing them. Profiles the website already
     * has are left as they are there. Only done once per pairing, so a profile deleted on the
     * website later isn't brought back.
     */
    private suspend fun pushProfilesMissingFromWebsite() {
        val remote = client.profiles()
        val remoteSlots = remote.mapTo(HashSet()) { it.slot }
        val missing = profileManager.profiles.value.filter { it.id !in remoteSlots }
        val added = putProfiles(missing, remote)
        if (added.isNotEmpty()) Log.d(TAG, "Added ${added.size} profiles from this TV to the website")
    }

    /**
     * Sends [profiles] to the website and answers with what it saved, given the profiles it is
     * [known] to have.
     *
     * The website judges a new profile, and a lifted limit, by who is asking, as its own pages
     * do, so each request names the profile in use on this TV; that one goes first so the ones
     * after it can name it even when it is new itself. A profile the website won't add from here
     * (a kids profile adding one) doesn't stop the rest going, but the push then fails with that
     * refusal: [onSaved] has been given what did go, and the caller doesn't take the refused
     * profile for saved (the first sync stays pending, so the pull doesn't drop it from this TV).
     */
    private suspend fun putProfiles(
        profiles: List<UserProfile>,
        known: List<WebsiteSlottedProfile>,
        onSaved: (List<WebsiteSlottedProfile>) -> Unit = {}
    ): List<WebsiteSlottedProfile> {
        val restrictions = restrictionsDataStore.restrictions.first()
        val kidsRulesChangedAt = restrictionsDataStore.kidsRulesChangedAt.first()
        val kidsRules = restrictionsDataStore.kidsRules.first()
        val titleLists = restrictionsDataStore.titleLists.first()
        val activeSlot = profileManager.activeProfileId.value
        // The website profile each slot is meant to change; a slot with none here is one this TV
        // made. Not sent before this TV has seen the website's list, which the server takes as before.
        val expectedIds = store.slotProfileIds
        val bases = profilesBase()
        var onWebsite = known
        val saved = mutableListOf<WebsiteSlottedProfile>()
        var refused: FetchWebsiteException? = null
        profiles.sortedByDescending { it.id == activeSlot }.forEach { profile ->
            val target = onWebsite.firstOrNull { it.slot == profile.id }
            val acting = onWebsite.firstOrNull { it.slot == activeSlot }
            // Who is asking, and separately the token that unlocks a PIN-protected profile.
            val actingToken = acting?.let { profileToken(it.id) }
            val targetToken = target?.takeIf { it.hasPin }?.let { profileToken(it.id) }
            // Only rules this TV has a copy of: one that never had any can't wipe the website's.
            val localKidsRules = kidsRulesChangedAt[profile.id]?.let { at ->
                FetchWebsiteMappings.LocalKidsRules(
                    rules = kidsRules[profile.id] ?: KidsRules.Default,
                    allowed = titleLists[profile.id]?.allowed.orEmpty(),
                    changedAtMs = at
                )
            }
            val full = FetchWebsiteMappings.toWebsiteBody(
                profile,
                restrictions[profile.id] ?: ProfileRestrictions.None,
                localKidsRules
            )
            // Only what was changed here since this TV last took the website's profiles, so a
            // TV that hasn't pulled can't put back a limit or a name changed elsewhere (#1522).
            // A profile the website doesn't have as it was then goes whole, as before.
            val base = bases?.get(profile.id)?.takeIf { target != null && it.id == target.id }
            val changed = if (base == null) full else FetchWebsiteMappings.changedFields(
                full,
                FetchWebsiteMappings.toWebsiteBody(
                    FetchWebsiteMappings.toUserProfile(base, profile),
                    FetchWebsiteMappings.toRestrictions(base.parental)
                )
            )
            if (base != null && changed.isEmpty()) return@forEach
            val body = if (expectedIds == null) changed else {
                JsonObject(changed + ("expectedProfileId" to JsonPrimitive(expectedIds[profile.id])))
            }
            try {
                val put = client.putProfile(profile.id, body, acting?.id, actingToken, targetToken)
                takeKeptKidsRules(put, kidsRulesChangedAt[profile.id])
                store.rememberSlotProfile(put.slot, put.id)
                saved += put
                onWebsite = onWebsite.filter { it.slot != put.slot } + put
            } catch (error: FetchWebsiteException) {
                if (error.isSlotChanged) {
                    // The profile this change was for was deleted on the website, and another
                    // has its slot: the change is dropped, and the pull clears the slot here.
                    Log.w(TAG, "Profile ${profile.id} was replaced on the website; not sending this TV's copy")
                    return@forEach
                }
                if (!error.needsParentalAuthority) throw error
                Log.w(TAG, "The website won't add profile ${profile.id} from the profile in use here")
                refused = refused ?: error
            }
        }
        onSaved(saved)
        refused?.let { throw it }
        return saved
    }

    /** The website's profiles as this TV last took them, by slot; null before the first pull. */
    private fun profilesBase(): Map<Int, WebsiteSlottedProfile>? = runCatching {
        json.decodeFromString(WebsiteSlottedProfiles.serializer(), store.profilesBase ?: return null).profiles.associateBy { it.slot }
    }.getOrNull()

    /**
     * [pushProfiles] for a change made on this TV (a profile added, renamed or deleted): waits
     * for a sync pass in progress, so a pull that read the website before the change can't
     * write the old profiles back over it.
     */
    suspend fun pushProfilesNow(): Result<Unit> {
        store.markProfilesChanged()
        profilesPushJob?.cancel()
        return syncMutex.withLock { pushProfiles() }
    }

    /** Sends every profile on this TV to the website, creating the ones it doesn't have yet. */
    suspend fun pushProfiles(): Result<Unit> = runSuspendCatching {
        val revision = store.profilesRevision
        // The website's profiles say which one is in use here and which have a PIN.
        // Without them the push would go unnamed and a locked profile's change be left out
        // unnoticed, so not being able to read them fails the push.
        val known = remoteProfiles.ifEmpty { client.profiles() }
        putProfiles(profileManager.profiles.value, known) { updated ->
            remoteProfiles = (remoteProfiles.filter { r -> updated.none { it.slot == r.slot } } + updated).sortedBy { it.slot }
        }
        store.markProfilesSent(revision)
        Unit
    }.onFailure { Log.w(TAG, "Failed to push profiles to the website", it) }

    /**
     * Profile deletes, then other profile changes, made on this TV and not on the website yet.
     * Throws when one can't be sent, so the pull that follows doesn't put the website's older
     * profiles back: a deleted profile returning, a new one vanishing, a tighter limit loosened.
     */
    private suspend fun sendPendingProfileChanges() {
        store.pendingProfileDeletes.forEach { slot -> deleteProfile(slot).getOrThrow() }
        if (store.profilesRevision != 0L) pushProfiles().getOrThrow()
    }

    /**
     * After a change made only on this TV (a parental limit, say): sends the profiles shortly
     * after, so several quick changes go as one. Pulls wait for it, so a pull can't put back
     * what the push is about to replace.
     */
    fun triggerProfilesPush() {
        if (!store.isPaired) return
        // Recorded now, not after the debounce: the change must survive the app closing first.
        store.markProfilesChanged()
        profilesPushJob?.cancel()
        profilesPushJob = scope.launch {
            delay(500)
            syncMutex.withLock { pushProfiles() }
        }
    }

    /** Deletes the website profile in [slot], with everything it holds there. */
    suspend fun deleteProfile(slot: Int): Result<Unit> = runSuspendCatching {
        // Recorded first, so a delete that can't reach the website is sent on the next sync
        // instead of the pull bringing the profile back (#617).
        store.addPendingProfileDelete(slot)
        // A profile made in this slot next is a new one, not the one being deleted.
        store.forgetSlotProfile(slot)
        // Not remoteFor, which reads an unreachable website as "no such profile" and would drop
        // the pending delete unsent: a failed lookup must fail the delete.
        val remote = remoteProfiles.firstOrNull { it.slot == slot }
            ?: client.profiles().also { remoteProfiles = it }.firstOrNull { it.slot == slot }
        if (remote != null) {
            client.deleteProfile(remote.id, profileToken(remote.id))
            remoteProfiles = remoteProfiles.filter { it.slot != slot }
        }
        store.removePendingProfileDelete(slot)
    }.onFailure { Log.w(TAG, "Failed to delete profile $slot on the website", it) }

    /** The website profile behind the profile active on this TV, looked up when not known yet. */
    suspend fun activeWebsiteProfile(): WebsiteSlottedProfile? = remoteFor(profileManager.activeProfileId.value)

    suspend fun remoteFor(slot: Int): WebsiteSlottedProfile? {
        if (!store.isPaired) return null
        remoteProfiles.firstOrNull { it.slot == slot }?.let { return it }
        remoteProfiles = runSuspendCatching { client.profiles() }.getOrDefault(remoteProfiles)
        return remoteProfiles.firstOrNull { it.slot == slot }
    }

    /**
     * [remoteFor] for a push. Throws when the website can't be asked, or has no profile in
     * [slot] yet, so the caller keeps the change pending: [remoteFor] reads both as "nothing to
     * do", and a push that returned quietly was counted as sent and lost (#1523). Null only
     * when this TV isn't paired.
     */
    private suspend fun remoteForPush(slot: Int): WebsiteSlottedProfile? {
        if (!store.isPaired) return null
        remoteProfiles.firstOrNull { it.slot == slot }?.let { return it }
        remoteProfiles = client.profiles()
        return remoteProfiles.firstOrNull { it.slot == slot }
            ?: throw IllegalStateException("The website has no profile in slot $slot yet")
    }

    // ─── PINs ───

    fun profileToken(profileId: String): String? {
        val (token, expiresAt) = profileTokens[profileId] ?: return null
        return token.takeIf { System.currentTimeMillis() < expiresAt }
    }

    fun rememberProfileToken(profileId: String, token: String) {
        profileTokens[profileId] = token to System.currentTimeMillis() + PROFILE_TOKEN_TTL_MS
    }

    // ─── Collections ───

    /** Applies the active profile's collections from the website, through [CollectionSyncService]. */
    suspend fun pullCollections() {
        collectionSync.get().pullFromRemote().getOrThrow()
    }

    /**
     * The collections of the website profile in [slot]. Null when there is nothing to apply: the
     * profile is locked and nobody has unlocked it on this TV, or the website has never had any
     * for it, in which case it is given [local] instead, so pairing doesn't empty the Home screen.
     */
    suspend fun collections(slot: Int, local: JsonArray): JsonArray? {
        val remote = remoteFor(slot) ?: return null
        val current = try {
            client.collections(remote.id, profileToken(remote.id))
        } catch (error: FetchWebsiteException) {
            if (error.code == "profile_verification_required") return null
            throw error
        }
        if (current.updatedAt == null) {
            if (local.isNotEmpty()) putCollections(slot, local)
            return null
        }
        saveCollectionsBase(remote.id, current.version, current.collections)
        return current.collections
    }

    /**
     * Saves [collections] for the website profile in [slot], as the version after the one this
     * TV last saw. When another device saved in between (a 412), the two lists are merged
     * ([FetchWebsiteCollectionsMerge]) and the result saved instead; that result is returned for
     * the caller to apply here. Null when what was sent is what the website now holds.
     *
     * A second 412 in a row is thrown, so the change stays pending and goes up on the next pass.
     */
    suspend fun putCollections(slot: Int, collections: JsonArray): JsonArray? {
        val remote = remoteForPush(slot) ?: return null
        val token = profileToken(remote.id)
        val base = collectionsBase(remote.id)
        // A TV that hasn't synced since versions existed has no base: it saves over whatever
        // version is there, as it always did, and has one from then on.
        val version = base?.first ?: client.collections(remote.id, token).version
        try {
            val saved = client.putCollections(remote.id, token, collections, version)
            saveCollectionsBase(remote.id, saved.version, collections)
            Log.d(TAG, "Pushed ${collections.size} collections to the website")
            return null
        } catch (error: FetchWebsiteException) {
            if (error.status != 412) throw error
        }
        val current = client.collections(remote.id, token)
        val merged = FetchWebsiteCollectionsMerge.merge(base?.second, collections, current.collections)
        val saved = client.putCollections(remote.id, token, merged, current.version)
        saveCollectionsBase(remote.id, saved.version, merged)
        Log.d(TAG, "Merged with a newer save and pushed ${merged.size} collections to the website")
        return merged.takeIf { it != collections }
    }

    /** The version and collections last agreed on with the website for [websiteProfileId], if any. */
    private fun collectionsBase(websiteProfileId: String): Pair<Int, JsonArray>? = runCatching {
        val stored = json.parseToJsonElement(store.collectionsBase(websiteProfileId) ?: return null) as JsonObject
        val version = (stored["version"] as JsonPrimitive).content.toInt()
        version to stored["collections"] as JsonArray
    }.getOrNull()

    private fun saveCollectionsBase(websiteProfileId: String, version: Int, collections: JsonArray) {
        store.saveCollectionsBase(
            websiteProfileId,
            buildJsonObject {
                put("version", JsonPrimitive(version))
                put("collections", collections)
            }.toString()
        )
    }

    // ─── Addons ───

    /**
     * Applies the active profile's addon list from the account. One that has never had a list
     * is given this TV's instead, so pairing doesn't empty the TV's addons.
     */
    suspend fun pullAddons() {
        val addonSync = addonSyncService.get()
        // An addon change not sent yet goes up first: the pull below removes every local addon
        // the account doesn't list (#616). If it still can't be sent, the local list is kept.
        if (addonSync.hasPendingPush()) addonSync.pushToRemote().getOrThrow()
        val urls = addonSync.pullRemoteAddonUrls().getOrThrow() ?: run {
            addonSync.pushToRemote().getOrThrow()
            return
        }
        val repository = addonRepository.get()
        repository.isSyncingFromRemote = true
        try {
            repository.reconcileWithRemoteAddonUrls(remoteUrls = urls, removeMissingLocal = true)
        } finally {
            repository.isSyncingFromRemote = false
        }
        // Only now does this TV hold the list it read, so only now is it the base of the next merge.
        pendingAddonsBase?.let { (websiteProfileId, base) -> store.saveListBase(ADDONS_BASE, websiteProfileId, base) }
        pendingAddonsBase = null
    }

    /** The addon list the last [addons] read, kept until [pullAddons] has applied it (#1522). */
    @Volatile
    private var pendingAddonsBase: Pair<String, String>? = null

    /**
     * The addons of the website profile in [slot], in order, as TV base URLs. Null when the
     * website has no list for it yet; empty when the profile is locked and nobody has unlocked
     * it on this TV.
     */
    suspend fun addons(slot: Int): List<SyncAddon>? {
        val remote = remoteFor(slot) ?: return null
        val body = try {
            client.addons(remote.id, profileToken(remote.id))
        } catch (error: FetchWebsiteException) {
            if (error.code == "profile_verification_required") return emptyList()
            throw error
        }
        if (body.updatedAt == null && body.addons.isEmpty()) return null
        pendingAddonsBase = remote.id to encodeAddonsBase(body.version, body.addons)
        // The website's `name` is the addon's manifest name, not one somebody chose, so it isn't
        // passed on: written into the TV's custom names it would pin every addon to it.
        return body.addons.map { addon ->
            SyncAddon(
                url = FetchWebsiteTvMappings.toTvAddonUrl(addon.manifestUrl),
                enabled = addon.enabled
            )
        }
    }

    /**
     * Replaces the website's list for [slot] with [addons]: every addon, in order, with its state
     * and name, as the version after the one this TV last agreed on. When the list changed on the
     * website since (a 412), this TV's changes are merged into the website's list
     * ([FetchWebsiteListMerge]) and that is saved instead, so an addon added there isn't dropped
     * by a TV that hadn't pulled yet (#1522); the pull that follows brings the merged list here.
     * A second 412 in a row is thrown, so the change stays pending for the next pass.
     */
    suspend fun putAddons(slot: Int, addons: List<SyncAddon>) {
        val remote = remoteForPush(slot) ?: return
        val token = profileToken(remote.id)
        val base = addonsBase(remote.id)
        try {
            // A TV with no base (from before versions) replaces the list as it always did.
            val saved = client.putAddons(remote.id, token, toWebsiteAddons(addons), base?.first)
            store.saveListBase(ADDONS_BASE, remote.id, encodeAddonsBase(saved.version, saved.addons))
            Log.d(TAG, "Pushed ${addons.size} addons to the website")
            return
        } catch (error: FetchWebsiteException) {
            if (error.status != 412 || base == null) throw error
        }
        val current = client.addons(remote.id, token)
        val merged = FetchWebsiteListMerge.merge(
            base = base.second.map(::toSyncAddon),
            local = addons,
            remote = current.addons.map(::toSyncAddon),
            key = { addonKey(it.url) },
            mergeEntry = { was, ours, theirs ->
                ours.copy(enabled = FetchWebsiteListMerge.pick(was?.enabled, ours.enabled, theirs.enabled, was != null))
            }
        )
        client.putAddons(remote.id, token, toWebsiteAddons(merged), current.version)
        // The base stays the old one: this TV doesn't hold the merged list until its next pull.
        Log.d(TAG, "Merged with a newer list and pushed ${merged.size} addons to the website")
    }

    private fun toWebsiteAddons(addons: List<SyncAddon>): List<WebsiteAddon> = addons.map { addon ->
        WebsiteAddon(
            manifestUrl = FetchWebsiteTvMappings.toManifestUrl(addon.url),
            enabled = addon.enabled,
            name = addon.name?.takeIf { it.isNotBlank() }
        )
    }

    private fun toSyncAddon(addon: WebsiteAddon) =
        SyncAddon(url = FetchWebsiteTvMappings.toTvAddonUrl(addon.manifestUrl), enabled = addon.enabled)

    /** One addon, however its address is written on either side. */
    private fun addonKey(tvUrl: String): String =
        FetchWebsiteTvMappings.toTvAddonUrl(FetchWebsiteTvMappings.toManifestUrl(tvUrl))

    private fun encodeAddonsBase(version: Int, addons: List<WebsiteAddon>): String =
        json.encodeToString(WebsiteAddonsBody.serializer(), WebsiteAddonsBody(addons = addons, version = version))

    private fun addonsBase(websiteProfileId: String): Pair<Int, List<WebsiteAddon>>? = runCatching {
        val stored = json.decodeFromString(WebsiteAddonsBody.serializer(), store.listBase(ADDONS_BASE, websiteProfileId) ?: return null)
        stored.version to stored.addons
    }.getOrNull()

    // ─── Home layout ───

    /**
     * The website's Home row order as the TV's payload, built over [local] so rows keep their
     * TV-side titles. Null when the website has never been given a layout for this profile.
     */
    suspend fun pullHomeLayout(slot: Int, local: SyncHomeCatalogPayload): SyncHomeCatalogPayload? {
        val remote = remoteFor(slot) ?: return null
        val layout = try {
            client.homeLayout(remote.id, profileToken(remote.id))
        } catch (error: FetchWebsiteException) {
            if (error.code == "profile_verification_required") return null
            throw error
        }
        if (layout.version == 0) {
            if (local.hasOwnRows) pushHomeLayout(slot, local)
            return null
        }
        saveHomeBase(remote.id, layout.version, layout.rows)
        placeBuiltInRows(remote.id, layout, local)
        return FetchWebsiteTvMappings.fromWebsiteRows(layout.rows, local)
    }

    /**
     * Tells the website where this TV has the built-in rows nobody has arranged there yet (#1683).
     * Best effort: until it works they stay where this TV has them, and the next pull tries again.
     */
    private suspend fun placeBuiltInRows(websiteProfileId: String, layout: WebsiteHomeLayout, local: SyncHomeCatalogPayload) {
        val rows = FetchWebsiteTvMappings.withUnplacedBuiltIns(layout.rows, local, installedAddonIds()) ?: return
        try {
            val saved = client.putHomeLayout(websiteProfileId, profileToken(websiteProfileId), rows, layout.version)
            saveHomeBase(websiteProfileId, saved.version, rows)
        } catch (error: FetchWebsiteException) {
            Log.w(TAG, "Couldn't place the built-in Home rows on the website: ${error.message}")
        }
    }

    /**
     * Saves this TV's rows as the version after the one it last agreed on with the website,
     * keeping the rows only the website places. When the layout changed on the website since (a
     * 412), this TV's changes are merged into it ([FetchWebsiteTvMappings.mergeWebsiteRows]) and
     * that is saved, so a row hidden or moved there isn't undone by a TV that hadn't pulled yet
     * (#1522). A second 412 in a row is thrown, so the change stays pending for the next pass.
     */
    suspend fun pushHomeLayout(slot: Int, payload: SyncHomeCatalogPayload) {
        val remote = remoteForPush(slot) ?: return
        val token = profileToken(remote.id)
        val installed = installedAddonIds()
        val base = homeBase(remote.id)
        if (base == null) {
            // A TV with no base (from before this) saves over the current layout, as it always
            // did, and has one from then on.
            val current = client.homeLayout(remote.id, token)
            val rows = FetchWebsiteTvMappings.toWebsiteRows(payload, current.rows, installed)
            val saved = client.putHomeLayout(remote.id, token, rows, current.version)
            saveHomeBase(remote.id, saved.version, rows)
            return
        }
        try {
            val rows = FetchWebsiteTvMappings.mergeWebsiteRows(base.second, payload, base.second, installed)
            val saved = client.putHomeLayout(remote.id, token, rows, base.first)
            saveHomeBase(remote.id, saved.version, rows)
            return
        } catch (error: FetchWebsiteException) {
            if (error.status != 412) throw error
        }
        val current = client.homeLayout(remote.id, token)
        val rows = FetchWebsiteTvMappings.mergeWebsiteRows(base.second, payload, current.rows, installed)
        client.putHomeLayout(remote.id, token, rows, current.version)
        // The base stays the old one: this TV doesn't hold the merged rows until its next pull.
        Log.d(TAG, "Merged with a newer Home layout and pushed ${rows.size} rows to the website")
    }

    private fun saveHomeBase(websiteProfileId: String, version: Int, rows: List<WebsiteHomeRow>) {
        val layout = WebsiteHomeLayout(rows = FetchWebsiteTvMappings.normalizedRows(rows), version = version)
        store.saveListBase(HOME_BASE, websiteProfileId, json.encodeToString(WebsiteHomeLayout.serializer(), layout))
    }

    private fun homeBase(websiteProfileId: String): Pair<Int, List<WebsiteHomeRow>>? = runCatching {
        val stored = json.decodeFromString(WebsiteHomeLayout.serializer(), store.listBase(HOME_BASE, websiteProfileId) ?: return null)
        stored.version to stored.rows
    }.getOrNull()

    /** Every installed addon's manifest id, enabled or not. */
    private suspend fun installedAddonIds(): Set<String> =
        addonRepository.get().getInstalledAddons().first().mapTo(HashSet()) { it.id }

    // ─── Settings ───

    /**
     * Brings this TV's settings blob for [slot] and the website's together and returns the
     * result, which is what both sides hold afterwards. The merge is three-way against the copy
     * last agreed on (see [FetchWebsiteTvMappings.mergeSettings]), so a change on either side
     * survives the other's. Null when the profile is locked and not unlocked on this TV.
     */
    /**
     * What the last [reconcileSettings] for a slot settled on, waiting for [commitSettingsBase]
     * (#621): the merged blob for the website profile, the website's version of it, and the
     * first-sync notice to show (#1032). None of it takes effect until the TV has applied the blob.
     */
    private data class PendingSettings(
        val websiteProfileId: String,
        val blob: String,
        val version: Int,
        val notice: FirstSyncNotice?
    )

    private val pendingSettingsBases = java.util.concurrent.ConcurrentHashMap<Int, PendingSettings>()

    /**
     * Records the blob the last [reconcileSettings] for [slot] returned as the copy both sides
     * agree on. The caller does this only after applying it on the TV, so a process death in
     * between leaves the old base and the next merge takes the website's values again. Only then
     * does the foreground check count that version as held, and a first-sync notice show: a
     * failed apply leaves both, so the next check pulls again (#1027).
     */
    fun commitSettingsBase(slot: Int) {
        val pending = pendingSettingsBases.remove(slot) ?: return
        store.saveSettingsBase(pending.websiteProfileId, pending.blob)
        heldSettingsVersions[pending.websiteProfileId] = pending.version
        pending.notice?.let(store::setFirstSyncNotice)
    }

    suspend fun reconcileSettings(slot: Int, local: JsonObject): JsonObject? {
        val remote = remoteFor(slot) ?: return null
        val token = profileToken(remote.id)
        pendingSettingsBases.remove(slot)
        repeat(2) { attempt ->
            val current = try {
                client.tvSettings(remote.id, token)
            } catch (error: FetchWebsiteException) {
                if (error.code == "profile_verification_required") return null
                throw error
            }
            val base = store.settingsBase(remote.id)?.let { runSuspendCatching { json.parseToJsonElement(it) as JsonObject }.getOrNull() }
                .takeIf { current.version != 0 }
            // A first sync keeps the website's value where both sides hold one (#1032): say so on
            // the Account screen, once applied, when that replaces something set on this TV.
            val notice = if (base == null) {
                FetchWebsiteTvMappings.firstSyncDifferences(
                    local,
                    current.settings,
                    ::shouldExcludePreferenceFromProfileSettingsSync
                ).takeIf { it.isNotEmpty() }?.let { replaced ->
                    Log.i(TAG, "First settings sync for ${remote.name} keeps the website's ${replaced.size} differing settings: $replaced")
                    FirstSyncNotice(remote.name, replaced.size)
                }
            } else {
                null
            }
            val merged = FetchWebsiteTvMappings.mergeSettings(
                base = base,
                local = local,
                remote = current.settings,
                isNotSynced = ::shouldExcludePreferenceFromProfileSettingsSync
            )
            if (merged == current.settings) {
                pendingSettingsBases[slot] = PendingSettings(remote.id, merged.toString(), current.version, notice)
                return merged
            }
            try {
                val saved = client.putTvSettings(remote.id, token, merged, current.version)
                pendingSettingsBases[slot] = PendingSettings(remote.id, saved.settings.toString(), saved.version, notice)
                return saved.settings
            } catch (error: FetchWebsiteException) {
                if (error.status != 412 || attempt == 1) throw error
            }
        }
        return null
    }

    // ─── API keys ───

    /**
     * Merges this TV's API keys for the profile in [slot] with the website's
     * ([FetchProviderKeys.merge]), saves the result there when it differs, has [apply] put it on
     * this TV, and remembers it as the base for the next merge. [local] is read again for each
     * attempt, and [apply] is given that reading beside the merged keys, so it can leave alone a
     * key that was changed here while the save was on its way: the base then says what the
     * website holds, and the next pass sends the newer one. Does nothing when the profile is locked and not unlocked here, or the website is
     * from before it kept keys.
     *
     * A save that races another device's (a 412) is merged again on the newer keys; a second in a
     * row is thrown, and the next pass tries again from the same base.
     */
    suspend fun syncProviderKeys(
        slot: Int,
        names: Collection<String>,
        local: suspend () -> Map<String, String>,
        apply: suspend (read: Map<String, String>, merged: Map<String, String>) -> Unit
    ) {
        val remote = remoteFor(slot) ?: return
        val token = profileToken(remote.id)
        val base = providerKeysBase(remote.id)
        repeat(2) { attempt ->
            val current = try {
                client.providerKeys(remote.id, token)
            } catch (error: FetchWebsiteException) {
                // 404: an older website. 403: one that doesn't take this sign-in for keys.
                if (error.code == "profile_verification_required" || error.status == 404 || error.status == 403) return
                throw error
            }
            val read = local()
            val merged = FetchProviderKeys.merge(read, current.keys, base, names, current.readable)
            if (merged.push) {
                try {
                    client.putProviderKeys(remote.id, token, merged.remote, current.version)
                } catch (error: FetchWebsiteException) {
                    if (error.status != 412 || attempt == 1) throw error
                    return@repeat
                }
            }
            apply(read, merged.local)
            store.saveProviderKeysBase(remote.id, JsonObject(merged.base.mapValues { JsonPrimitive(it.value) }).toString())
            return
        }
    }

    /** The fingerprints last agreed on with the website for [websiteProfileId]; null before the first sync. */
    private fun providerKeysBase(websiteProfileId: String): Map<String, String>? = runCatching {
        val stored = json.parseToJsonElement(store.providerKeysBase(websiteProfileId) ?: return null) as JsonObject
        stored.mapValues { (it.value as JsonPrimitive).content }
    }.getOrNull()

    private var keysWatchJob: Job? = null

    /** A key typed or cleared on this TV goes to the website a moment later, for the profile's other devices. */
    private fun ensureWatchingKeys() {
        if (keysWatchJob?.isActive == true) return
        keysWatchJob = scope.launch {
            providerKeySync.get().localChanges.collectLatest {
                // The last keystroke of a key being typed, not each one.
                delay(KEY_PUSH_DELAY_MS)
                if (!store.isPaired) return@collectLatest
                syncMutex.withLock {
                    runSuspendCatching { providerKeySync.get().syncActiveProfile() }
                        .onFailure { Log.w(TAG, "Couldn't sync this TV's API keys", it) }
                }
            }
        }
    }

    /**
     * While the app is on screen, asks once a minute whether the active profile's settings
     * changed on the website, and pulls them when they did (#1027). Without it a TV left on Home
     * only saw a change made on the website at its next start, return to the foreground or
     * profile switch. A profile whose settings this TV hasn't applied yet (its first pass
     * failed, offline at start, say) is pulled in full instead, until one succeeds; a locked
     * profile not unlocked here is left alone.
     */
    private fun ensureCheckingSettings() {
        if (settingsCheckJob?.isActive == true) return
        settingsCheckJob = scope.launch {
            AppForeground.isForeground.collectLatest { foreground ->
                if (!foreground) return@collectLatest
                while (true) {
                    delay(SETTINGS_CHECK_INTERVAL_MS)
                    if (!store.isPaired) continue
                    runSuspendCatching { checkSettingsChanged() }
                        .onFailure { Log.d(TAG, "Couldn't check the website for settings changes", it) }
                }
            }
        }
    }

    @VisibleForTesting
    internal suspend fun checkSettingsChanged() {
        val startSlot = profileManager.activeProfileId.value
        val remote = remoteFor(startSlot) ?: return
        val token = profileToken(remote.id)
        if (remote.hasPin && token == null) return
        val held = heldSettingsVersions[remote.id]
        if (held != null) {
            val changed = try {
                client.tvSettingsVersionIfChanged(remote.id, token, held)
            } catch (error: FetchWebsiteException) {
                if (error.code == "profile_verification_required") return
                throw error
            } ?: return
            Log.d(TAG, "Settings changed on the website (version $held -> $changed); pulling")
        } else {
            Log.d(TAG, "No settings applied from the website yet for this profile; pulling")
        }
        syncMutex.withLock {
            profileSettingsSync.get().pullCurrentProfileFromRemote().getOrThrow()
            // The website's per-device "Applied" status (#1365) reads one sync time for both the
            // settings and the Home row layout, so the layout is pulled too before a success is
            // told: otherwise a layout saved with a settings change would show as applied before
            // this TV had it. Only a success is told: a check that fails is retried in a minute,
            // and the website keeps the last full pass's state meanwhile.
            homeCatalogSync.get().pullFromRemote().getOrThrow()
            reportPull(Result.success(Unit), startSlot, profileManager.activeProfileId.value)
        }
    }

    /** Pulls the new profile's collections, addons, Home rows and settings whenever the active profile changes. */
    private fun ensureWatching() {
        ensureWatchingKeys()
        ensureCheckingSettings()
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            profileManager.activeProfileId.drop(1).collect {
                if (!store.isPaired) return@collect
                pullAfterSwitch()
            }
        }
    }

    /**
     * The new active profile's state after a switch, reported like a full pass's pull (#1365), so
     * the website's "Applied" status follows the switch rather than waiting for the next pass.
     */
    @VisibleForTesting
    internal suspend fun pullAfterSwitch() {
        syncMutex.withLock {
            val startSlot = profileManager.activeProfileId.value
            val result = runSuspendCatching { pullActiveProfileState() }
                .onFailure { Log.w(TAG, "Website sync after a profile switch failed", it) }
            reportPull(result, startSlot, profileManager.activeProfileId.value)
        }
    }
}
