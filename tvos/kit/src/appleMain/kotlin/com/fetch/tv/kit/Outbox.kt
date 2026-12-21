package com.fetch.tv.kit

import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.OutboxOutcome
import com.fetch.tv.data.tracking.TrackingOutbox
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Each profile's tracker writes that didn't get through, kept in its folder (`outbox.json`) so
 * they survive the app quitting, as the Android TV's `ScrobbleOutbox` keeps them: a finished
 * episode AniList, MyAnimeList, Trakt, Simkl or MDBList didn't take, and a "Remove from Continue
 * Watching" one of them or the website didn't. They are tried again by [send] when the profile
 * opens, every [TrackingOutbox.RETRY_INTERVAL_MS] while they wait (at the next watch-state
 * refresh), and after any scrobble that got through; only [TrackingOutbox]'s age and attempt
 * limits give up on one. One for a profile that isn't open waits, without counting an attempt,
 * until it is. Use from the main thread.
 */
internal class KitOutbox(
    private val files: DeviceFiles,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val send: suspend (slot: Int, entry: OutboxEntry) -> OutboxOutcome
) {
    private val drainLock = Mutex()

    /** When each profile's outbox is next due to be tried; absent: at the next chance. */
    private val dueAt = HashMap<Int, Long>()

    fun entries(slot: Int): List<OutboxEntry> = TrackingOutbox.decode(files.read(path(slot)))

    /** Keeps [entry] for [slot], replacing the same write still waiting; tried again in a while. */
    fun keep(slot: Int, entry: OutboxEntry) {
        save(slot, TrackingOutbox.keep(entries(slot), entry))
        dueAt[slot] = now() + TrackingOutbox.RETRY_INTERVAL_MS
    }

    /** Tries [slot]'s waiting writes when they are due (at once after the profile opens). */
    fun drainIfDue(slot: Int) {
        if (now() < (dueAt[slot] ?: 0L)) return
        drain(slot)
    }

    /** [slot]'s waiting writes are worth trying at the next chance (the profile opened, or the app came back). */
    fun dueNow(slot: Int) {
        dueAt.remove(slot)
    }

    /** Tries [slot]'s waiting writes now, one at a time (a drain already running finishes first). */
    fun drain(slot: Int) {
        if (entries(slot).isEmpty()) return
        dueAt[slot] = now() + TrackingOutbox.RETRY_INTERVAL_MS
        scope.launch {
            drainLock.withLock {
                val kept = entries(slot)
                val live = TrackingOutbox.withoutExpired(kept, now())
                if (live.size != kept.size) save(slot, live)
                for (entry in live) {
                    val outcome = try {
                        send(slot, entry)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        OutboxOutcome.FAILED
                    }
                    // Read again: a write kept meanwhile replaced this one, or joined it.
                    save(slot, TrackingOutbox.after(entries(slot), entry, outcome, now()))
                }
            }
        }
    }

    private fun save(slot: Int, entries: List<OutboxEntry>) {
        files.write(path(slot), if (entries.isEmpty()) null else TrackingOutbox.encode(entries))
    }

    private fun path(slot: Int) = DeviceProfile.folderOf(slot) + FILE

    companion object {
        const val FILE = "outbox.json"
    }
}
