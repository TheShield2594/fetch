package com.fetch.tv.data.tmdb

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One type's Discover filters as last chosen, the Android TV's `StoredDiscoverFilters` (#851,
 * #857): a sort's name, a minimum rating, a year range as "from..to" with an empty side for an
 * open bound, the genre and Hide watched (null when never chosen, which Discover takes as on).
 */
@Serializable
data class SavedDiscoverFilters(
    val sort: String? = null,
    val minRating: Int? = null,
    val yearRange: String? = null,
    val genre: String? = null,
    val hideWatched: Boolean? = null
) {
    val year: DiscoverYearRange?
        get() {
            val raw = yearRange ?: return null
            val dots = raw.indexOf("..")
            if (dots < 0) return null
            val from = raw.substring(0, dots).trim().toIntOrNull()
            val to = raw.substring(dots + 2).trim().toIntOrNull()
            return if (from == null && to == null) null else DiscoverYearRange(from, to)
        }

    val sortValue: DiscoverSort
        get() = DiscoverSort.entries.firstOrNull { it.name == sort } ?: DiscoverSort.CATALOG

    companion object {
        fun of(genre: String?, filters: DiscoverFilters) = SavedDiscoverFilters(
            sort = filters.sort.takeIf { it != DiscoverSort.CATALOG }?.name,
            minRating = filters.minRating,
            yearRange = filters.yearRange?.let { "${it.from ?: ""}..${it.to ?: ""}" },
            genre = genre?.takeIf { it.isNotBlank() },
            hideWatched = filters.hideWatched
        )
    }
}

/**
 * Where Discover was left on a profile, as the Android TV's `DiscoverSelectionDataStore` keeps
 * it: the type last browsed and each type's filters, so Discover opens on that view. Kept on the
 * device, per profile, stamped with the profile it was saved for.
 */
@Serializable
data class DiscoverMemory(
    val type: String? = null,
    val filters: Map<String, SavedDiscoverFilters> = emptyMap()
) {
    fun filtersOf(type: String): SavedDiscoverFilters? = filters[key(type)]

    fun with(type: String, saved: SavedDiscoverFilters): DiscoverMemory =
        copy(type = type.trim().takeIf { it.isNotEmpty() } ?: this.type, filters = filters + (key(type) to saved))

    companion object {
        private fun key(type: String) = type.trim().lowercase()

        @Serializable
        private data class Saved(val owner: String, val memory: DiscoverMemory)

        private val json = Json { ignoreUnknownKeys = true }

        fun encode(memory: DiscoverMemory, owner: String): String = json.encodeToString(Saved.serializer(), Saved(owner, memory))

        /** What [raw] holds for [owner]; nothing when it was saved for another profile or can't be read. */
        fun decode(raw: String?, owner: String): DiscoverMemory {
            if (raw.isNullOrBlank()) return DiscoverMemory()
            val saved = runCatching { json.decodeFromString(Saved.serializer(), raw) }.getOrNull() ?: return DiscoverMemory()
            return if (saved.owner == owner) saved.memory else DiscoverMemory()
        }
    }
}
