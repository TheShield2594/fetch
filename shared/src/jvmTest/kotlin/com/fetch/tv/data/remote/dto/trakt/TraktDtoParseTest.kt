package com.fetch.tv.data.remote.dto.trakt

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Trakt DTOs both apps read (#1446), parsed from answers in the shapes Trakt's API documents.
 * Moshi treats a missing field differently from kotlinx (the desktop's library before): a
 * non-null field without a default fails the whole answer, so each test leaves out what Trakt
 * may leave out and checks the parse still holds.
 */
class TraktDtoParseTest {
    private val moshi = Moshi.Builder().build()

    private inline fun <reified T> one(json: String): T = moshi.adapter(T::class.java).fromJson(json)!!

    private inline fun <reified T> list(json: String): List<T> =
        moshi.adapter<List<T>>(Types.newParameterizedType(List::class.java, T::class.java)).fromJson(json)!!

    @Test
    fun `device code`() {
        val dto = one<TraktDeviceCodeResponseDto>(
            """{"device_code":"d","user_code":"5055CC52","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}"""
        )
        assertEquals(TraktDeviceCodeResponseDto("d", "5055CC52", "https://trakt.tv/activate", 600, 5), dto)
    }

    @Test
    fun `token, with and without its type`() {
        val full = one<TraktTokenResponseDto>(
            """{"access_token":"a","token_type":"bearer","expires_in":7776000,"refresh_token":"r","scope":"public","created_at":1487889741}"""
        )
        assertEquals("bearer", full.tokenType)
        assertEquals(1_487_889_741L, full.createdAt)
        val untyped = one<TraktTokenResponseDto>("""{"access_token":"a","refresh_token":"r","expires_in":10,"created_at":5}""")
        assertEquals("bearer", untyped.tokenType)
        assertNull(untyped.scope)
    }

    @Test
    fun `user settings name the user`() {
        val dto = one<TraktUserSettingsResponseDto>("""{"user":{"username":"sean","private":false,"name":"Sean Rudford","ids":{"slug":"sean"}}}""")
        assertEquals("sean", dto.user?.username)
        assertEquals("Sean Rudford", dto.user?.name)
        assertNull(one<TraktUserSettingsResponseDto>("{}").user)
    }

    @Test
    fun `playback, a movie and an episode`() {
        val items = list<TraktPlaybackItemDto>(
            """[
              {"progress":10.5,"paused_at":"2015-01-25T22:01:32.000Z","id":13,"type":"movie",
               "movie":{"title":"Batman Begins","year":2005,"ids":{"trakt":1,"slug":"batman-begins-2005","imdb":"tt0372784","tmdb":272}}},
              {"progress":65.5,"paused_at":"2015-01-25T22:01:32.000Z","id":37,"type":"episode",
               "episode":{"season":0,"number":1,"title":"Good Cop Bad Cop","ids":{"trakt":1}},
               "show":{"title":"Breaking Bad","year":2008,"ids":{"imdb":"tt0903747"}}}
            ]"""
        )
        assertEquals("tt0372784", items[0].movie?.ids?.imdb)
        assertEquals(10.5f, items[0].progress)
        assertEquals(1, items[1].episode?.number)
        assertEquals("tt0903747", items[1].show?.ids?.imdb)
        assertNull(items[1].movie)
    }

    @Test
    fun `watched movies and shows`() {
        val movies = list<TraktWatchedMovieItemDto>(
            """[{"plays":4,"last_watched_at":"2014-10-11T17:00:54.000Z","last_updated_at":"2014-10-11T17:00:54.000Z","movie":{"title":"Batman Begins","year":2005,"ids":{"imdb":"tt0372784"}}}]"""
        )
        assertEquals("2014-10-11T17:00:54.000Z", movies.single().lastWatchedAt)
        val shows = list<TraktWatchedShowItemDto>(
            """[{"plays":56,"last_watched_at":"2014-10-11T17:00:54.000Z","show":{"title":"Breaking Bad","ids":{"imdb":"tt0903747"}},
                "seasons":[{"number":1,"episodes":[{"number":1,"plays":1,"last_watched_at":"2014-10-11T17:00:54.000Z"},{"number":2}]}]}]"""
        )
        val episodes = shows.single().seasons!!.single().episodes!!
        assertEquals(listOf(1, 2), episodes.map { it.number })
        assertNull(episodes[1].lastWatchedAt)
    }

    @Test
    fun `a list, found by search, with its owner and cover`() {
        val results = list<TraktSearchResultDto>(
            """[{"type":"list","score":1.0,"list":{"name":"Star Wars in machete order","description":"Next time you want…","privacy":"public",
                 "item_count":5,"ids":{"trakt":55,"slug":"star-wars-in-machete-order"},"user":{"username":"sean"},
                 "images":{"posters":["walter-r2.trakt.tv/images/lists/000/000/055/posters/medium/a.jpg"]}}}]"""
        )
        val summary = results.single().list!!
        assertEquals(55L, summary.ids?.trakt)
        assertEquals("sean", summary.user?.username)
        assertEquals(5, summary.itemCount)
        assertEquals(1, summary.images?.posters?.size)
        assertNull(one<TraktListSummaryDto>("""{"name":"Mine"}""").ids)
    }

    @Test
    fun `list items, ranked, with full media and images`() {
        val items = list<TraktListItemDto>(
            """[{"rank":1,"id":101,"listed_at":"2014-06-16T06:07:12.000Z","type":"movie",
                 "movie":{"title":"Star Wars: Episode IV","year":1977,"ids":{"trakt":12,"imdb":"tt0076759","tmdb":11},
                   "overview":"Princess Leia…","rating":8.2,"genres":["action"],"runtime":121,"released":"1977-05-25",
                   "images":{"poster":["walter-r2.trakt.tv/p.jpg"],"fanart":["walter-r2.trakt.tv/f.jpg"]}}},
                {"rank":2,"listed_at":"2014-06-17T06:52:03.000Z","type":"show",
                 "show":{"title":"The Walking Dead","ids":{"tmdb":1402},"first_aired":"2010-10-31T00:00:00.000Z"}}]"""
        )
        val movie = items[0].movie!!
        assertEquals(12, movie.ids?.trakt)
        assertEquals(8.2, movie.rating!!, 0.0)
        assertEquals(listOf("walter-r2.trakt.tv/p.jpg"), movie.images?.poster)
        assertEquals(1402, items[1].show?.ids?.tmdb)
        assertNull(items[1].show?.ids?.imdb)
        assertEquals("2010-10-31T00:00:00.000Z", items[1].show?.firstAired)
    }

    @Test
    fun `comments, with and without the optional flags`() {
        val comments = list<TraktCommentDto>(
            """[{"id":8,"comment":"Great show!","spoiler":false,"review":false,"parent_id":0,"created_at":"2011-03-25T22:35:17.000Z",
                 "likes":0,"user_stats":{"rating":8,"play_count":1,"completed_count":1},"user":{"username":"sean","name":"Sean Rudford","private":false}},
                {"id":9,"comment":"Bare"}]"""
        )
        assertEquals(8, comments[0].userStats?.rating)
        assertEquals("Sean Rudford", comments[0].user?.name)
        assertFalse(comments[0].spoiler!!)
        assertNull(comments[1].likes)
        assertNull(comments[1].user)
    }
}
