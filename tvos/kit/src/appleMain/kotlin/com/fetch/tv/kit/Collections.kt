package com.fetch.tv.kit

import com.fetch.tv.data.collections.CollectionSources
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.CollectionFolder
import com.fetch.tv.domain.model.PosterShape

/**
 * One of the profile's collections, as the website and the Android TV keep them: a named row of
 * folders on Home. [pinned] ones go above the catalog rows.
 */
class CollectionSummary(val id: String, val title: String, val pinned: Boolean, val folders: List<FolderSummary>)

/**
 * A folder of a collection: its tile ([cover] image, or [emoji]; [shape] is "poster", "landscape"
 * or "square") and the sources its titles come from.
 */
class FolderSummary(
    val collectionId: String,
    val id: String,
    val title: String,
    val cover: String?,
    val emoji: String?,
    val shape: String,
    val hideTitle: Boolean
)

/** A tab of a folder: one source ([index] from 0), or every source together ([index] -1, "All"). */
class FolderTabSummary(val index: Int, val label: String)

/** A page of a folder tab's titles. */
class FolderPage(val items: List<MetaSummary>, val hasMore: Boolean)

internal fun Collection.toSummary() = CollectionSummary(id, title, pinToTop, folders.map { it.toSummary(id) })

internal fun CollectionFolder.toSummary(collectionId: String) = FolderSummary(
    collectionId = collectionId,
    id = id,
    title = title,
    cover = coverImageUrl?.takeIf { it.isNotBlank() },
    emoji = coverEmoji?.takeIf { it.isNotBlank() },
    shape = when (tileShape) {
        PosterShape.POSTER -> "poster"
        PosterShape.LANDSCAPE -> "landscape"
        PosterShape.SQUARE -> "square"
    },
    hideTitle = hideTitle
)

/**
 * A folder's tabs, as the TV shows them: "All" first when it has more than one source and the
 * collection keeps that tab, then each source under its own name.
 */
internal fun folderTabs(collection: Collection, folder: CollectionFolder, addons: List<Addon>): List<FolderTabSummary> {
    val sources = folder.sources.mapIndexed { index, source -> FolderTabSummary(index, CollectionSources.label(source, addons).first) }
    return if (sources.size > 1 && collection.showAllTab) listOf(FolderTabSummary(-1, "All")) + sources else sources
}

/** Pinned collections first; otherwise the website's order. */
internal fun orderCollections(collections: List<Collection>): List<Collection> = collections.sortedByDescending { it.pinToTop }

/**
 * An addon's address for comparing two of them: its manifest URL or its base, in any case, with
 * or without a closing slash, are the same addon.
 */
internal fun addonAddress(url: String): String =
    url.trim().trimEnd('/').removeSuffix("/manifest.json").trimEnd('/').lowercase()
