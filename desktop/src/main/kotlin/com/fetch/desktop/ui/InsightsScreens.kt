package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.data.LibraryEntry
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.insights.InsightsState
import com.fetch.desktop.insights.Reading
import com.fetch.desktop.insights.StatsView
import com.fetch.tv.data.calendar.CalendarBadge
import com.fetch.tv.data.calendar.CalendarDay
import com.fetch.tv.data.calendar.CalendarDayKind
import com.fetch.tv.data.calendar.CalendarDays
import com.fetch.tv.data.history.episodeTag
import com.fetch.tv.data.website.api.StatsBadge
import com.fetch.tv.data.website.api.StatsBadgeKind
import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import com.fetch.tv.data.website.api.WebsiteGenreCount
import com.fetch.tv.data.website.api.WebsiteMonthlyCount
import com.fetch.tv.data.website.api.WebsiteRatedTitle
import com.fetch.tv.data.website.api.WebsiteStatsRules
import com.fetch.tv.data.website.api.WebsiteYearInReview
import com.fetch.tv.domain.model.MetaPreview
import java.text.NumberFormat
import java.time.Instant
import java.time.Month
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

private fun number(value: Int): String = NumberFormat.getIntegerInstance().format(value)

private fun count(value: Int, one: String, other: String): String = tr(if (value == 1) one else other).replace("%d", number(value))

private fun titlePreview(id: String, type: String, name: String, poster: String?): MetaPreview =
    LibraryEntry(id = id, type = type, name = name, poster = poster, addedAt = 0).toPreview()

private fun WebsiteCalendarEntry.toPreview(): MetaPreview = titlePreview(seriesImdbId, if (isMovie) "movie" else "series", seriesName, poster)

private fun WebsiteRatedTitle.toPreview(): MetaPreview =
    titlePreview(imdbId, if (type in setOf("series", "show", "tv")) "series" else "movie", name?.takeIf { it.isNotBlank() } ?: imdbId, poster)

@Composable
private fun InsightsPage(content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    ScrollbarBox(list, Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(start = PageGutter, end = PageGutter, top = 40.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize(),
            content = content
        )
    }
}

@Composable
private fun InsightsHeader(state: AppState, title: String, source: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleIconButton(FetchIcons.Back, tr("Back"), onClick = { state.back() }, size = 40.dp)
        PageHeader(title, subtitle = source)
    }
}

/** Loading, locked or failed: what stands in for the page's content. */
private fun LazyListScope.readingState(state: AppState, reading: Reading<*>, failed: String, onRetry: () -> Unit) {
    item("state") {
        when (reading) {
            Reading.Loading -> Box(Modifier.fillMaxWidth().padding(top = 80.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = FetchPalette.Accent)
            }
            Reading.Locked -> Message(
                "This profile is locked",
                "It has a PIN on the website that hasn't been entered on this computer lately. Switch to the profile again and enter its PIN to see it here."
            ) { SecondaryButton("Switch profile", onClick = state.profiles::switchProfile) }
            is Reading.Failed -> Message(failed, reading.message.orEmpty()) { SecondaryButton("Try again", onClick = onRetry) }
            is Reading.Loaded -> Unit
        }
    }
}

@Composable
private fun Message(title: String, body: String, action: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 60.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        EmptyState(title, body, Modifier)
        action()
    }
}

// --- Calendar ---

/** Upcoming episodes of the shows this profile follows, day by day, then what aired in the past week, as on TV. */
@Composable
fun CalendarScreen(state: AppState) {
    val insights = state.insights
    LaunchedEffect(state.profile.id) { insights.loadCalendar() }
    val reading = insights.calendar
    val view = (reading as? Reading.Loaded)?.value
    InsightsPage {
        item("header") {
            InsightsHeader(state, "Calendar", if (view?.fromWebsite == false) "From your watch history" else "From the Fetch website")
        }
        item("ranges") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InsightsState.CALENDAR_RANGES.forEach { days ->
                    ViewChip(count(days, "%d day", "%d days"), selected = days == insights.days) { insights.loadCalendar(days) }
                }
            }
        }
        if (view == null) {
            readingState(state, reading, "Couldn’t load your calendar") { insights.loadCalendar() }
            return@InsightsPage
        }
        if (view.failedSeries > 0) {
            item("failed") {
                Text(
                    tr("TMDB didn’t answer for %d series, so some episodes may be missing.", view.failedSeries),
                    color = FetchPalette.Warning
                )
            }
        }
        val (past, ahead) = insights.days(view) { state.allowed(it.toPreview()) }.partition { it.kind == CalendarDayKind.PAST }
        if (ahead.isEmpty()) {
            item("empty") {
                Message(
                    count(insights.days, "No upcoming episodes in the next %d day", "No upcoming episodes in the next %d days"),
                    if (view.fromWebsite) "The calendar only tracks series you have already started watching."
                    else "The calendar follows the 30 series you watched most recently, using the watch history from your sync method or tracking service."
                ) { SecondaryButton("Find a series to follow", onClick = { state.openSection(Screen.Search) }, icon = FetchIcons.Search) }
            }
        }
        ahead.forEach { day(state, it) }
        if (past.isNotEmpty()) {
            item("recent") {
                Text(tr("Recently aired"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 24.dp))
            }
            past.forEach { day(state, it) }
        }
    }
}

private fun LazyListScope.day(state: AppState, day: CalendarDay) {
    val key = day.date?.toString() ?: "undated"
    item("day:$key") {
        val date = day.date
        val label = when {
            date == null -> tr("Date not announced")
            day.kind == CalendarDayKind.TODAY -> tr("Today")
            day.kind == CalendarDayKind.TOMORROW -> tr("Tomorrow")
            else -> java.time.LocalDate.parse(date.toString()).format(DateTimeFormatter.ofPattern("EEEE, d MMMM"))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            Text(label, style = MaterialTheme.typography.titleLarge)
            Text(count(day.entries.size, "%d title", "%d titles"), color = FetchPalette.TextMuted, fontSize = 13.sp)
        }
    }
    items(day.entries, key = { "$key:${CalendarDays.key(it)}" }) { entry ->
        CalendarRow(state, entry, aired = day.kind == CalendarDayKind.PAST || day.kind == CalendarDayKind.TODAY)
    }
}

@Composable
private fun CalendarRow(state: AppState, entry: WebsiteCalendarEntry, aired: Boolean) {
    val shape = RoundedCornerShape(12.dp)
    val interaction = remember { MutableInteractionSource() }
    val watched = state.insights.isWatched(entry)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(FetchPalette.Surface)
            .fetchFocusRing(interaction, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) { state.navigate(Screen.Detail(entry.toPreview())) }
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val wide = entry.still?.takeIf { it.isNotBlank() } ?: entry.backdrop?.takeIf { it.isNotBlank() }
        Box(
            Modifier.size(150.dp, 84.dp).clip(RoundedCornerShape(8.dp)).background(FetchPalette.SurfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            // With only a poster, the poster sits whole in the middle, so every row keeps its shape.
            (wide ?: entry.poster)?.let {
                AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = if (wide != null) ContentScale.Crop else ContentScale.Fit)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(entry.seriesName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                CalendarDays.badge(entry)?.let { SpecChip(tr(badgeLabel(it)), filled = it != CalendarBadge.MID_SEASON_FINALE) }
            }
            val at = CalendarDays.airsAtMillis(entry)
                ?.let { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
            val episode = if (entry.isMovie) tr("Movie") else listOfNotNull(episodeTag(entry.season, entry.episode), entry.episodeName?.takeIf { it.isNotBlank() }).joinToString(" — ")
            Text(listOfNotNull(at, episode.ifBlank { null }).joinToString(" · "), color = FetchPalette.TextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            entry.overview?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = FetchPalette.TextMuted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (aired) {
            SecondaryButton(
                if (watched) "Watched" else "Mark watched",
                onClick = { state.insights.toggleWatched(entry) },
                icon = if (watched) FetchIcons.Check else null
            )
        } else if (watched) {
            Text(tr("Watched"), color = FetchPalette.TextSecondary, fontSize = 13.sp)
        }
    }
}

private fun badgeLabel(badge: CalendarBadge): String = when (badge) {
    CalendarBadge.PREMIERE -> "Premiere"
    CalendarBadge.SEASON_FINALE -> "Season finale"
    CalendarBadge.SERIES_FINALE -> "Series finale"
    CalendarBadge.MID_SEASON_FINALE -> "Mid-season finale"
}

// --- Watch statistics ---

/** Totals, streaks, badges, the last twelve months, genres, top-rated titles and a year in review, as on TV. */
@Composable
fun StatsScreen(state: AppState) {
    val insights = state.insights
    LaunchedEffect(state.profile.id) { insights.loadStats() }
    val reading = insights.stats
    val view = (reading as? Reading.Loaded)?.value
    InsightsPage {
        item("header") {
            InsightsHeader(state, "Watch statistics", if (view?.fromWebsite == false) "From your watch history" else "From the Fetch website")
        }
        if (view == null) {
            readingState(state, reading, "Couldn’t load your stats") { insights.loadStats() }
            return@InsightsPage
        }
        if (view.isEmpty) {
            item("empty") {
                Message(
                    "Nothing watched yet, so there is nothing to count",
                    "Every figure here — streaks, genres, badges, your year in review — is built from your watch history."
                ) { SecondaryButton("Find something to watch", onClick = { state.openSection(Screen.Search) }, icon = FetchIcons.Search) }
            }
            return@InsightsPage
        }
        if (!view.fromWebsite) item("note") { Text(historyNote(view), color = FetchPalette.TextMuted, fontSize = 13.sp) }
        item("totals") {
            Tiles(
                "Movies" to number(view.totals.totalMovies),
                "Episodes" to number(view.totals.totalEpisodes),
                "Current streak" to count(view.detailed.currentStreak, "%d day", "%d days"),
                "Longest streak" to count(view.detailed.longestStreak, "%d day", "%d days")
            )
        }
        item("badges") { Achievements(view) }
        if (view.detailed.monthly.isNotEmpty()) item("monthly") { MonthlyActivity(view.detailed.monthly) }
        val genres = view.detailed.genreDistribution.filter { it.genre.isNotBlank() && it.count > 0 }
        if (genres.isNotEmpty()) item("genres") { Panel("Top genres") { Genres(genres) } }
        val rated = view.detailed.topRated
        if (rated.isNotEmpty()) item("rated") { RatedShelf(state, "Top rated watched", rated, WebsiteStatsRules::formatTenPointRating) }
        item("year") { YearInReview(state) }
    }
}

private fun historyNote(view: StatsView): String = listOfNotNull(
    tr("Built from your watch history. Each movie and episode counts once, on the day you last watched it."),
    tr("Genres and ratings cover your 300 most recently watched titles.").takeIf { view.detailsPartial },
    tr("Some of it has no date, so it counts in the totals but not by day.").takeIf { view.datesPartial }
).joinToString(" ")

@Composable
private fun Panel(title: String?, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FetchPalette.Surface).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(tr(title), style = MaterialTheme.typography.titleLarge)
                trailing()
            }
        }
        content()
    }
}

@Composable
private fun Tiles(vararg tiles: Pair<String, String>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        tiles.forEach { (label, value) ->
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(FetchPalette.Surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(value, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr(label), color = FetchPalette.TextSecondary, fontSize = 14.sp)
            }
        }
    }
}

private fun badgeText(badge: StatsBadge): String = when (badge.kind) {
    StatsBadgeKind.MOVIES -> count(badge.threshold, "%d movie", "%d movies")
    StatsBadgeKind.EPISODES -> count(badge.threshold, "%d episode", "%d episodes")
    StatsBadgeKind.STREAK -> count(badge.threshold, "%d-day streak", "%d-day streak")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Achievements(view: StatsView) {
    val badges = WebsiteStatsRules.badges(view.totals.totalMovies, view.totals.totalEpisodes, view.detailed.longestStreak)
    Panel("Achievements") {
        if (badges.earned.isEmpty()) Text(tr("No badges earned yet — keep watching!"), color = FetchPalette.TextSecondary)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            badges.earned.forEach { SpecChip(badgeText(it), filled = true) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            badges.upcoming.forEach { SpecChip("${badgeText(it)} (${number(it.value)}/${number(it.threshold)})") }
        }
    }
}

private val ChartHeight = 140.dp

@Composable
private fun MonthlyActivity(monthly: List<WebsiteMonthlyCount>) {
    val change = WebsiteStatsRules.monthOverMonth(monthly)
    fun signed(value: Int) = (if (value > 0) "+" else "") + number(value)
    Panel("Monthly activity", trailing = {
        if (change != null) {
            val percent = change.percent
            Text(
                if (percent != null) tr("%1\$s (%2\$s%%) vs last month", signed(change.diff), signed(percent)) else tr("%s vs last month", signed(change.diff)),
                color = when {
                    change.diff > 0 -> FetchPalette.Success
                    change.diff < 0 -> FetchPalette.Error
                    else -> FetchPalette.TextSecondary
                },
                fontSize = 14.sp
            )
        }
    }) {
        val max = monthly.maxOf { it.total }.coerceAtLeast(1)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            monthly.forEach { month ->
                val index = WebsiteStatsRules.monthIndexOf(month.month)
                val year = WebsiteStatsRules.yearOf(month.month)
                val name = if (index != null && year != null) YearMonth.of(year, index + 1).format(DateTimeFormatter.ofPattern("LLLL yyyy")) else month.month
                val said = "$name: ${count(month.movies, "%d movie", "%d movies")}, ${count(month.episodes, "%d episode", "%d episodes")}"
                Column(
                    Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = said },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(Modifier.fillMaxWidth().height(ChartHeight + 22.dp), verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                        if (month.total == 0) {
                            Box(Modifier.fillMaxWidth().height(3.dp).background(FetchPalette.TextPrimary.copy(alpha = 0.12f)))
                        } else {
                            Text(number(month.total), color = FetchPalette.TextMuted, fontSize = 12.sp, maxLines = 1)
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))) {
                                if (month.episodes > 0) Box(Modifier.fillMaxWidth().height(ChartHeight * month.episodes / max).background(FetchPalette.TextSecondary))
                                if (month.movies > 0) Box(Modifier.fillMaxWidth().height(ChartHeight * month.movies / max).background(FetchPalette.Accent))
                            }
                        }
                    }
                    Text(
                        index?.let { Month.of(it + 1).getDisplayName(TextStyle.SHORT_STANDALONE, Locale.getDefault()) } ?: month.month,
                        color = FetchPalette.TextMuted, fontSize = 12.sp, maxLines = 1
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Legend(FetchPalette.Accent, "Movies")
            Legend(FetchPalette.TextSecondary, "Episodes")
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Text(tr(label), color = FetchPalette.TextSecondary, fontSize = 13.sp)
    }
}

@Composable
private fun Genres(genres: List<WebsiteGenreCount>) {
    val max = genres.maxOf { it.count }.coerceAtLeast(1)
    genres.forEach { genre ->
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(genre.genre), modifier = Modifier.width(170.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            Box(Modifier.weight(1f).height(12.dp)) {
                Box(Modifier.fillMaxWidth(genre.count.toFloat() / max).height(12.dp).clip(RoundedCornerShape(4.dp)).background(FetchPalette.Accent))
            }
            Text(number(genre.count), color = FetchPalette.TextSecondary, modifier = Modifier.width(48.dp), fontSize = 14.sp)
        }
    }
}

@Composable
private fun RatedShelf(state: AppState, title: String, titles: List<WebsiteRatedTitle>, rating: (Double) -> String) {
    val shown = titles.map { it to it.toPreview() }.filter { (_, preview) -> state.allowed(preview) }
    if (shown.isEmpty()) return
    Panel(title) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(shown, key = { it.second.id }) { (rated, preview) ->
                Column(Modifier.width(140.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PosterCard(preview, onClick = { state.navigate(Screen.Detail(preview)) })
                    rated.rating?.let { Text("★ ${rating(it)}", color = FetchPalette.TextSecondary, fontSize = 13.sp) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun YearInReview(state: AppState) {
    val insights = state.insights
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 16.dp)) {
        Text(tr("Year in review"), style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WebsiteStatsRules.yearOptions(insights.today.year).forEach { year ->
                ViewChip(year.toString(), selected = year == insights.year) { insights.loadYear(year) }
            }
        }
        when (val review = insights.review) {
            Reading.Loading -> CircularProgressIndicator(Modifier.size(24.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
            is Reading.Loaded -> YearFigures(state, review.value)
            else -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Couldn’t load this year’s review."), color = FetchPalette.TextSecondary)
                SecondaryButton("Try again", onClick = { insights.loadYear(insights.year) })
            }
        }
    }
}

@Composable
private fun YearFigures(state: AppState, review: WebsiteYearInReview) {
    val busiest = review.busiestMonth?.takeIf { it in 0..11 && review.busiestMonthCount > 0 }
        ?.let { "${Month.of(it + 1).getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())} (${number(review.busiestMonthCount)})" }
    Tiles(
        "Movies watched" to number(review.totalMovies),
        "Episodes watched" to number(review.totalEpisodes),
        "Hours watched" to number(review.totalRuntimeMinutes / 60),
        "Busiest month" to (busiest ?: "–")
    )
    val genres = review.topGenres.filter { it.genre.isNotBlank() && it.count > 0 }
    if (genres.isNotEmpty()) Panel("Top genres") { Genres(genres) }
    if (review.topRated.isNotEmpty()) RatedShelf(state, "Top rated picks", review.topRated, WebsiteStatsRules::formatStars)
}
