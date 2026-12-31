package com.fetch.tv.ui.screens.profile

import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import org.junit.Assert.assertEquals
import org.junit.Test

class ParentalTitleOfTest {
    private val title = MetaPreview(
        id = "tt0111161",
        type = ContentType.MOVIE,
        name = "A film",
        poster = "https://posters.example/KEY456/tt0111161.jpg",
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        rawPosterUrl = "https://image.tmdb.org/t/p/w500/a.jpg"
    )

    @Test
    fun `a custom poster's address isn't kept with the title`() {
        assertEquals("https://image.tmdb.org/t/p/w500/a.jpg", parentalTitleOf(title).poster)
        assertEquals(title.poster, parentalTitleOf(title.copy(rawPosterUrl = null)).poster)
    }
}
