package com.fetch.tv.domain.settings

import java.text.Normalizer
import java.util.Locale

/**
 * One thing Settings search can list: a row as the app shows it. [titles] are the row's title as
 * shown and, on desktop, its English too; [places] are the names of its page, the page's rail
 * entry and its section; [keywords] come from the catalogue.
 */
class SettingsSearchCandidate<T>(
    val value: T,
    val titles: List<String>,
    val places: List<String> = emptyList(),
    val keywords: List<String> = emptyList()
)

/**
 * The one search both apps use (#899). Every word of the query must appear, ignoring case and
 * accents, in a candidate's title, page, section or keywords. Best first:
 * titles that start with the query, then titles that hold it, then titles with a word starting with
 * each query word, then titles holding every word, then keyword matches, then page or section
 * matches, each in the order given (page order). The same value is listed once.
 */
object SettingsSearchMatcher {
    /** At most this many results are listed; a query that matches more is too short to help. */
    const val MAX_RESULTS = 60

    private val MARKS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** [text] lowercased, without accents, and with punctuation as single spaces. */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(MARKS, "")
            .lowercase(Locale.ROOT)
            .replace(NON_WORD, " ")
            .trim()

    fun <T> search(query: String, candidates: List<SettingsSearchCandidate<T>>, limit: Int = MAX_RESULTS): List<T> {
        val needle = fold(query)
        val words = needle.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val seen = HashSet<T>()
        return candidates
            .asSequence()
            .filter { seen.add(it.value) }
            .mapNotNull { candidate -> rank(needle, words, candidate)?.let { it to candidate.value } }
            .sortedBy { it.first }
            .map { it.second }
            .take(limit)
            .toList()
    }

    /**
     * What to list: [query]'s matches, or with [changedOnly] only the changed ones, and then with
     * a blank query every changed candidate in page order.
     */
    fun <T> results(
        query: String,
        candidates: List<SettingsSearchCandidate<T>>,
        changedOnly: Boolean,
        isChanged: (T) -> Boolean,
        limit: Int = MAX_RESULTS
    ): List<T> = when {
        !changedOnly -> search(query, candidates, limit)
        query.isBlank() -> candidates.map { it.value }.distinct().filter(isChanged)
        else -> search(query, candidates.filter { isChanged(it.value) }, limit)
    }

    private fun <T> rank(needle: String, words: List<String>, candidate: SettingsSearchCandidate<T>): Int? {
        val titles = candidate.titles.map(::fold)
        val keywords = candidate.keywords.map(::fold)
        val places = candidate.places.map(::fold)
        val haystack = (titles + keywords + places).joinToString(" | ")
        if (words.any { it !in haystack }) return null
        val titleWords = titles.map { title -> title.split(' ') }
        return when {
            titles.any { it.startsWith(needle) } -> 0
            titles.any { needle in it } -> 1
            titleWords.any { tw -> words.all { word -> tw.any { it.startsWith(word) } } } -> 2
            titles.any { title -> words.all { it in title } } -> 3
            keywords.any { keyword -> words.any { it in keyword } } -> 4
            else -> 5
        }
    }
}
