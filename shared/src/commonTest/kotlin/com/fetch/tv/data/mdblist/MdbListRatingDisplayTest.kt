package com.fetch.tv.data.mdblist

import com.fetch.tv.domain.model.MDBListSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MdbListRatingDisplayTest {

    private fun settings(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun syncedSettingsKeepTheTvsDefaultsForWhatTheyLack() {
        assertEquals(MDBListSettings(), mdbListSettingsFromSynced(settings("{}")))
        val read = mdbListSettingsFromSynced(
            settings(
                """{"features":{"mdblist_settings":{"mdblist_enabled":{"value":true},"mdblist_show_imdb":{"value":false},
                   "mdblist_rating_order":{"value":" tomatoes, ,mal"},"mdblist_show_mal":{"value":"yes"}}}}"""
            ),
            apiKey = "k"
        )
        assertTrue(read.enabled)
        assertFalse(read.showImdb)
        // Not a boolean: the default.
        assertTrue(read.showMal)
        assertEquals(listOf("tomatoes", "mal"), read.ratingOrder)
        assertEquals("k", read.apiKey)
        // An empty order keeps the default one.
        assertEquals(
            MDBListSettings.DEFAULT_RATING_ORDER,
            mdbListSettingsFromSynced(settings("""{"features":{"mdblist_settings":{"mdblist_rating_order":{"value":" , "}}}}""")).ratingOrder
        )
    }

    @Test
    fun valuesAreWrittenAsTheTvWritesThem() {
        assertEquals("92%", formatMdbListRating("tomatoes", 92.0))
        assertEquals("88.5%", formatMdbListRating("audience", 88.5))
        assertEquals("8.0", formatMdbListRating("imdb", 8.0))
        assertEquals("4.1", formatMdbListRating("letterboxd", 4.06))
        assertEquals("71", formatMdbListRating("metacritic", 71.0))
        assertEquals("Rotten Tomatoes", mdbListProviderLabel("tomatoes"))
    }
}
