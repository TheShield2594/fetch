package com.fetch.tv.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SyncedHomeRowPinsTest {
    private val none = JsonObject(emptyMap())

    @Test
    fun pinsAreAJsonArrayInAString() {
        val one = SyncedHomeRowPins.withToggled(none, "a_movie_top")
        assertEquals(
            Json.parseToJsonElement("""{"features":{"layout_settings":{"pinned_home_catalog_keys":{"type":"string","value":"[\"a_movie_top\"]"}}}}"""),
            one
        )
        val two = SyncedHomeRowPins.withToggled(one, "collection_x")
        assertEquals(listOf("a_movie_top", "collection_x"), SyncedHomeRowPins.from(two))
        assertEquals(listOf("collection_x"), SyncedHomeRowPins.from(SyncedHomeRowPins.withToggled(two, "a_movie_top")))
        assertFalse(SyncedHomeRowPins.KEY in SyncedHomeRowPins.withToggled(one, "a_movie_top")["features"]!!.jsonObject["layout_settings"]!!.jsonObject)
    }

    @Test
    fun whatIsNotAKeyIsLeftOut() {
        fun stored(value: String) = Json.parseToJsonElement("""{"features":{"layout_settings":{"pinned_home_catalog_keys":{"type":"string","value":"$value"}}}}""").jsonObject
        assertEquals(listOf("a", "b"), SyncedHomeRowPins.from(stored("[\\\" a \\\",3,\\\"\\\",\\\"b\\\",\\\"a\\\"]")))
        assertEquals(emptyList(), SyncedHomeRowPins.from(stored("nonsense")))
        assertEquals(emptyList(), SyncedHomeRowPins.from(none))
    }

    @Test
    fun aPinMovesPastTheNextOneHereAndAPinWhoseRowIsGoneSurvives() {
        val pins = SyncedHomeRowPins.with(none, listOf("a", "gone", "b"))
        assertEquals(listOf("b", "gone", "a"), SyncedHomeRowPins.from(SyncedHomeRowPins.withMoved(pins, "a", 1, listOf("a", "b"))))
        assertEquals(pins, SyncedHomeRowPins.withMoved(pins, "a", -1, listOf("a", "b")))
    }
}
