package com.fetch.tv.data.mediaserver.mediabrowser

import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.data.mediaserver.ServerConnection
import com.fetch.tv.data.mediaserver.ServerEpisode
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerIndexEntry
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerLibrary
import com.fetch.tv.data.mediaserver.ServerMediaKind
import com.fetch.tv.data.mediaserver.ServerPlayMethod
import com.fetch.tv.data.mediaserver.ServerPlaybackRequest
import com.fetch.tv.data.mediaserver.ServerPlaybackTarget
import com.fetch.tv.data.mediaserver.ServerPlayerCapabilities
import com.fetch.tv.data.mediaserver.ServerSeekThumbnails
import com.fetch.tv.data.mediaserver.ServerSession
import com.fetch.tv.data.mediaserver.emby.EmbyProvider
import com.fetch.tv.data.mediaserver.jellyfin.JellyfinProvider
import com.fetch.tv.domain.model.FilterRowFilters
import com.fetch.tv.domain.model.FilterRowSort
import com.fetch.tv.domain.model.WatchedFilter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parts of [MediaBrowserProvider] the request and playback tests don't reach (#580): sign-in
 * replies that leave something out, sign-out, filtered and collection pages, genres, the
 * external-id index, finding one episode of a show, seek thumbnails and ending a transcode.
 */
class MediaBrowserProviderTest {
    private val movies = ServerLibrary("lib1", "Movies", ServerMediaKind.MOVIE)
    private val shows = ServerLibrary("lib2", "Shows", ServerMediaKind.SERIES)
    private val boxSets = ServerLibrary("lib3", "Collections", ServerMediaKind.COLLECTION)

    private val session = ServerSession(
        connection = ServerConnection(
            id = "cabc",
            providerId = "jellyfin",
            name = "Home",
            address = "https://media.example.com/jellyfin",
            remoteServerId = "s1",
            remoteUserId = "u1",
            userName = "viewer",
            credentialRef = "k1",
            libraries = listOf(movies)
        ),
        token = "secret"
    )

    // ─── Sign-in ───

    private suspend fun signIn(auth: String, info: String = """{"ServerName": "Den", "Version": "10.10.7", "Id": "info-id"}""") =
        runCatching {
            val http = TestHttp { request -> if (request.url.encodedPath.endsWith("/System/Info/Public")) info else auth }
            JellyfinProvider(http.client, testIdentity).signIn("http://den.local:8096", "viewer", "pw")
        }

    @Test
    fun aSignInReplyWithoutAUserOrTokenNeedsCredentials() = runTest {
        listOf(
            """{"AccessToken": "tok", "ServerId": "srv"}""",
            """{"User": {"Id": "u1", "Name": "Viewer"}, "ServerId": "srv"}""",
            """{"User": {"Id": "u1", "Name": "Viewer"}, "AccessToken": " ", "ServerId": "srv"}"""
        ).forEach { auth ->
            assertEquals(auth, ServerFailure.AUTH_REQUIRED, (signIn(auth).exceptionOrNull() as ServerException).failure)
        }
    }

    @Test
    fun aSignInFallsBackToThePublicInfoForWhatTheReplyLeavesOut() = runTest {
        val auth = """{"User": {"Id": "u1"}, "AccessToken": "tok"}"""
        val signIn = signIn(auth, info = """{"Version": "10.10.7", "Id": "info-id"}""").getOrThrow()
        assertEquals("info-id", signIn.serverId)
        // No server name: the host stands in; no user name: the one typed.
        assertEquals("den.local", signIn.serverName)
        assertEquals("viewer", signIn.userName)

        val noId = signIn(auth, info = """{"ServerName": "Den", "Version": "10.10.7"}""")
        assertEquals(ServerFailure.FAILED, (noId.exceptionOrNull() as ServerException).failure)
    }

    @Test
    fun anAddressThatIsNotAServerFailsBeforeAnyRequest() = runTest {
        val http = TestHttp()
        val error = runCatching { JellyfinProvider(http.client, testIdentity).signIn("not a url", "viewer", "pw") }
        assertEquals(ServerFailure.NOT_FOUND, (error.exceptionOrNull() as ServerException).failure)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun signingOutEndsTheSessionOnTheServer() = runTest {
        val http = TestHttp { "" }
        JellyfinProvider(http.client, testIdentity).signOut(session)
        val request = http.requests.single()
        assertEquals("POST https://media.example.com/jellyfin/Sessions/Logout", "${request.method} ${request.url}")
        assertTrue(request.header("Authorization").orEmpty().endsWith("Token=\"secret\""))
    }

    // ─── Library pages ───

    @Test
    fun filterRowsBecomeServerQueries() = runTest {
        val http = TestHttp { """{"Items": [{"Id": "m1", "Name": "Heat", "Type": "Movie"}], "TotalRecordCount": 42}""" }
        val jellyfin = JellyfinProvider(http.client, testIdentity)
        val filters = FilterRowFilters(
            genre = "Crime, Drama",
            yearFrom = 1990,
            yearTo = 1999,
            watched = WatchedFilter.UNWATCHED,
            minRating = 7.5,
            sort = FilterRowSort.RATING,
            descending = false
        )

        val page = jellyfin.filteredLibraryPage(session, movies, filters, start = 20, limit = 10)

        assertEquals(listOf("Heat"), page.items.map { it.preview.name })
        assertEquals(42, page.totalCount)
        val query = http.requests.single().query()
        assertEquals("lib1", query["parentId"])
        assertEquals("u1", query["userId"])
        assertEquals("true", query["recursive"])
        assertEquals("Movie", query["includeItemTypes"])
        assertEquals("Crime, Drama", query["genres"])
        assertEquals("1990-01-01T00:00:00Z", query["minPremiereDate"])
        assertEquals("1999-12-31T23:59:59Z", query["maxPremiereDate"])
        assertEquals("false", query["isPlayed"])
        assertEquals("7.5", query["minCommunityRating"])
        assertEquals("CommunityRating,SortName", query["sortBy"])
        assertEquals("Ascending", query["sortOrder"])
        assertEquals("20", query["startIndex"])
        assertEquals("10", query["limit"])
        assertEquals("true", query["enableTotalRecordCount"])
    }

    @Test
    fun everySortAndWatchedChoiceHasAQuery() = runTest {
        val http = TestHttp { """{"Items": []}""" }
        val jellyfin = JellyfinProvider(http.client, testIdentity)
        val sorts = mapOf(
            FilterRowSort.DATE_ADDED to "DateCreated,SortName",
            FilterRowSort.TITLE to "SortName",
            FilterRowSort.RELEASE_DATE to "PremiereDate,ProductionYear,SortName",
            FilterRowSort.RATING to "CommunityRating,SortName",
            FilterRowSort.RANDOM to "Random"
        )
        assertEquals(FilterRowSort.entries.toSet(), sorts.keys)
        sorts.forEach { (sort, sortBy) ->
            jellyfin.filteredLibraryPage(session, movies, FilterRowFilters(sort = sort), 0, 10)
            assertEquals(sortBy, http.requests.last().query()["sortBy"])
        }
        val watched = mapOf(WatchedFilter.ANY to null, WatchedFilter.WATCHED to "true", WatchedFilter.UNWATCHED to "false")
        assertEquals(WatchedFilter.entries.toSet(), watched.keys)
        watched.forEach { (filter, isPlayed) ->
            jellyfin.filteredLibraryPage(session, movies, FilterRowFilters(watched = filter), 0, 10)
            val query = http.requests.last().query()
            assertEquals(isPlayed, query["isPlayed"])
            // Defaults: newest first, no other narrowing.
            assertEquals("Descending", query["sortOrder"])
            listOf("genres", "minPremiereDate", "maxPremiereDate", "minCommunityRating").forEach { assertNull(it, query[it]) }
        }
    }

    @Test
    fun aCollectionLibraryListsItsBoxSetsWithoutDescending() = runTest {
        val http = TestHttp { """{"Items": []}""" }
        JellyfinProvider(http.client, testIdentity).filteredLibraryPage(session, boxSets, FilterRowFilters(), 0, 10)
        val query = http.requests.single().query()
        assertEquals("false", query["recursive"])
        assertNull(query["includeItemTypes"])
    }

    @Test
    fun aCollectionPageListsTheCollectionsOwnItems() = runTest {
        val http = TestHttp {
            """{"Items": [{"Id": "m1", "Name": "Alien", "Type": "Movie"}, {"Id": "m2", "Name": "Aliens", "Type": "Movie"}], "TotalRecordCount": 4}"""
        }
        val page = JellyfinProvider(http.client, testIdentity).collectionPage(session, "box/1", start = 2, limit = 2)
        assertEquals(listOf("Alien", "Aliens"), page.items.map { it.preview.name })
        assertEquals(4, page.totalCount)
        val query = http.requests.single().query()
        assertEquals("box/1", query["parentId"])
        assertEquals("2", query["startIndex"])
        assertEquals("2", query["limit"])
        assertNull(query["recursive"])
    }

    @Test
    fun genresAreTheLibrarysNamedOnesOnce() = runTest {
        val http = TestHttp {
            """{"Items": [{"Id": "g1", "Name": "Action"}, {"Id": "g2", "Name": " "}, {"Id": "g3"}, {"Id": "g4", "Name": "Action"}, {"Id": "g5", "Name": "Drama"}]}"""
        }
        val genres = JellyfinProvider(http.client, testIdentity).genres(session, shows)
        assertEquals(listOf("Action", "Drama"), genres)
        val request = http.requests.single()
        assertEquals("/jellyfin/Genres", request.url.encodedPath)
        assertEquals("lib2", request.query()["parentId"])
        assertEquals("u1", request.query()["userId"])
        assertEquals("SortName", request.query()["sortBy"])
    }

    // ─── Matching ───

    @Test
    fun theExternalIdIndexMapsEachItemsProviderIds() = runTest {
        val http = TestHttp {
            """{"Items": [
                {"Id": "s1", "ProviderIds": {"Imdb": "tt0903747", "Tmdb": "1396", "Tvdb": "81189"}},
                {"Id": "s2", "ProviderIds": {"Imdb": "not-an-imdb-id", "Tmdb": " "}},
                {"Id": "s3"}
            ], "TotalRecordCount": 3}"""
        }
        val page = JellyfinProvider(http.client, testIdentity).externalIdIndex(session, shows, start = 0, limit = 500)
        assertEquals(
            listOf(
                ServerIndexEntry("s1", TrackingExternalIds(imdb = "tt0903747", tmdb = 1396, tvdb = "81189")),
                ServerIndexEntry("s2", TrackingExternalIds()),
                ServerIndexEntry("s3", TrackingExternalIds())
            ),
            page.items
        )
        assertEquals(3, page.totalCount)
        val query = http.requests.single().query()
        assertEquals("Series", query["includeItemTypes"])
        assertEquals("ProviderIds", query["fields"])
        assertEquals("false", query["enableImages"])
        assertEquals("500", query["limit"])
    }

    @Test
    fun findsTheOneEpisodeAtASeasonAndNumber() = runTest {
        val http = TestHttp {
            """{"Items": [
                {"Id": "e1", "ParentIndexNumber": 2, "IndexNumber": 4, "PremiereDate": "2010-04-11T00:00:00Z"},
                {"Id": "e2", "ParentIndexNumber": 2, "IndexNumber": 5, "IndexNumberEnd": 6},
                {"Id": "e3", "ParentIndexNumber": 2, "IndexNumber": 7, "LocationType": "Virtual"},
                {"Id": "e4", "ParentIndexNumber": 0, "IndexNumber": 4},
                {"Id": "e5", "ParentIndexNumber": 2, "IndexNumber": 8},
                {"Id": "e6", "ParentIndexNumber": 2, "IndexNumber": 8}
            ]}"""
        }
        val jellyfin = JellyfinProvider(http.client, testIdentity)

        assertEquals(ServerEpisode("e1", "2010-04-11T00:00:00Z"), jellyfin.findEpisode(session, "show/1", 2, 4))
        // A two-part file doesn't count as either part, a missing episode has no file, a special
        // isn't in the season, and two files for one episode are ambiguous.
        assertNull(jellyfin.findEpisode(session, "show/1", 2, 5))
        assertNull(jellyfin.findEpisode(session, "show/1", 2, 6))
        assertNull(jellyfin.findEpisode(session, "show/1", 2, 7))
        assertNull(jellyfin.findEpisode(session, "show/1", 2, 8))
        assertNull(jellyfin.findEpisode(session, "show/1", 2, 9))

        val request = http.requests.first()
        assertEquals("/jellyfin/Shows/show%2F1/Episodes", request.url.encodedPath)
        assertEquals("2", request.query()["season"])
        assertEquals("u1", request.query()["userId"])
    }

    @Test
    fun similarTitlesComeFromTheItemsSimilarEndpointForThisUser() = runTest {
        // #655: "More like this" for a server title with no external id.
        val http = TestHttp {
            """{"Items": [
                {"Id": "m2", "Name": "Heat", "Type": "Movie", "ProviderIds": {"Tmdb": "949"}},
                {"Id": "m2", "Name": "Heat", "Type": "Movie"},
                {"Id": "m3", "Name": "Ronin", "Type": "Movie"}
            ]}"""
        }
        val similar = JellyfinProvider(http.client, testIdentity).similar(session, "m/1", limit = 12)

        assertEquals(listOf("Heat", "Ronin"), similar.map { it.preview.name })
        assertEquals(949L, similar.first().externalIds.tmdb)
        val request = http.requests.single()
        assertEquals("/jellyfin/Items/m%2F1/Similar", request.url.encodedPath)
        val query = request.query()
        assertEquals("u1", query["userId"])
        assertEquals("12", query["limit"])
        assertTrue(query["fields"].orEmpty().contains("ProviderIds"))
    }

    // ─── Seek thumbnails and the end of a transcode ───

    private fun playback(provider: MediaBrowserProvider, source: String, playSessionId: String? = "ps1") =
        provider.playbackSession(
            session,
            ServerPlaybackRequest(
                target = ServerPlaybackTarget(ServerItemRef("cabc", "item1"), mediaSourceId = "ms2"),
                capabilities = ServerPlayerCapabilities()
            ),
            Json { ignoreUnknownKeys = true }.decodeFromString(
                PlaybackInfoResult.serializer(),
                """{${playSessionId?.let { "\"PlaySessionId\": \"$it\", " }.orEmpty()}"MediaSources": [$source]}"""
            ),
            deviceId = "device-1"
        )

    private fun layout(width: Int, count: Int = 100) =
        """"$width": {"Width": $width, "Height": ${width * 9 / 16}, "TileWidth": 10, "TileHeight": 10, "ThumbnailCount": $count, "Interval": 10000}"""

    @Test
    fun seekThumbnailsUseTheSmallestTrickplayLayoutWideEnoughForTheBubble() = runTest {
        val http = TestHttp {
            """{"Id": "item1", "Trickplay": {
                "ms1": {${layout(320)}},
                "ms2": {${layout(160)}, ${layout(640)}, ${layout(320)}, ${layout(280, count = 0)}}
            }}"""
        }
        val jellyfin = JellyfinProvider(http.client, testIdentity)

        val tiles = jellyfin.seekThumbnails(session, playback(jellyfin, """{"Id": "ms2", "SupportsDirectPlay": true}""")) as ServerSeekThumbnails.Tiles

        // 280 is narrower than 320 but has no thumbnails; 160 is too small for the bubble.
        assertEquals(320, tiles.width)
        assertEquals(180, tiles.height)
        assertEquals(10 to 10, tiles.columns to tiles.rows)
        assertEquals(100, tiles.thumbnailCount)
        assertEquals(10_000L, tiles.intervalMs)
        // The route names the version being played, since Jellyfin reads the route item's tiles.
        assertEquals("https://media.example.com/jellyfin/Videos/ms2/Trickplay/320/7.jpg?mediaSourceId=ms2", tiles.urlForTile(7))
        assertTrue(tiles.headers.getValue("Authorization").endsWith("Token=\"secret\""))
        val request = http.requests.single()
        assertEquals("/jellyfin/Items/item1", request.url.encodedPath)
        assertEquals("Trickplay", request.query()["fields"])
    }

    @Test
    fun seekThumbnailsFallBackToWhatTheServerHas() = runTest {
        suspend fun tilesFor(trickplay: String): ServerSeekThumbnails? {
            val http = TestHttp { """{"Id": "item1", "Trickplay": {$trickplay}}""" }
            val jellyfin = JellyfinProvider(http.client, testIdentity)
            return jellyfin.seekThumbnails(session, playback(jellyfin, """{"Id": "ms2", "SupportsDirectPlay": true}"""))
        }

        // Tiles made only for another version of the item are better than none.
        val other = tilesFor(""""ms1": {${layout(320)}}""") as ServerSeekThumbnails.Tiles
        assertTrue(other.tileUrl.startsWith("https://media.example.com/jellyfin/Videos/ms1/Trickplay/320/"))
        // Only small layouts: the widest of them.
        assertEquals(200, (tilesFor(""""ms2": {${layout(120)}, ${layout(200)}}""") as ServerSeekThumbnails.Tiles).width)
        // None made yet, or none usable.
        assertNull(tilesFor(""))
        assertNull(tilesFor(""""ms2": {${layout(320, count = 0)}}"""))
    }

    @Test
    fun embySeekThumbnailsAreItsBifIndexWithoutAskingTheServer() = runTest {
        val http = TestHttp()
        val emby = EmbyProvider(http.client, testIdentity)
        val bif = emby.seekThumbnails(session, playback(emby, """{"Id": "ms 2", "SupportsDirectPlay": true}""")) as ServerSeekThumbnails.Bif
        assertEquals("https://media.example.com/jellyfin/emby/Videos/item1/index.bif?Width=320&MediaSourceId=ms+2", bif.url)
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun releasingAPlaybackEndsOnlyAServerTranscode() = runTest {
        val http = TestHttp { "" }
        val jellyfin = JellyfinProvider(http.client, testIdentity)

        // Direct play has nothing running on the server, and without a play session there is
        // nothing to name; neither sends a request.
        jellyfin.release(session, playback(jellyfin, """{"Id": "ms2", "SupportsDirectPlay": true}"""))
        jellyfin.release(
            session,
            playback(jellyfin, """{"Id": "ms2", "TranscodingUrl": "/videos/item1/master.m3u8?MediaSourceId=ms2"}""", playSessionId = null)
        )
        assertTrue(http.requests.isEmpty())

        val transcode = playback(jellyfin, """{"Id": "ms2", "TranscodingUrl": "/videos/item1/master.m3u8?MediaSourceId=ms2"}""")
        assertEquals(ServerPlayMethod.TRANSCODE, transcode.playMethod)
        jellyfin.release(session, transcode)

        // It stops the encode without a stop report, which could move the resume point (#702).
        val request = http.requests.single()
        assertEquals("DELETE /jellyfin/Videos/ActiveEncodings", "${request.method} ${request.url.encodedPath}")
        assertEquals(mapOf("deviceId" to "device-1", "playSessionId" to "ps1"), request.query())
    }

    private fun Request.query(): Map<String, String?> =
        url.queryParameterNames.associateWith { url.queryParameter(it) }
}
