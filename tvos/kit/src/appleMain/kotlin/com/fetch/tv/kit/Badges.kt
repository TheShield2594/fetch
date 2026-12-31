package com.fetch.tv.kit

import com.fetch.tv.core.streams.CompiledStreamBadgeFilter
import com.fetch.tv.core.streams.StreamBadgeMatcher
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.core.streams.dedupeKey
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBadge

/**
 * An image badge on a source's row (a badge pack's "Dolby Vision", "Remux", …), drawn as on
 * the Android TV app: the image, on [fillColor] when the pack fills its tag, inside
 * [borderColor] when it outlines it. Colours are `AARRGGBB` hex.
 */
class BadgeSummary(
    val name: String,
    val imageURL: String,
    val fillColor: String?,
    val borderColor: String?
)

/** How the profile shows badges on the source list, synced from the website as on the Android TV app. */
class BadgeDisplay(
    /** The "SIZE 4.2 GB" chip. */
    val showFileSize: Boolean,
    /** The addon's logo, and its name, on each row. */
    val showAddonLogo: Boolean,
    /** Badges above the row's text rather than below it. */
    val badgesOnTop: Boolean
)

/** One of the profile's badge packs, for Settings › Playback › Badge packs. */
class BadgePackSummary(
    /** The address it came from, and what the kit's calls know it by. */
    val url: String,
    /** A short name: the address's host and file, or [url] itself where it isn't an address. */
    val name: String,
    /** The one pack the source list uses. */
    val isActive: Boolean,
    /** Whether it can be read again: a pack pasted or put together on the website has no address. */
    val canUpdate: Boolean,
    /** Its badges with a picture, each once. */
    val badges: List<BadgeSummary>
)

internal fun StreamBadgeRules.toPackSummaries(): List<BadgePackSummary> = normalized().imports.map { import ->
    BadgePackSummary(
        url = import.sourceUrl,
        name = badgePackName(import.sourceUrl),
        isActive = import.isActive,
        canUpdate = isWebAddress(import.sourceUrl),
        badges = import.filters.filter { it.isEnabled && it.imageURL.isNotBlank() }.distinctBy { it.imageURL }.map {
            StreamBadge(it.name, it.imageURL, it.tagColor, it.tagStyle, it.textColor, it.borderColor).toSummary()
        }
    )
}

internal fun isWebAddress(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

/** "example.com · badges" for https://example.com/packs/badges.json, as the desktop names them. */
internal fun badgePackName(url: String): String {
    if (!isWebAddress(url)) return url
    val address = url.substringAfter("://").substringBefore('#').substringBefore('?')
    val host = address.substringBefore('/').substringAfterLast('@').substringBefore(':')
    val file = address.substringAfter('/', "").split('/').lastOrNull { it.isNotBlank() }?.removeSuffix(".json")
    return if (file.isNullOrBlank() || file.length > 48) host else "$host · $file"
}

internal fun StreamBadgeSettings.toDisplay() =
    BadgeDisplay(showFileSizeBadges, showAddonLogo, badgePlacement == StreamBadgePlacement.TOP)

/** The profile's badge packs compiled once, then reused for every source until the packs change. */
internal class BadgeMatcher {
    private var compiledFor: StreamBadgeRules? = null
    private var filters: List<CompiledStreamBadgeFilter> = emptyList()

    fun filtersFor(rules: StreamBadgeRules): List<CompiledStreamBadgeFilter> {
        val normalized = rules.normalized()
        if (normalized != compiledFor) {
            filters = StreamBadgeMatcher.compile(normalized)
            compiledFor = normalized
        }
        return filters
    }
}

/**
 * [stream]'s badges: the ones its addon sent, then the ones the badge packs match, each once.
 * Only badges with an image, as the Android TV app shows only those.
 */
internal fun badgesFor(stream: Stream, filters: List<CompiledStreamBadgeFilter>): List<BadgeSummary> {
    val merged = LinkedHashMap<String, StreamBadge>()
    (stream.badges + StreamBadgeMatcher.matchedBadges(stream, filters)).forEach { badge ->
        val key = badge.dedupeKey()
        if (key !in merged) merged[key] = badge
    }
    return merged.values.filter { it.imageURL.isNotBlank() }.map { it.toSummary() }
}

private fun StreamBadge.toSummary() = BadgeSummary(
    name = name,
    imageURL = imageURL,
    fillColor = badgeColor(tagColor)?.takeIf { tagStyle.equals("filled", ignoreCase = true) },
    borderColor = badgeColor(borderColor)
)

/** "#RRGGBB" or "#AARRGGBB" as upper-case `AARRGGBB`; null for anything else, as on the Android TV app. */
internal fun badgeColor(value: String): String? {
    val hex = value.trim().removePrefix("#")
    val argb = when (hex.length) {
        6 -> "FF$hex"
        8 -> hex
        else -> return null
    }
    return argb.uppercase().takeIf { it.toLongOrNull(16) != null }
}
