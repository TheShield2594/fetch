package com.fetch.tv.data.website.device

import com.fetch.tv.core.parental.ApprovedTitle
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.parental.PinAttemptPolicy
import com.fetch.tv.core.parental.ProfilePinHasher
import com.fetch.tv.core.sync.SyncedSettingsCopy
import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.FetchServerAddress
import com.fetch.tv.data.website.FetchWebsiteListMerge
import com.fetch.tv.data.website.FetchWebsiteProgressProjection
import com.fetch.tv.data.website.FetchWebsiteTrackingSnapshot
import com.fetch.tv.data.website.HubPairingPoll
import com.fetch.tv.data.website.PairingHubClient
import com.fetch.tv.data.website.api.FetchWebsiteClient
import com.fetch.tv.data.website.api.FetchWebsiteException
import com.fetch.tv.data.website.api.FetchWebsiteSignedOutException
import com.fetch.tv.data.website.api.WebsiteAddon
import com.fetch.tv.data.website.api.WebsiteHomeRow
import com.fetch.tv.data.website.api.WebsitePairingPoll
import com.fetch.tv.data.website.api.WebsiteProfile
import com.fetch.tv.data.website.api.WebsiteProfileAccess
import com.fetch.tv.data.website.api.WebsiteSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// A device's own profiles and their data, and its sign-in to a Fetch website, as the Apple TV
// keeps them: profiles from the website by slot, each profile's addons (with the TV's sync rules:
// the website's list wins on a pull, a change made here goes up as the next version and is
// merged three ways if the website's list moved meanwhile), its Home layout and its synced
// settings. Watch state is WebsiteWatchTracker's. The layout on disk follows the desktop's: the
// primary profile (slot 1) at the top, the others under profiles/<slot>/.

/** Files under the device's storage folder, by relative path ("profiles/2/addons.json"). */
interface DeviceFiles {
    fun read(path: String): String?

    /** Writes [text] at [path], making folders as needed; null deletes the file. */
    fun write(path: String, text: String?)
}

/** Secrets (the device token, profile tokens): the Keychain on Apple TV. */
interface DeviceSecrets {
    fun read(key: String): String?

    /** Stores [value] under [key]; null deletes it. */
    fun write(key: String, value: String?)
}

/** One of the device's profiles. [slot] is its place on the website (1 is the primary). */
@Serializable
data class DeviceProfile(
    val slot: Int,
    val name: String,
    /** The website profile in this slot; null while the device isn't paired, or before it is read. */
    val websiteId: String? = null,
    /** The website has a PIN on it; it must be entered before the profile opens. */
    val hasPin: Boolean = false,
    /** A hash of the PIN as last entered here, so it can be checked while the website is out of reach. */
    val pinHash: String? = null,
    val avatarColorHex: String? = null,
    val avatarId: String? = null,
    /** Reads (and changes) the primary profile's addons rather than its own. */
    val usesPrimaryAddons: Boolean = false,
    val isKidsProfile: Boolean = false,
    val maxRating: String? = null,
    val allowUnrated: Boolean = true,
    /** The website's kids rules for it; null when it has none (a kids profile then follows [KidsRules.Default]). */
    val kidsRules: KidsRules? = null,
    /**
     * A Simple profile, as on the Android TV: Continue Watching and the Watchlist on Home, Play
     * starts without the sources list, the next episode always on. Kept on this device (the
     * website doesn't carry it), through syncs, until the website profile in its slot changes.
     */
    val isSimple: Boolean = false
) {
    val isPrimary: Boolean get() = slot == PRIMARY_SLOT

    /** Where this profile's files are: the top of the storage folder for the primary. */
    val folder: String get() = folderOf(slot)

    companion object {
        const val PRIMARY_SLOT = 1
        const val MAX_PROFILES = 6

        fun folderOf(slot: Int): String = if (slot == PRIMARY_SLOT) "" else "profiles/$slot/"
    }
}

@Serializable
data class DeviceProfilesFile(
    val profiles: List<DeviceProfile> = listOf(DeviceProfile(DeviceProfile.PRIMARY_SLOT, "Me")),
    /** The profile opened last, which opens again when it needs no PIN. */
    val lastSlot: Int? = null,
    /** The website signed this device out (revoked it there); shown once. */
    val signedOutByWebsite: Boolean = false,
    /** Wrong PINs in a row per slot, and until when the slot takes no more ([PinAttemptPolicy]). */
    val pinFailures: Map<Int, Int> = emptyMap(),
    val pinLockedUntil: Map<Int, Long> = emptyMap(),
    /**
     * Slots still to go up to a website that had no profiles: the first upload can stop part
     * way, and a slot waiting here must not read as one the website deleted.
     */
    val uploading: List<Int> = emptyList()
)

/** An addon in a profile's list, in order. [manifestUrl] is the manifest's address, as the website keeps it. */
@Serializable
data class DeviceAddon(val manifestUrl: String, val enabled: Boolean = true, val name: String? = null)

/**
 * A profile's addon list, and what was last agreed with the website: [agreedVersion] and [agreed]
 * (null before the first pull). [pending] is a change made here the website hasn't taken yet.
 */
@Serializable
data class DeviceAddonsFile(
    val addons: List<DeviceAddon> = emptyList(),
    val agreedVersion: Int? = null,
    val agreed: List<DeviceAddon>? = null,
    val pending: Boolean = false,
    /**
     * The website profile [agreedVersion] and [agreed] were agreed with. Against any other (after
     * pairing with another website, or the slot changing hands) they mean nothing, and the list
     * syncs as on a first sync.
     */
    val agreedWith: String? = null
)

/** A profile's Home layout as the website keeps it; empty before the first pull or when it has none. */
@Serializable
data class DeviceHomeLayout(val rows: List<WebsiteHomeRow> = emptyList(), val version: Int = 0)

/** The profile's synced settings blob (the TV's format), as last read. */
@Serializable
data class DeviceSettings(val settings: JsonObject = JsonObject(emptyMap()), val version: Int = 0)

/** Where pairing has got to, for the screen showing it. */
sealed interface PairingStep {
    /** Show [code], and a QR code for [link]. [viaHub]: confirmed on any Fetch website through watchfetch.tv. */
    data class ShowCode(val code: String, val link: String?, val expiresAtMs: Long, val viaHub: Boolean) : PairingStep

    /** A website confirmed the code. Show [apiUrl], and ask whether to sign in there. */
    data class ConfirmAddress(val apiUrl: String) : PairingStep

    /** The address was accepted; collecting the sign-in from it. */
    data class Connecting(val apiUrl: String) : PairingStep
}

sealed interface PairingOutcome {
    data class Paired(val deviceName: String) : PairingOutcome
    data object Expired : PairingOutcome

    /** The website's address was turned down on this device; nothing was sent to it. */
    data object Refused : PairingOutcome

    /** [hubUnavailable]: watchfetch.tv couldn't be reached; pairing by address still works. */
    data class Failed(val message: String, val hubUnavailable: Boolean = false) : PairingOutcome
}

sealed interface UnlockResult {
    data object Opened : UnlockResult
    data object WrongPin : UnlockResult
    data class LockedOut(val retryAfterSeconds: Int) : UnlockResult

    /** The website couldn't be reached and the PIN was never entered here, so it can't be checked. */
    data object CantCheck : UnlockResult
}

/**
 * The device's profiles, their addons and settings, and its sign-in to a Fetch website. Not
 * thread-safe: use it from one thread (the main one on Apple TV); its suspend calls resume there.
 */
class DeviceAccount(
    private val files: DeviceFiles,
    private val secrets: DeviceSecrets,
    http: HttpTransport,
    private val deviceName: String,
    private val now: () -> Long = ::currentTimeMillis,
    hubUrl: String = PairingHubClient.DEFAULT_URL
) : WebsiteProfileAccess {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    private var sessionCache: WebsiteSession? = readSecret(SESSION_KEY, WebsiteSession.serializer())

    val session: WebsiteSession? get() = sessionCache

    override val isPaired: Boolean get() = sessionCache != null

    // An answer to a session that ended meanwhile is dropped: its profiles, addons or 401 belong
    // to a sign-in that is gone.
    override val client = FetchWebsiteClient(http, session = { sessionCache }, dropStaleAnswers = true, onSignedOut = { signOut(byWebsite = true) })

    private val hub = PairingHubClient(http, hubUrl)

    var profilesFile: DeviceProfilesFile = load(PROFILES, DeviceProfilesFile.serializer()) ?: DeviceProfilesFile()
        private set

    val profiles: List<DeviceProfile> get() = profilesFile.profiles.sortedBy { it.slot }

    /** The website's profiles as last read, by slot. */
    private var remote: List<WebsiteProfile> = emptyList()

    /** Profile tokens by website profile id, with when each stops being trusted here. */
    private val tokens = HashMap<String, Pair<String, Long>>()

    /**
     * The primary profile's tokens taken only to sync its addons for a profile that reads them
     * (#1547), by website profile id. Kept apart from [tokens], which open a profile without
     * its PIN: the primary still asks for its PIN on the picker.
     */
    private val addonsTokens = HashMap<String, Pair<String, Long>>()

    /**
     * Profiles whose PIN was checked here against its hash while the website was out of reach,
     * by slot: the website profile and until when. They open without a website token; the
     * website still asks for the PIN when it is back.
     */
    private val localUnlocks = HashMap<Int, Pair<String?, Long>>()

    // --- Pairing ---

    /**
     * Pairs through the pairing hub: shows its code, waits for a website to confirm it, then
     * collects the sign-in from that website with the handoff secret only this device knows.
     * [accept] is asked first, with the website's API address after
     * [PairingStep.ConfirmAddress]: nothing is sent there unless it answers true.
     */
    suspend fun pairViaHub(onStep: (PairingStep) -> Unit, accept: suspend (String) -> Boolean): PairingOutcome {
        val secret = PairingHubClient.newHandoffSecret()
        val check = PairingHubClient.newCheck()
        val start = try {
            hub.start(deviceName, PairingHubClient.hash(secret))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return PairingOutcome.Failed(e.message ?: "watchfetch.tv couldn't be reached", hubUnavailable = true)
        }
        val expiresAt = start.expiresAt.let(::parseIsoInstantMillis) ?: (now() + 10 * 60_000L)
        onStep(PairingStep.ShowCode(PairingHubClient.shownCode(start.code, check), start.linkUrl ?: PairingHubClient.linkUrl(start.code), expiresAt, viaHub = true))
        val interval = start.intervalSec.coerceIn(1, 30) * 1000L
        var failures = 0
        while (true) {
            delay(interval)
            val poll = try {
                hub.poll(start.pollSecret).also { failures = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (++failures >= 10) return PairingOutcome.Failed(e.message ?: "watchfetch.tv stopped answering")
                continue
            }
            when (poll) {
                HubPairingPoll.Pending -> if (now() > expiresAt) return PairingOutcome.Expired
                HubPairingPoll.Expired -> return PairingOutcome.Expired
                is HubPairingPoll.Linked -> {
                    onStep(PairingStep.ConfirmAddress(poll.apiUrl))
                    val accepted = withTimeoutOrNull(ACCEPT_MS) { accept(poll.apiUrl) } ?: return PairingOutcome.Expired
                    if (!accepted) return PairingOutcome.Refused
                    onStep(PairingStep.Connecting(poll.apiUrl))
                    // The website stores the pairing a moment after it tells the hub.
                    val deadline = now() + HANDOFF_MS
                    while (now() < deadline) {
                        // Each poll, and each wait between them, ends by the deadline.
                        val answer = try {
                            withTimeoutOrNull((deadline - now()).coerceAtLeast(1L)) { client.pollPairing(poll.apiUrl, secret, check) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        if (answer is WebsitePairingPoll.Approved) return approve(poll.apiUrl, answer)
                        val left = deadline - now()
                        if (left > 0) delay(minOf(1_500L, left))
                    }
                    return PairingOutcome.Failed("${poll.apiUrl} confirmed the code but didn't hand over the sign-in. Try again.")
                }
            }
        }
    }

    /** Pairs with the website at [address] (its own address, or its API's) by a code confirmed there. */
    suspend fun pairWithAddress(address: String, onStep: (PairingStep) -> Unit): PairingOutcome {
        if (FetchServerAddress.normalize(address) == null) return PairingOutcome.Failed("That doesn’t look like a web address.")
        try {
            val server = client.resolveServer(address)
                ?: return PairingOutcome.Failed("No Fetch website answered at that address. Check it opens in a browser.")
            val start = client.startPairing(server.apiUrl, deviceName)
            val expiresAt = start.expiresAt.let(::parseIsoInstantMillis) ?: (now() + 5 * 60_000L)
            // The website address that just worked beats the server's own idea of it.
            val link = server.webUrl?.let { FetchServerAddress.confirmUrl(it, start.code) } ?: start.confirmUrl
            onStep(PairingStep.ShowCode(start.code, link, expiresAt, viaHub = false))
            val interval = start.intervalSec.coerceIn(1, 30) * 1000L
            while (true) {
                delay(interval)
                when (val poll = client.pollPairing(server.apiUrl, start.pollSecret)) {
                    WebsitePairingPoll.Pending -> if (now() > expiresAt) return PairingOutcome.Expired
                    WebsitePairingPoll.Expired -> return PairingOutcome.Expired
                    is WebsitePairingPoll.Approved -> return approve(server.apiUrl, poll)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return PairingOutcome.Failed(e.message ?: "Pairing failed")
        }
    }

    private fun approve(serverUrl: String, poll: WebsitePairingPoll.Approved): PairingOutcome {
        val name = poll.deviceName.ifBlank { deviceName }
        val session = WebsiteSession(serverUrl, poll.token, name)
        writeSecret(SESSION_KEY, session, WebsiteSession.serializer())
        // Paired only if it will still be after a restart.
        if (readSecret(SESSION_KEY, WebsiteSession.serializer()) != session) {
            return PairingOutcome.Failed("The sign-in couldn't be saved on this device. Try again.")
        }
        sessionCache = session
        remote = emptyList()
        tokens.clear()
        addonsTokens.clear()
        localUnlocks.clear()
        saveProfiles(profilesFile.copy(signedOutByWebsite = false, uploading = emptyList()))
        return PairingOutcome.Paired(name)
    }

    /**
     * Signs this device out. Its profiles stay, without their website links, PIN hashes or the
     * website's lock; their addons and progress stay too.
     */
    fun signOut(byWebsite: Boolean = false) {
        secrets.write(SESSION_KEY, null)
        // Once more if it stayed: a sign-in left behind would come back at the next start.
        if (secrets.read(SESSION_KEY) != null) secrets.write(SESSION_KEY, null)
        sessionCache = null
        remote = emptyList()
        (tokens.keys + addonsTokens.keys + profilesFile.profiles.mapNotNull { it.websiteId }).forEach {
            secrets.write(TOKEN_PREFIX + it, null)
            secrets.write(ADDONS_TOKEN_PREFIX + it, null)
        }
        profilesFile.profiles.mapNotNull { it.websiteId }.forEach { secrets.write(PROVIDER_KEYS_PREFIX + it, null) }
        tokens.clear()
        addonsTokens.clear()
        localUnlocks.clear()
        saveProfiles(
            profilesFile.copy(
                profiles = profilesFile.profiles.map { it.copy(websiteId = null, hasPin = false, pinHash = null) },
                signedOutByWebsite = byWebsite,
                pinFailures = emptyMap(),
                pinLockedUntil = emptyMap(),
                uploading = emptyList()
            )
        )
    }

    fun dismissSignedOutNotice() = saveProfiles(profilesFile.copy(signedOutByWebsite = false))

    // --- Profiles ---

    /**
     * Reads the website's profiles and makes them this device's, slot for slot. A website with
     * none yet is given this device's. A profile the website deleted goes, with its files; one
     * whose slot now holds a different website profile starts afresh (#1521). Without a
     * website, or when it can't be reached, the profiles stay as they are.
     */
    suspend fun refreshProfiles(): List<DeviceProfile> {
        if (!isPaired) return profiles
        var websites = client.profiles()
        if (websites.isEmpty() && profilesFile.uploading.isEmpty()) {
            saveProfiles(profilesFile.copy(uploading = profiles.map { it.slot }))
        }
        if (profilesFile.uploading.isNotEmpty()) {
            // Slot by slot, so an upload that stops part way carries on from there next time.
            val there = websites.map { it.slot }.toSet()
            for (slot in profilesFile.uploading) {
                val local = profile(slot)
                if (local != null && slot !in there) {
                    try {
                        client.putProfile(slot, profileBody(local))
                    } catch (e: FetchWebsiteException) {
                        // Refused for good (the website's limit, say): it stays here only.
                        if (e.status !in 400..499 || e.status in RETRYABLE) throw e
                    }
                }
                saveProfiles(profilesFile.copy(uploading = profilesFile.uploading - slot))
            }
            websites = client.profiles()
        }
        remote = websites
        val old = profilesFile.profiles.associateBy { it.slot }
        val bySlot = websites.associateBy { it.slot }
        // Slots whose website profile was deleted, or replaced by another: their files, PIN
        // attempts, token, provider keys and any PIN checked here go with it (sign-out finds
        // secrets only by the profiles still held, so these would otherwise stay).
        // (A website left with none, every upload refused, takes nothing from here.)
        val ended = if (websites.isEmpty()) emptyList() else old.values.filter { held ->
            bySlot[held.slot].let { it == null || (held.websiteId != null && held.websiteId != it.id) }
        }
        ended.forEach { clearProfileFiles(it.slot) }
        ended.forEach { held ->
            held.websiteId?.let { id ->
                forgetToken(id)
                secrets.write(PROVIDER_KEYS_PREFIX + id, null)
            }
            localUnlocks.remove(held.slot)
        }
        val endedSlots = ended.map { it.slot }.toSet()
        val merged = websites.sortedBy { it.slot }.map { site ->
            val held = old[site.slot]?.takeIf { it.slot !in endedSlots }
            DeviceProfile(
                slot = site.slot,
                name = site.name,
                websiteId = site.id,
                hasPin = site.hasPin,
                pinHash = held?.pinHash?.takeIf { site.hasPin },
                avatarColorHex = site.avatarColorHex,
                avatarId = site.avatarId,
                usesPrimaryAddons = site.usesPrimaryAddons && site.slot != DeviceProfile.PRIMARY_SLOT,
                isKidsProfile = site.parental.isKidsProfile,
                maxRating = site.parental.maxRating,
                allowUnrated = site.parental.allowUnrated,
                kidsRules = site.parental.kidsRules,
                isSimple = held?.isSimple == true
            )
        }
        val kept = merged.map { it.slot }.toSet()
        saveProfiles(
            profilesFile.copy(
                profiles = merged.ifEmpty { profilesFile.profiles },
                lastSlot = profilesFile.lastSlot?.takeIf { it in kept },
                pinFailures = profilesFile.pinFailures - endedSlots,
                pinLockedUntil = profilesFile.pinLockedUntil - endedSlots
            )
        )
        return profiles
    }

    private fun profileBody(profile: DeviceProfile): JsonObject = buildJsonObject {
        put("name", profile.name)
        profile.avatarColorHex?.let { put("avatarColorHex", it) }
        if (!profile.isPrimary) put("usesPrimaryAddons", profile.usesPrimaryAddons)
    }

    fun profile(slot: Int): DeviceProfile? = profilesFile.profiles.firstOrNull { it.slot == slot }

    /** Whether [slot] can open without a PIN now: it has none, or its PIN was entered and is still trusted. */
    fun canOpenWithoutPin(slot: Int): Boolean {
        val profile = profile(slot) ?: return false
        if (!profile.hasPin) return true
        val id = profile.websiteId ?: return true
        if (profileToken(id) != null) return true
        val local = localUnlocks[slot] ?: return false
        return local.first == id && local.second > now()
    }

    /**
     * The website asked for [slot]'s PIN although a token was held for it (the PIN changed, or
     * the token was revoked there): it, and the profile whose addons [slot] reads, need their
     * PIN again before they open.
     */
    fun forgetProfileAccess(slot: Int) {
        forgetProfileAccess(listOf(slot, addonsSlot(slot)).mapNotNull { profile(it)?.websiteId }.toSet())
    }

    /**
     * Forgets access for exactly the website profiles in [profileIds]: the ones a failed request
     * used, which may no longer be the ones its slot points at by the time it answers.
     */
    fun forgetProfileAccess(profileIds: Set<String>) {
        profileIds.forEach(::forgetToken)
        localUnlocks.entries.removeAll { (slot, unlock) -> unlock.first?.let { it in profileIds } == true || profile(slot)?.websiteId?.let { it in profileIds } == true }
    }

    private fun forgetToken(profileId: String) {
        tokens.remove(profileId)
        secrets.write(TOKEN_PREFIX + profileId, null)
        addonsTokens.remove(profileId)
        secrets.write(ADDONS_TOKEN_PREFIX + profileId, null)
    }

    /**
     * Checks [pin] for [slot]: with the website when it can be reached (and keeps its profile
     * token), else against the hash kept from the last time it was entered here. Wrong PINs lock
     * the profile for a while ([PinAttemptPolicy]). Without [trust] (a parent's PIN asked for
     * something else, such as more screen time) the profile doesn't open without its PIN after.
     */
    suspend fun unlock(slot: Int, pin: String, trust: Boolean = true): UnlockResult {
        val profile = profile(slot) ?: return UnlockResult.WrongPin
        if (!profile.hasPin) return UnlockResult.Opened
        val lockedUntil = profilesFile.pinLockedUntil[slot] ?: 0L
        if (lockedUntil > now()) return UnlockResult.LockedOut(PinAttemptPolicy.retryAfterSeconds(lockedUntil, now()))
        val id = profile.websiteId
        if (id != null && isPaired) {
            val token = try {
                client.verifyPin(id, pin)
            } catch (e: CancellationException) {
                throw e
            } catch (_: FetchWebsiteSignedOutException) {
                // The website signed this device out meanwhile; the PIN state went with it.
                return UnlockResult.CantCheck
            } catch (e: FetchWebsiteException) {
                if (profile(slot)?.websiteId != id) return UnlockResult.CantCheck
                if (e.status == 429) return UnlockResult.LockedOut(e.retryAfterSec ?: 60)
                return checkLocally(profile, pin, trust)
            } catch (_: Exception) {
                if (profile(slot)?.websiteId != id) return UnlockResult.CantCheck
                return checkLocally(profile, pin, trust)
            }
            // Another website profile took the slot while the PIN was on its way: the answer
            // was about the one that left, so it changes nothing here.
            if (profile(slot)?.websiteId != id) return UnlockResult.CantCheck
            if (token == null) return wrongPin(slot)
            if (trust) rememberToken(id, token)
            return opened(profile, pin)
        }
        return checkLocally(profile, pin, trust)
    }

    /**
     * Checks the primary profile's PIN so that [slot], which reads the primary's addons, can sync
     * them with the website (#1547). The website's token is kept for the addons alone: the
     * primary still asks for its PIN on the picker. It needs the website, since only the website
     * gives a token; a PIN it can't check is [UnlockResult.CantCheck]. Wrong PINs count towards
     * the primary's lockout, as they do on the picker.
     */
    suspend fun unlockAddons(slot: Int, pin: String): UnlockResult {
        val owner = addonsSlot(slot)
        val profile = profile(owner) ?: return UnlockResult.WrongPin
        if (canSyncAddons(slot)) return UnlockResult.Opened
        val lockedUntil = profilesFile.pinLockedUntil[owner] ?: 0L
        if (lockedUntil > now()) return UnlockResult.LockedOut(PinAttemptPolicy.retryAfterSeconds(lockedUntil, now()))
        val id = profile.websiteId
        if (id == null || !isPaired) return UnlockResult.CantCheck
        val token = try {
            client.verifyPin(id, pin)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchWebsiteException) {
            if (profile(owner)?.websiteId == id && e.status == 429) return UnlockResult.LockedOut(e.retryAfterSec ?: 60)
            return UnlockResult.CantCheck
        } catch (_: Exception) {
            return UnlockResult.CantCheck
        }
        // Another website profile took the slot meanwhile: the answer was about the one that left.
        if (profile(owner)?.websiteId != id) return UnlockResult.CantCheck
        if (token == null) return wrongPin(owner)
        val until = now() + TOKEN_TRUST_MS
        addonsTokens[id] = token to until
        secrets.write(ADDONS_TOKEN_PREFIX + id, "$until|$token")
        return opened(profile, pin)
    }

    /**
     * Whether [slot]'s addons can sync with the website now: its own list, or the primary's
     * while the primary opens without its PIN or its PIN was entered for the addons
     * ([unlockAddons]). Otherwise the list held here is used as it is.
     */
    fun canSyncAddons(slot: Int): Boolean {
        val owner = addonsSlot(slot)
        if (owner == slot || canOpenWithoutPin(owner)) return true
        val id = profile(owner)?.websiteId ?: return false
        return addonsToken(id) != null
    }

    private fun addonsToken(profileId: String): String? {
        val held = addonsTokens[profileId] ?: run {
            val raw = secrets.read(ADDONS_TOKEN_PREFIX + profileId) ?: return null
            val until = raw.substringBefore('|').toLongOrNull() ?: return null
            (raw.substringAfter('|') to until).also { addonsTokens[profileId] = it }
        }
        if (held.second <= now()) {
            addonsTokens.remove(profileId)
            secrets.write(ADDONS_TOKEN_PREFIX + profileId, null)
            return null
        }
        return held.first
    }

    private fun checkLocally(profile: DeviceProfile, pin: String, trust: Boolean): UnlockResult = when {
        profile.pinHash == null -> UnlockResult.CantCheck
        ProfilePinHasher.verify(pin, profile.pinHash) -> {
            if (trust) localUnlocks[profile.slot] = profile.websiteId to now() + TOKEN_TRUST_MS
            opened(profile, pin)
        }
        else -> wrongPin(profile.slot)
    }

    private fun opened(profile: DeviceProfile, pin: String): UnlockResult {
        val hash = if (profile.pinHash != null && ProfilePinHasher.verify(pin, profile.pinHash)) profile.pinHash else ProfilePinHasher.hash(pin)
        saveProfiles(
            profilesFile.copy(
                profiles = profilesFile.profiles.map { if (it.slot == profile.slot) it.copy(pinHash = hash) else it },
                pinFailures = profilesFile.pinFailures - profile.slot,
                pinLockedUntil = profilesFile.pinLockedUntil - profile.slot
            )
        )
        return UnlockResult.Opened
    }

    private fun wrongPin(slot: Int): UnlockResult {
        val failures = (profilesFile.pinFailures[slot] ?: 0) + 1
        val lockMs = PinAttemptPolicy.lockoutAfterFailures(failures)
        saveProfiles(
            profilesFile.copy(
                pinFailures = profilesFile.pinFailures + (slot to failures),
                pinLockedUntil = if (lockMs > 0) profilesFile.pinLockedUntil + (slot to now() + lockMs) else profilesFile.pinLockedUntil
            )
        )
        return if (lockMs > 0) UnlockResult.LockedOut(PinAttemptPolicy.retryAfterSeconds(now() + lockMs, now())) else UnlockResult.WrongPin
    }

    /** Remembers [slot] as the profile to open next time. */
    fun rememberOpened(slot: Int) = saveProfiles(profilesFile.copy(lastSlot = slot))

    /** Turns Simple on or off for [slot], on this device only; false when there's no such profile. */
    fun setSimple(slot: Int, simple: Boolean): Boolean {
        if (profile(slot) == null) return false
        saveProfiles(profilesFile.copy(profiles = profilesFile.profiles.map { if (it.slot == slot) it.copy(isSimple = simple) else it }))
        return true
    }

    // --- WebsiteProfileAccess ---

    override suspend fun profileFor(slot: Int): WebsiteProfile? {
        if (!isPaired) return null
        if (remote.isEmpty()) {
            try {
                refreshProfiles()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FetchWebsiteSignedOutException) {
                return null
            } catch (_: Exception) {
                // Unreachable: what is held here names the website profile well enough to try.
                val held = profile(slot) ?: return null
                val id = held.websiteId ?: return null
                return WebsiteProfile(slot, id, held.name, hasPin = held.hasPin, usesPrimaryAddons = held.usesPrimaryAddons)
            }
        }
        return remote.firstOrNull { it.slot == slot }
    }

    override fun knownProfileId(slot: Int): String? = if (isPaired) profile(slot)?.websiteId else null

    override fun profileToken(profileId: String): String? {
        val held = tokens[profileId] ?: readToken(profileId)?.also { tokens[profileId] = it } ?: return null
        if (held.second <= now()) {
            forgetToken(profileId)
            return null
        }
        return held.first
    }

    private fun rememberToken(profileId: String, token: String) {
        val until = now() + TOKEN_TRUST_MS
        tokens[profileId] = token to until
        secrets.write(TOKEN_PREFIX + profileId, "$until|$token")
    }

    private fun readToken(profileId: String): Pair<String, Long>? {
        val raw = secrets.read(TOKEN_PREFIX + profileId) ?: return null
        val until = raw.substringBefore('|').toLongOrNull() ?: return null
        return raw.substringAfter('|') to until
    }

    // --- Addons ---

    /** The slot whose addon list [slot] reads: the primary's for a profile that uses the primary's addons. */
    fun addonsSlot(slot: Int): Int = if (profile(slot)?.usesPrimaryAddons == true) DeviceProfile.PRIMARY_SLOT else slot

    fun addons(slot: Int): List<DeviceAddon> = addonsFile(addonsSlot(slot)).addons

    /**
     * Gives [slot] [addons] when it has no list yet: a fresh install's starter list. It is not a
     * change made here, so a website with its own list replaces it rather than receiving it.
     */
    fun seedAddons(slot: Int, addons: List<DeviceAddon>) {
        val path = DeviceProfile.folderOf(addonsSlot(slot)) + ADDONS
        if (files.read(path) == null) save(path, DeviceAddonsFile(addons = addons), DeviceAddonsFile.serializer())
    }

    /** Gives [slot] [addons] as a choice made here (an earlier build's list, even an empty one) when it has no list yet. */
    fun adoptAddons(slot: Int, addons: List<DeviceAddon>) {
        val path = DeviceProfile.folderOf(addonsSlot(slot)) + ADDONS
        if (files.read(path) == null) save(path, DeviceAddonsFile(addons = addons, pending = true), DeviceAddonsFile.serializer())
    }

    /** Replaces [slot]'s addon list with [addons], a change made here: it goes up on the next [syncAddons]. */
    fun setAddons(slot: Int, addons: List<DeviceAddon>) {
        val owner = addonsSlot(slot)
        val file = addonsFile(owner)
        if (file.addons == addons) return
        save(DeviceProfile.folderOf(owner) + ADDONS, file.copy(addons = addons, pending = true), DeviceAddonsFile.serializer())
    }

    /**
     * Brings [slot]'s addons in step with the website, as the TV does: a change made here goes up
     * first, as the version after the one last agreed (merged three ways if the website's list
     * moved meanwhile); otherwise the website's list replaces this one, unless nobody ever set
     * one there, when this one goes up. An empty website list never wipes the one here. True
     * when the list here changed.
     */
    suspend fun syncAddons(slot: Int): Boolean {
        val owner = addonsSlot(slot)
        val profile = profileFor(owner) ?: return false
        // Another profile's list: with the token its PIN gave for the addons when it isn't open.
        val token = profileToken(profile.id) ?: if (owner != slot) addonsToken(profile.id) else null
        val path = DeviceProfile.folderOf(owner) + ADDONS
        val started = addonsFile(owner)
        // What was agreed with another website profile means nothing to this one.
        val file = if (started.agreedWith == profile.id) started else started.copy(agreedVersion = null, agreed = null)
        if (file.pending) {
            // Never agreed with this website: what it holds is the version to follow, merged with
            // what was added here (nothing here is a removal from its list).
            val sent = pushAddons(profile.id, token, file)
            if (!holds(owner, profile.id) || keepEditMadeMeanwhile(path, started, profile.id)) return false
            save(path, file.copy(addons = sent.second, agreed = sent.second, agreedVersion = sent.first, pending = false, agreedWith = profile.id), DeviceAddonsFile.serializer())
            return sent.second != file.addons
        }
        val body = client.addons(profile.id, token)
        // A change made here while the list was on its way wins; it goes up next time.
        if (!holds(owner, profile.id) || addonsFile(owner) != started) return false
        val theirs = body.addons.map { DeviceAddon(it.manifestUrl, it.enabled, it.name?.takeIf(String::isNotBlank)) }
        val everSet = body.updatedAt != null || body.addons.isNotEmpty()
        if (!everSet || theirs.isEmpty()) {
            if (file.addons.isNotEmpty() && !everSet) {
                val sent = pushAddons(profile.id, token, file.copy(agreedVersion = body.version))
                if (!holds(owner, profile.id) || keepEditMadeMeanwhile(path, started, profile.id)) return false
                // The website may have taken a list of its own meanwhile: the merge is the list now.
                save(path, file.copy(addons = sent.second, agreed = sent.second, agreedVersion = sent.first, pending = false, agreedWith = profile.id), DeviceAddonsFile.serializer())
                return sent.second != file.addons
            }
            return false
        }
        save(path, DeviceAddonsFile(addons = theirs, agreedVersion = body.version, agreed = theirs, agreedWith = profile.id), DeviceAddonsFile.serializer())
        return theirs != file.addons
    }

    /**
     * The list was changed here while [started]'s went up: the newer change stays pending, to be
     * merged with what the website now holds (based on [started]'s list, not on what went up).
     * True when there was such a change.
     */
    private fun keepEditMadeMeanwhile(path: String, started: DeviceAddonsFile, profileId: String): Boolean {
        val latest = load(path, DeviceAddonsFile.serializer()) ?: return false
        if (latest == started) return false
        save(path, latest.copy(agreed = started.addons, agreedVersion = null, pending = true, agreedWith = profileId), DeviceAddonsFile.serializer())
        return true
    }

    /**
     * Sends [file]'s list as the version after the one agreed; on a conflict, or when this device
     * never agreed a version with the website, merges with the website's list first.
     */
    private suspend fun pushAddons(profileId: String, token: String?, file: DeviceAddonsFile): Pair<Int, List<DeviceAddon>> {
        if (file.agreedVersion != null) {
            try {
                val saved = client.putAddons(profileId, token, file.addons.map { WebsiteAddon(it.manifestUrl, it.enabled, it.name) }, file.agreedVersion)
                return saved.version to file.addons
            } catch (e: FetchWebsiteException) {
                if (!e.isVersionConflict) throw e
            }
        }
        val current = client.addons(profileId, token)
        val theirs = current.addons.map { DeviceAddon(it.manifestUrl, it.enabled, it.name?.takeIf(String::isNotBlank)) }
        val merged = FetchWebsiteListMerge.merge(
            base = file.agreed.orEmpty(),
            local = file.addons,
            remote = theirs,
            key = { addonKey(it.manifestUrl) },
            mergeEntry = { was, ours, theirs2 ->
                theirs2.copy(
                    manifestUrl = ours.manifestUrl,
                    enabled = FetchWebsiteListMerge.pick(was?.enabled, ours.enabled, theirs2.enabled, was != null),
                    name = theirs2.name ?: ours.name
                )
            }
        )
        val saved = client.putAddons(profileId, token, merged.map { WebsiteAddon(it.manifestUrl, it.enabled, it.name) }, current.version)
        return saved.version to merged
    }

    /**
     * Whether [slot] still holds website profile [profileId]: a refresh that ran while its
     * request was out may have given the slot to another profile, whose files an answer about
     * the old one must not touch.
     */
    private fun holds(slot: Int, profileId: String): Boolean = isPaired && profile(slot)?.websiteId == profileId

    private fun addonsFile(slot: Int): DeviceAddonsFile =
        load(DeviceProfile.folderOf(slot) + ADDONS, DeviceAddonsFile.serializer()) ?: DeviceAddonsFile()

    // --- Home layout and settings ---

    fun homeLayout(slot: Int): DeviceHomeLayout = load(DeviceProfile.folderOf(slot) + HOME_LAYOUT, DeviceHomeLayout.serializer()) ?: DeviceHomeLayout()

    fun settings(slot: Int): DeviceSettings = load(DeviceProfile.folderOf(slot) + SETTINGS, DeviceSettings.serializer()) ?: DeviceSettings()

    /**
     * Reads [slot]'s Home layout and synced settings from the website; true when either changed
     * here. A copy here with a newer version stays: an edit from this device ([editHomeLayout],
     * [editSettings]) saved while these reads were out.
     */
    suspend fun pullLayoutAndSettings(slot: Int): Boolean {
        val profile = profileFor(slot) ?: return false
        val token = profileToken(profile.id)
        val layout = client.homeLayout(profile.id, token).let { DeviceHomeLayout(it.rows, it.version) }
        val settings = client.tvSettings(profile.id, token).let { DeviceSettings(it.settings, it.version) }
        if (!holds(slot, profile.id)) return false
        var changed = false
        val localLayout = homeLayout(slot)
        if (layout != localLayout && layout.version >= localLayout.version) {
            save(DeviceProfile.folderOf(slot) + HOME_LAYOUT, layout, DeviceHomeLayout.serializer())
            changed = true
        }
        val localSettings = settings(slot)
        if (settings != localSettings && settings.version >= localSettings.version) {
            save(DeviceProfile.folderOf(slot) + SETTINGS, settings, DeviceSettings.serializer())
            changed = true
        }
        return changed
    }

    /**
     * Changes [slot]'s synced settings on the website, and here: [edit] is given the website's
     * settings as they are now and returns them changed. Sent with the version read, so a change
     * made elsewhere meanwhile (412) is read again and [edit] applied to it, once more at most,
     * as the desktop's settings push does. False when the profile isn't on the website.
     */
    suspend fun editSettings(slot: Int, edit: (JsonObject) -> JsonObject): Boolean {
        val profile = profileFor(slot) ?: return false
        val token = profileToken(profile.id)
        repeat(SETTINGS_WRITE_ATTEMPTS) { attempt ->
            val current = client.tvSettings(profile.id, token)
            val saved = try {
                client.putTvSettings(profile.id, token, edit(current.settings), current.version)
            } catch (e: FetchWebsiteException) {
                if (e.status != 412 || attempt == SETTINGS_WRITE_ATTEMPTS - 1) throw e
                return@repeat
            }
            if (holds(slot, profile.id)) {
                save(DeviceProfile.folderOf(slot) + SETTINGS, DeviceSettings(saved.settings, saved.version), DeviceSettings.serializer())
            }
            return true
        }
        return false
    }

    /**
     * Changes [slot]'s Home layout on the website, and here: [edit] is given the website's rows
     * as they are now and returns them changed. Sent with the version read, so a change made
     * elsewhere meanwhile (412) is read again and [edit] applied to it, once more at most, as
     * [editSettings] does. False when the profile isn't on the website.
     */
    suspend fun editHomeLayout(slot: Int, edit: (List<WebsiteHomeRow>) -> List<WebsiteHomeRow>): Boolean {
        val profile = profileFor(slot) ?: return false
        val token = profileToken(profile.id)
        repeat(SETTINGS_WRITE_ATTEMPTS) { attempt ->
            val current = client.homeLayout(profile.id, token)
            val saved = try {
                client.putHomeLayout(profile.id, token, edit(current.rows), current.version)
            } catch (e: FetchWebsiteException) {
                if (e.status != 412 || attempt == SETTINGS_WRITE_ATTEMPTS - 1) throw e
                return@repeat
            }
            if (holds(slot, profile.id)) {
                save(DeviceProfile.folderOf(slot) + HOME_LAYOUT, DeviceHomeLayout(saved.rows, saved.version), DeviceHomeLayout.serializer())
            }
            return true
        }
        return false
    }

    /**
     * Reads [slot]'s API keys (the MDBList key, …) from the website into the Keychain, as the
     * profile's other devices typed them; true when they changed here. This device types none, so
     * it only reads: what the website holds is what it uses. Keys the website couldn't decrypt
     * leave the last ones read in place.
     */
    suspend fun pullProviderKeys(slot: Int): Boolean {
        val profile = profileFor(slot) ?: return false
        val answer = client.providerKeys(profile.id, profileToken(profile.id))
        if (!holds(slot, profile.id) || !answer.readable) return false
        val keys = answer.keys.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
        if (keys == providerKeys(profile.id)) return false
        if (keys.isEmpty()) secrets.write(PROVIDER_KEYS_PREFIX + profile.id, null)
        else writeSecret(PROVIDER_KEYS_PREFIX + profile.id, keys, PROVIDER_KEYS)
        return true
    }

    /**
     * Sets [slot]'s API key [name] on the website to [value] (blank clears it), keeping the
     * profile's other keys, then here. Sent with the version read, so a change made elsewhere
     * meanwhile (412) is read again, once more at most, as [editSettings] does. False when the
     * profile isn't on the website, or the website can't read the keys it holds (its encryption
     * key changed): saving then would wipe the others.
     */
    suspend fun setProviderKey(slot: Int, name: String, value: String): Boolean {
        val profile = profileFor(slot) ?: return false
        val token = profileToken(profile.id)
        val wanted = value.trim()
        repeat(SETTINGS_WRITE_ATTEMPTS) { attempt ->
            val current = client.providerKeys(profile.id, token)
            if (!current.readable) return false
            val keys = (current.keys - name).filterValues { it.isNotBlank() } + (if (wanted.isEmpty()) emptyMap() else mapOf(name to wanted))
            val saved = try {
                client.putProviderKeys(profile.id, token, keys, current.version)
            } catch (e: FetchWebsiteException) {
                if (e.status != 412 || attempt == SETTINGS_WRITE_ATTEMPTS - 1) throw e
                return@repeat
            }
            if (holds(slot, profile.id)) {
                val held = (if (saved.readable) saved.keys else keys).mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
                if (held.isEmpty()) secrets.write(PROVIDER_KEYS_PREFIX + profile.id, null)
                else writeSecret(PROVIDER_KEYS_PREFIX + profile.id, held, PROVIDER_KEYS)
            }
            return true
        }
        return false
    }

    // --- Profile editor (the Android TV's Manage profiles) ---

    /** The first slot no profile fills, for a new profile; null when all [DeviceProfile.MAX_PROFILES] are taken. */
    fun freeProfileSlot(): Int? = (DeviceProfile.PRIMARY_SLOT..DeviceProfile.MAX_PROFILES).firstOrNull { profile(it) == null }

    /**
     * Creates the profile in [slot] or changes it, on the website, then reads the profiles
     * again. [actingSlot] is the profile open here: the website asks it (with its token when
     * it has a PIN) who is adding a profile or loosening a limit, as on its own pages; the
     * edited profile's own token goes with it when its PIN was entered here.
     */
    suspend fun saveProfile(slot: Int, edit: ProfileEdit, actingSlot: Int): ProfileChange {
        if (!isPaired || edit.name.isBlank()) return ProfileChange.FAILED
        val target = profile(slot)?.websiteId
        val acting = profile(actingSlot)?.websiteId
        return profileChange {
            val saved = client.putProfile(
                slot,
                edit.body(slot == DeviceProfile.PRIMARY_SLOT, target, now()),
                actingProfileId = acting,
                actingToken = acting?.let(::profileToken),
                targetToken = target?.let(::profileToken)
            )
            if (saved.applied) ProfileChange.SAVED else ProfileChange.PIN_NEEDED
        }
    }

    /**
     * Approves [title] for [slot]'s kids profile whatever its rating, or with [approved] false
     * leaves it to the profile's limits again, on the website. The list is changed as the website
     * has it now, so a title approved elsewhere stays. [actingSlot] is the profile open here: a
     * kids profile's isn't allowed to, and the website then keeps the list as it was.
     */
    suspend fun setTitleApproved(slot: Int, title: ApprovedTitle, approved: Boolean, actingSlot: Int): ProfileChange {
        if (!isPaired || title.ids.isEmpty()) return ProfileChange.FAILED
        val change = profileChange {
            refreshProfiles()
            val target = profile(slot)?.takeIf { it.isKidsProfile } ?: return@profileChange ProfileChange.FAILED
            val id = target.websiteId ?: return@profileChange ProfileChange.FAILED
            val acting = profile(actingSlot)?.websiteId
            val titles = (target.kidsRules ?: KidsRules.Default).withApproval(title, approved)
            val saved = client.putProfile(
                slot, ProfileEdit.approvalsBody(id, titles),
                actingProfileId = acting, actingToken = acting?.let(::profileToken), targetToken = profileToken(id)
            )
            if (saved.applied) ProfileChange.SAVED else ProfileChange.PIN_NEEDED
        }
        if (change != ProfileChange.SAVED) return change
        // Without a grown-up's say the website leaves the rules out and still answers that it saved.
        val holds = profile(slot)?.kidsRules?.isApproved(title.ids) == true
        return if (holds == approved) ProfileChange.SAVED else ProfileChange.NEEDS_GROWN_UP
    }

    /**
     * Copies profile [from]'s synced settings into [to]'s on the website, once
     * ([SyncedSettingsCopy]), and with [missingKeys] the API keys [to] has none of. A profile
     * with a PIN needs it entered here before.
     */
    suspend fun copySettings(from: Int, to: Int, missingKeys: Boolean): ProfileChange {
        if (!isPaired || from == to) return ProfileChange.FAILED
        return profileChange {
            val source = profileFor(from) ?: return@profileChange ProfileChange.FAILED
            val token = profileToken(source.id)
            val settings = client.tvSettings(source.id, token).settings
            if (!editSettings(to) { SyncedSettingsCopy.copied(settings, it) }) return@profileChange ProfileChange.FAILED
            if (missingKeys) {
                val target = profileFor(to) ?: return@profileChange ProfileChange.FAILED
                val theirs = client.providerKeys(source.id, token)
                val own = client.providerKeys(target.id, profileToken(target.id))
                if (!theirs.readable || !own.readable) return@profileChange ProfileChange.FAILED
                for ((name, value) in SyncedSettingsCopy.missingKeys(theirs.keys, own.keys)) {
                    if (!setProviderKey(to, name, value)) return@profileChange ProfileChange.FAILED
                }
            }
            ProfileChange.SAVED
        }
    }

    /**
     * What [slot]'s profile finished and stopped part way through, as the website has it, for its
     * viewing activity; [ProfileChange.PIN_NEEDED] or [ProfileChange.FAILED] when it can't be
     * read. Only read here: nothing of the profile's watch state on this device changes.
     */
    suspend fun viewingActivity(slot: Int): Pair<ProfileChange, FetchWebsiteProgressProjection?> {
        if (!isPaired) return ProfileChange.FAILED to null
        return try {
            val profile = profileFor(slot) ?: return ProfileChange.FAILED to null
            val token = profileToken(profile.id)
            val snapshot = FetchWebsiteTrackingSnapshot(
                slot = slot,
                websiteProfileId = profile.id,
                watchState = client.watchState(profile.id, token),
                playback = client.playback(profile.id, token)
            )
            ProfileChange.SAVED to FetchWebsiteProgressProjection(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchWebsiteException) {
            val pin = e.code == "profile_verification_required" || e.code == "profile_pin_required"
            (if (pin) ProfileChange.PIN_NEEDED else ProfileChange.FAILED) to null
        } catch (_: Exception) {
            ProfileChange.FAILED to null
        }
    }

    /**
     * Deletes [slot]'s profile on the website, with all it holds there, and its files here.
     * One with a PIN needs it entered here before, or as [currentPin].
     */
    suspend fun deleteProfile(slot: Int, currentPin: String? = null): ProfileChange {
        val id = profile(slot)?.websiteId ?: return ProfileChange.FAILED
        if (!isPaired) return ProfileChange.FAILED
        return profileChange {
            client.deleteProfile(id, profileToken(id), currentPin)
            ProfileChange.SAVED
        }
    }

    /**
     * Sets [slot]'s PIN to [pin], or with null removes it. Changing or removing one needs
     * [currentPin]; a first PIN is set only from the profile itself (the website's rule). The
     * new PIN is checked again at once, so the profile stays open here.
     */
    suspend fun setProfilePin(slot: Int, pin: String?, currentPin: String?): ProfileChange {
        val id = profile(slot)?.websiteId ?: return ProfileChange.FAILED
        if (!isPaired) return ProfileChange.FAILED
        val change = profileChange {
            client.setPin(id, pin, currentPin, profileToken(id))
            ProfileChange.SAVED
        }
        if (change == ProfileChange.SAVED) {
            if (pin == null) {
                forgetToken(id)
            } else if (profile(slot)?.websiteId == id) {
                // The old token was minted with the old PIN; the website gives a new one.
                unlock(slot, pin)
            }
        }
        return change
    }

    private suspend fun profileChange(send: suspend () -> ProfileChange): ProfileChange {
        val change = try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FetchWebsiteException) {
            when {
                e.status == 429 -> ProfileChange.LOCKED_OUT
                e.code == "slot_changed" -> ProfileChange.SLOT_CHANGED
                e.code == "parental_authority_required" -> ProfileChange.NEEDS_GROWN_UP
                e.code == "last_grown_up_profile" -> ProfileChange.LAST_GROWN_UP
                e.code == "profile_not_active" -> ProfileChange.NOT_THIS_PROFILE
                e.code == "profile_verification_required" || e.code == "profile_pin_required" -> ProfileChange.PIN_NEEDED
                e.status == 401 -> ProfileChange.WRONG_PIN
                e.status == 400 && e.message?.contains("last profile") == true -> ProfileChange.LAST_PROFILE
                else -> ProfileChange.FAILED
            }
        } catch (_: Exception) {
            ProfileChange.FAILED
        }
        try {
            refreshProfiles()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Read again on the next sync.
        }
        return change
    }

    /** [slot]'s API key [name] ([com.fetch.tv.data.website.FetchProviderKeys]) as last read; null while unpaired. */
    fun providerKey(slot: Int, name: String): String? =
        knownProfileId(slot)?.let { providerKeys(it)[name] }

    private fun providerKeys(profileId: String): Map<String, String> =
        readSecret(PROVIDER_KEYS_PREFIX + profileId, PROVIDER_KEYS).orEmpty()

    /** Tells the website which build this is and how the last sync went, for its overview. */
    suspend fun report(appVersion: String, slot: Int, error: Throwable?) {
        if (!isPaired) return
        try {
            client.reportSync(appVersion, "tvos", error == null, error?.message, knownProfileId(slot))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only an overview; never worth failing a sync for.
        }
    }

    // --- Storage ---

    /** Deletes [slot]'s files; throws, before anything is recorded, when one of them stays. */
    private fun clearProfileFiles(slot: Int) {
        listOf(ADDONS, HOME_LAYOUT, SETTINGS, PROGRESS, FILTER_ROWS, LIVE_TV).map { DeviceProfile.folderOf(slot) + it }.forEach { path ->
            files.write(path, null)
            check(files.read(path) == null) { "Couldn't remove $path for the profile the website replaced" }
        }
    }

    private fun saveProfiles(file: DeviceProfilesFile) {
        profilesFile = file
        save(PROFILES, file, DeviceProfilesFile.serializer())
    }

    private fun <T> load(path: String, serializer: KSerializer<T>): T? =
        files.read(path)?.let { text -> runCatching { json.decodeFromString(serializer, text) }.getOrNull() }

    private fun <T> save(path: String, value: T, serializer: KSerializer<T>) = files.write(path, json.encodeToString(serializer, value))

    private fun <T> readSecret(key: String, serializer: KSerializer<T>): T? =
        secrets.read(key)?.let { text -> runCatching { json.decodeFromString(serializer, text) }.getOrNull() }

    private fun <T> writeSecret(key: String, value: T, serializer: KSerializer<T>) = secrets.write(key, json.encodeToString(serializer, value))

    companion object {
        const val PROFILES = "profiles.json"
        const val ADDONS = "addons.json"
        const val HOME_LAYOUT = "home-layout.json"
        const val SETTINGS = "synced-settings.json"

        /** A settings write and, after a 412, the one more [editSettings] makes. */
        private const val SETTINGS_WRITE_ATTEMPTS = 2

        /** Each profile's watch progress, the desktop's progress.json. */
        const val PROGRESS = "progress.json"

        /**
         * Choices kept only on this device, in the profile's folder: its filter rows and its Live TV
         * choices. Cleared with the rest when another website profile takes the slot.
         */
        const val FILTER_ROWS = "filter-rows.json"
        const val LIVE_TV = "live-tv.json"

        private const val SESSION_KEY = "website.session"
        private const val TOKEN_PREFIX = "website.profile-token."
        private const val ADDONS_TOKEN_PREFIX = "website.addons-token."
        private const val PROVIDER_KEYS_PREFIX = "website.provider-keys."
        private val PROVIDER_KEYS = MapSerializer(String.serializer(), String.serializer())

        /** The website's profile tokens last 12 h; this device trusts one for 11, as the TV does. */
        const val TOKEN_TRUST_MS = 11 * 60 * 60 * 1000L

        /** How long a website that confirmed a hub code has to hand over the sign-in. */
        private const val HANDOFF_MS = 30_000L

        /** How long the website keeps a confirmed code for this device, so how long to ask. */
        private const val ACCEPT_MS = 5 * 60_000L

        /** Statuses worth trying again rather than taking as the website's final answer. */
        private val RETRYABLE = setOf(401, 408, 425, 429)

        /** What two addon addresses are compared by: without the manifest path or a trailing slash, lowercased. */
        fun addonKey(url: String): String {
            val trimmed = url.trim().trimEnd('/')
            val queryStart = trimmed.indexOf('?')
            val path = if (queryStart >= 0) trimmed.substring(0, queryStart) else trimmed
            val query = if (queryStart >= 0) trimmed.substring(queryStart) else ""
            val clean = if (path.endsWith("/manifest.json", ignoreCase = true)) path.dropLast("/manifest.json".length).trimEnd('/') else path
            return (clean + query).lowercase()
        }
    }
}
