package com.fetch.tv.data.parental

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One line of the content advisory shown as playback starts ("Violence · Moderate"). */
data class ParentalWarning(val label: String, val severity: String)

/**
 * The parental guide the TV shows as playback starts (`ParentalGuideRepository` there): IMDb's
 * parents guide through the same API, one severity per category, the most-voted one unless
 * "none" had as many votes. Reading it is the caller's; this builds the address and reads the
 * answer, for every client.
 */
object ParentalGuide {
    const val DEFAULT_URL = "https://api.tiffara.com/"

    /** How long the advisory stays up as playback starts, as on the Android TV. */
    const val SHOW_MS = 5_000L

    /** Where [imdbId]'s guide is; null for an id that isn't IMDb's. */
    fun url(imdbId: String, baseUrl: String = DEFAULT_URL): String? {
        if (!imdbId.startsWith("tt") || imdbId.any { !it.isLetterOrDigit() }) return null
        return baseUrl.trimEnd('/') + "/titles/" + imdbId + "/parentsGuide"
    }

    @Serializable
    private data class Breakdown(val severityLevel: String = "", val voteCount: Int = 0)

    @Serializable
    private data class Category(val category: String = "", val severityBreakdowns: List<Breakdown>? = null)

    @Serializable
    private data class Response(val parentsGuide: List<Category>? = null)

    private val json = Json { ignoreUnknownKeys = true }

    /** IMDb's categories, in the TV's order, with its labels. */
    private val CATEGORIES = listOf(
        "SEXUAL_CONTENT" to "Nudity",
        "VIOLENCE" to "Violence",
        "PROFANITY" to "Profanity",
        "ALCOHOL_DRUGS" to "Alcohol/Drugs",
        "FRIGHTENING_INTENSE_SCENES" to "Frightening",
    )

    private val SEVERITY_ORDER = mapOf("severe" to 0, "moderate" to 1, "mild" to 2)

    /**
     * The warnings in the API's answer, worst first, at most five; empty when the title has none,
     * null when the answer can't be read (so a caller doesn't keep it as the title's guide).
     */
    fun parse(body: String): List<ParentalWarning>? {
        val parsed = runCatching { json.decodeFromString(Response.serializer(), body) }.getOrNull() ?: return null
        val byCategory = parsed.parentsGuide.orEmpty().associateBy { it.category.uppercase() }
        return warningsOf(CATEGORIES.mapNotNull { (key, label) -> severity(byCategory[key])?.let { label to it } })
    }

    private fun severity(category: Category?): String? {
        val breakdowns = category?.severityBreakdowns ?: return null
        val dominant = breakdowns.filter { !it.severityLevel.equals("none", ignoreCase = true) }.maxByOrNull { it.voteCount } ?: return null
        val none = breakdowns.firstOrNull { it.severityLevel.equals("none", ignoreCase = true) }?.voteCount ?: 0
        if (dominant.voteCount <= none) return null
        return dominant.severityLevel.lowercase()
    }

    /** (label, severity) pairs as the overlay lists them: worst first, at most five, severities capitalised. */
    fun warningsOf(entries: List<Pair<String, String>>): List<ParentalWarning> =
        entries.sortedBy { SEVERITY_ORDER[it.second.lowercase()] ?: 3 }
            .map { (label, severity) -> ParentalWarning(label, severity.replaceFirstChar { it.uppercase() }) }
            .take(5)

    /** The overlay's lines: the rating first ("Rated", "R"), then the guide. */
    fun lines(rating: String?, warnings: List<ParentalWarning>): List<ParentalWarning> =
        listOfNotNull(rating?.takeIf { it.isNotBlank() }?.let { ParentalWarning("Rated", it) }) + warnings
}
