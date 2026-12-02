package com.fetch.tv.ui.screens.detail

import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerMediaKind
import com.fetch.tv.data.mediaserver.meta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerMoreLikeThisTest {
    private val serverId = ServerItemRef("c1", "42").encode()
    private val serverMeta = meta(serverId, ServerMediaKind.MOVIE, "Heat")

    @Test
    fun prefersTmdbThenImdbThenTvdb() {
        assertEquals("tmdb:949", ServerMoreLikeThis.lookupId(TrackingExternalIds(imdb = "tt0113277", tmdb = 949, tvdb = "1")))
        assertEquals("tt0113277", ServerMoreLikeThis.lookupId(TrackingExternalIds(imdb = "tt0113277", tvdb = "1")))
        assertEquals("tvdb:81189", ServerMoreLikeThis.lookupId(TrackingExternalIds(tvdb = "81189")))
    }

    @Test
    fun noUsableIdMeansNoLookup() {
        assertNull(ServerMoreLikeThis.lookupId(null))
        assertNull(ServerMoreLikeThis.lookupId(TrackingExternalIds()))
        assertNull(ServerMoreLikeThis.lookupId(TrackingExternalIds(imdb = "not-imdb", tmdb = 0, tvdb = "x1")))
        assertNull(ServerMoreLikeThis.lookupMeta(serverMeta, TrackingExternalIds(anidb = 5)))
    }

    @Test
    fun lookupMetaSwapsTheServerIdAndKeepsTheImdbId() {
        val lookup = ServerMoreLikeThis.lookupMeta(serverMeta, TrackingExternalIds(imdb = "tt0113277", tmdb = 949))!!
        assertEquals("tmdb:949", lookup.id)
        assertEquals("tt0113277", lookup.imdbId)
        assertEquals(serverMeta.type, lookup.type)
        assertEquals("Heat", lookup.name)
    }
}
