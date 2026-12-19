package com.fetch.tv.core.player

import com.fetch.tv.domain.model.ProxyHeaders
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The link that last played a movie or episode ("Reuse last link"), as the Android TV and the
 * desktop app keep it: enough to play it again and to say what it is.
 */
@Serializable
data class RememberedLink(
    val url: String,
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val addonName: String = "",
    /**
     * The id of the installed addon that gave the link: it is offered again only while that addon
     * is on the profile (another addon with the same name doesn't count). Null for links saved
     * before it was kept, which aren't offered.
     */
    val addonId: String? = null,
    val addonLogo: String? = null,
    val filename: String? = null,
    val bingeGroup: String? = null,
    val videoSize: Long? = null,
    val infoHash: String? = null,
    /** The addon's audio correction for this file (`behaviorHints.audioDelayMs`), as the Android TV keeps it. */
    val audioDelayMs: Int? = null,
    /** The request headers the link needs (`behaviorHints.proxyHeaders.request`), as the Android TV keeps them. */
    val requestHeaders: Map<String, String>? = null,
    val savedAtMs: Long,
) {
    /** The stream again, to play it and to rank or label it like any other source. */
    fun toStream(): Stream = Stream(
        name = name,
        title = title,
        description = description,
        url = url,
        ytId = null,
        infoHash = infoHash,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = bingeGroup,
            countryWhitelist = null,
            proxyHeaders = requestHeaders?.let { ProxyHeaders(request = it, response = null) },
            videoSize = videoSize,
            filename = filename,
            audioDelayMs = audioDelayMs
        ),
        addonName = addonName,
        addonLogo = addonLogo
    )

    companion object {
        /** Null for what can't be played again later: a media server's files, and links without a web address. */
        fun of(stream: Stream, nowMs: Long, addonId: String? = null): RememberedLink? {
            if (stream.serverTarget != null) return null
            val url = stream.url?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                ?: return null
            return RememberedLink(
                url = url,
                name = stream.name,
                title = stream.title,
                description = stream.description,
                addonName = stream.addonName,
                addonId = addonId,
                addonLogo = stream.addonLogo,
                filename = stream.behaviorHints?.filename,
                bingeGroup = stream.behaviorHints?.bingeGroup,
                videoSize = stream.behaviorHints?.videoSize,
                infoHash = stream.infoHash,
                audioDelayMs = stream.behaviorHints?.audioDelayMs,
                requestHeaders = stream.behaviorHints?.proxyHeaders?.request?.takeIf { it.isNotEmpty() },
                savedAtMs = nowMs
            )
        }
    }
}

/**
 * A show's binge group (an addon's `behaviorHints.bingeGroup`: the same addon, quality and
 * release), with the file name and info hash of the episode that played, as the Android TV keeps
 * it for "Reuse binge group".
 */
@Serializable
data class RememberedBingeGroup(val group: String, val filename: String? = null, val infoHash: String? = null) {
    companion object {
        fun of(stream: Stream): RememberedBingeGroup? {
            val group = stream.behaviorHints?.bingeGroup?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return RememberedBingeGroup(group, stream.behaviorHints.filename, stream.infoHash)
        }
    }
}

/**
 * One profile's remembered links (by video id: a movie's id or an episode's) and binge groups (by
 * show id). [owner] is whose they are, so a device profile slot that now holds another profile
 * starts with none.
 */
@Serializable
data class StreamLinkMemory(
    val owner: String = "",
    val links: Map<String, RememberedLink> = emptyMap(),
    val bingeGroups: Map<String, RememberedBingeGroup> = emptyMap(),
) {
    /** [videoId]'s link if it was saved less than [maxAgeHours] ago. */
    fun validLink(videoId: String, maxAgeHours: Int, nowMs: Long): RememberedLink? {
        val link = links[videoId] ?: return null
        return link.takeIf { nowMs - link.savedAtMs in 0..maxAgeHours * HOUR_MS }
    }

    /**
     * With [stream] as the link that played [videoId] (call it once playback has really started).
     * [reusedSavedAtMs] is when the link it was replayed from was saved: that link keeps its age,
     * so replaying it doesn't stretch its expiry (a debrid link still dies when it would have).
     * [addonId] is the installed addon that gave it. The newest [MAX_LINKS] are kept.
     */
    fun withLink(
        videoId: String,
        stream: Stream,
        nowMs: Long,
        reusedSavedAtMs: Long? = null,
        addonId: String? = null
    ): StreamLinkMemory {
        val fresh = RememberedLink.of(stream, nowMs, addonId) ?: return this
        val link = if (reusedSavedAtMs != null) fresh.copy(savedAtMs = minOf(reusedSavedAtMs, fresh.savedAtMs)) else fresh
        val kept = (mapOf(videoId to link) + (links - videoId)).entries
            .sortedByDescending { it.value.savedAtMs }
            .take(MAX_LINKS)
            .associate { it.key to it.value }
        return copy(links = kept)
    }

    /** Without [videoId]'s link; with [url], only while that is still the link kept (it failed to open). */
    fun withoutLink(videoId: String, url: String? = null): StreamLinkMemory {
        val link = links[videoId] ?: return this
        if (url != null && link.url != url) return this
        return copy(links = links - videoId)
    }

    /** With [showId]'s binge group replaced by [stream]'s, or forgotten when it has none, as the Android TV does. */
    fun withBingeGroup(showId: String, stream: Stream): StreamLinkMemory {
        val hint = RememberedBingeGroup.of(stream)
        return copy(bingeGroups = if (hint == null) bingeGroups - showId else bingeGroups + (showId to hint))
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val MAX_LINKS = 200
        private const val HOUR_MS = 3_600_000L
        private val json = Json { ignoreUnknownKeys = true }

        /** What [text] holds for [owner]; empty when it's missing, unreadable, or someone else's. */
        fun decode(text: String?, owner: String): StreamLinkMemory {
            val read = text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
            return if (read == null || read.owner != owner) StreamLinkMemory(owner) else read
        }
    }
}
