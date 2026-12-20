package com.fetch.desktop.playback

import com.fetch.tv.data.parental.ParentalGuide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/** One line of the content warnings shown as playback starts ("Violence · Moderate"). */
typealias ParentalWarning = com.fetch.tv.data.parental.ParentalWarning

/**
 * The parental guide the TV shows when playback starts (`ParentalGuideRepository` there): IMDb's
 * parents guide through the same API, read by the shared [ParentalGuide] (as on the Apple TV).
 * The rating the desktop already knows leads, as "Rated R".
 */
class ParentalGuideClient(
    private val http: OkHttpClient,
    private val baseUrl: String = DEFAULT_URL
) {
    private val cache = ConcurrentHashMap<String, List<ParentalWarning>>()

    /** The warnings for [imdbId], worst first, at most five; empty when there are none or the API can't be reached. */
    suspend fun warnings(imdbId: String): List<ParentalWarning> {
        if (!imdbId.startsWith("tt")) return emptyList()
        cache[imdbId]?.let { return it }
        val body = withContext(Dispatchers.IO) {
            try {
                val url = (baseUrl.trimEnd('/') + "/titles/").toHttpUrl().newBuilder()
                    .addPathSegment(imdbId).addPathSegment("parentsGuide").build()
                http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return emptyList()
        val warnings = ParentalGuide.parse(body) ?: return emptyList()
        cache[imdbId] = warnings
        return warnings
    }

    companion object {
        const val DEFAULT_URL = ParentalGuide.DEFAULT_URL

        /** (label, severity) pairs as the overlay lists them: worst first, at most five, severities capitalised. */
        fun warningsOf(entries: List<Pair<String, String>>): List<ParentalWarning> = ParentalGuide.warningsOf(entries)

        /** The overlay's lines: the rating first ("Rated", "R"), then the guide. */
        fun lines(rating: String?, warnings: List<ParentalWarning>): List<ParentalWarning> = ParentalGuide.lines(rating, warnings)
    }
}
