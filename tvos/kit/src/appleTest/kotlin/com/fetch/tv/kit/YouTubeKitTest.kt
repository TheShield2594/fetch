package com.fetch.tv.kit

import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.youtube.YouTubeLocale
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
