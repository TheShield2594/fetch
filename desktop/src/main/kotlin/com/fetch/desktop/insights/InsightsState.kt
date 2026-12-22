package com.fetch.desktop.insights

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppState
import com.fetch.desktop.TrackingService
import com.fetch.desktop.ratings.TmdbCredentials
import com.fetch.tv.data.calendar.CalendarDay
import com.fetch.tv.data.calendar.CalendarDays
import com.fetch.tv.data.calendar.LocalCalendar
import com.fetch.tv.data.calendar.TmdbCalendar
import com.fetch.tv.data.calendar.TmdbCalendarShow
import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.stats.LocalTitle
import com.fetch.tv.data.stats.LocalWatchHistories
import com.fetch.tv.data.stats.LocalWatchHistory
import com.fetch.tv.data.stats.LocalWatchStats
import com.fetch.tv.data.website.api.FetchWebsiteException
import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import com.fetch.tv.data.website.api.WebsiteDetailedStats
import com.fetch.tv.data.website.api.WebsiteProfileLockedException
import com.fetch.tv.data.website.api.WebsiteWatchStats
import com.fetch.tv.data.website.api.WebsiteYearInReview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** Something the Calendar or Watch statistics reads: from the website, or worked out here. */
sealed interface Reading<out T> {
    data object Loading : Reading<Nothing>
    data class Loaded<T>(val value: T) : Reading<T>
    data class Failed(val message: String?) : Reading<Nothing>
    /** The website's profile has a PIN that hasn't been entered here lately. */
    data object Locked : Reading<Nothing>
}

data class CalendarView(
    val entries: List<WebsiteCalendarEntry>,
    val fromWebsite: Boolean,
    /** Series TMDB didn't answer for, so some episodes may be missing. */
    val failedSeries: Int = 0
)

data class StatsView(
    val totals: WebsiteWatchStats,
    val detailed: WebsiteDetailedStats,
    val fromWebsite: Boolean,
    val detailsPartial: Boolean = false,
    val datesPartial: Boolean = false
) {
    val isEmpty: Boolean get() = totals.totalMovies == 0 && totals.totalEpisodes == 0
}

/**
 * The open profile's Calendar and Watch statistics, as the TVs show them: the Fetch website's own
 * for a profile it has, otherwise worked out here from the profile's watch history (its tracker's,
 * or what this computer keeps) and TMDB.
 */
class InsightsState(private val state: AppState, private val scope: CoroutineScope) {
    private val zone: TimeZone get() = TimeZone.currentSystemDefault()
    val today: LocalDate get() = Clock.System.now().toLocalDateTime(zone).date

    // --- Calendar ---

    var days by mutableStateOf(CALENDAR_RANGES.first())
        private set
    var calendar: Reading<CalendarView> by mutableStateOf(Reading.Loading)
        private set

    /** Marks made here since the calendar was read, by [CalendarDays.key]. */
    val marked = mutableStateMapOf<String, Boolean>()
    private val marking = mutableStateMapOf<String, Unit>()
    private var calendarJob: kotlinx.coroutines.Job? = null

    private val tmdbCalendar = TmdbCalendar(
        OkHttpTransport(okhttp3.OkHttpClient()),
        apiKey = { state.settings.tmdbApiKey?.takeIf { it.isNotBlank() } ?: TmdbCredentials.load() }
    )

    /** TMDB's answers, by show and language, for an hour: reopening the calendar doesn't ask again. */
    private val shows = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, TmdbCalendarShow>>()

    fun loadCalendar(range: Int = days) {
        days = range
        calendarJob?.cancel()
        calendar = Reading.Loading
        marked.clear()
        calendarJob = scope.launch { calendar = reading { readCalendar(range) } }
    }

    fun days(view: CalendarView, allowed: (WebsiteCalendarEntry) -> Boolean): List<CalendarDay> =
        CalendarDays.group(view.entries.filter(allowed), today, zone)

    fun isWatched(entry: WebsiteCalendarEntry): Boolean = marked[CalendarDays.key(entry)] ?: entry.watched

    /** Marks [entry] watched or not, as its title page would: the same trackers hear of it. */
    fun toggleWatched(entry: WebsiteCalendarEntry) {
        val key = CalendarDays.key(entry)
        if (key in marking) return
        marking[key] = Unit
        val watched = !isWatched(entry)
        scope.launch {
            try {
                val saved = state.setCalendarWatched(entry, watched)
                if (saved) marked[key] = watched else state.message = "Couldn't save that watched mark. Try again."
            } finally {
                marking.remove(key)
            }
        }
    }

    private suspend fun readCalendar(range: Int): CalendarView {
        val website = state.website ?: return localCalendar(range)
        val profile = website.profileFor(state.profile.id) ?: return localCalendar(range)
        val token = website.profileToken(profile.id)
        val upcoming = website.client.calendar(profile.id, token, range)
        // Extra: if the past week can't be read, the days ahead still show.
        val recent = orNull {
            website.client.calendar(profile.id, token, LocalCalendar.PAST_DAYS, today.minus(LocalCalendar.PAST_DAYS, DateTimeUnit.DAY).toString())
        }.orEmpty()
        return CalendarView(recent + upcoming, fromWebsite = true)
    }

    private suspend fun localCalendar(range: Int): CalendarView {
        val progress = state.progress
        val series = LocalCalendar.startedSeries(progress)
        if (series.isEmpty()) return CalendarView(emptyList(), fromWebsite = false)
        if (!tmdbCalendar.isConfigured) error("Add a TMDB key in Settings › Metadata, or sign in to a Fetch website, to see your calendar.")
        val language = state.settings.tmdb.language.ifBlank { "en" }
        val permits = Semaphore(LOOKUPS)
        val looked = coroutineScope {
            series.map { show ->
                async { permits.withPermit { show to runCatchingUnlessCancelled { calendarShow(show.id, language) } } }
            }.awaitAll()
        }
        if (looked.none { it.second.isSuccess }) throw looked.first().second.exceptionOrNull()!!
        val watched = LocalCalendar.watchedEpisodeKeys(progress)
        val entries = looked.flatMap { (show, result) ->
            result.getOrNull()?.let { LocalCalendar.entries(show, it, today, range, watched, state.settings.layout.blurUnwatchedEpisodes) }.orEmpty()
        }
        return CalendarView(entries, fromWebsite = false, failedSeries = looked.count { it.second.isFailure })
    }

    private suspend fun calendarShow(id: String, language: String): TmdbCalendarShow? {
        val key = "$id:$language"
        val now = System.currentTimeMillis()
        shows[key]?.takeIf { now - it.first in 0 until CACHE_MS }?.let { return it.second }
        val show = tmdbCalendar.show(state.tmdb.client.tmdbId(id, isSeries = true) ?: return null, language)
        // Only an answer is kept: a show TMDB doesn't have is asked about again next time.
        if (show != null) shows[key] = now to show
        return show
    }

    // --- Watch statistics ---

    var stats: Reading<StatsView> by mutableStateOf(Reading.Loading)
        private set
    var year by mutableStateOf(today.year)
        private set
    var review: Reading<WebsiteYearInReview> by mutableStateOf(Reading.Loading)
        private set
    private var history: LocalWatchHistory? = null
    private var statsJob: kotlinx.coroutines.Job? = null
    private var yearJob: kotlinx.coroutines.Job? = null

    fun loadStats() {
        statsJob?.cancel()
        yearJob?.cancel()
        history = null
        stats = Reading.Loading
        review = Reading.Loading
        year = today.year
        statsJob = scope.launch {
            stats = reading { readStats() }
            if (stats is Reading.Loaded) loadYear(year)
        }
    }

    fun loadYear(of: Int) {
        year = of
        yearJob?.cancel()
        review = Reading.Loading
        yearJob = scope.launch {
            review = reading {
                val website = state.website
                val profile = website?.profileFor(state.profile.id)
                if (website != null && profile != null) {
                    website.client.yearInReview(profile.id, website.profileToken(profile.id), of)
                } else {
                    LocalWatchStats.yearInReview(history ?: readHistory().also { history = it }, of, zone)
                }
            }
        }
    }

    private suspend fun readStats(): StatsView {
        val website = state.website
        val profile = website?.profileFor(state.profile.id)
        if (website != null && profile != null) {
            val token = website.profileToken(profile.id)
            return coroutineScope {
                val totals = async { website.client.watchStats(profile.id, token) }
                val detailed = async { website.client.detailedStats(profile.id, token) }
                StatsView(totals.await(), detailed.await(), fromWebsite = true)
            }
        }
        val read = readHistory().also { history = it }
        return StatsView(
            LocalWatchStats.totals(read, System.currentTimeMillis()),
            LocalWatchStats.detailed(read, today, zone),
            fromWebsite = false,
            detailsPartial = read.detailsPartial,
            datesPartial = read.datesPartial
        )
    }

    /**
     * The profile's watch history: Trakt's or Simkl's while connected (the one Continue Watching
     * follows first), else what this computer keeps. Titles without genres are looked up on TMDB,
     * the most recently watched first.
     */
    private suspend fun readHistory(): LocalWatchHistory {
        val connected = state.tracking.connected
        val service = connected.firstOrNull { it.name == state.watchProgressSource.name } ?: connected.firstOrNull()
        val read = when (service) {
            TrackingService.TRAKT -> state.tracking.withTrakt { watchedHistory(it) }
            TrackingService.SIMKL -> state.tracking.withSimkl { watched(it) }?.let(LocalWatchHistories::fromRemote)
            null -> LocalWatchHistories.fromProgress(state.progress)
        } ?: error("Couldn’t read your watch history.")
        val language = state.settings.tmdb.language.ifBlank { "en" }
        val permits = Semaphore(LOOKUPS)
        val found = if (!tmdbCalendar.isConfigured) emptyList() else coroutineScope {
            LocalWatchStats.titlesToLookUp(read).map { title ->
                async {
                    permits.withPermit {
                        orNull {
                            val series = title.type != "movie"
                            val id = state.tmdb.client.tmdbId(title.id, series) ?: return@orNull null
                            state.tmdb.client.title(id, series, language)?.let {
                                LocalTitle(title.id, title.type, it.title ?: title.name, it.poster, it.genres, it.runtimeMinutes, it.rating?.toDouble())
                            }
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return LocalWatchStats.withDetails(read, found)
    }

    private suspend fun <T> reading(read: suspend () -> T): Reading<T> = try {
        Reading.Loaded(read())
    } catch (e: CancellationException) {
        throw e
    } catch (_: WebsiteProfileLockedException) {
        Reading.Locked
    } catch (e: FetchWebsiteException) {
        if (e.isProfileLocked) Reading.Locked else Reading.Failed(e.message)
    } catch (e: Exception) {
        Reading.Failed(e.message)
    }

    companion object {
        /** How many days ahead the calendar offers, as on TV. */
        val CALENDAR_RANGES = listOf(14, 30, 60, 90)
        private const val LOOKUPS = 6
        private const val CACHE_MS = 60 * 60_000L

        private suspend fun <T> orNull(block: suspend () -> T?): T? = runCatchingUnlessCancelled(block).getOrNull()

        private suspend fun <T> runCatchingUnlessCancelled(block: suspend () -> T): Result<T> = try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
