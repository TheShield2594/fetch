package com.fetch.tv.core.detail

import com.fetch.tv.core.detail.MoreLikeThisChoice.Source
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class MoreLikeThisChoiceTest {
    private fun settings(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun choice(value: String) =
        settings("""{"features":{"trakt_settings":{"more_like_this_source":{"value":"$value"}}}}""")

    @Test
    fun `the synced choice is read and Trakt is the default`() {
        assertEquals(Source.TRAKT, MoreLikeThisChoice.preference(settings("{}")))
        assertEquals(Source.TMDB, MoreLikeThisChoice.preference(choice("TMDB")))
        assertEquals(Source.SIMKL, MoreLikeThisChoice.preference(choice("SIMKL")))
        assertEquals(Source.TRAKT, MoreLikeThisChoice.preference(choice("SOMETHING_NEW")))
    }

    @Test
    fun `a service that can't answer falls back to TMDB when the profile uses it`() {
        assertEquals(Source.SIMKL, MoreLikeThisChoice.pick(Source.SIMKL, traktReady = true, simklReady = true, tmdbOn = true))
        assertEquals(Source.TMDB, MoreLikeThisChoice.pick(Source.SIMKL, traktReady = true, simklReady = false, tmdbOn = true))
        assertEquals(Source.TRAKT, MoreLikeThisChoice.pick(Source.TRAKT, traktReady = true, simklReady = false, tmdbOn = true))
        assertEquals(Source.NONE, MoreLikeThisChoice.pick(Source.TRAKT, traktReady = false, simklReady = false, tmdbOn = false))
        assertEquals(Source.TMDB, MoreLikeThisChoice.pick(Source.TMDB, traktReady = true, simklReady = true, tmdbOn = true))
        assertEquals(Source.NONE, MoreLikeThisChoice.pick(Source.TMDB, traktReady = true, simklReady = true, tmdbOn = false))
    }
}
