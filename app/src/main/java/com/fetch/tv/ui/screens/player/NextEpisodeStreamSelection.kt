package com.fetch.tv.ui.screens.player

import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.player.StreamAutoPlaySelector
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.domain.model.AddonStreams
import com.fetch.tv.domain.model.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Hard ceiling for next-episode stream search to prevent hanging forever. */
internal const val NEXT_EPISODE_HARD_TIMEOUT_MS = 120_000L

/**
 * Everything the next episode's automatic pick depends on, captured once. [playNextEpisode] and
 * the pre-resolve during the last minutes (#944) both pick through [resolveNextEpisodeStream]
 * with these, and a pre-resolved pick is only reused while they are still equal, so a settings,
 * addon or source change since then means a fresh search.
 */
internal data class NextEpisodeSelectionInputs(
    val mode: StreamAutoPlayMode,
    val regex: String,
    val selectedAddons: Set<String>,
    val installedAddonOrder: List<String>,
    val preferredServerNames: Set<String>,
    val preferBingeGroup: Boolean,
    /** The playing stream's binge group. */
    val bingeGroup: String?,
    val bingeGroupOnly: Boolean,
    /** The file name the playing release would have for the next episode. */
    val nextFilename: String?,
    /** The playing stream's info hash. */
    val infoHash: String?,
    val startEarly: Boolean,
    val rankingRules: StreamRankingRules,
    val timeoutSeconds: Int,
) {
    private fun ordered(data: List<AddonStreams>): List<Stream> =
        StreamAutoPlaySelector.orderAddonStreams(data, installedAddonOrder, preferredServerNames)
            .flatMap { it.streams }

    fun select(data: List<AddonStreams>): Stream? = StreamAutoPlaySelector.selectAutoPlayStream(
        streams = ordered(data),
        mode = mode,
        regexPattern = regex,
        installedAddonNames = installedAddonOrder.toSet(),
        selectedAddons = selectedAddons,
        preferredBingeGroup = if (preferBingeGroup) bingeGroup else null,
        preferBingeGroupInSelection = preferBingeGroup,
        bingeGroupOnly = bingeGroupOnly,
        rankingRules = rankingRules
    )

    fun bingeGroupOnlyMatch(data: List<AddonStreams>): Stream? {
        val group = bingeGroup
        if (group == null || !preferBingeGroup) return null
        return StreamAutoPlaySelector.bingeGroupMatch(
            streams = ordered(data),
            bingeGroup = group,
            nextFilename = nextFilename,
            infoHash = infoHash
        )
    }

    fun filenameOnlyMatch(data: List<AddonStreams>): Stream? =
        StreamAutoPlaySelector.filenameMatch(ordered(data), nextFilename)

    /**
     * "Start without waiting": take the Best match pick before every addon has answered once it
     * meets the user's quality (and cached) rules.
     */
    fun startEarlyMatch(data: List<AddonStreams>): Stream? {
        if (!startEarly || mode != StreamAutoPlayMode.BEST_MATCH) return null
        return select(data)?.takeIf { StreamAutoPlaySelector.isGoodEnoughToStartEarly(it, rankingRules) }
    }

    companion object {
        /**
         * Manual mode with neither next-episode autoplay nor binge-group preference: the next
         * episode opens the source picker, nothing is picked automatically.
         */
        fun showsPicker(settings: PlayerSettings): Boolean =
            settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL && !autoSelectsInManualMode(settings)

        private fun autoSelectsInManualMode(settings: PlayerSettings): Boolean =
            settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL &&
                (settings.streamAutoPlayNextEpisodeEnabled || settings.streamAutoPlayPreferBingeGroupForNextEpisode)

        /** The inputs for an automatic pick; null when [showsPicker]. */
        fun from(
            settings: PlayerSettings,
            installedAddonOrder: List<String>,
            preferredServerNames: Set<String>,
            bingeGroup: String?,
            nextFilename: String?,
            infoHash: String?,
        ): NextEpisodeSelectionInputs? {
            if (showsPicker(settings)) return null
            val manualAutoSelect = autoSelectsInManualMode(settings)
            val bingeGroupOnlyManualMode = manualAutoSelect &&
                (!settings.streamAutoPlayNextEpisodeEnabled || !settings.streamAutoPlayNextEpisodeFallbackEnabled) &&
                settings.streamAutoPlayPreferBingeGroupForNextEpisode
            return NextEpisodeSelectionInputs(
                mode = if (manualAutoSelect) StreamAutoPlayMode.FIRST_STREAM else settings.streamAutoPlayMode,
                regex = if (manualAutoSelect) "" else settings.streamAutoPlayRegex,
                selectedAddons = if (manualAutoSelect) emptySet() else settings.streamAutoPlaySelectedAddons,
                installedAddonOrder = installedAddonOrder,
                preferredServerNames = preferredServerNames,
                preferBingeGroup = settings.streamAutoPlayPreferBingeGroupForNextEpisode,
                bingeGroup = bingeGroup,
                bingeGroupOnly = bingeGroupOnlyManualMode,
                nextFilename = nextFilename,
                infoHash = infoHash,
                startEarly = settings.streamAutoPlayStartEarly,
                rankingRules = settings.streamRankingRules,
                timeoutSeconds = settings.streamAutoPlayTimeoutSeconds,
            )
        }
    }
}

internal data class NextEpisodeResolution(
    val stream: Stream?,
    val lastError: NetworkResult.Error?,
)

/**
 * Picks the next episode's source from the addon search [results] under the autoplay timeout:
 * a binge-group or "start early" match as soon as one shows up, otherwise the same release by
 * file name and then the regular pick once the timeout runs out or every addon has answered.
 */
internal suspend fun resolveNextEpisodeStream(
    results: Flow<NetworkResult<List<AddonStreams>>>,
    inputs: NextEpisodeSelectionInputs,
    hardTimeoutMs: Long = NEXT_EPISODE_HARD_TIMEOUT_MS,
): NextEpisodeResolution = coroutineScope {
    var selectedStream: Stream? = null
    var lastSuccessData: List<AddonStreams>? = null
    var autoSelectTriggered = false
    var timeoutElapsed = false
    var lastError: NetworkResult.Error? = null
    // Completed as soon as a stream is selected or the addon search
    // finishes, so the waiting code below resumes without polling.
    val searchSettled = CompletableDeferred<Unit>()

    fun recordSelection(candidate: Stream) {
        autoSelectTriggered = true
        selectedStream = candidate
        searchSettled.complete(Unit)
    }

    val innerJob = launch {
        results.collect { result ->
            when (result) {
                is NetworkResult.Success -> {
                    lastSuccessData = result.data
                    if (!autoSelectTriggered) {
                        val candidate = when {
                            timeoutElapsed -> inputs.select(result.data)
                            inputs.preferBingeGroup ->
                                inputs.bingeGroupOnlyMatch(result.data) ?: inputs.startEarlyMatch(result.data)
                            else -> inputs.startEarlyMatch(result.data)
                        }
                        if (candidate != null) recordSelection(candidate)
                    }
                }
                is NetworkResult.Error -> lastError = result
                NetworkResult.Loading -> Unit
            }
        }
        // Every addon has responded: take whatever matched, then settle so
        // the waiting code below resumes even if nothing was selected.
        if (!autoSelectTriggered) {
            lastSuccessData?.let { data -> inputs.select(data)?.let { recordSelection(it) } }
        }
        searchSettled.complete(Unit)
    }

    val timeoutSeconds = inputs.timeoutSeconds
    val timeoutMs = timeoutSeconds * 1_000L
    if (PlayerSettings.isBoundedTimeout(timeoutSeconds)) {
        // Wait for the timeout, resuming as soon as a stream is settled.
        withTimeoutOrNull(timeoutMs) { searchSettled.await() }
        timeoutElapsed = true
        if (!autoSelectTriggered) {
            // Filename match before full select — same release, any binge group.
            lastSuccessData?.let { inputs.filenameOnlyMatch(it)?.let { s -> recordSelection(s) } }
        }
        if (!autoSelectTriggered) {
            val data = lastSuccessData
            if (data != null) {
                inputs.select(data)?.let { recordSelection(it) }
            } else {
                withTimeoutOrNull(timeoutMs) { searchSettled.await() }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { inputs.filenameOnlyMatch(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { inputs.select(it)?.let { s -> recordSelection(s) } }
                }
            }
        }
    } else {
        if (timeoutSeconds == 0) timeoutElapsed = true
        withTimeoutOrNull(hardTimeoutMs) { searchSettled.await() }
        if (!autoSelectTriggered) {
            lastSuccessData?.let { inputs.filenameOnlyMatch(it)?.let { s -> recordSelection(s) } }
        }
        if (!autoSelectTriggered) {
            lastSuccessData?.let { data -> inputs.select(data)?.let { recordSelection(it) } }
        }
    }
    innerJob.cancel()
    NextEpisodeResolution(stream = selectedStream, lastError = lastError)
}
