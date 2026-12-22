package com.fetch.tv.core.livetv

import android.util.Log
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.util.runSuspendCatching
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The reminder to show now, while the app is open (#1680). Nothing shows when Live TV is off for the
 * profile or the profile has limits: neither can open a channel, so a prompt must not be a way in.
 */
@Singleton
class LiveTvReminders internal constructor(
    enabled: Flow<Boolean>,
    restricted: Flow<Boolean>,
    reminders: Flow<List<LiveTvReminder>>,
    private val remove: suspend (key: String) -> Unit,
    private val clock: () -> Long
) {
    @Inject
    constructor(settings: LiveTvSettingsDataStore, parentalControls: ParentalControls) : this(
        enabled = settings.enabled,
        restricted = parentalControls.activeRestrictions.map { it.isRestricted },
        reminders = settings.reminders,
        remove = { key -> settings.removeReminder(key) },
        clock = System::currentTimeMillis
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    val due: Flow<LiveTvReminder?> = combine(enabled, restricted, reminders) { on, limited, list ->
        if (on && !limited) list else emptyList()
    }
        .distinctUntilChanged()
        .transformLatest { list ->
            while (true) {
                val now = clock()
                emit(LiveTvReminder.due(list, now))
                val next = LiveTvReminder.nextChangeMs(list, now) ?: awaitCancellation()
                // In short steps: the TV's clock can be set, and a delay doesn't count time asleep.
                delay((next - now).coerceIn(MIN_WAIT_MS, MAX_WAIT_MS))
            }
        }
        .distinctUntilChanged()

    /** [reminder] was answered, either way: it doesn't show again. */
    suspend fun done(reminder: LiveTvReminder) {
        runSuspendCatching { remove(reminder.key) }
            .onFailure { Log.w(TAG, "Couldn't remove a reminder: ${it.message}") }
    }

    /**
     * Readies the player for [reminder]'s channel, as the guide does for one opened there. Channel Up
     * and Down go on through the guide's channels when this one is among them.
     */
    fun onWatch(reminder: LiveTvReminder) {
        val channel = reminder.channel
        LiveTvChannels.markLive(channel.videoId)
        val lineup = LiveTvZapSession.lineup.value?.takeIf { it.channels.any { other -> other.key == channel.key } }
        LiveTvZapSession.start(lineup?.channels ?: listOf(channel), channel, lineup?.programs.orEmpty())
    }

    private companion object {
        const val TAG = "LiveTvReminders"
        const val MIN_WAIT_MS = 250L
        const val MAX_WAIT_MS = 30_000L
    }
}
