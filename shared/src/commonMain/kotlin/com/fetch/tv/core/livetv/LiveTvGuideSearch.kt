package com.fetch.tv.core.livetv

import com.fetch.tv.domain.livetv.LiveGuideWindow

/**
 * Search in the guide (#1689), for the Android TV and the Apple TV: a channel is found by its name or number, or by a programme that
 * hasn't ended. Every word has to be there, in any order and either case.
 */
object LiveTvGuideSearch {
    private fun words(query: String): List<String> = query.trim().split(WHITESPACE).filter { it.isNotEmpty() }

    private fun String.hasAll(words: List<String>): Boolean = words.all { contains(it, ignoreCase = true) }

    private fun nameMatches(channel: LiveTvChannel, words: List<String>): Boolean =
        channel.name.hasAll(words) || (words.size == 1 && channel.number == words.single())

    fun channels(
        channels: List<LiveTvChannel>,
        programs: Map<String, List<LiveTvProgram>>,
        query: String,
        fromMs: Long
    ): List<LiveTvChannel> {
        val words = words(query).ifEmpty { return channels }
        return channels.filter { channel ->
            nameMatches(channel, words) || programs[channel.key].orEmpty().any { it.endMs > fromMs && it.title.hasAll(words) }
        }
    }

    /**
     * Where the window goes to show what [query] found: null to stay, when a channel's name or
     * a programme in the window matches; otherwise the half hour the earliest later match starts in.
     */
    fun windowFor(
        channels: List<LiveTvChannel>,
        programs: Map<String, List<LiveTvProgram>>,
        query: String,
        windowStartMs: Long,
        nowMs: Long,
        widthMs: Long = LiveGuideWindow.WIDTH_MS
    ): Long? {
        val words = words(query).ifEmpty { return null }
        if (channels.any { nameMatches(it, words) }) return null
        val found = channels.flatMap { channel ->
            programs[channel.key].orEmpty().filter { it.endMs > nowMs && it.title.hasAll(words) }
        }
        if (found.any { it.endMs > windowStartMs && it.startMs < windowStartMs + widthMs }) return null
        val first = found.minByOrNull { it.startMs } ?: return null
        return LiveGuideWindow.clamp(LiveGuideWindow.startFor(first.startMs), nowMs)
    }

    private val WHITESPACE = Regex("\\s+")
}
