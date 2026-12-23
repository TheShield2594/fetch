package com.fetch.desktop.tracking

import com.fetch.desktop.data.JsonFile
import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.OutboxKind
import com.fetch.tv.data.tracking.OutboxOutcome
import com.fetch.tv.data.tracking.TrackingOutbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * A profile's tracker writes that didn't get through, kept in its folder (`outbox.json`) so they
 * survive Fetch closing, as the TV's `ScrobbleOutbox` and the Apple TV's `KitOutbox` keep theirs:
 * finished plays and watched marks Trakt, Simkl or MDBList didn't take, and removals from
 * Continue Watching one of them or the website didn't. [send] tries them again when the profile
 * opens, every [TrackingOutbox.RETRY_INTERVAL_MS] while any wait, and after a write that got
 * through. Only [TrackingOutbox]'s age and attempt limits give up on one. While the file can't be
 * written they still wait in memory, and [onSaveFailed] is told once until a save works again.
 */
class TrackerOutbox(
    private val file: JsonFile<List<OutboxEntry>>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val onSaveFailed: (Throwable) -> Unit = {},
    private val send: suspend (OutboxEntry) -> OutboxOutcome
) {
    private val lock = Any()
    private val drainLock = Mutex()
    private var retry: Job? = null
    private var retryAt = 0L
    private var saveFailed = false
    private var kept: List<OutboxEntry> = runCatching { file.load() }.getOrDefault(emptyList())

    val entries: List<OutboxEntry> get() = synchronized(lock) { kept }

    /** Writes an Undo may still take back, by id, and when each may go. */
    private val heldUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Keeps [entry], replacing the same write still waiting; tried again with the next retry. */
    fun keep(entry: OutboxEntry) {
        change { TrackingOutbox.keep(it, entry) }
        schedule(TrackingOutbox.RETRY_INTERVAL_MS)
    }

    /** Keeps [entry] and sends it for the first time in [undoMs], unless it is [drop]ped by then. */
    fun holdFor(entry: OutboxEntry, undoMs: Long) {
        heldUntil[entry.id] = now() + undoMs
        change { TrackingOutbox.keep(it, entry) }
        schedule(undoMs)
    }

    /** Takes back writes that shouldn't be sent after all (an Undo, or the opposite mark made since). */
    fun drop(matching: (OutboxEntry) -> Boolean) = change { it.filterNot(matching) }

    /** Tries everything waiting now, one at a time; a drain already running finishes first. */
    fun drain(): Job? {
        if (entries.isEmpty()) return null
        return scope.launch {
            drainLock.withLock {
                change { TrackingOutbox.withoutExpired(it, now()) }
                for (entry in entries) {
                    // Taken back, or replaced by a newer write, while the ones before it were sent.
                    if (entries.none { it.id == entry.id }) continue
                    if (now() < (heldUntil[entry.id] ?: 0L)) continue
                    heldUntil.remove(entry.id)
                    val outcome = try {
                        send(entry)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        OutboxOutcome.FAILED
                    }
                    change { TrackingOutbox.after(it, entry, outcome, now()) }
                }
            }
            if (entries.isNotEmpty()) schedule(TrackingOutbox.RETRY_INTERVAL_MS)
        }
    }

    /** The next retry is in [inMs], or sooner when one already is. */
    private fun schedule(inMs: Long) {
        synchronized(lock) {
            val at = now() + inMs
            if (retry?.isActive == true && retryAt <= at) return
            retry?.cancel()
            retryAt = at
            retry = scope.launch {
                delay(inMs)
                synchronized(lock) { retry = null }
                drain()
            }
        }
    }

    private fun change(edit: (List<OutboxEntry>) -> List<OutboxEntry>) {
        val failure = synchronized(lock) {
            val updated = edit(kept)
            if (updated == kept) return
            kept = updated
            val error = runCatching { file.save(updated) }.exceptionOrNull()
            error.takeIf { !saveFailed }.also { saveFailed = error != null }
        }
        failure?.let(onSaveFailed)
    }

    companion object {
        /** Whether an entry waits to add [contentId]'s play to a history. */
        fun OutboxEntry.isPlayOf(provider: String, contentId: String, season: Int?, episode: Int?): Boolean =
            kind == OutboxKind.PLAY && this.provider == provider && this.contentId == contentId && this.season == season && this.episode == episode
    }
}

fun trackerOutboxFile(dir: File) = JsonFile(File(dir, "outbox.json"), ListSerializer(OutboxEntry.serializer())) { emptyList() }
