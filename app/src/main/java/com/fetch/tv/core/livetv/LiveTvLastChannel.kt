package com.fetch.tv.core.livetv

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The channel last watched on this TV, with all it takes to tune to it without the guide: the
 * player's lineup is rebuilt from it after the system closed the app (#1688), and Live TV can
 * start on it (#1695).
 */
@Serializable
data class LiveTvLastChannel(
    val sourceKey: String,
    val videoId: String,
    val type: String,
    val name: String,
    val number: String? = null,
    val logo: String? = null
) {
    val channel: LiveTvChannel
        get() = LiveTvChannel(sourceKey = sourceKey, videoId = videoId, type = type, name = name, number = number, logo = logo)

    companion object {
        fun of(channel: LiveTvChannel) = LiveTvLastChannel(
            sourceKey = channel.sourceKey,
            videoId = channel.videoId,
            type = channel.type,
            name = channel.name,
            number = channel.number,
            logo = channel.logo
        )

        private val json = Json { ignoreUnknownKeys = true }

        internal fun decode(raw: String?): LiveTvLastChannel? =
            raw?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }

        internal fun encode(channel: LiveTvLastChannel): String = json.encodeToString(serializer(), channel)
    }
}
