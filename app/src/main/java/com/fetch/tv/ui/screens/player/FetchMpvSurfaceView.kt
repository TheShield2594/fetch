package com.fetch.tv.ui.screens.player

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.SurfaceHolder
import com.fetch.tv.core.player.MpvAudioDynamicsFilter
import com.fetch.tv.data.local.MpvHardwareDecodeMode
import com.fetch.tv.data.local.SubtitleStyleSettings
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import java.util.Locale
import kotlin.math.roundToLong

internal const val MPV_TRACK_LIST_PROPERTY = "track-list"
internal const val MPV_CHAPTER_LIST_PROPERTY = "chapter-list"

class FetchMpvSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : BaseMPVView(context, attrs) {

    private var initialized = false
    private var hasQueuedInitialMedia = false
    private var lastMediaRequestKey: String? = null
    private var pendingInitialMediaUrl: String? = null
    private var pendingInitialStartOption: String? = null
    private var deferredLoadUntilSurface: Boolean = false
    private var requestedMediaUrl: String? = null
    private var pathAtMediaRequest: String? = null
    private var hardwareDecodeMode: MpvHardwareDecodeMode = MpvHardwareDecodeMode.AUTO_SAFE
    // Replaced from the buffer settings and memory budget before each load (applyDemuxerCacheLimits).
    private var demuxerCacheLimits: MpvDemuxerCachePolicy.Limits =
        MpvDemuxerCachePolicy.limits(userTargetMb = null, playbackBudgetMb = MpvDemuxerCachePolicy.MIN_TOTAL_MB, allowAboveBudget = false)
    private var hi10pGnextSoftwareFallbackActive = false
    private var appliedHi10pGnextSoftwareFallback: Boolean? = null
    private var currentAspectMode: AspectMode = AspectMode.ORIGINAL
    private var pendingAspectRetryCount = 0
    private val aspectReapplyRunnable = Runnable {
        applyAspectModeInternal(currentAspectMode, allowRetry = true)
    }

    // The surface mpv was last given through surfaceCreated(), until it is destroyed or mpv released.
    private var attachedSurface: android.view.Surface? = null

    // Pause, buffering, end of file, seekability and duration as mpv last pushed them (#910),
    // so the progress tick reads them without a JNI call each. See MpvObservedState.
    private val observed = MpvObservedState()
    private val observedStateRelay = object : MPV.EventObserver {
        override fun eventProperty(property: String) = observed.onUnavailable(property)
        override fun eventProperty(property: String, value: Boolean) = observed.onFlag(property, value)
        override fun eventProperty(property: String, value: Double) = observed.onDouble(property, value)
        override fun eventProperty(property: String, value: Long) = Unit
        override fun eventProperty(property: String, value: String) = Unit
        override fun eventProperty(property: String, value: MPVNode) = Unit
        override fun event(eventId: Int, data: MPVNode) = Unit
    }

    fun ensureInitialized() {
        if (initialized) return
        Utils.copyAssets(context)
        initialize(
            configDir = context.filesDir.path,
            cacheDir = context.cacheDir.path
        )
        initialized = true
    }

    fun setMedia(url: String, headers: Map<String, String>, startPositionMs: Long = 0L) {
        ensureInitialized()
        val requestKey = buildMediaRequestKey(url = url, headers = headers) +
            "#start=${startPositionMs.coerceAtLeast(0L)}"
        if (hasQueuedInitialMedia && requestKey == lastMediaRequestKey) {
            return
        }
        applyHeaders(headers)
        markMediaRequested(url)
        val startOption = startPositionMs
            .takeIf { it > 0L }
            ?.let {
                buildList {
                    add(String.format(Locale.US, "start=+%.3f", it / 1000.0))
                    // Avoid decoding forward from a distant keyframe before showing resumed Hi10P video.
                    if (hi10pGnextSoftwareFallbackActive) add("hr-seek=no")
                }.joinToString(",")
            }
        if (startOption != null && holder.surface?.isValid == true) {
            ensureSurfaceAttachedIfAlreadyAvailable()
            loadFileWithOptions(url, startOption)
            hasQueuedInitialMedia = true
            pendingInitialMediaUrl = null
            pendingInitialStartOption = null
            deferredLoadUntilSurface = false
        } else if (startOption != null) {
            pendingInitialMediaUrl = url
            pendingInitialStartOption = startOption
            deferredLoadUntilSurface = true
            hasQueuedInitialMedia = true
        } else if (hasQueuedInitialMedia) {
            pendingInitialMediaUrl = null
            pendingInitialStartOption = null
            if (holder.surface?.isValid == true) {
                ensureSurfaceAttachedIfAlreadyAvailable()
                mpv.command("loadfile", url, "replace")
                deferredLoadUntilSurface = false
            } else {
                playFile(url)
                deferredLoadUntilSurface = true
            }
        } else if (isAttachedTo(holder.surface)) {
            // The surface is already attached, so no surfaceCreated() will pick up a playFile().
            pendingInitialMediaUrl = null
            pendingInitialStartOption = null
            mpv.command("loadfile", url, "replace")
            deferredLoadUntilSurface = false
            hasQueuedInitialMedia = true
        } else {
            pendingInitialMediaUrl = null
            pendingInitialStartOption = null
            playFile(url)
            ensureSurfaceAttachedIfAlreadyAvailable()
            deferredLoadUntilSurface = holder.surface?.isValid != true
            hasQueuedInitialMedia = true
        }
        lastMediaRequestKey = requestKey
        applyDefaultTrackSelectionForNewLoad()
        scheduleAspectModeRefresh(resetRetryCount = true)
    }

    /**
     * The load of the current request failed, so the same request must be allowed through again
     * (#931). Without this a retry of the same URL, headers and start position on a view that was
     * not released would match [lastMediaRequestKey] and be dropped by [setMedia].
     */
    fun onMediaLoadFailed() {
        lastMediaRequestKey = null
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        attachedSurface = holder.surface
        deferredLoadUntilSurface = false
        val url = pendingInitialMediaUrl ?: return
        val startOption = pendingInitialStartOption
        pendingInitialMediaUrl = null
        pendingInitialStartOption = null
        if (startOption != null) {
            loadFileWithOptions(url, startOption)
        } else {
            mpv.command("loadfile", url, "replace")
        }
    }

    /**
     * mpv's `loadfile` signature is `<url> [<flags> [<index> [<options>]]]`, so the per-file option
     * list belongs in the fifth argument. Passing it where `<index>` is expected makes mpv reject
     * the whole command and stay idle, i.e. resuming at a position would never load the file.
     */
    private fun loadFileWithOptions(url: String, options: String) {
        mpv.command("loadfile", url, "replace", LOADFILE_DEFAULT_INDEX, options)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        attachedSurface = null
        super.surfaceDestroyed(holder)
    }

    private fun isAttachedTo(surface: android.view.Surface?): Boolean =
        initialized && surface != null && surface.isValid && surface === attachedSurface

    private fun ensureSurfaceAttachedIfAlreadyAvailable() {
        if (!initialized) return
        val currentHolder = holder
        val currentSurface = currentHolder.surface ?: return
        if (!currentSurface.isValid) return
        // attachSurface() takes a new JNI global reference each call: attach a surface once.
        if (currentSurface === attachedSurface) return
        runCatching {
            // Some fallback transitions initialize mpv after the Surface is already alive.
            // In that path, SurfaceHolder callback may not fire again, so force attach.
            surfaceCreated(currentHolder)
        }.onFailure {
            Log.w(TAG, "Failed to force MPV surface attach: ${it.message}")
        }
    }

    private fun applyDefaultTrackSelectionForNewLoad() {
        runCatching {
            // Let mpv choose the default streams for every new media load.
            mpv.setPropertyString("aid", "auto")
            mpv.setPropertyString("sid", "auto")
            mpv.setPropertyBoolean("sub-visibility", true)
        }.onFailure {
            Log.w(TAG, "Failed to reset default A/V track selection: ${it.message}")
        }
    }

    /**
     * Unloads the current file and keeps the core (#766). The decoder, the network connection and
     * the demuxer cache are freed while the app is in the background; the next [setMedia] loads
     * the file again rather than treating it as already queued.
     */
    fun stopForBackground() {
        if (!initialized) return
        mpv.command("stop")
        hasQueuedInitialMedia = false
        lastMediaRequestKey = null
        pendingInitialMediaUrl = null
        pendingInitialStartOption = null
        deferredLoadUntilSurface = false
    }

    fun setPaused(paused: Boolean) {
        if (!initialized) return
        mpv.setPropertyBoolean("pause", paused)
    }

    fun isPlayingNow(): Boolean {
        if (!initialized) return false
        return observedFlag(MPV_PAUSE_PROPERTY) == false
    }

    fun isPausedForCacheNow(): Boolean {
        if (!initialized) return false
        return observedFlag(MPV_PAUSED_FOR_CACHE_PROPERTY) == true
    }

    private fun observedFlag(property: String): Boolean? =
        observed.flag(property) { mpv.getPropertyBoolean(property) }

    fun demuxerCacheDurationSec(): Double = demuxerCacheDurationSecOrNull() ?: 0.0

    /** The demuxer cache in seconds, or null when it can't be read (not a measured zero). */
    fun demuxerCacheDurationSecOrNull(): Double? {
        if (!initialized) return null
        return mpv.getPropertyDouble("demuxer-cache-duration")
    }

    /** Whether mpv has opened its audio output. */
    fun hasAudioOutputNow(): Boolean {
        if (!initialized) return false
        return !runCatching { mpv.getPropertyString("audio-out-params/format") }.getOrNull().isNullOrBlank()
    }

    /** The demuxed video plus audio bitrate mpv measures as it plays, or null before it has one. */
    fun currentBitrateBps(): Long? {
        if (!initialized) return null
        val video = runCatching { mpv.getPropertyDouble("video-bitrate") }.getOrNull() ?: 0.0
        val audio = runCatching { mpv.getPropertyDouble("audio-bitrate") }.getOrNull() ?: 0.0
        return (video + audio).toLong().takeIf { it > 0L }
    }

    /**
     * What Stream Info and the debug overlay show for mpv (#767), read from mpv's properties.
     * Null before mpv is up; each field is null while mpv doesn't know it yet.
     */
    fun readVideoInfo(): MpvVideoInfo? {
        if (!initialized) return null
        fun string(name: String) = runCatching { mpv.getPropertyString(name) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        fun int(name: String) = runCatching { mpv.getPropertyInt(name) }.getOrNull()
        fun double(name: String) = runCatching { mpv.getPropertyDouble(name) }.getOrNull()
        val dropped = listOfNotNull(int("frame-drop-count"), int("decoder-frame-drop-count"))
        return MpvVideoInfo(
            codec = string("video-format") ?: string("video-codec"),
            width = int("video-params/w")?.takeIf { it > 0 },
            height = int("video-params/h")?.takeIf { it > 0 },
            fps = (double("container-fps") ?: double("estimated-vf-fps"))?.takeIf { it > 0.0 && it.isFinite() },
            videoBitrateBps = double("video-bitrate")?.toLong()?.takeIf { it > 0L },
            audioBitrateBps = double("audio-bitrate")?.toLong()?.takeIf { it > 0L },
            cacheAheadMs = double("demuxer-cache-duration")?.takeIf { it >= 0.0 }?.let { (it * 1000.0).toLong() },
            durationMs = durationMs().takeIf { it > 0L },
            droppedFrames = if (dropped.isEmpty()) null else dropped.sum()
        )
    }

    /**
     * What mpv decoded (#913): the picture's transfer ("pq", "hlg", "bt.1886"…, null until mpv
     * knows the video) and the playing video track's Dolby Vision profile, when it has one.
     */
    fun readHdrSignal(): MpvHdrSignal? {
        if (!initialized) return null
        val transfer = runCatching { mpv.getPropertyString("video-params/gamma") }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val count = runCatching { mpv.getPropertyInt("track-list/count") }.getOrNull() ?: 0
        var dvProfile: Int? = null
        for (i in 0 until count) {
            if (runCatching { mpv.getPropertyString("track-list/$i/type") }.getOrNull() != "video") continue
            if (runCatching { mpv.getPropertyBoolean("track-list/$i/selected") }.getOrNull() != true) continue
            dvProfile = runCatching { mpv.getPropertyInt("track-list/$i/dolby-vision-profile") }.getOrNull()
                ?.takeIf { it > 0 }
            break
        }
        return MpvHdrSignal(transfer = transfer, dolbyVisionProfile = dvProfile)
    }

    /** The container's frame rate, or null while mpv doesn't know it. */
    fun containerFps(): Double? {
        if (!initialized) return null
        return runCatching { mpv.getPropertyDouble("container-fps") }.getOrNull()
            ?.takeIf { it > 0.0 && it.isFinite() }
    }

    fun isCoreIdleNow(): Boolean {
        if (!initialized) return false
        return observedFlag(MPV_CORE_IDLE_PROPERTY) == true
    }

    fun markMediaRequested(url: String) {
        val path = if (initialized) mpv.getPropertyString("path") else null
        pathAtMediaRequest = mpvPathBaselineForRequest(url, requestedMediaUrl, pathAtMediaRequest, path)
        requestedMediaUrl = url
    }

    val hasPendingInitialMedia: Boolean
        get() = pendingInitialMediaUrl != null || deferredLoadUntilSurface

    /** False while mpv still reports the path recorded at the last media request. */
    fun isPositionFromRequestedMedia(): Boolean {
        if (!initialized) return false
        return isMpvPositionFromMediaRequest(
            requestedUrl = requestedMediaUrl,
            pathAtRequest = pathAtMediaRequest,
            currentPath = mpv.getPropertyString("path")
        )
    }

    fun isEofReached(): Boolean {
        if (!initialized) return false
        return observedFlag(MPV_EOF_REACHED_PROPERTY) == true
    }

    /**
     * Seeks to [positionMs]. [exact] lands on that frame (a step, skip intro, a resume); otherwise
     * it lands on the nearest keyframe, which is much faster on 4K or software decode (#767).
     */
    fun seekToMs(positionMs: Long, exact: Boolean = true) {
        if (!initialized) return
        mpv.command("seek", mpvSeekSeconds(positionMs), mpvSeekFlags(exact))
    }

    fun currentPositionMs(): Long {
        if (!initialized) return 0L
        val seconds = mpv.getPropertyDouble("time-pos/full")
            ?: mpv.getPropertyDouble("time-pos")
            ?: 0.0
        return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
    }

    fun durationMs(): Long {
        if (!initialized) return 0L
        // Observed as a double, which is the full value; /full only changes the string form.
        // Before the first event, the same fallback as currentPositionMs(): builds without the
        // /full sub-property report null.
        val seconds = observed.double(MPV_DURATION_PROPERTY) {
            mpv.getPropertyDouble("duration/full") ?: mpv.getPropertyDouble("duration")
        } ?: 0.0
        return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
    }

    /** Live HLS/DASH in mpv is typically reported as not seekable. VOD HLS is seekable. */
    fun isLiveStreamNow(): Boolean {
        if (!initialized) return false
        return observedFlag(MPV_SEEKABLE_PROPERTY) == false
    }

    fun isSeekableNow(): Boolean {
        if (!initialized) return false
        return observedFlag(MPV_SEEKABLE_PROPERTY) == true
    }

    fun setPlaybackSpeed(speed: Float) {
        if (!initialized) return
        mpv.setPropertyDouble("speed", speed.toDouble())
    }

    /**
     * The volume boost and Night mode (#633), applied live. Both go through one labelled `af`
     * entry (a limiter, with a compressor ahead of it in Night mode), so other audio filters are
     * kept and the boost no longer clips; mpv's own `volume` stays at 100% unless the filter
     * could not be set.
     */
    /** Force AC-3 transcoding is on for the current route. */
    private var ac3TranscodeOn = false

    /**
     * Puts mpv's AC-3 encoder at the end of the audio filters while [ac3TranscodeOn], or takes it
     * out. Removed and added again so it follows any filter added since.
     */
    private fun applyAc3TranscodeFilter() {
        if (!initialized) return
        runCatching { mpv.command("af", "remove", "@$MPV_AC3_TRANSCODE_LABEL") }
        if (ac3TranscodeOn) {
            runCatching { mpv.command("af", "add", "@$MPV_AC3_TRANSCODE_LABEL:lavcac3enc") }
                .onFailure { Log.w(TAG, "mpv AC-3 transcoding unavailable: ${it.message}") }
        }
    }

    fun applyAudioDynamics(amplificationDb: Int, nightMode: Boolean) {
        if (!initialized) return
        val clampedDb = amplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
        val filterApplied = runCatching {
            MpvAudioDynamicsFilter.commands(clampedDb, nightMode).forEach { mpv.command(*it) }
            // The encoder must stay last: the dynamics filter was just added after it.
            applyAc3TranscodeFilter()
        }.onFailure {
            Log.w(TAG, "Failed to apply audio filter on mpv (db=$clampedDb night=$nightMode): ${it.message}")
        }.isSuccess
        val targetVolumePercent = if (filterApplied) {
            MpvAudioDynamicsFilter.VOLUME_PERCENT
        } else {
            MpvAudioDynamicsFilter.fallbackVolumePercent(clampedDb)
        }.coerceIn(0.0, MPV_MAX_VOLUME_PERCENT)
        runCatching {
            mpv.setPropertyDouble("volume", targetVolumePercent)
        }.onFailure {
            Log.w(TAG, "Failed to apply audio amplification on mpv (db=$clampedDb): ${it.message}")
        }
    }

    /**
     * Sets mpv's audio language list. With [reselect], mpv also re-picks the audio track now
     * (`aid=auto`); without it, the list only applies to the next file, so a track the user chose
     * (or one already playing) is kept.
     */
    fun applyAudioLanguagePreferences(languages: List<String>, reselect: Boolean = true) {
        if (!initialized) return
        val normalized = languages
            .mapNotNull { language ->
                language.trim().takeIf { it.isNotBlank() }
            }
            .distinct()
        runCatching {
            // Empty value resets language preference back to default behavior.
            mpv.setPropertyString("alang", normalized.joinToString(","))
            // Re-run automatic audio selection with the latest preferences.
            if (reselect) mpv.setPropertyString("aid", "auto")
        }.onFailure {
            Log.w(TAG, "Failed to set audio language preference: ${it.message}")
        }
    }

    internal fun applyDemuxerCacheLimits(limits: MpvDemuxerCachePolicy.Limits) {
        if (limits == demuxerCacheLimits) return
        demuxerCacheLimits = limits
        if (!initialized) return
        runCatching {
            mpv.setPropertyString("demuxer-max-bytes", limits.forwardBytes.toString())
            mpv.setPropertyString("demuxer-max-back-bytes", limits.backBytes.toString())
        }.onFailure {
            Log.w(TAG, "Failed to apply mpv demuxer cache limits ($limits): ${it.message}")
        }
    }

    fun applyHardwareDecodeMode(mode: MpvHardwareDecodeMode) {
        hardwareDecodeMode = mode
        if (!initialized || hi10pGnextSoftwareFallbackActive) return
        runCatching {
            mpv.setPropertyString("hwdec", mode.toMpvHwdecValue())
        }.onFailure {
            Log.w(TAG, "Failed to apply mpv hardware decode mode ($mode): ${it.message}")
        }
    }

    fun applyHi10pGnextSoftwareFallback(active: Boolean) {
        hi10pGnextSoftwareFallbackActive = active
        if (!initialized || appliedHi10pGnextSoftwareFallback == active) return
        runCatching {
            val videoOutput = if (active) MPV_VIDEO_OUTPUT_GPU_NEXT else MPV_VIDEO_OUTPUT_GPU
            val hardwareDecoder = if (active) MPV_HWDEC_DISABLED else hardwareDecodeMode.toMpvHwdecValue()
            setVo(videoOutput)
            mpv.setPropertyString("vo", videoOutput)
            mpv.setPropertyString("hwdec", hardwareDecoder)
            appliedHi10pGnextSoftwareFallback = active
        }.onFailure {
            Log.w(TAG, "Failed to apply mpv Hi10P G-NEXT SW fallback (active=$active): ${it.message}")
        }
    }

    fun setSubtitleDelayMs(delayMs: Int) {
        if (!initialized) return
        runCatching {
            mpv.setPropertyDouble("sub-delay", delayMs / 1000.0)
        }.onFailure {
            Log.w(TAG, "Failed to set subtitle delay on mpv: ${it.message}")
        }
    }

    fun setAudioDelayMs(delayMs: Int) {
        if (!initialized) return
        runCatching {
            mpv.setPropertyDouble("audio-delay", audioDelayMsToSeconds(delayMs))
        }.onFailure {
            Log.w(TAG, "Failed to set audio delay on mpv (delayMs=$delayMs): ${it.message}")
        }
    }

    /**
     * Bluetooth A2DP/LE cannot carry encoded passthrough. Force a stereo PCM mix.
     * Mid-session route changes pass [reloadOutput] so AudioTrack follows the new device
     * without restarting video. True when mpv took the channels and passthrough list.
     */
    fun applyBluetoothAudioRoute(
        isBluetooth: Boolean,
        reloadOutput: Boolean = false,
        /** Codecs to pass through encoded ([mpvAudioSpdifCodecs]); empty decodes everything. */
        spdifCodecs: String = "",
        /** The Downmix setting: a stereo mix on any route, as ExoPlayer's FFmpeg path gives. */
        downmix: Boolean = false,
        /** Force AC-3 transcoding: encode what isn't passed through to AC-3 ([mpvTranscodesToAc3]). */
        transcodeToAc3: Boolean = false
    ): Boolean {
        ac3TranscodeOn = transcodeToAc3
        if (!initialized) return false
        val wasPaused = !isPlayingNow()
        return runCatching {
            mpv.setPropertyString("audio-channels", MpvBluetoothAudioPolicy.audioChannels(isBluetooth || downmix))
            mpv.setPropertyString(
                "audio-spdif",
                if (MpvBluetoothAudioPolicy.shouldClearAudioSpdif(isBluetooth)) "" else spdifCodecs
            )
            applyAc3TranscodeFilter()
            if (reloadOutput) {
                reloadAudioOutput()
                if (wasPaused) {
                    mpv.setPropertyBoolean("pause", true)
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to apply bluetooth audio route on mpv (bt=$isBluetooth): ${it.message}")
        }.isSuccess
    }

    private fun reloadAudioOutput() {
        val reloaded = runCatching {
            mpv.command("ao-reload")
            true
        }.getOrDefault(false)
        if (reloaded) return
        val aid = mpv.getPropertyString("aid")
        if (!aid.isNullOrBlank() && !aid.equals("no", ignoreCase = true)) {
            runCatching { mpv.setPropertyString("aid", aid) }
        }
    }

    fun applyAspectMode(mode: AspectMode) {
        currentAspectMode = mode
        pendingAspectRetryCount = 0
        removeCallbacks(aspectReapplyRunnable)
        applyAspectModeInternal(mode, allowRetry = true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == oldw && h == oldh) return
        pendingAspectRetryCount = 0
        removeCallbacks(aspectReapplyRunnable)
        post {
            applyAspectModeInternal(currentAspectMode, allowRetry = true)
        }
    }

    private fun applyAspectModeInternal(mode: AspectMode, allowRetry: Boolean) {
        val viewAspect = readViewAspectRatio(width, height)
        val videoAspect = readVideoAspectRatio()
        val scale = resolveAspectScale(
            mode = mode,
            viewAspect = viewAspect,
            videoAspect = videoAspect
        )
        scaleX = scale.scaleX
        scaleY = scale.scaleY
        if (
            allowRetry &&
            aspectModeNeedsVideoAspect(mode) &&
            (viewAspect <= 0f || videoAspect == null || videoAspect <= 0f)
        ) {
            scheduleAspectModeRefresh(resetRetryCount = false)
        }
    }

    private fun scheduleAspectModeRefresh(resetRetryCount: Boolean) {
        if (resetRetryCount) {
            pendingAspectRetryCount = 0
        }
        removeCallbacks(aspectReapplyRunnable)
        if (pendingAspectRetryCount >= MAX_ASPECT_RETRY_COUNT) {
            return
        }
        val delayMs = if (pendingAspectRetryCount == 0) 0L else ASPECT_RETRY_DELAY_MS
        pendingAspectRetryCount += 1
        postDelayed(aspectReapplyRunnable, delayMs)
    }

    var subtitleLiftFraction: Double = 0.0

    fun applySubtitleStyle(appStyle: SubtitleStyleSettings) {
        if (!initialized) return
        runCatching {
            // The system caption style when the user follows it and captions are on there (#936).
            val style = SystemCaptionStyle.resolveForMpv(context, appStyle)
            val scale = (style.size / 100.0).coerceIn(0.5, 3.0)
            val clampedOffset = style.verticalOffset.coerceIn(
                SUBTITLE_VERTICAL_OFFSET_MIN,
                SUBTITLE_VERTICAL_OFFSET_MAX
            )
            val normalizedOffset = (clampedOffset - SUBTITLE_VERTICAL_OFFSET_MIN).toDouble() /
                (SUBTITLE_VERTICAL_OFFSET_MAX - SUBTITLE_VERTICAL_OFFSET_MIN).toDouble()
            val subPos = MPV_SUB_POS_AT_BOTTOM -
                (normalizedOffset * (MPV_SUB_POS_AT_BOTTOM - MPV_SUB_POS_AT_TOP))
            val subMarginY = (MPV_SUB_MARGIN_Y_MIN +
                (normalizedOffset * (MPV_SUB_MARGIN_Y_MAX - MPV_SUB_MARGIN_Y_MIN))).toInt()
            val outlineSize = when {
                !style.outlineEnabled -> 0.0
                isAssOrSsaSubtitleSelectedNow() -> SubtitleStyleSettings.OUTLINE_WIDTH.toDouble()
                else -> 1.0
            }
            val backgroundAlpha = (style.backgroundColor ushr 24) and 0xFF
            val borderStyle = if (backgroundAlpha > 0) "background-box" else "outline-and-shadow"
            // In background-box mode, sub-shadow-offset controls the box padding/margin
            val shadowOffset = if (backgroundAlpha > 0) 5.0 else 0.0

            mpv.setPropertyDouble("sub-scale", scale)
            mpv.setPropertyBoolean("sub-bold", style.bold)
            mpv.setPropertyDouble("sub-outline-size", outlineSize)
            val liftedSubPos = if (subtitleLiftFraction > 0.0) {
                minOf(subPos, 100.0 * (1.0 - subtitleLiftFraction))
            } else {
                subPos
            }
            mpv.setPropertyDouble("sub-pos", liftedSubPos)
            mpv.setPropertyInt("sub-margin-y", subMarginY)
            mpv.setPropertyDouble("sub-shadow-offset", shadowOffset)
            mpv.setPropertyString("sub-border-style", borderStyle)
            mpv.setPropertyString("sub-color", toMpvColor(style.textColor))
            mpv.setPropertyString("sub-back-color", toMpvColor(style.backgroundColor))
            mpv.setPropertyString("sub-outline-color", toMpvColor(style.outlineColor))
            mpv.setPropertyBoolean("sub-filter-sdh", style.stripSdh)
            mpv.setPropertyBoolean("sub-filter-sdh-harder", style.stripSdh)
        }.onFailure {
            Log.w(TAG, "Failed to apply subtitle style on mpv: ${it.message}")
        }
    }

    private fun isAssOrSsaSubtitleSelectedNow(): Boolean {
        if (!initialized) return false
        val trackCount = mpv.getPropertyInt("track-list/count") ?: return false
        if (trackCount <= 0) return false

        val selectedSubtitleId = mpv.getPropertyString("sid")?.toIntOrNull()
            ?: mpv.getPropertyInt("current-tracks/sub/id")

        for (i in 0 until trackCount) {
            val type = mpv.getPropertyString("track-list/$i/type")?.lowercase(Locale.US) ?: continue
            if (type != "sub") continue

            val isSelectedByFlag = mpv.getPropertyBoolean("track-list/$i/selected") == true
            val trackId = mpv.getPropertyInt("track-list/$i/id")
            val isSelected = isSelectedByFlag || (selectedSubtitleId != null && trackId == selectedSubtitleId)
            if (!isSelected) continue

            val codec = mpv.getPropertyString("track-list/$i/codec")
                ?.trim()
                ?.lowercase(Locale.US)
                ?: return false
            // mpv reads an addon subtitle's format from its content, so its codec covers those too.
            return PlayerSubtitleUtils.isSelectedSubtitleAss(listOf(codec), selectedAddonUrl = null, assUrlsByContent = emptySet())
        }
        return false
    }

    fun selectAudioTrackById(trackId: Int): Boolean {
        if (!initialized) return false
        return runCatching {
            mpv.setPropertyInt("aid", trackId)
            true
        }.getOrElse {
            Log.w(TAG, "Failed to select audio track id=$trackId: ${it.message}")
            false
        }
    }

    fun selectSubtitleTrackById(trackId: Int): Boolean {
        if (!initialized) return false
        return runCatching {
            mpv.setPropertyBoolean("sub-visibility", true)
            mpv.setPropertyInt("sid", trackId)
            true
        }.getOrElse {
            Log.w(TAG, "Failed to select subtitle track id=$trackId: ${it.message}")
            false
        }
    }

    fun disableSubtitles(): Boolean {
        if (!initialized) return false
        return runCatching {
            mpv.setPropertyString("sid", "no")
            mpv.setPropertyBoolean("sub-visibility", false)
            true
        }.getOrElse {
            Log.w(TAG, "Failed to disable subtitles: ${it.message}")
            false
        }
    }

    fun addAndSelectExternalSubtitle(
        url: String,
        title: String? = null,
        language: String? = null
    ): Boolean {
        if (!initialized) return false
        if (url.isBlank()) return false
        return runCatching {
            // "cached" avoids duplicate re-loads for the same external subtitle.
            val safeTitle = title?.takeIf { it.isNotBlank() }
            val safeLanguage = language?.takeIf { it.isNotBlank() }
            when {
                safeTitle != null && safeLanguage != null ->
                    mpv.command("sub-add", url, "cached", safeTitle, safeLanguage)
                safeTitle != null ->
                    mpv.command("sub-add", url, "cached", safeTitle)
                else ->
                    mpv.command("sub-add", url, "cached")
            }
            mpv.setPropertyBoolean("sub-visibility", true)
            true
        }.getOrElse {
            Log.w(TAG, "Failed to add external subtitle: ${it.message}")
            false
        }
    }

    fun applySubtitleLanguagePreferences(preferred: String, secondary: String?) {
        if (!initialized) return
        val languages = listOfNotNull(
            preferred.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) },
            secondary?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
        )
        if (languages.isEmpty()) {
            disableSubtitles()
            return
        }
        runCatching {
            mpv.setPropertyString("slang", languages.joinToString(","))
        }.onFailure {
            Log.w(TAG, "Failed to set subtitle language preference: ${it.message}")
        }
    }

    fun readTrackSnapshot(): MpvTrackSnapshot {
        if (!initialized) return MpvTrackSnapshot(emptyList(), emptyList())
        val trackCount = runCatching { mpv.getPropertyInt("track-list/count") ?: 0 }
            .getOrDefault(0)
        if (trackCount <= 0) {
            return MpvTrackSnapshot(emptyList(), emptyList())
        }

        val selectedAudioTrackId = mpv.getPropertyString("aid")?.toIntOrNull()
            ?: mpv.getPropertyInt("current-tracks/audio/id")
        val selectedSubtitleTrackId = mpv.getPropertyString("sid")?.toIntOrNull()
            ?: mpv.getPropertyInt("current-tracks/sub/id")

        val audioTracks = mutableListOf<MpvTrack>()
        val subtitleTracks = mutableListOf<MpvTrack>()

        for (i in 0 until trackCount) {
            val type = mpv.getPropertyString("track-list/$i/type")?.lowercase() ?: continue
            val id = mpv.getPropertyInt("track-list/$i/id") ?: continue
            val language = mpv.getPropertyString("track-list/$i/lang")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val title = mpv.getPropertyString("track-list/$i/title")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val codec = mpv.getPropertyString("track-list/$i/codec")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val selectedByFlag = mpv.getPropertyBoolean("track-list/$i/selected") == true
            val external = mpv.getPropertyBoolean("track-list/$i/external") == true
            val channelCount = mpv.getPropertyInt("track-list/$i/demux-channel-count")
                ?: mpv.getPropertyInt("track-list/$i/audio-channels")
                ?: mpv.getPropertyInt("track-list/$i/channels")
            val codecProfile = if (type == "audio") {
                runCatching { mpv.getPropertyString("track-list/$i/codec-profile") }.getOrNull()
                    ?.trim()?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val sampleRate = if (type == "audio") {
                runCatching { mpv.getPropertyInt("track-list/$i/demux-samplerate") }.getOrNull()?.takeIf { it > 0 }
            } else {
                null
            }
            // The stream's own flag for a narrated track (mpv 0.37+); absent on older builds.
            val visualImpaired = type == "audio" &&
                runCatching { mpv.getPropertyBoolean("track-list/$i/visual-impaired") }.getOrNull() == true
            val hearingImpaired = type == "sub" &&
                runCatching { mpv.getPropertyBoolean("track-list/$i/hearing-impaired") }.getOrNull() == true
            val forced = (mpv.getPropertyBoolean("track-list/$i/forced") == true) || listOfNotNull(title, language).any {
                it.contains("forced", ignoreCase = true)
            }
            val selected = when (type) {
                "audio" -> (selectedAudioTrackId != null && selectedAudioTrackId == id) || selectedByFlag
                "sub" -> (selectedSubtitleTrackId != null && selectedSubtitleTrackId == id) || selectedByFlag
                else -> selectedByFlag
            }

            when (type) {
                "audio" -> {
                    audioTracks += MpvTrack(
                        id = id,
                        type = type,
                        name = title ?: language ?: context.getString(com.fetch.tv.R.string.player_track_audio_fallback, id),
                        language = language,
                        codec = codec,
                        channelCount = channelCount,
                        isSelected = selected,
                        isForced = false,
                        isExternal = external,
                        title = title,
                        codecProfile = codecProfile,
                        sampleRate = sampleRate,
                        describesVideo = visualImpaired
                    )
                }

                "sub" -> {
                    subtitleTracks += MpvTrack(
                        id = id,
                        type = type,
                        name = title ?: language ?: context.getString(com.fetch.tv.R.string.player_track_subtitle_fallback, id),
                        language = language,
                        codec = codec,
                        channelCount = null,
                        isSelected = selected,
                        isForced = forced,
                        isExternal = external,
                        title = title,
                        hearingImpaired = hearingImpaired
                    )
                }
            }
        }

        return MpvTrackSnapshot(
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks
        )
    }

    fun releasePlayer() {
        if (!initialized) return
        removeCallbacks(aspectReapplyRunnable)
        runCatching { mpv.removeObserver(observedStateRelay) }
        runCatching { destroy() }
            .onFailure { Log.w(TAG, "Failed to destroy libmpv view cleanly: ${it.message}") }
        initialized = false
        attachedSurface = null
        hasQueuedInitialMedia = false
        lastMediaRequestKey = null
        pendingInitialMediaUrl = null
        pendingInitialStartOption = null
        deferredLoadUntilSurface = false
        requestedMediaUrl = null
        pathAtMediaRequest = null
        appliedHi10pGnextSoftwareFallback = null
        observed.clear()
    }

    override fun initOptions() {
        mpv.setOptionString("profile", "fast")
        mpv.setOptionString("msg-level", "ffmpeg=warn,vd=warn,ad=warn,vo=warn,ao=warn,demux=warn,lavf=warn,cplayer=warn,autoconvert=warn,hwupload=warn")
        setVo(if (hi10pGnextSoftwareFallbackActive) MPV_VIDEO_OUTPUT_GPU_NEXT else MPV_VIDEO_OUTPUT_GPU)
        mpv.setOptionString("gpu-context", "android")
        mpv.setOptionString("opengl-es", "yes")
        mpv.setOptionString("user-agent", PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
        // Streams are direct links: the youtube-dl hook only adds a probe and log noise per load.
        mpv.setOptionString("ytdl", "no")
        // Preserve native ASS/SSA styling behavior on MPV.
        mpv.setOptionString("sub-ass-override", "no")
        mpv.setOptionString("sub-codepage", "auto:utf-8")
        mpv.setOptionString("sub-font", "Roboto")
        mpv.setOptionString("sub-use-margins", "yes")
        mpv.setOptionString("sub-ass-force-margins", "yes")
        mpv.setOptionString(
            "hwdec",
            if (hi10pGnextSoftwareFallbackActive) MPV_HWDEC_DISABLED else hardwareDecodeMode.toMpvHwdecValue()
        )
        appliedHi10pGnextSoftwareFallback = hi10pGnextSoftwareFallbackActive
        mpv.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        mpv.setOptionString("ao", "audiotrack,opensles")
        mpv.setOptionString("audio-set-media-role", "yes")
        mpv.setOptionString("tls-verify", "yes")
        mpv.setOptionString("tls-ca-file", "${context.filesDir.path}/cacert.pem")
        mpv.setOptionString("demuxer-max-bytes", demuxerCacheLimits.forwardBytes.toString())
        mpv.setOptionString("demuxer-max-back-bytes", demuxerCacheLimits.backBytes.toString())
        mpv.setOptionString("keep-open", "yes")
        // Without it a dead connection waits on mpv's default before the stall watchdog's
        // recovery can reopen the stream (#697).
        mpv.setOptionString("network-timeout", "30")
        mpv.setOptionString("volume-max", MPV_MAX_VOLUME_PERCENT.toInt().toString())
    }

    override fun postInitOptions() {
        mpv.setOptionString("save-position-on-quit", "no")
    }

    override fun observeProperties() {
        // Position and the cache length change continuously and are polled by
        // PlayerRuntimeController's tick. Track-list changes are pushed so the poll can skip
        // re-reading an unchanged track list; the state that changes on events (pause,
        // buffering, end of file, seekability, duration) is pushed into `observed` (#910).
        mpv.observeProperty(MPV_TRACK_LIST_PROPERTY, MPV.mpvFormat.MPV_FORMAT_NONE)
        mpv.observeProperty(MPV_CHAPTER_LIST_PROPERTY, MPV.mpvFormat.MPV_FORMAT_NONE)
        observed.clear()
        runCatching { mpv.removeObserver(observedStateRelay) }
        mpv.addObserver(observedStateRelay)
        for (property in MPV_OBSERVED_FLAG_PROPERTIES) {
            mpv.observeProperty(property, MPV.mpvFormat.MPV_FORMAT_FLAG)
        }
        for (property in MPV_OBSERVED_DOUBLE_PROPERTIES) {
            mpv.observeProperty(property, MPV.mpvFormat.MPV_FORMAT_DOUBLE)
        }
    }

    /** The loaded file's chapters from mpv's `chapter-list`; empty when it has none. */
    fun readChapters(): List<com.fetch.tv.core.player.Chapter> {
        if (!initialized) return emptyList()
        val count = runCatching { mpv.getPropertyInt("chapter-list/count") }.getOrNull() ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val seconds = runCatching { mpv.getPropertyDouble("chapter-list/$index/time") }.getOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?: return@mapNotNull null
            com.fetch.tv.core.player.Chapter(
                startMs = (seconds * 1_000.0).roundToLong(),
                title = runCatching { mpv.getPropertyString("chapter-list/$index/title") }.getOrNull()
            )
        }
    }

    private fun applyHeaders(headers: Map<String, String>) {
        // CR/LF in an add-on supplied value would end the header line and inject another one.
        val lines = headers.entries
            .map { (key, value) -> key.stripLineBreaks().trim() to value.stripLineBreaks().trim() }
            .filter { (key, value) -> key.isNotBlank() && value.isNotBlank() }
            .sortedWith(compareBy({ it.first.lowercase(Locale.ROOT) }, { it.second }))
            .map { (key, value) -> "$key: $value" }
        // A node array sets the list item by item, so commas and backslashes in values need no
        // escaping (the string form's escaping is easy to get wrong).
        val setAsNode = runCatching {
            mpv.setPropertyNode(
                "http-header-fields",
                MPVNode.ArrayNode(lines.map { MPVNode.StringNode(it) }.toTypedArray())
            )
        }.isSuccess
        if (setAsNode) return
        val raw = lines.joinToString(separator = ",") { it.replace(",", "\\,") }
        mpv.setPropertyString("http-header-fields", raw)
    }

    private fun String.stripLineBreaks(): String = replace("\r", "").replace("\n", "")

    private fun buildMediaRequestKey(url: String, headers: Map<String, String>): String {
        val normalizedHeaders = headers.entries
            .filter { it.key.isNotBlank() && it.value.isNotBlank() }
            .sortedWith(compareBy({ it.key.lowercase(Locale.ROOT) }, { it.value }))
            .joinToString(separator = "|") { "${it.key.trim()}:${it.value.trim()}" }
        return "$url#$normalizedHeaders"
    }

    private fun MpvHardwareDecodeMode.toMpvHwdecValue(): String {
        return when (this) {
            MpvHardwareDecodeMode.LEGACY_DIRECT_COPY -> "mediacodec,mediacodec-copy"
            MpvHardwareDecodeMode.AUTO_SAFE -> "auto-safe"
            MpvHardwareDecodeMode.HARDWARE_COPY -> "mediacodec-copy"
            MpvHardwareDecodeMode.HARDWARE_DIRECT -> "mediacodec"
            MpvHardwareDecodeMode.DISABLED -> "no"
        }
    }

    private fun toMpvColor(color: Int): String {
        return String.format(Locale.US, "#%08X", color)
    }

    private fun readVideoAspectRatio(): Float? {
        if (!initialized) return null

        val directAspect = runCatching {
            mpv.getPropertyDouble("video-out-params/aspect")
                ?: mpv.getPropertyDouble("video-params/aspect")
        }.getOrNull()
        if (directAspect != null && directAspect > 0.0) {
            return directAspect.toFloat()
        }

        val width = runCatching {
            mpv.getPropertyInt("video-out-params/dw")
                ?: mpv.getPropertyInt("video-params/w")
        }.getOrNull() ?: return null
        val height = runCatching {
            mpv.getPropertyInt("video-out-params/dh")
                ?: mpv.getPropertyInt("video-params/h")
        }.getOrNull() ?: return null
        if (width <= 0 || height <= 0) return null

        return width.toFloat() / height.toFloat()
    }

    companion object {
        private const val TAG = "FetchMpvSurfaceView"
        private const val MPV_VIDEO_OUTPUT_GPU = "gpu"
        private const val MPV_VIDEO_OUTPUT_GPU_NEXT = "gpu-next"
        private const val MPV_HWDEC_DISABLED = "no"
        /** `loadfile` insertion index; only meaningful for insert-at flags, -1 is mpv's default. */
        private const val LOADFILE_DEFAULT_INDEX = "-1"
        private const val MPV_MAX_VOLUME_PERCENT = 400.0
        private const val ASPECT_RETRY_DELAY_MS = 120L
        private const val MAX_ASPECT_RETRY_COUNT = 10
        private const val SUBTITLE_VERTICAL_OFFSET_MIN = -20
        private const val SUBTITLE_VERTICAL_OFFSET_MAX = 50
        private const val MPV_SUB_POS_AT_BOTTOM = 103.4
        private const val MPV_SUB_POS_AT_TOP = 72.4
        private const val MPV_SUB_MARGIN_Y_MIN = 0
        private const val MPV_SUB_MARGIN_Y_MAX = 60
    }
}

data class MpvTrackSnapshot(
    val audioTracks: List<MpvTrack>,
    val subtitleTracks: List<MpvTrack>
)

/** The label of the AC-3 encoder Force AC-3 transcoding adds to mpv's audio filters (#767). */
private const val MPV_AC3_TRANSCODE_LABEL = "fetch-ac3"

/** What mpv decoded about the picture's dynamic range (#913). */
data class MpvHdrSignal(val transfer: String, val dolbyVisionProfile: Int?)

/** mpv's view of the video it plays, for Stream Info and the debug overlay (#767). */
data class MpvVideoInfo(
    /** ffmpeg's codec id ("hevc"), or mpv's description when it has no id. */
    val codec: String?,
    val width: Int?,
    val height: Int?,
    /** The container's frame rate, else mpv's estimate. */
    val fps: Double?,
    val videoBitrateBps: Long?,
    val audioBitrateBps: Long?,
    val cacheAheadMs: Long?,
    val durationMs: Long?,
    val droppedFrames: Int?
)

data class MpvTrack(
    val id: Int,
    val type: String,
    val name: String,
    val language: String?,
    val codec: String?,
    val channelCount: Int?,
    val isSelected: Boolean,
    val isForced: Boolean,
    val isExternal: Boolean,
    /** The stream's own title, without the language fallback [name] gets. */
    val title: String? = null,
    /** ffmpeg's profile name ("DTS-HD MA", "HE-AAC"), for the codec label. */
    val codecProfile: String? = null,
    val sampleRate: Int? = null,
    /** Flagged by the stream as audio description. */
    val describesVideo: Boolean = false,
    /** Flagged by the stream as subtitles for the deaf and hard of hearing (mpv 0.37+). */
    val hearingImpaired: Boolean = false
)

/**
 * The path that position readings for [url] must move off. Null means none: nothing was loaded,
 * or [url] repeats a request whose media has already loaded. A repeat of a pending request keeps
 * its baseline.
 */
internal fun mpvPathBaselineForRequest(
    url: String,
    requestedUrl: String?,
    pathAtRequest: String?,
    currentPath: String?
): String? {
    if (url != requestedUrl) return currentPath?.takeIf { it.isNotEmpty() }
    return if (isMpvPositionFromMediaRequest(url, pathAtRequest, currentPath)) null else pathAtRequest
}

/**
 * mpv can keep reporting the previous file's properties until a `loadfile replace` starts the new one.
 * Readings count once `path` equals the requested URL, or differs from the path seen at request
 * time, since a URL that mpv loads as a playlist reports its entry as `path`.
 */
internal fun isMpvPositionFromMediaRequest(
    requestedUrl: String?,
    pathAtRequest: String?,
    currentPath: String?
): Boolean {
    if (requestedUrl == null) return true
    if (currentPath.isNullOrEmpty()) return false
    return currentPath == requestedUrl || currentPath != pathAtRequest
}
