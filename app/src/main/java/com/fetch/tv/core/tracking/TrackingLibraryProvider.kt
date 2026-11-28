package com.fetch.tv.core.tracking

import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.ListMembershipChanges
import com.fetch.tv.domain.model.ListMembershipSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

interface TrackingLibraryProvider {
    val listManager: TrackingListManager? get() = null
    val listSorter: TrackingLibrarySorter? get() = null
    val providerId: TrackingProviderId
    val isAuthenticated: Flow<Boolean>
    val isRefreshing: Flow<Boolean>
    val items: Flow<List<LibraryEntry>>
    /**
     * [items] with the profile each list was loaded for (#905). A provider switches profile on
     * its own, after the app does, so for a moment [items] still holds the previous profile's
     * titles; here that list keeps the previous profile's id, or is empty under the new one.
     * Null when the provider can't say, and its lists are taken as the active profile's.
     */
    val itemsByProfile: Flow<Pair<Int, List<LibraryEntry>>>? get() = null
    val tabs: Flow<List<LibraryListTab>>

    fun recognizesListKey(key: String): Boolean
    fun observeMembership(itemId: String, itemType: String): Flow<Set<String>>
    fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean>
    suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot
    suspend fun membershipRemovalConfirmation(
        item: LibraryEntryInput,
        changes: ListMembershipChanges
    ): TrackingMembershipRemovalConfirmation? = null
    suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        destructiveRemovalConfirmed: Boolean = false
    )
    suspend fun refresh(intent: TrackingRefreshIntent)
}

@Singleton
class TrackingLibraryProviderRegistry @Inject constructor(
    providers: Set<@JvmSuppressWildcards TrackingLibraryProvider>
) {
    private val providersById = providers.associateBy(TrackingLibraryProvider::providerId)

    init {
        require(providersById.size == providers.size)
    }

    fun providers(): List<TrackingLibraryProvider> =
        providersById.values.sortedBy { it.providerId.ordinal }

    fun provider(id: TrackingProviderId): TrackingLibraryProvider? = providersById[id]
}
