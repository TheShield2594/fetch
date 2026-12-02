package com.fetch.tv.ui.screens.livetv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannels
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvRecording
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the guide shows for the source picked at the top. */
data class LiveTvUiState(
    val sources: List<LiveTvSource> = emptyList(),
    val selectedKey: String? = null,
    val loadingSources: Boolean = true,
    val loadingChannels: Boolean = false,
    val channels: List<LiveTvChannel> = emptyList(),
    /** By [LiveTvChannel.key], sorted by start. */
    val programs: Map<String, List<LiveTvProgram>> = emptyMap(),
    val recordings: List<LiveTvRecording> = emptyList(),
    val error: String? = null,
    /** The source has a guide, but its programmes couldn't be loaded for this window (#748). */
    val guideFailed: Boolean = false,
    /** The guide's left edge: the current half hour, or later once moved ahead (#684). */
    val windowStartMs: Long = LiveTvGuideWindow.startFor(System.currentTimeMillis())
) {
    val selectedSource: LiveTvSource? get() = sources.firstOrNull { it.key == selectedKey }
}

/**
 * The guide's time window: three hours wide, starting on a half hour. It starts at the current
 * half hour and moves by half hours (#684), never back before now and never past about a day
 * ahead.
 */
object LiveTvGuideWindow {
    const val SLOT_MS = 30 * 60 * 1000L
    const val WIDTH_MS = 3 * 60 * 60 * 1000L
    /** How far ahead the window's right edge may go. */
    const val MAX_AHEAD_MS = 24 * 60 * 60 * 1000L

    fun startFor(nowMs: Long): Long = nowMs - (nowMs % SLOT_MS)

    /** The latest the window may start at: its end a day after the current half hour. */
    fun latestStart(nowMs: Long): Long = startFor(nowMs) + MAX_AHEAD_MS - WIDTH_MS

    /** [windowStartMs] kept between now's half hour and [latestStart]. */
    fun clamp(windowStartMs: Long, nowMs: Long): Long =
        windowStartMs.coerceIn(startFor(nowMs), latestStart(nowMs))

    /** The window moved by [slots] half hours, clamped; the same start when it can't move that way. */
    fun shift(windowStartMs: Long, slots: Int, nowMs: Long): Long =
        clamp(startFor(windowStartMs) + slots * SLOT_MS, nowMs)

    /**
     * Where a press of Left or Right on a guide block moves the window: Left on a row's first
     * block goes back a half hour, Right on its last goes on one. Null when the press should move
     * focus instead: any other block, or the window already at that end.
     */
    fun edgeShift(left: Boolean, firstBlock: Boolean, lastBlock: Boolean, windowStartMs: Long, nowMs: Long): Long? {
        if (left && !firstBlock) return null
        if (!left && !lastBlock) return null
        return shift(windowStartMs, if (left) -1 else 1, nowMs).takeIf { it != windowStartMs }
    }

    /** The programmes of a channel that overlap the window, clipped to it, in order. */
    fun visible(programs: List<LiveTvProgram>, windowStartMs: Long): List<LiveTvProgram> {
        val windowEnd = windowStartMs + WIDTH_MS
        return programs
            .filter { it.endMs > windowStartMs && it.startMs < windowEnd }
            .sortedBy { it.startMs }
    }

    /** [old] with [loaded] added: one entry per channel and start, the newer one kept, in order. */
    fun merge(old: Map<String, List<LiveTvProgram>>, loaded: List<LiveTvProgram>): Map<String, List<LiveTvProgram>> {
        if (loaded.isEmpty()) return old
        val result = old.toMutableMap()
        loaded.groupBy { it.channelKey }.forEach { (key, programs) ->
            val byStart = LinkedHashMap<Long, LiveTvProgram>()
            old[key].orEmpty().forEach { byStart[it.startMs] = it }
            programs.forEach { byStart[it.startMs] = it }
            result[key] = byStart.values.sortedBy { it.startMs }
        }
        return result
    }

    /**
     * The channels whose programmes the window still needs: for a server all of them (its guide
     * is one request), for an addon only the rows on screen ([visibleKeys], or the first screenful
     * before the list has been laid out), less those already asked for this window ([requested]).
     */
    fun channelsToLoad(
        channels: List<LiveTvChannel>,
        perRow: Boolean,
        visibleKeys: Set<String>?,
        requested: Set<String>,
        windowStartMs: Long
    ): List<LiveTvChannel> {
        val onScreen = when {
            !perRow -> channels
            visibleKeys == null -> channels.take(FIRST_SCREENFUL)
            else -> channels.filter { it.key in visibleKeys }
        }
        return onScreen.filter { requestKey(windowStartMs, it.key) !in requested }
    }

    fun requestKey(windowStartMs: Long, channelKey: String): String = "$windowStartMs|$channelKey"

    /** Rows asked for before the guide knows which are on screen; a TV shows about this many. */
    const val FIRST_SCREENFUL = 10
}

@HiltViewModel
class LiveTvViewModel @Inject constructor(
    private val repository: LiveTvRepository
) : ViewModel() {
    private val _state = MutableStateFlow(LiveTvUiState())
    val state: StateFlow<LiveTvUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    /** Channel and window pairs already asked for (see [LiveTvGuideWindow.requestKey]). */
    private val requested = mutableSetOf<String>()
    /** Keys of the channel rows on screen; null until the guide has laid them out. */
    private var visibleKeys: Set<String>? = null
    /** The half hour "now" was in when the guide last caught up with the clock. */
    private var nowSlotMs: Long = LiveTvGuideWindow.startFor(System.currentTimeMillis())

    init {
        repository.probeServers()
        refreshSources()
        // A server found to have channels after the screen opened is added once the probe ends.
        viewModelScope.launch {
            repository.serverSources.collect { servers ->
                if (servers.isEmpty()) return@collect
                val known = _state.value.sources.filterIsInstance<LiveTvSource.MediaServer>().map { it.connectionId }.toSet()
                if (!known.containsAll(servers)) {
                    val sources = runSuspendCatching { repository.sources() }.getOrDefault(emptyList())
                    _state.update { it.copy(sources = sources) }
                    if (_state.value.selectedKey == null) sources.firstOrNull()?.let { select(it.key) }
                    loadRecordings()
                }
            }
        }
    }

    fun refreshSources() {
        viewModelScope.launch {
            val sources = runSuspendCatching { repository.sources() }.getOrDefault(emptyList())
            val keep = _state.value.selectedKey?.takeIf { key -> sources.any { it.key == key } }
            _state.update { it.copy(sources = sources, loadingSources = false) }
            val selected = keep ?: sources.firstOrNull()?.key
            if (selected != null) select(selected)
            loadRecordings()
        }
    }

    fun select(sourceKey: String) {
        val source = _state.value.sources.firstOrNull { it.key == sourceKey } ?: return
        loadJob?.cancel()
        requested.clear()
        visibleKeys = null
        val now = System.currentTimeMillis()
        nowSlotMs = LiveTvGuideWindow.startFor(now)
        val windowStart = nowSlotMs
        _state.update {
            it.copy(
                selectedKey = sourceKey,
                loadingChannels = true,
                channels = emptyList(),
                programs = emptyMap(),
                error = null,
                guideFailed = false,
                windowStartMs = windowStart
            )
        }
        loadJob = viewModelScope.launch {
            val channels = runSuspendCatching { repository.channels(source) }
            channels.onFailure { error ->
                _state.update { it.copy(loadingChannels = false, error = error.message ?: error.javaClass.simpleName) }
            }
            val list = channels.getOrNull() ?: return@launch
            _state.update { it.copy(loadingChannels = false, channels = list) }
            loadPrograms(source, list, windowStart)
        }
    }

    /**
     * Moves the guide on once the half hour "now" is in has passed (#748): a window that started
     * before it catches up, and a server's channels (their now-playing line) and programmes are
     * loaded again in place, without a spinner. A window moved ahead (#684) stays where it is.
     * The screen calls this on resume and while it is showing.
     */
    fun refreshGuideIfStale(nowMs: Long = System.currentTimeMillis()) {
        val slot = LiveTvGuideWindow.startFor(nowMs)
        if (slot == nowSlotMs) return
        reloadGuide(LiveTvGuideWindow.clamp(_state.value.windowStartMs, nowMs), slot)
    }

    /** Asks for the guide again after it failed to load (#748). */
    fun retryGuide() {
        val now = System.currentTimeMillis()
        reloadGuide(LiveTvGuideWindow.clamp(_state.value.windowStartMs, now), LiveTvGuideWindow.startFor(now))
    }

    /**
     * Left on a row's first block or Right on its last (#684): moves the window a half hour and
     * loads the programmes it brings in. False when the window is already at that end, so the
     * key press moves focus as usual.
     */
    fun onGuideEdge(left: Boolean, firstBlock: Boolean, lastBlock: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val state = _state.value
        val source = state.selectedSource ?: return false
        if (state.loadingChannels || state.error != null) return false
        val target = LiveTvGuideWindow.edgeShift(left, firstBlock, lastBlock, state.windowStartMs, nowMs) ?: return false
        _state.update { it.copy(windowStartMs = target) }
        viewModelScope.launch { loadPrograms(source, _state.value.channels, target) }
        return true
    }

    /** The channel rows now on screen: an addon's guide is loaded for these only (#684). */
    fun onVisibleChannels(keys: Set<String>) {
        if (keys == visibleKeys) return
        visibleKeys = keys
        val state = _state.value
        val source = state.selectedSource as? LiveTvSource.AddonCatalog ?: return
        if (state.loadingChannels || state.channels.isEmpty()) return
        viewModelScope.launch { loadPrograms(source, state.channels, state.windowStartMs) }
    }

    private fun reloadGuide(windowStart: Long, nowSlot: Long) {
        val state = _state.value
        val source = state.selectedSource ?: return
        // A first load still running sets its own window; a failed one has its own Retry.
        if (loadJob?.isActive == true || state.loadingChannels || state.error != null) return
        nowSlotMs = nowSlot
        // The guide is asked for again: what's on may have changed, and a failure is retried.
        requested.clear()
        _state.update { it.copy(windowStartMs = windowStart) }
        if (source !is LiveTvSource.MediaServer) {
            loadJob = viewModelScope.launch { loadPrograms(source, state.channels, windowStart) }
            return
        }
        loadJob = viewModelScope.launch {
            val channels = runSuspendCatching { repository.channels(source) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: state.channels
            _state.update { if (it.selectedKey == source.key) it.copy(channels = channels) else it }
            loadPrograms(source, channels, windowStart)
        }
    }

    private suspend fun loadPrograms(source: LiveTvSource, channels: List<LiveTvChannel>, windowStart: Long) {
        val needed = LiveTvGuideWindow.channelsToLoad(
            channels = channels,
            perRow = source is LiveTvSource.AddonCatalog,
            visibleKeys = visibleKeys,
            requested = requested,
            windowStartMs = windowStart
        )
        if (needed.isEmpty()) return
        val keys = needed.map { LiveTvGuideWindow.requestKey(windowStart, it.key) }
        requested += keys
        val programs = runSuspendCatching {
            repository.programs(source, needed, windowStart, windowStart + LiveTvGuideWindow.WIDTH_MS)
        }
        // A failed load is asked for again next time.
        if (programs.isFailure) requested -= keys.toSet()
        _state.update { state ->
            if (state.selectedKey != source.key) return@update state
            programs.fold(
                onSuccess = { list ->
                    state.copy(
                        programs = LiveTvGuideWindow.merge(state.programs, list),
                        guideFailed = false
                    )
                },
                // What loaded before stays, clipped to the window; the guide offers Retry.
                onFailure = { state.copy(guideFailed = true) }
            )
        }
    }

    /** Marks [channel] as live for the player before it's opened. */
    fun onPlay(channel: LiveTvChannel) {
        LiveTvChannels.markLive(channel.videoId)
    }

    private fun loadRecordings() {
        viewModelScope.launch {
            val recordings = runSuspendCatching { repository.recordings() }.getOrDefault(emptyList())
            _state.update { it.copy(recordings = recordings) }
        }
    }
}
