package com.fetch.tv.data.tmdb

import kotlinx.datetime.LocalDate

/**
 * The rules of a person's page, as the Android TV's `PersonFilmography` (#656) has them: which
 * credits to leave out, how the Movies and TV rows are ordered, and what goes in "Known for".
 */
object PersonFilmography {
    /** TMDB's TV genres for talk shows and news, where an actor turns up as a guest. */
    const val GENRE_TALK = 10767
    const val GENRE_NEWS = 10763
    const val KNOWN_FOR_LIMIT = 20

    /** A person's page rows: [movies] and [shows] in order, and their best-known titles. */
    class Rows(val movies: List<TmdbCredit>, val shows: List<TmdbCredit>, val knownFor: List<TmdbCredit>)

    // "Self", "Himself", "Herself - Guest", "Self (archive footage)", "Themselves"... but not a
    // character such as "Herself's Mother".
    private val selfRole = Regex("""^(self|himself|herself|themselves|themself)\s*($|[-–—(:/,])""", RegexOption.IGNORE_CASE)

    /** Their crew work first for anyone known for something other than acting (a director, a writer). */
    fun prefersCrew(knownForDepartment: String?): Boolean {
        val department = knownForDepartment?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        return department != "acting" && department != "actors"
    }

    fun isSelfRole(role: String?): Boolean = role != null && selfRole.containsMatchIn(role.trim())

    private class Credit(val credit: TmdbCredit, val genreIds: List<Int>, val isCast: Boolean)

    private fun isAppearance(credit: Credit): Boolean =
        GENRE_TALK in credit.genreIds || GENRE_NEWS in credit.genreIds || (credit.isCast && isSelfRole(credit.credit.role))

    /** Without appearances, unless that is all there is (a talk-show host's own show). */
    private fun withoutAppearances(credits: List<Credit>): List<Credit> = credits.filterNot(::isAppearance).ifEmpty { credits }

    /** One credit per title, its roles joined ("Director, Writer"), in the order first seen. */
    private fun mergeRoles(credits: List<Credit>): List<TmdbCredit> {
        val byKey = LinkedHashMap<String, TmdbCredit>()
        val roles = HashMap<String, LinkedHashSet<String>>()
        credits.forEach { (credit) ->
            val key = "${credit.type}:${credit.id}"
            if (key !in byKey) byKey[key] = credit
            credit.role?.trim()?.takeIf { it.isNotEmpty() }?.let { roles.getOrPut(key) { LinkedHashSet() }.add(it) }
        }
        return byKey.map { (key, credit) -> credit.copy(role = roles[key]?.joinToString(", ")) }
    }

    private operator fun Credit.component1() = credit

    internal fun rows(response: CreditsResponse, preferCrew: Boolean, today: LocalDate): Rows {
        fun mapped(list: List<CreditResponse>, isCast: Boolean) =
            list.filter { it.mediaType == "movie" || it.mediaType == "tv" }
                .map { Credit(TmdbPeople.toCredit(it), it.genreIds, isCast) }
        val cast = withoutAppearances(mapped(response.cast, isCast = true))
        val crew = withoutAppearances(mapped(response.crew, isCast = false))
        fun choose(type: String): List<TmdbCredit> {
            val acted = mergeRoles(cast.filter { it.credit.type == type })
            val worked = mergeRoles(crew.filter { it.credit.type == type })
            return when {
                preferCrew && worked.isNotEmpty() -> worked
                acted.isNotEmpty() -> acted
                else -> worked
            }
        }
        val movies = ordered(choose("movie"), today)
        val shows = ordered(choose("series"), today)
        return Rows(movies, shows, knownFor(movies + shows, today))
    }

    /** Released titles newest first, then announced ones soonest first, then undated ones by popularity. */
    fun ordered(credits: List<TmdbCredit>, today: LocalDate): List<TmdbCredit> {
        val dated = credits.map { it to parseDate(it.date) }
        val released = dated.filter { (_, date) -> date != null && date <= today }.sortedByDescending { it.second }
        val upcoming = dated.filter { (_, date) -> date != null && date > today }.sortedBy { it.second }
        val undated = dated.filter { it.second == null }.sortedByDescending { it.first.popularity }
        return (released + upcoming + undated).map { it.first }
    }

    /**
     * Their best-known titles, by popularity times vote count (popularity alone favours what is
     * trending this week, votes alone old films): released titles with a poster only.
     */
    fun knownFor(credits: List<TmdbCredit>, today: LocalDate, limit: Int = KNOWN_FOR_LIMIT): List<TmdbCredit> =
        credits
            .filter { !it.poster.isNullOrBlank() && it.voteCount > 0 && parseDate(it.date)?.let { date -> date <= today } == true }
            .sortedByDescending { it.popularity.coerceAtLeast(0.0) * it.voteCount.coerceAtLeast(0) }
            .take(limit)

    /** A full date, or a bare year as its 1 January; null when blank or unreadable. */
    fun parseDate(value: String?): LocalDate? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { LocalDate.parse(text.take(10)) }.getOrNull()
            ?: text.take(4).toIntOrNull()?.takeIf { it in 1800..9999 }?.let { LocalDate(it, 1, 1) }
    }

    /**
     * Their age in whole years: at [deathday] when they have died, else on [today]; null when
     * [birthday] isn't a full date. The Android TV's "age 47".
     */
    fun age(birthday: String?, deathday: String?, today: LocalDate): Int? {
        val born = birthday?.trim()?.takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() } ?: return null
        val until = deathday?.trim()?.takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() } ?: today
        var years = until.year - born.year
        if (until.monthNumber < born.monthNumber || (until.monthNumber == born.monthNumber && until.dayOfMonth < born.dayOfMonth)) years--
        return years.takeIf { it >= 0 }
    }
}
