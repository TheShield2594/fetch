package com.fetch.tv.core.tmdb

import com.fetch.tv.domain.model.MetaPreview
import java.time.LocalDate

/**
 * One title in a person's TMDB credits, before it becomes a card on their page (#656): the card,
 * the role they had, and what ordering and "Known for" need.
 */
internal data class PersonCredit(
    val preview: MetaPreview,
    /** The character played, or the job for a crew credit; null when TMDB has none. */
    val role: String?,
    /** Release or first-air date, "yyyy-MM-dd" (or just a year); null when unannounced. */
    val date: String?,
    val popularity: Double,
    val voteCount: Int,
    val genreIds: List<Int>,
    /** True for a cast credit, where [role] is a character that can be "Self". */
    val isCast: Boolean
)

/**
 * The pure rules of a person's page (#656): which credits to leave out, how to order the Movies
 * and TV rows, and what goes in "Known for".
 */
internal object PersonFilmography {
    /** TMDB's TV genres for talk shows and news, where an actor turns up as a guest. */
    const val GENRE_TALK = 10767
    const val GENRE_NEWS = 10763
    const val KNOWN_FOR_LIMIT = 20

    // "Self", "Himself", "Herself - Guest", "Self (archive footage)", "Themselves"… but not a
    // character such as "Herself's Mother".
    private val selfRole = Regex("""^(self|himself|herself|themselves|themself)\s*($|[-–—(:/,])""", RegexOption.IGNORE_CASE)

    fun isSelfRole(role: String?): Boolean = role != null && selfRole.containsMatchIn(role.trim())

    /** A guest spot on a talk or news show, or an appearance as themselves, rather than a role. */
    fun isAppearance(credit: PersonCredit): Boolean =
        GENRE_TALK in credit.genreIds ||
            GENRE_NEWS in credit.genreIds ||
            (credit.isCast && isSelfRole(credit.role))

    /**
     * [credits] without appearances. A person whose credits are all appearances (a talk-show host,
     * a news anchor) keeps them all: their own show is what they are known for.
     */
    fun withoutAppearances(credits: List<PersonCredit>): List<PersonCredit> {
        val roles = credits.filterNot(::isAppearance)
        return roles.ifEmpty { credits }
    }

    /**
     * One credit per title, its roles joined ("Director, Writer"), in the order of first sight.
     * Two credits are the same title when their type and id are the same.
     */
    fun mergeRoles(credits: List<PersonCredit>): List<PersonCredit> {
        val byKey = LinkedHashMap<String, PersonCredit>()
        val roles = HashMap<String, LinkedHashSet<String>>()
        credits.forEach { credit ->
            val key = creditKey(credit.preview)
            byKey.putIfAbsent(key, credit)
            credit.role?.trim()?.takeIf { it.isNotEmpty() }?.let { roles.getOrPut(key) { LinkedHashSet() }.add(it) }
        }
        return byKey.map { (key, credit) ->
            credit.copy(role = roles[key]?.joinToString(", "))
        }
    }

    /**
     * Released titles newest first, then announced ones soonest first, then those with no date at
     * all. Unreleased and undated titles used to lead the row (#656), ahead of the work a person
     * is known for.
     */
    fun ordered(credits: List<PersonCredit>, today: LocalDate): List<PersonCredit> {
        val dated = credits.map { it to parseDate(it.date) }
        val released = dated.filter { (_, date) -> date != null && !date.isAfter(today) }
            .sortedByDescending { (_, date) -> date }
        val upcoming = dated.filter { (_, date) -> date != null && date.isAfter(today) }
            .sortedBy { (_, date) -> date }
        val undated = dated.filter { (_, date) -> date == null }
            .sortedByDescending { (credit, _) -> credit.popularity }
        return (released + upcoming + undated).map { it.first }
    }

    /**
     * The person's best-known titles, by popularity times vote count: popularity alone favours
     * whatever is trending this week, votes alone favour old films, and the product favours the
     * titles many people both know and have rated. Only released titles with a poster, since the
     * row is a showcase.
     */
    fun knownFor(credits: List<PersonCredit>, today: LocalDate, limit: Int = KNOWN_FOR_LIMIT): List<PersonCredit> =
        credits
            .filter { credit ->
                !credit.preview.poster.isNullOrBlank() &&
                    parseDate(credit.date)?.isAfter(today) == false &&
                    credit.voteCount > 0
            }
            .sortedByDescending(::knownForScore)
            .take(limit)

    fun knownForScore(credit: PersonCredit): Double = credit.popularity.coerceAtLeast(0.0) * credit.voteCount.coerceAtLeast(0)

    /** Movies and shows can share a TMDB number, so a credit is keyed by its type as well. */
    fun creditKey(preview: MetaPreview): String = "${preview.apiType}:${preview.id}"

    /** A full date, or a bare year as its 1 January; null when blank or unreadable. */
    fun parseDate(value: String?): LocalDate? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { LocalDate.parse(text.take(10)) }.getOrNull()
            ?: text.take(4).toIntOrNull()?.takeIf { it in 1800..9999 }?.let { LocalDate.of(it, 1, 1) }
    }
}
