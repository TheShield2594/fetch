package com.fetch.tv.ui.components

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.border
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import com.fetch.tv.R
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import androidx.compose.ui.platform.LocalContext
import com.fetch.tv.ui.util.recompositionHighlighter
import com.fetch.tv.ui.util.rememberLongPressKeyTracker
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.fetch.tv.ui.util.isSelectKey

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GridContentCard(
    item: MetaPreview,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    posterCardStyle: PosterCardStyle = PosterCardDefaults.Style,
    showLabel: Boolean = true,
    imageCrossfade: Boolean = true,
    isWatched: Boolean = false,
    focusRequester: FocusRequester? = null,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    showReleaseInfo: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onFocused: () -> Unit = {},
    // Selection mode (#653): null outside it; otherwise whether this card is chosen.
    selected: Boolean? = null,
    // A show's "New" / "New season" corner badge (#653), as on Continue Watching.
    newEpisodeBadge: String? = null,
    newEpisodeBadgeIsSeason: Boolean = false,
    // Saved watch progress, 0..1, drawn along the bottom edge as on Continue Watching (#854).
    progress: Float? = null,
    // "4K DV" / "Ready": the title's Best match is saved and fresh, so it starts at once (#854).
    readyLabel: String? = null,
    // Play/Pause on the remote: starts the title without its detail page (#856, as Home's #812).
    onPlay: (() -> Unit)? = null,
    // The title is on the watchlist or a list: a bookmark in the corner (#857).
    inLibrary: Boolean = false,
    // A second line under the title in place of the year, e.g. the role on a person's page (#656).
    subtitle: String? = null
) {
    val cardShape = remember(posterCardStyle.cornerRadius) { RoundedCornerShape(posterCardStyle.cornerRadius) }
    val density = LocalDensity.current
    val globalLandscape = LocalLandscapePosterMode.current
    val effectivePosterShape = if (globalLandscape) PosterShape.LANDSCAPE else item.posterShape

    // Derive card height from item's posterShape aspect ratio while keeping width from posterCardStyle.
    // This ensures grids and rows display landscape/square shapes correctly.
    val cardHeight = when (effectivePosterShape) {
        PosterShape.POSTER -> posterCardStyle.height
        PosterShape.LANDSCAPE -> {
            val landscapeWidth = if (globalLandscape) posterCardStyle.height else posterCardStyle.width
            landscapeWidth / PosterShape.LANDSCAPE.aspectRatio()
        }
        PosterShape.SQUARE -> posterCardStyle.width
    }

    // Items that are already landscape (e.g. More Like This, Collections, Trailers)
    // keep their explicit posterCardStyle width even in global landscape mode.
    // fillMaxWidth only makes sense inside a grid where cells constrain width.
    val isNativelyLandscape = item.posterShape == PosterShape.LANDSCAPE

    val landscapeCardWidth = if (globalLandscape && !isNativelyLandscape) posterCardStyle.height else posterCardStyle.width

    val requestCardWidth = landscapeCardWidth
    val requestWidthPx = remember(density, requestCardWidth) { with(density) { requestCardWidth.roundToPx() }.coerceAtLeast(1) }
    val requestHeightPx = remember(density, cardHeight) { with(density) { cardHeight.roundToPx() }.coerceAtLeast(1) }
    var isFocused by remember { mutableStateOf(false) }
    var longPressTriggered by remember { mutableStateOf(false) }
    val optionsLabel = stringResource(R.string.cd_card_options)
    val longPressKeyTracker = rememberLongPressKeyTracker()
    val selectionState = when (selected) {
        null -> null
        true -> stringResource(R.string.library_selection_cd_selected)
        false -> stringResource(R.string.library_selection_cd_not_selected)
    }
    val savedState = if (inLibrary) stringResource(R.string.card_state_saved) else null
    val cardStateDescription = listOfNotNull(selectionState, newEpisodeBadge, readyLabel, savedState).joinToString(", ").ifBlank { null }
    val fullMotion = FetchTheme.fullMotion

    Column(
        modifier = modifier
            .width(landscapeCardWidth)
            .recompositionHighlighter()
    ) {
        Card(
            onClick = {
                if (longPressTriggered) {
                    longPressTriggered = false
                } else {
                    onClick()
                }
            },
            modifier = Modifier
                // The title once, on the card: the artwork, logo and overlay title are decoration.
                .semantics {
                    contentDescription = item.name
                    // Holding OK or pressing Menu opens the options; TalkBack needs it as a long click.
                    if (onLongPress != null) {
                        onLongClick(label = optionsLabel) {
                            onLongPress()
                            true
                        }
                    }
                    if (cardStateDescription != null) stateDescription = cardStateDescription
                    if (selected != null) semanticsSelected = selected
                }
                .then(
                    if (globalLandscape) Modifier.fillMaxWidth().aspectRatio(PosterShape.LANDSCAPE.aspectRatio())
                    else Modifier.width(posterCardStyle.width).height(cardHeight)
                )
                .then(
                    if (focusRequester != null) Modifier.focusRequester(focusRequester)
                    else Modifier
                )
                .then(
                    if (upFocusRequester != null || downFocusRequester != null) {
                        Modifier.focusProperties {
                            if (upFocusRequester != null) {
                                up = upFocusRequester
                            }
                            if (downFocusRequester != null) {
                                down = downFocusRequester
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .onFocusChanged { state ->
                    isFocused = state.isFocused
                    if (state.isFocused) onFocused()
                }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (onPlay != null &&
                        (native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || native.keyCode == AndroidKeyEvent.KEYCODE_MEDIA_PLAY)
                    ) {
                        // Once per press: a held key must not start it again and again.
                        if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) onPlay()
                        return@onPreviewKeyEvent true
                    }
                    if (native.action == AndroidKeyEvent.ACTION_DOWN && onLongPress != null) {
                        if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                            longPressTriggered = true
                            onLongPress()
                            return@onPreviewKeyEvent true
                        }
                    }
                    if (onLongPress != null &&
                        longPressKeyTracker.handle(native, ::isSelectKey) {
                            longPressTriggered = true
                            onLongPress()
                        }
                    ) {
                        if (native.action == AndroidKeyEvent.ACTION_UP) {
                            longPressTriggered = false
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (native.action == AndroidKeyEvent.ACTION_UP &&
                        longPressTriggered &&
                        (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU)
                    ) {
                        longPressTriggered = false
                        return@onPreviewKeyEvent true
                    }
                    false
                },
            shape = CardDefaults.shape(shape = cardShape),
            colors = CardDefaults.colors(
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent
            ),
            border = CardDefaults.border(
                border = if (posterCardStyle.showRestingBorder) FetchCardDefaults.restingBorder(cardShape) else Border.None,
                focusedBorder = Border(
                    border = FetchTheme.focusRing.border(),
                    shape = cardShape
                )
            ),
            scale = run {
                val focusedScale = if (fullMotion) posterCardStyle.focusedScale else FetchMotion.tokens.reducedMotionScale
                // A press dips the card a little under its focused size, as Home's cards do (#853).
                CardDefaults.scale(
                    focusedScale = focusedScale,
                    pressedScale = if (fullMotion) focusedScale * CARD_PRESSED_SCALE else focusedScale
                )
            }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(cardShape)
            ) {
                val context = LocalContext.current
                val bgCardColor = FetchTheme.colors.BackgroundCard
                val bgPainter = remember(bgCardColor) { androidx.compose.ui.graphics.painter.ColorPainter(bgCardColor) }
                val alwaysBackdropWithLogo = LocalAlwaysBackdropWithLogo.current
                val effectiveLandscapePoster = if (globalLandscape && alwaysBackdropWithLogo) null else item.landscapePoster
                val effectiveImageUrl = if (globalLandscape) {
                    effectiveLandscapePoster ?: item.background ?: item.poster
                } else if (item.posterShape == PosterShape.LANDSCAPE) {
                    item.landscapePoster ?: item.poster
                } else {
                    item.poster
                }
                val revalidationKey = com.fetch.tv.core.image.rememberImageRevalidationKey(effectiveImageUrl)
                val imageModel = remember(effectiveImageUrl, requestWidthPx, requestHeightPx, revalidationKey) {
                    val builder = ImageRequest.Builder(context)
                        .data(effectiveImageUrl)
                        .crossfade(imageCrossfade)
                        .size(width = requestWidthPx, height = requestHeightPx)
                        .memoryCacheKey("${effectiveImageUrl}_${requestWidthPx}x${requestHeightPx}_v$revalidationKey")
                    if (revalidationKey > 0) {
                        builder.placeholderMemoryCacheKey("${effectiveImageUrl}_${requestWidthPx}x${requestHeightPx}_v${revalidationKey - 1}")
                    }
                    val fallbackUrl = item.rawPosterUrl
                    if (!fallbackUrl.isNullOrBlank() && fallbackUrl != effectiveImageUrl) {
                        builder.memoryCacheKeyExtras(
                            mapOf(com.fetch.tv.core.image.CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to fallbackUrl)
                        )
                    }
                    builder.build()
                }
                if (effectiveImageUrl.isNullOrBlank()) {
                    MonochromePosterPlaceholder()
                } else {
                    AsyncImage(
                        model = imageModel,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        placeholder = bgPainter,
                        error = bgPainter,
                        fallback = bgPainter
                    )
                }

                // Landscape clearlogo overlay on backdrop cards
                val isLandscapeBackdropCard = globalLandscape &&
                    effectiveLandscapePoster.isNullOrBlank()
                val showLandscapeClearlogo = isLandscapeBackdropCard &&
                    !item.logo.isNullOrBlank()
                if (showLandscapeClearlogo) {
                    var landscapeLogoFailed by remember(item.logo) { mutableStateOf(false) }
                    if (!landscapeLogoFailed) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithCache {
                                    val gradient = Brush.verticalGradient(
                                        colorStops = arrayOf(
                                            0.0f to Color.Transparent,
                                            0.58f to Color.Transparent,
                                            1.0f to Color.Black.copy(alpha = 0.75f)
                                        )
                                    )
                                    onDrawBehind { drawRect(gradient) }
                                }
                        )
                        val logoRequest = remember(item.logo) {
                            ImageRequest.Builder(context)
                                .data(item.logo)
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = logoRequest,
                            contentDescription = null,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth(0.62f)
                                .then(if (globalLandscape) Modifier.fillMaxHeight(0.34f) else Modifier.height(cardHeight * 0.34f))
                                .padding(start = FetchTheme.spacing.sm, end = FetchTheme.spacing.sm, bottom = FetchTheme.spacing.sm),
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            onError = { landscapeLogoFailed = true }
                        )
                    }
                } else if (isLandscapeBackdropCard && !showLandscapeClearlogo && !showLabel) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithCache {
                                val gradient = Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.58f to Color.Transparent,
                                        1.0f to Color.Black.copy(alpha = 0.75f)
                                    )
                                )
                                onDrawBehind { drawRect(gradient) }
                            }
                    )
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth(0.62f)
                            .padding(start = FetchTheme.spacing.sm, end = FetchTheme.spacing.sm, bottom = FetchTheme.spacing.md)
                    )
                }

                if (selected == true) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .border(FetchTheme.strokes.focus, FetchTheme.colors.Accent, cardShape)
                    )
                }
                if (selected != null) {
                    // Fades in as selection mode starts, rather than every card's box popping in (#853).
                    val markerAlpha = remember { androidx.compose.animation.core.Animatable(if (fullMotion) 0f else 1f) }
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        markerAlpha.animateTo(1f, FetchMotion.enterTween())
                    }
                    SelectionCheckMarker(
                        selected = selected,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .graphicsLayer { alpha = markerAlpha.value }
                            .padding(start = FetchTheme.spacing.sm, top = FetchTheme.spacing.sm)
                            .zIndex(2f)
                    )
                }
                if (readyLabel != null && selected == null) {
                    ReadyChip(
                        label = readyLabel,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = FetchTheme.spacing.sm, top = FetchTheme.spacing.sm)
                            .zIndex(2f)
                    )
                }
                if (inLibrary && readyLabel == null && selected == null) {
                    SavedMarker(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = FetchTheme.spacing.sm, top = FetchTheme.spacing.sm)
                            .zIndex(2f)
                    )
                }
                if (progress != null && progress > 0f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs)
                            .fetchCardProgress(progress, FetchTheme.colors.Accent)
                    )
                }
                if (newEpisodeBadge != null) {
                    // A new episode means the show isn't watched through, so it takes the tick's corner.
                    NewEpisodeBadge(
                        text = newEpisodeBadge,
                        newSeason = newEpisodeBadgeIsSeason,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = FetchTheme.spacing.sm, top = FetchTheme.spacing.sm)
                            .zIndex(2f)
                    )
                } else if (isWatched) {
                    WatchedMarker(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = FetchTheme.spacing.sm, top = FetchTheme.spacing.sm)
                            .zIndex(2f)
                    )
                }
            }
        }

        if (showLabel) {
            FocusMarqueeText(
                text = item.name,
                focused = isFocused,
                style = MaterialTheme.typography.titleMedium,
                color = FetchTheme.colors.TextPrimary,
                modifier = Modifier
                    .then(if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width))
                    .padding(top = FetchTheme.spacing.sm, start = FetchTheme.spacing.xxs, end = FetchTheme.spacing.xxs)
            )
            (subtitle?.takeIf { it.isNotBlank() } ?: item.releaseInfo?.takeIf { showReleaseInfo })?.let { info ->
                FocusMarqueeText(
                    text = info,
                    focused = isFocused,
                    style = MaterialTheme.typography.labelMedium,
                    color = FetchTheme.extendedColors.textSecondary,
                    modifier = Modifier
                        .then(if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width))
                        .padding(top = 2.dp, start = FetchTheme.spacing.xxs, end = FetchTheme.spacing.xxs)
                )
            }
        }
    }
}

/** How far under its focused size a card dips while OK is held down (#853). */
private const val CARD_PRESSED_SCALE = 0.97f
