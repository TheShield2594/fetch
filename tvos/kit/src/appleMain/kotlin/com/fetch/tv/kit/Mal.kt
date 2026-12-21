package com.fetch.tv.kit

import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.data.anime.AnimeEntryLookup
import com.fetch.tv.data.anime.animeListWatchedIds
import com.fetch.tv.data.anime.nextAnimeProgress
import com.fetch.tv.data.mal.MalClient
import com.fetch.tv.data.mal.parseMalCallback
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * MyAnimeList for each profile, as on the Android TV app: a scrobble target, never a source of
 * truth. The viewer signs in on their phone (OAuth with PKCE, `MAL_CLIENT_ID` when the app was
 * built): the QR code's link carries this sign-in's verifier, MyAnimeList sends the phone to the
 * callback page with a one-time code, and that code is pasted here and exchanged. The sign-in is
 * kept as `mal.<slot>` and renewed before it expires; a renewal MyAnimeList refuses signs the
 * profile out. Finishing an anime episode moves the matching entry forward by the Android TV's
 * rule ([nextAnimeProgress]).
 */
internal class MalLink(
    client: MalClient,
    private val lookup: AnimeEntryLookup,
    secrets: DeviceSecrets,
    private val clock: () -> Long,
    profileIdOf: (Int) -> String?
) : AccountLink<MalClient>(client, "mal", "MyAnimeList", client.available, secrets, clock, profileIdOf) {

    /** The sign-in the QR code started: its PKCE verifier and state, and when it began. */
    private class Pending(val verifier: String, val state: String, val at: Long)

    private var pending: Pending? = null

    /** One read-then-write at a time, so two quick stops can't write progress from the same stale read. */
    private val updateLock = Mutex()

    override suspend fun startAuth(): DeviceCode = error("MyAnimeList signs in with a code from its callback page")

    override suspend fun poll(code: DeviceCode): TokenPoll = TokenPoll.Expired

    override suspend fun userName(tokens: TrackingTokens): String = client.me(tokens.accessToken).name

    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens =
        client.refresh(tokens.refreshToken ?: throw TrackingAuthException("No MyAnimeList renewal"))

    /**
     * The address to sign in at: a new sign-in, unless one begun less than [SIGN_IN_LIFETIME_MS] ago
     * is still waiting for its code (so the QR code doesn't change under the viewer). Empty in a
     * build without MyAnimeList.
     */
    fun signInUrl(): String {
        if (!available) return ""
        val now = clock()
        val current = pending?.takeIf { now - it.at < SIGN_IN_LIFETIME_MS }
            ?: Pending(MalClient.newVerifier(), MalClient.newVerifier(32), now).also { pending = it }
        return client.authorizeUrl(current.verifier, current.state)
    }

    /**
     * Signs [slot] in with the code (or the callback page's whole address) pasted after approving
     * the sign-in [signInUrl] began. Throws with a message to show when it can't.
     */
    suspend fun signInWithCode(slot: Int, pasted: String): TrackerAccount {
        check(available) { "This build has no $service client id" }
        val parsed = parseMalCallback(pasted) ?: error(REFUSED)
        val started = pending?.takeIf { clock() - it.at < SIGN_IN_LIFETIME_MS } ?: error(EXPIRED)
        // A whole address pasted carries the state its sign-in was begun with: it must be this one's.
        if (parsed.state != null && parsed.state != started.state) error(REFUSED)
        val tokens = try {
            client.exchangeCode(parsed.code, started.verifier)
        } catch (_: TrackingAuthException) {
            error(REFUSED)
        }
        // Issued by MyAnimeList just now for a code that can't be used again: kept even if the
        // account's name can't be read yet.
        val account = signInWithTokens(slot, tokens, validate = false)
        pending = null
        return account
    }

    /**
     * A finished [media] (80% or more) on [slot]'s profile: its MyAnimeList entry's progress moves
     * to the episode, when MyAnimeList is connected and the entry can be found. Nothing is guessed,
     * and nothing is written once the sign-in it was heard under ([connection]) has changed.
     * True when it was heard (written, or nothing to write); false when the profile isn't
     * connected now, or the service signed it out. Throws when the service couldn't be reached.
     */
    suspend fun finished(slot: Int, media: TrackingMediaReference, connection: Int = revision(slot)): Boolean =
        withTokens(slot) { tokens ->
            val target = lookup.forMal(media) ?: return@withTokens true
            val malId = target.malId ?: return@withTokens true
            updateLock.withLock {
                val entry = client.entry(tokens.accessToken, malId) ?: return@withLock
                val update = nextAnimeProgress(entry, target.episode) ?: return@withLock
                // Disconnected, or connected to another account, while the entry was read: not theirs to change.
                if (revision(slot) != connection) return@withLock
                client.saveProgress(tokens.accessToken, malId, update.progress, update.status)
            }
            true
        } != null

    /**
     * The watched marks [slot]'s MyAnimeList list stands for ([animeListWatchedIds]), for an
     * import; null when the profile isn't connected (or MyAnimeList signed it out).
     */
    suspend fun watchedList(slot: Int): List<String>? = withTokens(slot) { tokens ->
        animeListWatchedIds(client.animeList(tokens.accessToken))
    }

    companion object {
        /** How long a sign-in's QR code stays the same while waiting for its code, as on the Android TV. */
        const val SIGN_IN_LIFETIME_MS = 20L * 60 * 1000

        const val REFUSED = "MyAnimeList didn't accept that code. Sign in again and paste the new code straight away."
        const val EXPIRED = "That sign-in has expired. Scan the new QR code and sign in again."
    }
}
