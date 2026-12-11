package com.fetch.tv.core.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.TrailerSettingsDataStore
import com.fetch.tv.ui.screens.settings.MemoryBudget
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Application-scoped singleton that holds a single ExoPlayer instance dedicated to
 * trailer/preview playback on the home screen.
 *
 * Creating and tearing down ExoPlayer for every poster focus is extremely expensive
 * (codec init, hardware decoder allocation). This pool keeps one instance alive and
 * reuses it across focus changes. The player is stopped and cleared between uses but
 * never released except by [yield] (a memory trim or the full-screen player).
 *
 * When the full-screen player needs hardware decoders, call [yield] to free
 * codec resources without destroying the instance. Call [reclaim] when returning to
 * the home screen to lazily rebuild if needed.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Singleton
class TrailerPlayerPool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val trailerSettingsDataStore: TrailerSettingsDataStore
) {
    companion object {
        private const val TAG = "TrailerPlayerPool"

        // A trailer plays on top of the home UI and its image caches, so it gets a small byte cap
        // rather than Media3's default (~144 MB for video + audio). Low-RAM sticks get the smallest.
        private const val LOW_RAM_TRAILER_BUFFER_MB = 48
        private const val TRAILER_BUFFER_MB = 100

        internal const val TRAILER_BUFFER_FOR_PLAYBACK_MS = 1_500
        internal const val TRAILER_BUFFER_AFTER_REBUFFER_MS = 3_000
        internal const val TRAILER_INITIAL_BITRATE_ESTIMATE_BPS = 10_000_000L
    }

    private var _player: ExoPlayer? = null
    private val yielded = AtomicBoolean(false)
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _isTrailerPlaying = MutableStateFlow(false)
    val isTrailerPlaying: StateFlow<Boolean> = _isTrailerPlaying.asStateFlow()

    private val _soundOn = MutableStateFlow<Boolean?>(null)

    /**
     * Sound for trailers, as the sound key last set it this session: null until it is pressed, and
     * then every trailer follows it over the caller's own mute setting (#747).
     */
    val soundOn: StateFlow<Boolean?> = _soundOn.asStateFlow()

    /**
     * Flips the sound of the trailer on screen. Once the key has set it, it flips what was set, so
     * two quick presses cancel out even before the player has applied the first; [currentlyMuted]
     * only decides the first press.
     */
    fun toggleSound(currentlyMuted: Boolean) {
        _soundOn.update { stored -> stored?.not() ?: currentlyMuted }
    }

    /** Whether the playing trailer is silent now, for [toggleSound]. */
    fun isPlayingMuted(): Boolean = _player?.volume?.let { it == 0f } ?: true

    @Volatile
    private var cachedPlayerSettings: PlayerSettings? = null

    @Volatile
    private var cachedAllow4k: Boolean = TrailerVideoPolicy.default4kTrailers(context)

    // Height cap currently applied to the player's track selection; reset when the player is rebuilt.
    private var appliedMaxHeight: Int? = null

    // Kept current so a player rebuilt after [yield] picks up buffer changes made since launch.
    init {
        // Once the UI is hidden no trailer is visible: free the player, its codecs and buffers.
        // [acquire] builds a fresh one when a trailer is wanted again.
        com.fetch.tv.core.memory.MemoryTrim.register { stage ->
            // RUNNING_CRITICAL arrives while the UI is visible; a trailer may be on screen.
            if (stage == com.fetch.tv.core.memory.MemoryTrim.Stage.RUNNING_CRITICAL) return@register
            Log.d(TAG, "Releasing trailer player for memory trim ($stage)")
            yield()
        }
        settingsScope.launch {
            runSuspendCatching {
                trailerSettingsDataStore.settings.collect { cachedAllow4k = it.allow4k }
            }
        }
        settingsScope.launch {
            runSuspendCatching {
                playerSettingsDataStore.playerSettings.collect { cachedPlayerSettings = it }
            }
        }
    }

    /**
     * Returns the shared trailer ExoPlayer, creating it lazily if needed.
     */
    fun acquire(): ExoPlayer {
        if (yielded.get()) {
            // Reclaim was not called yet but someone wants the player — rebuild.
            reclaim()
        }
        val player = _player ?: createPlayer().also {
            _player = it
            appliedMaxHeight = null
        }
        applyVideoSizeCap(player)
        return player
    }

    // Caps HLS variants; adaptive YouTube streams are already capped by the extractor.
    private fun applyVideoSizeCap(player: ExoPlayer) {
        val maxHeight = TrailerVideoPolicy.maxTrailerVideoHeight(cachedAllow4k)
        if (appliedMaxHeight == maxHeight) return
        val maxWidth = if (maxHeight == Int.MAX_VALUE) Int.MAX_VALUE else maxHeight * 16 / 9
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setMaxVideoSize(maxWidth, maxHeight)
            .build()
        appliedMaxHeight = maxHeight
    }

    /**
     * Stops playback and clears media but keeps the instance alive for reuse.
     * Call this when the trailer is no longer visible (poster lost focus, screen change).
     */
    fun stop() {
        _player?.let { player ->
            runCatching {
                player.playWhenReady = false
                player.stop()
                player.clearMediaItems()
            }
        }
        currentOwner = null
        _isTrailerPlaying.value = false
    }

    /**
     * Stops [player] only if it is still the pool's live instance and [owner] holds it (or no one
     * does). A caller holding an instance released by [yield] must not stop the fresh one another
     * caller has since acquired, and a composable that isn't playing must not stop a trailer
     * another one started on the shared player (#744).
     */
    fun stop(player: ExoPlayer, owner: Any) {
        if (player !== _player) return
        if (isOwnedByOther(player, owner)) return
        stop()
    }

    // Which caller's trailer the shared player holds. Set and read on Main; cleared by [yield]
    // too, which a memory trim may call from elsewhere.
    @Volatile
    private var currentOwner: Any? = null

    /**
     * Marks [owner] as the caller whose trailer [player] now plays. Several TrailerPlayers can be
     * composed at once (the detail backdrop and the trailers-row overlay) and all hold this one
     * player; only the owner may pause, stop or reconfigure it.
     */
    fun claim(player: ExoPlayer, owner: Any) {
        if (player === _player) currentOwner = owner
    }

    /** Whether [player] is the live instance and currently plays a trailer for someone else. */
    fun isOwnedByOther(player: ExoPlayer, owner: Any): Boolean {
        val holder = currentOwner
        return player === _player && holder != null && holder !== owner
    }

    /**
     * Whether [player] is still the pool's live instance, not one [yield] (a memory trim or the
     * full-screen player) has released. A released ExoPlayer prepares without an error and shows
     * nothing, so a caller re-acquires instead of reusing it.
     */
    fun isLive(player: ExoPlayer): Boolean = !yielded.get() && player === _player

    /**
     * Releases codec resources so the detail-screen player can claim hardware decoders.
     * The ExoPlayer instance is released here; [reclaim] will create a fresh one.
     */
    fun yield() {
        if (yielded.compareAndSet(false, true)) {
            Log.d(TAG, "Yielding trailer player for detail playback")
            _isTrailerPlaying.value = false
            _player?.let { player ->
                runCatching { player.stop() }
                runCatching { player.clearMediaItems() }
                runCatching { player.release() }
            }
            _player = null
            currentOwner = null
        }
    }

    /**
     * Re-creates the player after a [yield]. Safe to call multiple times.
     */
    fun reclaim() {
        if (yielded.compareAndSet(true, false)) {
            Log.d(TAG, "Reclaiming trailer player")
            // Player will be lazily created on next acquire()
        }
    }

    private fun createPlayer(): ExoPlayer {
        val targetBufferMb = trailerTargetBufferMb(cachedPlayerSettings)
        Log.d(
            TAG,
            "Creating shared trailer ExoPlayer instance with targetBufferMb = $targetBufferMb"
        )
        val loadControlBuilder = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 120_000,
                // A trailer starts on about a second and a half of video, not five: on a slow
                // link five seconds of a high rung was a long black wait (#747).
                /* bufferForPlaybackMs = */ TRAILER_BUFFER_FOR_PLAYBACK_MS,
                /* bufferForPlaybackAfterRebufferMs = */ TRAILER_BUFFER_AFTER_REBUFFER_MS
            )
            .setTargetBufferBytes(targetBufferMb * 1024 * 1024)
            // The byte cap must hold even before minBufferMs is reached, or a high-bitrate
            // trailer keeps allocating until the process is killed for low memory.
            .setPrioritizeTimeOverSizeThresholds(false)
        val loadControl = loadControlBuilder.build()
        // Adaptive from the first segment: forcing the highest rung stalled HLS trailers on slow
        // links instead of starting on a lower one and stepping up (#747).
        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSize(Integer.MAX_VALUE, Integer.MAX_VALUE)
            )
        }
        return ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(
                DefaultBandwidthMeter.Builder(context)
                    // High enough for a 1080p first rung on a typical link, low enough that a
                    // slow one isn't handed a 4K rung it can't fetch in time.
                    .setInitialBitrateEstimate(TRAILER_INITIAL_BITRATE_ESTIMATE_BPS)
                    .build()
            )
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _isTrailerPlaying.value = isPlaying
                    }
                })
            }
    }

    /** Trailer cap for this device tier, lowered further when the user set a smaller Target Buffer Size. */
    private fun trailerTargetBufferMb(settings: PlayerSettings?): Int {
        val tierCapMb = if (MemoryBudget.isLowRamTier) LOW_RAM_TRAILER_BUFFER_MB else TRAILER_BUFFER_MB
        val userTargetMb = settings
            ?.takeIf { it.bufferEngineEnabled && !it.bufferBudgetManaged }
            ?.let { MemoryBudget.effectiveBufferMb(it.bufferSettings.targetBufferSizeMb) }
            ?: return tierCapMb
        return userTargetMb.coerceAtMost(tierCapMb)
    }
}
