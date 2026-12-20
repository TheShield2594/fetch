package com.fetch.tv.kit

import com.fetch.tv.data.collections.CollectionEdits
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

/**
 * A collection in the collections editor ([FetchKit.editableCollections]), in the website's
 * order (the editor moves them; Home puts [pinned] ones first).
 */
class EditableCollection(val id: String, val title: String, val pinned: Boolean, val folders: List<EditableFolder>)

/**
 * A folder in the collections editor: its tile ([emoji]; [shape] is "poster", "landscape" or
 * "square"), and its sources, each "Popular · Movie"-style [EditableSource].
 */
class EditableFolder(
    val id: String,
    val title: String,
    val emoji: String?,
    val shape: String,
    val hideTitle: Boolean,
    val sources: List<EditableSource>
)

/**
 * A folder source: what it is ([title]), where its titles come from ([kind]) and the [key]
 * an edit names it by.
 */
class EditableSource(val title: String, val kind: String, val key: String)

/** An installed addon's catalog a folder can take titles from ([FetchKit.addCatalogSource]). */
class CatalogChoice(val addonId: String, val addonName: String, val type: String, val catalogId: String, val name: String, val typeLabel: String)

/**
 * A TMDB source a folder can take titles from, found by name ([FetchKit.searchTmdbSources]):
 * [kind] is "collection", "company" or "person".
 */
class TmdbSourceHit(val kind: String, val id: Int, val name: String, val subtitle: String?, val image: String?)

internal fun Collection.toEditable(addons: List<Addon>) = EditableCollection(
    id, title, pinToTop,
    folders.map { folder ->
        EditableFolder(
            id = folder.id,
            title = folder.title,
            emoji = folder.coverEmoji,
            shape = when (folder.tileShape) {
                PosterShape.POSTER -> "poster"
                PosterShape.LANDSCAPE -> "landscape"
                else -> "square"
            },
            hideTitle = folder.hideTitle,
            sources = folder.sources.zip(CollectionEdits.sourceKeys(folder.sources)) { source, key -> CollectionSources.label(source, addons).let { (title, kind) -> EditableSource(title, kind, key) } }
        )
    }
)

/** "poster", "landscape" or "square" as the folder's tile shape. */
internal fun tileShapeOf(name: String): PosterShape = when (name.lowercase()) {
    "poster" -> PosterShape.POSTER
    "landscape" -> PosterShape.LANDSCAPE
    else -> PosterShape.SQUARE
}
