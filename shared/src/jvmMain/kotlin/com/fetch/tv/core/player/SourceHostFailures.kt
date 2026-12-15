package com.fetch.tv.core.player

import com.fetch.tv.domain.model.Stream
import java.net.URI

/**
 * Start-up failures per host for one title, so the next-source fallback stops spending its
 * attempts on a host that is down or refusing requests (#970). The top of a Best match ranking
 * is often several files from one debrid service or resolver: once [thresholdFor] distinct
 * streams from a host have failed, the rest of that host's streams are passed over while a
 * stream from another host is left.
 *
 * Not thread-safe: the player touches it from its main thread only.
 */
class SourceHostFailures {
    private val failedByHost = mutableMapOf<String, MutableSet<String>>()
    private val perFileResolverHosts = mutableSetOf<String>()

    /** Counts the stream at [url] (identified by [streamKey]) as failed to start. */
    fun record(url: String?, streamKey: String, addonName: String?) {
        val host = hostOf(url) ?: return
        failedByHost.getOrPut(host) { mutableSetOf() } += streamKey
        if (isPerFileResolver(host, addonName)) perFileResolverHosts += host
    }

    /** Whether [stream]'s host has failed often enough that its other streams are passed over. */
    fun isHostExhausted(stream: Stream): Boolean {
        val host = hostOf(stream.getStreamUrl()) ?: return false
        val failed = failedByHost[host]?.size ?: return false
        val resolver = host in perFileResolverHosts || isPerFileResolver(host, stream.addonName)
        return failed >= thresholdFor(resolver)
    }

    fun failedCount(url: String?): Int = hostOf(url)?.let { failedByHost[it]?.size } ?: 0

    /** A stream picked by hand, or another title: every host starts afresh. */
    fun clear() {
        failedByHost.clear()
        perFileResolverHosts.clear()
    }

    companion object {
        /** Distinct failed streams before an ordinary host is passed over. */
        const val HOST_THRESHOLD = 2

        /**
         * The same for a per-file resolver (Torrentio, Comet, …): each of its links resolves one
         * file on the user's debrid service, so one uncached file says little about the next.
         */
        const val RESOLVER_THRESHOLD = 4

        private val RESOLVER_MARKERS = listOf(
            "torrentio", "comet", "mediafusion", "aiostreams", "stremthru",
            "jackettio", "knightcrawler", "debridio"
        )

        fun thresholdFor(perFileResolver: Boolean): Int =
            if (perFileResolver) RESOLVER_THRESHOLD else HOST_THRESHOLD

        /** The URL's host, lowercased and without a leading "www."; null for no usable host. */
        fun hostOf(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val host = runCatching { URI(url.trim()).host }.getOrNull()
                ?: return null
            return host.lowercase().removePrefix("www.").takeIf { it.isNotBlank() }
        }

        fun isPerFileResolver(host: String?, addonName: String?): Boolean {
            val haystack = "${host.orEmpty()} ${addonName.orEmpty()}".lowercase()
            return RESOLVER_MARKERS.any { it in haystack }
        }
    }
}
