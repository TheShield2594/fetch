package com.fetch.tv.core.home

import kotlin.random.Random
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Home's Spotlight row and hero, as the Android TV's (`HomeSpotlight.kt`): a row of wide cards
 * first on Home while Continue Watching is empty, and the hero above the rows showing the
 * focused title.
 */
object SpotlightRules {
    /** Cards in the Spotlight row. */
    const val ITEM_COUNT = 6

    /** Catalog rows the Spotlight picks from: the first ones, in Home's order. */
    const val SOURCE_ROWS = 3

    /** Titles looked at per source row, so a long catalog doesn't drown the others. */
    const val ITEMS_PER_SOURCE_ROW = 15

    /** Fewer picks than this makes no row. */
    const val MIN_ITEMS = 3

    /** While focus rests on the Spotlight untouched, it moves to the next card this often. */
    const val ADVANCE_MS = 10_000L

    const val FEATURE = "layout_settings"
    const val HERO_KEY = "hero_section_enabled"
    const val FULL_SCREEN_BACKDROP_KEY = "modern_hero_full_screen_backdrop"

    /** One title a row offers: its [key] (lowercase type and the id as given), and the art the hero would show. */
    data class Candidate<T>(val item: T, val key: String, val placeholder: Boolean, val hasBackdrop: Boolean, val hasLogo: Boolean)

    /**
     * The Spotlight's titles from [rows] (each row's candidates, in Home's order): from the first
     * [SOURCE_ROWS] that hold any, without placeholders, repeats across rows or [watched] titles,
     * those with a backdrop and a logo first, then a backdrop, then the rest, each shuffled by
     * [day] (days since the epoch, local time) so the pick changes once a day and stays put
     * within one. None when fewer than [MIN_ITEMS] remain.
     */
    fun <T> pick(rows: List<List<Candidate<T>>>, watched: (T) -> Boolean, day: Long, count: Int = ITEM_COUNT): List<T> {
        val seen = HashSet<String>()
        val candidates = rows
            .filter { it.isNotEmpty() }
            .take(SOURCE_ROWS)
            .flatMap { it.take(ITEMS_PER_SOURCE_ROW) }
            .filter { !it.placeholder }
            .filter { seen.add(it.key) }
            .filterNot { watched(it.item) }
        val random = Random(day)
        val (featured, rest) = candidates.partition { it.hasBackdrop && it.hasLogo }
        val (withBackdrop, plain) = rest.partition { it.hasBackdrop }
        val picked = (featured.shuffled(random) + withBackdrop.shuffled(random) + plain.shuffled(random)).take(count)
        return if (picked.size < MIN_ITEMS) emptyList() else picked.map { it.item }
    }

    /** The hero above Home's rows, as the profile's synced layout settings have it (on unless turned off). */
    fun heroEnabled(settings: JsonObject): Boolean = flag(settings, HERO_KEY)

    /**
     * The hero's backdrop fills the whole screen behind the rows (on unless turned off); off, it
     * fills the hero's band only, as the Android TV's `modern_hero_full_screen_backdrop`.
     */
    fun fullScreenBackdrop(settings: JsonObject): Boolean = flag(settings, FULL_SCREEN_BACKDROP_KEY)

    private fun flag(settings: JsonObject, key: String): Boolean {
        val layout = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        val value = (layout?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        return value?.booleanOrNull ?: true
    }
}
