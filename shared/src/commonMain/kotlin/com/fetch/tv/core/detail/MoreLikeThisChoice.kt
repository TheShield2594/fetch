package com.fetch.tv.core.detail

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Where a title page's More like this comes from, as the Android TV's `MetaDetailsViewModel`
 * picks it: the profile's synced choice (`trakt_settings.more_like_this_source`, Trakt unless
 * changed), Simkl or Trakt only while that service can answer, else TMDB's recommendations when
 * the profile uses them, else none.
 */
object MoreLikeThisChoice {
    enum class Source { TRAKT, TMDB, SIMKL, NONE }

    const val FEATURE = "trakt_settings"
    const val KEY = "more_like_this_source"

    /** The profile's synced choice; Trakt when it has none (or one this app doesn't know). */
    fun preference(settings: JsonObject): Source {
        val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        val value = ((feature?.get(KEY) as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull
        return when (value?.uppercase()) {
            "TMDB" -> Source.TMDB
            "SIMKL" -> Source.SIMKL
            else -> Source.TRAKT
        }
    }

    /** The source to ask: [preferred] when it can answer, else TMDB when [tmdbOn], else none. */
    fun pick(preferred: Source, traktReady: Boolean, simklReady: Boolean, tmdbOn: Boolean): Source = when {
        preferred == Source.SIMKL && simklReady -> Source.SIMKL
        preferred == Source.TRAKT && traktReady -> Source.TRAKT
        tmdbOn -> Source.TMDB
        else -> Source.NONE
    }
}
