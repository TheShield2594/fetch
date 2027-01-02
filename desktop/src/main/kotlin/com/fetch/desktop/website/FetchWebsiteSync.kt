package com.fetch.desktop.website

import com.fetch.tv.data.website.api.FetchWebsiteClient
import com.fetch.tv.data.website.api.FetchWebsiteException
import com.fetch.tv.data.website.api.WebsiteAddon
import com.fetch.tv.data.website.api.WebsiteHomeRow
import com.fetch.tv.data.website.api.WebsiteParental
import com.fetch.tv.data.website.api.WebsiteProfile
import com.fetch.tv.data.website.api.WebsiteProfileLockedException
import com.fetch.tv.data.website.api.WebsiteProfileLockedForEditException
import com.fetch.tv.data.website.api.WebsiteTvSettings
import com.fetch.desktop.AppInfo
import com.fetch.desktop.addons.SyncCatalogItem
import com.fetch.desktop.addons.SyncHomeCatalogPayload
import com.fetch.desktop.collections.CollectionsRemote
import com.fetch.desktop.data.DesktopProfile
import com.fetch.desktop.data.ProfileLimits
import com.fetch.desktop.sync.ProviderKeySync
import com.fetch.desktop.sync.RemoteAddon
import com.fetch.desktop.sync.RemoteProfile
import com.fetch.desktop.sync.RemoteSharedSettings
import com.fetch.desktop.sync.SyncMerge
import com.fetch.desktop.sync.SyncSettingsBlob
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.data.website.FetchWebsiteCollectionsMerge
import com.fetch.tv.data.website.FetchWebsiteListMerge
import com.fetch.tv.domain.model.PROFILE_AVATAR_COLORS
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A profile's addon list on the website; [everSet] is false when nobody has set one there yet. */
data class WebsiteAddonList(val addons: List<RemoteAddon>, val everSet: Boolean)

/** How a list push went: [SENT] as it was, or [MERGED] into a newer copy, which the next pull brings here. */
enum class WebsitePush { SENT, MERGED }

/**
 * The Fetch website as the sync transport, the way the TV's `FetchWebsiteSyncService` syncs while
 * paired: profiles (with their parental settings and which are locked), each profile's addons,
 * settings blob, Home layout and collections. Everything comes and goes in the TV's sync shapes ([RemoteProfile],
 * [RemoteAddon], [RemoteSharedSettings], [SyncHomeCatalogPayload]), so the app decides what to
 * apply and what to send with the same [SyncMerge] rules for both.
 *
 * A PIN-protected profile nobody has unlocked here has nothing to read: its calls answer null and
 * its pushes are skipped, as on TV.
 */
class FetchWebsiteSync(private val website: FetchWebsiteState) {
    private val client: FetchWebsiteClient get() = website.client

    /** Whether the website still takes this computer's token; a revoked one ends the session. */
    suspend fun checkSession(): Boolean = website.isPaired && client.checkSession()

    // --- Profiles ---

    /** The website's profiles in this computer's slots, read afresh. */
    suspend fun profiles(): List<WebsiteProfile> {
        val generation = website.sessionGeneration
        return client.profiles().also {
            website.profiles = it
            profilesReadGeneration = generation
        }
    }

    /** The sign-in the last [profiles] was read under, for [agreeProfiles]. */
    @Volatile
    private var profilesReadGeneration = -1L

    /**
     * The website's profiles as this computer last took them ([agreeProfiles]), by slot; null
     * before then. Kept across restarts with the other bases ([FetchWebsiteState.bases], #1530).
     */
    private val profilesBase: Map<Int, WebsiteProfile>? get() = website.bases.profiles

    /**
     * This computer now has [remote], the website's whole profile list: a later push sends only
     * what changed here since (#1522), and each slot is known to hold the profile it holds now (#1521).
     */
    fun agreeProfiles(remote: List<WebsiteProfile>) {
        val ids = remote.mapTo(HashSet()) { it.id }
        // Read before a sign-out or another pairing: not this account's to keep.
        val generation = profilesReadGeneration
        if (generation != website.sessionGeneration) return
        website.updateBases(generation) { bases ->
            bases.copy(
                profiles = remote.associateBy { it.slot },
                sentSincePull = emptyMap(),
                // A website profile no longer in a slot here has nothing left to merge with.
                addons = bases.addons.filterKeys { it in ids },
                home = bases.home.filterKeys { it in ids },
                collections = bases.collections.filterKeys { it in ids }
            )
        }
        website.setSlotProfileIds(remote, generation)
    }

    /**
     * Per slot: the fields the website took from this computer since the last pull, laid over
     * [profilesBase] when comparing, so undoing a change already sent is sent too. Only what was
     * sent: a field changed elsewhere isn't taken until the pull applies it here.
     */
    private val sentSincePull = BaseMap<Int, JsonObject, JsonObject>({ it.sentSincePull }, { b, m -> b.copy(sentSincePull = m) }, { it }, { it })

    /**
     * One kind of base in [FetchWebsiteState.bases], read and changed like a map: what is set is
     * saved at once, so it is still there after a restart (#1530).
     */
    private inner class BaseMap<K, V, S>(
        private val read: (SyncBases) -> Map<K, S>,
        private val write: (SyncBases, Map<K, S>) -> SyncBases,
        private val toStored: (V) -> S,
        private val fromStored: (S) -> V
    ) {
        operator fun get(key: K): V? = read(website.bases)[key]?.let(fromStored)

        /** Saves [value] for [key], unless this computer signed out or paired again since [generation]. */
        fun put(key: K, value: V, generation: Long) = website.updateBases(generation) { write(it, read(it) + (key to toStored(value))) }
    }

    /**
     * What a pull read, with the sign-in it was read under ([FetchWebsiteState.sessionGeneration]),
     * so an answer that lands after a sign-out isn't kept for the next account.
     */
    private data class Pulled<V>(val generation: Long, val value: V)

    /**
     * The slots of [remote] whose website profile isn't the one this computer last saw there: it
     * was deleted on the website and the slot given to another, whose data here would be the
     * deleted one's (#1521). Never the main profile's slot, whose data can't be cleared.
     */
    fun replacedSlots(remote: List<WebsiteProfile>): Set<Int> {
        val known = website.slotProfileIds ?: return emptySet()
        return remote.filter { it.slot != DesktopProfile.PRIMARY_ID && known[it.slot]?.let { id -> id != it.id } == true }
            .mapTo(HashSet()) { it.slot }
    }

    /**
     * Sends [local] to the website, creating the slots it doesn't have yet. Never a PIN.
     *
     * [actingSlot] is the profile in use on this computer. The website judges a new profile, and a
     * lifted limit, by who is asking, as its own pages do, so each request names that profile; it
     * goes first so the ones after it can name it even when it is new itself. A profile the website
     * won't add from here (a kids profile adding one) doesn't stop the rest going, but the push then
     * fails with that refusal, so a caller doesn't take the profile for saved and drop it.
     *
     * A profile the website has as this computer last took it goes as only the fields changed here
     * since, so a computer that hasn't pulled can't put back a name or limit changed elsewhere
     * (#1522); one with nothing changed isn't sent. Each request names the website profile the
     * slot held ([WebsiteFile.slotProfileIds]); a change to one that has left its slot is dropped
     * (#1521), and the next pull clears the slot here.
     */
    suspend fun pushProfiles(local: List<DesktopProfile>, actingSlot: Int? = null) {
        val generation = website.sessionGeneration
        val remote = website.profiles.ifEmpty { profiles() }
        val limits = local.associate { it.id to it.limits }
        val localById = local.associateBy { it.id }
        val bases = profilesBase
        val expectedIds = website.slotProfileIds
        var known = remote
        val saved = mutableListOf<WebsiteProfile>()
        var refused: FetchWebsiteException? = null
        var lockedForEdit: String? = null
        SyncMerge.profilesToPush(local, remote.map { FetchWebsiteMappings.toRemoteProfile(it, null) })
            .sortedByDescending { it.profileIndex == actingSlot }
            .forEach { profile ->
                val target = known.firstOrNull { it.slot == profile.profileIndex }
                val acting = known.firstOrNull { it.slot == actingSlot }
                // Who is asking, and separately the token that unlocks a PIN-protected profile.
                val actingToken = acting?.let { website.profileToken(it.id) }
                val targetToken = target?.takeIf { it.hasPin }?.let { website.profileToken(it.id) }
                // A locked profile this computer hasn't unlocked would be refused by the website:
                // skip it and say so after the others went (#1531).
                if (target?.hasPin == true && targetToken == null && (acting == null || acting.id != target.id)) {
                    lockedForEdit = lockedForEdit ?: profile.name
                    return@forEach
                }
                val profileLimits = limits[profile.profileIndex] ?: ProfileLimits()
                val full = FetchWebsiteMappings.toWebsiteBody(profile, profileLimits)
                val base = bases?.get(profile.profileIndex)?.takeIf { target != null && it.id == target.id }
                val changed = if (base == null) full else FetchWebsiteMappings.changedFields(
                    full,
                    FetchWebsiteMappings.withSent(
                        FetchWebsiteMappings.toWebsiteBody(
                            FetchWebsiteMappings.toRemoteProfile(base, localById[profile.profileIndex]),
                            FetchWebsiteMappings.limits(profileLimits, base.parental)
                        ),
                        sentSincePull[profile.profileIndex]
                    )
                )
                if (base != null && changed.isEmpty()) return@forEach
                val body = if (expectedIds == null) changed else {
                    JsonObject(changed + ("expectedProfileId" to (expectedIds[profile.profileIndex]?.let(::JsonPrimitive) ?: JsonNull)))
                }
                try {
                    val answer = client.putProfile(profile.profileIndex, body, acting?.id, actingToken, targetToken)
                    // The website left the edit out (an expired token): not sent, and say so (#1531).
                    if (!answer.applied) {
                        lockedForEdit = lockedForEdit ?: profile.name
                        return@forEach
                    }
                    val put = answer.profile
                    if (base != null) sentSincePull.put(put.slot, FetchWebsiteMappings.withSent(sentSincePull[put.slot] ?: JsonObject(emptyMap()), changed), generation)
                    website.rememberSlotProfile(put.slot, put.id, generation)
                    saved += put
                    known = known.filter { it.slot != put.slot } + put
                } catch (e: FetchWebsiteException) {
                    // The profile this change was for was deleted on the website and another has
                    // its slot: the change is dropped, and the next pull clears the slot here.
                    if (e.isSlotChanged) return@forEach
                    if (!e.needsParentalAuthority) throw e
                    refused = refused ?: e
                }
            }
        website.profiles = (remote.filter { r -> saved.none { it.slot == r.slot } } + saved).sortedBy { it.slot }
        lockedForEdit?.let { throw WebsiteProfileLockedForEditException(it) }
        refused?.let { throw it }
    }

    /** Whether this is the first sync since pairing, which adds this computer's profiles to the account. */
    val needsInitialProfilePush: Boolean get() = website.file.initialProfilePush

    fun markInitialProfilePushDone() = website.markInitialProfilePushDone()

    /** Deletes the website profile in [slot], with everything it holds there. */
    suspend fun deleteProfile(slot: Int) {
        val remote = website.profileFor(slot) ?: return
        client.deleteProfile(remote.id, website.profileToken(remote.id))
        website.profiles = website.profiles.filter { it.slot != slot }
        website.forgetSlotProfile(slot)
    }

    /**
     * Sets (or with null, removes) the PIN of the website profile in [slot]. False when the website
     * wants the old PIN first, which only the website's own pages ask for.
     */
    suspend fun setPin(slot: Int, pin: String?): Boolean {
        val remote = website.profileFor(slot) ?: return true
        try {
            client.setPin(remote.id, pin, null, website.profileToken(remote.id))
        } catch (e: FetchWebsiteException) {
            if (e.status == 401) return false
            throw e
        }
        website.profiles = website.profiles.map { if (it.slot == slot) it.copy(hasPin = pin != null) else it }
        return true
    }

    // --- Addons ---

    /**
     * The addons of the website profile in [slot]; null when there is none, or it is locked. Once
     * this computer holds them, [agreeAddons] makes them what the next push is based on.
     */
    suspend fun addons(slot: Int): WebsiteAddonList? {
        val generation = website.sessionGeneration
        val remote = website.profileFor(slot) ?: return null
        val body = unlessLocked { client.addons(remote.id, website.profileToken(remote.id)) } ?: return null
        val addons = FetchWebsiteMappings.toRemoteAddons(body.addons)
        pulledAddons[remote.id] = Pulled(generation, body.version to addons)
        return WebsiteAddonList(addons, everSet = body.updatedAt != null || body.addons.isNotEmpty())
    }

    /**
     * This computer now holds the list [addons] last read for [slot]. Not before: a list read but
     * not applied (a change here was waiting) mustn't become the base, or the next push would
     * replace what changed on the website since the list this computer does hold (#1522).
     */
    suspend fun agreeAddons(slot: Int) {
        val remote = website.profileFor(slot) ?: return
        pulledAddons.remove(remote.id)?.let { addonsBases.put(remote.id, it.value, it.generation) }
    }

    /**
     * Replaces the website profile's addon list with the one [build] makes from the list this
     * computer last agreed on with the website, in its order, saved as the version after that
     * one (#1522). When the list changed on the website since (a TV added an addon, say), the
     * two are merged three ways ([FetchWebsiteListMerge]) and that is saved instead: an addon
     * added elsewhere stays, one removed here goes, and each side's switches and order keep
     * what that side changed. A second race fails the push.
     *
     * Null when nothing was written: no website profile in [slot], or a locked one. Throws when
     * the website can't be reached, so the caller keeps the change for the next try (#1523).
     */
    suspend fun pushAddons(slot: Int, build: (agreed: List<RemoteAddon>) -> List<RemoteAddon>): WebsitePush? {
        val generation = website.sessionGeneration
        val remote = website.profileForPush(slot) ?: return null
        val token = website.profileToken(remote.id)
        // With nothing agreed yet (before the first pull), the website's current list stands in.
        val base = addonsBases[remote.id]
            ?: (unlessLocked { client.addons(remote.id, token) } ?: return null)
                .let { it.version to FetchWebsiteMappings.toRemoteAddons(it.addons) }
        val addons = build(base.second)
        try {
            val saved = unlessLocked { client.putAddons(remote.id, token, FetchWebsiteMappings.toWebsiteAddons(addons), base.first) } ?: return null
            addonsBases.put(remote.id, saved.version to FetchWebsiteMappings.toRemoteAddons(saved.addons), generation)
            return WebsitePush.SENT
        } catch (e: FetchWebsiteException) {
            if (!e.isVersionConflict) throw e
        }
        val current = unlessLocked { client.addons(remote.id, token) } ?: return null
        val merged = FetchWebsiteMappings.mergeAddons(base.second, addons, FetchWebsiteMappings.toRemoteAddons(current.addons))
        unlessLocked { client.putAddons(remote.id, token, FetchWebsiteMappings.toWebsiteAddons(merged), current.version) } ?: return null
        // The base stays: this computer doesn't hold the merged list until its next pull.
        return WebsitePush.MERGED
    }

    /** Per website profile: the version and addon list this computer last agreed on with the website. */
    private val addonsBases = BaseMap<String, Pair<Int, List<RemoteAddon>>, VersionedAddons>(
        { it.addons }, { b, m -> b.copy(addons = m) }, { VersionedAddons(it.first, it.second) }, { it.version to it.addons }
    )

    /** Per website profile: the list last read, until this computer holds it ([agreeAddons]). */
    private val pulledAddons = java.util.concurrent.ConcurrentHashMap<String, Pulled<Pair<Int, List<RemoteAddon>>>>()

    // --- Settings ---

    /** The settings blob of the website profile in [slot]; null when there is none, or it is locked. */
    suspend fun settings(slot: Int): WebsiteTvSettings? {
        val remote = website.profileFor(slot) ?: return null
        return unlessLocked { client.tvSettings(remote.id, website.profileToken(remote.id)) }
    }

    /** The id of the website profile in [slot]; null when there is none. */
    suspend fun profileId(slot: Int): String? = website.profileFor(slot)?.id

    /**
     * Writes [settings]' non-null fields that changed here since [base] into the profile's blob
     * on the website ([SyncSettingsBlob.mergeSharedSettings]), keeping every other key (the TV's
     * own and the website's) and what the website or a TV changed meanwhile. [base] gives what
     * the last sync with that website profile agreed on (by its id, so another account's profile
     * never inherits it); with none, every field given is written, as before. Read just before,
     * so the version sent is current; a save that still races another is merged again on the
     * newer blob, once. Returns the base to keep once the website has it, or null when nothing
     * was written (no website profile in [slot], or it is locked), so a caller keeping a change
     * pending can keep it.
     */
    suspend fun pushSharedSettings(
        slot: Int,
        settings: RemoteSharedSettings,
        base: (profileId: String) -> JsonObject? = { null },
    ): SharedSettingsPushResult? {
        val remote = website.profileForPush(slot) ?: return null
        val token = website.profileToken(remote.id)
        val lastSynced = base(remote.id)
        repeat(2) { attempt ->
            val current = unlessLocked { client.tvSettings(remote.id, token) } ?: return null
            val merged = SyncSettingsBlob.mergeSharedSettings(current.settings, settings, lastSynced)
            if (!merged.changed) return SharedSettingsPushResult(remote.id, merged.base)
            try {
                client.putTvSettings(remote.id, token, merged.blob, current.version)
                return SharedSettingsPushResult(remote.id, merged.base)
            } catch (e: FetchWebsiteException) {
                if (e.status != 412 || attempt == 1) throw e
            }
        }
        return null
    }

    // --- API keys ---

    /**
     * Merges this computer's API keys for the profile in [slot] with the website's
     * ([ProviderKeySync.merge]) and saves the result there when it differs. [local] is read again
     * for each attempt; [base] gives what the last sync with that website profile left (by its
     * id, so another account's profile never inherits it). Null when there is nothing to do: no
     * website profile in the slot, a locked one, or a website from before it kept keys.
     */
    suspend fun syncProviderKeys(slot: Int, local: () -> Map<String, String>, base: (profileId: String) -> Map<String, String>?): ProviderKeySyncResult? {
        val remote = website.profileForPush(slot) ?: return null
        val token = website.profileToken(remote.id)
        val lastSynced = base(remote.id)
        repeat(2) { attempt ->
            val current = try {
                unlessLocked { client.providerKeys(remote.id, token) } ?: return null
            } catch (e: FetchWebsiteException) {
                // 404: an older website. 403: one that doesn't take this sign-in for keys.
                if (e.status == 404 || e.status == 403) return null
                throw e
            }
            val read = local()
            val merged = ProviderKeySync.merge(read, current.keys, lastSynced, current.readable)
            if (!merged.push) return ProviderKeySyncResult(remote.id, read, merged)
            try {
                client.putProviderKeys(remote.id, token, merged.remote, current.version)
                return ProviderKeySyncResult(remote.id, read, merged)
            } catch (e: FetchWebsiteException) {
                if (e.status != 412 || attempt == 1) throw e
            }
        }
        return null
    }

    // --- Home layout ---

    /**
     * The website's Home row order as the TV's payload, built over [local] so rows keep their
     * titles from here. Null when the profile is locked, or the website has never had a layout for
     * it, in which case it is given [local].
     */
    suspend fun pullHomeLayout(slot: Int, local: SyncHomeCatalogPayload, installedAddonIds: Set<String>): SyncHomeCatalogPayload? {
        val generation = website.sessionGeneration
        val remote = website.profileFor(slot) ?: return null
        val layout = unlessLocked { client.homeLayout(remote.id, website.profileToken(remote.id)) } ?: return null
        if (layout.version == 0) {
            if (local.items.isNotEmpty()) pushHomeLayout(slot, local, installedAddonIds)
            return null
        }
        pulledHome[remote.id] = Pulled(generation, layout.version to layout.rows)
        return FetchWebsiteMappings.fromWebsiteRows(layout.rows, local)
    }

    /** This computer now holds the layout [pullHomeLayout] last read for [slot]; see [agreeAddons]. */
    suspend fun agreeHomeLayout(slot: Int) {
        val remote = website.profileFor(slot) ?: return
        pulledHome.remove(remote.id)?.let { homeBases.put(remote.id, it.value, it.generation) }
    }

    /**
     * Saves this computer's order as the version after the one it last agreed on with the
     * website, keeping the rows only the website places (#1522). When the layout changed on the
     * website since (a TV moved or hid a row), the two are merged three ways and that is saved
     * instead, so neither side's change is lost; a second race fails the push. With nothing
     * agreed yet, the website's current layout is read just before and the save tried once more
     * if it still races, as before.
     *
     * Null when nothing was written (no website profile in [slot], or a locked one). Throws when
     * the website can't be reached, so the caller keeps the change for the next try (#1523).
     */
    suspend fun pushHomeLayout(slot: Int, payload: SyncHomeCatalogPayload, installedAddonIds: Set<String>): WebsitePush? {
        val generation = website.sessionGeneration
        val remote = website.profileForPush(slot) ?: return null
        val token = website.profileToken(remote.id)
        val base = homeBases[remote.id]
        if (base == null) {
            repeat(2) { attempt ->
                val current = unlessLocked { client.homeLayout(remote.id, token) } ?: return null
                val rows = FetchWebsiteMappings.toWebsiteRows(payload, current.rows, installedAddonIds)
                try {
                    val saved = unlessLocked { client.putHomeLayout(remote.id, token, rows, current.version) } ?: return null
                    homeBases.put(remote.id, saved.version to rows, generation)
                    return WebsitePush.SENT
                } catch (e: FetchWebsiteException) {
                    if (!e.isVersionConflict || attempt == 1) throw e
                }
            }
            return null
        }
        // The base stands in for the website's layout: unchanged there since, it is what's there.
        val rows = FetchWebsiteMappings.mergeWebsiteRows(base.second, payload, base.second, installedAddonIds)
        try {
            val saved = unlessLocked { client.putHomeLayout(remote.id, token, rows, base.first) } ?: return null
            homeBases.put(remote.id, saved.version to rows, generation)
            return WebsitePush.SENT
        } catch (e: FetchWebsiteException) {
            if (!e.isVersionConflict) throw e
        }
        val current = unlessLocked { client.homeLayout(remote.id, token) } ?: return null
        val merged = FetchWebsiteMappings.mergeWebsiteRows(base.second, payload, current.rows, installedAddonIds)
        unlessLocked { client.putHomeLayout(remote.id, token, merged, current.version) } ?: return null
        // The base stays: this computer doesn't hold the merged layout until its next pull.
        return WebsitePush.MERGED
    }

    /** Per website profile: the version and Home rows this computer last agreed on with the website. */
    private val homeBases = BaseMap<String, Pair<Int, List<WebsiteHomeRow>>, VersionedRows>(
        { it.home }, { b, m -> b.copy(home = m) }, { VersionedRows(it.first, it.second) }, { it.version to it.rows }
    )

    /** Per website profile: the layout last read, until this computer holds it ([agreeHomeLayout]). */
    private val pulledHome = java.util.concurrent.ConcurrentHashMap<String, Pulled<Pair<Int, List<WebsiteHomeRow>>>>()

    // --- Collections ---

    /** The collections of the website profile in [slot], for [com.fetch.desktop.collections.CollectionsState]. */
    fun collections(slot: Int): CollectionsRemote = object : CollectionsRemote {
        private val pendingKey = FetchWebsiteState.pendingKey(FetchWebsiteState.PENDING_COLLECTIONS, slot)

        override val tracksPending: Boolean get() = true
        override fun markPending(): Long = website.markPending(pendingKey)

        override fun pendingRevision(): Long? = website.pendingRevision(pendingKey)

        override fun clearPending(revision: Long) = website.clearPending(pendingKey, revision)

        override suspend fun pull(): JsonArray? {
            val generation = website.sessionGeneration
            // No website profile in this slot: nothing there, and nowhere for a push to go.
            val remote = website.profileFor(slot) ?: return null
            val current = try {
                client.collections(remote.id, website.profileToken(remote.id))
            } catch (e: FetchWebsiteException) {
                if (e.isProfileLocked) throw WebsiteProfileLockedException(slot, remote.name)
                throw e
            }
            if (current.updatedAt == null) return null
            // Not the base yet: a list read but not applied (a change here was waiting) mustn't
            // be what the next push is merged against.
            pulledCollections[remote.id] = Pulled(generation, current.version to current.collections)
            return current.collections
        }

        override suspend fun agree() {
            val remote = website.profileFor(slot) ?: return
            pulledCollections.remove(remote.id)?.let { collectionsBases.put(remote.id, it.value, it.generation) }
        }

        override suspend fun agreed(): JsonArray? = website.profileFor(slot)?.let { collectionsBases[it.id]?.second }

        // Saved as the version after the one last pulled or pushed. When a TV saved in
        // between (a 412), the two lists are merged and that is saved instead, where this
        // used to replace the TV's changes (#669); the merged list comes back on the next pull.
        override suspend fun push(collections: JsonArray): WebsitePush? {
            val generation = website.sessionGeneration
            // Not being able to ask the website fails the push, so the change stays pending (#1523).
            // No website profile in the slot: nothing was written, so it stays pending too (#1534).
            val remote = website.profileForPush(slot) ?: return null
            val token = website.profileToken(remote.id)
            val base = collectionsBases[remote.id]
            val version = base?.first ?: client.collections(remote.id, token).version
            try {
                val saved = client.putCollections(remote.id, token, collections, version)
                collectionsBases.put(remote.id, saved.version to collections, generation)
                return WebsitePush.SENT
            } catch (e: FetchWebsiteException) {
                if (e.status != 412) throw e
            }
            val current = client.collections(remote.id, token)
            val merged = FetchWebsiteCollectionsMerge.merge(base?.second, collections, current.collections)
            client.putCollections(remote.id, token, merged, current.version)
            // The base stays: this computer doesn't hold the merged list until its next pull.
            // Were it the base now, the next edit here would put back what was removed there.
            return WebsitePush.MERGED
        }
    }

    /** Per website profile: the version and collections last pulled from or pushed to the website. */
    private val collectionsBases = BaseMap<String, Pair<Int, JsonArray>, VersionedCollections>(
        { it.collections }, { b, m -> b.copy(collections = m) }, { VersionedCollections(it.first, it.second) }, { it.version to it.collections }
    )

    /** Per website profile: the collections last read, until this computer holds them ([CollectionsRemote.agree]). */
    private val pulledCollections = java.util.concurrent.ConcurrentHashMap<String, Pulled<Pair<Int, JsonArray>>>()

    // --- Report ---

    /** Tells the website how the sync went for profile [slot], for its overview. Best effort. */
    suspend fun report(error: Throwable?, slot: Int? = null) {
        try {
            client.reportSync(
                AppInfo.version,
                FLAVOR,
                ok = error == null,
                error = error?.let { it.message ?: it.javaClass.simpleName },
                profileId = slot?.let { website.profileFor(it)?.id }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private inline fun <T> unlessLocked(block: () -> T): T? = try {
        block()
    } catch (e: FetchWebsiteException) {
        if (e.isProfileLocked) null else throw e
    }

    companion object {
        /** What the website's overview lists this build as, next to the TV's flavours. */
        const val FLAVOR = "desktop"
    }
}

/**
 * What a key sync left: the website profile it was for, the keys this computer had when they were
 * merged ([read]), and the merge. A key that isn't [read]'s any more was changed here meanwhile
 * and keeps its newer value; [merged]'s base still says what the website holds, so it goes up next.
 */
data class ProviderKeySyncResult(val profileId: String, val read: Map<String, String>, val merged: com.fetch.tv.data.website.FetchProviderKeys.Merged)

/** What a settings push left: the website profile it was for, and the base to keep for the next push. */
data class SharedSettingsPushResult(val profileId: String, val base: JsonObject)

/**
 * Translations between the website's profiles, addons and Home rows and the TV's sync shapes
 * the desktop already merges, ported from the TV's `FetchWebsiteMappings` and
 * `FetchWebsiteTvMappings`. Pure, so the rules that decide what survives a sync are testable.
 */
object FetchWebsiteMappings {

    // --- Profiles ---

    /** A website profile in the TV's sync shape, in the slot the website gave this computer. */
    fun toRemoteProfile(remote: WebsiteProfile, local: DesktopProfile?): RemoteProfile = RemoteProfile(
        profileIndex = remote.slot,
        name = remote.name,
        avatarColorHex = (remote.avatarColorHex ?: local?.colorHex)
            ?.let { com.fetch.tv.domain.model.profileAvatarColor(it) }
            ?: PROFILE_AVATAR_COLORS[(remote.slot - 1).mod(PROFILE_AVATAR_COLORS.size)],
        usesPrimaryAddons = remote.usesPrimaryAddons,
        avatarId = remote.avatarId,
        // The website only knows avatar ids.
        avatarUrl = null,
        profileBackgroundId = remote.profileBackgroundId,
        profileBackgroundUrl = local?.profileBackgroundUrl?.takeIf { remote.profileBackgroundId == local.profileBackgroundId }
    )

    /**
     * [local] with the website's profiles merged in by [SyncMerge.profiles]. The website is where
     * PINs and parental limits are set while paired: a profile it locks asks for its PIN online
     * until it has been right once here, the copy kept for offline unlocks goes when the website
     * says the profile has no PIN, and the website's limits replace the ones here, as on TV.
     */
    fun mergeProfiles(local: List<DesktopProfile>, remote: List<WebsiteProfile>): List<DesktopProfile> {
        if (remote.isEmpty()) return local
        val localById = local.associateBy { it.id }
        val merged = SyncMerge.profiles(local, remote.map { toRemoteProfile(it, localById[it.slot]) }).local
        val bySlot = remote.associateBy { it.slot }
        return merged.map { profile ->
            val theirs = bySlot[profile.id] ?: return@map profile
            val pinHash = if (theirs.hasPin) profile.pinHash else null
            profile.copy(pinHash = pinHash, serverLocked = theirs.hasPin && pinHash == null, limits = limits(profile.limits, theirs.parental), kidsRules = kidsRules(theirs.parental))
        }
    }

    /**
     * The website's parental settings over [local], which keeps what the website doesn't hold
     * (daily minutes, bedtime, the autoplay cap). A rating this build doesn't know reads as the
     * strictest, so an unreadable limit can't loosen anything.
     */
    fun limits(local: ProfileLimits, parental: WebsiteParental): ProfileLimits {
        val level = parental.maxRating?.let { CertificationLevel.fromName(it) ?: CertificationLevel.ALL_AGES }
        return local.copy(maxRating = level?.name, allowUnrated = level == null || parental.allowUnrated, kidsProfile = parental.isKidsProfile)
    }

    /** A kids profile's rules: the website's, or the TV's defaults until one is set. None on any other profile. */
    fun kidsRules(parental: WebsiteParental): com.fetch.tv.core.parental.KidsRules? =
        if (parental.isKidsProfile) parental.kidsRules ?: com.fetch.tv.core.parental.KidsRules.Default else null

    /** What is sent for a profile edited here (the TV's `toWebsiteBody`). Never a PIN: the website checks those. */
    fun toWebsiteBody(profile: RemoteProfile, limits: ProfileLimits): JsonObject = buildJsonObject {
        put("name", profile.name)
        put("avatarColorHex", profile.avatarColorHex.takeIf { COLOR.matches(it) })
        // Only ids the website can draw; another catalog's avatar means nothing there.
        put("avatarId", profile.avatarId?.takeIf { it.startsWith(com.fetch.desktop.data.BundledAvatars.ID_PREFIX) })
        put("profileBackgroundId", profile.profileBackgroundId?.takeIf { ASSET_ID.matches(it) })
        if (profile.profileIndex != DesktopProfile.PRIMARY_ID) put("usesPrimaryAddons", profile.usesPrimaryAddons)
        val level = limits.maxRating?.let { CertificationLevel.fromName(it) ?: CertificationLevel.ALL_AGES }
        put(
            "parental",
            buildJsonObject {
                put("isKidsProfile", limits.kidsProfile)
                put("maxRating", level?.name)
                put("allowUnrated", level == null || limits.allowUnrated)
            }
        )
    }

    private const val PARENTAL = "parental"

    /**
     * The fields of [body] that differ from [base], the same profile as this computer last took
     * it from the website, so a push sends only what was changed here (#1522); the parental
     * settings field by field. Empty when nothing changed here.
     */
    fun changedFields(body: JsonObject, base: JsonObject): JsonObject {
        val changed = body.filter { (key, value) -> key != PARENTAL && value != base[key] }.toMutableMap()
        val parental = body[PARENTAL] as? JsonObject
        if (parental != null) {
            val baseParental = base[PARENTAL] as? JsonObject
            val changedParental = parental.filter { (key, value) -> value != baseParental?.get(key) }
            if (changedParental.isNotEmpty()) changed[PARENTAL] = JsonObject(changedParental)
        }
        return JsonObject(changed)
    }

    /**
     * [base] with the fields in [sent] laid over it, the parental settings field by field;
     * `expectedProfileId` isn't a field of the profile.
     */
    fun withSent(base: JsonObject, sent: JsonObject?): JsonObject {
        if (sent == null) return base
        val result = base.toMutableMap()
        sent.forEach { (key, value) ->
            when {
                key == "expectedProfileId" -> Unit
                key == PARENTAL && value is JsonObject -> result[PARENTAL] = JsonObject(((base[PARENTAL] as? JsonObject) ?: JsonObject(emptyMap())) + value)
                else -> result[key] = value
            }
        }
        return JsonObject(result)
    }

    private val COLOR = Regex("^#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$")
    private val ASSET_ID = Regex("^[A-Za-z0-9:_.-]{1,100}$")

    // --- Addons ---

    private const val MANIFEST_SUFFIX = "/manifest.json"

    /** The website's list in the TV's sync shape, with base URLs as this computer keeps them. */
    fun toRemoteAddons(addons: List<WebsiteAddon>): List<RemoteAddon> = addons.mapIndexed { index, addon ->
        RemoteAddon(SyncMerge.canonicalAddonUrl(addon.manifestUrl), index, addon.enabled, addon.name?.takeIf { it.isNotBlank() })
    }

    /**
     * This computer's addon list ([local]) merged three ways into the website's newer one
     * ([remote]) against the list both last agreed on ([base]); see [FetchWebsiteListMerge]. An
     * addon both have keeps the switch of whichever side changed it, and the website's name.
     */
    fun mergeAddons(base: List<RemoteAddon>, local: List<RemoteAddon>, remote: List<RemoteAddon>): List<RemoteAddon> =
        FetchWebsiteListMerge.merge(
            base = base.sortedBy { it.order },
            local = local.sortedBy { it.order },
            remote = remote.sortedBy { it.order },
            key = { SyncMerge.addonKey(it.url) },
            mergeEntry = { was, ours, theirs ->
                theirs.copy(
                    url = ours.url,
                    enabled = FetchWebsiteListMerge.pick(was?.enabled, ours.enabled, theirs.enabled, was != null),
                    name = theirs.name ?: ours.name
                )
            }
        ).mapIndexed { index, addon -> addon.copy(order = index) }

    fun toWebsiteAddons(addons: List<RemoteAddon>): List<WebsiteAddon> = addons.sortedBy { it.order }.map { addon ->
        WebsiteAddon(toManifestUrl(addon.url), addon.enabled, addon.name?.takeIf { it.isNotBlank() })
    }

    /**
     * The website wants the manifest address; this computer keeps the addon's base URL. The query,
     * which some addons use for their settings, stays after the manifest path.
     */
    fun toManifestUrl(url: String): String {
        val trimmed = url.trim()
        val queryStart = trimmed.indexOf('?')
        val path = (if (queryStart >= 0) trimmed.substring(0, queryStart) else trimmed).trimEnd('/')
        val query = if (queryStart >= 0) trimmed.substring(queryStart) else ""
        val withManifest = if (path.endsWith(MANIFEST_SUFFIX, ignoreCase = true)) path else path + MANIFEST_SUFFIX
        return withManifest + query
    }

    // --- Home layout ---

    private const val ADDON_PREFIX = "addon:"
    private const val COLLECTION_PREFIX = "collection:"
    private const val BUILT_IN_PREFIX = "builtin:"
    private const val APP_BUILT_IN_PREFIX = "builtin_"

    /** `encodeURIComponent`, so a key built here is the same string the website builds. */
    fun encodeUriComponent(value: String): String {
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xff
            val ch = c.toChar()
            if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-_.!~*'()")) {
                out.append(ch)
            } else {
                out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xf])
            }
        }
        return out.toString()
    }

    fun rowKey(item: SyncCatalogItem): String = if (item.builtIn.isNotEmpty()) {
        BUILT_IN_PREFIX + item.builtIn.removePrefix(APP_BUILT_IN_PREFIX)
    } else if (item.isCollection) {
        COLLECTION_PREFIX + encodeUriComponent(item.collectionId)
    } else {
        ADDON_PREFIX + listOf(item.addonId, item.type, item.catalogId).joinToString(":") { encodeUriComponent(it) }
    }

    /** Rows the apps have their own entry for. Everything else on the website is the website's to place. */
    private fun isAppRow(key: String): Boolean =
        key.startsWith(ADDON_PREFIX) || key.startsWith(COLLECTION_PREFIX) || builtInOf(key) != null

    /** The built-in row a `builtin:` key names. Null for Continue Watching and one a newer Fetch has: the website's to place. */
    private fun builtInOf(key: String): String? =
        if (!key.startsWith(BUILT_IN_PREFIX)) null
        else (APP_BUILT_IN_PREFIX + key.removePrefix(BUILT_IN_PREFIX)).takeIf { it in com.fetch.desktop.home.HomeLayout.BUILT_INS }

    /** [payload]'s rows as the website holds them. A built-in row goes only to a website that lists it ([remote]), as on TV. */
    private fun appRows(payload: SyncHomeCatalogPayload, remote: List<WebsiteHomeRow>): List<WebsiteHomeRow> {
        val known = remote.mapTo(HashSet()) { it.key }
        return payload.items.sortedBy { it.order }.mapNotNull { item ->
            val key = rowKey(item)
            if (item.builtIn.isNotEmpty() && key !in known) return@mapNotNull null
            WebsiteHomeRow(key = key, hidden = !item.enabled, title = item.customTitle.takeIf { it.isNotBlank() })
        }
    }

    /**
     * The layout to send: this computer's rows in its order, with the rows only the website knows
     * (its lists, Continue Watching) kept where they were. An addon row the payload leaves out is
     * kept too while that addon is still in [installedAddonIds], so switching an addon off doesn't
     * throw away where its rows sat, as on TV.
     */
    fun toWebsiteRows(payload: SyncHomeCatalogPayload, remote: List<WebsiteHomeRow>, installedAddonIds: Set<String>): List<WebsiteHomeRow> {
        val ours = appRows(payload, remote)
        val sentKeys = ours.mapTo(HashSet()) { it.key }
        val result = ours.toMutableList()
        remote.forEachIndexed { index, row ->
            val keep = !isAppRow(row.key) ||
                (row.key !in sentKeys && (builtInOf(row.key) != null || addonIdOf(row.key)?.let { it in installedAddonIds } == true))
            if (keep) result.add(index.coerceAtMost(result.size), row.copy(source = null, defaultTitle = null, placed = true))
        }
        return result
    }

    /**
     * This computer's rows merged three ways into the website's newer layout ([remote]) against
     * the one both last agreed on ([base]), as on TV; see [FetchWebsiteListMerge]. A row this
     * computer doesn't send (the website's own, or one of an addon switched off here) isn't taken
     * for removed.
     */
    fun mergeWebsiteRows(
        base: List<WebsiteHomeRow>,
        payload: SyncHomeCatalogPayload,
        remote: List<WebsiteHomeRow>,
        installedAddonIds: Set<String>
    ): List<WebsiteHomeRow> = FetchWebsiteListMerge.merge(
        base = normalizedRows(base),
        local = appRows(payload, remote),
        remote = normalizedRows(remote),
        key = { it.key },
        mergeEntry = { was, ours, theirs ->
            theirs.copy(
                hidden = FetchWebsiteListMerge.pick(was?.hidden, ours.hidden, theirs.hidden, was != null),
                title = FetchWebsiteListMerge.pick(was?.title, ours.title, theirs.title, was != null)
            )
        },
        keepUnsent = { row -> !isAppRow(row.key) || builtInOf(row.key) != null || addonIdOf(row.key)?.let { it in installedAddonIds } == true }
    )

    /**
     * Rows as the website gave them, in the shape this computer sends: a title that is only the
     * row's own name is no title, as a row not renamed here has none.
     */
    fun normalizedRows(rows: List<WebsiteHomeRow>): List<WebsiteHomeRow> = rows.map { row ->
        val title = row.title?.trim()?.takeIf { it.isNotEmpty() && it != row.defaultTitle }
        row.copy(title = title, source = null, defaultTitle = null, placed = true)
    }

    /** The addon id an `addon:` row key names, decoded; null for any other row. */
    private fun addonIdOf(key: String): String? {
        if (!key.startsWith(ADDON_PREFIX)) return null
        val parts = key.removePrefix(ADDON_PREFIX).split(":")
        return if (parts.size == 3) decode(parts[0]) else null
    }

    /**
     * The website's layout as the TV's payload. Only addon catalogs, collections and the built-in
     * rows someone has arranged become items;
     * a catalog row takes the name it was given on the website or another device ([remoteCustomTitle]).
     */
    fun fromWebsiteRows(rows: List<WebsiteHomeRow>, local: SyncHomeCatalogPayload): SyncHomeCatalogPayload {
        val localByKey = local.items.associateBy { rowKey(it) }
        val items = rows.filter { isAppRow(it.key) && (it.placed || builtInOf(it.key) == null) }.mapNotNull { row -> itemFor(row, localByKey[row.key]) }
            .mapIndexed { index, item -> item.copy(order = index) }
        return local.copy(items = items)
    }

    /**
     * The name a catalog row was given on the website or another device: "" when it carries the
     * catalog's own name again. Null when the website doesn't say what that own name is (an older
     * server), so the name given here stands.
     */
    internal fun remoteCustomTitle(row: WebsiteHomeRow): String? {
        val default = row.defaultTitle ?: return null
        val title = row.title?.trim().orEmpty()
        return if (title.isEmpty() || title == default) "" else title
    }

    private fun itemFor(row: WebsiteHomeRow, local: SyncCatalogItem?): SyncCatalogItem? {
        val enabled = !row.hidden
        // Only catalog rows are renamed; a Home folder keeps the name it has as a folder.
        val title = if (row.key.startsWith(ADDON_PREFIX)) remoteCustomTitle(row) else null
        if (local != null) return local.copy(enabled = enabled, customTitle = title ?: local.customTitle)
        builtInOf(row.key)?.let { return SyncCatalogItem(addonId = "", type = "", catalogId = "", enabled = enabled, builtIn = it) }
        if (row.key.startsWith(COLLECTION_PREFIX)) {
            val id = decode(row.key.removePrefix(COLLECTION_PREFIX)) ?: return null
            return SyncCatalogItem(addonId = "", type = "", catalogId = "", enabled = enabled, isCollection = true, collectionId = id)
        }
        val parts = row.key.removePrefix(ADDON_PREFIX).split(":")
        if (parts.size != 3) return null
        val (addonId, type, catalogId) = parts.map { decode(it) ?: return null }
        return SyncCatalogItem(addonId = addonId, type = type, catalogId = catalogId, enabled = enabled, customTitle = title.orEmpty())
    }

    private fun decode(part: String): String? = runCatching {
        java.net.URLDecoder.decode(part.replace("+", "%2B"), Charsets.UTF_8.name())
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}
