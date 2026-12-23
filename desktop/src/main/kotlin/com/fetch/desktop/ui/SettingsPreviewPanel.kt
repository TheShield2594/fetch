package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.PlayerSettings
import com.fetch.desktop.i18n.tr
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.settings.SettingsPlatform
import com.fetch.tv.domain.settings.SettingsPreviewDefault
import com.fetch.tv.domain.settings.SettingsPreviewSource
import com.fetch.tv.domain.settings.SettingsPreviews
import com.fetch.tv.domain.settings.SettingsRowPreview

/*
 * The preview panel beside the desktop's Settings page (#898), as on the TV: the row under the
 * pointer or with keyboard focus in full, its default and whether it was changed, a live sample
 * on the pages that have one, and the page's own line when no row is active. The rows and their
 * defaults come from the shared catalogue ([SettingsPreviews]); the drawing is the desktop's own.
 */

/** The row the panel shows and the page's header, reported by [SettingsRow] and [PageHeader]. */
internal class SettingsPreviewState {
    var row: Pair<Any, SettingsPreviewSource>? by mutableStateOf(null)
        private set
    var header: Triple<Any, String, String?>? by mutableStateOf(null)
        private set

    fun report(owner: Any, source: SettingsPreviewSource) {
        if (row?.first !== owner || row?.second != source) row = owner to source
    }

    fun clear(owner: Any) {
        if (row?.first === owner) row = null
    }

    fun reportHeader(owner: Any, title: String, subtitle: String?) {
        if (header?.first !== owner || header?.second != title || header?.third != subtitle) header = Triple(owner, title, subtitle)
    }

    fun clearHeader(owner: Any) {
        if (header?.first === owner) header = null
    }
}

/** The panel rows report to; null outside Settings. */
internal val LocalSettingsPreview = staticCompositionLocalOf<SettingsPreviewState?> { null }

/** The panel is beside the page, so rows keep their description to one line. */
internal val LocalSettingsPreviewShown = staticCompositionLocalOf { false }

/** A row reports itself while [active] (hovered, or holding keyboard focus). */
@Composable
internal fun SettingsPreviewReport(title: String, description: String?, checked: Boolean?, active: Boolean) {
    val state = LocalSettingsPreview.current ?: return
    val owner = remember { Any() }
    val source = SettingsPreviewSource(tr(title), description?.let { tr(it) }, checked = checked)
    val latest by rememberUpdatedState(source)
    LaunchedEffect(active, source) { if (active) state.report(owner, latest) else state.clear(owner) }
    DisposableEffect(state) { onDispose { state.clear(owner) } }
}

/** A page header tells the panel which page is showing, for the line it shows with no row active. */
@Composable
internal fun SettingsPreviewHeaderReport(title: String, subtitle: String?) {
    val state = LocalSettingsPreview.current ?: return
    val owner = remember { Any() }
    LaunchedEffect(title, subtitle) { state.reportHeader(owner, tr(title), subtitle?.let { tr(it) }) }
    DisposableEffect(state) { onDispose { state.clearHeader(owner) } }
}

/** Lines a row's description gets: one beside the panel, [otherwise] without it. */
@Composable
internal fun settingsDescriptionMaxLines(otherwise: Int = 3): Int = if (LocalSettingsPreviewShown.current) 1 else otherwise

/**
 * [content] with the panel beside it, a third of the width, when the pane is wide enough; the
 * page alone otherwise. [content] stays in place either way.
 */
@Composable
internal fun SettingsPreviewLayout(
    state: AppState,
    page: SettingsPage,
    content: @Composable () -> Unit
) {
    val preview = remember { SettingsPreviewState() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val show = maxWidth >= PreviewMinPaneWidth.withText()
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(2f).fillMaxHeight()) {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalSettingsPreview provides preview,
                    LocalSettingsPreviewShown provides show
                ) { content() }
            }
            if (show) {
                SettingsPreviewPanel(
                    state = state,
                    page = page,
                    preview = preview,
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(top = 40.dp, bottom = 24.dp, end = 24.dp)
                )
            }
        }
    }
}

/** What the panel shows for [source] on [page]: its default and changed state from the settings. */
internal fun desktopRowPreview(source: SettingsPreviewSource, page: SettingsPage, state: com.fetch.desktop.data.DesktopSettings): SettingsRowPreview {
    val key = SettingsPreviews.keyOf(SettingsPlatform.DESKTOP, page.id, source.title) { k ->
        desktopSettingsTitles[k]?.let { tr(it) }
    }
    val change = key?.let { desktopSettingsChanges[it] }
    val tracked = change != null
    val changed = change != null && change(state) != change(defaultDesktopSettings)
    return SettingsPreviews.row(source, tracked, changed)
}

private val defaultDesktopSettings by lazy { com.fetch.desktop.data.DesktopSettings() }

@Composable
private fun SettingsPreviewPanel(state: AppState, page: SettingsPage, preview: SettingsPreviewState, modifier: Modifier) {
    val row = preview.row?.second
    Column(
        modifier = modifier
            // A picture of the setting, not more controls: Tab and the arrows stay in the page.
            .focusProperties { canFocus = false }
            .clip(RoundedCornerShape(14.dp))
            .background(FetchPalette.Surface)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (row == null) {
            Text(preview.header?.second ?: tr(page.label), style = MaterialTheme.typography.headlineSmall, color = FetchPalette.TextPrimary)
            preview.header?.third?.let { Text(it, color = FetchPalette.TextSecondary) }
            DesktopPreviewSample(state, page)
        } else {
            DesktopPreviewSample(state, page)
            val shown = desktopRowPreview(row, page, state.settings)
            Text(shown.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = FetchPalette.TextPrimary)
            // The whole description, however short the row cuts it.
            shown.description?.let { Text(it, color = FetchPalette.TextSecondary) }
            when (val default = shown.default) {
                is SettingsPreviewDefault.Switch -> Text(tr("Default (%1\$s)", tr(if (default.on) "On" else "Off")), color = FetchPalette.TextMuted, fontSize = 13.sp)
                is SettingsPreviewDefault.Value -> Text(tr("Default (%1\$s)", default.text), color = FetchPalette.TextMuted, fontSize = 13.sp)
                null -> Unit
            }
            if (shown.changed) Text(tr("Changed from default"), color = FetchPalette.AccentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The live sample for [page], drawn from the current settings, so it follows each change. */
@Composable
private fun DesktopPreviewSample(state: AppState, page: SettingsPage) {
    when (page) {
        SettingsPage.SUBTITLES -> SubtitleSample(state.settings.player)
        SettingsPage.LAYOUT -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // The app's own card, in the card style the Layout settings make (LocalCardStyle).
            PosterCard(SampleTitle, onClick = {}, showLabels = state.settings.showPosterLabels)
        }
        SettingsPage.APPEARANCE -> ThemeSample()
        else -> Unit
    }
}

/** A frame of dark picture with a subtitle line in the size, weight, colours and position set. */
@Composable
private fun SubtitleSample(player: PlayerSettings) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF4D4D4D), Color(0xFF0D0D0D))))
    ) {
        // mpv sizes subtitles to the window; the frame is a fraction of a 1080p one.
        val scale = maxHeight.value / SampleWindowHeight
        val size = (SampleSubtitleSize * player.subtitleScale * scale).sp
        val color = parseHexColor(player.subtitleColor)
        val outline = parseHexColor(player.subtitleOutlineColor)
        // --sub-pos: 100 is the bottom of the picture; lower moves the line up.
        val fromBottom = maxHeight * ((100 - player.subtitlePosition).coerceIn(0, 100) / 100f) + maxHeight * 0.05f
        Text(
            tr("Sample subtitle line"),
            color = color,
            style = TextStyle(
                fontSize = size,
                fontWeight = if (player.subtitleBold) FontWeight.Bold else FontWeight.Normal,
                shadow = if (player.subtitleOutline && !player.subtitleBackground) Shadow(outline, blurRadius = 4f) else null
            ),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = fromBottom)
                .then(if (player.subtitleBackground) Modifier.background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp) else Modifier)
        )
    }
}

/** A small Home in the current theme: background, text, accent and the focus ring. */
@Composable
private fun ThemeSample() {
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(FetchPalette.Background).border(1.dp, FetchPalette.Outline, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(SampleTitle.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = FetchPalette.TextPrimary)
        Text(SampleDetails + tr("Drama"), fontSize = 12.sp, color = FetchPalette.TextSecondary)
        Text(
            tr("Play"),
            color = FetchPalette.OnAccent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(FetchPalette.Accent).padding(horizontal = 14.dp, vertical = 6.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) { index ->
                Box(
                    Modifier.weight(1f).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(FetchPalette.SurfaceHigh)
                        .then(if (index == 1) Modifier.border(2.dp, FetchPalette.FocusRing, RoundedCornerShape(6.dp)) else Modifier)
                )
            }
        }
    }
}

private val PreviewMinPaneWidth = 900.dp
private const val SampleDetails = "2024 · "
private const val SampleWindowHeight = 1080f
private const val SampleSubtitleSize = 55.0

private val SampleTitle = MetaPreview(
    id = "settings-sample",
    type = ContentType.SERIES,
    name = "Northbound",
    poster = null,
    posterShape = PosterShape.POSTER,
    background = null,
    logo = null,
    description = null,
    releaseInfo = "2024",
    imdbRating = 7.8f,
    genres = listOf("Drama")
)
