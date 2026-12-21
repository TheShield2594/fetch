package com.fetch.tv.core.livetv

import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * How a live channel gets its stream (#1686). Channels are stepped through, so one starts as soon
 * as it can: the stream that last played on it is tried first, for [START_TIMEOUT_MS], and
 * otherwise the first playable answer is taken, whatever auto-play is set to for films and shows.
 */
object LiveChannelStreams {
    /**
     * How long the remembered stream has to show a picture before the addons are asked. Live
     * addresses often carry a token that has run out, and a dead one may just never answer.
     */
    const val START_TIMEOUT_MS = 8_000L

    /** A channel not watched for this long is asked for again. */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    /** After this many remembered streams of one host failed, that host's are not tried first again. */
    private const val MAX_HOST_FAILURES = 2

    /** Whether what is about to play is a channel: by its type, or because the guide opened it. */
    fun isChannel(contentType: String?, videoId: String?, season: Int?, episode: Int?): Boolean =
        LiveTvChannels.isLiveChannelPlayback(contentType, season, episode) ||
            (season == null && episode == null && LiveTvChannels.isLiveChannel(videoId))

    /** Where a channel's last played stream is kept, apart from the "Reuse last link" ones. */
    fun cacheKey(contentType: String, videoId: String): String = "live-channel|${contentType.lowercase()}|$videoId"

    /**
     * [settings] as they apply to a channel: the first playable stream of any addon, as soon as
     * one answers. The rules set for films and shows (a list to pick from, Best match, a pattern,
     * certain addons, the same release as last time) would only hold up a channel change.
     */
    fun settingsFor(settings: PlayerSettings): PlayerSettings = settings.copy(
        streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
        streamAutoPlayRegex = "",
        streamAutoPlaySelectedAddons = emptySet(),
        streamAutoPlayTimeoutSeconds = PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_UNLIMITED,
        streamAutoPlayPreferBingeGroupForNextEpisode = false,
        streamReuseLastLinkEnabled = false
    )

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

    // An addon whose addresses work once would cost every channel change the whole timeout, so a
    // host that keeps failing stops being tried first until the app restarts or one plays again.
    private val hostFailures = ConcurrentHashMap<String, Int>()

    fun worthTrying(url: String): Boolean = (hostFailures[hostOf(url) ?: return false] ?: 0) < MAX_HOST_FAILURES

    fun onRememberedFailed(url: String) {
        hostOf(url)?.let { host -> hostFailures.merge(host, 1, Int::plus) }
    }

    fun onRememberedPlayed(url: String) {
        hostOf(url)?.let(hostFailures::remove)
    }

    internal fun clearForTest() = hostFailures.clear()

    private fun hostOf(url: String): String? = runCatching { URI(url).host }.getOrNull()?.lowercase()
        ?: url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringAfterLast('@')
            .substringBefore(':').lowercase().takeIf { it.isNotBlank() }
}
