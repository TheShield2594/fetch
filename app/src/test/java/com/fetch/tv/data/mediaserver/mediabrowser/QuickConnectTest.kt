package com.fetch.tv.data.mediaserver.mediabrowser

import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.emby.EmbyProvider
import com.fetch.tv.data.mediaserver.jellyfin.JellyfinProvider
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Jellyfin's Quick Connect sign-in (#901), against a fake server. */
class QuickConnectTest {

    /** A fake Jellyfin at den.local: [status] and [body] answer each request by its path. */
    private class FakeServer(
        var enabled: String = "true",
        var authenticated: Boolean = false,
        var connectStatus: Int = 200
    ) {
        val requests = mutableListOf<Request>()

        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                synchronized(requests) { requests += request }
                val (status, body) = when (request.url.encodedPath) {
                    "/System/Info/Public" -> 200 to """{"ServerName": "Den", "Version": "10.10.7", "Id": "srv"}"""
                    "/QuickConnect/Enabled" -> 200 to enabled
                    "/QuickConnect/Initiate" -> 200 to """{"Secret": "s3cret", "Code": "123456", "Authenticated": false}"""
                    "/QuickConnect/Connect" -> connectStatus to """{"Secret": "s3cret", "Code": "123456", "Authenticated": $authenticated}"""
                    "/Users/AuthenticateWithQuickConnect" ->
                        200 to """{"User": {"Id": "u1", "Name": "Viewer"}, "AccessToken": "tok", "ServerId": "srv"}"""
                    else -> 404 to ""
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    @Test
    fun jellyfinOffersQuickConnectAndEmbyDoesNot() {
        assertTrue(JellyfinProvider(FakeServer().client, testIdentity).supportsQuickConnect)
        assertFalse(EmbyProvider(FakeServer().client, testIdentity).supportsQuickConnect)
    }

    @Test
    fun startShowsTheServersCodeAndItsQuickConnectPage() = runTest {
        val server = FakeServer()
        val code = JellyfinProvider(server.client, testIdentity).startQuickConnect("den.local:8096")!!

        assertEquals("123456", code.code)
        assertEquals("s3cret", code.id)
        assertEquals("http://den.local:8096", code.displayUrl)
        assertEquals("http://den.local:8096/web/#/quickconnect", code.qrUrl)
        assertEquals("POST", server.requests.single { it.url.encodedPath == "/QuickConnect/Initiate" }.method)
        // The secret polls the request; it is never shown.
        assertFalse(code.toString().contains("s3cret"))
    }

    @Test
    fun aServerWithQuickConnectOffGivesNoCode() = runTest {
        val server = FakeServer(enabled = "false")
        assertNull(JellyfinProvider(server.client, testIdentity).startQuickConnect("den.local:8096"))
        assertTrue(server.requests.none { it.url.encodedPath == "/QuickConnect/Initiate" })
    }

    @Test
    fun pollingWaitsUntilApprovedThenSignsIn() = runTest {
        val server = FakeServer()
        val jellyfin = JellyfinProvider(server.client, testIdentity)
        val code = jellyfin.startQuickConnect("den.local:8096")!!

        assertNull(jellyfin.completeLink(code))
        assertEquals("s3cret", server.requests.last().url.queryParameter("secret"))

        server.authenticated = true
        val signIn = jellyfin.completeLink(code)!!.single()
        assertEquals("http://den.local:8096", signIn.address)
        assertEquals("Den", signIn.serverName)
        assertEquals("srv", signIn.serverId)
        assertEquals("u1", signIn.userId)
        assertEquals("Viewer", signIn.userName)
        assertEquals("tok", signIn.token)
        val auth = server.requests.last()
        assertEquals("/Users/AuthenticateWithQuickConnect", auth.url.encodedPath)
        assertEquals("""{"Secret":"s3cret"}""", auth.text)
    }

    @Test
    fun aRequestTheServerForgotHasExpired() = runTest {
        val server = FakeServer()
        val jellyfin = JellyfinProvider(server.client, testIdentity)
        val code = jellyfin.startQuickConnect("den.local:8096")!!
        server.connectStatus = 404

        try {
            jellyfin.completeLink(code)
            fail("An expired request should throw")
        } catch (error: ServerException) {
            // Read by the sign-in as an expired code, as a link code's is.
            assertEquals(ServerFailure.AUTH_REQUIRED, error.failure)
        }
    }

    @Test
    fun embyHasNoQuickConnect() = runTest {
        try {
            EmbyProvider(FakeServer().client, testIdentity).startQuickConnect("den.local:8096")
            fail("Emby has no Quick Connect")
        } catch (error: ServerException) {
            assertEquals(ServerFailure.UNSUPPORTED, error.failure)
        }
    }
}
