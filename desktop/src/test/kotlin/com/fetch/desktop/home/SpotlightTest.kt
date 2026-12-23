package com.fetch.desktop.home

import com.fetch.desktop.data.LibraryEntry
import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.domain.model.MetaPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotlightTest {
    private fun title(id: String, type: String = "movie", art: Boolean = false): MetaPreview =
        LibraryEntry(id = id, type = type, name = id, addedAt = 0).toPreview().copy(
            background = if (art) "https://art/$id" else null, logo = if (art) "https://logo/$id" else null
        )

    @Test
    fun `watched movies and finished shows are left out and art comes first`() {
        val progress = ProgressFile(
            watched = listOf("seen", "show:1:1"),
            caughtUp = listOf(CaughtUpShow(contentId = "done", contentType = "series", name = "Done", lastVideoId = "done:1:1", at = 1))
        )
        val rows = listOf(listOf(title("seen"), title("plain"), title("art", art = true)), listOf(title("done", "series"), title("show", "series")))
        val picked = spotlightTitles(rows, progress, day = 1).map { it.id }
        assertEquals(setOf("plain", "art", "show"), picked.toSet())
        assertEquals("art", picked.first())
    }

    @Test
    fun `a title watched under its IMDb id is left out`() {
        val progress = ProgressFile(
            watched = listOf("tt1"),
            caughtUp = listOf(CaughtUpShow(contentId = "tt2", contentType = "series", name = "Done", lastVideoId = "tt2:1:1", at = 1))
        )
        val rows = listOf(
            listOf(title("tmdb:1").copy(imdbId = "tt1"), title("tmdb:2", "series").copy(imdbId = "tt2"), title("a"), title("b"), title("c"))
        )
        assertEquals(setOf("a", "b", "c"), spotlightTitles(rows, progress, day = 1).map { it.id }.toSet())
    }

    @Test
    fun `an id both a movie and a show have appears once`() {
        val rows = listOf(listOf(title("tmdb:1"), title("a"), title("b")), listOf(title("tmdb:1", "series")))
        val picked = spotlightTitles(rows, ProgressFile(), day = 1).map { it.id }
        assertEquals(picked.distinct(), picked)
        assertEquals(3, picked.size)
    }

    @Test
    fun `too few titles make no row`() {
        assertTrue(spotlightTitles(listOf(listOf(title("a"), title("b"))), ProgressFile(), day = 1).isEmpty())
    }
}
