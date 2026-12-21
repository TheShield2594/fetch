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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A programme this profile asked to be told about (#1680), with all it takes to tune to its channel
 * without the guide: by the time it starts, the guide it was picked from is long gone.
 */
@Serializable
data class LiveTvReminder(
    val sourceKey: String,
    val videoId: String,
    val type: String,
    val channelName: String,
    val channelNumber: String? = null,
    val channelLogo: String? = null,
    val title: String,
    val startMs: Long,
    val endMs: Long
) {
    val channel: LiveTvChannel
        get() = LiveTvChannel(
            sourceKey = sourceKey,
            videoId = videoId,
            type = type,
            name = channelName,
            number = channelNumber,
            logo = channelLogo
        )

    val key: String get() = keyOf(channel.key, startMs)

    companion object {
        /** One reminder per slot of a channel: a guide that renames the programme keeps it. */
        fun keyOf(channelKey: String, startMs: Long): String = "$channelKey|$startMs"

        fun of(channel: LiveTvChannel, program: LiveTvProgram) = LiveTvReminder(
            sourceKey = channel.sourceKey,
            videoId = channel.videoId,
            type = channel.type,
            channelName = channel.name,
            channelNumber = channel.number,
            channelLogo = channel.logo,
            title = program.title,
            startMs = program.startMs,
            endMs = program.endMs
        )

        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(serializer())

        internal fun decode(raw: String?): List<LiveTvReminder> =
            raw?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

        internal fun encode(reminders: List<LiveTvReminder>): String = json.encodeToString(serializer, reminders)

        /** [reminders] with [reminder] added, or taken out when it was set; past ones are dropped. */
        internal fun toggled(reminders: List<LiveTvReminder>, reminder: LiveTvReminder, nowMs: Long): List<LiveTvReminder> {
            val current = upcoming(reminders, nowMs)
            return if (current.any { it.key == reminder.key }) {
                current.filterNot { it.key == reminder.key }
            } else {
                (current + reminder).sortedBy { it.startMs }.take(MAX_REMINDERS)
            }
        }

        /** Those whose programme hasn't ended by [nowMs]. */
        internal fun upcoming(reminders: List<LiveTvReminder>, nowMs: Long): List<LiveTvReminder> =
            reminders.filter { it.endMs > nowMs }

        /**
         * The reminder to show at [nowMs]: the earliest whose programme is on. One that started
         * while the app was closed still shows, as there is something left to watch.
         */
        internal fun due(reminders: List<LiveTvReminder>, nowMs: Long): LiveTvReminder? =
            reminders.filter { nowMs in it.startMs until it.endMs }.minByOrNull { it.startMs }

        /** When [due] can next change after [nowMs]: a start or an end; null when nothing is left. */
        internal fun nextChangeMs(reminders: List<LiveTvReminder>, nowMs: Long): Long? =
            reminders.flatMap { listOf(it.startMs, it.endMs) }.filter { it > nowMs }.minOrNull()

        /** A guide reaches a day ahead, so nobody gets here by hand; it only bounds what is stored. */
        internal const val MAX_REMINDERS = 200
    }
}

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
