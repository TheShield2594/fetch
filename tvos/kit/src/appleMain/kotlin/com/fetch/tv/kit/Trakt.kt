package com.fetch.tv.kit

import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.RemoteList
import com.fetch.tv.data.tracking.RemoteListItem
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

    /**
     * Bumped, by slot, whenever a sign-in is kept or forgotten (not when its tokens are refreshed):
     * work begun for one connection checks it before acting for whichever holds the slot now.
     */
    private val revisions = HashMap<Int, Int>()

    /** What the Keychain kept although it was told to forget it, by slot: read as signed out. */
    private val forgotten = HashMap<Int, String>()

    /** [slot]'s connection: changes when it is signed in or out, not when its tokens refresh. */
    fun revision(slot: Int): Int = revisions[slot] ?: 0

    fun account(slot: Int): TraktAccount? {
        if (!available) return null
        val raw = secrets.read(key(slot)) ?: return null
        if (raw == forgotten[slot]) return null
        val account = try {
            json.decodeFromString(TraktAccount.serializer(), raw)
        } catch (_: Exception) {
            return null
        }
        val owner = account.profileId ?: return account
        return account.takeIf { profileIdOf(slot).let { it == null || it == owner } }
    }

    /**
     * Keeps [account] for [slot], or forgets it (null), and checks the Keychain did: a save that
     * didn't take throws, and one that couldn't be forgotten reads as signed out from then on.
     */
    fun setAccount(slot: Int, account: TraktAccount?) {
        val key = key(slot)
        if (account == null) {
            if (secrets.read(key) == null) return
            secrets.write(key, null)
            secrets.read(key)?.let { forgotten[slot] = it }
            return
        }
        val raw = json.encodeToString(TraktAccount.serializer(), account)
        secrets.write(key, raw)
        check(secrets.read(key) == raw) { "This Apple TV couldn't save the Trakt sign-in." }
        forgotten.remove(slot)
    }

    /**
     * Asks Trakt for a code, passes it to [onCode], and polls until it is entered; the account
     * is then kept for [slot], if the website profile that started is still the one there.
     * Throws with a message to show when it can't finish.
     */
    suspend fun signIn(slot: Int, onCode: (DeviceCode) -> Unit): TraktAccount {
        check(available) { "This build has no Trakt client id" }
        val owner = profileIdOf(slot)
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
                    // The website gave this slot to another profile meanwhile: not theirs to have.
                    check(profileIdOf(slot) == owner) { "The profile changed while signing in. Try again." }
                    val account = TraktAccount(poll.tokens, name, owner)
                    setAccount(slot, account)
                    bump(slot)
                    return account
                }
            }
        }
        error("The code expired. Try again.")
    }

    /** Forgets [slot]'s sign-in; the tokens it held, to revoke. */
    fun signOut(slot: Int): TrackingTokens? {
        val tokens = account(slot)?.tokens
        setAccount(slot, null)
        bump(slot)
        return tokens
    }

    /**
     * Runs [block] with [slot]'s valid tokens: refreshes a token that expires soon, and once more
     * on a 401. Null when the profile isn't connected, Trakt has now signed it out, or it was
     * signed out or into another account meanwhile (the work is then dropped, not redone as them).
     */
    suspend fun <T> withTokens(slot: Int, block: suspend (TrackingTokens) -> T): T? {
        val revision = revision(slot)
        var tokens = account(slot)?.tokens ?: return null
        val nowSec = now() / 1000
        if (tokens.expiresSoon(nowSec) && tokens.refreshToken != null) {
            val refreshed = try {
                refresh(slot, tokens, revision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Trakt unreachable: a token that hasn't expired yet still works; refresh next time.
                if (tokens.expiresSoon(nowSec, marginSec = 0)) throw e else Refresh.Tokens(tokens)
            }
            tokens = when (refreshed) {
                is Refresh.Tokens -> refreshed.tokens
                Refresh.Refused -> return signedOutBy(slot, tokens, revision)
                Refresh.Replaced -> return null
            }
        }
        return try {
            block(tokens)
        } catch (e: TrackingAuthException) {
            if (tokens.refreshToken == null) return signedOutBy(slot, tokens, revision)
            when (val refreshed = refresh(slot, tokens, revision)) {
                is Refresh.Tokens -> block(refreshed.tokens)
                Refresh.Refused -> signedOutBy(slot, tokens, revision)
                Refresh.Replaced -> null
            }
        }
    }

    private sealed interface Refresh {
        class Tokens(val tokens: TrackingTokens) : Refresh
        /** Trakt rejected the refresh token: the sign-in is over. */
        data object Refused : Refresh
        /** The slot was signed out or into another account since [revision] was read. */
        data object Replaced : Refresh
    }

    /**
     * New tokens in place of [used], one refresh at a time: a caller that waited while another
     * refreshed the same connection gets the tokens that refresh saved. Nothing is saved for a
     * connection that was replaced while Trakt answered.
     */
    private suspend fun refresh(slot: Int, used: TrackingTokens, revision: Int): Refresh = refreshMutex.withLock {
        if (revision(slot) != revision) return@withLock Refresh.Replaced
        val current = account(slot) ?: return@withLock Refresh.Replaced
        if (current.tokens != used) return@withLock Refresh.Tokens(current.tokens)
        val fresh = try {
            client.refresh(current.tokens)
        } catch (_: TrackingAuthException) {
            return@withLock Refresh.Refused
        }
        if (revision(slot) != revision || account(slot)?.tokens != used) return@withLock Refresh.Replaced
        setAccount(slot, current.copy(tokens = fresh))
        Refresh.Tokens(fresh)
    }

    /** Trakt refused [failed] for good: forget it, unless the profile has connected again since. */
    private fun <T> signedOutBy(slot: Int, failed: TrackingTokens, revision: Int): T? {
        if (revision(slot) == revision && account(slot)?.tokens == failed) signOut(slot)
        return null
    }

    private fun bump(slot: Int) {
        revisions[slot] = revision(slot) + 1
    }

    private fun key(slot: Int) = "trakt.$slot"
}

/** One of the open profile's Trakt lists, and whether the title asked about is on it. */
class TraktListChoice(val id: Long, val name: String, val contains: Boolean)

/** Where a title is on the open profile's Trakt: its watchlist, and each of its lists. */
class TraktMembership(val watchlisted: Boolean, val lists: List<TraktListChoice>)

/** A Trakt comment, as the TV's comments row shows it. [rating] is out of 10, 0 for none. */
class TraktCommentSummary(
    val author: String,
    val text: String,
    val spoiler: Boolean,
    val review: Boolean,
    val likes: Int,
    val rating: Int,
    /** yyyy-MM-dd when Trakt said. */
    val date: String?
)

/**
 * The open profile's Trakt watchlist and lists with their titles, as last read, for Home's rows
 * and the detail page's buttons. Changes made here edit it at once, so it needn't be read again.
 */
internal class TraktShelf(
    val watchlist: List<RemoteListItem>,
    val lists: List<Pair<RemoteList, List<RemoteListItem>>>
) {
    fun membership(imdb: String) = TraktMembership(
        watchlisted = watchlist.any { it.imdbId == imdb },
        lists = lists.map { (list, items) -> TraktListChoice(list.id, list.name, items.any { it.imdbId == imdb }) }
    )

    fun withWatchlisted(item: RemoteListItem, on: Boolean) =
        TraktShelf(watchlist.toggled(item, on), lists)

    fun withListed(listId: Long, item: RemoteListItem, on: Boolean) =
        TraktShelf(watchlist, lists.map { (list, items) -> if (list.id == listId) list to items.toggled(item, on) else list to items })

    private fun List<RemoteListItem>.toggled(item: RemoteListItem, on: Boolean): List<RemoteListItem> {
        val rest = filter { it.imdbId != item.imdbId }
        return if (on) listOf(item) + rest else rest
    }
}
