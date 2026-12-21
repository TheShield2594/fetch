package com.fetch.tv.data.stremio

import com.fetch.tv.core.tracking.StremioApiException
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StremioAccountClientTest {
    private val requests = mutableListOf<HttpRequest>()

    private fun client(vararg answers: Pair<Int, String>): StremioAccountClient {
        val queue = ArrayDeque(answers.toList())
        return StremioAccountClient(HttpTransport { request ->
            requests += request
            val (code, body) = queue.removeFirst()
            HttpResponse(code, body)
        })
    }

    @Test
    fun aLinkCodeIsCreatedAndReadUntilApproved() = runTest {
        val api = client(
            200 to """{"result":{"code":"ABCD","link":"https://link.stremio.com/?code=ABCD"}}""",
            200 to """{"error":{"code":1,"message":"invalid or expired"}}""",
            200 to """{"result":{"authKey":" key "}}"""
        )

        assertEquals(StremioLinkCode("ABCD", "https://link.stremio.com/?code=ABCD"), api.createLinkCode())
        assertNull(api.readLinkCode("ABCD"))
        assertEquals("key", api.readLinkCode("ABCD"))
        assertEquals("https://link.stremio.com/api/v2/create?type=Create", requests[0].url)
        assertEquals("https://link.stremio.com/api/v2/read?type=Read&code=ABCD", requests[1].url)
    }

    @Test
    fun theLibraryIsReadWithTheAuthKeyAndTheSessionSignedOut() = runTest {
        val api = client(
            200 to """{"result":[{"_id":"tt1","type":"movie","name":"A","state":{"timesWatched":1}}]}""",
            200 to """{"result":{"success":true}}"""
        )

        assertEquals(listOf("tt1"), api.library("key").map { it.id })
        api.logout("key")

        assertEquals("POST", requests[0].method)
        assertEquals("https://api.strem.io/api/datastoreGet", requests[0].url)
        assertTrue(requests[0].body!!.contains("\"authKey\":\"key\""))
        assertTrue(requests[0].body!!.contains("\"all\":true"))
        assertEquals("https://api.strem.io/api/logout", requests[1].url)
    }

    @Test
    fun failuresThrow() = runTest {
        assertFailsWith<StremioHttpException> { client(500 to "").createLinkCode() }
        assertFailsWith<StremioHttpException> { client(200 to """{"result":{}}""").createLinkCode() }
        assertFailsWith<StremioApiException> { client(200 to """{"error":{"code":1,"message":"Session does not exist"}}""").library("key") }
    }

    @Test
    fun aSignOutStremioRefusesThrows() = runTest {
        // Stremio answers a refusal as a 200 with an error object.
        assertFailsWith<StremioApiException> { client(200 to """{"error":{"code":1,"message":"Session does not exist"}}""").logout("key") }
        assertFailsWith<StremioHttpException> { client(200 to """{"result":{"success":false}}""").logout("key") }
        assertFailsWith<StremioHttpException> { client(500 to "").logout("key") }
        // A plain success, or one without the flag, is a sign-out.
        client(200 to """{"result":{"success":true}}""").logout("key")
        client(200 to """{"result":null}""").logout("key")
    }
}
