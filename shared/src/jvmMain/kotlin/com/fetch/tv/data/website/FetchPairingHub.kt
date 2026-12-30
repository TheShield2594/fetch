package com.fetch.tv.data.website

import com.fetch.tv.data.remote.http.OkHttpTransport
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * [PairingHubClient] for the JVM apps, whose callers block: each call runs the shared client on
 * the calling thread, so run them off the main thread. A hub that refuses or can't be reached
 * throws [IOException], as it always has.
 */
class FetchPairingHub(
    http: OkHttpClient,
    baseUrl: String = DEFAULT_URL
) {
    private val client = PairingHubClient(OkHttpTransport(http), baseUrl)

    /** Asks the hub for a code. Throws [IOException] when the hub can't be reached or refuses. */
    fun start(deviceName: String, handoffHash: String): HubPairingStart = blocking { client.start(deviceName, handoffHash) }

    fun poll(pollSecret: String): HubPairingPoll = blocking { client.poll(pollSecret) }

    private fun <T> blocking(call: suspend () -> T): T = try {
        runBlocking { call() }
    } catch (e: PairingHubException) {
        throw IOException(e.message, e)
    }

    companion object {
        const val DEFAULT_URL = PairingHubClient.DEFAULT_URL
        const val DEFAULT_LINK_PAGE = PairingHubClient.DEFAULT_LINK_PAGE

        fun newHandoffSecret(): String = PairingHubClient.newHandoffSecret()

        fun newCheck(): String = PairingHubClient.newCheck()

        fun shownCode(code: String, check: String): String = PairingHubClient.shownCode(code, check)

        fun hash(secret: String): String = PairingHubClient.hash(secret)

        fun linkUrl(code: String): String = PairingHubClient.linkUrl(code)

        internal fun httpUrlOrNull(raw: String): String? = PairingHubClient.httpUrlOrNull(raw)
    }
}
