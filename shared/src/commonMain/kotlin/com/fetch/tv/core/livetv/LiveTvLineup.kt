package com.fetch.tv.core.livetv

/**
 * The guide's channels in order, as the player sees them (#751): what Channel Up and Down step
 * through, what a typed number tunes, and the last channel. The guide hands it over when it tunes
 * a channel; it is kept in memory for the session.
 */
data class LiveTvLineup(
    val channels: List<LiveTvChannel>,
    val currentKey: String,
    val previousKey: String? = null,
    /** The guide as loaded when the lineup was handed over, by channel key, for now/next. */
    val programs: Map<String, List<LiveTvProgram>> = emptyMap()
) {
    val current: LiveTvChannel? get() = channels.firstOrNull { it.key == currentKey }
    val previous: LiveTvChannel? get() = previousKey?.let { key -> channels.firstOrNull { it.key == key } }

    /** [delta] channels on from the current one, wrapping at either end. */
    fun step(delta: Int): LiveTvChannel? {
        if (channels.isEmpty()) return null
        val index = channels.indexOfFirst { it.key == currentKey }.takeIf { it >= 0 } ?: return channels.first()
        return channels[(index + delta).mod(channels.size)]
    }

    /**
     * Whether channels go by their place in the list (1 is the first): only when none has a number
     * of its own, as addon channels often don't. Mixing the two would let a typed number mean a
     * numbered channel and the place the banner showed for another at once.
     */
    private val numbersByPosition: Boolean = channels.none { !it.number.isNullOrBlank() }

    /**
     * The channel a typed [entry] means: the one with that channel number, or, when no channel has
     * one, the one at that place in the list.
     */
    fun byNumber(entry: String): LiveTvChannel? {
        val typed = numberKey(entry) ?: return null
        if (!numbersByPosition) return channels.firstOrNull { channel -> channel.number?.let(::numberKey) == typed }
        val position = typed.toIntOrNull() ?: return null
        return channels.getOrNull(position - 1)
    }

    /** Whether a channel has a number with a point in it, such as 7.1. */
    val hasSubchannels: Boolean get() = channels.any { it.number?.contains('.') == true }

    /** A channel number without leading zeros, "0" for one that is all zeros; null when blank. */
    private fun numberKey(number: String): String? {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) return null
        return trimmed.trimStart('0').ifEmpty { "0" }
    }

    /**
     * The number shown for [channel]: its own, or its place in the list when channels go by place;
     * null for a channel without a number among numbered ones, which typing can't reach.
     */
    fun numberOf(channel: LiveTvChannel): String? {
        channel.number?.takeIf { it.isNotBlank() }?.let { return it }
        if (!numbersByPosition) return null
        return (channels.indexOfFirst { it.key == channel.key } + 1).takeIf { it > 0 }?.toString()
    }

    /** What's on [channel] at [nowMs], and what's next. */
    fun nowAndNext(channel: LiveTvChannel, nowMs: Long): Pair<LiveTvProgram?, LiveTvProgram?> {
        val list = programs[channel.key].orEmpty().sortedBy { it.startMs }
        val now = list.firstOrNull { nowMs >= it.startMs && nowMs < it.endMs }
        val next = list.firstOrNull { it.startMs >= (now?.endMs ?: nowMs) }
        return now to next
    }

    /**
     * Whether [channel]'s now/next is known at [nowMs]: something is on, with something after it.
     * A long session runs past the guide it started with (#1688).
     */
    fun hasNowAndNext(channel: LiveTvChannel, nowMs: Long): Boolean {
        val (now, next) = nowAndNext(channel, nowMs)
        return now != null && next != null
    }

    /**
     * The lineup with [loaded] added to its guide: a programme read again replaces the one at the
     * same start, and those over by [nowMs] are dropped.
     */
    fun withPrograms(loaded: List<LiveTvProgram>, nowMs: Long): LiveTvLineup {
        if (loaded.isEmpty()) return this
        val merged = programs.toMutableMap()
        loaded.groupBy { it.channelKey }.forEach { (key, fresh) ->
            val starts = fresh.mapTo(HashSet()) { it.startMs }
            merged[key] = (programs[key].orEmpty().filter { it.startMs !in starts } + fresh)
                .filter { it.endMs > nowMs }
                .sortedBy { it.startMs }
        }
        return copy(programs = merged)
    }

    fun tunedTo(channel: LiveTvChannel): LiveTvLineup =
        if (channel.key == currentKey) this else copy(currentKey = channel.key, previousKey = currentKey)
}
