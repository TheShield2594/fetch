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
    return merged.values.filter { it.imageURL.isNotBlank() }.map { badge ->
        BadgeSummary(
            name = badge.name,
            imageURL = badge.imageURL,
            fillColor = badgeColor(badge.tagColor)?.takeIf { badge.tagStyle.equals("filled", ignoreCase = true) },
            borderColor = badgeColor(badge.borderColor)
        )
    }
}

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
