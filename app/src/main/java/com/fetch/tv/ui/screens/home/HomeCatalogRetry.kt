package com.fetch.tv.ui.screens.home

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Recovery for Home rows that fail to load (#799).
 *
 * A failed catalog used to drop its placeholder and vanish for the rest of the session: the
 * resume refresh only covered rows that had loaded, and the lazy-load guard blocked a second
 * request. A failed row is now remembered and retried on its own with backoff, and again every
 * time Home comes back to the foreground.
 */
internal data class FailedHomeCatalog(
    val addon: Addon,
    val catalog: CatalogDescriptor,
    /** Failures in a row for this catalog, 1 after the first. */
    val failures: Int
)

/** The page 1 a refresh fetched for the focused row, held until focus leaves that row. */
internal data class DeferredHomeRowRefresh(
    val catalogKey: String,
    val fresh: CatalogRow
)

/** Home's error state: the kind that picks the screen, and the message it shows. */
internal data class HomeErrorState(val kind: HomeErrorKind?, val message: String?)

/**
 * Home's error once the rows are rebuilt (#798).
 * - Anything on screen clears the error.
 * - Nothing on screen, no load still running and at least one catalog failed: the load failed,
 *   so Home shows the error with Retry instead of "No catalogs / Add addon", which is meant for
 *   loads that succeeded and returned nothing.
 * - Otherwise the current error stands (a load is still running, or nothing failed).
 */
internal fun homeErrorAfterRowsUpdate(
    hasContent: Boolean,
    pendingLoads: Int,
    failedCatalogs: Int,
    firstFailureMessage: String?,
    current: HomeErrorState
): HomeErrorState = when {
    hasContent -> HomeErrorState(kind = null, message = null)
    pendingLoads <= 0 && failedCatalogs > 0 && current.kind == null ->
        HomeErrorState(kind = HomeErrorKind.LOAD_FAILED, message = firstFailureMessage ?: current.message)
    else -> current
}

/**
 * What Home can draw, which picks between its content, its empty state and its load error (#798).
 * A catalog row that loaded with no items is not on screen, so it counts for nothing: Home shows
 * "No catalogs" when every load came back empty, and the error with Retry when they failed.
 */
internal data class HomeDrawableContent(
    /** Some catalog row has items. */
    val hasCatalogItems: Boolean,
    /**
     * Catalog rows loaded (with or without items) while others still load as placeholders. Home
     * shows them as before; only a load where every catalog came back empty counts for nothing.
     */
    val hasCatalogRowsBesidePlaceholders: Boolean,
    val hasCollections: Boolean,
    val hasContinueWatching: Boolean,
    /** A Continue Watching card held for Undo, so Home keeps the Undo banner (#816). */
    val hasPendingContinueWatchingRemoval: Boolean,
    /** A built-in row (Watchlist, New episodes; #815) with titles; see [hasBuiltInRowContent]. */
    val hasBuiltInRows: Boolean = false
) {
    val any: Boolean
        get() = hasCatalogItems || hasCatalogRowsBesidePlaceholders || hasCollections || hasContinueWatching ||
            hasPendingContinueWatchingRemoval || hasBuiltInRows
}

/**
 * What a Simple profile's Home can draw: Continue Watching and the Watchlist, which shows whenever
 * it has titles whatever the saved row order says. Catalogs and collections it hides don't count,
 * so a Simple Home with neither of its rows reaches its empty state instead of waiting on them.
 */
internal fun HomeDrawableContent.forSimpleHome(hasWatchlist: Boolean): HomeDrawableContent = copy(
    hasCatalogItems = false,
    hasCatalogRowsBesidePlaceholders = false,
    hasCollections = false,
    hasBuiltInRows = hasWatchlist
)

/** Delays before each automatic retry of a failed Home row; none after the last. */
internal val HOME_CATALOG_RETRY_BACKOFF_MS = longArrayOf(15_000L, 60_000L, 4L * 60_000L)

/** Delay before the automatic retry that follows the [failures]th failure, or null to stop. */
internal fun homeCatalogRetryDelayMs(failures: Int): Long? =
    HOME_CATALOG_RETRY_BACKOFF_MS.getOrNull(failures - 1)

/**
 * Called when a row's load fails. A row already on screen keeps what it has; one that never
 * loaded is remembered and retried after a backoff.
 */
internal fun HomeViewModel.onHomeCatalogLoadFailed(
    key: String,
    addon: Addon,
    catalog: CatalogDescriptor,
    generation: Long,
    message: String? = null
) {
    if (firstHomeCatalogErrorMessage == null && !message.isNullOrBlank()) {
        firstHomeCatalogErrorMessage = message
    }
    // A refresh that fails leaves the loaded row in place, so there is nothing to recover.
    retryingHomeCatalogKeys.remove(key)
    if (readCatalogRow(key) != null) return
    // The lazy-load guard would otherwise block the row from ever being requested again.
    lazyLoadRequestedKeys.remove(key)
    val failures = (failedHomeCatalogs[key]?.failures ?: 0) + 1
    failedHomeCatalogs[key] = FailedHomeCatalog(addon, catalog, failures)
    failedCatalogRetryJobs.remove(key)?.cancel()
    val delayMs = homeCatalogRetryDelayMs(failures) ?: run {
        Log.w(HomeViewModel.TAG, "Home catalog $key failed $failures times; next try on resume")
        return
    }
    failedCatalogRetryJobs[key] = viewModelScope.launch {
        delay(delayMs)
        if (generation != catalogLoadGeneration) return@launch
        failedCatalogRetryJobs.remove(key)
        retryFailedHomeCatalog(key)
    }
}

internal fun HomeViewModel.onHomeCatalogLoaded(key: String) {
    retryingHomeCatalogKeys.remove(key)
    failedHomeCatalogs.remove(key)
    failedCatalogRetryJobs.remove(key)?.cancel()
}

private fun HomeViewModel.retryFailedHomeCatalog(key: String) {
    val failed = failedHomeCatalogs[key] ?: return
    // A retry already in flight (the timer and a resume can coincide) answers for both.
    if (!retryingHomeCatalogKeys.add(key)) return
    Log.d(HomeViewModel.TAG, "Retrying failed home catalog $key (failures=${failed.failures})")
    pendingCatalogLoads += 1
    loadCatalogPipeline(failed.addon, failed.catalog, catalogLoadGeneration)
}

/**
 * Retries every row that is still failed, whatever its backoff. Runs when Home comes back to the
 * foreground, so a row lost to one timeout at launch does not stay missing for the session.
 */
internal fun HomeViewModel.retryFailedHomeCatalogsPipeline() {
    val keys = failedHomeCatalogs.keys.toList()
    if (keys.isEmpty()) return
    keys.forEach { key ->
        failedCatalogRetryJobs.remove(key)?.cancel()
        retryFailedHomeCatalog(key)
    }
}

/** Forgets every failed row and its pending retry, for a full reload. */
internal fun HomeViewModel.clearFailedHomeCatalogs() {
    firstHomeCatalogErrorMessage = null
    failedCatalogRetryJobs.values.forEach { it.cancel() }
    failedCatalogRetryJobs.clear()
    failedHomeCatalogs.clear()
    retryingHomeCatalogKeys.clear()
    deferredFocusedRowRefreshes.clear()
}

/**
 * A refresh that restructured the focused row is held back so the cards under the focus ring are
 * not rebuilt. It used to be dropped and picked up only after another full TTL; it is now applied
 * as soon as focus leaves that row.
 */
internal fun HomeViewModel.applyDeferredRowRefreshes(focusedRowKey: String?) {
    if (deferredFocusedRowRefreshes.isEmpty()) return
    val ready = deferredFocusedRowRefreshes.keys.filter { it != focusedRowKey }
    if (ready.isEmpty()) return
    var applied = false
    ready.forEach { stableKey ->
        val deferred = deferredFocusedRowRefreshes.remove(stableKey) ?: return@forEach
        // The row may have gone since (addon removed, reload): only replace a row still there.
        if (readCatalogRow(deferred.catalogKey) == null) return@forEach
        replaceCatalogRow(deferred.catalogKey, deferred.fresh)
        onCatalogRowItemsChanged(deferred.catalogKey)
        applied = true
    }
    if (applied) scheduleUpdateCatalogRows()
}

/**
 * Whether Home shows "No addons": none installed, no catalog rows, and no built-in row (#815)
 * with titles, which needs no addon and stays on screen when the last one is removed.
 */
internal fun showHomeNoAddonsState(
    errorKind: HomeErrorKind?,
    hasCatalogRows: Boolean,
    hasBuiltInRows: Boolean
): Boolean = errorKind == HomeErrorKind.NO_ADDONS && !hasCatalogRows && !hasBuiltInRows
