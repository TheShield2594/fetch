package com.fetch.tv.data.website

import com.fetch.tv.core.util.base64Encode
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.secureRandomBytes
import com.fetch.tv.core.util.sha256
import com.fetch.tv.core.util.toLowerHex
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A code from the pairing hub, for the TV to show. */
@Serializable
data class HubPairingStart(
    val code: String,
    val pollSecret: String,
    val expiresAt: String,
    val intervalSec: Int = 3,
    /** The hub's `/link` page with the code filled in, for the QR code. */
    val linkUrl: String? = null
)

sealed interface HubPairingPoll {
    data object Pending : HubPairingPoll
    data object Expired : HubPairingPoll

    /**
     * Someone confirmed the code on their website, which the hub says is at [apiUrl] (and
     * [webUrl]). Nothing is sent there until the person at the TV accepts the address.
     */
    data class Linked(val apiUrl: String, val webUrl: String?) : HubPairingPoll
}

@Serializable
private data class HubPollBody(val status: String, val api: String? = null, val web: String? = null)

/** The pairing hub couldn't be reached or refused; [status] is its answer's code, if it gave one. */
class PairingHubException(message: String, val status: Int? = null) : Exception(message)

/**
 * The pairing hub at watchfetch.tv: how a TV signs in to a Fetch website nobody told it the
 * address of, the way a TV signs in to a hosted service.
 *
 * 1. The TV makes up a handoff secret and four check characters ([newCheck]), sends the hub
 *    only the secret's SHA-256, and gets a code.
 * 2. It shows the code with its check characters after it ([shownCode]), and a QR code for the
 *    hub's `/link` page, which carries the hub's code only. Someone signed in to their own Fetch
 *    website types the whole code there (or scans the QR code, which takes the phone to their
 *    website with the first eight filled in, and adds the last four) and confirms it.
 * 3. Their website claims the code at the hub, saying where its API is, and stores a
 *    confirmed pairing whose poll secret is the hash the TV sent, with a hash of the check.
 * 4. The TV's poll here returns that address. The TV shows it and waits for someone to accept it,
 *    then polls the website's own `/devices/pair/poll` with the handoff secret and the check, and
 *    gets its device token from it.
 *
 * The hub only ever holds the hash, so the token can't be collected by anyone who reads the
 * hub's traffic or its memory. Nor by a hub that lies: one that names a hash of its own secret
 * to the website doesn't know the check, and gets one try at it; one that names another address
 * to the TV has to get past the person reading it. So neither may be skipped, and the check must
 * never reach the hub, its page or the QR code. A website from before the check ignores it.
 *
 * The JVM apps call it through `FetchPairingHub`.
 */
class PairingHubClient(
    private val http: HttpTransport,
    baseUrl: String = DEFAULT_URL
) {
    private val base = baseUrl.trimEnd('/')

    /** Asks the hub for a code. Throws [PairingHubException] when the hub refuses. */
    suspend fun start(deviceName: String, handoffHash: String): HubPairingStart {
        val body = buildJsonObject {
            put("name", deviceName)
            put("handoffHash", handoffHash)
        }.toString()
        val response = http.execute(HttpRequest("POST", "$base/hub/pair/start", body = body))
        if (!response.isSuccessful) throw PairingHubException("The pairing hub answered ${response.code}", response.code)
        return json.decodeFromString(HubPairingStart.serializer(), response.body)
    }

    suspend fun poll(pollSecret: String): HubPairingPoll {
        val response = http.execute(HttpRequest.get("$base/hub/pair/poll", mapOf("x-pairing-secret" to pollSecret)))
        return when {
            response.code == 202 -> HubPairingPoll.Pending
            response.code == 404 -> HubPairingPoll.Expired
            !response.isSuccessful -> throw PairingHubException("The pairing hub answered ${response.code}", response.code)
            else -> {
                val parsed = json.decodeFromString(HubPollBody.serializer(), response.body)
                val api = parsed.api?.let(::httpUrlOrNull)
                if (parsed.status == "linked" && api != null) {
                    HubPairingPoll.Linked(api, parsed.web?.let(::httpUrlOrNull))
                } else {
                    HubPairingPoll.Pending
                }
            }
        }
    }

    companion object {
        /** The public hub. Every Fetch website claims codes here unless its owner turned it off. */
        const val DEFAULT_URL = "https://watchfetch.tv/api"

        /** Where the hub's QR code points when the hub didn't say. */
        const val DEFAULT_LINK_PAGE = "https://watchfetch.tv/link"

        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        /** A fresh handoff secret: 32 random bytes, base64url without padding. */
        fun newHandoffSecret(): String =
            base64Encode(secureRandomBytes(32)).replace('+', '-').replace('/', '_').trimEnd('=')

        /** The SHA-256 of [secret] in lowercase hex, which is what the website stores as the poll secret's hash. */
        fun hash(secret: String): String = sha256(secret.encodeToByteArray()).toLowerHex()

        /** The characters a code is made of: none that read alike on a TV (as the website's codes). */
        private const val CHECK_ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789"
        private const val CHECK_LENGTH = 4
        private const val MAX_ADDRESS_LENGTH = 200

        /** Fresh check characters, for the end of a hub code; see the class comment. */
        fun newCheck(): String = buildString {
            // Bytes past the last whole run of the alphabet are dropped, so each is as likely.
            val limit = 256 - 256 % CHECK_ALPHABET.length
            while (length < CHECK_LENGTH) {
                for (byte in secureRandomBytes(CHECK_LENGTH)) {
                    val value = byte.toInt() and 0xff
                    if (value < limit && length < CHECK_LENGTH) append(CHECK_ALPHABET[value % CHECK_ALPHABET.length])
                }
            }
        }

        /** The code to show: the hub's [code], then this device's own [check]. */
        fun shownCode(code: String, check: String): String = "$code-$check"

        /** The link page for [code], for when the hub's answer carried none. */
        fun linkUrl(code: String): String = "$DEFAULT_LINK_PAGE?code=${formUrlEncode(code)}"

        /**
         * [raw] when it is a plain http(s) URL, without a trailing slash. One with a name before
         * its host (`https://yours.example@other.example`), a query, or characters that can hide or
         * reorder text is refused: it is shown for someone to recognize.
         */
        fun httpUrlOrNull(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.length > MAX_ADDRESS_LENGTH || trimmed.any { it !in '!'..'~' || it in "@?#\\" }) return null
            if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
                return null
            }
            return FetchServerAddress.normalize(trimmed)
        }
    }
}
