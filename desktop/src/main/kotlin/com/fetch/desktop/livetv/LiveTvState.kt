package com.fetch.desktop.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.data.JsonFile
import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.core.livetv.LiveTvLineup
import com.fetch.tv.core.livetv.LiveTvReminder
import com.fetch.tv.core.livetv.SportsLeague
import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveGuideWindow
import com.fetch.tv.domain.livetv.LiveProgramme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Live TV page lists: a source's channels, only the favourites, or recordings. */
enum class LiveView { CHANNELS, FAVOURITES, RECORDINGS }

/** Home's Live now row: the games on, those coming up, and the leagues to narrow it to. */
data class LiveNowGames(
    val onNow: List<LiveSportsProgram> = emptyList(),
    val upcoming: List<LiveSportsProgram> = emptyList(),
    /** Empty unless there are two or more. */
    val leagues: List<SportsLeague> = emptyList(),
    val league: SportsLeague? = null
) {
    companion object {
        /** The row's games from [candidates] at [nowMs], by the Android TV's rules. */
        fun pick(candidates: List<LiveSports.Candidate>, nowMs: Long, prefs: LiveTvPrefs): LiveNowGames {
            val favourites = prefs.favourites.orEmpty()
            val teams = prefs.favouriteTeams
            val onNow = LiveSports.onNow(candidates, nowMs, favourites, max = Int.MAX_VALUE, teams = teams)
            val upcoming = LiveSports.upcoming(candidates, nowMs, nowMs + LiveTvRepository.UPCOMING_MS, favourites, teams, max = Int.MAX_VALUE)
            val leagues = LiveSports.leaguesIn(onNow + upcoming).takeIf { it.size > 1 }.orEmpty()
            val league = prefs.sportsLeague?.takeIf { it in leagues }
            fun List<LiveSportsProgram>.shown() = (if (league == null) this else filter { it.league == league }).take(LiveSports.MAX_ITEMS)
            return LiveNowGames(onNow.shown(), upcoming.shown(), leagues, league)
        }
    }
}

/**
 * The Live TV page, Home's Live now row, programme reminders and the one-time offer, for the
 * open profile. Nothing here shows for a profile with limits: channels carry no ratings to check.
 */
class LiveTvState(
    private val scope: CoroutineScope,
    val repository: LiveTvRepository,
    private val deviceFile: JsonFile<LiveTvDevice>,
    private val prefs: () -> LiveTvPrefs,
    private val editPrefs: ((LiveTvPrefs) -> LiveTvPrefs) -> Unit,
    /** The profile may have Live TV: not a kids profile nor one with limits. */
    private val allowed: () -> Boolean,
    private val write: (() -> Unit) -> Unit = { it() },
    private val now: () -> Long = System::currentTimeMillis
) {
    var device: LiveTvDevice by mutableStateOf(deviceFile.load())
        private set

    private fun editDevice(edit: (LiveTvDevice) -> LiveTvDevice) {
        val edited = edit(device)
        if (edited == device) return
        device = edited
        write { runCatching { deviceFile.save(edited) } }
    }

    // --- Sources ---

    var sources by mutableStateOf<List<LiveSource>>(emptyList())
        private set
    private var sourcesJob: Job? = null

    /** The sidebar entry: turned on, allowed, and with something to show. */
    val shown: Boolean get() = prefs().isEnabled && allowed() && sources.isNotEmpty()

    /** Whether the profile has a live source, whatever the setting. */
    val available: Boolean get() = allowed() && sources.isNotEmpty()

    /** Reads the sources again: at start, and when the addons or the media servers change. */
    fun refreshSources() {
        if (!allowed()) {
            sources = emptyList()
            return
        }
        sources = repository.sources()
        sourcesJob?.cancel()
        sourcesJob = scope.launch {
            repository.probeServers()
            sources = repository.sources()
        }
    }

    // --- The guide ---

    var view by mutableStateOf(LiveView.CHANNELS)
        private set
    var source: LiveSource? by mutableStateOf(null)
        private set
    var genre: String? by mutableStateOf(null)
        private set
    val channels = mutableStateListOf<LiveChannel>()
    var loading by mutableStateOf(false)
        private set
    var error: String? by mutableStateOf(null)
        private set
    /** The genre picked had no channels, so every one is listed. */
    var genreWidened by mutableStateOf(false)
        private set
    /** Programmes by channel key; a channel not asked yet has no entry. */
    val programmes = mutableStateMapOf<String, List<LiveProgramme>>()
    var windowStart by mutableStateOf(LiveGuideWindow.startFor(now()))
        private set
    var query by mutableStateOf("")
        private set
    val recordings = mutableStateListOf<LiveRecording>()

    /** The clock the guide draws its line by, moved each minute while the page is open. */
    var clock by mutableStateOf(now())
        private set

    private var loadJob: Job? = null

    /** Channel numbers as shown, by key. */
    var numbers: Map<String, String> by mutableStateOf(emptyMap())
        private set

    /** The channels the search leaves. */
    val shownChannels: List<LiveChannel>
        get() = search(channels, programmes, numbers, query, clock)

    /** The page opened: the source last used, unless one is on screen already. */
    fun open() {
        if (source != null && sources.any { it.key == source?.key } && (channels.isNotEmpty() || loading)) return
        val first = sources.firstOrNull { it.key == device.lastSource } ?: sources.firstOrNull() ?: return
        select(first)
    }

    fun select(picked: LiveSource) {
        source = picked
        genre = device.genres[picked.key]?.takeIf { it in picked.genres } ?: picked.genres.firstOrNull().takeIf { picked.genreRequired }
        editDevice { it.copy(lastSource = picked.key) }
        if (view == LiveView.RECORDINGS) view = LiveView.CHANNELS
        reload()
    }

    fun pickGenre(picked: String?) {
        val current = source ?: return
        genre = picked
        editDevice { it.copy(genres = if (picked == null) it.genres - current.key else it.genres + (current.key to picked)) }
        reload()
    }

    fun show(picked: LiveView) {
        if (view == picked) return
        view = picked
        reload()
    }

    fun reload() {
        val from = source ?: return
        val picked = genre
        val shownView = view
        loadJob?.cancel()
        loadJob = scope.launch {
            loading = true
            error = null
            genreWidened = false
            channels.clear()
            try {
                when (shownView) {
                    LiveView.RECORDINGS -> {
                        val found = repository.recordings()
                        recordings.clear()
                        recordings.addAll(found)
                    }
                    LiveView.FAVOURITES -> list(repository.favourites(from, prefs().favourites.orEmpty(), device.favouriteGenres))
                    LiveView.CHANNELS -> {
                        val listed = repository.channels(from, picked)
                        genreWidened = listed.genreWidened
                        list(listed.channels)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong with this source."
            } finally {
                // A newer load has its own flag to clear.
                if (loadJob === coroutineContext[Job]) loading = false
            }
        }
    }

    private suspend fun list(found: List<LiveChannel>) {
        numbers = numbersOf(found)
        channels.addAll(found)
        // A channel opened before its list was read (the last one watched) gets it to step through.
        lineup?.takeIf { it.channels.size == 1 && found.any { c -> c.key == it.currentKey } }?.let { lineup = it.copy(channels = found) }
        repository.preload(found)
    }

    /** Reads what's on [channel], for a row on screen; kept half an hour by the repository. */
    suspend fun loadProgrammes(channel: LiveChannel) {
        programmes[channel.key] = repository.programmes(channel)
    }

    private var searchJob: Job? = null

    /**
     * Shows only the channels [text] finds. A guide that comes whole (a server's, or an XMLTV
     * file) is read for every channel first; one that is a request per channel is searched as far
     * as it has loaded.
     */
    fun setSearch(text: String) {
        query = text
        searchJob?.cancel()
        val from = source ?: return
        if (text.isBlank() || !repository.hasWholeGuide(from)) return
        searchJob = scope.launch {
            delay(300)
            channels.toList().filter { it.key !in programmes }.forEach { loadProgrammes(it) }
        }
    }

    /** Moves the guide by [slots] half hours; null goes back to now. */
    fun moveWindow(slots: Int?) {
        clock = now()
        windowStart = if (slots == null) LiveGuideWindow.startFor(clock) else LiveGuideWindow.shift(windowStart, slots, clock)
    }

    /** Each minute while the page is open: the line moves, and a window left behind follows it. */
    fun tick() {
        clock = now()
        windowStart = LiveGuideWindow.clamp(windowStart, clock)
    }

    fun isFavourite(channel: LiveChannel): Boolean = channel.key in prefs().favourites.orEmpty()

    fun toggleFavourite(channel: LiveChannel) {
        val adding = !isFavourite(channel)
        editPrefs { it.withFavouriteToggled(channel.key) }
        val listedUnder = genre?.takeIf { view == LiveView.CHANNELS && !genreWidened && channel.sourceKey == source?.key }
        editDevice {
            it.copy(favouriteGenres = if (adding && listedUnder != null) it.favouriteGenres + (channel.key to listedUnder) else it.favouriteGenres - channel.key)
        }
        if (!adding && view == LiveView.FAVOURITES) channels.removeAll { it.key == channel.key }
    }

    /** The XMLTV guide address of a live addon changed: its guide is read again. */
    fun setGuide(addonBaseUrl: String, url: String) {
        editPrefs { it.withGuide(addonBaseUrl, url) }
        guideChanged()
    }

    fun guideChanged() {
        scope.launch {
            repository.forgetGuides()
            programmes.clear()
            liveNowAt = 0
            if (source != null) reload()
        }
    }

    // --- What plays ---

    /** The channels the player steps through, and the one playing; null when no channel plays. */
    var lineup: LiveTvLineup? by mutableStateOf(null)
        private set

    fun tuned(channel: LiveChannel, among: List<LiveChannel>?) {
        val current = lineup
        lineup = when {
            among != null && among.any { it.key == channel.key } ->
                LiveTvLineup(among, channel.key, previousKey = current?.currentKey?.takeIf { it != channel.key } ?: current?.previousKey)
            current != null && current.channels.any { it.key == channel.key } -> current.tunedTo(channel)
            else -> LiveTvLineup(listOf(channel), channel.key)
        }
        if (channel.sourceKey.isNotEmpty()) {
            // Kept as a reminder is: all it takes to tune to the channel without the guide.
            editDevice { it.copy(lastChannel = LiveTvReminder.of(channel, LiveProgramme(channel.key, "", 0, 0))) }
        }
    }

    /** Reads now and next for [near] into the player's lineup, when they aren't known. Quiet. */
    suspend fun refreshLineup(near: List<LiveChannel>) {
        val at = now()
        val needed = near.filter { lineup?.hasNowAndNext(it, at) == false }
        val read = kotlinx.coroutines.coroutineScope { needed.map { async { repository.programmes(it) } }.awaitAll().flatten() }
        lineup = lineup?.withPrograms(read, at)
    }

    fun stopped() {
        lineup = null
    }

    // --- Home's Live now ---

    private var look: LiveTvRepository.LiveNowLook? = null
    private var liveNowAt = 0L
    var liveNow by mutableStateOf(LiveNowGames())
        private set

    /** While Home is up, each minute: ended games leave, and the guides are looked at again every few minutes. */
    suspend fun refreshLiveNow() {
        if (!shown) {
            liveNow = LiveNowGames()
            return
        }
        val at = now()
        if (look == null || at - liveNowAt !in 0 until LiveTvRepository.LIVE_NOW_TTL_MS) {
            look = repository.lookForLiveNow()
            liveNowAt = at
        }
        pickLiveNow()
    }

    private suspend fun pickLiveNow() {
        val candidates = look?.candidates ?: return
        val with = prefs()
        liveNow = withContext(Dispatchers.Default) { LiveNowGames.pick(candidates, now(), with) }
    }

    fun setLeague(league: SportsLeague?) {
        editPrefs { it.copy(league = league?.name.orEmpty()) }
        scope.launch { pickLiveNow() }
    }

    /** The channels to step through for one opened from Live now: its source's. */
    fun liveNowLineup(channel: LiveChannel): List<LiveChannel> =
        look?.lineups?.get(channel.sourceKey)?.takeIf { list -> list.any { it.key == channel.key } } ?: listOf(channel)

    // --- Reminders ---

    /** The reminder to show now: its programme is on; null when there is none, or Live TV is off or not allowed. */
    var dueReminder: LiveTvReminder? by mutableStateOf(null)
        private set

    fun hasReminder(channel: LiveChannel, programme: LiveProgramme): Boolean =
        LiveTvReminder.keyOf(channel.key, programme.startMs).let { key -> device.reminders.any { it.key == key } }

    fun toggleReminder(channel: LiveChannel, programme: LiveProgramme) {
        editDevice { it.copy(reminders = LiveTvReminder.toggled(it.reminders, LiveTvReminder.of(channel, programme), now())) }
        checkReminders()
    }

    /** The reminder was answered, either way: it doesn't show again. */
    fun reminderDone(reminder: LiveTvReminder) {
        editDevice { device -> device.copy(reminders = LiveTvReminder.upcoming(device.reminders, now()).filterNot { it.key == reminder.key }) }
        checkReminders()
    }

    fun checkReminders() {
        dueReminder = if (prefs().isEnabled && allowed()) LiveTvReminder.due(device.reminders, now()) else null
    }

    /** Runs while the app is open. In short steps: the clock can be set, and a delay doesn't count time asleep. */
    suspend fun watchReminders() {
        while (true) {
            checkReminders()
            val next = LiveTvReminder.nextChangeMs(device.reminders, now())
            delay(((next ?: Long.MAX_VALUE) - now()).coerceIn(250, 15_000))
        }
    }

    // --- The one-time offer ---

    /** The live-TV addon to offer Live TV for; null once it was answered, or the setting was ever touched. */
    val offerFor: String?
        get() = if (prefs().enabled == null && !device.offered && allowed()) {
            sources.filterIsInstance<LiveSource.AddonCatalog>().firstOrNull()?.addon?.displayName
        } else {
            null
        }

    fun answerOffer(turnOn: Boolean) {
        editDevice { it.copy(offered = true) }
        if (turnOn) editPrefs { it.copy(enabled = true) }
    }

    companion object {
        fun numbersOf(channels: List<LiveChannel>): Map<String, String> {
            val lineup = LiveTvLineup(channels, currentKey = "")
            val byPlace = channels.none { !it.number.isNullOrBlank() }
            return channels.withIndex().mapNotNull { (index, channel) ->
                (if (byPlace) (index + 1).toString() else lineup.numberOf(channel))?.let { channel.key to it }
            }.toMap()
        }

        /** [channels] whose name, number, or a programme not over yet has [query] in it; all for a blank one. */
        fun search(
            channels: List<LiveChannel>,
            programmes: Map<String, List<LiveProgramme>>,
            numbers: Map<String, String>,
            query: String,
            nowMs: Long
        ): List<LiveChannel> {
            val wanted = query.trim()
            if (wanted.isEmpty()) return channels.toList()
            return channels.filter { channel ->
                channel.name.contains(wanted, ignoreCase = true) || numbers[channel.key] == wanted ||
                    programmes[channel.key].orEmpty().any { it.endMs > nowMs && it.title.contains(wanted, ignoreCase = true) }
            }
        }
    }
}
