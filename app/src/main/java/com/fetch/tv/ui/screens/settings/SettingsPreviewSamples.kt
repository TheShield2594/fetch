@file:OptIn(ExperimentalTvMaterial3Api::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.ui.components.ContentCard
import com.fetch.tv.ui.components.ContinueWatchingCard
import com.fetch.tv.ui.components.FetchButton
import com.fetch.tv.ui.components.FetchButtonStyle
import com.fetch.tv.ui.components.LocalAlwaysBackdropWithLogo
import com.fetch.tv.ui.components.LocalLandscapePosterMode
import com.fetch.tv.ui.components.PosterCardStyle
import com.fetch.tv.ui.screens.home.ContinueWatchingItem
import com.fetch.tv.ui.screens.home.HomeUiState
import com.fetch.tv.ui.screens.home.rememberModernHomeLayout
import com.fetch.tv.ui.screens.player.applyFetchSubtitleStyle
import com.fetch.tv.ui.screens.player.systemCaptionStyleApplies
import com.fetch.tv.ui.theme.FetchPrimitives
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.cardCornerRadius

/*
 * The live samples in the Settings preview panel (#898). Each is drawn by the app's own components
 * fed plain data, as the README screenshots are, so a sample can't drift from what it stands for:
 * the player's subtitle view, Home's card sizes, the poster and Continue Watching cards, and the
 * theme's own colours and type.
 */

/**
 * A frame of video-dark picture with a subtitle line on it, drawn by the player's own subtitle view
 * in the style the profile has set: size, position, bold, colours and outline.
 */
@Composable
internal fun SubtitleStyleSample(style: SubtitleStyleSettings) {
    val context = LocalContext.current
    val sampleLine = stringResource(R.string.sub_color_preview_sample)
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val useSystemStyle = systemCaptionStyleApplies(context, style)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(SAMPLE_FRAME_ASPECT)
            .clip(RoundedCornerShape(FetchTheme.radii.sm))
            // Video, not the app: the same dark whatever the theme, as in the player.
            .background(Brush.verticalGradient(listOf(FetchPrimitives.neutral700, FetchPrimitives.neutral950)))
    ) {
        // The player sizes subtitles for the whole screen; the frame is a fraction of it.
        val scale = if (screenWidth > 0) maxWidth.value / screenWidth else 1f
        AndroidView(
            factory = { SubtitleView(it) },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                view.setCues(listOf(Cue.Builder().setText(sampleLine).build()))
                view.applyFetchSubtitleStyle(
                    subtitleStyle = style,
                    useSystemStyle = useSystemStyle,
                    isAss = false,
                    liftPx = 0f,
                    textSizeScale = scale
                )
            }
        )
    }
}

/**
 * A card as Home shows it with the poster settings: portrait, or landscape with "Landscape
 * posters" on, at the chosen width and corners, with or without its label.
 */
@Composable
internal fun PosterCardSample(
    widthDp: Int,
    heightDp: Int,
    cornerRadiusDp: Int,
    showLabels: Boolean,
    landscape: Boolean,
    alwaysShowClearlogo: Boolean
) {
    val layout = rememberModernHomeLayout(
        HomeUiState(
            posterCardWidthDp = widthDp,
            posterCardHeightDp = heightDp,
            modernLandscapePostersEnabled = landscape
        )
    )
    val radius = cardCornerRadius(cornerRadiusDp)
    FitWidth(
        width = if (landscape) layout.landscapeCatalogCardWidth else layout.portraitCatalogCardWidth,
        height = if (landscape) layout.landscapeCatalogCardHeight else layout.portraitCatalogCardHeight
    ) { width, height ->
        // ContentCard lays a landscape card out from the style's height (its long side).
        val style = PosterCardStyle(
            width = width,
            height = if (landscape) width else height,
            cornerRadius = radius
        )
        CompositionLocalProvider(
            LocalLandscapePosterMode provides landscape,
            LocalAlwaysBackdropWithLogo provides alwaysShowClearlogo
        ) {
            ContentCard(
                item = sampleTitle,
                posterCardStyle = style,
                showLabels = showLabels,
                modifier = Modifier.width(width)
            )
        }
    }
}

/** [PosterCardSample] with the Layout page's poster settings. */
@Composable
internal fun PosterCardSample(uiState: LayoutSettingsUiState) {
    PosterCardSample(
        widthDp = uiState.posterCardWidthDp,
        heightDp = uiState.posterCardHeightDp,
        cornerRadiusDp = uiState.posterCardCornerRadiusDp,
        showLabels = uiState.posterLabelsEnabled,
        landscape = uiState.modernLandscapePostersEnabled,
        alwaysShowClearlogo = uiState.alwaysShowLandscapeClearlogo
    )
}

/** A Continue Watching card in the chosen style, at Home's size for it. */
@Composable
internal fun ContinueWatchingCardSample(
    cardStyle: ContinueWatchingCardStyle,
    widthDp: Int,
    heightDp: Int,
    cornerRadiusDp: Int,
    useEpisodeThumbnails: Boolean
) {
    val layout = rememberModernHomeLayout(
        HomeUiState(
            posterCardWidthDp = widthDp,
            posterCardHeightDp = heightDp,
            continueWatchingCardStyle = cardStyle
        )
    )
    FitWidth(width = layout.continueWatchingCardWidth, height = layout.continueWatchingCardHeight) { width, height ->
        ContinueWatchingCard(
            item = sampleContinueWatching,
            onClick = {},
            onLongPress = {},
            cardWidth = width,
            imageHeight = height,
            useEpisodeThumbnails = useEpisodeThumbnails,
            cardStyle = cardStyle,
            cornerRadius = cardCornerRadius(cornerRadiusDp)
        )
    }
}

/**
 * A small Home in the app's current look: its background (black with AMOLED), text in the chosen
 * font and contrast, the accent on a button and the focus ring on a card. The theme is applied as
 * it is picked, so this follows each change.
 */
@Composable
internal fun ThemeSample() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(FetchTheme.radii.sm))
            .background(FetchTheme.colors.Background)
            .border(FetchTheme.strokes.hairline, FetchTheme.colors.Border, RoundedCornerShape(FetchTheme.radii.sm))
            .padding(FetchTheme.spacing.md),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        Text(
            text = SAMPLE_TITLE,
            style = MaterialTheme.typography.titleLarge,
            color = FetchTheme.colors.TextPrimary
        )
        Text(
            text = SAMPLE_DETAILS,
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.TextSecondary
        )
        FetchButton(onClick = {}, style = FetchButtonStyle.Primary) {
            Text(text = stringResource(R.string.hero_play))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            repeat(SAMPLE_THEME_CARDS) { index ->
                val shape = RoundedCornerShape(FetchTheme.radii.sm)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .aspectRatio(PosterShape.POSTER.aspectRatio())
                        .clip(shape)
                        .background(FetchTheme.colors.BackgroundCard)
                        .then(
                            // The middle card wears the focus ring, as a focused card does.
                            if (index == 1) Modifier.border(FetchTheme.focusRing.border(), shape) else Modifier
                        )
                )
            }
        }
    }
}

/**
 * Lays [content] out at [width] by [height], shrunk to the panel's width when wider, so a big card
 * setting still fits whole.
 */
@Composable
private fun FitWidth(width: Dp, height: Dp, content: @Composable (Dp, Dp) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val fit = if (width > maxWidth && width.value > 0f) maxWidth / width else 1f
        Box(modifier = Modifier.width(width * fit)) {
            content(width * fit, height * fit)
        }
    }
}

private const val SAMPLE_TITLE = "Northbound"
private const val SAMPLE_DETAILS = "2024 · Drama"
private const val SAMPLE_FRAME_ASPECT = 16f / 9f
private const val SAMPLE_THEME_CARDS = 3

/** A title with no artwork: the cards draw their own placeholder, in the theme's colours. */
private val sampleTitle = MetaPreview(
    id = "settings-sample",
    type = ContentType.SERIES,
    name = SAMPLE_TITLE,
    poster = null,
    posterShape = PosterShape.POSTER,
    background = null,
    logo = null,
    description = null,
    releaseInfo = "2024",
    imdbRating = 7.8f,
    genres = listOf("Drama")
)

private val sampleContinueWatching = ContinueWatchingItem.InProgress(
    progress = WatchProgress(
        contentId = "settings-sample",
        contentType = "series",
        name = SAMPLE_TITLE,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "settings-sample:2:5",
        season = 2,
        episode = 5,
        episodeTitle = null,
        position = 24 * 60_000L,
        duration = 52 * 60_000L,
        lastWatched = 0L
    )
)
