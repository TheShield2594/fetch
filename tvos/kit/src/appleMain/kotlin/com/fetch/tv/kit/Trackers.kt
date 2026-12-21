package com.fetch.tv.kit

import com.fetch.tv.data.repository.EpisodeMappingEntry
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The code to enter at [verificationUrl] (trakt.tv/activate, simkl.com/pin) to connect a tracker. */
class TrackerCode(val userCode: String, val verificationUrl: String, val expiresInSeconds: Int)

/** How a tracker's sign-in answered Check everything. */
enum class TrackerCheck { OK, SIGNED_OUT, UNREACHABLE }

/** The tracker account a profile is connected to; [userName] when the service said it. */
class TrackerAccountSummary(val userName: String?)

/**
 * A profile's sign-in to a tracker, as kept in the Keychain. [profileId] is the website profile
 * that had the slot when it was made (null before pairing): another website profile taking the
 * slot over doesn't inherit it.
 */
@Serializable
internal data class TrackerAccount(val tokens: TrackingTokens, val userName: String? = null, val profileId: String? = null)

/**
 * A service a profile signs in to with a code (Trakt, Simkl, MDBList) or a token (AniList), as on the Android TV and
 * desktop apps: the tokens kept in the Keychain by profile slot as `<key>.<slot>`, and refreshed
 * before they expire where the service has refresh tokens (Simkl's never expire). Only a refresh
 * the service rejects, or a 401 with nothing to refresh, signs a profile out; a network error
 * keeps it.
 */
internal abstract class AccountLink<C>(
    val client: C,
    /** The Keychain key's prefix: "trakt". */
    private val keyPrefix: String,
    /** As people know it, for messages: "Trakt". */
    val service: String,
    /** This build has the service's client id (set when it was built). */
    val available: Boolean,
    private val secrets: DeviceSecrets,
    private val now: () -> Long,
    /** The website profile in a slot now; null while unpaired. */
    private val profileIdOf: (Int) -> String?
) {
    /** Asks for a code to show (Trakt's device code, Simkl's PIN). */
    protected abstract suspend fun startAuth(): DeviceCode

    /** Whether [code] has been entered yet. */
    protected abstract suspend fun poll(code: DeviceCode): TokenPoll

    protected abstract suspend fun userName(tokens: TrackingTokens): String

    /** New tokens for [tokens]; throws [TrackingAuthException] when the service refuses. */
    protected abstract suspend fun refresh(tokens: TrackingTokens): TrackingTokens

    /** Ends [tokens] at the service after a sign-out, where it can. */
    open suspend fun revoke(tokens: TrackingTokens) {}

    /** How long before its tokens expire they are refreshed: a day for Trakt's 90-day tokens. */
    protected open val refreshMarginSec: Long = 24 * 3600L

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

    fun account(slot: Int): TrackerAccount? {
        if (!available) return null
        val raw = secrets.read(key(slot)) ?: return null
        if (raw == forgotten[slot]) return null
        val account = try {
            json.decodeFromString(TrackerAccount.serializer(), raw)
        } catch (_: Exception) {
            return null
        }
        // A token past its end with nothing to renew it (AniList's) is no sign-in.
        val tokens = account.tokens
        if (tokens.refreshToken == null && tokens.expiresAtEpochSec != null && tokens.expiresSoon(now() / 1000, marginSec = 0)) return null
        val owner = account.profileId ?: return account
        return account.takeIf { profileIdOf(slot).let { it == null || it == owner } }
    }

    /**
     * Keeps [account] for [slot], or forgets it (null), and checks the Keychain did: a save that
     * didn't take throws, and one that couldn't be forgotten reads as signed out from then on.
     */
    fun setAccount(slot: Int, account: TrackerAccount?) {
        val key = key(slot)
        if (account == null) {
            if (secrets.read(key) == null) return
            secrets.write(key, null)
            secrets.read(key)?.let { forgotten[slot] = it }
            return
        }
        val raw = json.encodeToString(TrackerAccount.serializer(), account)
        secrets.write(key, raw)
        check(secrets.read(key) == raw) { "This Apple TV couldn't save the $service sign-in." }
        forgotten.remove(slot)
    }

    /**
     * Asks the service for a code, passes it to [onCode], and polls until it is entered; the account
     * is then kept for [slot], if the website profile that started is still the one there.
     * Throws with a message to show when it can't finish.
     */
    suspend fun signIn(slot: Int, onCode: (DeviceCode) -> Unit): TrackerAccount {
        check(available) { "This build has no $service client id" }
        val owner = profileIdOf(slot)
        val code = try {
            startAuth()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error("Couldn't reach $service: ${e.message}")
        }
        onCode(code)
        var interval = code.intervalSec.coerceAtLeast(1) * 1000L
        val deadline = now() + code.expiresInSec * 1000L
        while (now() < deadline) {
            delay(interval)
            when (val poll = poll(code)) {
                TokenPoll.Pending -> Unit
                TokenPoll.SlowDown -> interval += 1000
                TokenPoll.Expired -> break
                TokenPoll.Denied -> error("Sign-in was declined.")
                is TokenPoll.Failed -> error(poll.message)
                is TokenPoll.Success -> return keep(slot, owner, poll.tokens)
            }
        }
        error("The code expired. Try again.")
    }

    /**
     * Signs [slot] in with [tokens] the viewer brought (AniList's, copied from its sign-in page),
     * once the service has said whose they are. Throws with a message to show when it can't.
     * Tokens the service has just issued (MyAnimeList's) need no such check: [validate] false
     * keeps them when only the name couldn't be read.
     */
    suspend fun signInWithTokens(slot: Int, tokens: TrackingTokens, validate: Boolean = true): TrackerAccount {
        check(available) { "This build has no $service client id" }
        return keep(slot, profileIdOf(slot), tokens, validate)
    }

    /**
     * Keeps [tokens] for [slot] with the account's name, if the service accepts them and the
     * website profile [owner] that started still has the slot. Tokens the service just issued
     * stand without the name when it can't be read; brought ones ([validate]) must be read, as
     * nothing else has checked them.
     */
    private suspend fun keep(slot: Int, owner: String?, tokens: TrackingTokens, validate: Boolean = false): TrackerAccount {
        val name = try {
            userName(tokens)
        } catch (e: CancellationException) {
            throw e
        } catch (_: TrackingAuthException) {
            // The new sign-in was refused at once: nothing to keep.
            error("$service didn't accept the sign-in. Try again.")
        } catch (_: Exception) {
            if (validate) error("Couldn't reach $service to check the sign-in. Try again.")
            // Unreachable for the name: the sign-in stands without it.
            null
        }
        // The website gave this slot to another profile meanwhile: not theirs to have.
        check(profileIdOf(slot) == owner) { "The profile changed while signing in. Try again." }
        val account = TrackerAccount(tokens, name, owner)
        setAccount(slot, account)
        bump(slot)
        return account
    }

    /** Forgets [slot]'s sign-in; the tokens it held, to revoke. */
    fun signOut(slot: Int): TrackingTokens? {
        val tokens = account(slot)?.tokens
        setAccount(slot, null)
        bump(slot)
        return tokens
    }

    /**
     * Check everything's tracker row: whether [slot]'s sign-in still works, asked of the service
     * itself. Null when the profile isn't connected; [TrackerCheck.SIGNED_OUT] when the service has
     * signed it out; [TrackerCheck.UNREACHABLE] when it didn't answer.
     */
    suspend fun check(slot: Int): TrackerCheck? {
        if (account(slot) == null) return null
        return try {
            withTokens(slot) { userName(it) }?.let { TrackerCheck.OK } ?: TrackerCheck.SIGNED_OUT
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            TrackerCheck.UNREACHABLE
        }
    }

    /**
     * Runs [block] with [slot]'s valid tokens: refreshes a token that expires soon, and once more
     * on a 401. Null when the profile isn't connected, the service has now signed it out, or it was
     * signed out or into another account meanwhile (the work is then dropped, not redone as them).
     */
    suspend fun <T> withTokens(slot: Int, block: suspend (TrackingTokens) -> T): T? {
        val revision = revision(slot)
        var tokens = account(slot)?.tokens ?: return null
        val nowSec = now() / 1000
        if (tokens.expiresSoon(nowSec, refreshMarginSec) && tokens.refreshToken != null) {
            val refreshed = try {
                refresh(slot, tokens, revision)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The service unreachable: a token that hasn't expired yet still works; refresh next time.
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
        /** The service rejected the refresh token: the sign-in is over. */
        data object Refused : Refresh
        /** The slot was signed out or into another account since [revision] was read. */
        data object Replaced : Refresh
    }

    /**
     * New tokens in place of [used], one refresh at a time: a caller that waited while another
     * refreshed the same connection gets the tokens that refresh saved. Nothing is saved for a
     * connection that was replaced while the service answered.
     */
    private suspend fun refresh(slot: Int, used: TrackingTokens, revision: Int): Refresh = refreshMutex.withLock {
        if (revision(slot) != revision) return@withLock Refresh.Replaced
        val current = account(slot) ?: return@withLock Refresh.Replaced
        if (current.tokens != used) return@withLock Refresh.Tokens(current.tokens)
        val fresh = try {
            refresh(current.tokens)
        } catch (_: TrackingAuthException) {
            return@withLock Refresh.Refused
        }
        if (revision(slot) != revision || account(slot)?.tokens != used) return@withLock Refresh.Replaced
        setAccount(slot, current.copy(tokens = fresh))
        Refresh.Tokens(fresh)
    }

    /** The service refused [failed] for good: forget it, unless the profile has connected again since. */
    private fun <T> signedOutBy(slot: Int, failed: TrackingTokens, revision: Int): T? {
        if (revision(slot) == revision && account(slot)?.tokens == failed) signOut(slot)
        return null
    }

    private fun bump(slot: Int) {
        revisions[slot] = revision(slot) + 1
    }

    private fun key(slot: Int) = "$keyPrefix.$slot"
}

/**
 * A tracker (Trakt, Simkl): a code sign-in, as [AccountLink], and the watch state Continue
 * Watching, the player and "Mark as watched" use, alike for each.
 */
internal abstract class TrackerLink<C>(
    client: C,
    /** The watch progress source it fills; its label is the name people know it by ("Trakt"). */
    val source: WatchProgressSourceOption,
    available: Boolean,
    secrets: DeviceSecrets,
    now: () -> Long,
    profileIdOf: (Int) -> String?
) : AccountLink<C>(client, source.key, source.label, available, secrets, now, profileIdOf) {
    abstract suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, percent: Float)

    abstract suspend fun playback(tokens: TrackingTokens): List<RemotePlayback>

    abstract suspend fun watched(tokens: TrackingTokens): RemoteWatched

    /** Adds [item] to the history ([watched]) or takes it off. */
    abstract suspend fun setHistory(tokens: TrackingTokens, item: TrackedItem, watched: Boolean)

    /**
     * Records a finished play of [item] at [watchedAtMs], for one whose stop didn't get through
     * (the outbox's replay, as the Android TV's goes through its history writer).
     */
    abstract suspend fun recordPlay(tokens: TrackingTokens, item: TrackedItem, watchedAtMs: Long)

    /**
     * Removes the resume points kept for [imdb] (every episode's), as the Android TV's "Remove
     * from Continue Watching" does. With [beforeMs] (a removal sent again later), only those
     * paused up to [FORGET_CLOCK_SKEW_MS] after it: one saved since by watching again stays.
     */
    open suspend fun forgetPlayback(tokens: TrackingTokens, imdb: String, beforeMs: Long?) {
        playback(tokens)
            .filter { it.item.imdbId == imdb && (beforeMs == null || it.pausedAtEpochMs <= beforeMs + FORGET_CLOCK_SKEW_MS) }
            .mapNotNull { it.playbackId }
            .distinct()
            .forEach { deletePlayback(tokens, it) }
    }

    /** Removes one resume point by the service's id for it. */
    protected open suspend fun deletePlayback(tokens: TrackingTokens, playbackId: Long) {}

    /**
     * [item] as this service numbers its episodes: Trakt's own numbering for a show an addon
     * numbers another way ([TraktLink]); as it is for the others. [addonEpisodes] is the episode
     * list the title plays from, [videoId] the addon's episode.
     */
    open suspend fun serviceItem(tokens: TrackingTokens, item: TrackedItem, addonEpisodes: List<EpisodeMappingEntry>, videoId: String?): TrackedItem = item

    companion object {
        /** As the website's own tolerance for a client clock (15 min). */
        const val FORGET_CLOCK_SKEW_MS = 15 * 60_000L
    }
}
