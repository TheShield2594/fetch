package com.fetch.desktop.tracking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppInfo
import com.fetch.desktop.i18n.tr
import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.buildTrackingMediaReference
import com.fetch.tv.data.anime.AniListClient
import com.fetch.tv.data.anime.AnimeEntryLookup
import com.fetch.tv.data.anime.AnimeTarget
import com.fetch.tv.data.anime.SimklAnimeIds
import com.fetch.tv.data.anime.animeListWatchedIds
import com.fetch.tv.data.anime.nextAnimeProgress
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.mal.MalClient
import com.fetch.tv.data.mal.parseMalCallback
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingException
import com.fetch.tv.data.tracking.TrackingTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** [key] is the service's name in the outbox, the same on every device. */
enum class AnimeService(val label: String, val key: String) {
    ANILIST("AniList", "anilist"),
    MAL("MyAnimeList", "mal")
}

/** A sign-in on screen: the page to approve Fetch on ([url]), and what became of the text pasted back. */
data class AnimeSignIn(val service: AnimeService, val url: String, val checking: Boolean = false, val error: String? = null)

/**
 * AniList and MyAnimeList for one profile, as on the TV apps: they hear of finished episodes and
 * are never a watch progress source (docs/anime-tracking.md, docs/architecture/watch-sync.md).
 * You sign in in the browser and paste back what its page shows: AniList's token, which lasts a
 * year and can't be renewed, or MyAnimeList's one-time code. A finished episode moves the
 * matching entry forward by the shared rule ([nextAnimeProgress]); a list can also be taken in
 * once as watched marks ([import]).
 */
class AnimeTrackingState(
    private val scope: CoroutineScope,
    private val store: AnimeTrackingStore,
    http: HttpTransport,
    private val credentials: TrackingCredentials = TrackingCredentials.load(),
    private val onMessage: (String) -> Unit = {},
    /** Adds watched marks to this profile on this computer; answers how many were new. */
    private val addWatched: (Set<String>) -> Int = { 0 },
    private val now: () -> Long = System::currentTimeMillis
) {
    private val aniList = AniListClient(http)
    private val mal = MalClient(http, credentials.malClientId, credentials.malRedirectUri, now)
    private val simklHttp = NotingFailures(http)
    private val lookup = AnimeEntryLookup(aniList, SimklAnimeIds(simklHttp, credentials.simklClientId, AppInfo.version).takeIf { it.available })

    private var accounts: AnimeAccounts by mutableStateOf(store.load())
    var signIn: AnimeSignIn? by mutableStateOf(null)
        private set
    /** The service whose list is being taken in. */
    var importing: AnimeService? by mutableStateOf(null)
        private set

    private var signInJob: Job? = null

    /** MyAnimeList's sign-in under way: the verifier and state its page was opened with, and when. */
    private class PendingMal(val verifier: String, val state: String, val at: Long)

    private var pendingMal: PendingMal? = null

    /** One refresh at a time: a refresh token works once. */
    private val refreshLock = Mutex()

    /** One lookup, read and write at a time, so two quick finishes can't both write from the same stale read. */
    private val updateLock = Mutex()

    private val connections = ConcurrentHashMap<AnimeService, Int>()

    fun available(service: AnimeService): Boolean = when (service) {
        AnimeService.ANILIST -> credentials.aniListClientId.isNotBlank()
        AnimeService.MAL -> mal.available
    }

    fun account(service: AnimeService): TrackingAccount? = when (service) {
        AnimeService.ANILIST -> accounts.aniList
        AnimeService.MAL -> accounts.mal
    }

    val connected: List<AnimeService> get() = AnimeService.entries.filter { account(it) != null }

    /** Counts [service]'s sign-ins and sign-outs: the same number is the same account. */
    fun connection(service: AnimeService): Int = connections[service] ?: 0

    // --- Sign-in ---

    /** Shows [service]'s sign-in, waiting for what its page gives you. */
    fun startSignIn(service: AnimeService) {
        if (!available(service)) return
        signInJob?.cancel()
        val url = when (service) {
            AnimeService.ANILIST -> AniListClient.authorizeUrl(credentials.aniListClientId)
            AnimeService.MAL -> {
                val pending = PendingMal(MalClient.newVerifier(), MalClient.newVerifier(32), now()).also { pendingMal = it }
                mal.authorizeUrl(pending.verifier, pending.state)
            }
        }
        signIn = AnimeSignIn(service, url)
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        signIn = null
        pendingMal = null
    }

    /** Finishes the sign-in with [pasted]; the dialog stays, saying why, when the service refuses it. */
    fun finishSignIn(pasted: String) {
        val current = signIn?.takeIf { !it.checking } ?: return
        signIn = current.copy(checking = true, error = null)
        signInJob = scope.launch {
            try {
                val account = when (current.service) {
                    AnimeService.ANILIST -> aniListAccount(pasted)
                    AnimeService.MAL -> malAccount(pasted)
                }
                val saveError = setAccount(current.service, account)
                signIn = null
                pendingMal = null
                val label = current.service.label
                val name = account.userName?.takeIf { it.isNotBlank() }
                onMessage(
                    when {
                        saveError != null -> tr("Connected to %1\$s, but couldn't save the sign-in: %2\$s. Connect again after a restart.", label, saveError)
                        name != null -> tr("Connected to %1\$s as %2\$s", label, name)
                        else -> tr("Connected to %1\$s", label)
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInRefused) {
                signIn = current.copy(checking = false, error = e.message)
            } catch (_: Exception) {
                signIn = current.copy(checking = false, error = tr("Couldn't reach %1\$s. Check your connection and try again.", current.service.label))
            }
        }
    }

    private class SignInRefused(message: String) : Exception(message)

    private suspend fun aniListAccount(pasted: String): TrackingAccount {
        val refused = tr("AniList didn't accept that token. Copy all of it from AniList's page and try again.")
        // The page wraps the token over many lines, and a copy can carry the breaks.
        val token = pasted.filterNot { it.isWhitespace() }.ifEmpty { throw SignInRefused(refused) }
        val name = try {
            aniList.viewer(token).name
        } catch (_: TrackingAuthException) {
            throw SignInRefused(refused)
        } catch (e: TrackingException) {
            // AniList answers a malformed token with a plain 400.
            if (e.status == 400) throw SignInRefused(refused) else throw e
        }
        return TrackingAccount(TrackingTokens(token, null, now() / 1000 + ANILIST_TOKEN_LIFETIME_SEC), name, newSignInId())
    }

    private suspend fun malAccount(pasted: String): TrackingAccount {
        val refused = tr("MyAnimeList didn't accept that code. Sign in again and paste the new code straight away.")
        val callback = parseMalCallback(pasted) ?: throw SignInRefused(refused)
        val started = pendingMal?.takeIf { now() - it.at < MAL_SIGN_IN_LIFETIME_MS }
            ?: throw SignInRefused(tr("That sign-in has expired. Close this and connect again."))
        // A whole address carries the state its sign-in began with: it must be this one's.
        if (callback.state != null && callback.state != started.state) throw SignInRefused(refused)
        val tokens = try {
            mal.exchangeCode(callback.code, started.verifier)
        } catch (_: TrackingAuthException) {
            throw SignInRefused(refused)
        }
        // The code can't be used again: the sign-in is kept even if the account's name can't be read yet.
        val name = try {
            mal.me(tokens.accessToken).name
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return TrackingAccount(tokens, name, newSignInId())
    }

    private fun newSignInId() = java.util.UUID.randomUUID().toString()

    fun signOut(service: AnimeService) {
        val saveError = setAccount(service, null)
        onMessage(
            if (saveError == null) tr("Disconnected %1\$s", service.label)
            else tr("Disconnected %1\$s, but couldn't save that: %2\$s. It may be back after a restart.", service.label, saveError)
        )
    }

    /** Answers why the change couldn't be saved, or null when it was. */
    private fun setAccount(service: AnimeService, account: TrackingAccount?): String? {
        connections.merge(service, 1, Int::plus)
        return replaceAccount(service, account)
    }

    private fun replaceAccount(service: AnimeService, account: TrackingAccount?): String? {
        accounts = when (service) {
            AnimeService.ANILIST -> accounts.copy(aniList = account)
            AnimeService.MAL -> accounts.copy(mal = account)
        }
        return runCatching { store.save(accounts) }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
    }

    /** The service refused the sign-in made with [failed]; one made since is kept. */
    private fun signedOutBy(service: AnimeService, failed: TrackingTokens) {
        if (account(service)?.tokens != failed) return
        setAccount(service, null)
        onMessage(tr("%1\$s signed you out. Connect it again in Settings › Tracking.", service.label))
    }

    /**
     * Runs [block] with a valid access token: MyAnimeList's is renewed before it expires and once
     * after a refusal. Null when not connected, or once the service has signed the profile out.
     */
    private suspend fun <T : Any> withToken(service: AnimeService, block: suspend (String) -> T): T? {
        var tokens = account(service)?.tokens ?: return null
        if (tokens.refreshToken != null && tokens.expiresSoon(now() / 1000)) {
            tokens = try {
                refreshed(tokens)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unreachable: a token that still works is used, and renewed next time.
                if (tokens.expiresSoon(now() / 1000, marginSec = 0)) throw e else tokens
            } ?: return null
        }
        return try {
            block(tokens.accessToken)
        } catch (_: TrackingAuthException) {
            if (tokens.refreshToken == null) {
                signedOutBy(service, tokens)
                return null
            }
            val renewed = refreshed(tokens) ?: return null
            try {
                block(renewed.accessToken)
            } catch (_: TrackingAuthException) {
                signedOutBy(service, renewed)
                null
            }
        }
    }

    /** MyAnimeList's tokens in place of [used]; null (signed out) when it refuses to renew them. */
    private suspend fun refreshed(used: TrackingTokens): TrackingTokens? = refreshLock.withLock {
        val current = accounts.mal ?: return@withLock null
        if (current.tokens != used) return@withLock current.tokens
        val renewed = try {
            mal.refresh(used.refreshToken ?: return@withLock null)
        } catch (_: TrackingAuthException) {
            signedOutBy(AnimeService.MAL, used)
            return@withLock null
        }
        // Disconnected, or another account connected, while it was asked: that stays.
        if (accounts.mal?.tokens != used) return@withLock accounts.mal?.tokens
        replaceAccount(AnimeService.MAL, current.copy(tokens = renewed))?.let {
            onMessage(tr("Couldn't save your %1\$s sign-in: %2\$s. You may have to connect again after a restart.", AnimeService.MAL.label, it))
        }
        renewed
    }

    // --- Finished episodes ---

    /** [target] finished, heard under sign-in [connection]; see [finished]. */
    internal suspend fun finished(service: AnimeService, target: PlaybackTarget, connection: Int): Unit? = finished(
        service,
        buildTrackingMediaReference(
            contentType = target.contentType, parentMetaId = target.contentId, videoId = target.videoId,
            title = target.name, seasonNumber = target.video?.season, episodeNumber = target.video?.episode
        ),
        connection
    )

    /** A finish that waited in the outbox; see [finished]. */
    internal suspend fun finished(service: AnimeService, entry: OutboxEntry): Unit? {
        val media = buildTrackingMediaReference(
            contentType = entry.contentType, parentMetaId = entry.contentId, videoId = entry.videoId,
            title = entry.title, seasonNumber = entry.season, episodeNumber = entry.episode
        )
        return finished(service, media.copy(ids = media.ids.mergeMissing(TrackingExternalIds(imdb = entry.imdbId))), connection(service))
    }

    /**
     * Moves [media]'s entry on [service] to the finished episode, when it can be found; nothing is
     * guessed, and nothing is written once the sign-in has changed from [connection]. Null when
     * that stopped it, or when not connected (or signed out by the service); throws when it
     * couldn't be reached.
     */
    private suspend fun finished(service: AnimeService, media: TrackingMediaReference, connection: Int): Unit? = withToken(service) { token ->
        updateLock.withLock {
            /** False once the sign-in has changed. */
            suspend fun write(save: suspend () -> Unit): Boolean = (connection(service) == connection).also { if (it) save() }
            when (service) {
                AnimeService.ANILIST -> {
                    val target = entryOf { lookup.forAniList(media, token) } ?: return@withLock true
                    val id = target.aniListId ?: return@withLock true
                    val update = nextAnimeProgress(aniList.entry(token, id), target.episode) ?: return@withLock true
                    write { aniList.saveProgress(token, id, update.progress, update.status) }
                }
                AnimeService.MAL -> {
                    val target = entryOf { lookup.forMal(media) } ?: return@withLock true
                    val id = target.malId ?: return@withLock true
                    val update = nextAnimeProgress(mal.entry(token, id) ?: return@withLock true, target.episode) ?: return@withLock true
                    write { mal.saveProgress(token, id, update.progress, update.status) }
                }
            }
        }
    }?.takeIf { it }?.let { }

    /** What [find] finds; throws when Simkl couldn't be asked, which the lookup itself answers like "not anime". */
    private suspend fun entryOf(find: suspend () -> AnimeTarget?): AnimeTarget? {
        simklHttp.failed = false
        val target = find()
        if (simklHttp.failed) throw IOException("Simkl couldn't be asked which anime this is")
        return target
    }

    /**
     * [http], noting a request that got no usable answer: offline, refused, a server error, or something
     * else answering, such as a hotel's sign-in page. Only JSON, or a 404, says whether Simkl knows a title.
     */
    private class NotingFailures(private val http: HttpTransport) : HttpTransport {
        @Volatile var failed = false

        override suspend fun execute(request: HttpRequest): HttpResponse = try {
            http.execute(request).also { if (!answers(it)) failed = true }
        } catch (e: Exception) {
            failed = true
            throw e
        }

        private fun answers(response: HttpResponse): Boolean {
            if (!response.isSuccessful) return response.code == 404
            // A bare word parses too, so a page of HTML can pass for a string.
            val json = runCatching { Json.parseToJsonElement(response.body) }.getOrNull()
            return json is JsonArray || json is JsonObject || json is JsonNull
        }
    }

    // --- Import ---

    /**
     * Takes [service]'s list in as watched marks (an entry at episode 7 marks 1 to 7), by the TVs'
     * rule. Marks are only added, to this profile on this computer: no resume points, and nothing
     * is sent to the website or a tracker. Nothing is added once the account it was asked of has gone.
     */
    fun import(service: AnimeService) {
        if (importing != null) return
        importing = service
        val connection = connection(service)
        scope.launch {
            try {
                val ids = withToken(service) { token ->
                    animeListWatchedIds(
                        when (service) {
                            AnimeService.ANILIST -> aniList.animeLists(token, aniList.viewer(token).id)
                            AnimeService.MAL -> mal.animeList(token)
                        }
                    )
                } ?: return@launch
                if (connection(service) != connection) return@launch
                val added = addWatched(ids.toSet())
                onMessage(
                    when {
                        ids.isEmpty() -> tr("Your %1\$s list has no watched episodes.", service.label)
                        added == 0 -> tr("Everything on your %1\$s list was already marked watched.", service.label)
                        else -> tr("Marked %1\$d new episodes and films watched from your %2\$s list.", added, service.label)
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onMessage(tr("Couldn't read your %1\$s list. Try again.", service.label))
            } finally {
                importing = null
            }
        }
    }

    private companion object {
        /** AniList's tokens last a year; a day's margin avoids using one as it lapses. */
        const val ANILIST_TOKEN_LIFETIME_SEC = 364L * 24 * 3600

        /** How long MyAnimeList's page may take to be approved, as on the TV apps. */
        const val MAL_SIGN_IN_LIFETIME_MS = 20L * 60 * 1000
    }
}
