package com.fetch.tv.data.website

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** A TV signed in to a Fetch website: where the API is and the token this TV was issued. */
data class FetchWebsiteSession(
    val serverUrl: String,
    val deviceToken: String,
    val deviceName: String,
    /** The address the website opens at in a browser, when pairing found it; see [websiteUrl]. */
    val webUrl: String? = null
) {
    /**
     * Where to send someone to edit this TV's settings on the website: the address pairing found,
     * or else the website beside the API in the standard layouts. Null when neither is known.
     */
    val websiteUrl: String?
        get() = webUrl?.takeIf { it.isNotBlank() } ?: FetchServerAddress.conventionalWebUrl(serverUrl)
}

/**
 * The website sign-in, kept on this device only. The token is this TV's own (issued by
 * pairing, revocable from the website), never the website's shared API token.
 *
 * [signedOutByWebsite] is set when the website answers the token with a bearer 401, which is
 * how a revoked device finds out; the Account screen says so until the TV pairs again.
 */
@Singleton
class FetchWebsiteStore internal constructor(
    private val prefs: android.content.SharedPreferences
) {
    @Inject
    constructor(@ApplicationContext context: Context) :
        this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    private val _session = MutableStateFlow(readSession())
    val session: StateFlow<FetchWebsiteSession?> = _session.asStateFlow()

    private val _signedOutByWebsite = MutableStateFlow(prefs.getBoolean(KEY_SIGNED_OUT, false))
    val signedOutByWebsite: StateFlow<Boolean> = _signedOutByWebsite.asStateFlow()

    val isPaired: Boolean get() = _session.value != null

    /**
     * Set when this TV and its Fetch server can't sync until one of them is updated (#639); the
     * Account screen says which. Not kept on disk: the next sync finds out again.
     */
    private val _versionMismatch = MutableStateFlow<WebsiteVersionMismatch?>(null)
    val versionMismatch: StateFlow<WebsiteVersionMismatch?> = _versionMismatch.asStateFlow()

    fun setVersionMismatch(mismatch: WebsiteVersionMismatch?) {
        _versionMismatch.value = mismatch
    }

    /**
     * Set when a profile's first sync with the website replaced settings this TV held with the
     * website's (#1032): which profile, and how many settings. The Account screen says so until
     * it has been seen. Kept on disk, as that sync usually runs while nobody looks.
     */
    private val _firstSyncNotice = MutableStateFlow(readFirstSyncNotice())
    val firstSyncNotice: StateFlow<FirstSyncNotice?> = _firstSyncNotice.asStateFlow()

    @Synchronized
    fun setFirstSyncNotice(notice: FirstSyncNotice) {
        prefs.edit {
            putString(KEY_FIRST_SYNC_PROFILE, notice.profileName).putInt(KEY_FIRST_SYNC_COUNT, notice.settingsReplaced)
        }
        _firstSyncNotice.value = notice
    }

    /**
     * Clears [shown], the notice the screen showed; a newer one that replaced it stays. Synchronized
     * with [setFirstSyncNotice], so a notice the sync writes between the check and the clear isn't lost.
     */
    @Synchronized
    fun dismissFirstSyncNotice(shown: FirstSyncNotice) {
        if (_firstSyncNotice.value != shown) return
        prefs.edit { remove(KEY_FIRST_SYNC_PROFILE).remove(KEY_FIRST_SYNC_COUNT) }
        _firstSyncNotice.value = null
    }

    private fun readFirstSyncNotice(): FirstSyncNotice? {
        val count = prefs.getInt(KEY_FIRST_SYNC_COUNT, 0).takeIf { it > 0 } ?: return null
        return FirstSyncNotice(prefs.getString(KEY_FIRST_SYNC_PROFILE, null).orEmpty(), count)
    }

    /** The last server address used, so pairing again doesn't mean typing it again. */
    val lastServerUrl: String? get() = prefs.getString(KEY_SERVER_URL, null)

    fun save(session: FetchWebsiteSession) {
        clearSettingsBases()
        prefs.edit {
            putString(KEY_SERVER_URL, session.serverUrl)
            putString(KEY_TOKEN, session.deviceToken)
            putString(KEY_DEVICE_NAME, session.deviceName)
            if (session.webUrl.isNullOrBlank()) remove(KEY_WEB_URL) else putString(KEY_WEB_URL, session.webUrl)
            putBoolean(KEY_SIGNED_OUT, false)
            putBoolean(KEY_INITIAL_PROFILE_PUSH, true)
            remove(KEY_SLOT_PROFILE_IDS)
        }
        _signedOutByWebsite.value = false
        _versionMismatch.value = null
        _session.value = session
    }

    /**
     * True from pairing until the first sync has added this TV's profiles to the website, so
     * that pass runs once per pairing even if the app is closed before it does.
     */
    val needsInitialProfilePush: Boolean get() = prefs.getBoolean(KEY_INITIAL_PROFILE_PUSH, false)

    fun markInitialProfilePushDone() {
        prefs.edit { putBoolean(KEY_INITIAL_PROFILE_PUSH, false) }
    }

    /**
     * Grows with each profile change made on this TV (added, renamed, a parental limit) and is
     * cleared once a push has carried it; 0 when the website has everything (#617). Kept on disk,
     * so a change made offline or just before the app closed isn't pulled over on the next sync.
     */
    val profilesRevision: Long get() = prefs.getLong(KEY_PROFILES_REVISION, 0L)

    @Synchronized
    fun markProfilesChanged() {
        prefs.edit(commit = true) { putLong(KEY_PROFILES_REVISION, profilesRevision + 1L) }
    }

    /** A push that read the profiles at [revision] got through; a later change stays pending. */
    @Synchronized
    fun markProfilesSent(revision: Long) {
        if (revision != 0L && profilesRevision == revision) prefs.edit(commit = true) { remove(KEY_PROFILES_REVISION) }
    }

    /** Profiles deleted on this TV that the website still has, by slot (#617). */
    val pendingProfileDeletes: Set<Int>
        get() = prefs.getStringSet(KEY_PENDING_PROFILE_DELETES, emptySet()).orEmpty().mapNotNullTo(sortedSetOf()) { it.toIntOrNull() }

    @Synchronized
    fun addPendingProfileDelete(slot: Int) {
        val slots = pendingProfileDeletes + slot
        prefs.edit(commit = true) { putStringSet(KEY_PENDING_PROFILE_DELETES, slots.mapTo(HashSet()) { it.toString() }) }
    }

    @Synchronized
    fun removePendingProfileDelete(slot: Int) {
        val slots = pendingProfileDeletes - slot
        prefs.edit(commit = true) { putStringSet(KEY_PENDING_PROFILE_DELETES, slots.mapTo(HashSet()) { it.toString() }) }
    }

    /**
     * The website profile each slot held when this TV last saw the website's list, or null when
     * it hasn't seen one since pairing (or since an update that added this). A profile push names
     * the one it means, so it can't land on a profile the website put in the slot since (#1521).
     */
    val slotProfileIds: Map<Int, String>?
        get() = prefs.getStringSet(KEY_SLOT_PROFILE_IDS, null)?.mapNotNull { entry ->
            val slot = entry.substringBefore('=').toIntOrNull() ?: return@mapNotNull null
            entry.substringAfter('=', "").takeIf { it.isNotEmpty() }?.let { slot to it }
        }?.toMap()

    @Synchronized
    fun setSlotProfileIds(ids: Map<Int, String>) {
        prefs.edit(commit = true) { putStringSet(KEY_SLOT_PROFILE_IDS, ids.mapTo(HashSet()) { (slot, id) -> "$slot=$id" }) }
    }

    /** The website saved [slot] as [id]. Nothing is recorded before the first full list is. */
    @Synchronized
    fun rememberSlotProfile(slot: Int, id: String) {
        val ids = slotProfileIds ?: return
        setSlotProfileIds(ids + (slot to id))
    }

    /** The profile in [slot] was deleted on this TV: a profile made there next is a new one. */
    @Synchronized
    fun forgetSlotProfile(slot: Int) {
        val ids = slotProfileIds ?: return
        setSlotProfileIds(ids - slot)
    }

    /** Signing out on the TV: forget the token, keep the address for next time. */
    fun clear() {
        prefs.edit { remove(KEY_TOKEN).remove(KEY_DEVICE_NAME).remove(KEY_PROFILES_REVISION).remove(KEY_PENDING_PROFILE_DELETES).remove(KEY_SLOT_PROFILE_IDS) }
        clearSettingsBases()
        _versionMismatch.value = null
        _session.value = null
    }

    /** The website revoked this TV. Same as [clear], but remembered so the TV can say why. */
    fun markSignedOutByWebsite() {
        prefs.edit {
            remove(KEY_TOKEN).remove(KEY_DEVICE_NAME).remove(KEY_PROFILES_REVISION).remove(KEY_PENDING_PROFILE_DELETES)
                .remove(KEY_SLOT_PROFILE_IDS).putBoolean(KEY_SIGNED_OUT, true)
        }
        clearSettingsBases()
        _signedOutByWebsite.value = true
        _session.value = null
    }

    fun dismissSignedOutNotice() {
        prefs.edit { putBoolean(KEY_SIGNED_OUT, false) }
        _signedOutByWebsite.value = false
    }

    /**
     * The settings blob this TV and the website last agreed on for a website profile: the base
     * of the three-way merge in [FetchWebsiteTvMappings.mergeSettings]. Kept across restarts, so
     * a change made on the website while the TV was off is told apart from one made here.
     */
    fun settingsBase(websiteProfileId: String): String? = prefs.getString(KEY_SETTINGS_BASE_PREFIX + websiteProfileId, null)

    fun saveSettingsBase(websiteProfileId: String, blob: String) {
        prefs.edit { putString(KEY_SETTINGS_BASE_PREFIX + websiteProfileId, blob) }
    }

    /**
     * The collections this TV and the website last agreed on for a website profile, as
     * `{"version": n, "collections": [...]}`: the version a push names, and the base of the merge
     * in [FetchWebsiteCollectionsMerge] when the website has moved on from it (#669).
     */
    fun collectionsBase(websiteProfileId: String): String? =
        prefs.getString(KEY_COLLECTIONS_BASE_PREFIX + websiteProfileId, null)

    fun saveCollectionsBase(websiteProfileId: String, blob: String) {
        prefs.edit { putString(KEY_COLLECTIONS_BASE_PREFIX + websiteProfileId, blob) }
    }

    /**
     * The fingerprint of each API key as the last sync with the website left it for
     * [websiteProfileId] (a JSON object by key name; never a key itself), for
     * [com.fetch.tv.data.website.FetchProviderKeys.merge]. Null before the first.
     */
    fun providerKeysBase(websiteProfileId: String): String? =
        prefs.getString(KEY_PROVIDER_KEYS_BASE_PREFIX + websiteProfileId, null)

    fun saveProviderKeysBase(websiteProfileId: String, blob: String) {
        prefs.edit { putString(KEY_PROVIDER_KEYS_BASE_PREFIX + websiteProfileId, blob) }
    }

    /**
     * A new pairing, or the website a TV left, starts without a merge base again: the first sync
     * then keeps the website's settings where it has them (#1032) and adds the TV's own.
     */
    /**
     * The addon list ([kind] "addons") or Home rows ([kind] "home") this TV and the website last
     * agreed on for a website profile, with its version: what a push names in `If-Match`, and the
     * base of the merge when the website has moved on since (#1522).
     */
    fun listBase(kind: String, websiteProfileId: String): String? = prefs.getString("$KEY_LIST_BASE_PREFIX${kind}_$websiteProfileId", null)

    fun saveListBase(kind: String, websiteProfileId: String, blob: String) {
        prefs.edit { putString("$KEY_LIST_BASE_PREFIX${kind}_$websiteProfileId", blob) }
    }

    /**
     * The website's profiles as this TV last took them, as JSON: what a profile push compares
     * this TV's profiles with, so it sends only what was changed here (#1522).
     */
    val profilesBase: String? get() = prefs.getString(KEY_PROFILES_BASE, null)

    fun saveProfilesBase(blob: String) {
        prefs.edit(commit = true) { putString(KEY_PROFILES_BASE, blob) }
    }

    private fun clearSettingsBases() {
        val keys = prefs.all.keys.filter {
            it.startsWith(KEY_LIST_BASE_PREFIX) || it == KEY_PROFILES_BASE ||
                it.startsWith(KEY_SETTINGS_BASE_PREFIX) || it.startsWith(KEY_COLLECTIONS_BASE_PREFIX) ||
                it.startsWith(KEY_PROVIDER_KEYS_BASE_PREFIX)
        }
        prefs.edit { keys.forEach { remove(it) } }
    }

    private fun readSession(): FetchWebsiteSession? {
        val url = prefs.getString(KEY_SERVER_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        val token = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return null
        return FetchWebsiteSession(
            url,
            token,
            prefs.getString(KEY_DEVICE_NAME, null).orEmpty(),
            prefs.getString(KEY_WEB_URL, null)?.takeIf { it.isNotBlank() }
        )
    }

    private companion object {
        const val PREFS_NAME = "fetch_website"
        const val KEY_SERVER_URL = "server_url"
        const val KEY_TOKEN = "device_token"
        const val KEY_DEVICE_NAME = "device_name"
        const val KEY_WEB_URL = "web_url"
        const val KEY_SIGNED_OUT = "signed_out_by_website"
        const val KEY_INITIAL_PROFILE_PUSH = "initial_profile_push"
        const val KEY_SETTINGS_BASE_PREFIX = "settings_base_"
        const val KEY_COLLECTIONS_BASE_PREFIX = "collections_base_"
        const val KEY_PROVIDER_KEYS_BASE_PREFIX = "provider_keys_base_"
        const val KEY_PROFILES_REVISION = "profiles_revision"
        const val KEY_PENDING_PROFILE_DELETES = "pending_profile_deletes"
        const val KEY_SLOT_PROFILE_IDS = "slot_profile_ids"
        const val KEY_LIST_BASE_PREFIX = "list_base_"
        const val KEY_PROFILES_BASE = "profiles_base"
        const val KEY_FIRST_SYNC_PROFILE = "first_sync_notice_profile"
        const val KEY_FIRST_SYNC_COUNT = "first_sync_notice_count"
    }
}

/** A profile's first sync kept the website's value for [settingsReplaced] settings this TV had set differently. */
data class FirstSyncNotice(val profileName: String, val settingsReplaced: Int)
