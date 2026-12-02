@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.compose.ui.draw.clip
import com.fetch.tv.ui.components.rememberSkeletonShimmer
import com.fetch.tv.ui.components.skeletonShimmer
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.ui.theme.FetchTheme

/** What a [SettingsPage] shows below its header. */
internal sealed interface SettingsPageState {
    data object Content : SettingsPageState
    /** Rows are on their way: placeholder rows, so the page keeps its shape. */
    data object Loading : SettingsPageState
    /** Nothing to list: [message] in place of the rows. */
    data class Empty(val message: String) : SettingsPageState
}

/**
 * The frame every Settings page uses (#896): a pinned header (breadcrumb, title, one-line subtitle),
 * then the page's rows in one scrolling list with scroll indicators. [initialFocusRequester] goes on
 * the list, so asking it for focus lands on the first row. [pinnedContent] sits between the header
 * and the list and does not scroll. Pages with many rows, or rows a search
 * result has to page through to, use [SettingsLazyPage] instead.
 */
@Composable
internal fun SettingsPage(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    initialFocusRequester: FocusRequester? = null,
    state: SettingsPageState = SettingsPageState.Content,
    pinnedContent: (@Composable ColumnScope.() -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit
) {
    SettingsPageFrame(title = title, subtitle = subtitle, modifier = modifier, pinnedContent = pinnedContent) {
        when (state) {
            SettingsPageState.Loading -> SettingsPageLoading()
            is SettingsPageState.Empty -> SettingsPageEmpty(state.message, initialFocusRequester)
            SettingsPageState.Content -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        // Not a focus target itself: asking it for focus lands on its first row.
                        .then(if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier)
                        .verticalScroll(scrollState)
                        .padding(bottom = FetchTheme.spacing.xxl),
                    verticalArrangement = Arrangement.spacedBy(SettingsPageItemSpacing),
                    content = content
                )
                SettingsVerticalScrollIndicators(state = scrollState)
            }
        }
    }
}

/**
 * [SettingsPage] for a long page: the rows are a lazy list, and a search result whose row is
 * further down pages through to it ([SettingsRowTargetScroller]).
 */
@Composable
internal fun SettingsLazyPage(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    initialFocusRequester: FocusRequester? = null,
    state: SettingsPageState = SettingsPageState.Content,
    listState: LazyListState = rememberLazyListState(),
    /** For the list itself, such as a test tag. */
    listModifier: Modifier = Modifier,
    pinnedContent: (@Composable ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    SettingsPageFrame(title = title, subtitle = subtitle, modifier = modifier, pinnedContent = pinnedContent) {
        when (state) {
            SettingsPageState.Loading -> SettingsPageLoading()
            is SettingsPageState.Empty -> SettingsPageEmpty(state.message, initialFocusRequester)
            SettingsPageState.Content -> {
                SettingsRowTargetScroller(listState)
                LazyColumn(
                    state = listState,
                    modifier = listModifier
                        .fillMaxSize()
                        .then(if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier),
                    contentPadding = PaddingValues(bottom = FetchTheme.spacing.xxl),
                    verticalArrangement = Arrangement.spacedBy(SettingsPageItemSpacing),
                    content = content
                )
                SettingsVerticalScrollIndicators(state = listState)
            }
        }
    }
}

@Composable
private fun SettingsPageFrame(
    title: String,
    subtitle: String?,
    modifier: Modifier,
    pinnedContent: (@Composable ColumnScope.() -> Unit)?,
    body: @Composable BoxScope.() -> Unit
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        SettingsPageHeader(title = title, subtitle = subtitle)
        // Stays put while the rows scroll, such as Search's query field.
        pinnedContent?.invoke(this)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            content = body
        )
    }
}

/**
 * A page's pinned header. Below the rail's own pages it starts with where the page sits, as
 * "Layout › Detail page", from [LocalSettingsBreadcrumb].
 */
@Composable
internal fun SettingsPageHeader(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier
) {
    SettingsPageTitleTarget(title)
    SettingsPreviewHeaderReport(title, subtitle)
    val crumbs = LocalSettingsBreadcrumb.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        if (crumbs.isNotEmpty()) {
            Text(
                text = crumbs.joinToString(separator = SETTINGS_BREADCRUMB_SEPARATOR),
                style = MaterialTheme.typography.labelLarge,
                color = FetchTheme.colors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = FetchTheme.colors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SettingsPageLoading() {
    // The app's skeleton shimmer, as on the Settings skeleton (#897); still under Reduce motion.
    val shimmer = rememberSkeletonShimmer()
    val shape = RoundedCornerShape(SettingsPillRadius)
    Column(verticalArrangement = Arrangement.spacedBy(SettingsPageItemSpacing)) {
        repeat(SETTINGS_PAGE_PLACEHOLDER_ROWS) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(SettingsRowMinHeight)
                    .clip(shape)
                    .skeletonShimmer(shimmer)
            )
        }
    }
}

@Composable
private fun SettingsPageEmpty(message: String, initialFocusRequester: FocusRequester?) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodyLarge,
        color = FetchTheme.colors.TextSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsRowContentInset, vertical = FetchTheme.spacing.lg)
            // Focusable when the page is to be entered, so an empty page still holds focus (and
            // with it, Back) rather than leaving nothing in the pane to land on.
            .then(
                if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester).focusable()
                } else {
                    Modifier
                }
            )
    )
}

/** The one gap between a page's groups and rows, on every page. */
internal val SettingsPageItemSpacing get() = FetchTheme.spacing.md

internal const val SETTINGS_BREADCRUMB_SEPARATOR = " › "
private const val SETTINGS_PAGE_PLACEHOLDER_ROWS = 5
