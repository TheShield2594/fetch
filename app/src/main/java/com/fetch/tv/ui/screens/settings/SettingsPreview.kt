@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.annotation.RawRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.domain.settings.SettingsPreviewDefault
import com.fetch.tv.domain.settings.SettingsPreviewSource
import com.fetch.tv.domain.settings.SettingsPreviews
import com.fetch.tv.domain.settings.SettingsRowPreview
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.rememberRawSvgPainter

/*
 * The preview panel beside the Settings list (#898): what the focused row does, in full, with its
 * default, whether the profile changed it, and for the visual settings a live sample. With focus on
 * the rail it is the page's hero instead.
 *
 * Rows report themselves: the shared row components call [settingsPreviewSource] with their title,
 * subtitle and value, so pages need nothing of their own. A page that has a sample wraps the rows
 * it applies to in [SettingsPreviewSample].
 */

/** A sample for the rows inside one [SettingsPreviewSample], kept current as their values change. */
@Stable
internal class SettingsPreviewSampleSlot {
    var content: (@Composable () -> Unit)? by mutableStateOf(null)
}

/** What the focused row reported: [owner] tells one row's reports from another's. */
@Immutable
internal data class SettingsPreviewFocus(
    val owner: Any,
    val source: SettingsPreviewSource,
    /** The page the row is on, for its default and whether it changed. */
    val page: SettingsCategory?,
    val sample: SettingsPreviewSampleSlot? = null
)

/** The header of the page showing, for the hero with focus on the rail. */
@Immutable
internal data class SettingsPreviewHeader(val owner: Any, val title: String, val subtitle: String?)

@Stable
internal class SettingsPreviewState {
    /** The panel is on screen: rows keep their subtitle to one line, the panel has the rest. */
    var panelVisible: Boolean by mutableStateOf(false)

    var focused: SettingsPreviewFocus? by mutableStateOf(null)
        private set

    var header: SettingsPreviewHeader? by mutableStateOf(null)
        private set

    fun report(focus: SettingsPreviewFocus) {
        if (focused != focus) focused = focus
    }

    /** A focused row's value or text changed: the panel follows it. Others are ignored. */
    fun update(focus: SettingsPreviewFocus) {
        if (focused?.owner === focus.owner && focused != focus) focused = focus
    }

    fun clear(owner: Any) {
        if (focused?.owner === owner) focused = null
    }

    fun reportHeader(header: SettingsPreviewHeader) {
        if (this.header != header) this.header = header
    }

    fun clearHeader(owner: Any) {
        if (header?.owner === owner) header = null
    }
}

/** The panel rows report to; null where Settings shows none (dialogs, other screens). */
internal val LocalSettingsPreview = compositionLocalOf<SettingsPreviewState?> { null }

/** The page whose rows are composed below, as Settings knows it. */
internal val LocalSettingsPreviewPage = compositionLocalOf<SettingsCategory?> { null }

internal val LocalSettingsPreviewSample = compositionLocalOf<SettingsPreviewSampleSlot?> { null }

/**
 * Gives the rows in [content] a live [sample] in the panel: the sample is composed again as the
 * values it reads change, so the panel shows a change as soon as it is made.
 */
@Composable
internal fun SettingsPreviewSample(
    sample: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    val slot = remember { SettingsPreviewSampleSlot() }
    SideEffect { slot.content = sample }
    androidx.compose.runtime.CompositionLocalProvider(LocalSettingsPreviewSample provides slot, content = content)
}

/**
 * Reports this row to the preview panel while it, or a control inside it, has focus. Keeps the
 * panel current while it does, so a value changed in place shows at once.
 */
@Composable
internal fun Modifier.settingsPreviewSource(
    title: String,
    description: String?,
    value: String? = null,
    checked: Boolean? = null
): Modifier {
    val state = LocalSettingsPreview.current ?: return this
    val page = LocalSettingsPreviewPage.current
    val sample = LocalSettingsPreviewSample.current
    val owner = remember { Any() }
    val focus = SettingsPreviewFocus(owner, SettingsPreviewSource(title, description, value, checked), page, sample)
    val latest by rememberUpdatedState(focus)
    SideEffect { state.update(focus) }
    DisposableEffect(state, owner) {
        onDispose { state.clear(owner) }
    }
    return onFocusChanged { if (it.hasFocus) state.report(latest) else state.clear(owner) }
}

/** Tells the panel which page is showing, for its hero. Called by [SettingsPageHeader]. */
@Composable
internal fun SettingsPreviewHeaderReport(title: String, subtitle: String?) {
    val state = LocalSettingsPreview.current ?: return
    val owner = remember { Any() }
    val header = SettingsPreviewHeader(owner, title, subtitle)
    SideEffect { state.reportHeader(header) }
    DisposableEffect(state, owner) {
        onDispose { state.clearHeader(owner) }
    }
}

/**
 * Lines a row's subtitle gets: one while the panel shows it in full beside the list, [otherwise]
 * when the pane is too narrow for the panel, so nothing is lost there.
 */
@Composable
internal fun settingsRowSubtitleMaxLines(otherwise: Int = SETTINGS_ROW_SUBTITLE_MAX_LINES): Int =
    if (LocalSettingsPreview.current?.panelVisible == true) 1 else otherwise

internal const val SETTINGS_ROW_SUBTITLE_MAX_LINES = 3

/** What the panel shows. */
internal sealed interface SettingsPreviewContent {
    /** Focus is on the rail, or on nothing that reports itself: the page's hero. */
    data class Page(val title: String, val line: String?) : SettingsPreviewContent

    data class Row(
        val preview: SettingsRowPreview,
        val sample: SettingsPreviewSampleSlot?,
        val owner: Any
    ) : SettingsPreviewContent
}

/**
 * The panel's content: the focused row while the pane has focus and a row reported itself,
 * otherwise the page's hero, named by its header or else by its rail entry ([entryTitle]).
 * [tracked] and [changed] say, for a page and a row title, whether the profile's settings compare
 * the row with its default and whether it differs.
 */
internal fun settingsPreviewContent(
    paneFocused: Boolean,
    focus: SettingsPreviewFocus?,
    header: SettingsPreviewHeader?,
    entryTitle: String,
    tracked: (SettingsCategory?, String) -> Boolean,
    changed: (SettingsCategory?, String) -> Boolean
): SettingsPreviewContent {
    if (!paneFocused || focus == null) {
        return SettingsPreviewContent.Page(header?.title ?: entryTitle, header?.subtitle?.takeIf { it.isNotBlank() })
    }
    val title = focus.source.title
    return SettingsPreviewContent.Row(
        preview = SettingsPreviews.row(focus.source, tracked(focus.page, title), changed(focus.page, title)),
        sample = focus.sample,
        owner = focus.owner
    )
}

/** Each page's row titles among [keys], in the language showing. */
@Composable
private fun rememberTitlesByPage(keys: Set<SettingsSearchKey>): Map<SettingsCategory, Set<String>> {
    val resources = LocalResources.current
    return remember(keys, resources) {
        keys.groupBy({ it.category }, { resources.getString(it.title) }).mapValues { it.value.toSet() }
    }
}

/**
 * The list beside the panel: [content] takes two thirds of the pane and the panel the rest, or the
 * whole pane when it is too narrow for both. [content] stays in one place either way, so the page
 * keeps its state if the width changes.
 */
@Composable
internal fun SettingsPreviewLayout(
    state: SettingsPreviewState,
    panel: @Composable (Modifier) -> Unit,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val show = maxWidth >= FetchTheme.sizes.settings.previewMinPaneWidth
        SideEffect { state.panelVisible = show }
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
        ) {
            Box(
                Modifier
                    .weight(SETTINGS_PREVIEW_LIST_WEIGHT)
                    .fillMaxHeight()
            ) { content() }
            if (show) panel(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/**
 * The panel itself. It never takes focus: the D-pad stays in the list, and the samples' cards are
 * pictures here, not controls.
 */
@Composable
internal fun SettingsPreviewPanel(
    state: SettingsPreviewState,
    paneFocused: Boolean,
    entryTitle: String,
    entryIcon: ImageVector?,
    @RawRes entryRawIcon: Int?,
    tracked: Set<SettingsSearchKey>,
    changed: Set<SettingsSearchKey>,
    modifier: Modifier = Modifier
) {
    val trackedTitles = rememberTitlesByPage(tracked)
    val changedTitles = rememberTitlesByPage(changed)
    val content = settingsPreviewContent(
        paneFocused = paneFocused,
        focus = state.focused,
        header = state.header,
        entryTitle = entryTitle,
        tracked = { page, title -> page != null && title in trackedTitles[page].orEmpty() },
        changed = { page, title -> page != null && title in changedTitles[page].orEmpty() }
    )
    val fullMotion = FetchTheme.fullMotion
    val duration = FetchMotion.tokens.durations.fast
    Box(
        modifier = modifier
            .testTag(SETTINGS_PREVIEW_PANEL_TAG)
            .focusProperties { onEnter = { cancelFocusChange() } }
            .focusGroup()
            .clip(RoundedCornerShape(FetchTheme.radii.md))
            .background(FetchTheme.colors.BackgroundElevated)
    ) {
        AnimatedContent(
            targetState = content,
            contentKey = { if (it is SettingsPreviewContent.Row) it.owner else it },
            // A short fade from one row to the next; none under Reduce motion.
            transitionSpec = {
                if (fullMotion) {
                    fadeIn(tween(duration)) togetherWith fadeOut(tween(duration))
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
            label = "settingsPreview",
            modifier = Modifier.fillMaxSize()
        ) { shown ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(FetchTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
            ) {
                when (shown) {
                    is SettingsPreviewContent.Page -> SettingsPreviewHero(shown, entryIcon, entryRawIcon)
                    is SettingsPreviewContent.Row -> SettingsPreviewRow(shown)
                }
            }
        }
    }
}

@Composable
private fun SettingsPreviewHero(page: SettingsPreviewContent.Page, icon: ImageVector?, @RawRes rawIcon: Int?) {
    val size = FetchTheme.sizes.settings.previewHeroIcon
    if (rawIcon != null) {
        Image(
            painter = rememberRawSvgPainter(rawIcon, size),
            contentDescription = null,
            modifier = Modifier.size(size),
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.tint(FetchTheme.colors.AccentText)
        )
    } else if (icon != null) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = FetchTheme.colors.AccentText,
            modifier = Modifier.size(size)
        )
    }
    Text(
        text = page.title,
        style = MaterialTheme.typography.headlineSmall,
        color = FetchTheme.colors.TextPrimary
    )
    page.line?.let { line ->
        Text(
            text = line,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.TextSecondary
        )
    }
}

@Composable
private fun SettingsPreviewRow(row: SettingsPreviewContent.Row) {
    row.sample?.content?.let { sample ->
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { sample() }
    }
    val preview = row.preview
    Text(
        text = preview.title,
        style = MaterialTheme.typography.titleLarge,
        color = FetchTheme.colors.TextPrimary
    )
    preview.description?.let { description ->
        // No line cap: this is where a row's whole explanation is read (#898).
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.TextSecondary
        )
    }
    settingsPreviewDefaultText(preview.default)?.let { default ->
        Text(
            text = default,
            style = MaterialTheme.typography.labelLarge,
            color = FetchTheme.colors.TextTertiary
        )
    }
    if (preview.changed) {
        Text(
            text = stringResource(R.string.settings_search_changed_only),
            style = MaterialTheme.typography.labelLarge,
            color = FetchTheme.colors.AccentText
        )
    }
}

@Composable
private fun settingsPreviewDefaultText(default: SettingsPreviewDefault?): String? = when (default) {
    null -> null
    is SettingsPreviewDefault.Switch -> stringResource(
        R.string.advanced_introdb_server_default,
        stringResource(if (default.on) R.string.layout_summary_on else R.string.layout_summary_off)
    )
    is SettingsPreviewDefault.Value -> stringResource(R.string.advanced_introdb_server_default, default.text)
}

/** The list's share of the pane beside the panel's one: two thirds to one. */
private const val SETTINGS_PREVIEW_LIST_WEIGHT = 2f

internal const val SETTINGS_PREVIEW_PANEL_TAG = "settings_preview_panel"
