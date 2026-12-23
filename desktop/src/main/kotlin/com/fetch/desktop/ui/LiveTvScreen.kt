package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.livetv.LiveRecording
import com.fetch.desktop.livetv.LiveSource
import com.fetch.desktop.livetv.LiveTvPrefs
import com.fetch.desktop.livetv.LiveView
import com.fetch.tv.core.livetv.LiveSportsProgram
import com.fetch.tv.core.livetv.SportsLeague
import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveGuideWindow
import com.fetch.tv.domain.livetv.LiveProgramme
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The sidebar's Live TV icon (a set with a play mark). */
val LiveTvIcon: ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    .addPath(
        pathData = addPathNodes(
            "M21,6h-7.59l3.29,-3.29L16,2l-4,4 -4,-4 -0.71,0.71L10.59,6H3c-1.1,0 -2,0.89 -2,2v12c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2V8C23,6.89 " +
                "22.1,6 21,6zM21,20H3V8h18V20zM9,10v8l7,-4z"
        ),
        fill = SolidColor(Color.Black)
    )
    .build()

private val ChannelWidth = 280.dp
private val GuideRowHeight = 68.dp

/** A moment as the guide shows it, in this computer's time and format: "20:30" or "8:30 PM". */
internal fun guideTime(ms: Long): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

internal fun programmeTimes(programme: LiveProgramme): String = tr("%1\$s–%2\$s", guideTime(programme.startMs), guideTime(programme.endMs))

/** Where [programme] sits in the guide's window, as fractions of its width; null when it's outside. */
internal fun guideSpan(programme: LiveProgramme, windowStart: Long): ClosedFloatingPointRange<Float>? {
    val width = LiveGuideWindow.WIDTH_MS.toFloat()
    val from = ((programme.startMs - windowStart) / width).coerceIn(0f, 1f)
    val to = ((programme.endMs - windowStart) / width).coerceIn(0f, 1f)
    return if (to > from) from..to else null
}

/** The Live TV page: the sources, the channels and what's on them. A channel, or what's on it now, plays. */
@Composable
fun LiveTvScreen(state: AppState) {
    val live = state.liveTv
    val toolbar = remember { FocusRequester() }
    var details by remember { mutableStateOf<Pair<LiveChannel, LiveProgramme>?>(null) }
    LaunchedEffect(live.sources) { live.open() }
    LaunchedEffect(Unit) {
        while (true) {
            live.tick()
            delay(30_000)
        }
    }
    Column(Modifier.fillMaxSize().padding(top = 36.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        PageHeader("Live TV", modifier = Modifier.padding(horizontal = PageGutter))
        if (live.sources.isEmpty()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                EmptyState(
                    "No live channels yet",
                    "Add a source with live TV channels, or connect a Jellyfin, Emby or Plex server that has Live TV.",
                    Modifier.fillMaxWidth()
                )
                PrimaryButton("Open Settings", icon = null, modifier = Modifier.padding(top = 20.dp), onClick = {
                    state.openSection(Screen.Settings(SettingsPage.ADDONS))
                })
            }
            return@Column
        }
        LiveToolbar(state, Modifier.focusRequester(toolbar).focusGroup())
        if (live.genreWidened) {
            Text(
                tr("Nothing in %1\$s right now, so every channel is shown.", live.genre.orEmpty()),
                color = FetchPalette.TextMuted, modifier = Modifier.padding(horizontal = PageGutter)
            )
        }
        val error = live.error
        when {
            error != null -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                EmptyState("Couldn’t load the channels", error, Modifier.fillMaxWidth())
                PrimaryButton("Retry", icon = null, onClick = live::reload, modifier = Modifier.padding(top = 20.dp))
            }
            live.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = FetchPalette.Accent) }
            live.view == LiveView.RECORDINGS -> Recordings(live.recordings, onPlay = state::playRecording)
            live.channels.isEmpty() -> EmptyState(
                if (live.view == LiveView.FAVOURITES) "Favourites" else "Live TV",
                if (live.view == LiveView.FAVOURITES) "No favourites yet. Click the star on a channel to add it." else "This source has no channels right now."
            )
            else -> Guide(state, toolbar, onDetails = { channel, programme -> details = channel to programme })
        }
    }
    details?.let { (channel, programme) ->
        ProgrammeDialog(state, channel, programme, onDismiss = { details = null })
    }
}

@Composable
private fun LiveToolbar(state: AppState, modifier: Modifier) {
    val live = state.liveTv
    val source = live.source ?: return
    // Wraps when it doesn't fit: a narrow window, or large text.
    FlowRow(
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = PageGutter)
    ) {
        if (live.sources.size > 1) {
            FilterDropdown(
                "Source", source.key, live.sources.map { DropdownOption(it.key, it.label) },
                onSelect = { key -> live.sources.firstOrNull { it.key == key }?.let(live::select) },
                translateOptions = false
            )
        }
        if (source.genres.isNotEmpty() && live.view == LiveView.CHANNELS) {
            val all = if (source.genreRequired) emptyList() else listOf(DropdownOption<String?>(null, tr("All")))
            FilterDropdown(
                "Genre", live.genre, all + source.genres.map { DropdownOption<String?>(it, it) },
                onSelect = live::pickGenre, translateOptions = false
            )
        }
        ViewChip(tr("Channels"), live.view == LiveView.CHANNELS) { live.show(LiveView.CHANNELS) }
        ViewChip(tr("Favourites"), live.view == LiveView.FAVOURITES) { live.show(LiveView.FAVOURITES) }
        if (live.sources.any { it is LiveSource.Server }) {
            ViewChip(tr("Recordings"), live.view == LiveView.RECORDINGS) { live.show(LiveView.RECORDINGS) }
        }
        if (live.view != LiveView.RECORDINGS) {
            GuideSearch(live.query, live::setSearch, Modifier.width(280.dp))
            val atNow = live.windowStart <= LiveGuideWindow.startFor(live.clock)
            SecondaryButton("‹ 3 hours", enabled = !atNow, onClick = { live.moveWindow(-6) })
            SecondaryButton("Now", enabled = !atNow, onClick = { live.moveWindow(null) })
            SecondaryButton("3 hours ›", enabled = live.windowStart < LiveGuideWindow.latestStart(live.clock), onClick = { live.moveWindow(6) })
        }
    }
}

@Composable
internal fun ViewChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    Text(
        label,
        color = if (selected) FetchPalette.OnAccent else FetchPalette.TextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier.clip(shape)
            .background(if (selected) FetchPalette.Accent else FetchPalette.TextPrimary.copy(alpha = 0.08f))
            .fetchFocusRing(interaction, shape)
            .choice(selected)
            .clickable(interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    )
}

@Composable
private fun GuideSearch(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(50)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth().clip(shape).background(FetchPalette.Surface).border(1.dp, FetchPalette.ControlOutline, shape)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Icon(FetchIcons.Search, contentDescription = null, tint = FetchPalette.TextMuted, modifier = Modifier.size(16.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(tr("Search the guide"), color = FetchPalette.TextMuted, fontSize = 14.sp, maxLines = 1)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = TextStyle(color = FetchPalette.TextPrimary, fontSize = 14.sp),
                cursorBrush = SolidColor(FetchPalette.Accent),
                modifier = Modifier.fieldArrowKeys(LocalFocusManager.current).named(tr("Search the guide")).fillMaxWidth()
            )
        }
    }
}

@Composable
private fun Guide(state: AppState, toolbar: FocusRequester, onDetails: (LiveChannel, LiveProgramme) -> Unit) {
    val live = state.liveTv
    val shown = live.shownChannels
    val list = rememberLazyListState()
    val rail = LocalRailFocus.current
    Column(Modifier.fillMaxSize().padding(start = PageGutter)) {
        // The times across the top, a label each half hour.
        Row(Modifier.fillMaxWidth().padding(end = 24.dp, bottom = 6.dp)) {
            Spacer(Modifier.width(ChannelWidth))
            repeat((LiveGuideWindow.WIDTH_MS / LiveGuideWindow.SLOT_MS).toInt()) { slot ->
                Text(guideTime(live.windowStart + slot * LiveGuideWindow.SLOT_MS), color = FetchPalette.TextMuted, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
        }
        if (shown.isEmpty()) {
            EmptyState(tr("Nothing found for “%1\$s”", live.query.trim()), "Fetch looked through the channel names and the guide loaded so far.")
            return@Column
        }
        ScrollbarBox(list, Modifier.fillMaxSize()) {
            LazyColumn(
                state = list,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(end = 24.dp, bottom = 48.dp),
                // One Tab stop, as a table is: the arrows move over it, and Tab goes past its
                // hundreds of channels, on to the rail or back to the filters.
                modifier = Modifier.fillMaxSize().onPreviewKeyEvent { event ->
                    if (event.key != Key.Tab || !event.isPlainKeyDown()) return@onPreviewKeyEvent false
                    if (event.isShiftPressed) toolbar.tryFocus() else rail?.tryFocus() == true
                }.focusRestorer()
            ) {
                items(shown, key = { it.key }) { channel ->
                    // Read for rows on screen, a moment after they settle, and again as the guide ages.
                    LaunchedEffect(channel.key, live.clock / PROGRAMMES_EVERY_MS) {
                        delay(150)
                        live.loadProgrammes(channel)
                    }
                    GuideRow(state, channel, onPlay = { state.playChannel(channel, live.channels.toList()) }, onDetails = { onDetails(channel, it) })
                }
            }
        }
    }
}

private const val PROGRAMMES_EVERY_MS = 10 * 60_000L

@Composable
private fun GuideRow(state: AppState, channel: LiveChannel, onPlay: () -> Unit, onDetails: (LiveProgramme) -> Unit) {
    val live = state.liveTv
    val favourite = live.isFavourite(channel)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.fillMaxWidth().height(GuideRowHeight.withText()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.width(ChannelWidth - 6.dp).fillMaxHeight().clip(shape)
                .background(if (hovered) FetchPalette.SurfaceHigh else FetchPalette.Surface)
                .padding(end = 4.dp)
        ) {
            // The star is beside the channel's button, not in it: the arrows don't go into a button.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f).fillMaxHeight()
                    .remembersFocus()
                    .fetchFocusRing(interaction, shape)
                    .hoverable(interaction)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClickLabel = tr("Watch %1\$s now", channel.name), onClick = onPlay)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(start = 12.dp)
            ) {
                live.numbers[channel.key]?.let { Text(it, color = FetchPalette.TextMuted, fontSize = 13.sp, maxLines = 1, modifier = Modifier.widthIn(min = 26.dp)) }
                channel.logo?.let {
                    AsyncImage(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.width(56.dp).height(40.dp))
                }
                Text(
                    channel.name, color = FetchPalette.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
            }
            FavouriteStar(favourite, channel.name) { live.toggleFavourite(channel) }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().clip(shape).background(FetchPalette.Surface.copy(alpha = 0.45f))) {
            val width = maxWidth
            live.programmes[channel.key].orEmpty().forEach { programme ->
                val span = guideSpan(programme, live.windowStart) ?: return@forEach
                val on = live.clock in programme.startMs until programme.endMs
                // By what it is, not its place in the row: the guide moves on while the user is away.
                key(programme.startMs, programme.title) {
                    ProgrammeCell(
                        programme, on, reminded = live.hasReminder(channel, programme),
                        x = width * span.start, width = width * (span.endInclusive - span.start),
                        onClick = { if (on) onPlay() else onDetails(programme) }
                    )
                }
            }
            // Now.
            val at = (live.clock - live.windowStart).toFloat() / LiveGuideWindow.WIDTH_MS
            if (at in 0f..1f) Box(Modifier.offset(x = width * at).width(2.dp).fillMaxHeight().background(FetchPalette.Live))
        }
    }
}

@Composable
private fun FavouriteStar(on: Boolean, channel: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(36.dp).clip(shape).fetchFocusRing(interaction, shape)
            .named("${tr("Favourite")}, $channel").onOff(on)
            .clickable(interactionSource = interaction, indication = null, role = Role.Checkbox, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
    ) {
        Text(if (on) "★" else "☆", color = if (on) FetchPalette.AccentText else FetchPalette.TextMuted, fontSize = 18.sp)
    }
}

@Composable
private fun ProgrammeCell(programme: LiveProgramme, on: Boolean, reminded: Boolean, x: Dp, width: Dp, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)
    Column(
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.offset(x = x).width(width).fillMaxHeight().padding(1.dp).remembersFocus().clip(shape)
            .background(if (hovered) FetchPalette.SurfaceHigh else if (on) FetchPalette.SurfaceRaised else FetchPalette.Surface)
            .fetchFocusRing(interaction, shape)
            .hoverable(interaction)
            // Named here, as a narrow cell shows no words.
            .named(listOfNotNull(programme.title, programmeTimes(programme), tr("Reminder set").takeIf { reminded }).joinToString(", "))
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 10.dp)
    ) {
        // Too narrow for words: just the block.
        if (width < 44.dp) return@Column
        Text(
            programme.title, color = if (on) FetchPalette.TextPrimary else FetchPalette.TextSecondary, fontSize = 14.sp,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            if (reminded) "${programmeTimes(programme)} · ${tr("Reminder set")}" else programmeTimes(programme),
            color = FetchPalette.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/** A programme that hasn't started: what it is, a reminder, or the channel as it is now. */
@Composable
private fun ProgrammeDialog(state: AppState, channel: LiveChannel, programme: LiveProgramme, onDismiss: () -> Unit) {
    val live = state.liveTv
    val reminded = live.hasReminder(channel, programme)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(programme.title, color = FetchPalette.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                programme.image?.let {
                    AsyncImage(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(10.dp)))
                }
                Text("${channel.name} · ${programmeTimes(programme)}", color = FetchPalette.TextSecondary)
                programme.description?.let { Text(it, color = FetchPalette.TextSecondary, maxLines = 8, overflow = TextOverflow.Ellipsis) }
                if (programme.startMs > live.clock) Text(tr("This hasn’t started yet. The channel plays what’s on now."), color = FetchPalette.TextMuted, fontSize = 13.sp)
            }
        },
        confirmButton = {
            if (programme.startMs > live.clock) {
                PrimaryButton(if (reminded) "Remove reminder" else "Remind me when it starts", icon = null, onClick = {
                    live.toggleReminder(channel, programme)
                    onDismiss()
                })
            }
        },
        dismissButton = {
            SecondaryButton(tr("Watch %1\$s now", channel.name), onClick = {
                onDismiss()
                state.playChannel(channel, live.channels.toList())
            })
        }
    )
}

@Composable
private fun Recordings(recordings: List<LiveRecording>, onPlay: (LiveRecording) -> Unit) {
    if (recordings.isEmpty()) return EmptyState("Recordings", "Your servers have no recordings yet.")
    LazyVerticalGrid(
        GridCells.Adaptive(240.dp),
        contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(recordings, key = { it.videoId }) { item ->
            LiveCard(item.recording.image, item.recording.name, item.sourceLabel, onClick = { onPlay(item) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun LiveCard(
    image: String?,
    title: String,
    detail: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contain: Boolean = false,
    progress: Float? = null,
    badge: String? = null,
    /** In place of a picture there isn't. */
    placeholder: String? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(12.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.remembersFocus().hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape)
                .background(if (hovered) FetchPalette.SurfaceHigh else FetchPalette.Surface).fetchFocusRing(interaction, shape)
        ) {
            if (image != null) {
                AsyncImage(
                    image, contentDescription = null, contentScale = if (contain) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().padding(if (contain) 28.dp else 0.dp)
                )
            } else if (placeholder != null) {
                Text(
                    placeholder, color = FetchPalette.TextSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(28.dp)
                )
            }
            badge?.let {
                Text(
                    it, color = FetchPalette.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(FetchPalette.Accent)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            progress?.let {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(FetchPalette.SurfaceHigh))
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(it).height(4.dp).background(FetchPalette.Live))
            }
        }
        Text(title, color = FetchPalette.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, color = FetchPalette.TextMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Home's Live now: the games on, then those coming up, which set a reminder. */
@Composable
fun LiveNowRow(state: AppState) {
    val live = state.liveTv
    val games = live.liveNow
    if (games.onNow.isEmpty() && games.upcoming.isEmpty() && games.league == null) return
    val at = System.currentTimeMillis()
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = PageGutter)
        ) {
            Text(
                tr(if (games.onNow.isEmpty()) "Upcoming games" else "Live now"),
                style = MaterialTheme.typography.titleLarge, color = FetchPalette.TextPrimary
            )
            if (games.leagues.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                ViewChip(tr("All"), games.league == null) { live.setLeague(null) }
                games.leagues.forEach { league: SportsLeague -> ViewChip(league.shortName, games.league == league) { live.setLeague(league) } }
            }
        }
        HoverPagedRow { row ->
            LazyRow(
                state = row,
                contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.arrowKeyRow()
            ) {
                items(games.onNow, key = { "on|${it.key}" }) { game ->
                    GameCard(game, programmeTimes(game.program), progress = game.progress(at)) {
                        state.playChannel(game.channel, live.liveNowLineup(game.channel))
                    }
                }
                items(games.upcoming, key = { "next|${it.key}" }) { game ->
                    val reminded = live.hasReminder(game.channel, game.program)
                    GameCard(game, if (reminded) tr("Reminder set") else upcomingTime(game.program.startMs, at), progress = null) {
                        live.toggleReminder(game.channel, game.program)
                    }
                }
            }
        }
    }
}

/** "20:30", or "Sat 20:30" on another day. */
internal fun upcomingTime(startMs: Long, nowMs: Long): String {
    val zone = ZoneId.systemDefault()
    val start = Instant.ofEpochMilli(startMs).atZone(zone)
    val sameDay = start.toLocalDate() == Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return if (sameDay) guideTime(startMs) else "${DateTimeFormatter.ofPattern("EEE").format(start)} ${guideTime(startMs)}"
}

@Composable
private fun GameCard(game: LiveSportsProgram, time: String, progress: Float?, onClick: () -> Unit) {
    val picture = game.program.image
    LiveCard(
        image = picture ?: game.channel.logo, title = game.program.title, detail = "$time · ${game.channel.name}", onClick = onClick,
        modifier = Modifier.width(280.dp), contain = picture == null, progress = progress, badge = game.league?.shortName, placeholder = game.channel.name
    )
}

/** A reminder that's due, and the one-time offer to turn Live TV on; the reminder also over the player. */
@Composable
fun LiveTvPrompts(state: AppState) {
    val live = state.liveTv
    live.dueReminder?.let { reminder ->
        NoticeLayer(
            Alignment.TopEnd,
            name = tr("%1\$s has started", reminder.title) + ", " + reminder.channelName,
            onDismiss = { live.reminderDone(reminder) },
            margin = 24.dp
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(14.dp)).background(FetchPalette.SurfaceRaised).padding(20.dp)
            ) {
                Text(tr("%1\$s has started", reminder.title), color = FetchPalette.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(reminder.channelName, color = FetchPalette.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("Watch now", onClick = {
                        live.reminderDone(reminder)
                        state.playChannel(reminder.channel, live.liveNowLineup(reminder.channel))
                    })
                    SecondaryButton("Dismiss", onClick = { live.reminderDone(reminder) })
                }
            }
        }
    }
    if (state.playerSession != null) return
    live.offerFor?.let { addon ->
        AlertDialog(
            onDismissRequest = { live.answerOffer(false) },
            containerColor = FetchPalette.SurfaceRaised,
            title = { Text(tr("Turn on Live TV?"), color = FetchPalette.TextPrimary) },
            text = {
                Text(
                    tr("%1\$s has live channels. Live TV adds them to the sidebar with a guide, and shows live sports on Home when the guide lists any.", addon),
                    color = FetchPalette.TextSecondary
                )
            },
            confirmButton = { PrimaryButton("Turn on Live TV", icon = null, onClick = { live.answerOffer(true) }) },
            dismissButton = { SecondaryButton("Not now", onClick = { live.answerOffer(false) }) }
        )
    }
}

/** Settings › Live TV. */
@Composable
internal fun LiveTvSettingsPage(state: AppState) {
    val prefs = state.settings.layout.liveTv
    fun edit(change: (LiveTvPrefs) -> LiveTvPrefs) = state.updateSettings { s -> s.copy(layout = s.layout.copy(liveTv = change(s.layout.liveTv))) }
    PageHeader("Live TV", "Your channels, their guide, and the games you follow.")
    if (!state.liveTvAllowed) {
        Text(tr("Live channels carry no age ratings, so a profile with limits doesn't have Live TV."), color = FetchPalette.TextMuted)
        return
    }
    SettingsSection(null) {
        SettingsToggle(
            "Live TV",
            if (state.liveTv.available) "Show Live TV in the sidebar, with a guide to your live channels."
            else "Shows in the sidebar once you add a live TV addon, or connect a Jellyfin, Emby or Plex server with Live TV.",
            checked = prefs.isEnabled
        ) { on -> edit { it.copy(enabled = on) } }
        SettingsToggle(
            "Start on the last channel", "Live TV opens playing what you watched last. Back goes to the guide.",
            checked = prefs.startOnLastChannel == true
        ) { on -> edit { it.copy(startOnLastChannel = on) } }
        TextRow(
            "Favourite teams", tr("Their games come first on Home.") + " " + tr("Separate teams with commas, spelled as your guide shows them."),
            value = prefs.teams.orEmpty()
        ) { typed -> edit { it.copy(teams = typed.trim()) } }
    }
    SettingsSection("XMLTV guide") {
        val addons = state.liveTv.repository.addonSources().map { it.addon }.distinctBy { it.baseUrl }
        if (addons.isEmpty()) SettingsRow(tr("None of your addons has live channels."))
        addons.forEach { addon ->
            var invalid by remember(addon.baseUrl) { mutableStateOf(false) }
            TextRow(
                addon.displayName,
                if (invalid) tr("Enter an http:// or https:// address.") else tr("A guide for %1\$s’s channels, matched by tvg-id or channel name.", addon.displayName),
                value = prefs.xmltvUrls.orEmpty()[addon.baseUrl].orEmpty(), width = SettingsFieldWidth.Wide, isError = invalid, showSaved = false
            ) { typed ->
                invalid = typed.isNotBlank() && !LiveTvPrefs.isValidGuideUrl(typed)
                if (!invalid) state.liveTv.setGuide(addon.baseUrl, typed)
            }
        }
    }
}
