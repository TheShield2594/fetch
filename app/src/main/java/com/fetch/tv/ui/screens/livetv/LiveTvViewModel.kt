package com.fetch.tv.ui.screens.livetv

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerLiveSchedule
import com.fetch.tv.data.mediaserver.serverFailure
import com.fetch.tv.domain.livetv.LiveGuideWindow
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvChannels
import com.fetch.tv.core.livetv.LiveTvProgram
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.livetv.LiveTvRecording
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import com.fetch.tv.core.livetv.LiveTvSource
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.core.util.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Recording the programme whose details are open (#1690). [schedule] is null until the server has
 * answered, and stays so when it can't record; [error] says why the last press did nothing.
 */
data class LiveTvRecordState(
    val channel: LiveTvChannel,
    val program: LiveTvProgram,
    val schedule: ServerLiveSchedule? = null,
    val busy: Boolean = true,
    @StringRes val error: Int? = null
)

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
    /** The Recordings chip is picked, so they show in place of a source's guide (#1690). */
    val showRecordings: Boolean = false,
    /** What the server will record of the programme whose details are open (#1690). */
    val record: LiveTvRecordState? = null,
    /** Why the channels couldn't be loaded, in plain words (#1692). */
    val error: LiveTvError? = null,
    /** The source has a guide, but its programmes couldn't be loaded for this window (#748). */
    val guideFailed: Boolean = false,
    /** The guide's left edge: the current half hour, or later once moved ahead (#684). */
    val windowStartMs: Long = LiveTvGuideWindow.startFor(System.currentTimeMillis()),
    /** The selected addon catalog's genre options, as filters (#751). */
    val genres: List<String> = emptyList(),
    /** The catalog can't list without a genre, so there's no "All". */
    val genreRequired: Boolean = false,
    /** The genre filter picked; null is All. */
    val selectedGenre: String? = null,
    /** The picked genre came back empty, so the guide shows every channel instead (#751). */
    val genreWidened: Boolean = false,
    /** This profile's favourite channels, by [LiveTvChannel.key]. */
    val favourites: Set<String> = emptySet(),
    val favouritesOnly: Boolean = false,
    /** Keys of the programmes with a reminder set (#1680), by [LiveTvReminder.keyOf]. */
    val reminders: Set<String> = emptySet(),
    /** What the guide is searched for (#1689): channel names and programme titles; blank shows all. */
    val query: String = ""
) {
    val selectedSource: LiveTvSource? get() = sources.firstOrNull { it.key == selectedKey }

    /** The channels on screen: all of them, or those the Favourites filter and the search leave. */
    val shownChannels: List<LiveTvChannel> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val picked = if (favouritesOnly) channels.filter { it.key in favourites } else channels
        LiveTvGuideSearch.channels(picked, programs, query, LiveTvGuideWindow.startFor(System.currentTimeMillis()))
    }
}

/**
 * The guide's time window ([LiveGuideWindow], as on the Apple TV): three hours wide, starting on a half hour. It starts at the current
 * half hour and moves by half hours (#684), never back before now and never past about a day
 * ahead.
 */
object LiveTvGuideWindow {
    const val SLOT_MS = LiveGuideWindow.SLOT_MS
    const val WIDTH_MS = LiveGuideWindow.WIDTH_MS
    /** How far ahead the window's right edge may go. */
    const val MAX_AHEAD_MS = LiveGuideWindow.MAX_AHEAD_MS

    fun startFor(nowMs: Long): Long = LiveGuideWindow.startFor(nowMs)

    /** The latest the window may start at: its end a day after the current half hour. */
    fun latestStart(nowMs: Long): Long = LiveGuideWindow.latestStart(nowMs)

    /** [windowStartMs] kept between now's half hour and [latestStart]. */
    fun clamp(windowStartMs: Long, nowMs: Long): Long = LiveGuideWindow.clamp(windowStartMs, nowMs)

    /** The window moved by [slots] half hours, clamped; the same start when it can't move that way. */
    fun shift(windowStartMs: Long, slots: Int, nowMs: Long): Long = LiveGuideWindow.shift(windowStartMs, slots, nowMs)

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

    /** Rewind and Fast-forward, and the guide's arrows, move it by its own width (#1689). */
    const val PAGE_SLOTS = (WIDTH_MS / SLOT_MS).toInt()

    /** The window moved a page back or on; null when it is already at that end. */
    fun page(back: Boolean, windowStartMs: Long, nowMs: Long): Long? =
        shift(windowStartMs, if (back) -PAGE_SLOTS else PAGE_SLOTS, nowMs).takeIf { it != windowStartMs }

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

/**
 * Search in the guide (#1689): a channel is found by its name or number, or by a programme that
 * hasn't ended. Every word has to be there, in any order and either case.
 */
object LiveTvGuideSearch {
    private fun words(query: String): List<String> = query.trim().split(WHITESPACE).filter { it.isNotEmpty() }

    private fun String.hasAll(words: List<String>): Boolean = words.all { contains(it, ignoreCase = true) }

    private fun nameMatches(channel: LiveTvChannel, words: List<String>): Boolean =
        channel.name.hasAll(words) || (words.size == 1 && channel.number == words.single())

    fun channels(
        channels: List<LiveTvChannel>,
        programs: Map<String, List<LiveTvProgram>>,
        query: String,
        fromMs: Long
    ): List<LiveTvChannel> {
        val words = words(query).ifEmpty { return channels }
        return channels.filter { channel ->
            nameMatches(channel, words) || programs[channel.key].orEmpty().any { it.endMs > fromMs && it.title.hasAll(words) }
        }
    }

    /**
     * Where the window goes to show what [query] found: null to stay, when a channel's name or
     * a programme in the window matches; otherwise the half hour the earliest later match starts in.
     */
    fun windowFor(
        channels: List<LiveTvChannel>,
        programs: Map<String, List<LiveTvProgram>>,
        query: String,
        windowStartMs: Long,
        nowMs: Long
    ): Long? {
        val words = words(query).ifEmpty { return null }
        if (channels.any { nameMatches(it, words) }) return null
        val found = channels.flatMap { channel ->
            programs[channel.key].orEmpty().filter { it.endMs > nowMs && it.title.hasAll(words) }
        }
        if (found.any { it.endMs > windowStartMs && it.startMs < windowStartMs + LiveTvGuideWindow.WIDTH_MS }) return null
        val first = found.minByOrNull { it.startMs } ?: return null
        return LiveTvGuideWindow.clamp(LiveTvGuideWindow.startFor(first.startMs), nowMs)
    }

    private val WHITESPACE = Regex("\\s+")
}

@HiltViewModel
class LiveTvViewModel @Inject constructor(
    private val repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore
) : ViewModel() {
    private val _state = MutableStateFlow(LiveTvUiState())
    val state: StateFlow<LiveTvUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null

    /** Channel and window pairs already asked for (see [LiveTvGuideWindow.requestKey]). */
    private val requested = mutableSetOf<String>()
    /** Keys of the channel rows on screen; null until the guide has laid them out. */
    private var visibleKeys: Set<String>? = null
    /** The half hour "now" was in when the guide last caught up with the clock. */
    private var nowSlotMs: Long = LiveTvGuideWindow.startFor(System.currentTimeMillis())

    init {
        viewModelScope.launch {
            settings.favourites.collect { favourites -> _state.update { it.copy(favourites = favourites) } }
        }
        viewModelScope.launch {
            settings.reminders.collect { reminders -> _state.update { it.copy(reminders = reminders.mapTo(HashSet()) { r -> r.key }) } }
        }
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
                    val selected = _state.value.selectedKey
                    val remembered = rememberedSource(sources)
                    if (selected == null) (remembered ?: sources.firstOrNull()?.key)?.let(::select)
                    // The server last watched was only now found: go to it, unless the guide is in use.
                    else if (remembered != null && remembered != selected && !_state.value.isInUse()) select(remembered)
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
            val selected = keep ?: rememberedSource(sources) ?: sources.firstOrNull()?.key
            if (selected != null) select(selected)
            loadRecordings()
        }
    }

    private var sourcePicked = false

    /** The source last picked on this TV (#1691), while it is among [sources] and none was picked since. */
    private suspend fun rememberedSource(sources: List<LiveTvSource>): String? {
        if (sourcePicked) return null
        val key = runSuspendCatching { settings.lastSource() }.getOrNull() ?: return null
        return key.takeIf { sources.any { source -> source.key == it } }
    }

    private fun LiveTvUiState.isInUse(): Boolean =
        sourcePicked || showRecordings || query.isNotEmpty() || favouritesOnly || windowStartMs > nowSlotMs

    /** The viewer picks a source: the guide opens on it next time too. */
    fun pickSource(sourceKey: String) {
        sourcePicked = true
        viewModelScope.launch { runSuspendCatching { settings.setLastSource(sourceKey) } }
        // Back from the recordings to the guide as it was left.
        val returning = _state.value.showRecordings && _state.value.selectedKey == sourceKey
        _state.update { it.copy(showRecordings = false) }
        if (!returning) select(sourceKey)
    }

    /** Shows the servers' recordings, asked for again as one may have finished since (#1690). */
    fun showRecordings() {
        _state.update { it.copy(showRecordings = true) }
        loadRecordings()
    }

    private var recordJob: Job? = null

    /** A programme's details opened: asks its server what is set to record. */
    fun onProgramOpened(channel: LiveTvChannel, program: LiveTvProgram) {
        recordJob?.cancel()
        if (program.recordId == null) {
            _state.update { it.copy(record = null) }
            return
        }
        _state.update { it.copy(record = LiveTvRecordState(channel, program)) }
        recordJob = viewModelScope.launch {
            val schedule = runSuspendCatching { repository.schedule(channel, program) }.getOrNull()
            _state.update { it.copy(record = it.record?.copy(schedule = schedule, busy = false)) }
        }
    }

    /** Records the open programme, or its [series], or takes that back when it is set. */
    fun toggleRecording(series: Boolean) {
        val record = _state.value.record ?: return
        val schedule = record.schedule ?: return
        if (record.busy) return
        _state.update { it.copy(record = record.copy(busy = true, error = null)) }
        // Runs to its end even if the details are closed: the server may already have it.
        viewModelScope.launch {
            val failure = runSuspendCatching { repository.toggleRecording(record.channel, record.program, schedule, series) }
                .exceptionOrNull()
            // Read back rather than assumed: a series rule sets this airing too.
            val now = runSuspendCatching { repository.schedule(record.channel, record.program) }.getOrNull() ?: schedule
            _state.update { state ->
                val open = state.record?.takeIf { it.program == record.program && it.channel.key == record.channel.key }
                    ?: return@update state
                state.copy(
                    record = open.copy(
                        schedule = now,
                        busy = false,
                        error = when {
                            failure == null -> null
                            failure.serverFailure() == ServerFailure.FORBIDDEN -> R.string.live_tv_record_forbidden
                            else -> R.string.live_tv_record_failed
                        }
                    )
                )
            }
        }
    }

    /**
     * The channel to play as Live TV opens (#1695): the last one, when the profile starts on it and
     * its source is still there. The player then lists the channels around it itself.
     */
    suspend fun channelToStartOn(): LiveTvChannel? = runSuspendCatching {
        if (!settings.startOnLastChannel.first()) return@runSuspendCatching null
        val last = settings.lastChannel.first() ?: return@runSuspendCatching null
        repository.source(last.sourceKey) ?: return@runSuspendCatching null
        LiveTvChannels.markLive(last.videoId)
        LiveTvZapSession.start(listOf(last), last, emptyMap())
        last
    }.getOrNull()

    fun select(sourceKey: String) {
        val source = _state.value.sources.firstOrNull { it.key == sourceKey } ?: return
        val addon = source as? LiveTvSource.AddonCatalog
        val genres = addon?.genreOptions.orEmpty()
        val required = addon?.genreRequired == true && genres.isNotEmpty()
        load(source, genres = genres, genreRequired = required, genre = null, restoreGenre = genres.isNotEmpty())
    }

    /** Filters the selected catalog by [genre] (null is All), and remembers it for this profile (#751). */
    fun selectGenre(genre: String?) {
        val state = _state.value
        val source = state.selectedSource ?: return
        if (genre == null && state.genreRequired) return
        viewModelScope.launch { runSuspendCatching { settings.setGenre(source.key, genre) } }
        load(source, state.genres, state.genreRequired, genre, restoreGenre = false)
    }

    private fun load(
        source: LiveTvSource,
        genres: List<String>,
        genreRequired: Boolean,
        genre: String?,
        restoreGenre: Boolean
    ) {
        loadJob?.cancel()
        searchJob?.cancel()
        requested.clear()
        visibleKeys = null
        val now = System.currentTimeMillis()
        nowSlotMs = LiveTvGuideWindow.startFor(now)
        val windowStart = nowSlotMs
        _state.update {
            it.copy(
                selectedKey = source.key,
                loadingChannels = true,
                channels = emptyList(),
                programs = emptyMap(),
                error = null,
                guideFailed = false,
                windowStartMs = windowStart,
                genres = genres,
                genreRequired = genreRequired,
                selectedGenre = genre,
                genreWidened = false,
                query = ""
            )
        }
        loadJob = viewModelScope.launch {
            // The saved pick, if the catalog still offers it; a required genre starts on the first.
            val picked = if (restoreGenre) {
                runSuspendCatching { settings.genre(source.key) }.getOrNull()?.takeIf { it in genres }
            } else {
                genre
            } ?: genres.firstOrNull()?.takeIf { genreRequired }
            if (picked != genre) _state.update { it.copy(selectedGenre = picked) }
            var widened = false
            var channels = runSuspendCatching { repository.channels(source, picked) }
            // A pick that comes back empty shows every channel instead, without changing the pick.
            // A failure there is shown as one, with Retry, rather than as an empty guide.
            if (picked != null && !genreRequired && channels.getOrNull()?.isEmpty() == true) {
                val all = runSuspendCatching { repository.channels(source, null) }
                if (all.isFailure || all.getOrNull()?.isNotEmpty() == true) {
                    channels = all
                    widened = all.isSuccess
                }
            }
            channels.onFailure { error ->
                _state.update { it.copy(loadingChannels = false, error = liveTvError(error)) }
            }
            val list = channels.getOrNull() ?: return@launch
            _state.update { it.copy(loadingChannels = false, channels = list, genreWidened = widened) }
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

    /** Rewind or Fast-forward, and the arrows above the guide: a page back or on (#1689). */
    fun onGuidePage(back: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val target = LiveTvGuideWindow.page(back, _state.value.windowStartMs, nowMs) ?: return false
        return moveWindow(target)
    }

    /** Back to the half hour that is on now (#1689). */
    fun onGuideNow(nowMs: Long = System.currentTimeMillis()) {
        moveWindow(LiveTvGuideWindow.startFor(nowMs))
    }

    private fun moveWindow(target: Long): Boolean {
        val state = _state.value
        val source = state.selectedSource ?: return false
        if (state.loadingChannels || state.error != null) return false
        _state.update { it.copy(windowStartMs = target) }
        viewModelScope.launch { loadPrograms(source, _state.value.channels, target) }
        return true
    }

    /**
     * Shows only the channels [query] finds (#1689). A guide that comes whole (a server's, or an
     * addon's XMLTV file) is read for the day ahead first; one that is a request per channel is
     * searched as far as it has loaded.
     */
    fun search(query: String) {
        searchJob?.cancel()
        val wanted = query.trim()
        _state.update { it.copy(query = wanted) }
        if (wanted.isEmpty()) return
        searchJob = viewModelScope.launch {
            val source = _state.value.selectedSource ?: return@launch
            loadJob?.join()
            val from = LiveTvGuideWindow.startFor(System.currentTimeMillis())
            // Best effort: what has loaded is searched either way.
            runSuspendCatching {
                if (repository.guideKind(source) != LiveTvRepository.GuideKind.WHOLE) return@runSuspendCatching
                val list = repository.programs(
                    source, _state.value.channels, from, from + LiveTvGuideWindow.MAX_AHEAD_MS, metaLookups = false
                )
                _state.update { state ->
                    if (state.selectedKey != source.key) state
                    else state.copy(programs = LiveTvGuideWindow.merge(state.programs, list))
                }
            }
            val state = _state.value
            if (state.selectedKey != source.key || state.query != wanted) return@launch
            LiveTvGuideSearch.windowFor(state.shownChannels, state.programs, wanted, state.windowStartMs, System.currentTimeMillis())
                ?.let(::moveWindow)
        }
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
            val channels = runSuspendCatching { repository.channels(source, state.selectedGenre) }.getOrNull()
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

    fun toggleFavourite(channel: LiveTvChannel) {
        val favourite = channel.key !in _state.value.favourites
        // Shown at once; the store catches up.
        _state.update { it.copy(favourites = if (favourite) it.favourites + channel.key else it.favourites - channel.key) }
        // The store flips what it holds, so quick taps each count even while a write is in flight.
        viewModelScope.launch { runSuspendCatching { settings.toggleFavourite(channel.key) } }
    }

    /** Sets a reminder for [program] on [channel], or takes it out (#1680). */
    fun toggleReminder(channel: LiveTvChannel, program: LiveTvProgram) {
        viewModelScope.launch { runSuspendCatching { settings.toggleReminder(LiveTvReminder.of(channel, program)) } }
    }

    fun setFavouritesOnly(on: Boolean) {
        _state.update { it.copy(favouritesOnly = on) }
    }

    /**
     * Marks [channel] as live for the player before it's opened, and hands the player the guide's
     * channels in order, so Channel Up and Down, a typed number and Last step through them (#751).
     */
    fun onPlay(channel: LiveTvChannel) {
        LiveTvChannels.markLive(channel.videoId)
        val state = _state.value
        val lineup = state.shownChannels.takeIf { list -> list.any { it.key == channel.key } } ?: state.channels
        lineup.forEach { LiveTvChannels.markLive(it.videoId) }
        LiveTvZapSession.start(lineup, channel, state.programs)
    }

    private fun loadRecordings() {
        viewModelScope.launch {
            val recordings = runSuspendCatching { repository.recordings() }.getOrDefault(emptyList())
            _state.update { it.copy(recordings = recordings, showRecordings = it.showRecordings && recordings.isNotEmpty()) }
        }
    }
}
