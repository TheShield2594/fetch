package com.fetch.tv.core.livetv

/**
 * Whether the stream that last played on a live channel is worth trying first (the Android TV's
 * `LiveChannelStreams`, #1686), for the desktop and the Apple TV. Channels are stepped through, so
 * one starts as soon as it can: its last stream for [START_TIMEOUT_MS], and otherwise the first
 * playable answer of any addon or server.
 */
class LiveStreamMemory {
    // An addon whose addresses work once would cost every channel change the whole timeout, so a
    // host that keeps failing stops being tried first until the app restarts or one plays again.
    private val hostFailures = HashMap<String, Int>()

    fun worthTrying(url: String): Boolean = canRemember(url) && (hostFailures[hostOf(url)] ?: 0) < MAX_HOST_FAILURES

    fun failed(url: String) {
        val host = hostOf(url) ?: return
        hostFailures[host] = (hostFailures[host] ?: 0) + 1
    }

    fun played(url: String) {
        hostOf(url)?.let(hostFailures::remove)
    }

    companion object {
        /**
         * How long the remembered stream has to show a picture before the sources are asked. Live
         * addresses often carry a token that has run out, and a dead one may just never answer.
         */
        const val START_TIMEOUT_MS = 8_000L

        /** A channel not watched for this long is asked for again. */
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /** The waits before each try to pick up a channel that dropped, as on the Android TV. */
        val RECONNECT_DELAYS_MS = listOf(1_000L, 2_000L, 4_000L)

        private const val MAX_HOST_FAILURES = 2

        /** Where a channel's last played stream is kept, apart from the "Reuse last link" ones. */
        fun cacheKey(type: String, videoId: String): String = "live-channel|${type.lowercase()}|$videoId"

        /**
         * Whether [url] can be opened again later. A YouTube address is minted for one viewing, and
         * only web addresses mean anything after the app restarts.
         */
        fun canRemember(url: String): Boolean {
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return false
            val host = hostOf(url) ?: return false
            return !host.endsWith("googlevideo.com") && host != "localhost" && host != "127.0.0.1"
        }

        private fun hostOf(url: String): String? =
            url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringAfterLast('@')
                .substringBefore(':').lowercase().takeIf { it.isNotBlank() }
    }
}
