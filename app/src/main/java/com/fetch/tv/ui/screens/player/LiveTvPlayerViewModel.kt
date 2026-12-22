package com.fetch.tv.ui.screens.player

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannels
import com.fetch.tv.core.livetv.LiveTvPlayerGuide
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.ui.screens.livetv.LiveTvRecordState
import com.fetch.tv.ui.screens.livetv.toggleAndRead
import com.fetch.tv.ui.screens.livetv.toggled
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Channels panel lists besides the lineup itself (#1695). */
@Immutable
data class LiveChannelsPanelState(
    val sourceKey: String? = null,
    /** The source's own groups (its genres), when it has any. */
    val groups: List<String> = emptyList(),
    /** The group picked in the panel; null is the lineup the player zaps through. */
    val group: String? = null,
    /** [group]'s channels; null while they load, or with no group picked. */
    val channels: List<LiveTvChannel>? = null,
    val failed: Boolean = false,
    val favouritesOnly: Boolean = false,
    /** Recording what is on the channel playing (#1695); null when its source can't record. */
    val record: LiveTvRecordState? = null
)

/** The Live TV side of the player: its lineup's guide, the last channel, and the Channels panel. */
@HiltViewModel
class LiveTvPlayerViewModel @Inject constructor(
    private val guide: LiveTvPlayerGuide,
    private val repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore
) : ViewModel() {
    private val _panel = MutableStateFlow(LiveChannelsPanelState())
    val panel: StateFlow<LiveChannelsPanelState> = _panel.asStateFlow()

    val favourites: StateFlow<Set<String>> =
        settings.favourites.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())

    private var playingJob: Job? = null
    private var groupJob: Job? = null
    private var recordJob: Job? = null
    /** A press on Record on its way to the server, which closing the panel doesn't stop. */
    private var toggleJob: Job? = null
    /** The channel the panel offers to record from, whether or not something on it can be now. */
    private var recordChannel: LiveTvChannel? = null
    internal var nowMs: () -> Long = System::currentTimeMillis

    /** [videoId] plays: its lineup is made whole, and once it has stayed on a moment it is the last channel. */
    fun onPlaying(videoId: String?) {
        playingJob?.cancel()
        if (videoId.isNullOrBlank()) return
        playingJob = viewModelScope.launch {
            launch { guide.restoreLineup(videoId) }
            // Channels passed on the way to another aren't what was being watched.
            delay(LAST_CHANNEL_AFTER_MS)
            val channel = LiveTvZapSession.lineupFor(videoId)?.current ?: return@launch
            runSuspendCatching { settings.setLastChannel(channel) }
        }
    }

    /** [channels] are on screen: their now and next are read again where they have run out. */
    fun onShown(channels: List<LiveTvChannel>) {
        // Left open past the end of what it offers to record: what is on now takes its place.
        _panel.update { state -> if (state.record?.let { !it.busy && it.program.endMs <= nowMs() } == true) state.copy(record = null) else state }
        viewModelScope.launch {
            if (channels.isNotEmpty()) guide.refresh(channels)
            // Read once the guide has answered; one that had nothing yet is asked again next time.
            val channel = recordChannel ?: return@launch
            if (_panel.value.record == null && recordJob?.isActive != true) readRecord(channel)
        }
    }

    /** The panel opens on [channel]'s source, on the lineup the player zaps through. */
    fun onPanelOpened(channel: LiveTvChannel) {
        groupJob?.cancel()
        _panel.update { LiveChannelsPanelState(sourceKey = channel.sourceKey) }
        viewModelScope.launch {
            val source = runSuspendCatching { repository.source(channel.sourceKey) }.getOrNull()
            val groups = (source as? LiveTvSource.AddonCatalog)?.genreOptions.orEmpty()
            _panel.update { if (it.sourceKey == channel.sourceKey) it.copy(groups = groups) else it }
        }
        recordChannel = channel
        readRecord(channel)
    }

    private fun readRecord(channel: LiveTvChannel) {
        recordJob?.cancel()
        recordJob = viewModelScope.launch {
            // A press still on its way comes first: what is read before it lands is out of date.
            toggleJob?.join()
            loadRecord(channel)
        }
    }

    /** Asks [channel]'s server what it will record of the programme on now. */
    private suspend fun loadRecord(channel: LiveTvChannel) {
        guide.refresh(listOf(channel))
        val lineup = LiveTvZapSession.lineup.value ?: return
        val program = lineup.nowAndNext(channel, nowMs()).first?.takeIf { it.recordId != null } ?: return
        val schedule = runSuspendCatching { repository.schedule(channel, program) }.getOrNull() ?: return
        _panel.update { it.copy(record = LiveTvRecordState(channel, program, schedule, busy = false)) }
    }

    /** Records what is on now, or takes that back when it is set. */
    fun toggleRecording() {
        val record = _panel.value.record?.takeIf { !it.busy } ?: return
        val schedule = record.schedule ?: return
        _panel.update { it.copy(record = record.copy(busy = true, error = null)) }
        // Runs to its end even if the panel is closed: the server may already have it.
        toggleJob = viewModelScope.launch {
            val result = repository.toggleAndRead(record, schedule, series = false)
            _panel.update { state ->
                val shown = state.record?.takeIf { it.program == record.program && it.channel.key == record.channel.key }
                if (shown == null) state else state.copy(record = shown.toggled(result))
            }
        }
    }

    fun setFavouritesOnly(on: Boolean) = _panel.update { it.copy(favouritesOnly = on) }

    /** Lists [group] of the source in the panel; null goes back to the lineup. */
    fun selectGroup(group: String?) {
        groupJob?.cancel()
        val sourceKey = _panel.value.sourceKey ?: return
        _panel.update { it.copy(group = group, channels = null, failed = false) }
        if (group == null) return
        groupJob = viewModelScope.launch {
            val channels = runSuspendCatching {
                repository.source(sourceKey)?.let { repository.channels(it, group) }
            }.getOrNull()
            _panel.update { state ->
                if (state.group != group) state else state.copy(channels = channels.orEmpty(), failed = channels == null)
            }
        }
    }

    fun toggleFavourite(channel: LiveTvChannel) {
        viewModelScope.launch { runSuspendCatching { settings.toggleFavourite(channel.key) } }
    }

    /**
     * [channel] is about to be tuned from the panel. One from a group makes that group the lineup,
     * so Channel Up and Down go on through it, as they would after tuning from the guide.
     */
    fun onTuneFromPanel(channel: LiveTvChannel) {
        val group = _panel.value.channels?.takeIf { list -> list.any { it.key == channel.key } } ?: return
        group.forEach { LiveTvChannels.markLive(it.videoId) }
        LiveTvZapSession.start(group, channel, LiveTvZapSession.lineup.value?.programs.orEmpty())
    }

    private companion object {
        const val LAST_CHANNEL_AFTER_MS = 3_000L
    }
}
