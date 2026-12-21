package com.fetch.tv.kit

import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.data.anime.AniListClient
import com.fetch.tv.data.anime.AnimeEntryLookup
import com.fetch.tv.data.anime.animeListWatchedIds
import com.fetch.tv.data.anime.nextAnimeProgress
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * AniList for each profile, as on the Android TV app: a scrobble target, never a source of truth.
 * The viewer signs in on their phone (AniList's implicit grant, `ANILIST_CLIENT_ID` when the app
 * was built), copies the token AniList shows and pastes it here; it is kept as `anilist.<slot>`
 * for a year less a day, as the Android TV keeps it (AniList can't renew it). Finishing an anime
 * episode moves the matching entry forward by the Android TV's rule ([nextAnimeProgress]); a token
 * AniList refuses signs the profile out.
 */
internal class AniListLink(
    client: AniListClient,
    private val lookup: AnimeEntryLookup,
    val clientId: String,
    secrets: DeviceSecrets,
    private val clock: () -> Long,
    profileIdOf: (Int) -> String?
) : AccountLink<AniListClient>(client, "anilist", "AniList", clientId.isNotBlank(), secrets, clock, profileIdOf) {

    /** Where the viewer signs in; AniList then shows the token to copy. */
    val authorizeUrl: String get() = AniListClient.authorizeUrl(clientId)

    /** One read-then-write at a time, so two quick stops can't write progress from the same stale read. */
    private val updateLock = Mutex()

    override suspend fun startAuth(): DeviceCode = error("AniList signs in with a token from its own page")

    override suspend fun poll(code: DeviceCode): TokenPoll = TokenPoll.Expired

    override suspend fun userName(tokens: TrackingTokens): String = client.viewer(tokens.accessToken).name

    /** AniList's tokens can't be renewed; withTokens never asks, having no refresh token. */
    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens = error("AniList tokens can't be renewed")

    /** Signs [slot] in with a token copied from AniList's page, whitespace and all. */
    suspend fun signInWithToken(slot: Int, token: String): TrackerAccount {
        val trimmed = token.filterNot { it.isWhitespace() }
        require(trimmed.isNotEmpty()) { "Paste the token AniList showed you." }
        return signInWithTokens(slot, TrackingTokens(trimmed, null, clock() / 1000 + TOKEN_LIFETIME_SEC))
    }

    /**
     * A finished [media] (80% or more) on [slot]'s profile: its AniList entry's progress moves to
     * the episode, when AniList is connected and the entry can be found. Nothing is guessed, and
     * nothing is written once the sign-in it was heard under ([connection]) has changed.
     * True when it was heard (written, or nothing to write); false when the profile isn't
     * connected now, or the service signed it out. Throws when the service couldn't be reached.
     */
    suspend fun finished(slot: Int, media: TrackingMediaReference, connection: Int = revision(slot)): Boolean =
        withTokens(slot) { tokens ->
            val target = lookup.forAniList(media, tokens.accessToken) ?: return@withTokens true
            val mediaId = target.aniListId ?: return@withTokens true
            updateLock.withLock {
                val update = nextAnimeProgress(client.entry(tokens.accessToken, mediaId), target.episode) ?: return@withLock
                // Disconnected, or connected to another account, while the entry was read: not theirs to change.
                if (revision(slot) != connection) return@withLock
                client.saveProgress(tokens.accessToken, mediaId, update.progress, update.status)
            }
            true
        } != null

    /**
     * The watched marks [slot]'s AniList lists stand for ([animeListWatchedIds]), for an import;
     * null when the profile isn't connected (or AniList signed it out).
     */
    suspend fun watchedList(slot: Int): List<String>? = withTokens(slot) { tokens ->
        val viewer = client.viewer(tokens.accessToken)
        animeListWatchedIds(client.animeLists(tokens.accessToken, viewer.id))
    }

    private companion object {
        /** AniList's implicit-grant tokens last a year; a day's margin avoids using one as it lapses. */
        const val TOKEN_LIFETIME_SEC = 364L * 24 * 3600
    }
}
