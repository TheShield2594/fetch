package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerQuality
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceSecrets
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * A profile's media servers, kept with the device's secrets (the Apple TV's Keychain: their
 * tokens are secrets) under `mediaservers.<slot>`, with the website profile that signed in, as
 * tracker sign-ins are: a slot the website gave to another profile reads as having none.
 */
class ServerAccountStore(
    private val secrets: DeviceSecrets,
    /** The website profile in a slot now; null while unpaired. */
    private val profileIdOf: (Int) -> String?
) {
    @Serializable
    private class Saved(val profileId: String? = null, val accounts: List<ServerAccount> = emptyList())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun key(slot: Int) = "$KEY_PREFIX.$slot"

    private fun read(slot: Int): Saved? {
        val raw = secrets.read(key(slot)) ?: return null
        return try {
            json.decodeFromString(Saved.serializer(), raw)
        } catch (_: Exception) {
            null
        }
    }

    fun load(slot: Int): List<ServerAccount> {
        val saved = read(slot) ?: return emptyList()
        val owner = saved.profileId ?: return saved.accounts
        return saved.accounts.takeIf { profileIdOf(slot).let { it == null || it == owner } }.orEmpty()
    }

    /** The website profile [slot] holds now: what a sign-in begun there is kept for. */
    fun owner(slot: Int): String? = profileIdOf(slot)

    /**
     * Keeps [accounts] for [slot] under the profile there now (while unpaired, under the profile
     * they already belonged to); an empty list forgets them. Throws when the secrets store didn't
     * take the change.
     */
    fun save(slot: Int, accounts: List<ServerAccount>) {
        val key = key(slot)
        if (accounts.isEmpty()) {
            secrets.write(key, null)
            check(secrets.read(key) == null) { "Couldn't forget the media server sign-in on this device." }
            return
        }
        // An edit made while unpaired doesn't free the accounts for whichever profile has the slot next.
        val owner = profileIdOf(slot) ?: read(slot)?.profileId
        val raw = json.encodeToString(Saved.serializer(), Saved(owner, accounts))
        secrets.write(key, raw)
        check(secrets.read(key) == raw) { "Couldn't save the media server sign-in on this device." }
    }

    companion object {
        const val KEY_PREFIX = "mediaservers"
    }
}

/**
 * Jellyfin, Emby and Plex for a device that keeps them per profile (the Apple TV), as on the
 * desktop and the TV: a profile's servers add their copies of a title to its sources (ranked
 * first by "Prefer my own library"), their libraries become "Recently added" rows on Home,
 * titles only on a server open from there (ids `srv1:<account>:<item>`), and playback tells the
 * server where it stopped.
 */
@OptIn(ExperimentalUuidApi::class)
class DeviceMediaServers(
    /** Must not follow a redirect to another address: requests carry the token. */
    private val http: HttpTransport,
    private val info: ServerClientInfo,
    private val store: ServerAccountStore,
    private val now: () -> Long,
    /** "Media server quality" on this device, in kbps; null for Original ([ServerQuality]). */
    private val maxBitrateKbps: () -> Int? = { null },
    private val clients: (ServerKind) -> MediaServerClient = { clientFor(it, http, info) }
) {
    /** Streams handed out, by the URL each was handed out with, so playback can report back to their server. */
    private val issued = HashMap<String, ServerStream>()

    /** The transcode made of each file at each limit, so a title's sources keep their addresses when asked again. */
    private val transcodes = HashMap<Pair<String, Int>, String>()

    /** One client per kind, kept so its caches (a library's IMDb index) last between requests. */
    private val made = HashMap<ServerKind, MediaServerClient>()

    fun client(kind: ServerKind): MediaServerClient = made.getOrPut(kind) { clients(kind) }

    fun accounts(slot: Int): List<ServerAccount> = store.load(slot)

    fun enabled(slot: Int): List<ServerAccount> = accounts(slot).filter { it.enabled }

    fun label(account: ServerAccount): String = "${account.kind.label} · ${account.name}"

    // --- Adding and removing ---

    /** Jellyfin or Emby: signs in with a user name and password and keeps the account for [slot]. */
    suspend fun signIn(slot: Int, kind: ServerKind, address: String, user: String, password: String): ServerAccount {
        require(kind != ServerKind.PLEX) { "Plex signs in with a code" }
        require(address.isNotBlank()) { "Enter the server's address" }
        require(user.isNotBlank()) { "Enter your user name" }
        val owner = store.owner(slot)
        val client = client(kind) as MediaBrowserServerClient
        val account = client.signIn(address.trim(), user.trim(), password)
        return add(slot, owner, listOf(account)).first()
    }

    /**
     * Plex: passes a code for plex.tv/link to [onCode], waits for it to be entered, and keeps every
     * server the account can reach for [slot]. Throws with a message to show when it can't finish.
     */
    suspend fun linkPlex(slot: Int, onCode: (PlexLink) -> Unit): List<ServerAccount> {
        val owner = store.owner(slot)
        val client = client(ServerKind.PLEX) as PlexServerClient
        val link = client.startLink()
        onCode(link)
        while (now() < link.expiresAtEpochMs) {
            delay(PLEX_POLL_MS)
            val token = client.pollLink(link) ?: continue
            val servers = client.servers(token)
            if (servers.isEmpty()) error("That Plex account has no servers Fetch can reach")
            return add(slot, owner, servers)
        }
        error("The Plex code expired. Try again.")
    }

    /**
     * Signing in to a server again replaces it rather than listing it twice; [new] as kept, if
     * the website profile [owner] that started the sign-in still has [slot].
     */
    private fun add(slot: Int, owner: String?, new: List<ServerAccount>): List<ServerAccount> {
        check(store.owner(slot) == owner) { "The profile changed while signing in. Try again." }
        val accounts = accounts(slot).toMutableList()
        val kept = new.map { account ->
            val index = accounts.indexOfFirst { it.kind == account.kind && it.serverId == account.serverId && it.userId == account.userId }
            if (index >= 0) {
                account.copy(id = accounts[index].id).also { accounts[index] = it }
            } else {
                account.also { accounts.add(it) }
            }
        }
        store.save(slot, accounts)
        return kept
    }

    /** Forgets [id] for [slot]; the account, for its server session to be ended. */
    fun remove(slot: Int, id: String): ServerAccount? {
        val accounts = accounts(slot)
        val gone = accounts.firstOrNull { it.id == id } ?: return null
        store.save(slot, accounts.filterNot { it.id == id })
        return gone
    }

    fun update(slot: Int, id: String, change: (ServerAccount) -> ServerAccount): ServerAccount? {
        val accounts = accounts(slot).toMutableList()
        val index = accounts.indexOfFirst { it.id == id }
        if (index < 0) return null
        accounts[index] = change(accounts[index])
        store.save(slot, accounts)
        return accounts[index]
    }

    /** Reads [id]'s libraries again, keeping which were picked, and keeps them if it is still there. */
    suspend fun refreshLibraries(slot: Int, id: String): ServerAccount? {
        val account = accounts(slot).firstOrNull { it.id == id } ?: return null
        val fresh = client(account.kind).libraries(account)
        // The picks as they are now: one changed while the server answered stands.
        return update(slot, id) { current ->
            val picked = current.libraries.associate { it.id to it.selected }
            current.copy(libraries = fresh.map { lib -> lib.copy(selected = picked[lib.id] ?: true) })
        }
    }

    // --- Sources ---

    /**
     * Each enabled server's copies of [videoId] (an IMDb id, or `tt…:season:episode`), by
     * account, as they answer; a server that is off, slow or doesn't have it answers with none.
     */
    suspend fun streams(
        slot: Int,
        type: String,
        videoId: String,
        title: String?,
        year: Int?,
        onAnswer: (ServerAccount, List<Stream>, String?) -> Unit
    ) {
        val imdb = videoId.substringBefore(':').takeIf { it.startsWith("tt") } ?: return
        val parts = videoId.split(':')
        val season = parts.getOrNull(1)?.toIntOrNull()
        val episode = parts.getOrNull(2)?.toIntOrNull()
        val kind = if (type == "movie") "movie" else "series"
        coroutineScope {
            enabled(slot).map { account ->
                async {
                    val (streams, error) = try {
                        val found = withTimeoutOrNull(STREAM_TIMEOUT_MS) {
                            client(account.kind).streams(account, imdb, kind, season, episode, title, year)
                        }
                        if (found == null) emptyList<ServerStream>() to "Timed out" else found to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ServerAuthException) {
                        emptyList<ServerStream>() to SIGN_IN_AGAIN
                    } catch (e: Exception) {
                        emptyList<ServerStream>() to (e.message ?: "Couldn't reach ${account.name}")
                    }
                    onAnswer(account, streams.map { issue(account, it) }, error)
                }
            }.awaitAll()
        }
    }

    private fun issue(account: ServerAccount, stream: ServerStream): Stream {
        val url = playedUrl(account, stream)
        issued[url] = stream
        return stream.toStream(label(account)).copy(url = url)
    }

    /**
     * The address that plays [stream]: the file's own, or the server's transcode of it when it is
     * over [maxBitrateKbps]. A Live TV channel's stream is already opened, and plays as it is.
     */
    private fun playedUrl(account: ServerAccount, stream: ServerStream): String {
        val limit = ServerQuality.normalized(maxBitrateKbps())
        if (limit == null || stream.liveStreamId != null || !ServerQuality.isOver(stream.bitrate, limit)) return stream.url
        return transcodes[stream.url to limit]
            ?: client(account.kind).transcodeUrl(account, stream, limit)?.also { transcodes[stream.url to limit] = it }
            ?: stream.url
    }

    /** The enabled account [ref] is on: a server turned off opens and plays nothing. */
    private fun accountFor(slot: Int, ref: ServerItemRef): ServerAccount? = enabled(slot).firstOrNull { it.id == ref.connectionId }

    /** Full details of a title only on a server, with its episodes for a series; null when its server is gone. */
    suspend fun details(slot: Int, id: String): Meta? {
        val ref = ServerItemRef.parse(id) ?: return null
        val account = accountFor(slot, ref) ?: return null
        return client(account.kind).details(account, ref.itemId)
    }

    /** The streams of a server-only movie or episode, with the label they are shown under. */
    suspend fun streamsForItem(slot: Int, id: String): Pair<String, List<Stream>>? {
        val ref = ServerItemRef.parse(id) ?: return null
        val account = accountFor(slot, ref) ?: return null
        return label(account) to client(account.kind).streamsForItem(account, ref.itemId).map { issue(account, it) }
    }

    // --- Home ---

    /** One "Recently added" row's worth of [libId] in [accountId]; null when either is gone. */
    suspend fun latest(slot: Int, accountId: String, libId: String, limit: Int = ROW_SIZE): List<MetaPreview>? {
        val account = enabled(slot).firstOrNull { it.id == accountId } ?: return null
        val lib = account.libraries.firstOrNull { it.id == libId } ?: return null
        return client(account.kind).latest(account, lib, limit)
    }

    /** A page of [libId] from [start], newest first, for the row's See all. */
    suspend fun browse(slot: Int, accountId: String, libId: String, start: Int, limit: Int): List<MetaPreview>? {
        val account = enabled(slot).firstOrNull { it.id == accountId } ?: return null
        val lib = account.libraries.firstOrNull { it.id == libId } ?: return null
        return client(account.kind).browse(account, lib, start, limit).items
    }

    /** [libId]'s titles matching [query], for Search; null when the server or library is gone. */
    suspend fun search(slot: Int, accountId: String, libId: String, query: String, limit: Int = SEARCH_LIMIT): List<MetaPreview>? {
        val account = enabled(slot).firstOrNull { it.id == accountId } ?: return null
        val lib = account.libraries.firstOrNull { it.id == libId } ?: return null
        return client(account.kind).search(account, lib, query, limit)
    }

    /** A filter row's page of [libId], narrowed and sorted by the server; null when either is gone. */
    suspend fun filtered(slot: Int, accountId: String, libId: String, filters: ServerRowFilters, start: Int, limit: Int): List<MetaPreview>? {
        val account = enabled(slot).firstOrNull { it.id == accountId } ?: return null
        val lib = account.libraries.firstOrNull { it.id == libId } ?: return null
        return client(account.kind).filteredPage(account, lib, filters, start, limit).items
    }

    /** [libId]'s genres, for the filter row editor; none when it is gone. */
    suspend fun genres(slot: Int, accountId: String, libId: String): List<String> {
        val account = enabled(slot).firstOrNull { it.id == accountId } ?: return emptyList()
        val lib = account.libraries.firstOrNull { it.id == libId } ?: return emptyList()
        return client(account.kind).genres(account, lib)
    }

    // --- Playback ---

    /**
     * Tells the server of the stream at [url] (one handed out here) that playback stopped at
     * [positionMs], and marks it played when that counts as finished ([WatchProgress.isFinishedAt],
     * as everywhere else). False when [url] isn't a server's, or its account is gone.
     */
    /**
     * Closes the live streams handed out for [slot] that aren't playing: a channel's stream is
     * opened on the server (a tuner) when its sources list, so one left without playing, or any
     * but [playingUrl], is let go. Best effort. Returns how many it closed.
     */
    suspend fun releaseLive(slot: Int, playingUrl: String?): Int {
        val unplayed = issued.filter { (url, stream) -> stream.liveStreamId != null && url != playingUrl }
        unplayed.keys.forEach { issued.remove(it) }
        unplayed.values.forEach { stream ->
            val account = accounts(slot).firstOrNull { it.id == stream.accountId } ?: return@forEach
            client(account.kind).reportPosition(account, stream, 0L, stopped = true)
        }
        return unplayed.size
    }

    /**
     * Marks the server movie or episode [id] (a [ServerItemRef]) played or unplayed on its
     * server, for a mark made by hand here; false when its server is gone or didn't take it.
     */
    suspend fun setPlayed(slot: Int, id: String, played: Boolean): Boolean {
        val ref = ServerItemRef.parse(id) ?: return false
        val account = accountFor(slot, ref) ?: return false
        return client(account.kind).setPlayed(account, ref.itemId, played)
    }

    /**
     * Copies a watched mark made on a catalog title ([videoId]: an IMDb id, or `tt…:season:episode`)
     * to each enabled server's copies of it, found as its sources are, as the Android TV's
     * `ServerWatched.mirror` does: a title a server lists under its IMDb id shows as that catalog
     * title here, so its server should say played too. True when every copy found took it (none
     * found counts); false when a server couldn't be asked or refused one.
     */
    suspend fun mirrorPlayed(slot: Int, type: String, videoId: String, played: Boolean): Boolean {
        val imdb = videoId.substringBefore(':').takeIf { it.startsWith("tt") } ?: return true
        val parts = videoId.split(':')
        val season = parts.getOrNull(1)?.toIntOrNull()
        val episode = parts.getOrNull(2)?.toIntOrNull()
        val kind = if (type == "movie") "movie" else "series"
        // A show's mark without an episode would need every episode: the Android TV leaves those too.
        if (kind == "series" && (season == null || episode == null)) return true
        return coroutineScope {
            enabled(slot).map { account ->
                async {
                    try {
                        val copies = withTimeoutOrNull(STREAM_TIMEOUT_MS) {
                            client(account.kind).streams(account, imdb, kind, season, episode, null, null)
                        } ?: return@async false
                        copies.map { it.itemId }.distinct().all { client(account.kind).setPlayed(account, it, played) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
            }.awaitAll().all { it }
        }
    }

    /**
     * The server title [id]'s played state, by movie or episode id; null when its server is gone
     * or can't be read now.
     */
    suspend fun playedStates(slot: Int, id: String): Map<String, Boolean>? {
        val ref = ServerItemRef.parse(id) ?: return null
        val account = accountFor(slot, ref) ?: return null
        return try {
            client(account.kind).playedStates(account, ref.itemId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** When each playing stream was last reported, by URL: its start has been sent once it is here. */
    private val reportedAt = HashMap<String, Long>()

    /**
     * Tells [url]'s server (a stream handed out by [streams]) that it is playing at
     * [positionMs], as the Android TV's `ServerPlayback` does, so the server shows this device
     * as playing it: the first report starts its playback session, a pause or a resume is sent
     * at once, and progress at most every [PROGRESS_INTERVAL_MS]. A live channel's stream isn't
     * reported (only its stop is, which closes it). Best effort; false when nothing was sent.
     */
    suspend fun reportPlaying(slot: Int, url: String, positionMs: Long, paused: Boolean? = null): Boolean {
        val stream = issued[url] ?: return false
        if (stream.liveStreamId != null) return false
        val account = accounts(slot).firstOrNull { it.id == stream.accountId } ?: return false
        val at = now()
        val last = reportedAt[url]
        val event = when {
            last == null -> ServerPlayEvent.START
            paused == true -> ServerPlayEvent.PAUSE
            paused == false -> ServerPlayEvent.RESUME
            at - last in 0 until PROGRESS_INTERVAL_MS -> return false
            else -> ServerPlayEvent.PROGRESS
        }
        reportedAt[url] = at
        return client(account.kind).reportPlaying(account, stream, positionMs, event)
    }

    suspend fun reportStopped(slot: Int, url: String, positionMs: Long, durationMs: Long): Boolean {
        // The next play of this stream starts a new session.
        reportedAt.remove(url)
        val stream = issued[url] ?: return false
        // A live stream is closed once; it isn't released again as unplayed.
        if (stream.liveStreamId != null) issued.remove(url)
        val account = accounts(slot).firstOrNull { it.id == stream.accountId } ?: return false
        val client = client(account.kind)
        // The player has closed either way, so the server's playback session ends too.
        client.reportPosition(account, stream, positionMs, stopped = true)
        // A Live TV channel is never "watched": the stop only closes its stream on the server.
        if (stream.liveStreamId == null && durationMs > 0 && WatchProgress.isFinishedAt(positionMs, durationMs, null)) {
            client.markPlayed(account, stream)
        }
        return true
    }

    companion object {
        const val STREAM_TIMEOUT_MS = 12_000L
        /** Progress goes to the server at most this often while playing, as the Android TV's `ServerPlayback`. */
        const val PROGRESS_INTERVAL_MS = 10_000L
        const val ROW_SIZE = 30
        /** Titles one library gives a search, as the Android TV's `SEARCH_LIMIT`. */
        const val SEARCH_LIMIT = 30
        const val PLEX_POLL_MS = 2_000L
        const val SIGN_IN_AGAIN = "Sign in again in Settings › Media servers"
        const val DEVICE_ID_FILE = "media-server-device-id"

        /** One id for this installation, as servers list each device that signs in. */
        fun deviceId(files: DeviceFiles): String {
            files.read(DEVICE_ID_FILE)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            val id = Uuid.random().toString()
            files.write(DEVICE_ID_FILE, id)
            return id
        }
    }
}
