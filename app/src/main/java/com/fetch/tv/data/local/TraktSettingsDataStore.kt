package com.fetch.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.data.simkl.SimklAnimeIdPreference
import com.fetch.tv.domain.model.LibrarySourceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

enum class WatchProgressSource {
    TRAKT,
    SIMKL,
    MDBLIST,
    FETCH_SYNC,
    /** The paired Fetch website's resume points and watch history. */
    FETCH_WEBSITE;

    companion object {
        fun fromStorage(value: String?): WatchProgressSource {
            return entries.firstOrNull { it.name == value } ?: TRAKT
        }
    }
}

enum class MoreLikeThisSourcePreference {
    TRAKT,
    TMDB,
    SIMKL
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class TraktSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        const val FEATURE = "trakt_settings"
        const val APPLIED_WATCH_PROGRESS_SOURCE_KEY = "applied_watch_progress_source"
        const val APPLIED_LIBRARY_SOURCE_MODE_KEY = "applied_library_source_mode"
        const val CONTINUE_WATCHING_DAYS_CAP_ALL = 0
        const val DEFAULT_CONTINUE_WATCHING_DAYS_CAP = 60
        const val DEFAULT_SHOW_UNAIRED_NEXT_UP = true
        const val DEFAULT_SHOW_META_COMMENTS = true
        val DEFAULT_WATCH_PROGRESS_SOURCE = WatchProgressSource.TRAKT
        val DEFAULT_LIBRARY_SOURCE_MODE = LibrarySourceMode.TRAKT
        val DEFAULT_MORE_LIKE_THIS_SOURCE = MoreLikeThisSourcePreference.TRAKT
        const val MIN_CONTINUE_WATCHING_DAYS_CAP = 7
        const val MAX_CONTINUE_WATCHING_DAYS_CAP = 365
    }

    private fun store(profileId: Int) =
        factory.get(profileId, FEATURE)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val continueWatchingDaysCapKey = intPreferencesKey("continue_watching_days_cap")
    private val dismissedNextUpKeysKey = stringSetPreferencesKey("dismissed_next_up_keys")
    private val removedContinueWatchingKeysKey = stringSetPreferencesKey("removed_continue_watching_keys")
    private val showUnairedNextUpKey = booleanPreferencesKey("show_unaired_next_up")
    private val nextUpFromFurthestEpisodeKey = booleanPreferencesKey("next_up_from_furthest_episode")
    private val showMetaCommentsKey = booleanPreferencesKey("show_meta_comments")
    private val watchProgressSourceKey = stringPreferencesKey("watch_progress_source")
    private val librarySourceModeKey = stringPreferencesKey("library_source_mode")
    private val rememberedWatchProgressSourceKey = stringPreferencesKey("remembered_watch_progress_source")
    private val rememberedLibrarySourceModeKey = stringPreferencesKey("remembered_library_source_mode")
    private val appliedWatchProgressSourceKey = stringPreferencesKey(APPLIED_WATCH_PROGRESS_SOURCE_KEY)
    private val appliedLibrarySourceModeKey = stringPreferencesKey(APPLIED_LIBRARY_SOURCE_MODE_KEY)
    private val moreLikeThisSourceKey = stringPreferencesKey("more_like_this_source")
    private val simklAnimeIdPreferenceKey = stringPreferencesKey("simkl_anime_id_preference")

    val continueWatchingDaysCap: Flow<Int> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            normalizeContinueWatchingDaysCap(
                prefs[continueWatchingDaysCapKey] ?: DEFAULT_CONTINUE_WATCHING_DAYS_CAP
            )
        }
    }

    val nextUpDismissals: Flow<NextUpDismissals> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            NextUpDismissals.fromStored(prefs[dismissedNextUpKeysKey] ?: emptySet())
        }
    }

    /** The active profile's part-watched titles removed from Continue Watching; see [ContinueWatchingRemovals]. */
    val continueWatchingRemovals: Flow<ContinueWatchingRemovals> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            ContinueWatchingRemovals.fromStored(prefs[removedContinueWatchingKeysKey] ?: emptySet())
        }
    }

    val showUnairedNextUp: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[showUnairedNextUpKey] ?: DEFAULT_SHOW_UNAIRED_NEXT_UP
        }
    }

    val nextUpFromFurthestEpisode: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[nextUpFromFurthestEpisodeKey] ?: true
        }
    }

    val showMetaComments: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            prefs[showMetaCommentsKey] ?: DEFAULT_SHOW_META_COMMENTS
        }
    }

    val watchProgressSource: StateFlow<WatchProgressSource> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            WatchProgressSource.fromStorage(prefs[watchProgressSourceKey])
        }
    }.stateIn(scope, SharingStarted.Eagerly, DEFAULT_WATCH_PROGRESS_SOURCE)

    /**
     * The source this device's progress caches are switched to: the applied source once this
     * device has reconciled one, else the profile's stored choice. Unlike [watchProgressSource] it
     * also changes when a provider signs out or in here, which leaves the synced choice alone.
     */
    val activeWatchProgressSource: Flow<WatchProgressSource> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs -> activeSourceOf(prefs) }
    }.distinctUntilChanged()

    /**
     * The profile's stored choice paired with [activeWatchProgressSource]. The applied source only
     * moves when this device reconciles (Tracking settings), so a stored choice changed by profile
     * sync on a device that never reconciles would leave [activeWatchProgressSource] unchanged;
     * observers that must react to either kind of change collect this instead.
     */
    val watchProgressSourceState: Flow<Pair<WatchProgressSource, WatchProgressSource>> =
        profileManager.activeProfileId.flatMapLatest { pid ->
            factory.get(pid, FEATURE).data.map { prefs ->
                WatchProgressSource.fromStorage(prefs[watchProgressSourceKey]) to activeSourceOf(prefs)
            }
        }.distinctUntilChanged()

    private fun activeSourceOf(prefs: Preferences): WatchProgressSource =
        prefs[appliedWatchProgressSourceKey]
            ?.let { applied -> WatchProgressSource.entries.firstOrNull { it.name == applied } }
            ?: WatchProgressSource.fromStorage(prefs[watchProgressSourceKey])

    suspend fun getWatchProgressSource(profileId: Int): WatchProgressSource =
        WatchProgressSource.fromStorage(store(profileId).data.first()[watchProgressSourceKey])

    suspend fun getLibrarySourceMode(profileId: Int): LibrarySourceMode {
        val stored = store(profileId).data.first()[librarySourceModeKey]
        return LibrarySourceMode.entries.firstOrNull { it.name == stored } ?: DEFAULT_LIBRARY_SOURCE_MODE
    }

    suspend fun setContinueWatchingDaysCap(days: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[continueWatchingDaysCapKey] = normalizeContinueWatchingDaysCap(days)
        }
    }

    private fun normalizeContinueWatchingDaysCap(days: Int): Int {
        return if (days == CONTINUE_WATCHING_DAYS_CAP_ALL) {
            CONTINUE_WATCHING_DAYS_CAP_ALL
        } else {
            days.coerceIn(MIN_CONTINUE_WATCHING_DAYS_CAP, MAX_CONTINUE_WATCHING_DAYS_CAP)
        }
    }

    suspend fun setNextUpFromFurthestEpisode(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[nextUpFromFurthestEpisodeKey] = enabled
        }
    }

    /**
     * Hides [dismissal]'s show from Up Next for [profileId] (the active profile by default),
     * replacing any earlier dismissal of it.
     */
    suspend fun addNextUpDismissal(
        dismissal: NextUpDismissal,
        profileId: Int = profileManager.currentProfileId()
    ) {
        val contentId = dismissal.contentId.trim()
        if (contentId.isEmpty()) return
        store(profileId).edit { prefs ->
            val current = prefs[dismissedNextUpKeysKey] ?: emptySet()
            prefs[dismissedNextUpKeysKey] = current
                .filterNot { NextUpDismissal.contentIdOf(it) == contentId }
                .toSet() + dismissal.copy(contentId = contentId).encode()
        }
    }

    /** Keeps [contentId]'s resume point out of Continue Watching until it is watched again. */
    suspend fun addContinueWatchingRemoval(
        contentId: String,
        removedAtMs: Long,
        profileId: Int = profileManager.currentProfileId()
    ) {
        if (contentId.isBlank()) return
        store(profileId).edit { prefs ->
            prefs[removedContinueWatchingKeysKey] = ContinueWatchingRemovals.added(
                current = prefs[removedContinueWatchingKeysKey] ?: emptySet(),
                contentId = contentId,
                removedAtMs = removedAtMs
            )
        }
    }

    /** Settings › Hidden from Up Next › Restore, for the active profile. */
    suspend fun restoreNextUpDismissal(contentId: String) {
        removeDismissedNextUpKeysForContent(contentId, profileManager.currentProfileId())
    }

    suspend fun removeDismissedNextUpKeysForContent(
        contentId: String,
        profileId: Int
    ) {
        if (contentId.isBlank()) return
        val trimmed = contentId.trim()
        store(profileId).edit { prefs ->
            val current = prefs[dismissedNextUpKeysKey] ?: emptySet()
            // Every stored format: "contentId", legacy "contentId|season|episode", and the
            // current NextUpDismissal encoding.
            val filtered = current.filterNot { NextUpDismissal.contentIdOf(it) == trimmed }
            if (filtered.size != current.size) {
                prefs[dismissedNextUpKeysKey] = filtered.toSet()
            }
        }
    }

    suspend fun setShowUnairedNextUp(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[showUnairedNextUpKey] = enabled
        }
    }

    suspend fun setShowMetaComments(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[showMetaCommentsKey] = enabled
        }
    }

    suspend fun setWatchProgressSource(
        source: WatchProgressSource,
        profileId: Int
    ) {
        store(profileId).edit { prefs ->
            prefs[watchProgressSourceKey] = source.name
        }
    }

    val librarySourceMode: Flow<LibrarySourceMode> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            val stored = prefs[librarySourceModeKey]
            LibrarySourceMode.entries.firstOrNull { it.name == stored } ?: DEFAULT_LIBRARY_SOURCE_MODE
        }
    }

    suspend fun setLibrarySourceMode(
        mode: LibrarySourceMode,
        profileId: Int
    ) {
        store(profileId).edit { prefs ->
            prefs[librarySourceModeKey] = mode.name
        }
    }

    /**
     * The watch progress source this device last switched its local caches to. Kept on the device
     * (not in the synced settings): the stored choice is the profile's, shared with the website and
     * other devices, while what this device can use depends on what is signed in here.
     */
    suspend fun getAppliedWatchProgressSource(profileId: Int): WatchProgressSource? {
        val stored = store(profileId).data.first()[appliedWatchProgressSourceKey]
        return WatchProgressSource.entries.firstOrNull { it.name == stored }
    }

    suspend fun setAppliedWatchProgressSource(source: WatchProgressSource, profileId: Int) {
        store(profileId).edit { prefs -> prefs[appliedWatchProgressSourceKey] = source.name }
    }

    /** The library source this device last refreshed for; kept on the device, as above. */
    suspend fun getAppliedLibrarySourceMode(profileId: Int): LibrarySourceMode? {
        val stored = store(profileId).data.first()[appliedLibrarySourceModeKey]
        return LibrarySourceMode.entries.firstOrNull { it.name == stored }
    }

    suspend fun setAppliedLibrarySourceMode(mode: LibrarySourceMode, profileId: Int) {
        store(profileId).edit { prefs -> prefs[appliedLibrarySourceModeKey] = mode.name }
    }

    suspend fun getRememberedWatchProgressSource(profileId: Int): WatchProgressSource? {
        val stored = store(profileId).data.first()[rememberedWatchProgressSourceKey]
        return WatchProgressSource.entries.firstOrNull { it.name == stored }
    }

    suspend fun setRememberedWatchProgressSource(source: WatchProgressSource?, profileId: Int) {
        store(profileId).edit { prefs ->
            if (source == null) prefs.remove(rememberedWatchProgressSourceKey)
            else prefs[rememberedWatchProgressSourceKey] = source.name
        }
    }

    suspend fun getRememberedLibrarySourceMode(profileId: Int): LibrarySourceMode? {
        val stored = store(profileId).data.first()[rememberedLibrarySourceModeKey]
        return LibrarySourceMode.entries.firstOrNull { it.name == stored }
    }

    suspend fun setRememberedLibrarySourceMode(mode: LibrarySourceMode?, profileId: Int) {
        store(profileId).edit { prefs ->
            if (mode == null) prefs.remove(rememberedLibrarySourceModeKey)
            else prefs[rememberedLibrarySourceModeKey] = mode.name
        }
    }

    val moreLikeThisSource: Flow<MoreLikeThisSourcePreference> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            val stored = prefs[moreLikeThisSourceKey]
            MoreLikeThisSourcePreference.entries.firstOrNull { it.name == stored }
                ?: DEFAULT_MORE_LIKE_THIS_SOURCE
        }
    }

    suspend fun setMoreLikeThisSource(source: MoreLikeThisSourcePreference) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[moreLikeThisSourceKey] = source.name
        }
    }

    val simklAnimeIdPreference: Flow<SimklAnimeIdPreference> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            SimklAnimeIdPreference.fromStorage(prefs[simklAnimeIdPreferenceKey])
        }
    }

    suspend fun setSimklAnimeIdPreference(preference: SimklAnimeIdPreference) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[simklAnimeIdPreferenceKey] = preference.name
        }
    }
}
