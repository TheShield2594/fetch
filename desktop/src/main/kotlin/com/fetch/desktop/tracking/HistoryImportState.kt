package com.fetch.desktop.tracking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.TrackingService
import com.fetch.desktop.TrackingState
import com.fetch.desktop.WatchTime
import com.fetch.desktop.mdblist.MdbListTracker
import com.fetch.desktop.website.FetchWebsiteTracker
import com.fetch.tv.core.tracking.HistoryImportResult
import com.fetch.tv.core.tracking.HistoryImportTarget
import com.fetch.tv.core.tracking.StremioImporter
import com.fetch.tv.core.tracking.StremioLinkException
import com.fetch.tv.core.tracking.TrackerImportTarget
import com.fetch.tv.core.tracking.TrackingImportSnapshot
import com.fetch.tv.core.tracking.TrackingImportSnapshots
import com.fetch.tv.core.tracking.importHistory
import com.fetch.tv.core.tracking.importPlaybackTarget
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.stremio.StremioAccountClient
import com.fetch.tv.data.stremio.StremioLinkCode
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.WatchedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Somewhere watch history can be imported from; all but [STREMIO] can be imported into. */
enum class ImportPlace(val label: String, val source: WatchProgressSourceOption? = null) {
    WEBSITE("Fetch website", WatchProgressSourceOption.FETCH_WEBSITE),
    TRAKT("Trakt", WatchProgressSourceOption.TRAKT),
    SIMKL("Simkl", WatchProgressSourceOption.SIMKL),
    MDBLIST("MDBList", WatchProgressSourceOption.MDBLIST),
    DEVICE("This computer"),
    /** An account signed in with a link code for the import alone, read once and signed out. */
    STREMIO("Stremio account");

    /** [label] in the middle of a sentence; the others are names. */
    val inSentence: String get() = if (this == DEVICE) "this computer" else label
}

sealed interface ImportStatus {
    data object Idle : ImportStatus
    data class Running(val source: ImportPlace, val target: ImportPlace) : ImportStatus
    data class Done(
        val source: ImportPlace,
        val target: ImportPlace,
        val result: HistoryImportResult,
        /** Stremio didn't confirm the sign-out afterwards; the import itself finished. */
        val signOutUnconfirmed: Boolean = false
    ) : ImportStatus
    data class Failed(val source: ImportPlace, val target: ImportPlace) : ImportStatus
}

/** The Stremio sign-in on screen; [code] is null until Stremio has given one. */
sealed interface StremioLink {
    data class Waiting(val code: StremioLinkCode?) : StremioLink
    data class Failed(val reason: StremioLinkException.Reason) : StremioLink
}

/**
 * Settings › Tracking › Import from another source, as on the TV apps: copies the watched history
 * and resume points of another place this profile has into its source of truth (the watch progress
 * source it uses while that is connected, else this computer), by the shared [importHistory]:
 * marks are only added, a newer resume point is kept, and nothing is removed.
 *
 * It belongs to one profile and writes through that profile's own trackers and files. Another
 * profile opening ends [scope], and with it an import still running; what was written stays.
 */
class HistoryImportState(
    private val scope: CoroutineScope,
    private val tracking: TrackingState,
    private val mdbList: MdbListTracker,
    private val website: FetchWebsiteTracker,
    private val stremio: StremioAccountClient,
    private val available: () -> Set<WatchProgressSourceOption>,
    private val effectiveSource: () -> WatchProgressSourceOption,
    private val progress: () -> ProgressFile,
    private val saveProgress: (ProgressFile) -> Unit,
    /** A series' episodes from the profile's addons, for placing Stremio's watched marks. */
    private val episodes: suspend (id: String) -> List<Video>?,
    /** Something was imported: read the trackers and the website again. */
    private val onImported: () -> Unit = {},
    now: () -> Long = System::currentTimeMillis
) {
    var status: ImportStatus by mutableStateOf(ImportStatus.Idle)
        private set
    var stremioLink: StremioLink? by mutableStateOf(null)
        private set

    private val stremioImporter = StremioImporter(stremio, now)
    private var stremioJob: Job? = null

    val running: ImportStatus.Running? get() = status as? ImportStatus.Running

    /** The profile's source of truth: what an import writes into. */
    val target: ImportPlace
        get() {
            val source = effectiveSource()
            return if (source in available()) ImportPlace.entries.first { it.source == source } else ImportPlace.DEVICE
        }

    /** Every place to import from: each connected one but the [target], and always Stremio. */
    val sources: List<ImportPlace>
        get() {
            val connected = available()
            return ImportPlace.entries.filter { it != target && (it.source == null || it.source in connected) }
        }

    fun start(from: ImportPlace) {
        if (running != null) return
        if (from == ImportPlace.STREMIO) return startStremio()
        val into = target
        if (from == into) return
        status = ImportStatus.Running(from, into)
        scope.launch { finish(from, into) { ImportStatus.Done(from, into, importHistory(read(from), writer(into))) } }
    }

    /** Shows a Stremio link code and waits for its approval; the import then runs by itself. */
    private fun startStremio() {
        stremioJob?.cancel()
        stremioLink = StremioLink.Waiting(null)
        stremioJob = scope.launch {
            val authKey = try {
                val code = stremio.createLinkCode()
                stremioLink = StremioLink.Waiting(code)
                stremioImporter.awaitApproval(code.code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stremioLink = StremioLink.Failed((e as? StremioLinkException)?.reason ?: StremioLinkException.Reason.NETWORK)
                return@launch
            }
            var signedOut = false
            try {
                stremioLink = null
                // Another import may have begun while the phone approved: the session still ends.
                if (running != null) return@launch
                val into = target
                status = ImportStatus.Running(ImportPlace.STREMIO, into)
                finish(ImportPlace.STREMIO, into) {
                    val result = importHistory(stremioImporter.read(authKey, episodes), writer(into))
                    signedOut = true
                    ImportStatus.Done(ImportPlace.STREMIO, into, result, signOutUnconfirmed = !stremioImporter.signOut(authKey))
                }
            } finally {
                if (!signedOut) stremioImporter.signOut(authKey)
            }
        }
    }

    /** Stops waiting for a Stremio code, or puts away why that failed. */
    fun cancelStremio() {
        stremioJob?.takeIf { stremioLink != null }?.cancel()
        stremioLink = null
    }

    /** Puts away how the last import went. */
    fun acknowledge() {
        if (running == null) status = ImportStatus.Idle
    }

    private suspend fun finish(from: ImportPlace, into: ImportPlace, import: suspend () -> ImportStatus.Done) {
        status = try {
            import()
        } catch (e: CancellationException) {
            status = ImportStatus.Idle
            throw e
        } catch (_: Exception) {
            ImportStatus.Failed(from, into)
        }
        // After a failure too: part of it may have been written.
        onImported()
    }

    private suspend fun read(place: ImportPlace): TrackingImportSnapshot = when (place) {
        ImportPlace.DEVICE -> TrackingImportSnapshots.fromProgress(progress())
        ImportPlace.WEBSITE -> {
            // One held from before may lack what another device has marked since. A write landing
            // meanwhile turns the first read away.
            check(website.refresh(force = true) || website.refresh(force = true)) { "The Fetch website couldn't be read" }
            val snapshot = website.snapshot ?: error("The Fetch website couldn't be read")
            check(!snapshot.locked) { "The profile is locked on the Fetch website" }
            TrackingImportSnapshots.fromWebsite(snapshot)
        }
        ImportPlace.TRAKT, ImportPlace.SIMKL, ImportPlace.MDBLIST -> writer(place).read()
        ImportPlace.STREMIO -> error("Stremio is read with a link code")
    }

    /**
     * The account an import began with, by [identity]'s answer then: it doesn't go on into another
     * one connected while it runs. What is left counts as not taken.
     */
    private class BoundAccount(private val identity: () -> Any?) {
        private val began = identity()

        fun same(): Boolean = identity() == began

        /** Called with the sign-in in hand: a request signed in again after a 401 may hold another account's. */
        fun verify() = check(same()) { "Another account was connected" }
    }

    private fun writer(place: ImportPlace): HistoryImportTarget = when (place) {
        ImportPlace.TRAKT -> {
            val account = BoundAccount { tracking.connection(TrackingService.TRAKT) }
            TrackerImportTarget(
                snapshot = { tracking.withTrakt { TrackingImportSnapshots.fromRemote(playback(it), watched(it), WatchProgressSourceOption.TRAKT.key) } },
                sameAccount = account::same,
                addToHistory = { marks -> tracking.withTrakt { account.verify(); addAllToHistory(it, marks) } },
                pause = { item, percent -> tracking.withTrakt { account.verify(); scrobble(it, ScrobbleAction.PAUSE, item, percent) } != null }
            )
        }
        ImportPlace.SIMKL -> {
            val account = BoundAccount { tracking.connection(TrackingService.SIMKL) }
            TrackerImportTarget(
                snapshot = { tracking.withSimkl { TrackingImportSnapshots.fromRemote(playback(it), watched(it), WatchProgressSourceOption.SIMKL.key) } },
                sameAccount = account::same,
                addToHistory = { marks -> tracking.withSimkl { account.verify(); addAllToHistory(it, marks) } },
                pause = { item, percent -> tracking.withSimkl { account.verify(); scrobble(it, ScrobbleAction.PAUSE, item, percent) } != null }
            )
        }
        ImportPlace.MDBLIST -> {
            val account = BoundAccount { mdbList.accountId }
            TrackerImportTarget(
                snapshot = mdbList::importSnapshot,
                sameAccount = account::same,
                addToHistory = { marks -> mdbList.addAllToHistory(marks, account::verify) },
                pause = { item, percent -> mdbList.importResumePoint(item, percent, account::verify) }
            )
        }
        ImportPlace.WEBSITE -> WebsiteTarget()
        ImportPlace.DEVICE -> DeviceTarget()
        ImportPlace.STREMIO -> error("Stremio is never imported into")
    }

    private inner class DeviceTarget : HistoryImportTarget {
        override suspend fun read() = this@HistoryImportState.read(ImportPlace.DEVICE)

        override suspend fun writeWatched(items: List<WatchedItem>): Int {
            val (after, marked, _) = TrackingImportSnapshots.intoProgress(progress(), items, emptyList())
            saveProgress(after)
            return marked
        }

        override suspend fun writeProgress(points: List<WatchProgress>): Int {
            val (after, _, resumed) = TrackingImportSnapshots.intoProgress(progress(), emptyList(), points)
            saveProgress(after)
            return resumed
        }
    }

    /** The Fetch website, by the rules the Apple TV's import follows (docs/architecture/watch-sync.md). */
    private inner class WebsiteTarget : HistoryImportTarget {
        override suspend fun read() = this@HistoryImportState.read(ImportPlace.WEBSITE)

        override suspend fun writeWatched(items: List<WatchedItem>): Int = items.count { item ->
            val target = importPlaybackTarget(item.contentId, item.contentType, item.title, item.poster, item.season, item.episode)
            target != null && quietly {
                val known = item.watchedAt > 0
                website.setWatched(target, true, WatchTime(if (known) item.watchedAt else System.currentTimeMillis(), dateUnknown = !known))
            }
        }

        // Counted only when the website took it: one that fails isn't kept to send again.
        override suspend fun writeProgress(points: List<WatchProgress>): Int = points.count { point ->
            val target = importPlaybackTarget(point.contentId, point.contentType, point.name, point.poster, point.season, point.episode)
            target != null && quietly { website.importPosition(target, point) }
        }
    }

    private suspend fun quietly(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
