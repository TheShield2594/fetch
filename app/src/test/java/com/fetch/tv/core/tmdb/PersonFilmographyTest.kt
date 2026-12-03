package com.fetch.tv.core.tmdb

import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonFilmographyTest {
    private val today = LocalDate.of(2026, 12, 2)

    @Test
    fun selfRolesAreRecognisedInTheirUsualSpellings() {
        listOf("Self", "Himself", "Herself - Guest", "Self (archive footage)", "themselves", " Self ").forEach {
            assertTrue(it, PersonFilmography.isSelfRole(it))
        }
        listOf("Selfridge", "Neo", "Herself's Mother", null, "").forEach {
            assertFalse(it.toString(), PersonFilmography.isSelfRole(it))
        }
    }

    @Test
    fun talkShowsNewsAndSelfCastCreditsAreAppearances() {
        assertTrue(PersonFilmography.isAppearance(credit(1, genres = listOf(PersonFilmography.GENRE_TALK))))
        assertTrue(PersonFilmography.isAppearance(credit(2, genres = listOf(18, PersonFilmography.GENRE_NEWS))))
        assertTrue(PersonFilmography.isAppearance(credit(3, role = "Himself")))
        // A crew job named "Self…" is not someone playing themselves.
        assertFalse(PersonFilmography.isAppearance(credit(4, role = "Self", isCast = false)))
        assertFalse(PersonFilmography.isAppearance(credit(5, role = "Neo", genres = listOf(28))))
    }

    @Test
    fun appearancesAreLeftOutUnlessThatIsAllThereIs() {
        val role = credit(1, role = "Neo")
        val talk = credit(2, genres = listOf(PersonFilmography.GENRE_TALK))
        assertEquals(listOf(role), PersonFilmography.withoutAppearances(listOf(role, talk)))
        // A talk-show host keeps their show.
        assertEquals(listOf(talk), PersonFilmography.withoutAppearances(listOf(talk)))
    }

    @Test
    fun rolesForTheSameTitleAreJoinedAndMoviesAndShowsWithOneNumberStayApart() {
        val merged = PersonFilmography.mergeRoles(
            listOf(
                credit(7, role = "Director", isCast = false),
                credit(7, role = "Writer", isCast = false),
                credit(7, role = "Director", isCast = false),
                credit(7, role = "Creator", type = ContentType.SERIES, isCast = false)
            )
        )
        assertEquals(listOf("Director, Writer", "Creator"), merged.map { it.role })
    }

    @Test
    fun releasedNewestFirstThenUpcomingSoonestFirstThenUndated() {
        val old = credit(1, date = "1999-03-31")
        val recent = credit(2, date = "2024-05-01")
        val soon = credit(3, date = "2027-01-10")
        val later = credit(4, date = "2028-06-01")
        val undatedPopular = credit(5, date = null, popularity = 30.0)
        val undatedQuiet = credit(6, date = "", popularity = 1.0)
        val yearOnly = credit(7, date = "2010")

        val ordered = PersonFilmography.ordered(
            listOf(undatedQuiet, later, old, soon, undatedPopular, recent, yearOnly),
            today
        )

        assertEquals(listOf(2, 7, 1, 3, 4, 5, 6), ordered.map { it.preview.id.removePrefix("tmdb:").toInt() })
    }

    @Test
    fun knownForRanksByPopularityTimesVotesAndSkipsUnreleasedAndPosterless() {
        val cult = credit(1, date = "1999-03-31", popularity = 10.0, votes = 25_000) // 250k
        val trending = credit(2, date = "2026-11-01", popularity = 200.0, votes = 300) // 60k
        val classic = credit(3, date = "1972-03-14", popularity = 5.0, votes = 20_000) // 100k
        val upcoming = credit(4, date = "2027-05-01", popularity = 500.0, votes = 900)
        val posterless = credit(5, date = "2001-01-01", popularity = 50.0, votes = 50_000, poster = null)
        val unrated = credit(6, date = "2001-01-01", popularity = 90.0, votes = 0)

        val knownFor = PersonFilmography.knownFor(listOf(trending, upcoming, classic, posterless, cult, unrated), today, limit = 2)

        assertEquals(listOf("tmdb:1", "tmdb:3"), knownFor.map { it.preview.id })
    }

    @Test
    fun parsesFullDatesAndBareYears() {
        assertEquals(LocalDate.of(1999, 3, 31), PersonFilmography.parseDate("1999-03-31"))
        assertEquals(LocalDate.of(2010, 1, 1), PersonFilmography.parseDate("2010"))
        assertNull(PersonFilmography.parseDate(" "))
        assertNull(PersonFilmography.parseDate("soon"))
    }

    private fun credit(
        id: Int,
        role: String? = null,
        date: String? = "2000-01-01",
        popularity: Double = 1.0,
        votes: Int = 10,
        genres: List<Int> = emptyList(),
        type: ContentType = ContentType.MOVIE,
        isCast: Boolean = true,
        poster: String? = "https://image.tmdb.org/p/$id.jpg"
    ) = PersonCredit(
        preview = MetaPreview(
            id = "tmdb:$id",
            type = type,
            name = "Title $id",
            poster = poster,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = date?.take(4),
            imdbRating = null,
            genres = emptyList()
        ),
        role = role,
        date = date,
        popularity = popularity,
        voteCount = votes,
        genreIds = genres,
        isCast = isCast
    )
}
