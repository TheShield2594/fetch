@file:OptIn(androidx.media3.common.util.UnstableApi::class)

@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.ui.SubtitleView
import com.fetch.tv.R
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Buffer-preserving sidecar path for external addon subtitles on ExoPlayer.
 *
 * Media3 requires a full [androidx.media3.exoplayer.ExoPlayer.setMediaSource] reload to add
 * [androidx.media3.common.MediaItem.SubtitleConfiguration] tracks mid-playback, which wipes the
 * progressive/VOD buffer. Fast-startup preferred-language auto-select hits that path often.
 *
 * Instead we download + parse with Media3's [DefaultSubtitleParserFactory], then push active
 * [Cue]s to [SubtitleView] while leaving the video MediaPeriod untouched.
 *
 * Failures stay on this path (retry download / multi-mime parse / lenient SRT·VTT fallback).
 * We intentionally do **not** fall back to media reload — that was the main source of mid-play
 * infinite buffering when a flaky subtitle host failed once.
 */
private val sidecarParserFactory = DefaultSubtitleParserFactory()
private val mainHandler = Handler(Looper.getMainLooper())

/**
 * Whether [subtitle] can be hot-attached without [androidx.media3.exoplayer.ExoPlayer.setMediaSource].
 *
 * ASS/SSA are excluded when libass is requested/active: those must stay on the media-source path so
 * [io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory] / AssSubtitleView keep full
 * styling. SRT/VTT/TTML still use the buffer-preserving sidecar.
 */
/**
 * The MIME type to load an addon subtitle as: from its URL, or ASS/SSA when its body showed it is
 * one although the URL has no extension (#951).
 */
internal fun PlayerRuntimeController.addonSubtitleMimeType(url: String): String =
    if (url in assSubtitleUrlsByContent) MimeTypes.TEXT_SSA else PlayerSubtitleUtils.mimeTypeFromUrl(url)

internal fun PlayerRuntimeController.canAttachAddonSubtitleViaSidecar(subtitle: Subtitle): Boolean {
    val mime = addonSubtitleMimeType(subtitle.url)
    // Preserve pre-sidecar libass behavior for external ASS/SSA addons.
    if (mime == MimeTypes.TEXT_SSA && shouldKeepAssOnLibassMediaPath()) {
        return false
    }
    val format = Format.Builder().setSampleMimeType(mime).build()
    return sidecarParserFactory.supportsFormat(format)
}

internal fun PlayerRuntimeController.canAttachAddonSubtitleViaSidecar(
    url: String,
    useLibass: Boolean,
): Boolean {
    val mime = addonSubtitleMimeType(url)
    if (mime == MimeTypes.TEXT_SSA && useLibass) return false
    return sidecarParserFactory.supportsFormat(
        Format.Builder().setSampleMimeType(mime).build(),
    )
}

/**
 * User wants libass (or the current Exo player already runs the libass pipeline).
 * In that case external ASS/SSA must not be rendered via Media3's basic SsaParser sidecar.
 */
private fun PlayerRuntimeController.shouldKeepAssOnLibassMediaPath(): Boolean {
    if (isUsingMpvEngine()) return false
    return requestedUseLibassByUser || activePlayerUsesLibass
}

internal fun PlayerRuntimeController.isSidecarAddonSubtitleActive(): Boolean {
    return activeSidecarSubtitleKey != null && _uiState.value.selectedAddonSubtitle != null
}

internal fun PlayerRuntimeController.bindExoSubtitleView(subtitleView: SubtitleView?) {
    exoSubtitleViewRef = subtitleView?.let { WeakReference(it) }
    if (subtitleView == null && activeSidecarSubtitleKey != null) {
        // View unbound while sidecar still active; ticker will no-op until rebound.
        return
    }
    if (activeSidecarSubtitleKey != null && sidecarTimedCues.isNotEmpty()) {
        renderSidecarCuesAtCurrentPosition()
    }
}

internal fun PlayerRuntimeController.stopSidecarAddonSubtitle(clearView: Boolean = true) {
    sidecarSubtitleJob?.cancel()
    sidecarSubtitleJob = null
    activeSidecarSubtitleKey = null
    activeSidecarGeneration = 0L
    AutoSyncSyncedSubtitle.clear() // AutoSync hook
    sidecarTimedCues = emptyList()
    lastSidecarCueSignature = null
    if (clearView) {
        postToSubtitleView { view ->
            view.setTag(R.id.player_view_sidecar_generation_tag, null)
            view.setCues(emptyList())
        }
    }
}

/**
 * Downloads, parses, and starts rendering [subtitle] without reloading the media source.
 * Returns false if the format is unsupported or a newer selection superseded this request.
 */
internal fun PlayerRuntimeController.startSidecarAddonSubtitle(
    subtitle: Subtitle,
    rawBodyLoader: (suspend () -> String)? = null,
): Boolean {
    if (!canAttachAddonSubtitleViaSidecar(subtitle)) return false

    val subtitleKey = subtitle.url
    val urlMimeHint = PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url)

    sidecarSubtitleJob?.cancel()
    val generation = ++sidecarGenerationCounter
    activeSidecarGeneration = generation
    AutoSyncSyncedSubtitle.clear() // AutoSync hook
    activeSidecarSubtitleKey = subtitleKey
    lastSidecarCueSignature = null
    sidecarTimedCues = emptyList()
    postToSubtitleView { view ->
        view.setTag(R.id.player_view_sidecar_generation_tag, subtitleKey)
        view.setCues(emptyList())
    }
    fun isCurrent() =
        activeSidecarSubtitleKey == subtitleKey && activeSidecarGeneration == generation

    sidecarSubtitleJob = scope.launch {
        try {
            val rawBody = rawBodyLoader?.invoke()
                ?: downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
            if (!isCurrent()) return@launch

            val resolvedMime = PlayerSubtitleUtils.resolveSubtitleMimeType(
                rawText = rawBody,
                sourceUrl = subtitle.url,
                contentTypeSaysAss = subtitle.url in assSubtitleUrlsByContentType
            )
            // An ASS file behind a URL with no extension (#951): with libass on, it belongs on the
            // libass media path like any other ASS subtitle, not on the basic sidecar parser.
            if (resolvedMime == MimeTypes.TEXT_SSA && !PlayerSubtitleUtils.isAssSubtitleUrl(subtitle.url)) {
                val newlyDetected = assSubtitleUrlsByContent.add(subtitle.url)
                if (newlyDetected) {
                    _uiState.update { it.copy(assAddonSubtitleUrls = it.assAddonSubtitleUrls + subtitle.url) }
                }
                if (newlyDetected && rawBodyLoader == null && shouldKeepAssOnLibassMediaPath()) {
                    Log.d(PlayerRuntimeController.TAG, "Addon subtitle id=${subtitle.id} is ASS by content; using libass")
                    scope.launch {
                        if (_uiState.value.selectedAddonSubtitle?.url == subtitle.url) {
                            attachAddonSubtitleViaMediaReload(subtitle)
                        }
                    }
                    return@launch
                }
            }
            val parseResult = withContext(Dispatchers.Default) {
                parseSidecarTimedCuesRobust(rawBody, subtitle.url)
            }
            if (!isCurrent()) return@launch

            if (parseResult.cues.isEmpty()) {
                Log.w(
                    PlayerRuntimeController.TAG,
                    "Sidecar subtitle parse empty for id=${subtitle.id} " +
                        "urlMime=$urlMimeHint sniffed=$resolvedMime " +
                        "(buffer preserved; no media reload)"
                )
                // Stay on sidecar path — do not wipe progressive buffer via setMediaSource.
                activeSidecarSubtitleKey = null
                activeSidecarGeneration = 0L
                sidecarTimedCues = emptyList()
                postToSubtitleView { view ->
                    view.setTag(R.id.player_view_sidecar_generation_tag, null)
                    view.setCues(emptyList())
                }
                onAddonSubtitleAttachFailed(subtitle)
                return@launch
            }

            sidecarTimedCues = parseResult.cues
            Log.d(
                PlayerRuntimeController.TAG,
                "Sidecar subtitle ready id=${subtitle.id} cues=${parseResult.cues.size} " +
                    "mime=${parseResult.effectiveMime} source=${parseResult.source} " +
                    "(buffer preserved)"
            )

            while (isActive && isCurrent()) {
                delay(renderSidecarCuesAtCurrentPosition())
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isCurrent()) return@launch
            Log.w(
                PlayerRuntimeController.TAG,
                "Sidecar subtitle failed id=${subtitle.id}: ${e.message} " +
                    "(buffer preserved; no media reload)"
            )
            activeSidecarSubtitleKey = null
            activeSidecarGeneration = 0L
            sidecarTimedCues = emptyList()
            postToSubtitleView { view ->
                view.setTag(R.id.player_view_sidecar_generation_tag, null)
                view.setCues(emptyList())
            }
            // Intentionally no attachAddonSubtitleViaMediaReload — keeps A/V buffer intact.
            // An AutoSync-fed body failing is AutoSync's to handle: it retries the plain download.
            if (rawBodyLoader == null) onAddonSubtitleAttachFailed(subtitle)
        }
    }
    return true
}

private val addonSubtitleFailureToastHandler = Handler(Looper.getMainLooper())

/**
 * [subtitle] could not be downloaded, parsed or attached (#716). It no longer shows as selected,
 * so the panel drops its mark and picking it again retries; the user is told. When it was picked
 * automatically, auto-selection moves on to the next matching subtitle.
 */
internal fun PlayerRuntimeController.onAddonSubtitleAttachFailed(subtitle: Subtitle) {
    if (_uiState.value.selectedAddonSubtitle?.url == subtitle.url) {
        _uiState.update { it.copy(selectedAddonSubtitle = null) }
    }
    addonSubtitleFailureToastHandler.post {
        Toast.makeText(context, context.getString(R.string.subtitle_addon_selection_failed), Toast.LENGTH_SHORT).show()
    }
    // A pick the user made that fails is not kept as their remembered preference (#951).
    if (isUserExplicitSubtitleSelection) forgetFailedAddonSubtitlePick(subtitle.url)
    if (!isUserExplicitSubtitleSelection && failedAutoAddonSubtitleUrls.add(subtitle.url)) {
        autoSubtitleSelected = false
        tryAutoSelectPreferredSubtitleFromAvailableTracks()
    }
}

/**
 * A media-reload subtitle load failed for good (#951). If it is the selected addon subtitle and
 * the sidecar is not the one showing it, handle it like a sidecar failure: unselect, tell the
 * user, and do not keep it as their remembered pick.
 */
internal fun PlayerRuntimeController.onAddonSubtitleMediaLoadFailed(requestedUri: String) {
    val selected = _uiState.value.selectedAddonSubtitle ?: return
    if (activeSidecarSubtitleKey == selected.url) return
    val configuredUri = toSubtitleConfiguration(selected).uri.toString()
    if (requestedUri != configuredUri && requestedUri != selected.url) return
    Log.w(PlayerRuntimeController.TAG, "Addon subtitle media load failed id=${selected.id}")
    onAddonSubtitleAttachFailed(selected)
}

/** Identifies one attachment of [url]; changes whenever the sidecar restarts or stops. */
internal fun PlayerRuntimeController.currentSidecarGenerationFor(url: String): Long? =
    activeSidecarGeneration.takeIf { activeSidecarSubtitleKey == url && it != 0L }

/**
 * Replaces the cues of the attached subtitle with already-parsed [cues], switching the
 * attachment to [newUrl], only if [expectedCurrentUrl] (and [expectedGeneration]) is still
 * the active attachment. Keeps the buffer and avoids re-downloading or re-parsing.
 */
internal fun PlayerRuntimeController.commitPreparedSidecarSubtitle(
    expectedCurrentUrl: String,
    newUrl: String,
    cues: List<CuesWithTiming>,
    expectedGeneration: Long? = null,
): Boolean {
    if (cues.isEmpty() || activeSidecarSubtitleKey != expectedCurrentUrl) return false
    if (expectedGeneration != null && activeSidecarGeneration != expectedGeneration) return false

    val urlChanged = newUrl != expectedCurrentUrl
    if (urlChanged) {
        sidecarSubtitleJob?.cancel()
        activeSidecarSubtitleKey = newUrl
        activeSidecarGeneration = ++sidecarGenerationCounter
    }

    val committedGeneration = activeSidecarGeneration
    sidecarTimedCues = cues
    lastSidecarCueSignature = null
    postToSubtitleView { view ->
        view.setTag(R.id.player_view_sidecar_generation_tag, newUrl)
    }
    renderSidecarCuesAtCurrentPosition()

    if (urlChanged) {
        sidecarSubtitleJob = scope.launch {
            while (
                isActive &&
                activeSidecarSubtitleKey == newUrl &&
                activeSidecarGeneration == committedGeneration
            ) {
                delay(renderSidecarCuesAtCurrentPosition())
            }
        }
    }
    return true
}

/**
 * Renders the cues active now and returns how long to wait before the next render: until the next
 * cue boundary (a start or an end), so cues change on time rather than on a 100 ms grid, but never
 * longer than [SIDECAR_RENDER_INTERVAL_MS], so seeks and delay changes are still picked up.
 */
internal fun PlayerRuntimeController.renderSidecarCuesAtCurrentPosition(): Long {
    val cues = sidecarTimedCues
    if (cues.isEmpty() || activeSidecarSubtitleKey == null) return SIDECAR_RENDER_INTERVAL_MS
    val player = _exoPlayer ?: return SIDECAR_RENDER_INTERVAL_MS
    val positionUs = (
        player.currentPosition.coerceAtLeast(0L) * 1_000L +
            audioDelayUs.get() -
            subtitleDelayUs.get()
        ).coerceAtLeast(0L)
    val nextDelayMs = sidecarRenderDelayMs(
        nextBoundaryUs = nextSidecarCueBoundaryUs(cues, positionUs),
        positionUs = positionUs,
        playbackSpeed = if (player.isPlaying) player.playbackParameters.speed else 0f
    )
    val active = collectActiveSidecarCues(cues, positionUs)
    val stripSdh = currentPlayerSettingsForReport.subtitleStyle.stripSdh
    // Sign before sanitising, filtering and merging to skip that work while cues are
    // unchanged. stripSdh is included because it changes what filtering removes.
    val signature = activeCueSignature(active, stripSdh)
    if (signature == lastSidecarCueSignature) return nextDelayMs
    lastSidecarCueSignature = signature
    val sanitized = active.map { SubtitleMojibakeSanitizer.sanitizeCue(it) }
    val filtered = if (stripSdh) SubtitleSdhFilter.filterCues(sanitized) else sanitized
    val merged = PlayerSubtitleUtils.mergeOverlappingCues(filtered)
    val currentKey = activeSidecarSubtitleKey ?: return nextDelayMs
    val currentGeneration = activeSidecarGeneration.takeIf { it != 0L } ?: return nextDelayMs
    postToSubtitleView { view ->
        if (
            activeSidecarSubtitleKey == currentKey &&
            activeSidecarGeneration == currentGeneration &&
            view.getTag(R.id.player_view_sidecar_generation_tag) == currentKey
        ) {
            view.setCues(merged)
        }
    }
    return nextDelayMs
}

/** The first cue start or end after [positionUs], or null when none follows. [cues] ordered by start. */
internal fun nextSidecarCueBoundaryUs(cues: List<CuesWithTiming>, positionUs: Long): Long? {
    var next: Long? = null
    for (entry in cues) {
        if (entry.startTimeUs > positionUs) {
            // Later entries start later still, so this start bounds every remaining boundary.
            return minOf(next ?: entry.startTimeUs, entry.startTimeUs)
        }
        val end = when {
            entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs
            entry.durationUs != C.TIME_UNSET -> entry.startTimeUs + entry.durationUs
            else -> continue
        }
        if (end > positionUs) next = minOf(next ?: end, end)
    }
    return next
}

/** Wall-clock wait until [nextBoundaryUs] at [playbackSpeed], capped by the poll interval. */
internal fun sidecarRenderDelayMs(nextBoundaryUs: Long?, positionUs: Long, playbackSpeed: Float): Long {
    if (nextBoundaryUs == null || playbackSpeed <= 0f) return SIDECAR_RENDER_INTERVAL_MS
    val untilMs = ((nextBoundaryUs - positionUs) / 1_000.0 / playbackSpeed).toLong() + 1L
    return untilMs.coerceIn(SIDECAR_MIN_RENDER_DELAY_MS, SIDECAR_RENDER_INTERVAL_MS)
}

private fun PlayerRuntimeController.postToSubtitleView(block: (SubtitleView) -> Unit) {
    val view = exoSubtitleViewRef?.get() ?: return
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block(view)
    } else {
        mainHandler.post {
            exoSubtitleViewRef?.get()?.let(block)
        }
    }
}

internal data class SidecarParseResult(
    val cues: List<CuesWithTiming>,
    val effectiveMime: String,
    val source: String
)

/**
 * Tries Media3 parsers across sniffed + common mime types, then a lenient SRT/VTT fallback.
 */
internal fun parseSidecarTimedCuesRobust(rawText: String, sourceUrl: String): SidecarParseResult {
    val cleaned = SubtitleMojibakeSanitizer.sanitize(rawText.replace("\uFEFF", "")).toString()
    val candidates = PlayerSubtitleUtils.sidecarMimeCandidates(cleaned, sourceUrl)
    for (mime in candidates) {
        val parsed = parseSidecarTimedCuesWithMime(cleaned, mime)
        if (parsed.isNotEmpty()) {
            val fixed = PlayerSubtitleRtlFix.fixTimedCues(parsed, isBuiltInSubtitle = false)
            val normalized = if (mime == MimeTypes.TEXT_VTT) normalizeTimedCuePositions(fixed) else fixed
            return SidecarParseResult(
                normalized,
                mime,
                source = "media3"
            )
        }
    }

    val lenient = parseSidecarTimedCuesLenient(cleaned, sourceUrl)
    if (lenient.isNotEmpty()) {
        val mime = PlayerSubtitleUtils.sniffSubtitleMimeType(cleaned, sourceUrl)
        val fixed = PlayerSubtitleRtlFix.fixTimedCues(lenient, isBuiltInSubtitle = false)
        val normalized = if (mime == MimeTypes.TEXT_VTT) normalizeTimedCuePositions(fixed) else fixed
        return SidecarParseResult(
            normalized,
            mime,
            source = "lenient"
        )
    }

    return SidecarParseResult(
        cues = emptyList(),
        effectiveMime = candidates.firstOrNull() ?: MimeTypes.APPLICATION_SUBRIP,
        source = "none"
    )
}

private fun normalizeTimedCuePositions(cues: List<CuesWithTiming>): List<CuesWithTiming> {
    return cues.map { entry ->
        val normalized = entry.cues.map { PlayerSubtitleUtils.normalizeBottomCuePosition(it) }
        val durationUs = when {
            entry.durationUs != C.TIME_UNSET -> entry.durationUs
            entry.endTimeUs != C.TIME_UNSET && entry.startTimeUs != C.TIME_UNSET ->
                (entry.endTimeUs - entry.startTimeUs).coerceAtLeast(1L)
            else -> C.TIME_UNSET
        }
        CuesWithTiming(normalized, entry.startTimeUs, durationUs)
    }
}

private fun parseSidecarTimedCuesWithMime(rawText: String, mimeType: String): List<CuesWithTiming> {
    val format = Format.Builder().setSampleMimeType(mimeType).build()
    if (!sidecarParserFactory.supportsFormat(format)) return emptyList()
    return try {
        val parser = sidecarParserFactory.create(format)
        val data = rawText.toByteArray(Charsets.UTF_8)
        val out = ArrayList<CuesWithTiming>(256)
        parser.parse(data, SubtitleParser.OutputOptions.allCues()) { cueGroup ->
            if (cueGroup.startTimeUs != C.TIME_UNSET) {
                out.add(cueGroup)
            }
        }
        out.sortBy { it.startTimeUs }
        out
    } catch (e: Exception) {
        Log.d(
            PlayerRuntimeController.TAG,
            "Sidecar Media3 parse failed mime=$mimeType: ${e.message}"
        )
        emptyList()
    }
}

/**
 * Lenient SRT/VTT path using [PlayerSubtitleCueParser] when Media3 rejects slightly malformed files.
 * Uses each cue's exact [SubtitleSyncCue.endTimeMs] (not stretched to the next cue start).
 */
internal fun parseSidecarTimedCuesLenient(rawText: String, sourceUrl: String): List<CuesWithTiming> {
    val syncCues = try {
        PlayerSubtitleCueParser.parseFromText(rawText, sourceUrl)
            .filter { it.text.isNotBlank() && it.startTimeMs >= 0L }
    } catch (_: Exception) {
        emptyList()
    }
    if (syncCues.isEmpty()) return emptyList()

    val out = ArrayList<CuesWithTiming>(syncCues.size)
    for (i in syncCues.indices) {
        val startUs = syncCues[i].startTimeMs * 1_000L
        val endUs = (syncCues[i].endTimeMs * 1_000L).coerceAtLeast(startUs + 1L)
        val durationUs = (endUs - startUs).coerceAtLeast(1L)
        val cue = Cue.Builder().setText(syncCues[i].text).build()
        out.add(CuesWithTiming(listOf(cue), startUs, durationUs))
    }
    // collectActiveSidecarCues stops at the first cue starting after the playhead, so the list
    // has to be ordered. PlayerSubtitleCueParser emits cues in file order.
    out.sortBy { it.startTimeUs }
    return out
}

/** [cues] must be ordered by [CuesWithTiming.startTimeUs]; the scan stops at the first later cue. */
internal fun collectActiveSidecarCues(
    cues: List<CuesWithTiming>,
    positionUs: Long
): List<Cue> {
    if (cues.isEmpty()) return emptyList()
    val active = ArrayList<Cue>(4)
    for (entry in cues) {
        if (entry.startTimeUs > positionUs) break
        val end = when {
            entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs
            entry.durationUs != C.TIME_UNSET -> entry.startTimeUs + entry.durationUs
            else -> Long.MAX_VALUE
        }
        if (positionUs < end) {
            active.addAll(entry.cues)
        }
    }
    return active
}

internal fun activeCueSignature(cues: List<Cue>, stripSdh: Boolean): Long {
    if (cues.isEmpty()) return if (stripSdh) EMPTY_CUE_SIGNATURE_SDH else EMPTY_CUE_SIGNATURE
    var hash = cues.size.toLong()
    hash = 31L * hash + if (stripSdh) 1L else 0L
    for (cue in cues) {
        hash = 31L * hash + (cue.text?.hashCode()?.toLong() ?: 0L)
        hash = 31L * hash + cue.line.toBits().toLong()
        hash = 31L * hash + cue.position.toBits().toLong()
        hash = 31L * hash + cue.lineAnchor.toLong()
        hash = 31L * hash + cue.positionAnchor.toLong()
        hash = 31L * hash + cue.size.toBits().toLong()
    }
    return hash
}

private const val SIDECAR_RENDER_INTERVAL_MS = 100L
private const val SIDECAR_MIN_RENDER_DELAY_MS = 5L
private const val EMPTY_CUE_SIGNATURE = 0x4E5556494FL // "FETCH"
private const val EMPTY_CUE_SIGNATURE_SDH = 0x4E5556494F01L
