package com.fetch.desktop.ui

import androidx.compose.ui.semantics.Role
import com.fetch.desktop.i18n.tr
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.PlayerPanel
import com.fetch.desktop.PlayerSession
import com.fetch.tv.data.history.episodeTag
import com.fetch.desktop.player.embedded.MpvTrack
import com.fetch.desktop.playback.PlayerPanelRules
import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.core.streams.ranking.StreamLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * "You're watching": title, episode, synopsis and cast, as on TV. Shown while [visible]: paused
 * with the controls hidden, which they are after a few seconds paused without the pointer moving.
 */
@Composable
internal fun PauseOverlay(session: PlayerSession, visible: Boolean) {
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.85f), Color.Black.copy(alpha = 0.3f), Color.Transparent))
            )
        ) {
            val target = session.target
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 64.dp).widthIn(max = 620.dp)
            ) {
                Text(tr("YOU'RE WATCHING"), style = OverlineStyle, color = FetchPalette.TextMuted)
                Text(target?.name ?: session.title, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                target?.video?.let { v ->
                    Text(
                        listOfNotNull(episodeTag(v.season, v.episode), v.title.takeIf { it.isNotBlank() }).joinToString(" · "),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                session.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = FetchPalette.TextSecondary, fontSize = 16.sp, lineHeight = 24.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
                session.cast.takeIf { it.isNotEmpty() }?.let { cast ->
                    Text(
                        "${tr("Cast")}: ${cast.take(PAUSE_OVERLAY_CAST).joinToString(", ")}",
                        color = FetchPalette.TextMuted,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(tr("Paused"), color = FetchPalette.TextMuted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** How many cast names the pause overlay lists. */
private const val PAUSE_OVERLAY_CAST = 6

/** The playing file's details from mpv, as the TV's stream info overlay shows them. Toggled with I. */
@Composable
internal fun StreamInfoOverlay(session: PlayerSession, modifier: Modifier = Modifier, footer: @Composable () -> Unit = {}) {
    val mpv = session.mpv
    val lines by produceState(emptyList<Pair<String, String>>(), session) {
        while (true) {
            // About twenty libmpv reads a second: off the UI thread.
            value = withContext(Dispatchers.IO) { streamInfo(session) }
            delay(1_000)
        }
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .widthIn(max = 460.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.78f))
            .padding(18.dp)
    ) {
        Text(tr("Stream info"), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        lines.forEach { (k, v) ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(k, color = FetchPalette.TextMuted, fontSize = 13.sp, modifier = Modifier.width(110.dp))
                Text(v, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        @Suppress("UNUSED_EXPRESSION") mpv.position
        footer()
    }
}

private fun streamInfo(session: PlayerSession): List<Pair<String, String>> {
    val mpv = session.mpv
    fun p(name: String) = mpv.property(name)
    fun kbps(raw: String?) = raw?.toDoubleOrNull()?.takeIf { it > 0 }?.let { "%.1f Mb/s".format(Locale.ROOT, it / 1_000_000) }
    val width = p("video-params/w")
    val height = p("video-params/h")
    return listOfNotNull(
        session.stream?.addonName?.takeIf { it.isNotBlank() }?.let { "Source" to it },
        (session.stream?.behaviorHints?.filename ?: p("filename"))?.let { "File" to it },
        p("file-format")?.let { "Container" to it },
        p("video-codec")?.let { "Video" to it },
        if (width != null && height != null) "Resolution" to "${width}×$height" else null,
        p("container-fps")?.toDoubleOrNull()?.let { "Frame rate" to "%.3f fps".format(Locale.ROOT, it) },
        listOfNotNull(p("video-params/gamma"), p("video-params/primaries")).takeIf { it.isNotEmpty() }?.let { "Color" to it.joinToString(" · ") },
        kbps(p("video-bitrate"))?.let { "Video bitrate" to it },
        p("hwdec-current")?.let { "Decoder" to if (it == "no") "Software" else "Hardware ($it)" },
        p("audio-codec-name")?.let { "Audio" to it },
        listOfNotNull(p("audio-params/hr-channels") ?: p("audio-params/channels"), p("audio-params/samplerate")?.let { "$it Hz" })
            .takeIf { it.isNotEmpty() }?.let { "Channels" to it.joinToString(" · ") },
        kbps(p("audio-bitrate"))?.let { "Audio bitrate" to it },
        p("demuxer-cache-duration")?.toDoubleOrNull()?.let { "Buffered" to "%.0f s".format(Locale.ROOT, it) },
        p("frame-drop-count")?.takeIf { it != "0" }?.let { "Dropped frames" to it }
    )
}

/** The Up Next card near the end of an episode: a countdown with Play now and Cancel. */
@Composable
internal fun UpNextCard(
    session: PlayerSession,
    seconds: Int,
    onPlay: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    status: String? = null,
    /** Autoplay starts it by itself; otherwise the card only offers it (#764). */
    countsDown: Boolean = true
) {
    val next = session.nextEpisode ?: return
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .width(380.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(FetchPalette.Surface.copy(alpha = 0.95f))
            .border(1.dp, FetchPalette.SurfaceHigh, RoundedCornerShape(14.dp))
            .padding(20.dp)
    ) {
        // While autoplay finds and starts it: "Finding a source…", "Starting in 3". Without
        // autoplay nothing counts down: it's just the next episode, there to play.
        val overline = when {
            status != null -> status
            countsDown -> "UP NEXT IN $seconds S"
            else -> tr("Next Episode")
        }
        Text(overline.uppercase(), style = OverlineStyle, color = FetchPalette.AccentText)
        Text(
            listOfNotNull(episodeTag(next.season, next.episode), next.title.takeIf { it.isNotBlank() }).joinToString(" · "),
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Play now", onClick = onPlay)
            SecondaryButton(if (countsDown) "Cancel" else "Close", onClick = onCancel)
        }
    }
}

/** "Are you still watching?" after several episodes in a row. */
@Composable
internal fun StillWatchingOverlay(label: String, onContinue: () -> Unit, onStop: () -> Unit) {
    val upNext = tr("Up next: %1\$s", label)
    Announce("${tr("Are you still watching?")} $upNext")
    PanelLayer(onDismiss = onStop) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(tr("Are you still watching?"), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Text(upNext, color = FetchPalette.TextSecondary, fontSize = 17.sp)
                // The first has the keyboard: Enter keeps watching, Escape stops, as the sleep timer's.
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryButton("Keep watching", onClick = onContinue)
                    SecondaryButton("Stop", onClick = onStop)
                }
            }
        }
    }
}

/** The right-hand panel for Audio, Subtitles, Sources and Episodes, as in the TV player. */
@Composable
internal fun PlayerSidePanel(state: AppState, session: PlayerSession, panel: PlayerPanel, modifier: Modifier = Modifier) {
    LaunchedEffect(panel) {
        when (panel) {
            PlayerPanel.SOURCES -> state.loadPlayerSources()
            PlayerPanel.SUBTITLES -> state.loadAddonSubtitles()
            else -> Unit
        }
    }
    val listState = rememberLazyListState()
    Column(
        modifier
            .width(440.dp)
            .fillMaxHeight()
            .background(FetchPalette.Background.copy(alpha = 0.96f))
            .playerPanel()
            .padding(top = 24.dp, start = 24.dp, end = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp, bottom = 12.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                items(PlayerPanel.entries.filter { panelAvailable(state, session, it) }) { p ->
                    PanelTab(tr(p.label), selected = p == panel) { session.panel = p }
                }
            }
            CircleIconButton(FetchIcons.Close, "Close", onClick = { session.panel = null }, size = 40.dp)
        }
        // The audio outputs and the one in use, read once per opening of the Audio panel.
        val outputs = remember(panel) {
            if (panel == PlayerPanel.AUDIO) com.fetch.desktop.player.AudioDevices.parse(session.mpv.property("audio-device-list")) else emptyList()
        }
        var output by remember(panel) { mutableStateOf(if (panel == PlayerPanel.AUDIO) session.mpv.property("audio-device") ?: "auto" else "auto") }
        // The Episodes panel's season (#764): the playing episode's when it opens.
        val allEpisodes = session.target?.episodes.orEmpty().filter { it.season != null }
        var episodeSeason by remember(panel, session.target?.video?.id) {
            mutableStateOf(PlayerPanelRules.startSeason(allEpisodes, session.target?.video))
        }
        // The Sources panel's addon chip (#764); null is All.
        var sourceAddon by remember(panel) { mutableStateOf<String?>(null) }
        ScrollbarBox(listState, Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(end = 14.dp, bottom = 24.dp)
            ) {
                when (panel) {
                    PlayerPanel.AUDIO -> {
                        item { DelayRow(tr("Audio delay"), session.mpv.audioDelay, step = 0.05, onChange = session.mpv::changeAudioDelay) }
                        audioPanelExtraItems(state, session)
                        item { PanelHeading(tr("Tracks")) }
                        items(session.mpv.tracks.filter { it.type == "audio" }) { t ->
                            PanelRow(t.label, detail = trackDetail(t), selected = t.selected) { state.trackMemory.pickAudio(session, t) }
                        }
                        // Where the sound goes (#763): mpv's outputs, read when the panel opens.
                        if (outputs.size > 1) {
                            item { PanelHeading(tr("Output")) }
                            items(outputs, key = { it.name }) { device ->
                                PanelRow(
                                    if (device.name == "auto") tr("System default") else device.description,
                                    selected = device.name == output
                                ) {
                                    session.mpv.setProperty("audio-device", device.name)
                                    output = device.name
                                }
                            }
                        }
                    }
                    // Grouped and filtered as on TV (PlayerExtrasUi.kt).
                    PlayerPanel.SUBTITLES -> subtitlePanelItems(state, session)
                    PlayerPanel.SOURCES -> {
                        if (session.sourcesLoading) item { LoadingRow(tr("Asking your addons…")) }
                        // One chip per addon, as the TV's sources panel (#764).
                        val addons = PlayerPanelRules.addons(session.sources)
                        if (addons.isNotEmpty()) {
                            item(key = "addon-chips") {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                                    item { PanelTab(tr("All"), selected = sourceAddon == null) { sourceAddon = null } }
                                    items(addons) { addon -> PanelTab(addon, selected = sourceAddon == addon) { sourceAddon = addon } }
                                }
                            }
                        }
                        items(PlayerPanelRules.filter(session.sources, sourceAddon), key = { it.stream.stableKey(it.originalIndex) }) { ranked ->
                            val playing = session.stream?.let { it.url == ranked.stream.url && it.addonName == ranked.stream.addonName } == true
                            val spec = SpecLine.of(labels = ranked.descriptor.summaryLabels(), isCached = ranked.descriptor.isDebridCached, cachedLabel = "Cached")?.text
                            // Why Best match passed it over, as the TV says it.
                            val excluded = PlayerPanelRules.exclusionLabel(ranked.exclusion, ranked.descriptor)
                                ?.let { tr("Not auto-played: %1\$s", it) }
                            PanelRow(
                                title = ranked.stream.addonName.ifBlank { "Source" } + (if (playing) " · Playing" else ""),
                                // The reason before the filename, which is what gets cut short when it runs long.
                                detail = listOfNotNull(spec, excluded, ranked.stream.behaviorHints?.filename ?: ranked.stream.title).joinToString("\n"),
                                selected = playing
                            ) { if (!playing) state.switchSource(ranked) }
                        }
                    }
                    PlayerPanel.CHANNELS -> channelPanelItems(state, session)
                    PlayerPanel.EPISODES -> {
                        val target = session.target
                        val seasons = PlayerPanelRules.seasons(allEpisodes)
                        // A season picker over the list (#764), when there is more than one.
                        if (seasons.size > 1) {
                            item(key = "season-chips") {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                                    items(seasons) { season ->
                                        PanelTab(
                                            if (season == 0) tr("Specials") else tr("Season %1\$s", season),
                                            selected = season == episodeSeason
                                        ) { episodeSeason = season }
                                    }
                                }
                            }
                        }
                        items(PlayerPanelRules.episodesIn(allEpisodes, episodeSeason), key = { it.id }) { ep ->
                            val current = ep.id == target?.video?.id
                            val resume = if (current) null else state.resumeEntry(ep.id)
                            val fraction = resume?.let { PlayerPanelRules.progressFraction(it.positionMs, it.durationMs) }
                            PanelRow(
                                title = listOfNotNull(episodeTag(ep.season, ep.episode), ep.title.takeIf { it.isNotBlank() }).joinToString(" · "),
                                detail = when {
                                    current -> "Playing"
                                    state.isWatched(ep.id) -> "Watched"
                                    resume != null && fraction != null ->
                                        tr("%1\$s min left", PlayerPanelRules.minutesLeft(resume.positionMs, resume.durationMs))
                                    else -> ep.overview?.take(90)
                                },
                                selected = current,
                                progress = fraction
                            ) { if (!current) state.playEpisodeInPlayer(ep) }
                        }
                    }
                }
            }
        }
    }
}

private fun trackDetail(t: MpvTrack): String? = listOfNotNull("Forced".takeIf { t.forced }, "Default".takeIf { t.isDefault }).joinToString(" · ").ifEmpty { null }

/** "English" for "en" or "eng"; the code itself when it's not a language Fetch knows. */
internal fun languageName(code: String): String = StreamLanguage.fromCode(code)?.label ?: code.uppercase()

@Composable
private fun PanelTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Text(
        label,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) Color.Black else Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.1f))
            .fetchFocusRing(interaction, RoundedCornerShape(50))
            .choice(selected, Role.Tab)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, role = Role.Tab, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    )
}

@Composable
internal fun PanelHeading(text: String) {
    Text(text.uppercase(), style = OverlineStyle, color = FetchPalette.TextMuted, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp, start = 4.dp))
}

@Composable
internal fun LoadingRow(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
        Text(text, color = FetchPalette.TextSecondary)
    }
}

@Composable
internal fun PanelRow(
    title: String,
    detail: String? = null,
    /** Whether it is the one in use; null for a row that does something instead of being picked. */
    selected: Boolean?,
    /** A saved position, 0–1, drawn as a bar under the text (the Episodes panel, #764). */
    progress: Float? = null,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    selected == true -> FetchPalette.Accent.copy(alpha = 0.18f)
                    hovered -> Color.White.copy(alpha = 0.08f)
                    else -> Color.Transparent
                }
            )
            .fetchFocusRing(interaction)
            .hoverable(interaction)
            .choice(selected)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = Color.White, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            detail?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = FetchPalette.TextMuted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            progress?.let { fraction ->
                Box(
                    Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp)
                        .clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.18f))
                ) {
                    Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(FetchPalette.Accent))
                }
            }
        }
        if (selected == true) Icon(FetchIcons.Check, contentDescription = null, tint = FetchPalette.Accent, modifier = Modifier.size(20.dp))
    }
}

/** − value + for a delay in seconds, with a reset. */
@Composable
internal fun DelayRow(label: String, seconds: Double, step: Double, onChange: (Double) -> Unit) {
    Column(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        AnnounceChanges("%+.2f s".format(Locale.ROOT, seconds))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("−", modifier = Modifier.named("${tr("Less")}, $label"), onClick = { onChange(seconds - step) })
            Text(
                "%+.2f s".format(Locale.ROOT, seconds),
                color = Color.White,
                fontSize = 16.sp,
                modifier = Modifier.width(80.dp)
            )
            SecondaryButton("+", modifier = Modifier.named("${tr("More")}, $label"), onClick = { onChange(seconds + step) })
            if (seconds != 0.0) SecondaryButton("Reset", onClick = { onChange(0.0) })
        }
    }
}
