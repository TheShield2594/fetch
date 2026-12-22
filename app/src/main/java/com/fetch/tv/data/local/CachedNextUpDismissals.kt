package com.fetch.tv.data.local

/** Whether a dismissal hides this cached Next Up card. */
fun NextUpDismissals.hides(cached: CachedNextUpItem): Boolean = hides(
    contentId = cached.contentId,
    seedSeason = cached.seedSeason,
    seedEpisode = cached.seedEpisode,
    season = cached.season,
    episode = cached.episode,
    hasAired = knownAired(cached.hasAired, cached.released, cached.releaseTimestamp)
)
