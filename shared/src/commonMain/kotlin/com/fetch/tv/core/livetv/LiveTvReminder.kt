package com.fetch.tv.core.livetv

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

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

        fun decode(raw: String?): List<LiveTvReminder> =
            raw?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

        fun encode(reminders: List<LiveTvReminder>): String = json.encodeToString(serializer, reminders)

        /** [reminders] with [reminder] added, or taken out when it was set; past ones are dropped. */
        fun toggled(reminders: List<LiveTvReminder>, reminder: LiveTvReminder, nowMs: Long): List<LiveTvReminder> {
            val current = upcoming(reminders, nowMs)
            return if (current.any { it.key == reminder.key }) {
                current.filterNot { it.key == reminder.key }
            } else {
                (current + reminder).sortedBy { it.startMs }.take(MAX_REMINDERS)
            }
        }

        /** Those whose programme hasn't ended by [nowMs]. */
        fun upcoming(reminders: List<LiveTvReminder>, nowMs: Long): List<LiveTvReminder> =
            reminders.filter { it.endMs > nowMs }

        /**
         * The reminder to show at [nowMs]: the earliest whose programme is on. One that started
         * while the app was closed still shows, as there is something left to watch.
         */
        fun due(reminders: List<LiveTvReminder>, nowMs: Long): LiveTvReminder? =
            reminders.filter { nowMs in it.startMs until it.endMs }.minByOrNull { it.startMs }

        /** When [due] can next change after [nowMs]: a start or an end; null when nothing is left. */
        fun nextChangeMs(reminders: List<LiveTvReminder>, nowMs: Long): Long? =
            reminders.flatMap { listOf(it.startMs, it.endMs) }.filter { it > nowMs }.minOrNull()

        /** A guide reaches a day ahead, so nobody gets here by hand; it only bounds what is stored. */
        const val MAX_REMINDERS = 200
    }
}
