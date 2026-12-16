package com.fetch.tv.kit

import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The code to enter at [verificationUrl] (trakt.tv/activate) to connect Trakt. */
class TraktCode(val userCode: String, val verificationUrl: String, val expiresInSeconds: Int)

/** The Trakt account a profile is connected to; [userName] when Trakt said it. */
class TraktAccountSummary(val userName: String?)

/**
 * A profile's Trakt sign-in, as kept in the Keychain. [profileId] is the website profile that had
 * the slot when it was made (null before pairing): another website profile taking the slot over
 * doesn't inherit it.
 */
@Serializable
internal data class TraktAccount(val tokens: TrackingTokens, val userName: String? = null, val profileId: String? = null)

/**
 * Trakt for each profile on this Apple TV, as on the Android TV and desktop apps: a device-code
 * sign-in, the tokens kept in the Keychain by profile slot, and refreshed before they expire.
 * Only a refresh Trakt rejects signs a profile out; a network error keeps it.
 */
internal class TraktLink(
    val client: TraktClient,
    /** This build has a Trakt client id (`TRAKT_CLIENT_ID` when it was built). */
    val available: Boolean,
    private val secrets: DeviceSecrets,
    private val now: () -> Long,
    /** The website profile in a slot now; null while unpaired. */
    private val profileIdOf: (Int) -> String?
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** One refresh at a time: a refresh token works once. */
    private val refreshMutex = Mutex()

    fun account(slot: Int): TraktAccount? {
        if (!available) return null
        val raw = secrets.read(key(slot)) ?: return null
        val account = try {
            json.decodeFromString(TraktAccount.serializer(), raw)
        } catch (_: Exception) {
            return null
        }
        val owner = account.profileId ?: return account
        return account.takeIf { profileIdOf(slot).let { it == null || it == owner } }
    }

    fun setAccount(slot: Int, account: TraktAccount?) =
        secrets.write(key(slot), account?.let { json.encodeToString(TraktAccount.serializer(), it) })

    /**
     * Asks Trakt for a code, passes it to [onCode], and polls until it is entered; the account
     * is then kept for [slot]. Throws with a message to show when it can't finish.
     */
    suspend fun signIn(slot: Int, onCode: (DeviceCode) -> Unit): TraktAccount {
        check(available) { "This build has no Trakt client id" }
        val code = try {
            client.startDeviceAuth()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error("Couldn't reach Trakt: ${e.message}")
        }
        onCode(code)
        var interval = code.intervalSec.coerceAtLeast(1) * 1000L
        val deadline = now() + code.expiresInSec * 1000L
        while (now() < deadline) {
            delay(interval)
            when (val poll = client.pollDeviceToken(code.deviceCode)) {
                TokenPoll.Pending -> Unit
                TokenPoll.SlowDown -> interval += 1000
                TokenPoll.Expired -> break
                TokenPoll.Denied -> error("Sign-in was declined.")
                is TokenPoll.Failed -> error(poll.message)
                is TokenPoll.Success -> {
                    val name = try {
                        client.userName(poll.tokens)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    return TraktAccount(poll.tokens, name, profileIdOf(slot)).also { setAccount(slot, it) }
                }
            }
        }
        error("The code expired. Try again.")
    }

    /** Forgets [slot]'s sign-in; the tokens it held, to revoke. */
    fun signOut(slot: Int): TrackingTokens? {
        val tokens = account(slot)?.tokens
        setAccount(slot, null)
        return tokens
    }

    /**
     * Runs [block] with [slot]'s valid tokens: refreshes a token that expires soon, and once more
     * on a 401. Null when the profile isn't connected, or Trakt has now signed it out.
     */
    suspend fun <T> withTokens(slot: Int, block: suspend (TrackingTokens) -> T): T? {
        var tokens = account(slot)?.tokens ?: return null
        val nowSec = now() / 1000
        if (tokens.expiresSoon(nowSec) && tokens.refreshToken != null) {
            val refreshed = try {
                refresh(slot, tokens)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Trakt unreachable: a token that hasn't expired yet still works; refresh next time.
                if (tokens.expiresSoon(nowSec, marginSec = 0)) throw e else tokens
            }
            if (refreshed == null) return signedOutBy(slot, tokens)
            tokens = refreshed
        }
        return try {
            block(tokens)
        } catch (e: TrackingAuthException) {
            if (tokens.refreshToken == null) return signedOutBy(slot, tokens)
            val refreshed = refresh(slot, tokens) ?: return signedOutBy(slot, tokens)
            block(refreshed)
        }
    }

    /**
     * New tokens in place of [used], one refresh at a time: a caller that waited while another
     * refreshed gets the tokens that refresh saved. Null when Trakt rejects the refresh token.
     */
    private suspend fun refresh(slot: Int, used: TrackingTokens): TrackingTokens? = refreshMutex.withLock {
        val current = account(slot) ?: return@withLock null
        if (current.tokens != used) return@withLock current.tokens
        try {
            client.refresh(current.tokens).also { setAccount(slot, current.copy(tokens = it)) }
        } catch (_: TrackingAuthException) {
            null
        }
    }

    /** Trakt refused [failed] for good: forget it, unless the profile has connected again since. */
    private fun <T> signedOutBy(slot: Int, failed: TrackingTokens): T? {
        if (account(slot)?.tokens == failed) setAccount(slot, null)
        return null
    }

    private fun key(slot: Int) = "trakt.$slot"
}
