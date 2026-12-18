package com.fetch.tv.core.player

import com.fetch.tv.data.repository.SkipInterval

/** The shared [ChapterRules.skipParts] as the TV's skip segments, from [ChapterRules.SKIP_PROVIDER]. */
fun ChapterRules.skipIntervals(chapters: List<Chapter>, durationMs: Long, isMovie: Boolean): List<SkipInterval> =
    skipParts(chapters, durationMs, isMovie).map {
        SkipInterval(startTime = it.startSec, endTime = it.endSec, type = it.type, provider = SKIP_PROVIDER)
    }
