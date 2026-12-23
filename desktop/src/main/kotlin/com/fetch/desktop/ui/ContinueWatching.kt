package com.fetch.desktop.ui

import androidx.compose.ui.semantics.Role
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toJavaLocalDate
import com.fetch.desktop.i18n.tr
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.episodeTag
import com.fetch.tv.data.history.remainingLabel

/** What a Continue Watching card does when picked. */
class ContinueWatchingActions(
    val onPlay: (ProgressEntry) -> Unit,
    val onDetails: (ProgressEntry) -> Unit,
    val onStartOver: (ProgressEntry) -> Unit,
    val onRemove: (ProgressEntry) -> Unit,
    /** "Add to queue" / "Remove from queue", as on TV; null leaves it out. */
    val onToggleQueue: ((ProgressEntry) -> Unit)? = null,
    val isQueued: (ProgressEntry) -> Boolean = { false },
    /** "Shuffle": a random episode of the show instead (Layout › Shuffle, shows only). */
    val onShuffle: ((ProgressEntry) -> Unit)? = null
)

/** The 0–1 progress through [entry]; 0 for a Next Up card. */
fun ProgressEntry.fraction(): Float = when {
    upNext -> 0f
    durationMs > 0 -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    else -> ((remotePercent ?: 0f) / 100f).coerceIn(0f, 1f)
}

/**
 * A Next Up card's badge, as on TV: "Airs Fri, Nov 7" (or Today, Tomorrow) before the episode
 * airs, "New episode" for one that aired in the last week, else "Next Up".
 */
fun ProgressEntry.nextUpBadge(today: java.time.LocalDate = java.time.LocalDate.now()): String {
    val date = com.fetch.tv.data.history.WatchHistory.airDateOf(this)?.toJavaLocalDate() ?: return "Next Up"
    return when {
        date.isAfter(today.plusDays(1)) -> "Airs " + date.format(
            java.time.format.DateTimeFormatter.ofPattern(if (date.year == today.year) "EEE, MMM d" else "MMM d, yyyy")
        )
        date == today.plusDays(1) -> "Airs tomorrow"
        date == today -> "New today"
        !date.isBefore(today.minusDays(7)) -> "New episode"
        else -> "Next Up"
    }
}

/** "Resume S2 E5", "Resume", or "Play S2 E6" for a Next Up card, as on the TV hero. */
fun ProgressEntry.playLabel(): String {
    val tag = episodeTag(season, episode)
    return when {
        upNext -> listOfNotNull("Play", tag).joinToString(" ")
        else -> listOfNotNull("Resume", tag).joinToString(" ")
    }
}

/**
 * The TV app's Continue Watching row: landscape cards with the time left, a progress bar in the
 * accent and the episode under the title. Clicking resumes; right-click, the Menu key or
 * Shift+F10 offers the TV long-press options, and the × on hover removes. A card [isReady] picks gets the ready dot:
 * it will start at once.
 */
@Composable
fun ContinueWatchingRow(
    entries: List<ProgressEntry>,
    actions: ContinueWatchingActions,
    onHover: (ProgressEntry) -> Unit,
    title: String = tr("Continue Watching"),
    isReady: (ProgressEntry) -> Boolean = { false },
    /** What each card's corner says instead of its time left or Next Up. */
    badge: ((ProgressEntry) -> String?)? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = FetchPalette.TextPrimary,
            modifier = Modifier.padding(horizontal = PageGutter)
        )
        HoverPagedRow { state ->
            LazyRow(
                state = state,
                contentPadding = PaddingValues(horizontal = PageGutter, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.arrowKeyRow()
            ) {
                items(entries, key = { it.contentId }) { entry ->
                    ContinueCard(entry, actions, onHover, ready = isReady(entry), badge = badge?.invoke(entry))
                }
            }
        }
    }
}

@Composable
internal fun ContinueCard(
    entry: ProgressEntry,
    actions: ContinueWatchingActions,
    onHover: (ProgressEntry) -> Unit,
    ready: Boolean = false,
    badge: String? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    // Keyboard focus lifts the card as the pointer does; the ring shows only from the keyboard.
    val focused by interaction.collectIsFocusedAsState()
    val keyFocused = focused && KeyboardFocus.visible
    val lifted = hovered || keyFocused
    if (lifted) LaunchedEffect(entry.contentId) { onHover(entry) }
    val scale by animateFloatAsState(if (lifted && !FetchPalette.ReduceMotion) 1.04f else 1f, tween(160))
    val shape = RoundedCornerShape(12.dp)
    // Layout › Continue Watching: card shape, episode stills, blurred Next Up (see ContinueWatchingStyle).
    val style = LocalContinueWatchingStyle.current
    LaunchedEffect(entry.contentId, entry.videoId, style.episodeThumbnails) { style.requestArt(entry) }
    val wide = style.card == com.fetch.tv.domain.model.ContinueWatchingCardStyle.WIDE

    ActionsMenuArea(items = {
        buildList {
            val upcoming = com.fetch.tv.data.history.WatchHistory.isUpcoming(entry, java.time.LocalDate.now().toKotlinLocalDate())
            if (!upcoming) add(ContextMenuItem(entry.playLabel()) { actions.onPlay(entry) })
            add(ContextMenuItem(tr("Go to details")) { actions.onDetails(entry) })
            if (!entry.upNext) add(ContextMenuItem(tr("Start from beginning")) { actions.onStartOver(entry) })
            actions.onToggleQueue?.takeIf { !upcoming }?.let { toggle ->
                add(ContextMenuItem(if (actions.isQueued(entry)) tr("Remove from queue") else tr("Add to queue")) { toggle(entry) })
            }
            if (entry.season != null) actions.onShuffle?.let { shuffle -> add(ContextMenuItem(tr("Shuffle episodes")) { shuffle(entry) }) }
            add(RemovingMenuItem(tr("Remove")) { actions.onRemove(entry) })
        }
    }) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .width(style.width)
                .remembersFocus()
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, role = Role.Button) { actions.onPlay(entry) }
                .pointerHoverIcon(PointerIcon.Hand)
        ) {
            Box(
                Modifier
                    .size(style.width, style.height)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(shape)
                    .background(FetchPalette.SurfaceRaised)
                    .then(if (hovered && !keyFocused) Modifier.border(3.dp, Color.White, shape) else Modifier)
                    .fetchFocusRing(keyFocused, shape)
            ) {
                ArtPlaceholder(entry.name)
                val cornerText = badge ?: if (entry.upNext) entry.nextUpBadge() else remainingLabel(entry)
                val (art, isStill) = style.imageFor(entry)
                if (art != null) {
                    AsyncImage(
                        model = art,
                        // The words over and under the picture too, which a description silences.
                        contentDescription = listOfNotNull(style.nameFor(entry), episodeTag(entry.season, entry.episode), entry.episodeTitle, cornerText)
                            .filter { it.isNotBlank() }.joinToString(", "),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                            .then(if (style.blurred(entry, isStill)) Modifier.blur(18.dp) else Modifier)
                    )
                }
                // Darken the bottom so the progress bar reads on any artwork.
                Box(
                    Modifier.fillMaxWidth().height(70.dp).align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                )
                if (cornerText != null) {
                    Text(
                        cornerText,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                // The ready dot, as on TV: a stream is already found, so this starts at once. The
                // remove button takes its corner on hover.
                if (ready && !hovered) {
                    Box(
                        Modifier.align(Alignment.TopStart).padding(10.dp).size(12.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(ReadyDotColor)
                    )
                }
                if (hovered) {
                    CircleIconButton(
                        FetchIcons.Close,
                        "Remove from Continue Watching",
                        onClick = { actions.onRemove(entry) },
                        size = 30.dp,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    )
                }
                if (wide) {
                    Column(Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = if (entry.upNext) 12.dp else 24.dp)) {
                        Text(style.nameFor(entry), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val line = listOfNotNull(episodeTag(entry.season, entry.episode), entry.episodeTitle).joinToString(" · ")
                        if (line.isNotEmpty()) Text(line, color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!entry.upNext) {
                    ProgressBar(
                        entry.fraction(),
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
            }
            if (!wide) CardLabels(entry, style.nameFor(entry))
        }
    }
}

/** "Aired today", "Aired yesterday" or "Aired Monday", as the TV's New episodes cards say it. */
internal fun ProgressEntry.airedBadge(today: java.time.LocalDate = java.time.LocalDate.now()): String? =
    when (val day = com.fetch.tv.data.history.NewEpisodes.airDay(airDate, today.toKotlinLocalDate())) {
        null -> null
        com.fetch.tv.data.history.NewEpisodes.AirDay.Today -> tr("Aired today")
        com.fetch.tv.data.history.NewEpisodes.AirDay.Yesterday -> tr("Aired yesterday")
        is com.fetch.tv.data.history.NewEpisodes.AirDay.Weekday ->
            tr("Aired %1\$s", java.time.DayOfWeek.valueOf(day.day.name).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()))
    }

@Composable
private fun CardLabels(entry: ProgressEntry, name: String) {
    Text(
        name,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 6.dp)
    )
    val subtitle = listOfNotNull(episodeTag(entry.season, entry.episode), entry.episodeTitle).joinToString(" · ")
    Text(
        subtitle.ifEmpty { "Movie" },
        style = MaterialTheme.typography.bodySmall,
        color = FetchPalette.TextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** A thin accent bar over a dim track. */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.28f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(FetchPalette.Accent))
    }
}

/** The TV's ready dot colour (`FetchContentColors.readyDot`). */
private val ReadyDotColor = Color(0xFF34D399)
