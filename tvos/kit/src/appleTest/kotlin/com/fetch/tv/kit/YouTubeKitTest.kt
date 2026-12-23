package com.fetch.tv.kit

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.youtube.YouTubeLocale
import com.fetch.tv.data.youtube.YouTubeVideo
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YouTubeKitTest {

    private val secrets = MemorySecrets()
    private val files = MemoryFiles()
    private var slot = 1

    private fun kit(scope: TestScope, answer: (String) -> Pair<Int, String>) = YouTubeKit(
        HttpTransport { request -> answer(request.url).let { (code, body) -> HttpResponse(code, body) } },
        secrets, files, scope, { slot }, { 1_000L }, { YouTubeLocale("en", "US") }
    )

    @Test
    fun aSignInIsSavedToTheProfileThatStartedItAndOnlyThatOne() = runTest {
        val youtube = kit(this) { url ->
            when {
                url.endsWith("/tv") -> 404 to ""
                url.contains("device/code") -> 200 to """{"device_code":"dc","user_code":"ABC-DEF","verification_url":"https://www.youtube.com/activate","expires_in":1800,"interval":5}"""
                url.contains("oauth2/token") -> 200 to """{"access_token":"at","refresh_token":"rt","expires_in":3600}"""
                else -> 500 to ""
            }
        }
        val code = youtube.startSignIn()
        assertEquals("ABC-DEF", code.userCode)
        val poll = youtube.pollSignIn()
        assertEquals(YouTubeSignInStates.APPROVED, poll.state)
        assertTrue(youtube.summary().signedIn)
        assertEquals("rt", youtube.auth.load(1).refreshToken)
        assertNull(youtube.auth.load(1).deviceCode)
        slot = 2
        assertFalse(youtube.summary().signedIn)
    }

    @Test
    fun theVideoQualityIsKeptPerProfileAndOnlyTakesTheHeightsOffered() = runTest {
        val youtube = kit(this) { 500 to "" }
        assertEquals(2160, youtube.summary().maxVideoHeight)
        youtube.setMaxVideoHeight(1080)
        youtube.setMaxVideoHeight(999)
        assertEquals(1080, youtube.summary().maxVideoHeight)
        slot = 2
        assertEquals(2160, youtube.summary().maxVideoHeight)
    }

    @Test
    fun aPendingSignInKeepsWaitingAndSigningOutForgetsTheProfile() = runTest {
        val youtube = kit(this) { url ->
            when {
                url.endsWith("/tv") -> 404 to ""
                url.contains("device/code") -> 200 to """{"device_code":"dc","user_code":"X","expires_in":60,"interval":5}"""
                url.contains("oauth2/token") -> 428 to """{"error":"authorization_pending"}"""
                else -> 200 to ""
            }
        }
        youtube.startSignIn()
        assertEquals(YouTubeSignInStates.PENDING, youtube.pollSignIn().state)
        youtube.cancelSignIn()
        assertEquals(YouTubeSignInStates.EXPIRED, youtube.pollSignIn().state)
        youtube.signOut()
        assertNull(secrets.read("${YouTubeAuthStore.KEY_PREFIX}.1"))
    }

    @Test
    fun settingsAndResumePointsAreKeptPerProfile() = runTest {
        val youtube = kit(this) { 404 to "" }
        assertFalse(youtube.summary().homeRow)
        youtube.set(YouTubeSettingKeys.HOME_ROW, true)
        youtube.set(YouTubeSettingKeys.SHOW_SHORTS, false)
        youtube.report("vid", positionMs = 120_000, durationMs = 600_000)
        assertTrue(youtube.summary().homeRow)
        assertFalse(youtube.settings().filter.showShorts)
        assertEquals(120_000L, youtube.settings().resume.single().positionMs)
        slot = 2
        assertFalse(youtube.summary().homeRow)
        assertTrue(youtube.settings().resume.isEmpty())
    }

    @Test
    fun captionsStartOffAndComeBackInTheLanguagePicked() = runTest {
        val player = """{"captions":{"playerCaptionsTracklistRenderer":{
            "captionTracks":[
              {"baseUrl":"https://www.youtube.com/api/timedtext?v=vid&lang=en","languageCode":"en","name":{"simpleText":"English"}},
              {"baseUrl":"https://www.youtube.com/api/timedtext?v=vid&lang=de","languageCode":"de","name":{"simpleText":"German"}}
            ]}}}"""
        val asked = mutableListOf<String>()
        val youtube = kit(this) { url ->
            asked += url
            when {
                url.contains("/player") -> 200 to player
                url.contains("lang=de") -> 200 to """{"events":[{"tStartMs":1000,"dDurationMs":2000,"segs":[{"utf8":"Hallo"}]}]}"""
                else -> 404 to ""
            }
        }
        val first = youtube.extras("vid", kids = false, subtitleLanguages = listOf("en"))
        assertEquals(listOf("en", "de"), first.tracks.map { it.languageCode })
        assertNull(first.defaultTrackId)
        // Signed out: nothing to rate with.
        assertNull(first.likeStatus)

        val german = first.tracks.single { it.languageCode == "de" }
        val cues = youtube.captions("vid", german.id)
        assertEquals("Hallo", cues.single().text)
        assertTrue(asked.any { it.contains("lang=de") && it.contains("fmt=json3") })

        // The next video starts with German on, before the profile's English.
        val next = youtube.extras("vid", kids = false, subtitleLanguages = listOf("en"))
        assertEquals(german.id, next.defaultTrackId)

        // Off is remembered too.
        assertTrue(youtube.captions("vid", null).isEmpty())
        assertNull(youtube.extras("vid", kids = false, subtitleLanguages = listOf("en")).defaultTrackId)
    }

    private fun signedIn(youtube: YouTubeKit) =
        youtube.auth.save(1, StoredYouTubeAuth(accessToken = "at", refreshToken = "rt", accessTokenExpiresAt = Long.MAX_VALUE))

    @Test
    fun autoplayStartsOnAndTheCommunityServicesOff() = runTest {
        val asked = mutableListOf<String>()
        val youtube = kit(this) { url -> asked += url; 200 to """{"likes":20,"dislikes":3}""" }
        val first = youtube.summary()
        assertTrue(first.autoplay)
        assertFalse(first.deArrow)
        assertFalse(first.returnDislike)

        // Return YouTube Dislike is told which video plays, so it isn't asked until turned on.
        assertNull(youtube.votes("vid"))
        assertTrue(asked.isEmpty())
        youtube.set(YouTubeSettingKeys.RETURN_DISLIKE, true)
        val votes = youtube.votes("vid")!!
        assertEquals(20L, votes.likes)
        assertEquals(3L, votes.dislikes)

        youtube.set(YouTubeSettingKeys.AUTOPLAY, false)
        assertFalse(youtube.summary().autoplay)
    }

    @Test
    fun deArrowRenamesVideosOnlyWhileItIsOnAndAsksOnce() = runTest {
        var asked = 0
        val youtube = kit(this) { url ->
            asked++
            if (url.contains("/branding/")) 200 to """{"vid":{"titles":[{"title":"Plain title","original":false,"votes":2}]}}""" else 404 to ""
        }
        val videos = listOf(YouTubeVideo("vid", "SHOCKING!!", thumbnailUrl = "yt.jpg"), YouTubeVideo("other", "Fine", thumbnailUrl = "o.jpg"))
        assertEquals(videos, youtube.branded(videos))
        assertEquals(0, asked)

        youtube.set(YouTubeSettingKeys.DEARROW, true)
        val branded = youtube.branded(videos)
        assertEquals(listOf("Plain title", "Fine"), branded.map { it.title })
        assertEquals("yt.jpg", branded.first().thumbnailUrl)
        youtube.branded(videos)
        assertEquals(2, asked)
    }

    @Test
    fun savingToAPlaylistYouTubeRefusesFails() = runTest {
        var status = "STATUS_SUCCEEDED"
        val youtube = kit(this) { url -> if (url.contains("edit_playlist")) 200 to """{"status":"$status"}""" else 404 to "" }
        assertFailsWith<IllegalStateException> { youtube.setInPlaylist("WL", "vid", inPlaylist = true) }
        signedIn(youtube)
        youtube.setInPlaylist("WL", "vid", inPlaylist = true)
        status = "STATUS_FAILED"
        assertEquals(
            YouTubeKit.ACTION_FAILED,
            assertFailsWith<IllegalStateException> { youtube.setInPlaylist("WL", "vid", inPlaylist = true) }.message
        )
        // Nothing is known about a video whose watch page wasn't read, so there's no channel to subscribe to.
        assertFailsWith<IllegalStateException> { youtube.subscribe("vid", subscribed = true) }
    }

    @Test
    fun youTubeKidsNeverAsksWithTheProfilesSignIn() = runTest {
        val player = """{"captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[
            {"baseUrl":"https://www.youtube.com/api/timedtext?v=vid&lang=en","languageCode":"en","name":{"simpleText":"English"}}]}}}"""
        val signedInPlayerCalls = mutableListOf<String>()
        val youtube = YouTubeKit(
            HttpTransport { request ->
                if (request.url.contains("/player") && request.headers.keys.any { it.equals("Authorization", ignoreCase = true) }) {
                    signedInPlayerCalls += request.url
                }
                if (request.url.contains("/player")) HttpResponse(200, player) else HttpResponse(404, "")
            },
            secrets, files, this, { slot }, { 1_000L }, { YouTubeLocale("en", "US") }
        )
        // A sign-in kept from before the profile's kids rules.
        youtube.auth.save(1, StoredYouTubeAuth(accessToken = "at", refreshToken = "rt", accessTokenExpiresAt = Long.MAX_VALUE))

        val extras = youtube.extras("vid", kids = true, subtitleLanguages = listOf("en"))

        assertEquals(listOf("en"), extras.tracks.map { it.languageCode })
        assertNull(extras.likeStatus)
        assertFalse(extras.canSubscribe)
        assertNull(extras.next)
        assertTrue(signedInPlayerCalls.isEmpty(), "Kids asked with the sign-in: $signedInPlayerCalls")
    }
}
