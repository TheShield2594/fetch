package com.fetch.tv.data.repository

import android.util.Log
import com.fetch.tv.R
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.tracking.TrackingListManager
import com.fetch.tv.core.tracking.TrackingLibraryProviderRegistry
import com.fetch.tv.core.tracking.TrackingMembershipApplyResult
import com.fetch.tv.core.tracking.TrackingProviderId
import com.fetch.tv.core.tracking.LOCAL_LIBRARY_LIST_KEY
import com.fetch.tv.core.tracking.TrackingMembershipMutationException
import com.fetch.tv.core.tracking.dispatchTrackingMembershipChanges
import com.fetch.tv.core.tracking.TrackingRefreshIntent
import com.fetch.tv.core.tracking.LocalList
import com.fetch.tv.core.tracking.LocalListsReducer
import com.fetch.tv.core.tracking.effectiveLibrarySourceMode
import com.fetch.tv.core.tracking.isLocalListKey
import com.fetch.tv.core.tracking.localListIdFromKey
import com.fetch.tv.core.tracking.localListKey
import com.fetch.tv.core.tracking.providerId
import com.fetch.tv.core.tracking.toListTab
import com.fetch.tv.data.local.LibraryPreferences
import com.fetch.tv.data.local.LocalListsDataStore
import com.fetch.tv.data.local.LocalTrackingListManager
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.domain.repository.MetaRepository
import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySnapshot
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.ListMembershipChanges
import com.fetch.tv.domain.model.ListMembershipSnapshot
import com.fetch.tv.domain.model.SavedLibraryItem
import com.fetch.tv.domain.model.LibraryListPrivacy
import com.fetch.tv.domain.repository.LibraryRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.core.util.runSuspendCatching

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRepositoryImpl @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val libraryPreferences: LibraryPreferences,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val metaRepository: MetaRepository,
    private val trackingProviders: TrackingLibraryProviderRegistry,
    private val profileManager: ProfileManager,
    private val localLists: LocalListsDataStore,
    private val localListManager: LocalTrackingListManager,
) : LibraryRepository {

    // combine() over no flows never emits, so with no providers say so directly.
    private val providerConnections = trackingProviders.providers()
        .takeIf { it.isNotEmpty() }
        ?.let { providers ->
            combine(
                providers.map { provider ->
                    provider.isAuthenticated.map { authenticated -> provider.providerId to authenticated }
                }
            ) { states -> states.toMap() }
        }
        ?: flowOf(emptyMap())

    override val sourceMode: Flow<LibrarySourceMode> = combine(
        traktSettingsDataStore.librarySourceMode,
        providerConnections
    ) { mode, connections ->
        effectiveLibrarySourceMode(mode) { providerId -> connections[providerId] == true }
    }.distinctUntilChanged()

    override val isSyncing: Flow<Boolean> = sourceMode
        .flatMapLatest { mode ->
            mode.providerId
                ?.let(trackingProviders::provider)
                ?.isRefreshing
                ?: flowOf(false)
        }
        .distinctUntilChanged()

    override val librarySnapshots: Flow<LibrarySnapshot> = sourceMode
        .flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            val active = { profileManager.activeProfileId.value }
            if (provider != null) {
                // The profile's lists on this TV are shown beside the provider's (audit C3).
                profileSnapshots(
                    provider.itemsByProfile
                        ?: combine(provider.items, profileManager.activeProfileId) { items, profileId -> profileId to items },
                    localLists.listsByProfile,
                    active
                ) { providerItems, lists ->
                    withLocalListEntries(providerItems, lists)
                }
            } else {
                profileSnapshots(libraryPreferences.libraryItemsByProfile, localLists.listsByProfile, active) { saved, lists ->
                    localLibraryEntries(saved, lists)
                }
            }
        }
        .distinctUntilChanged()

    override val libraryItems: Flow<List<LibraryEntry>> = librarySnapshots
        .map { snapshot -> snapshot.items }
        .distinctUntilChanged()

    /** The local library's tabs: its saved titles, then each local list. None until a list exists. */
    private val localListTabs: Flow<List<LibraryListTab>> = localLists.lists
        .map { lists ->
            if (lists.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    LibraryListTab(
                        key = LOCAL_LIBRARY_LIST_KEY,
                        title = appContext.getString(R.string.trakt_library_source_fetch),
                        type = LibraryListTab.Type.WATCHLIST
                    )
                ) + lists.map(LocalList::toListTab)
            }
        }

    override val listTabs: Flow<List<LibraryListTab>> = sourceMode
        .flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            if (provider != null) {
                combine(provider.tabs, localLists.lists) { providerTabs, lists ->
                    providerTabs + lists.map { list -> list.toProviderSideTab(appContext.getString(R.string.library_local_list_on_tv, list.name)) }
                }
            } else {
                localListTabs
            }
        }
        .distinctUntilChanged()

    override val membershipListTabs: Flow<List<LibraryListTab>> = combine(
        listOf(localLists.lists.map { lists -> lists.map(LocalList::toListTab) }) +
            trackingProviders.providers().map { provider ->
                provider.isAuthenticated.flatMapLatest { authenticated ->
                    if (authenticated) provider.tabs else flowOf(emptyList())
                }
            }
    ) { tabs -> tabs.flatMap { it } }
        .distinctUntilChanged()

    override fun isInLibrary(itemId: String, itemType: String): Flow<Boolean> {
        return sourceMode.flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            if (provider != null) {
                provider.observeMembership(itemId, itemType)
                    .map { memberships -> memberships.isNotEmpty() }
            } else {
                // On any list counts, as with a tracking provider, to match the Library screen.
                combine(
                    libraryPreferences.isInLibrary(itemId = itemId, itemType = itemType),
                    localLists.lists
                ) { saved, lists ->
                    saved || LocalListsReducer.membership(lists, itemId, itemType).values.any { it }
                }
            }
        }.distinctUntilChanged()
    }

    override fun isInWatchlist(itemId: String, itemType: String): Flow<Boolean> {
        return sourceMode.flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            if (provider != null) {
                combine(
                    provider.observeMembership(itemId, itemType),
                    provider.tabs
                ) { memberships, tabs ->
                    tabs.any { tab ->
                        tab.type == LibraryListTab.Type.WATCHLIST && tab.key in memberships
                    }
                }
            } else {
                libraryPreferences.isInLibrary(itemId = itemId, itemType = itemType)
            }
        }.distinctUntilChanged()
    }

    override suspend fun toggleDefault(
        item: LibraryEntryInput,
        confirmedRemovalProviders: Set<TrackingProviderId>
    ): TrackingMembershipApplyResult {
        val provider = sourceMode.first().providerId?.let(trackingProviders::provider)
        if (provider != null) {
            if (item.isServerItem) throw IllegalStateException(appContext.getString(R.string.library_server_title_unsupported))
            val currentMembership = provider.getMembershipSnapshot(item).listMembership
            val changes = ListMembershipChanges(
                provider.toggledDefaultMembership(currentMembership)
            )
            val confirmation = provider.membershipRemovalConfirmation(item, changes)
                ?.takeUnless { required ->
                    required.providerId in confirmedRemovalProviders
                }
            if (confirmation != null) {
                return TrackingMembershipApplyResult(listOf(confirmation))
            }
            provider.applyMembershipChanges(
                item = item,
                changes = changes,
                destructiveRemovalConfirmed = provider.providerId in confirmedRemovalProviders
            )
            return TrackingMembershipApplyResult()
        }

        val profileId = profileManager.activeProfileId.value
        val isInLocal = libraryPreferences.containsItem(
            itemId = item.itemId,
            itemType = item.itemType,
            profileId = profileId
        )
        if (isInLocal) {
            libraryPreferences.removeItem(
                itemId = item.itemId,
                itemType = item.itemType,
                profileId = profileId
            )
        } else {
            libraryPreferences.addItem(
                item = item.toSavedLibraryItem(),
                profileId = profileId
            )
        }
        return TrackingMembershipApplyResult()
    }

    override suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot {
        val profileId = profileManager.activeProfileId.value
        val inLocal = libraryPreferences.containsItem(
            itemId = item.itemId,
            itemType = item.itemType,
            profileId = profileId
        )

        val membership = mutableMapOf<String, Boolean>()
        membership[LOCAL_LIBRARY_LIST_KEY] = inLocal
        membership.putAll(LocalListsReducer.membership(localLists.getLists(profileId), item.itemId, item.itemType))

        if (!item.isServerItem) {
            trackingProviders.providers().forEach { provider ->
                if (provider.isAuthenticated.first()) {
                    membership.putAll(provider.getMembershipSnapshot(item).listMembership)
                }
            }
        }

        return ListMembershipSnapshot(listMembership = membership)
    }

    override suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        confirmedRemovalProviders: Set<TrackingProviderId>
    ): TrackingMembershipApplyResult {
        val desired = changes.desiredMembership
        val requestedChanges = trackingProviders.providers().mapNotNull { provider ->
            if (!provider.isAuthenticated.first()) return@mapNotNull null
            desired.filterKeys(provider::recognizesListKey)
                .takeIf { providerMembership -> providerMembership.isNotEmpty() }
                ?.let { provider to ListMembershipChanges(it) }
        }
        if (item.isServerItem && requestedChanges.any { (_, change) -> change.desiredMembership.values.any { it } }) {
            throw IllegalStateException(appContext.getString(R.string.library_server_title_unsupported))
        }
        val providerChanges = if (item.isServerItem) emptyList() else requestedChanges
        val requiredConfirmations = providerChanges.mapNotNull { (provider, providerChange) ->
            provider.membershipRemovalConfirmation(item, providerChange)
                ?.takeUnless { confirmation -> confirmation.providerId in confirmedRemovalProviders }
        }
        if (requiredConfirmations.isNotEmpty()) {
            return TrackingMembershipApplyResult(requiredConfirmations)
        }

        val profileId = profileManager.activeProfileId.value
        val localDesired = desired[LOCAL_LIBRARY_LIST_KEY] == true
        val currentlyInLocal = libraryPreferences.containsItem(
            itemId = item.itemId,
            itemType = item.itemType,
            profileId = profileId
        )
        if (localDesired != currentlyInLocal) {
            if (localDesired) {
                libraryPreferences.addItem(
                    item = item.toSavedLibraryItem(),
                    profileId = profileId
                )
            } else {
                libraryPreferences.removeItem(
                    itemId = item.itemId,
                    itemType = item.itemType,
                    profileId = profileId
                )
            }
        }
        val localListChanges = desired.mapNotNull { (key, wanted) ->
            localListIdFromKey(key)?.let { id -> id to wanted }
        }.toMap()
        if (localListChanges.isNotEmpty()) {
            val savedItem = item.toSavedLibraryItem()
            localLists.update(profileId) { lists ->
                LocalListsReducer.applyMembership(lists, savedItem, localListChanges, System.currentTimeMillis())
            }
        }

        val failures = dispatchTrackingMembershipChanges(
            item = item,
            providerChanges = providerChanges,
            confirmedRemovalProviders = confirmedRemovalProviders
        )
        if (failures.isNotEmpty()) {
            throw TrackingMembershipMutationException(failures)
        }
        return TrackingMembershipApplyResult()
    }

    override suspend fun createPersonalList(name: String, description: String?, privacy: LibraryListPrivacy, source: LibrarySourceMode) {
        selectedListManager(source).createList(name, description, privacy)
    }

    override suspend fun updatePersonalList(
        listId: String,
        name: String,
        description: String?,
        privacy: LibraryListPrivacy,
        source: LibrarySourceMode
    ) {
        selectedListManager(source, listOf(listId)).updateList(listId, name, description, privacy)
    }

    override suspend fun deletePersonalList(listId: String, source: LibrarySourceMode) {
        selectedListManager(source, listOf(listId)).deleteList(listId)
    }

    override suspend fun reorderPersonalLists(orderedListIds: List<String>, source: LibrarySourceMode) {
        selectedListManager(source, orderedListIds).reorderLists(orderedListIds)
    }

    private suspend fun selectedListManager(
        source: LibrarySourceMode,
        keys: List<String> = emptyList()
    ): TrackingListManager {
        val profileId = profileManager.activeProfileId.value
        check(sourceMode.first() == source) { "Library source changed" }
        if (source.providerId == null) {
            require(keys.all(::isLocalListKey)) { "Invalid list for the local library" }
            check(profileManager.activeProfileId.value == profileId) { "Profile changed" }
            return localListManager
        }
        val provider = source.providerId?.let(trackingProviders::provider)
            ?: throw IllegalStateException("This library does not support list management")
        check(provider.isAuthenticated.first()) { "Connect the library account first" }
        require(keys.all(provider::recognizesListKey)) { "Invalid list for the library provider" }
        check(profileManager.activeProfileId.value == profileId) { "Profile changed" }
        return provider.listManager ?: throw IllegalStateException("This provider does not support list management")
    }

    override suspend fun refreshNow() {
        sourceMode.first().providerId
            ?.let(trackingProviders::provider)
            ?.refresh(TrackingRefreshIntent.USER_INITIATED)
    }


    private fun LibraryEntryInput.toSavedLibraryItem(): SavedLibraryItem {
        return SavedLibraryItem(
            id = itemId,
            type = itemType,
            name = title,
            poster = poster,
            posterShape = posterShape,
            background = background,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres,
            addonBaseUrl = addonBaseUrl,
            logo = logo
        )
    }
}

private val LibraryEntryInput.isServerItem: Boolean
    get() = ServerItemRef.isServerId(itemId)

/**
 * The local library as one list of entries: the saved titles carry [LOCAL_LIBRARY_LIST_KEY], and
 * a title on local lists carries each list's key, so the Library screen filters by tab the same
 * way it does for a tracking service.
 */
/**
 * A list on this TV as a tab beside a tracking provider's lists, named [title]. It's EXTERNAL to
 * the provider: its Manage lists dialog edits the provider's own lists only, and this list stays
 * editable from the local library.
 */
internal fun LocalList.toProviderSideTab(title: String): LibraryListTab =
    toListTab().copy(title = title, type = LibraryListTab.Type.EXTERNAL)

/**
 * [providerItems] with the titles of the profile's lists on this TV added under those lists'
 * keys, a title on both keeping the provider's entry and gaining the local list's key.
 */
internal fun withLocalListEntries(
    providerItems: List<LibraryEntry>,
    lists: List<LocalList>
): List<LibraryEntry> {
    if (lists.isEmpty()) return providerItems
    val entries = LinkedHashMap<String, LibraryEntry>()
    providerItems.forEach { entry -> entries["${entry.type.lowercase()}:${entry.id}"] = entry }
    localLibraryEntries(saved = emptyList(), lists = lists).forEach { local ->
        val key = "${local.type.lowercase()}:${local.id}"
        val existing = entries[key]
        entries[key] = if (existing == null) {
            local
        } else {
            existing.copy(
                listKeys = existing.listKeys + local.listKeys,
                listAddedAt = existing.listAddedAt + local.listAddedAt
            )
        }
    }
    return entries.values.toList()
}

internal fun localLibraryEntries(
    saved: List<SavedLibraryItem>,
    lists: List<LocalList>
): List<LibraryEntry> {
    val entries = LinkedHashMap<String, LibraryEntry>()
    fun add(item: SavedLibraryItem, listKey: String) {
        val key = "${item.type.lowercase()}:${item.id}"
        val existing = entries[key]
        entries[key] = if (existing == null) {
            item.toLocalLibraryEntry(listKey)
        } else {
            existing.copy(
                listKeys = existing.listKeys + listKey,
                listAddedAt = existing.listAddedAt + (listKey to item.addedAt),
                listedAt = maxOf(existing.listedAt, item.addedAt)
            )
        }
    }
    saved.forEach { item -> add(item, LOCAL_LIBRARY_LIST_KEY) }
    lists.forEach { list ->
        val listKey = localListKey(list.id)
        list.items.forEach { item -> add(item, listKey) }
    }
    return entries.values.toList()
}

private fun SavedLibraryItem.toLocalLibraryEntry(listKey: String): LibraryEntry = LibraryEntry(
    id = id,
    type = type,
    name = name,
    poster = poster,
    posterShape = posterShape,
    background = background,
    logo = logo,
    description = description,
    releaseInfo = releaseInfo,
    imdbRating = imdbRating,
    genres = genres,
    addonBaseUrl = addonBaseUrl,
    listKeys = setOf(listKey),
    listAddedAt = mapOf(listKey to addedAt),
    listedAt = addedAt,
    rawPosterUrl = poster
)

/**
 * Joins two per-profile sources into the library of one profile (#905). The sources switch
 * profile independently, so while one still holds the previous profile's data nothing is
 * emitted: a list goes out only when both were read for [activeProfileId].
 */
internal fun <A, B> profileSnapshots(
    first: Flow<Pair<Int, A>>,
    second: Flow<Pair<Int, B>>,
    activeProfileId: () -> Int,
    merge: (A, B) -> List<LibraryEntry>
): Flow<LibrarySnapshot> = combine(first, second) { a, b -> a to b }
    .mapNotNull { (a, b) ->
        val profileId = a.first
        if (profileId == b.first && profileId == activeProfileId()) LibrarySnapshot(profileId, merge(a.second, b.second)) else null
    }
