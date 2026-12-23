package com.fetch.tv.ui.components.hero

import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.ui.components.SpecStrip
import com.fetch.tv.ui.components.offersPlayLaunchOrigin
import com.fetch.tv.ui.theme.FetchMotion

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.fetch.tv.ui.util.LocalRecompositionHighlighterEnabled
import com.fetch.tv.ui.util.contentTextDirection
import com.fetch.tv.ui.util.recompositionHighlighter
import com.fetch.tv.R
import kotlinx.coroutines.delay
import com.fetch.tv.ui.components.ImdbRatingSourceLabel
import com.fetch.tv.ui.components.LocalWallClock
import com.fetch.tv.ui.components.TrailerPlayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration

private data class ModernHeroSecondaryMeta(
    val highlightText: String?,
    val ageRating: String?,
    val status: String?,
    val details: List<String>
)

@Composable
internal fun ModernHeroMediaLayer(
    /** The backdrop to move to. HeroPresenter holds it during scroll, a held D-pad and enrichment. */
    heroBackdrop: () -> String?,
    shouldPlayHeroTrailer: () -> Boolean,
    heroTrailerFirstFrameRendered: () -> Boolean,
    heroTrailerUrl: () -> String?,
    heroTrailerAudioUrl: () -> String?,
    heroTrailerPlaybackKey: () -> String?,
    muted: () -> Boolean,
    onTrailerEnded: () -> Unit,
    onFirstFrameRendered: () -> Unit,
    modifier: Modifier,
    requestWidthPx: Int,
    requestHeightPx: Int,
    onBackdropDisplayed: (String) -> Unit = {},
    /** Backdrops shown whole, to the side, rather than cropped to fill: logos, not pictures. */
    showBackdropWhole: (String) -> Boolean = { false },
    /** What shows before the first backdrop loads: Home passes the last one shown anywhere. */
    initialBackdrop: String? = null,
    /** How far the trailer is zoomed to hide letterboxing; Home's own value. */
    trailerOverscanZoom: Float = 1f,
    /** Moves between backdrops at once, without the crossfade (reduced motion, low RAM). */
    snapBackdrops: Boolean = !FetchTheme.fullMotion
) {
    val shouldPlay by remember { derivedStateOf { shouldPlayHeroTrailer() } }
    val trailerRendered by remember { derivedStateOf { heroTrailerFirstFrameRendered() } }
    val transitionProgressState = animateFloatAsState(
        targetValue = if (shouldPlay && trailerRendered) 1f else 0f,
        animationSpec = tween(durationMillis = FetchMotion.tokens.durations.slow),
        label = "heroBackdropTrailerCrossfadeProgress"
    )
    val localContext = LocalContext.current

    // The backdrop the hero is moving to, resolved upstream by HeroPresenter (resolveHeroScene
    // holds it while the rows scroll, the D-pad is held or enrichment is pending).
    // Read through the latest provider: a caller passing a plain value (the browse band) hands in
    // a new lambda each time, and a remembered first one would pin the first title's art.
    val latestHeroBackdrop by rememberUpdatedState(heroBackdrop)
    val targetBackdrop by remember { derivedStateOf { latestHeroBackdrop() } }
    // The backdrop on screen. It moves to the target (and the crossfade starts) only once the
    // target has loaded, so the old backdrop holds instead of fading onto the plain background
    // while the network catches up (TheShield2594/fetch#804). It starts on the last backdrop
    // shown anywhere, for a seamless return from Details.
    var displayedBackdrop by remember { mutableStateOf(initialBackdrop ?: heroBackdrop()) }
    LaunchedEffect(targetBackdrop, requestWidthPx, requestHeightPx) {
        val target = targetBackdrop ?: return@LaunchedEffect
        if (target == displayedBackdrop) return@LaunchedEffect
        if (displayedBackdrop != null) {
            // Same request the AsyncImage below makes, so it lands in its memory-cache entry.
            // A failure switches anyway: holding the old title's art would be wrong too.
            localContext.imageLoader.execute(
                heroBackdropRequest(localContext, target, requestWidthPx, requestHeightPx)
            )
        }
        displayedBackdrop = target
    }
    val imageModel = remember(
        localContext,
        displayedBackdrop,
        requestWidthPx,
        requestHeightPx
    ) {
        displayedBackdrop?.let { heroBackdropRequest(localContext, it, requestWidthPx, requestHeightPx) }
    }
    // Tell the owner what is on screen: Home keeps HeroBackdropState in sync for navigation
    // transitions, and its presenter's holds keep the backdrop that is on screen.
    LaunchedEffect(displayedBackdrop) {
        displayedBackdrop?.let(onBackdropDisplayed)
    }

    // A slow, eased blend so moving between titles feels like a cut in a film, not a flicker.
    // It only starts once focus settles (the URL is frozen upstream during fast moves), and is
    // skipped entirely when motion is reduced (also the low-RAM path).
    val backdropCrossfadeSpec: FiniteAnimationSpec<Float> =
        if (!snapBackdrops) {
            tween(FetchMotion.tokens.durations.backdropCrossfade, easing = FetchMotion.tokens.easings.out)
        } else {
            snap()
        }

    Box(modifier = modifier) {
        androidx.compose.animation.Crossfade(
            targetState = imageModel,
            animationSpec = backdropCrossfadeSpec,
            label = "heroBackdropCrossfade"
        ) { model ->
            val whole = (model?.data as? String)?.let(showBackdropWhole) == true
            AsyncImage(
                model = model,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (whole) {
                            Modifier.wrapContentSize(HERO_WHOLE_BACKDROP_ALIGNMENT).fillMaxSize(HERO_WHOLE_BACKDROP_FRACTION)
                        } else {
                            Modifier
                        }
                    )
                    // A single image draw, so modulating alpha looks the same as an offscreen
                    // layer without allocating a full-screen buffer for each crossfading backdrop.
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = 1f - transitionProgressState.value
                    },
                contentScale = if (whole) ContentScale.Fit else ContentScale.Crop,
                alignment = if (whole) Alignment.Center else HERO_BACKDROP_CROP_ALIGNMENT
            )
        }
        if (shouldPlay) {
            val onTrailerPreviewFailed = com.fetch.tv.ui.components.LocalTrailerPreviewFailed.current
            val trailerUrlVal = heroTrailerUrl()
            val playbackKeyVal = heroTrailerPlaybackKey()
            val audioUrlVal = heroTrailerAudioUrl()
            val mutedVal = muted()
            key(playbackKeyVal ?: trailerUrlVal) {
                TrailerPlayer(
                    trailerUrl = trailerUrlVal,
                    trailerAudioUrl = audioUrlVal,
                    isPlaying = true,
                    onEnded = onTrailerEnded,
                    // A link that fails to play ends the trailer: the backdrop shows again
                    // instead of a black hero (#745), and the link is dropped (#955).
                    onError = {
                        trailerUrlVal?.let(onTrailerPreviewFailed)
                        onTrailerEnded()
                    },
                    onFirstFrameRendered = onFirstFrameRendered,
                    muted = mutedVal,
                    cropToFill = com.fetch.tv.ui.components.LocalTrailerCropToFill.current,
                    overscanZoom = trailerOverscanZoom,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = transitionProgressState.value
                        }
                )
            }
        }
    }
}

@Composable
internal fun ModernHeroGradientLayer(
    bgColor: Color,
    isFullScreen: () -> Boolean,
    isTrailerPlayingFullScreen: () -> Boolean = { false },
    modifier: Modifier
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier = modifier
            // Alpha is only ever 0 or 1 here, so the overlapping gradients need no offscreen buffer.
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.ModulateAlpha
                alpha = if (isTrailerPlayingFullScreen()) 0f else 1f
            }
            .drawWithCache {
                val fullScreen = isFullScreen()
                val horizontalFadeEndX = size.width * if (fullScreen) 0.65f else 0.45f
                val colorStops = if (fullScreen) {
                    arrayOf(
                        0.0f to bgColor,
                        0.22f to bgColor.copy(alpha = 0.90f),
                        0.46f to bgColor.copy(alpha = 0.80f),
                        0.76f to bgColor.copy(alpha = 0.42f),
                        1.0f to Color.Transparent
                    )
                } else {
                    arrayOf(
                        0.0f to bgColor,
                        0.22f to bgColor.copy(alpha = 0.86f),
                        0.46f to bgColor.copy(alpha = 0.56f),
                        0.76f to bgColor.copy(alpha = 0.16f),
                        1.0f to Color.Transparent
                    )
                }
                val horizontalGradient = if (isRtl) {
                    Brush.horizontalGradient(
                        colorStops = colorStops,
                        startX = size.width,
                        endX = size.width - horizontalFadeEndX
                    )
                } else {
                    Brush.horizontalGradient(
                        colorStops = colorStops,
                        startX = 0f,
                        endX = horizontalFadeEndX
                    )
                }

                val bottomStripStartY = size.height * if (fullScreen) 0.64f else 0.82f
                val verticalGradient = Brush.verticalGradient(
                    colorStops = if (fullScreen) {
                        arrayOf(
                            0.0f to Color.Transparent,
                            0.30f to bgColor.copy(alpha = 0.35f),
                            0.60f to bgColor.copy(alpha = 0.75f),
                            1.0f to bgColor
                        )
                    } else {
                        arrayOf(
                            0.0f to Color.Transparent,
                            0.40f to bgColor.copy(alpha = 0.25f),
                            0.75f to bgColor.copy(alpha = 0.65f),
                            1.0f to bgColor
                        )
                    },
                    startY = bottomStripStartY,
                    endY = size.height
                )

                onDrawBehind {
                    // 1. Horizontal fade (reversed in RTL)
                    val rectLeft = if (isRtl) size.width - horizontalFadeEndX else 0f
                    drawRect(
                        brush = horizontalGradient,
                        topLeft = Offset(rectLeft, 0f),
                        size = Size(horizontalFadeEndX, size.height)
                    )

                    // 2. Bottom vertical strip
                    drawRect(
                        brush = verticalGradient,
                        topLeft = Offset(0f, bottomStripStartY),
                        size = Size(size.width, size.height - bottomStripStartY)
                    )
                }
            }
    )
}

@Composable
internal fun HeroTitleBlock(
    previewProvider: () -> HeroPreview?,
    modifier: Modifier = Modifier,
    bestMatchFor: (String) -> com.fetch.tv.data.local.CachedBestMatch? = { null },
    portraitMode: Boolean,
    showImdbRatings: Boolean,
    mdbListShowOnHero: Boolean = false,
    mdbListRatingOrder: List<String> = com.fetch.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER,
    trailerPlaying: () -> Boolean = { false },
    /** A smaller logo and a one-line description, for when the rows below take more of the screen. */
    compact: Boolean = false,
    /** Play/Pause on a catalog card starts it, so the hero names a cached pick (#812). */
    catalogQuickPlay: Boolean = false,
    /** "Hold OK for options" under a catalog title, for a profile's first few sessions (#812). */
    showHoldHint: Boolean = false,
    /** Lines of synopsis, where the default for [compact] doesn't suit (the browse band shows two). */
    descriptionMaxLines: Int? = null
) {
    // The provider reads hero state that is rewritten on every focus move, often with an equal
    // value. Deriving it recomposes this block only when what it shows actually changes. The
    // provider already keeps the last title while focus passes over a gap (HeroPresenter).
    val latestPreviewProvider = rememberUpdatedState(previewProvider)
    val currentPreview by remember { derivedStateOf { latestPreviewProvider.value() } }

    val displayPreview = currentPreview ?: return

    // A new title fades the old text out, then the new one in, so the block changes with the art
    // instead of cutting in a single frame. Keyed on the title: enrichment filling in the same
    // title's details updates it in place. No slide, and reduced motion swaps at once.
    val textTransition: ContentTransform = if (FetchTheme.fullMotion) {
        val fadeMs = FetchMotion.tokens.durations.quick
        val easing = FetchMotion.tokens.easings.standard
        ContentTransform(
            targetContentEnter = fadeIn(tween(fadeMs, delayMillis = fadeMs, easing = easing)),
            initialContentExit = fadeOut(tween(fadeMs, easing = easing)),
            sizeTransform = null
        )
    } else {
        ContentTransform(
            targetContentEnter = EnterTransition.None,
            initialContentExit = ExitTransition.None,
            sizeTransform = null
        )
    }

    AnimatedContent(
        targetState = displayPreview,
        modifier = modifier,
        transitionSpec = { textTransition },
        contentAlignment = Alignment.BottomStart,
        contentKey = { it.title },
        label = "heroTitleBlockFade"
    ) { preview ->
        Box(contentAlignment = Alignment.BottomStart) {
            HeroTitleContent(
                previewProvider = { preview },
                bestMatchFor = bestMatchFor,
                portraitMode = portraitMode,
                showImdbRatings = showImdbRatings,
                mdbListShowOnHero = mdbListShowOnHero,
                mdbListRatingOrder = mdbListRatingOrder,
                trailerPlaying = trailerPlaying,
                compact = compact,
                catalogQuickPlay = catalogQuickPlay,
                showHoldHint = showHoldHint,
                descriptionMaxLinesOverride = descriptionMaxLines
            )
        }
    }
}

@Composable
private fun HeroTitleContent(
    previewProvider: () -> HeroPreview?,
    bestMatchFor: (String) -> com.fetch.tv.data.local.CachedBestMatch?,
    portraitMode: Boolean,
    showImdbRatings: Boolean,
    mdbListShowOnHero: Boolean = false,
    mdbListRatingOrder: List<String> = com.fetch.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER,
    trailerPlaying: () -> Boolean = { false },
    compact: Boolean = false,
    catalogQuickPlay: Boolean = false,
    showHoldHint: Boolean = false,
    descriptionMaxLinesOverride: Int? = null
) {
    val preview = previewProvider() ?: return
    val highlighterEnabled = LocalRecompositionHighlighterEnabled.current
    val eyebrowText = preview.eyebrowText?.trim()?.takeIf { it.isNotBlank() }
    // The hero keeps little text over the art: two lines of description at most, one when the
    // eyebrow takes a line, and none when Resume is there to be the main thing.
    val descriptionMaxLines = descriptionMaxLinesOverride ?: if (eyebrowText != null || compact) 1 else 2
    val descriptionScale = if (portraitMode) 0.90f else 1f
    val titleScale = if (portraitMode) 0.92f else 1f
    val metaScale = 1f
    val titleSpacing = FetchTheme.spacing.sm * titleScale
    val metaSpacing = FetchTheme.spacing.sm * metaScale
    val imdbMetaSpacing = FetchTheme.spacing.xs * metaScale
    val context = LocalContext.current
    val density = LocalDensity.current
    val headlineLarge = MaterialTheme.typography.headlineLarge
    val labelMedium = MaterialTheme.typography.labelMedium
    val bodyMedium = MaterialTheme.typography.bodyMedium
    val logoHeight = if (compact) HERO_LOGO_COMPACT_HEIGHT else HERO_LOGO_MAX_HEIGHT
    // Decoded at the size it is drawn, so the larger logo stays sharp.
    val logoMaxWidthPx = remember(density) { with(density) { HERO_LOGO_MAX_WIDTH.roundToPx() } }
    val logoHeightPx = remember(density, logoHeight) { with(density) { logoHeight.roundToPx() } }

    val logoModel = remember(context, preview.logo, logoMaxWidthPx, logoHeightPx) {
        preview.logo?.let {
            ImageRequest.Builder(context)
                .data(it)
                .crossfade(true)
                .size(width = logoMaxWidthPx, height = logoHeightPx)
                .build()
        }
    }
    // Same idea as in HeroTitleBlock: only a flip of the result should recompose this content.
    val latestTrailerPlaying = rememberUpdatedState(trailerPlaying)
    val trailerPlayingValue by remember { derivedStateOf { latestTrailerPlaying.value() } }
    val metaAlpha by animateFloatAsState(
        targetValue = if (trailerPlayingValue) 0f else 1f,
        animationSpec = tween(durationMillis = FetchMotion.tokens.durations.slow),
        label = "heroMetaFade"
    )
    // Without a logo the title is set in a medium weight: a title card, not a block headline.
    val scaledTitleStyle = remember(headlineLarge, titleScale) {
        headlineLarge.copy(
            fontWeight = FontWeight.Medium,
            fontSize = headlineLarge.fontSize * titleScale,
            lineHeight = headlineLarge.lineHeight * titleScale
        )
    }
    val scaledDescriptionStyle = remember(bodyMedium, descriptionScale) {
        bodyMedium.copy(
            fontSize = bodyMedium.fontSize * descriptionScale,
            lineHeight = bodyMedium.lineHeight * descriptionScale
        )
    }

    Column(
        modifier = if (highlighterEnabled) Modifier.recompositionHighlighter() else Modifier,
        verticalArrangement = Arrangement.spacedBy(titleSpacing)
    ) {
        eyebrowText?.let { text ->
            val displayLocale = LocalConfiguration.current.locales[0]
            val eyebrowStyle = remember(labelMedium) {
                labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
            }
            Text(
                text = text.uppercase(displayLocale),
                style = eyebrowStyle.copy(textDirection = text.contentTextDirection()),
                color = FetchTheme.colors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { alpha = metaAlpha }
            )
        }

        var logoLoadFailed by remember(preview.logo) { mutableStateOf(false) }
        val showLogo = !preview.logo.isNullOrBlank() && !logoLoadFailed
        if (showLogo) {
            AsyncImage(
                model = logoModel,
                contentDescription = preview.title,
                onError = { logoLoadFailed = true },
                modifier = Modifier
                    .height(logoHeight)
                    .widthIn(min = 100.dp, max = HERO_LOGO_MAX_WIDTH)
                    .fillMaxWidth(),
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart
            )
        } else if (preview.title.isNotBlank()) {
            Text(
                text = preview.title,
                style = scaledTitleStyle,
                color = FetchTheme.colors.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Which episode Resume starts, by name: the meta line below only carries "S2 E5".
        preview.resumeEpisodeTitle
            ?.takeIf { it.isNotBlank() && preview.resumeActionText != null }
            ?.let { episodeTitle ->
                Text(
                    text = episodeTitle,
                    style = MaterialTheme.typography.titleMedium.copy(textDirection = episodeTitle.contentTextDirection()),
                    color = FetchTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = metaAlpha }
                )
            }

        val strStatusEnded = stringResource(if (preview.isSeries) R.string.series_status_ended else R.string.movie_status_ended)
        val strStatusContinuing = stringResource(if (preview.isSeries) R.string.series_status_continuing else R.string.movie_status_continuing)
        val strStatusCurrent = stringResource(if (preview.isSeries) R.string.series_status_current else R.string.movie_status_current)
        val strStatusCancelled = stringResource(if (preview.isSeries) R.string.series_status_cancelled else R.string.movie_status_cancelled)
        val strStatusReleased = stringResource(if (preview.isSeries) R.string.series_status_released else R.string.movie_status_released)
        val strStatusPlanned = stringResource(if (preview.isSeries) R.string.series_status_planned else R.string.movie_status_planned)
        val strStatusRumored = stringResource(if (preview.isSeries) R.string.series_status_rumored else R.string.movie_status_rumored)
        val strStatusInProduction = stringResource(if (preview.isSeries) R.string.series_status_in_production else R.string.movie_status_in_production)
        val strStatusPostProduction = stringResource(if (preview.isSeries) R.string.series_status_post_production else R.string.movie_status_post_production)
        val displayLocale = LocalConfiguration.current.locales[0]
        val secondaryMeta = remember(
            preview.secondaryHighlightText,
            preview.ageRatingText,
            preview.statusText,
            preview.languageText
        ) {
            ModernHeroSecondaryMeta(
                highlightText = preview.secondaryHighlightText?.trim()?.takeIf { it.isNotBlank() },
                ageRating = preview.ageRatingText?.trim()?.takeIf { it.isNotBlank() },
                status = when (preview.statusText?.trim()?.lowercase()) {
                    "ended" -> strStatusEnded.uppercase(displayLocale)
                    "continuing", "returning series" -> strStatusContinuing.uppercase(displayLocale)
                    "current" -> strStatusCurrent.uppercase(displayLocale)
                    "cancelled", "canceled" -> strStatusCancelled.uppercase(displayLocale)
                    "released" -> strStatusReleased.uppercase(displayLocale)
                    "planned" -> strStatusPlanned.uppercase(displayLocale)
                    "rumored" -> strStatusRumored.uppercase(displayLocale)
                    "in production" -> strStatusInProduction.uppercase(displayLocale)
                    "post production" -> strStatusPostProduction.uppercase(displayLocale)
                    else -> preview.statusText?.trim()?.takeIf { it.isNotBlank() }?.uppercase(displayLocale)
                },
                details = buildList {
                    preview.languageText?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
                }
            )
        }

        val secondaryHighlightText = secondaryMeta.highlightText
        val ageRatingBadge = secondaryMeta.ageRating
        val statusBadge = secondaryMeta.status
        val secondaryDetails = secondaryMeta.details
        val hasSecondaryBadge = ageRatingBadge != null || statusBadge != null
        val hasImdbRatingForLayout = !preview.imdbText.isNullOrBlank()
        val hasMdbListRatings = mdbListShowOnHero && preview.mdbListRatings != null && !preview.mdbListRatings.isEmpty()
        // When MDBList ratings are shown, don't reserve space for standalone IMDb badge.
        val reserveImdbInPrimary = !hasMdbListRatings && !preview.isSeries && !hasSecondaryBadge && hasImdbRatingForLayout
        val reserveImdbInPrimaryWithHighlight = reserveImdbInPrimary && secondaryHighlightText == null
        val reserveImdbInSecondary = !hasMdbListRatings && hasImdbRatingForLayout &&
            (preview.isSeries || hasSecondaryBadge || secondaryHighlightText != null)
        val showImdbInPrimaryWithHighlight = showImdbRatings && reserveImdbInPrimaryWithHighlight
        val showImdbInSecondary = showImdbRatings && reserveImdbInSecondary

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = metaAlpha },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(metaSpacing)
        ) {
            // Separate texts with the same dot divider as the trailing meta, so every gap in the
            // line matches (a joined " • " drew a tighter, darker bullet than its neighbours).
            val leadingMeta = remember(preview.contentTypeText, preview.genres, context) {
                buildList {
                    preview.contentTypeText?.takeIf { it.isNotBlank() }?.let(::add)
                    preview.genres.firstOrNull()?.takeIf { it.isNotBlank() }?.let { genre ->
                        add(com.fetch.tv.ui.util.localizedGenreLabel(context, genre))
                    }
                }
            }
            val hasLeadingMeta = leadingMeta.isNotEmpty()

            val runtimeText = preview.runtimeText
            val yearText = preview.yearText
            val hasTrailingMeta = !runtimeText.isNullOrBlank() ||
                !yearText.isNullOrBlank() ||
                reserveImdbInPrimaryWithHighlight

            leadingMeta.forEachIndexed { index, text ->
                if (index > 0) {
                    HeroMetaDivider(metaScale)
                }
                Text(
                    text = text,
                    style = labelMedium,
                    color = FetchTheme.colors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (hasTrailingMeta && index == leadingMeta.lastIndex) {
                        Modifier.weight(1f, fill = false)
                    } else {
                        Modifier
                    }
                )
            }

            if (hasTrailingMeta) {
                if (hasLeadingMeta) {
                    HeroMetaDivider(metaScale)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(metaSpacing)
                ) {
                    if (!runtimeText.isNullOrBlank()) {
                        Text(
                            text = runtimeText,
                            style = labelMedium,
                            color = FetchTheme.colors.TextSecondary,
                            maxLines = 1
                        )
                    }
                    if (!runtimeText.isNullOrBlank() && !yearText.isNullOrBlank()) {
                        HeroMetaDivider(metaScale)
                    }
                    if (!yearText.isNullOrBlank()) {
                        Text(
                            text = yearText,
                            style = labelMedium,
                            color = FetchTheme.colors.TextSecondary,
                            maxLines = 1
                        )
                    }
                    if (reserveImdbInPrimaryWithHighlight) {
                        HeroImdbMeta(
                            imdbText = preview.imdbText.orEmpty(),
                            textStyle = labelMedium,
                            textColor = FetchTheme.colors.TextSecondary,
                            logoSize = FetchTheme.spacing.xl * metaScale,
                            spacing = imdbMetaSpacing,
                            visible = showImdbInPrimaryWithHighlight
                        )
                    }
                }
            }
        }

        if (secondaryHighlightText != null || ageRatingBadge != null || reserveImdbInSecondary || statusBadge != null || secondaryDetails.isNotEmpty() || hasMdbListRatings) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = metaAlpha },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(metaSpacing)
            ) {
                val semiBoldLabelMedium = remember(labelMedium) { labelMedium.copy(fontWeight = FontWeight.SemiBold) }
        secondaryHighlightText?.let { text ->
                    Text(
                        text = text,
                        style = semiBoldLabelMedium,
                        color = FetchTheme.colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (secondaryHighlightText != null && (hasSecondaryBadge || reserveImdbInSecondary || secondaryDetails.isNotEmpty() || hasMdbListRatings)) {
                    HeroMetaDivider(
                        scale = metaScale,
                        visible = hasSecondaryBadge || showImdbInSecondary || secondaryDetails.isNotEmpty() || hasMdbListRatings
                    )
                }
                if (ageRatingBadge != null && statusBadge != null) {
                    HeroCombinedMetaBadge(
                        leftText = ageRatingBadge,
                        rightText = statusBadge,
                        textStyle = labelMedium,
                        contentColor = FetchTheme.colors.TextPrimary
                    )
                } else {
                    ageRatingBadge?.let { badge ->
                        HeroMetaBadge(
                            text = badge,
                            textStyle = labelMedium,
                            contentColor = FetchTheme.colors.TextPrimary
                        )
                    }
                    statusBadge?.let { badge ->
                        HeroMetaBadge(
                            text = badge,
                            textStyle = labelMedium,
                            contentColor = FetchTheme.colors.TextPrimary
                        )
                    }
                }
                if ((ageRatingBadge != null || statusBadge != null) && (reserveImdbInSecondary || secondaryDetails.isNotEmpty() || hasMdbListRatings)) {
                    HeroMetaDivider(
                        scale = metaScale,
                        visible = showImdbInSecondary || secondaryDetails.isNotEmpty() || hasMdbListRatings
                    )
                }
                if (reserveImdbInSecondary) {
                    HeroImdbMeta(
                        imdbText = preview.imdbText.orEmpty(),
                        textStyle = labelMedium,
                        textColor = FetchTheme.colors.TextSecondary,
                        logoSize = FetchTheme.spacing.xl * metaScale,
                        spacing = imdbMetaSpacing,
                        visible = showImdbInSecondary
                    )
                }
                if (reserveImdbInSecondary && secondaryDetails.isNotEmpty()) {
                    HeroMetaDivider(
                        scale = metaScale,
                        visible = showImdbInSecondary
                    )
                }
                secondaryDetails.forEachIndexed { index, value ->
                    Text(
                        text = value,
                        style = labelMedium,
                        color = FetchTheme.colors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (index < secondaryDetails.lastIndex) {
                        HeroMetaDivider(metaScale)
                    }
                }
                // MDBList ratings inline after other secondary meta.
                if (showImdbRatings && hasMdbListRatings) {
                    // Divider before MDBList ratings is already handled by the
                    // badge/IMDb/details divider logic above — only add one
                    // when IMDb or details were the last visible element.
                    if (showImdbInSecondary || secondaryDetails.isNotEmpty()) {
                        HeroMetaDivider(metaScale)
                    }
                    com.fetch.tv.ui.components.MDBListRatingsRow(
                        ratings = preview.mdbListRatings!!,
                        maxItems = 3,
                        order = mdbListRatingOrder
                    )
                }
            }
        }

        preview.description?.takeIf { it.isNotBlank() && preview.resumeActionText == null }?.let { description ->
            Text(
                text = description,
                style = scaledDescriptionStyle.copy(textDirection = description.contentTextDirection()),
                color = FetchTheme.colors.TextPrimary,
                maxLines = descriptionMaxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { alpha = metaAlpha }
            )
        }

        preview.resumeActionText?.let { actionText ->
            val cachedMatch = preview.bestMatchKey?.let(bestMatchFor)
            val cachedLabel = stringResource(R.string.best_match_cached)
            val finishContext = LocalContext.current
            val kidsRules = LocalHeroKidsRules.current
            val clock = LocalWallClock.current
            val doneByTemplate = stringResource(R.string.cw_done_by)
            val afterBedtime = stringResource(R.string.cw_ends_after_bedtime)
            // Worked out when the item is shown, not on a ticking clock.
            val leading = remember(preview.resumeTimeLeftText, preview.resumeRemainingMs, kidsRules, doneByTemplate, afterBedtime) {
                val finish = heroFinishText(
                    remainingMs = preview.resumeRemainingMs,
                    nowMs = clock(),
                    zone = java.time.ZoneId.systemDefault(),
                    locale = java.util.Locale.getDefault(),
                    is24Hour = android.text.format.DateFormat.is24HourFormat(finishContext),
                    kidsRules = kidsRules,
                    doneByTemplate = doneByTemplate,
                    afterBedtimeText = afterBedtime
                )
                listOfNotNull(preview.resumeTimeLeftText, finish).joinToString(" · ").ifEmpty { null }
            }
            val specLine = remember(leading, cachedMatch, cachedLabel) {
                heroResumeSpecLine(leading, cachedMatch, cachedLabel)
            }
            HeroResumeRow(
                actionText = actionText,
                specLine = specLine,
                progressFraction = preview.resumeProgressFraction,
                textStyle = labelMedium,
                modifier = Modifier.graphicsLayer { alpha = metaAlpha }
            )
        }

        // A catalog card: Play/Pause starts its Best match, so the hero says so where Resume sits
        // on a Continue Watching card, without a focus stop of its own (#812).
        if (preview.resumeActionText == null && preview.isCatalogTitle) {
            val quickPlayMatch = if (catalogQuickPlay) preview.bestMatchKey?.let(bestMatchFor) else null
            if (quickPlayMatch != null) {
                val cachedLabel = stringResource(R.string.best_match_cached)
                val specLine = remember(quickPlayMatch, cachedLabel) {
                    heroResumeSpecLine(null, quickPlayMatch, cachedLabel)
                }
                HeroResumeRow(
                    actionText = stringResource(R.string.home_hero_play_best_match),
                    specLine = specLine,
                    progressFraction = null,
                    textStyle = labelMedium,
                    modifier = Modifier.graphicsLayer { alpha = metaAlpha }
                )
            }
            if (showHoldHint) {
                Text(
                    text = stringResource(R.string.poster_options_hold_hint),
                    style = labelMedium,
                    color = FetchTheme.colors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = metaAlpha }
                )
            }
        }
    }
}

/**
 * "38m left · 4K · DV · Atmos · Cached". Only the cached Best match adds stream details, so with
 * nothing cached the line says the time left and nothing it can't verify.
 */
internal fun heroResumeSpecLine(
    timeLeftText: String?,
    cachedMatch: com.fetch.tv.data.local.CachedBestMatch?,
    cachedLabel: String
): SpecLine? = SpecLine.of(
    labels = cachedMatch?.labels.orEmpty(),
    isCached = cachedMatch?.isCached == true,
    cachedLabel = cachedLabel,
    leading = timeLeftText
)

/**
 * Not focusable: it names what the focused Continue Watching card resumes. It is drawn as plain
 * text, never as a filled button, because focus is on the card below and a white pill here read
 * as a second focused control. The accent line under it
 * is the title's watched progress, the same line the card carries.
 */
@Composable
private fun HeroResumeRow(
    actionText: String,
    specLine: SpecLine?,
    progressFraction: Float?,
    textStyle: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier
) {
    val accent = FetchTheme.colors.Secondary
    val actionStyle = FetchTheme.textStyles.titleStrong
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
        ) {
            // The launch morph grows from the action. Capped, so a long (or translated) action
            // can't take the whole row and leave the spec line nothing; the row's leftover goes
            // to the spec line's weight.
            Text(
                text = actionText,
                style = actionStyle,
                color = FetchTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .offersPlayLaunchOrigin()
                    .widthIn(max = HERO_ACTION_MAX_WIDTH)
            )
            specLine?.let { line ->
                SpecStrip(line = line, style = textStyle, modifier = Modifier.weight(1f, fill = false))
            }
        }
        progressFraction?.let { fraction ->
            HeroProgressLine(fraction = fraction, color = accent)
        }
    }
}

/** The Fetch line: a thin track with the watched part in the accent. Drawn, not laid out. */
@Composable
private fun HeroProgressLine(fraction: Float, color: Color) {
    val track = FetchTheme.colors.TextPrimary.copy(alpha = 0.16f)
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            // The card and hero text only say the time left; this announces how much is watched.
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) }
            .width(HERO_PROGRESS_LINE_WIDTH)
            .height(FetchTheme.spacing.xs)
            .clip(CircleShape)
            .drawBehind {
                drawRect(track)
                drawRect(color, size = size.copy(width = size.width * clamped))
            }
    )
}

private val HERO_PROGRESS_LINE_WIDTH = 280.dp
private val HERO_ACTION_MAX_WIDTH = 240.dp
private val HERO_LOGO_MAX_WIDTH = 360.dp
private val HERO_LOGO_MAX_HEIGHT = 140.dp
private val HERO_LOGO_COMPACT_HEIGHT = 96.dp

/**
 * Crops the backdrop about its centre, a little towards the top: faces sit in the middle and upper
 * part of most art, where a right-anchored crop cut them off or left them under the scrim.
 */
private val HERO_BACKDROP_CROP_ALIGNMENT = BiasAlignment(horizontalBias = 0f, verticalBias = -0.4f)

@Composable
private fun HeroImdbMeta(
    imdbText: String,
    textStyle: androidx.compose.ui.text.TextStyle,
    textColor: Color,
    logoSize: androidx.compose.ui.unit.Dp,
    spacing: androidx.compose.ui.unit.Dp,
    visible: Boolean = true
) {
    Row(
        modifier = Modifier
            .graphicsLayer { alpha = if (visible) 1f else 0f }
            .then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing)
    ) {
        ImdbRatingSourceLabel(
            modifier = Modifier.size(logoSize)
        )
        Text(
            text = imdbText,
            style = textStyle,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HeroCombinedMetaBadge(
    leftText: String,
    rightText: String,
    textStyle: androidx.compose.ui.text.TextStyle,
    contentColor: Color
) {
    val dividerColor = contentColor.copy(alpha = 0.55f)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(FetchTheme.radii.sm))
            .border(
                border = BorderStroke(FetchTheme.spacing.hairline, dividerColor),
                shape = RoundedCornerShape(FetchTheme.radii.sm)
            )
            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        val semiBoldStyle = remember(textStyle) { textStyle.copy(fontWeight = FontWeight.SemiBold) }
        Text(
            text = leftText,
            style = semiBoldStyle,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            modifier = Modifier
                .width(FetchTheme.spacing.hairline)
                .height(FetchTheme.spacing.md)
                .background(dividerColor)
        )
        Text(
            text = rightText,
            style = semiBoldStyle,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HeroMetaBadge(
    text: String,
    textStyle: androidx.compose.ui.text.TextStyle,
    contentColor: Color
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(FetchTheme.radii.sm))
            .border(
                border = BorderStroke(FetchTheme.spacing.hairline, contentColor.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(FetchTheme.radii.sm)
            )
            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = remember(textStyle) { textStyle.copy(fontWeight = FontWeight.SemiBold) },
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HeroMetaDivider(
    scale: Float,
    visible: Boolean = true
) {
    Box(
        modifier = Modifier
            .size((FetchTheme.spacing.xs * scale).coerceAtLeast(FetchTheme.spacing.xxs))
            .clip(RoundedCornerShape(percent = 50))
            .graphicsLayer { alpha = if (visible) 1f else 0f }
            .background(FetchTheme.colors.TextTertiary.copy(alpha = 0.78f))
    )
}

/** Where a backdrop shown whole sits: the open side of the hero, clear of its text and the rows. */
private val HERO_WHOLE_BACKDROP_ALIGNMENT = BiasAlignment(horizontalBias = 0.7f, verticalBias = -0.5f)
private const val HERO_WHOLE_BACKDROP_FRACTION = 0.3f

/** The hero backdrop request: one builder for the preload and the AsyncImage, so their cache keys match. */
private fun heroBackdropRequest(
    context: android.content.Context,
    url: String,
    widthPx: Int,
    heightPx: Int
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .size(width = widthPx, height = heightPx)
    .build()
