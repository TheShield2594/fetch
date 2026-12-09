package com.fetch.tv.ui.screens.stream

import com.fetch.tv.core.streams.AddonHealth
import com.fetch.tv.core.streams.ranking.ExclusionReason
import com.fetch.tv.domain.model.StreamSourceOutcome

/**
 * Why a search for sources came back with nothing to play, as the Sources screen tells it: one
 * plain sentence and one thing to do. The addon-by-addon detail stays in the addon manager's
 * health panel and the log.
 */
internal enum class SourcesSearchProblem {
    /** No installed source handles this kind of title. Next step: add a source. */
    NO_SOURCE_FOR_TYPE,

    /** Every source asked failed or didn't answer in time: most likely the connection. Try again. */
    NONE_ANSWERED,

    /** Some sources didn't answer and the rest don't have this title. Try again. */
    SOME_DID_NOT_ANSWER,

    /** Every source answered, and none has this title. Next step: add a source. */
    NOT_FOUND,

    /** The search itself failed before any source was asked. Try again. */
    SEARCH_FAILED
}

/** What to do about a [SourcesSearchProblem]: each has exactly one. */
internal enum class SourcesProblemAction { TRY_AGAIN, ADD_SOURCE }

internal val SourcesSearchProblem.action: SourcesProblemAction
    get() = when (this) {
        SourcesSearchProblem.NO_SOURCE_FOR_TYPE,
        SourcesSearchProblem.NOT_FOUND -> SourcesProblemAction.ADD_SOURCE
        SourcesSearchProblem.NONE_ANSWERED,
        SourcesSearchProblem.SOME_DID_NOT_ANSWER,
        SourcesSearchProblem.SEARCH_FAILED -> SourcesProblemAction.TRY_AGAIN
    }

/**
 * The problem behind a search that ended with no streams, from how each source finished.
 * [askedSourceCount] counts the addons and media servers that handle this kind of title.
 */
internal fun classifySourcesSearch(
    askedSourceCount: Int,
    outcomes: Collection<StreamSourceOutcome>
): SourcesSearchProblem {
    if (askedSourceCount == 0) return SourcesSearchProblem.NO_SOURCE_FOR_TYPE
    if (outcomes.isEmpty()) return SourcesSearchProblem.SEARCH_FAILED
    val failed = outcomes.count { it == StreamSourceOutcome.FAILED || it == StreamSourceOutcome.TIMED_OUT }
    return when {
        failed == outcomes.size -> SourcesSearchProblem.NONE_ANSWERED
        failed > 0 -> SourcesSearchProblem.SOME_DID_NOT_ANSWER
        else -> SourcesSearchProblem.NOT_FOUND
    }
}

/** An addon that failed this search and hasn't answered for [days] days. Next step: turn it off. */
internal data class FailingAddon(val name: String, val days: Int)

/**
 * The addon to suggest turning off, among those that failed in this search: one that has kept
 * failing (see [AddonHealth.shouldSuggestDisabling]) for at least a day since it last answered.
 * The one silent longest wins.
 */
internal fun failingAddonToTurnOff(
    failedThisSearch: Collection<String>,
    health: Map<String, AddonHealth>,
    nowMs: Long
): FailingAddon? = failedThisSearch
    .mapNotNull { name ->
        val entry = health[name]?.takeIf { it.shouldSuggestDisabling } ?: return@mapNotNull null
        // Never answered while it was being tracked: count from the first request on record.
        val since = entry.lastSuccessAtMs ?: entry.samples.firstOrNull()?.atMs ?: return@mapNotNull null
        val days = ((nowMs - since) / DAY_MS).toInt()
        if (days >= 1) FailingAddon(name, days) else null
    }
    .maxByOrNull { it.days }

/** Exclusions that are about what this TV can decode, not the household's own rules. */
private val deviceExclusions = setOf(
    ExclusionReason.UNSUPPORTED_CODEC,
    ExclusionReason.UNSUPPORTED_DOLBY_VISION,
    ExclusionReason.UNSUPPORTED_DOLBY_VISION_HDR10_PLUS,
    ExclusionReason.UNSUPPORTED_RESOLUTION,
    ExclusionReason.UNSUPPORTED_AUDIO
)

/**
 * Every stream shown was passed over because this TV can't play it, so nothing was auto-played.
 * [streamKeys] are the shown streams' stable keys; [exclusions] is Best match's, by the same keys.
 */
internal fun onlyFilesTvCantPlay(streamKeys: List<String>, exclusions: Map<String, ExclusionReason>): Boolean =
    streamKeys.isNotEmpty() && streamKeys.all { exclusions[it] in deviceExclusions }

private const val DAY_MS = 24L * 60 * 60 * 1000
