package com.fetch.tv.core.sync

import android.os.SystemClock
import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.sync.backend.SyncBackends
import com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
import com.fetch.tv.data.local.AnimeSkipSettingsDataStore
import com.fetch.tv.data.local.EpisodeQueueStore
import com.fetch.tv.data.local.ExperienceModeDataStore
import com.fetch.tv.data.local.HiddenTitlesStore
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.MDBListSettingsDataStore
import com.fetch.tv.data.local.MIGRATION_LEGACY_PLAYER_KEYS_FOLDED_DONE
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.ProfileDataStoreFactory
import com.fetch.tv.data.local.StreamBadgeSettingsDataStore
import com.fetch.tv.data.local.ThemeDataStore
import com.fetch.tv.data.local.TmdbSettingsDataStore
import com.fetch.tv.data.local.TrackPreferenceDataStore
import com.fetch.tv.data.local.TrailerSettingsDataStore
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.trimHiddenTitles
import com.fetch.tv.domain.model.DiscoverLocation
import com.fetch.tv.domain.repository.MetaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.core.util.runSuspendCatching

private const val TAG = "ProfileSettingsSyncService"
private const val SETTINGS_PUSH_DEBOUNCE_MS = 1500L
private const val PLAYER_SETTINGS_FEATURE = PlayerSettingsDataStore.FEATURE

private val catalogKeysExcludedFromProfileSettingsBlob = setOf(
    "home_catalog_order_keys",
    "disabled_home_catalog_keys",
    "custom_catalog_titles"
)

/** The Home layout keys, in the order a backup writes them (#671). */
private val homeLayoutKeys = catalogKeysExcludedFromProfileSettingsBlob.toList()
private const val LAYOUT_SETTINGS_FEATURE = LayoutPreferenceDataStore.FEATURE

private val localOnlyLayoutProfileSettingsKeys = setOf(
    "last_non_off_discover_location"
)

private val localOnlyPlayerProfileSettingsKeys = setOf(
    "player_preference",
    "internal_player_engine",
    "auto_switch_internal_player_on_error",
    "use_libass",
    "libass_render_type",
    "decoder_priority",
    "downmix_enabled",
    "audio_output_channels",
    "maintain_original_audio_on_downmix",
    "downmix_normalization_enabled",
    "tunneling_enabled",
    "force_optical_passthrough",
    "audio_amplification_db",
    "center_mix_level_db",
    "night_mode_enabled",
    "persist_audio_amplification",
    "remember_audio_delay_per_device",
    "experimental_dv5_to_dv81_enabled",
    "experimental_dv7_to_dv81_preserve_mapping_enabled",
    "dv7_handling_mode",
    "map_dv7_to_hevc",
    "dv7_libdovi_mode_override",
    "strip_hdr10plus_sei",
    "mpv_hardware_decode_mode",
    "frame_rate_matching",
    "frame_rate_matching_mode",
    "resolution_matching_enabled",
    "external_player_forward_subtitles",
    "external_player_send_skip_segments",
    "vod_cache_enabled",
    "vod_cache_size_mode",
    "vod_cache_size_mb",
    "use_parallel_connections",
    "buffer_engine_enabled",
    "parallel_network_enabled",
    "allow_large_target_buffer",
    "buffer_budget_managed",
    "parallel_connection_count",
    "parallel_chunk_size_mb",
    "parallel_chunk_size_kb",
    "enable_http2", // removed (#780)
    "last_playback_diagnostics_json",
    "enable_buffer_logs", // removed (#780)
    "resize_mode", // removed (#780)
    "min_buffer_ms",
    "max_buffer_ms",
    "buffer_for_playback_ms",
    "buffer_for_playback_after_rebuffer_ms",
    "target_buffer_size_mb",
    "back_buffer_duration_ms",
    "retain_back_buffer_from_keyframe", // removed (#780)
    "migration_load_control_defaults_aligned_done",
    "migration_load_control_defaults_retuned_done",
    "migration_load_control_min_buffer_retuned_done",
    "migration_vod_cache_split_done",
    "migration_back_buffer_duration_bumped_done",
    "migration_max_buffer_bumped_done",
    "migration_target_buffer_size_bumped_done",
    "migration_after_rebuffer_lowered_done",
    "migration_back_buffer_duration_reduced_done",
    "migration_target_buffer_size_reduced_done",
    "migration_allow_large_target_buffer_off_done",
    "migration_buffer_budget_managed_exo_done",
    "migration_vod_cache_back_buffer_zeroed_done",
    MIGRATION_LEGACY_PLAYER_KEYS_FOLDED_DONE,
    "fetch_performance_mode_enabled",
    // Removed (#780): nothing read them. Kept out of the blob so an older device's backup can't
    // write them back after the migration deleted them.
    "subtitle_organization_mode",
    "subtitle_outline_width",
    "next_episode_threshold_percent",
    "next_episode_threshold_minutes_before_end"
)

// 4K trailers depend on the device's RAM, so a choice made on one device must not reach another.
private val localOnlyTrailerProfileSettingsKeys = setOf(
    "trailer_allow_4k"
)

private val credentialProfileSettingsKeys = mapOf(
    MDBListSettingsDataStore.FEATURE to setOf("mdblist_api_key"),
    AnimeSkipSettingsDataStore.FEATURE to setOf("animeskip_client_id")
)

/**
 * The DataStore features a profile's settings blob carries, by the name each store opens its
 * file under. The names are also the blob's keys on the website and in backups, so they are
 * read from the stores rather than spelled out again here: a store renamed without this list
 * following would quietly stop syncing (#580).
 */
internal val profileSettingsSyncedFeatures: List<String> = listOf(
    ThemeDataStore.FEATURE,
    LAYOUT_SETTINGS_FEATURE,
    ExperienceModeDataStore.FEATURE,
    PLAYER_SETTINGS_FEATURE,
    StreamBadgeSettingsDataStore.FEATURE,
    TrailerSettingsDataStore.FEATURE,
    TmdbSettingsDataStore.FEATURE,
    MDBListSettingsDataStore.FEATURE,
    TraktSettingsDataStore.FEATURE,
    AnimeSkipSettingsDataStore.FEATURE,
    TrackPreferenceDataStore.FEATURE,
    EpisodeQueueStore.FEATURE,
    // "Not interested" titles and "Hide watched" (#650): with the website and in backups.
    HiddenTitlesStore.FEATURE,
    // Live TV on or off, guide addresses, favourite channels and teams (#1691).
    LiveTvSettingsDataStore.FEATURE
)

/**
 * The keys of each synced feature that stay on this device: values that only fit its hardware,
 * the Home layout a backup carries on its own, and credentials. An export leaves them out and
 * an import keeps the device's own.
 */
internal val profileSettingsKeysKeptOnDevice: Map<String, Set<String>> = mapOf(
    LAYOUT_SETTINGS_FEATURE to catalogKeysExcludedFromProfileSettingsBlob + localOnlyLayoutProfileSettingsKeys,
    PLAYER_SETTINGS_FEATURE to localOnlyPlayerProfileSettingsKeys,
    TrailerSettingsDataStore.FEATURE to localOnlyTrailerProfileSettingsKeys,
    // Which source this device's caches were last switched to: what is signed in here, not the
    // profile's choice, so another device never reads it.
    TraktSettingsDataStore.FEATURE to setOf(
        TraktSettingsDataStore.APPLIED_WATCH_PROGRESS_SOURCE_KEY,
        TraktSettingsDataStore.APPLIED_LIBRARY_SOURCE_MODE_KEY
    ),
    LiveTvSettingsDataStore.FEATURE to LiveTvSettingsDataStore.KEYS_KEPT_ON_DEVICE
) + credentialProfileSettingsKeys

/** The old Discover switch, which an import turns into a location instead of keeping. */
private const val LEGACY_SEARCH_DISCOVER_KEY = "search_discover_enabled"

internal fun shouldExcludePreferenceFromProfileSettingsSync(feature: String, keyName: String): Boolean =
    keyName in profileSettingsKeysKeptOnDevice[feature].orEmpty() ||
        (feature == LAYOUT_SETTINGS_FEATURE && keyName == LEGACY_SEARCH_DISCOVER_KEY)

@Singleton
class ProfileSettingsSyncService @Inject constructor(
    private val profileManager: ProfileManager,
    private val profileDataStoreFactory: ProfileDataStoreFactory,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val metaRepository: MetaRepository,
    private val cwEnrichmentCache: ContinueWatchingEnrichmentCache,
    private val backends: SyncBackends
) {
    /** Somewhere to sync to: the sync backend in use ([SyncBackends]). */
    private val canSync: Boolean get() = backends.canSync

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    @Volatile
    private var applyingRemoteBlob: Boolean = false

    @Volatile
    private var skipNextPushSignature: String? = null

    private val syncedFeatures = profileSettingsSyncedFeatures

    init {
        observeLocalSettingsChangesAndSync()
    }

    suspend fun pushCurrentProfileToRemote(): Result<Unit> =
        pushProfileSettingsToRemote(profileManager.activeProfileId.value)

    private suspend fun pushProfileSettingsToRemote(profileId: Int): Result<Unit> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                pushProfileToRemote(profileId)
                Log.d(TAG, "Pushed profile settings blob for profile $profileId")
                Result.success(Unit)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to push profile settings blob", e)
                Result.failure(e)
            }
        }
    }

    suspend fun pullCurrentProfileFromRemote(): Result<Boolean> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                val profileId = profileManager.activeProfileId.value
                val blob = pullProfileFromRemote(profileId)
                if (blob == null) {
                    Log.d(TAG, "No remote profile settings blob for profile $profileId; keeping local settings")
                    return@withLock Result.success(false)
                }

                val featuresJson = blob["features"]?.jsonObject
                    ?: return@withLock Result.success(false)
                val remoteSignature = buildSettingsSignature(featuresJson)
                val localSignature = buildSettingsSignature(profileId)
                if (remoteSignature == localSignature) {
                    Log.d(TAG, "Remote profile settings already match local for profile $profileId")
                    backends.active?.commitSettings(profileId)
                    return@withLock Result.success(false)
                }

                applySettingsBlob(profileId, featuresJson, remoteSignature)
                // Only now that the TV holds it does the merged blob become the agreed copy (#621).
                backends.active?.commitSettings(profileId)
                Log.d(TAG, "Applied remote profile settings blob for profile $profileId")
                Result.success(true)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to pull profile settings blob", e)
                Result.failure(e)
            }
        }
    }

    suspend fun copyProfileSetup(
        sourceProfileId: Int,
        targetProfileId: Int,
        copyProviderCredentials: Boolean = false
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                try {
                    require(sourceProfileId != targetProfileId)
                    require(profileManager.profiles.value.any { it.id == sourceProfileId })
                    require(profileManager.profiles.value.any { it.id == targetProfileId })

                    val targetFeatures = exportSettingsBlob(sourceProfileId)["features"]?.jsonObject
                        ?: error("Source TV settings are unavailable")

                    applySettingsBlob(
                        profileId = targetProfileId,
                        featuresJson = targetFeatures,
                        signature = buildSettingsSignature(targetFeatures)
                    )
                    if (copyProviderCredentials) copyProviderCredentialsLocally(sourceProfileId, targetProfileId)
                    Log.d(TAG, "Copied profile setup from $sourceProfileId to $targetProfileId")
                    Result.success(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to copy profile setup from $sourceProfileId to $targetProfileId", e)
                    Result.failure(e)
                }
            }
        }

    /**
     * [profileId]'s synced settings as the device has them, without credentials or values that
     * only fit this device. Used to move a profile to another TV.
     */
    suspend fun exportLocalSettings(profileId: Int): JsonObject = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            exportSettingsBlob(profileId)["features"]?.jsonObject ?: JsonObject(emptyMap())
        }
    }

    /**
     * [profileId]'s Home row order, hidden rows and row titles: the layout keys a sync leaves out
     * as device-specific, which a whole-TV backup still carries (#671). Each value is the stored
     * JSON string, as is. Null when the profile has never changed its Home rows.
     */
    suspend fun exportHomeLayout(profileId: Int): JsonObject? = withContext(Dispatchers.IO) {
        val prefs = profileDataStoreFactory.get(profileId, LAYOUT_SETTINGS_FEATURE).data.first()
        val values = homeLayoutKeys.mapNotNull { keyName ->
            (prefs[stringPreferencesKey(keyName)])?.takeIf { it.isNotBlank() }?.let { keyName to JsonPrimitive(it) }
        }
        if (values.isEmpty()) null else JsonObject(values.toMap())
    }

    /** Writes [layout], as [exportHomeLayout] gave it, to [profileId]; keys it doesn't have are left alone. */
    suspend fun importHomeLayout(profileId: Int, layout: JsonObject) = withContext(Dispatchers.IO) {
        val values = homeLayoutKeys.mapNotNull { keyName ->
            (layout[keyName] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let { keyName to it }
        }
        if (values.isEmpty()) return@withContext
        profileDataStoreFactory.get(profileId, LAYOUT_SETTINGS_FEATURE).edit { prefs ->
            values.forEach { (keyName, value) -> prefs[stringPreferencesKey(keyName)] = value }
        }
    }

    /**
     * Replaces [profileId]'s synced settings with [features], as [exportLocalSettings] gave them on
     * another TV, keeping this device's own values. When signed in they are pushed too, so an older
     * copy on the sync server doesn't replace them on the next pull.
     */
    suspend fun importLocalSettings(profileId: Int, features: JsonObject) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            importSettingsBlob(profileId, features)
            if (canSync) {
                try {
                    pushProfileToRemote(profileId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Imported settings for profile $profileId weren't pushed", e)
                }
            }
        }
    }

    /**
     * The website merges rather than replaces (see FetchWebsiteSyncService.reconcileSettings) and
     * hands back what both sides hold afterwards, which can carry changes made elsewhere since the
     * last sync; those are applied here, the same way a pull applies them.
     */
    private suspend fun pushProfileToRemote(profileId: Int, settingsJson: JsonObject? = null) {
        val backend = backends.active ?: return
        val local = settingsJson ?: exportSettingsBlob(profileId)
        val merged = backend.pushSettings(profileId, local).getOrThrow() ?: return
        val mergedFeatures = merged["features"]?.jsonObject ?: return
        val localFeatures = local["features"]?.jsonObject ?: JsonObject(emptyMap())
        val signature = buildSettingsSignature(mergedFeatures)
        if (signature != buildSettingsSignature(localFeatures)) {
            applySettingsBlob(profileId, mergedFeatures, signature)
        }
        // Only now that the TV holds it does the merged blob become the agreed copy (#621).
        backend.commitSettings(profileId)
    }

    private suspend fun pullProfileFromRemote(profileId: Int): JsonObject? {
        val backend = backends.active ?: return null
        return backend.pullSettings(profileId) { exportSettingsBlob(profileId) }.getOrThrow()
    }

    private suspend fun applySettingsBlob(
        profileId: Int,
        featuresJson: JsonObject,
        signature: String
    ) {
        val isActiveProfile = profileManager.activeProfileId.value == profileId
        importSettingsBlob(profileId, featuresJson)
        if (isActiveProfile) {
            skipNextPushSignature = signature
        }
    }

    private suspend fun copyProviderCredentialsLocally(sourceProfileId: Int, targetProfileId: Int) {
        credentialProfileSettingsKeys.forEach { (feature, keyNames) ->
            val sourcePreferences = profileDataStoreFactory.get(sourceProfileId, feature).data.first()
            profileDataStoreFactory.get(targetProfileId, feature).edit { targetPreferences ->
                keyNames.forEach { keyName ->
                    val key = stringPreferencesKey(keyName)
                    val sourceValue = sourcePreferences[key]?.trim().orEmpty()
                    val targetValue = targetPreferences[key]?.trim().orEmpty()
                    if (sourceValue.isNotEmpty() && targetValue.isEmpty()) {
                        targetPreferences[key] = sourceValue
                    }
                }
            }
        }
    }

    private suspend fun exportSettingsBlob(profileId: Int): JsonObject {
        val features = buildJsonObject {
            syncedFeatures.forEach { feature ->
                val prefs = profileDataStoreFactory.get(profileId, feature).data.first()
                // A store reset to empty after corruption (read just above, which is when DataStore
                // notices) is left out: a missing feature keeps the other side's copy in the merge,
                // where an empty one would read as "every key removed" and wipe it everywhere (#615).
                if (profileDataStoreFactory.wasResetAfterCorruption(profileId, feature)) return@forEach
                val serialized = buildJsonObject {
                    prefs.asMap().forEach { (key, rawValue) ->
                        if (shouldExcludePreferenceFromProfileSettingsSync(feature, key.name)) return@forEach
                        val encoded = encodePreferenceValue(rawValue) ?: return@forEach
                        put(key.name, encoded)
                    }
                }
                put(feature, serialized)
            }
        }

        return buildJsonObject {
            put("version", 1)
            put("features", features)
        }
    }

    private suspend fun importSettingsBlob(profileId: Int, featuresJson: JsonObject) {
        applyingRemoteBlob = true
        try {
            syncedFeatures.forEach { feature ->
                val featureJson = featuresJson[feature]?.jsonObject ?: return@forEach
                profileDataStoreFactory.get(profileId, feature).edit { mutablePrefs ->
                    val preservedEntries = captureLocalOnlyPreferenceEntries(feature, mutablePrefs)
                    val priorDiscoverLocation = if (feature == LAYOUT_SETTINGS_FEATURE) {
                        mutablePrefs[stringPreferencesKey("discover_location")]
                    } else null
                    val priorLastNonOff = if (feature == LAYOUT_SETTINGS_FEATURE) {
                        mutablePrefs[stringPreferencesKey("last_non_off_discover_location")]?.let {
                            runSuspendCatching { DiscoverLocation.valueOf(it) }.getOrNull()
                        }?.takeIf { it != DiscoverLocation.OFF }
                    } else null

                    mutablePrefs.clear()
                    val hasWellFormedNewDiscoverKey = feature == LAYOUT_SETTINGS_FEATURE &&
                        extractDiscoverLocationString(featureJson) != null
                    featureJson.forEach { (keyName, encodedValue) ->
                        if (shouldExcludePreferenceFromProfileSettingsSync(feature, keyName)) {
                            if (feature != LAYOUT_SETTINGS_FEATURE || keyName != LEGACY_SEARCH_DISCOVER_KEY) return@forEach
                            if (!hasWellFormedNewDiscoverKey) {
                                val legacy = (encodedValue as? JsonObject)
                                    ?.get("value")?.jsonPrimitive?.contentOrNull
                                    ?.toBooleanStrictOrNull()
                                if (legacy != null) {
                                    val translated = DiscoverLocation.fromLegacySearchDiscoverEnabled(legacy)
                                    val priorLocation = priorDiscoverLocation?.let {
                                        runSuspendCatching { DiscoverLocation.valueOf(it) }.getOrNull()
                                    }
                                    val priorIsValidNonOff = priorLocation != null && priorLocation != DiscoverLocation.OFF
                                    when {
                                        translated == DiscoverLocation.OFF ->
                                            mutablePrefs[stringPreferencesKey("discover_location")] = translated.name
                                        priorIsValidNonOff -> {}
                                        priorLastNonOff != null ->
                                            mutablePrefs[stringPreferencesKey("discover_location")] = priorLastNonOff.name
                                        else ->
                                            mutablePrefs[stringPreferencesKey("discover_location")] = translated.name
                                    }
                                }
                            }
                            return@forEach
                        }
                        if (feature == LAYOUT_SETTINGS_FEATURE && keyName == "discover_location" && !hasWellFormedNewDiscoverKey) return@forEach
                        applyEncodedPreference(mutablePrefs, keyName, encodedValue)
                    }

                    restorePreferenceEntries(mutablePrefs, preservedEntries)
                    // The merge keeps every title either TV hid; keep the store's cap (#650).
                    if (feature == HiddenTitlesStore.FEATURE) mutablePrefs.trimHiddenTitles()
                    if (feature == LAYOUT_SETTINGS_FEATURE && priorDiscoverLocation != null) {
                        val discoverKey = stringPreferencesKey("discover_location")
                        if (mutablePrefs[discoverKey] == null) {
                            mutablePrefs[discoverKey] = priorDiscoverLocation
                        }
                    }
                    if (feature == LAYOUT_SETTINGS_FEATURE) {
                        val finalDiscover = mutablePrefs[stringPreferencesKey("discover_location")]?.let {
                            runSuspendCatching { DiscoverLocation.valueOf(it) }.getOrNull()
                        }
                        if (finalDiscover != null && finalDiscover != DiscoverLocation.OFF) {
                            mutablePrefs[stringPreferencesKey("last_non_off_discover_location")] =
                                finalDiscover.name
                        }
                    }
                }
                // The store holds the synced copy again, so it speaks for the user from now on.
                profileDataStoreFactory.clearCorruptionReset(profileId, feature)
            }
        } finally {
            applyingRemoteBlob = false
        }
    }

    private fun observeLocalSettingsChangesAndSync() {
        scope.launch {
            profileManager.activeProfileId
                .flatMapLatest { profileId ->
                    val featureFlows = syncedFeatures.map { feature ->
                        profileDataStoreFactory.get(profileId, feature).data
                            .map { prefs ->
                                "$feature={${buildFeatureSignature(prefs, feature)}}"
                            }
                    }
                    combine(featureFlows) { signatures ->
                        profileId to signatures.joinToString(separator = "||")
                    }
                        .distinctUntilChanged()
                        // The first value is the profile's stored state, not a local edit. On a
                        // profile switch it can be older than the cloud copy that is about to be
                        // pulled, so pushing it would overwrite newer settings.
                        .drop(1)
                }
                .debounce(SETTINGS_PUSH_DEBOUNCE_MS)
                .collect { (profileId, signature) ->
                    if (!canSync) return@collect
                    if (applyingRemoteBlob) return@collect
                    if (hasCorruptionReset(profileId)) {
                        // A synced store came back empty after corruption: get its data back from
                        // the website instead of pushing. Exports leave reset stores out (#615),
                        // so neither path can send the emptiness as a deletion.
                        Log.w(TAG, "Settings store reset after corruption for profile $profileId — pulling from remote instead of pushing")
                        if (profileId == profileManager.activeProfileId.value) {
                            recoverAfterCorruptionReset(profileId)
                        }
                        return@collect
                    }
                    if (signature == skipNextPushSignature) {
                        skipNextPushSignature = null
                        return@collect
                    }
                    // A change debounced across a profile switch still belongs to the profile it was made on.
                    pushProfileSettingsToRemote(profileId)
                }
        }
    }

    private fun hasCorruptionReset(profileId: Int): Boolean =
        syncedFeatures.any { profileDataStoreFactory.wasResetAfterCorruption(profileId, it) }

    /**
     * Pulls [profileId]'s settings after one of its synced stores was reset by corruption. The
     * pull refills every store the website has a copy of; once it has answered, a store it had
     * nothing for is empty for real, so the reset is forgotten and the store syncs normally.
     * On failure the reset is kept and the next local change tries again.
     */
    private suspend fun recoverAfterCorruptionReset(profileId: Int) {
        if (pullCurrentProfileFromRemote().isFailure) return
        syncedFeatures.forEach { profileDataStoreFactory.clearCorruptionReset(profileId, it) }
        // The local change that brought us here was held back while the reset stood; send it now.
        pushProfileSettingsToRemote(profileId)
    }

    private suspend fun buildSettingsSignature(profileId: Int): String {
        val signatures = ArrayList<String>(syncedFeatures.size)
        syncedFeatures.forEach { feature ->
            val prefs = profileDataStoreFactory.get(profileId, feature).data.first()
            signatures += "$feature={${buildFeatureSignature(prefs, feature)}}"
        }
        return signatures.joinToString(separator = "||")
    }

    private fun extractDiscoverLocationString(featureJson: JsonObject): String? {
        val encoded = featureJson["discover_location"] as? JsonObject ?: return null
        val type = encoded["type"]?.jsonPrimitive?.contentOrNull
        if (type != "string") return null
        return encoded["value"]?.jsonPrimitive?.contentOrNull
    }

    private fun normalizeLayoutSettingsForSignature(featureJson: JsonObject): JsonObject {
        val hasLegacy = LEGACY_SEARCH_DISCOVER_KEY in featureJson
        val hasNewKey = "discover_location" in featureJson
        val hasLocalOnly = featureJson.keys.any { it in localOnlyLayoutProfileSettingsKeys }
        if (!hasLegacy && !hasNewKey && !hasLocalOnly) return featureJson
        val newDiscoverString = extractDiscoverLocationString(featureJson)
        if (!hasLegacy && newDiscoverString != null && !hasLocalOnly) return featureJson
        return buildJsonObject {
            featureJson.forEach { (keyName, encodedValue) ->
                when {
                    keyName == LEGACY_SEARCH_DISCOVER_KEY -> return@forEach
                    keyName == "discover_location" && newDiscoverString == null -> return@forEach
                    keyName in localOnlyLayoutProfileSettingsKeys -> return@forEach
                    else -> put(keyName, encodedValue)
                }
            }
            if (newDiscoverString == null && hasLegacy) {
                val legacy = (featureJson[LEGACY_SEARCH_DISCOVER_KEY] as? JsonObject)
                    ?.get("value")?.jsonPrimitive?.contentOrNull
                    ?.toBooleanStrictOrNull()
                if (legacy != null) {
                    put(
                        "discover_location",
                        buildJsonObject {
                            put("type", "string")
                            put(
                                "value",
                                DiscoverLocation.fromLegacySearchDiscoverEnabled(legacy).name
                            )
                        }
                    )
                }
            }
        }
    }

    private fun buildSettingsSignature(featuresJson: JsonObject): String {
        return syncedFeatures.joinToString(separator = "||") { feature ->
            val featureJson = featuresJson[feature]?.jsonObject ?: JsonObject(emptyMap())
            val normalized = if (feature == LAYOUT_SETTINGS_FEATURE) {
                normalizeLayoutSettingsForSignature(featureJson)
            } else {
                featureJson
            }
            "$feature={${buildFeatureSignature(normalized, feature)}}"
        }
    }

    private fun buildFeatureSignature(prefs: Preferences, feature: String = ""): String {
        return prefs.asMap()
            .entries
            .mapNotNull { (key, rawValue) ->
                if (shouldExcludePreferenceFromProfileSettingsSync(feature, key.name)) return@mapNotNull null
                encodePreferenceValue(rawValue)?.let { encoded ->
                    key.name to encoded.toString()
                }
            }
            .sortedBy { it.first }
            .joinToString(separator = "|") { (key, value) -> "$key=$value" }
    }

    private fun buildFeatureSignature(featureJson: JsonObject, feature: String = ""): String {
        return featureJson.entries
            .filterNot { (key, _) -> shouldExcludePreferenceFromProfileSettingsSync(feature, key) }
            .sortedBy { it.key }
            .joinToString(separator = "|") { (key, value) -> "$key=$value" }
    }

    private fun captureLocalOnlyPreferenceEntries(
        feature: String,
        mutablePrefs: MutablePreferences
    ): Map<Preferences.Key<*>, Any> {
        val keyNames = profileSettingsKeysKeptOnDevice[feature].orEmpty()
        if (keyNames.isEmpty()) return emptyMap()
        val entries = mutableMapOf<Preferences.Key<*>, Any>()
        keyNames.forEach { keyName ->
            val stringKey = stringPreferencesKey(keyName)
            runCatching { mutablePrefs[stringKey] }.getOrNull()?.let { entries[stringKey] = it }
            val booleanKey = booleanPreferencesKey(keyName)
            runCatching { mutablePrefs[booleanKey] }.getOrNull()?.let { entries[booleanKey] = it }
            val intKey = intPreferencesKey(keyName)
            runCatching { mutablePrefs[intKey] }.getOrNull()?.let { entries[intKey] = it }
            val longKey = longPreferencesKey(keyName)
            runCatching { mutablePrefs[longKey] }.getOrNull()?.let { entries[longKey] = it }
            val floatKey = floatPreferencesKey(keyName)
            runCatching { mutablePrefs[floatKey] }.getOrNull()?.let { entries[floatKey] = it }
            val doubleKey = doublePreferencesKey(keyName)
            runCatching { mutablePrefs[doubleKey] }.getOrNull()?.let { entries[doubleKey] = it }
            val stringSetKey = stringSetPreferencesKey(keyName)
            runCatching { mutablePrefs[stringSetKey] }.getOrNull()?.let { entries[stringSetKey] = it }
        }
        return entries
    }

    @Suppress("UNCHECKED_CAST")
    private fun restorePreferenceEntries(
        mutablePrefs: MutablePreferences,
        entries: Map<Preferences.Key<*>, Any>
    ) {
        val gson = com.google.gson.Gson()
        entries.forEach { (key, value) ->
            when (value) {
                is String -> mutablePrefs[key as Preferences.Key<String>] = value
                is Boolean -> mutablePrefs[key as Preferences.Key<Boolean>] = value
                is Int -> mutablePrefs[key as Preferences.Key<Int>] = value
                is Long -> mutablePrefs[key as Preferences.Key<Long>] = value
                is Float -> mutablePrefs[key as Preferences.Key<Float>] = value
                is Double -> mutablePrefs[key as Preferences.Key<Double>] = value
                is Set<*> -> {
                    if (value.all { it is String }) {
                        // Catalog keys should be stored as JSON strings, not Sets.
                        // Convert to prevent ClassCastException on read.
                        if (key.name in catalogKeysExcludedFromProfileSettingsBlob) {
                            val jsonValue = gson.toJson((value as Set<String>).toList())
                            mutablePrefs[stringPreferencesKey(key.name)] = jsonValue
                        } else {
                            mutablePrefs[key as Preferences.Key<Set<String>>] = value as Set<String>
                        }
                    }
                }
            }
        }
    }

    private fun encodePreferenceValue(rawValue: Any?): JsonObject? {
        return when (rawValue) {
            is String -> buildJsonObject {
                put("type", "string")
                put("value", rawValue)
            }
            is Boolean -> buildJsonObject {
                put("type", "boolean")
                put("value", rawValue)
            }
            is Int -> buildJsonObject {
                put("type", "int")
                put("value", rawValue)
            }
            is Long -> buildJsonObject {
                put("type", "long")
                put("value", rawValue)
            }
            is Float -> buildJsonObject {
                put("type", "float")
                put("value", rawValue)
            }
            is Double -> buildJsonObject {
                put("type", "double")
                put("value", rawValue)
            }
            is Set<*> -> {
                val allStrings = rawValue.all { it is String }
                if (!allStrings) return null
                buildJsonObject {
                    put("type", "string_set")
                    val values = rawValue.map { it as String }.sorted()
                    put("value", JsonArray(values.map { JsonPrimitive(it) }))
                }
            }
            else -> null
        }
    }

    private fun applyEncodedPreference(
        mutablePrefs: androidx.datastore.preferences.core.MutablePreferences,
        keyName: String,
        encodedValue: JsonElement
    ) {
        val obj = encodedValue as? JsonObject ?: return
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return
        val value = obj["value"] ?: JsonNull

        when (type) {
            "string" -> {
                val parsed = value.jsonPrimitive.contentOrNull ?: return
                mutablePrefs[stringPreferencesKey(keyName)] = parsed
            }
            "boolean" -> {
                val parsed = value.jsonPrimitive.contentOrNull?.toBooleanStrictOrNull() ?: return
                mutablePrefs[booleanPreferencesKey(keyName)] = parsed
            }
            "int" -> {
                val parsed = value.jsonPrimitive.intOrNull ?: return
                mutablePrefs[intPreferencesKey(keyName)] = parsed
            }
            "long" -> {
                val parsed = value.jsonPrimitive.longOrNull ?: return
                mutablePrefs[longPreferencesKey(keyName)] = parsed
            }
            "float" -> {
                val parsed = value.jsonPrimitive.floatOrNull ?: return
                mutablePrefs[floatPreferencesKey(keyName)] = parsed
            }
            "double" -> {
                val parsed = value.jsonPrimitive.doubleOrNull ?: return
                mutablePrefs[doublePreferencesKey(keyName)] = parsed
            }
            "string_set" -> {
                val parsed = value.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
                mutablePrefs[stringSetPreferencesKey(keyName)] = parsed
            }
        }
    }
}
