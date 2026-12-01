@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import androidx.media3.common.Player
import com.fetch.tv.data.local.AudioOutputChannels
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Debounce window so flapping add/remove events coalesce into one route decision. */
private const val AUDIO_ROUTE_CHANGE_DEBOUNCE_MS = 700L

internal enum class BluetoothRoutePlaybackAction {
    NONE,
    UPDATE_SINK_IN_PLACE,
    UPDATE_MPV_IN_PLACE,
}

/**
 * Bluetooth connect/disconnect must never rebuild the player: that restarts video from a
 * seek point and shows the loading overlay. Update PCM/passthrough (Exo) or stereo/delay
 * (MPV) on the live engine instead.
 */
internal fun decideBluetoothRoutePlaybackAction(
    wasBluetooth: Boolean,
    isBluetooth: Boolean,
    usingMpv: Boolean,
    oldRouteKey: String? = null,
    newRouteKey: String? = null
): BluetoothRoutePlaybackAction {
    val bluetoothStateChanged = wasBluetooth != isBluetooth
    val bluetoothDeviceChanged = isBluetooth &&
        !oldRouteKey.isNullOrBlank() &&
        !newRouteKey.isNullOrBlank() &&
        oldRouteKey != newRouteKey
    if (!bluetoothStateChanged && !bluetoothDeviceChanged) {
        return BluetoothRoutePlaybackAction.NONE
    }
    return if (usingMpv) {
        BluetoothRoutePlaybackAction.UPDATE_MPV_IN_PLACE
    } else {
        BluetoothRoutePlaybackAction.UPDATE_SINK_IN_PLACE
    }
}

internal object MpvBluetoothAudioPolicy {
    const val STEREO_CHANNELS = "stereo"
    const val AUTO_CHANNELS = "auto"

    fun audioChannels(isBluetooth: Boolean): String {
        return if (isBluetooth) STEREO_CHANNELS else AUTO_CHANNELS
    }

    fun shouldClearAudioSpdif(isBluetooth: Boolean): Boolean = isBluetooth
}

/**
 * The codecs mpv passes through to the receiver undecoded (#767), as mpv's `audio-spdif` list.
 * Empty on Bluetooth (A2DP can't carry it) and with Downmix on (a stereo mix needs the PCM). The
 * others follow what the HDMI or optical route reports, as ExoPlayer's audio capabilities do.
 * With Force AC-3 transcoding on, only AC-3 passes through: everything else is decoded and
 * encoded to AC-3 ([mpvTranscodesToAc3]), since an optical link carries nothing richer.
 */
internal fun mpvAudioSpdifCodecs(
    isBluetooth: Boolean,
    downmix: Boolean,
    forceOptical: Boolean,
    supportsAc3: Boolean,
    supportsEac3: Boolean,
    supportsDts: Boolean,
    supportsDtsHd: Boolean,
    supportsTrueHd: Boolean
): String {
    if (isBluetooth || downmix) return ""
    if (forceOptical) return "ac3"
    return buildList {
        if (supportsAc3) add("ac3")
        if (supportsEac3) add("eac3")
        // mpv's dts-hd passes the core to receivers that only take DTS, so it covers both.
        when {
            supportsDtsHd -> add("dts-hd")
            supportsDts -> add("dts")
        }
        if (supportsTrueHd) add("truehd")
    }.joinToString(",")
}

/**
 * Force AC-3 transcoding on mpv (#767): every track that isn't AC-3 already is encoded to Dolby
 * Digital 5.1 (mpv's lavcac3enc), as the setting promises. Not on Bluetooth or with Downmix on.
 */
internal fun mpvTranscodesToAc3(isBluetooth: Boolean, downmix: Boolean, forceOptical: Boolean): Boolean =
    forceOptical && !isBluetooth && !downmix

/** [mpvAudioSpdifCodecs] for the route playing now, from the platform's audio capabilities. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun PlayerRuntimeController.mpvSpdifCodecsForCurrentRoute(isBluetooth: Boolean): String {
    if (isBluetooth || mpvDownmixSetting) return ""
    val caps = runCatching {
        androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(
            context,
            androidx.media3.common.AudioAttributes.DEFAULT,
            null
        )
    }.getOrNull() ?: return ""
    return mpvAudioSpdifCodecs(
        isBluetooth = false,
        downmix = false,
        forceOptical = mpvForceOpticalPassthroughSetting,
        supportsAc3 = caps.supportsEncoding(androidx.media3.common.C.ENCODING_AC3),
        supportsEac3 = caps.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3) ||
            caps.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3_JOC),
        supportsDts = caps.supportsEncoding(androidx.media3.common.C.ENCODING_DTS),
        supportsDtsHd = caps.supportsEncoding(androidx.media3.common.C.ENCODING_DTS_HD),
        supportsTrueHd = caps.supportsEncoding(androidx.media3.common.C.ENCODING_DOLBY_TRUEHD)
    )
}

/** Applies the route's channels and passthrough to mpv (#767). */
internal fun PlayerRuntimeController.applyMpvAudioRoute(
    view: FetchMpvSurfaceView,
    isBluetooth: Boolean,
    reloadOutput: Boolean = false
) {
    val spdif = mpvSpdifCodecsForCurrentRoute(isBluetooth)
    val applied = view.applyBluetoothAudioRoute(
        isBluetooth = isBluetooth,
        reloadOutput = reloadOutput,
        spdifCodecs = spdif,
        downmix = mpvDownmixSetting,
        transcodeToAc3 = mpvTranscodesToAc3(isBluetooth, mpvDownmixSetting, mpvForceOpticalPassthroughSetting)
    )
    mpvAppliedSpdifCodecs = nextAppliedSpdifCodecs(mpvAppliedSpdifCodecs, spdif, applied)
}

/**
 * The passthrough list mpv now has: [requested] once it took it, else what it had. A failed or
 * early update (mpv not up yet) leaves the old value, so the next output change tries again.
 */
internal fun nextAppliedSpdifCodecs(previous: String?, requested: String, applied: Boolean): String? =
    if (applied) requested else previous

internal fun audioDelayMsToSeconds(delayMs: Int): Double {
    return delayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS) / 1000.0
}

internal suspend fun PlayerRuntimeController.applyStoredAudioDelayForCurrentRouteIfEnabled() {
    if (!rememberAudioDelayPerDeviceEnabled) return

    val route = AudioOutputRouteDetector.detect(context) ?: return
    currentAudioOutputRoute = route

    val storedDelayMs = audioDelayRouteDataStore.loadDelayMs(route.key) ?: 0
    audioDelayParts = audioDelayParts.withDevice(storedDelayMs)
    applyEffectiveAudioDelay()
    Log.d(
        PlayerRuntimeController.TAG,
        "Applied audio delay ${storedDelayMs}ms (+${audioDelayParts.streamMs}ms from stream, " +
            "${audioDelayParts.sessionAdjustMs}ms manual on stream) for route=${route.key}"
    )
}

internal fun PlayerRuntimeController.persistAudioDelayForCurrentRoute(delayMs: Int) {
    if (!rememberAudioDelayPerDeviceEnabled) return

    val route = AudioOutputRouteDetector.detect(context) ?: currentAudioOutputRoute ?: return
    currentAudioOutputRoute = route
    scope.launch {
        audioDelayRouteDataStore.saveDelayMs(route.key, delayMs)
    }
}

internal fun PlayerRuntimeController.registerAudioDelayRouteCallback() {
    if (audioOutputRouteCallback != null) return

    val audioManager = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? AudioManager ?: return
    val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            onAudioOutputRouteMaybeChanged("added", addedDevices)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            onAudioOutputRouteMaybeChanged("removed", removedDevices)
        }
    }

    runCatching {
        audioManager.registerAudioDeviceCallback(callback, null)
        audioOutputRouteCallback = callback
        Log.d(PlayerRuntimeController.TAG, "Registered audio output route callback")
    }.onFailure {
        Log.w(PlayerRuntimeController.TAG, "Failed to register audio route callback", it)
    }
}

internal fun PlayerRuntimeController.unregisterAudioDelayRouteCallback() {
    val callback = audioOutputRouteCallback ?: return
    val audioManager = context.getSystemService(android.content.Context.AUDIO_SERVICE) as? AudioManager ?: return
    runCatching {
        audioManager.unregisterAudioDeviceCallback(callback)
    }.onFailure {
        Log.w(PlayerRuntimeController.TAG, "Failed to unregister audio route callback", it)
    }
    audioOutputRouteCallback = null
}

private fun PlayerRuntimeController.onAudioOutputRouteMaybeChanged(
    reason: String,
    devices: Array<out AudioDeviceInfo>
) {
    if (isReleasingPlayer) return
    if (_exoPlayer == null && !isUsingMpvEngine()) return

    Log.d(
        PlayerRuntimeController.TAG,
        "Audio device $reason (count=${devices.size}); scheduling route re-probe"
    )

    audioRouteChangeJob?.cancel()
    audioRouteChangeJob = scope.launch {
        delay(AUDIO_ROUTE_CHANGE_DEBOUNCE_MS)
        if (isReleasingPlayer) return@launch

        val oldRoute = currentAudioOutputRoute
        val newRoute = AudioOutputRouteDetector.detect(context)
        if (newRoute != null) {
            currentAudioOutputRoute = newRoute
        }

        if (rememberAudioDelayPerDeviceEnabled) {
            applyStoredAudioDelayForCurrentRouteIfEnabled()
        }

        val wasBluetooth = oldRoute?.isBluetooth == true
        val isBluetooth = (newRoute ?: currentAudioOutputRoute)?.isBluetooth == true
        when (
            decideBluetoothRoutePlaybackAction(
                wasBluetooth = wasBluetooth,
                isBluetooth = isBluetooth,
                usingMpv = isUsingMpvEngine(),
                oldRouteKey = oldRoute?.key,
                newRouteKey = (newRoute ?: currentAudioOutputRoute)?.key
            )
        ) {
            BluetoothRoutePlaybackAction.NONE -> {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "Audio route after device $reason: bluetooth=$isBluetooth (was=$wasBluetooth); player stays running"
                )
                // Another wired output (a receiver for the TV's speakers, say) takes other
                // formats: mpv's passthrough list follows it, in place (#767).
                if (isUsingMpvEngine() && mpvSpdifCodecsForCurrentRoute(isBluetooth) != mpvAppliedSpdifCodecs) {
                    Log.i(PlayerRuntimeController.TAG, "Audio output after device $reason takes other formats; updating mpv passthrough")
                    applyMpvBluetoothAudioRouteInPlace(isBluetooth)
                }
            }
            BluetoothRoutePlaybackAction.UPDATE_SINK_IN_PLACE -> {
                if (_exoPlayer == null) return@launch
                Log.i(
                    PlayerRuntimeController.TAG,
                    "Bluetooth media route changed $wasBluetooth → $isBluetooth after device $reason; " +
                        "updating PCM policy in place (player stays running)"
                )
                applyBluetoothAudioRouteInPlace(isBluetooth)
            }
            BluetoothRoutePlaybackAction.UPDATE_MPV_IN_PLACE -> {
                Log.i(
                    PlayerRuntimeController.TAG,
                    "Bluetooth media route changed $wasBluetooth → $isBluetooth after device $reason; " +
                        "updating MPV stereo/delay in place (player stays running)"
                )
                applyMpvBluetoothAudioRouteInPlace(isBluetooth)
            }
        }
    }
}

internal fun PlayerRuntimeController.applyBluetoothAudioRouteInPlace(isBluetooth: Boolean) {
    val wasPlaying = hasActivePlayIntent() && !userPausedManually
    val sink = playbackSpeedAwareAudioSink
    if (sink != null && sink.isBluetoothForcePcm() == isBluetooth) {
        Log.d(
            PlayerRuntimeController.TAG,
            "Bluetooth PCM policy already $isBluetooth; " +
                if (wasPlaying) "player keeps running" else "player stays paused"
        )
        if (!wasPlaying || userPausedManually) {
            _exoPlayer?.let { player ->
                player.playWhenReady = false
                player.pause()
            }
        }
        return
    }

    val wasBluetoothPcm = sink?.isBluetoothForcePcm() == true
    sink?.setBluetoothForcePcm(isBluetooth)

    val settings = currentPlayerSettingsForReport
    val forceOptical = !isBluetooth &&
        settings.forceOpticalPassthrough &&
        settings.decoderPriority != 0
    val downmixEnabled = settings.effectiveDownmixEnabled || isBluetooth
    val outputChannels = if (isBluetooth) {
        AudioOutputChannels.CHANNELS_2_0
    } else {
        settings.audioOutputChannels
    }
    ffmpegAudioRenderer?.setForceOpticalPassthrough(forceOptical)
    if (downmixEnabled) {
        ffmpegAudioRenderer?.setAudioOutputChannels(
            outputChannels.ffmpegLayoutName,
            outputChannels.channelCount
        )
        ffmpegAudioRenderer?.setDownmixNormalizationEnabled(!settings.maintainOriginalAudioOnDownmix)
    } else {
        ffmpegAudioRenderer?.setAudioOutputChannels(null, 0)
        ffmpegAudioRenderer?.setDownmixNormalizationEnabled(false)
    }

    sink?.notifyAudioProcessingRequirementChanged()
    _exoPlayer?.let { player ->
        // Re-announcing capabilities alone keeps the renderer on the path it picked when it was
        // enabled (#737), so restart the audio path the way a speed change does when the track
        // has to move between passthrough and PCM.
        val restartAudioPath = sink != null && BluetoothAudioPathPolicy.needsRestart(
            wasBluetooth = wasBluetoothPcm,
            isBluetooth = isBluetooth,
            encodedOutputActive = sink.isEncodedOutputActive(),
            canRestorePassthrough = sink.canRestorePassthroughAtNormalSpeed(player.audioFormat),
            playbackSpeed = player.playbackParameters.speed
        )
        if (restartAudioPath && player.playbackState != Player.STATE_IDLE) {
            Log.i(
                PlayerRuntimeController.TAG,
                "Bluetooth route change moves audio between passthrough and PCM; restarting the audio path"
            )
            holdExoTracksAcrossStop = true
            player.stop()
            player.prepare()
        }
        if (!wasPlaying || userPausedManually) {
            player.playWhenReady = false
            player.pause()
        }
    }
}

internal fun PlayerRuntimeController.applyMpvBluetoothAudioRouteInPlace(isBluetooth: Boolean) {
    val view = mpvView ?: return
    val wasPlaying = hasActivePlayIntent() && !userPausedManually
    applyMpvAudioRoute(view, isBluetooth, reloadOutput = true)
    // ao-reload can drop live properties; re-pin the current per-route delay.
    view.setAudioDelayMs(_uiState.value.audioDelayMs)
    view.applyAudioDynamics(_uiState.value.audioAmplificationDb, _uiState.value.nightModeEnabled)
    if (!wasPlaying || userPausedManually) {
        view.setPaused(true)
    }
}
