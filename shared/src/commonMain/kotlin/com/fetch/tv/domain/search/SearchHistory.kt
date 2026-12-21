package com.fetch.tv.domain.search

/**
 * A profile's recent searches, newest first, as the Android TV's `SearchHistoryDataStore` keeps
 * them: each once (case aside), at most [MAX] of them, and a query that is a longer form of an
 * earlier one ("fri" then "frieren") replaces it, since live search remembers each pause.
 */
object SearchHistory {
    const val MAX = 8

    /** Two characters at least, as Search's own minimum (`MIN_SEARCH_QUERY_LENGTH`). */
    const val MIN_QUERY_LENGTH = 2

    /** [current] with [query] put first. */
    fun add(current: List<String>, query: String, max: Int = MAX): List<String> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return normalize(current)
        return buildList {
            add(normalized)
            addAll(
                normalize(current).filterNot { existing ->
                    existing.equals(normalized, ignoreCase = true) ||
                        // Live search saves each query the user pauses on, and on a remote every
                        // prefix of a word is one of those: keep only the one landed on.
                        normalized.startsWith(existing, ignoreCase = true)
                }
            )
        }.take(max.coerceAtLeast(1))
    }

    /** [current] without [query] (case aside). */
    fun remove(current: List<String>, query: String): List<String> {
        val normalized = query.trim()
        return normalize(current).filterNot { it.equals(normalized, ignoreCase = true) }
    }

    /** Trimmed, without blanks, each once (case aside), first kept. */
    fun normalize(items: List<String>): List<String> {
        val seen = HashSet<String>()
        return items.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it.lowercase()) }
    }
}

/**
 * The completions under Search's field, as the Android TV's `SearchViewModel` ranks them: titles
 * from the first searchable addon's catalogs that match what is typed, best match first, at most
 * [MAX].
 */
object SearchSuggestions {
    const val MAX = 8

    private val WORD_SEPARATOR = Regex("[^\\p{L}\\p{N}]+")

    /**
     * Match rank for [title], lower being better, or null when it doesn't match [query]: 0 the
     * same, 1 starts with it, 2 contains it, 3 each word of a query of two words or more starts a
     * different word of the title ("wolf wall" for "The Wolf of Wall Street").
     */
    fun rank(title: String, query: String): Int? {
        val titleLower = title.lowercase()
        val queryLower = query.trim().lowercase()
        if (queryLower.isEmpty()) return null
        if (titleLower == queryLower) return 0
        if (titleLower.startsWith(queryLower)) return 1
        if (titleLower.contains(queryLower)) return 2
        val queryWords = queryLower.split(WORD_SEPARATOR).filter { it.isNotEmpty() }
        if (queryWords.size < 2) return null
        val unmatched = titleLower.split(WORD_SEPARATOR).filterTo(mutableListOf()) { it.isNotEmpty() }
        val everyWord = queryWords.all { word ->
            val index = unmatched.indexOfFirst { it.startsWith(word) }
            if (index >= 0) unmatched.removeAt(index)
            index >= 0
        }
        return if (everyWord) 3 else null
    }

    /**
     * [names] that match [query], best first, at most [max]. Titles of the same rank keep the
     * order of [names], the addon's own relevance order (alphabetical put five titles ahead of
     * "Jurassic Park" for "juras").
     */
    fun ranked(names: Collection<String>, query: String, max: Int = MAX): List<String> =
        names.mapNotNull { name -> rank(name, query)?.let { name to it } }
            .sortedBy { it.second }
            .map { it.first }
            .distinct()
            .take(max)

    /**
     * Every catalog's titles taken one position at a time (each one's first, then each one's
     * second...), in catalog order, once each: each catalog's best matches lead, whichever answered first.
     */
    fun interleaved(namesByCatalog: List<List<String>>): List<String> {
        val merged = LinkedHashSet<String>()
        for (position in 0 until (namesByCatalog.maxOfOrNull { it.size } ?: 0)) {
            namesByCatalog.forEach { names -> names.getOrNull(position)?.let(merged::add) }
        }
        return merged.toList()
    }
}
