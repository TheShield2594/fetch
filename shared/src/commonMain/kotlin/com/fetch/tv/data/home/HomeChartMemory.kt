package com.fetch.tv.data.home

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Which of a profile's Home catalog rows show as a Top 10 chart (#815), kept on the device as the
 * Android TV keeps its chart keys: the Home layout sync never carries them. A chart row shows the
 * catalog's first [TOP_TEN_SIZE] titles, in the catalog's own order, each with its place beside
 * it (Fetch has nothing to rank by). Stamped with the profile it was saved for, like
 * `DiscoverMemory`.
 */
@Serializable
data class HomeChartMemory(val keys: Set<String> = emptySet()) {

    fun with(key: String, chart: Boolean): HomeChartMemory = copy(keys = if (chart) keys + key else keys - key)

    companion object {
        const val TOP_TEN_SIZE = 10

        /** The first [TOP_TEN_SIZE] of [items], as the Android TV's `topTen`. */
        fun <T> topTen(items: List<T>): List<T> = items.take(TOP_TEN_SIZE)

        /**
         * Whether a personal row (Watchlist, New episodes, a Top 10 chart) may show, as the Android
         * TV's `personalRowsAllowed`: a kids Home has none, except with "approved titles only".
         */
        fun personalRowsAllowed(kidsHome: Boolean, approvedTitlesOnly: Boolean): Boolean = !kidsHome || approvedTitlesOnly

        /** [items] as a personal row may show them (the Android TV's `personalRowItems`). */
        fun <T> personalRowItems(items: List<T>, kidsHome: Boolean, approvedTitlesOnly: Boolean, isApproved: (T) -> Boolean): List<T> = when {
            !kidsHome -> items
            !approvedTitlesOnly -> emptyList()
            else -> items.filter(isApproved)
        }

        @Serializable
        private data class Saved(val owner: String, val memory: HomeChartMemory)

        private val json = Json { ignoreUnknownKeys = true }

        fun encode(memory: HomeChartMemory, owner: String): String = json.encodeToString(Saved.serializer(), Saved(owner, memory))

        /** What [raw] holds for [owner]; nothing when it was saved for another profile or can't be read. */
        fun decode(raw: String?, owner: String): HomeChartMemory {
            if (raw.isNullOrBlank()) return HomeChartMemory()
            val saved = runCatching { json.decodeFromString(Saved.serializer(), raw) }.getOrNull() ?: return HomeChartMemory()
            return if (saved.owner == owner) saved.memory else HomeChartMemory()
        }
    }
}
