package com.fetch.tv.ui.screens.detail

import androidx.tv.material3.LocalContentColor
import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.ui.components.SpecStrip
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.components.FetchButton
import com.fetch.tv.ui.components.focusLabelEntrance
import com.fetch.tv.ui.components.PlayLaunchOrigin
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.fetch.tv.ui.theme.FetchMotion

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.util.Log
import com.fetch.tv.R
import com.fetch.tv.core.streams.BestMatchDecider
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.NextToWatch
import com.fetch.tv.ui.components.ImdbRatingSourceLabel
import com.fetch.tv.ui.components.MDBListRatingsRow
import com.fetch.tv.ui.components.SynopsisDescription
import com.fetch.tv.ui.theme.FetchTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.fetch.tv.core.streams.ranking.label
import androidx.compose.ui.graphics.painter.Painter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.fetch.tv.ui.util.localizedGenreLabel
import com.fetch.tv.ui.util.formatRuntimeMinutes
import com.fetch.tv.ui.util.rememberLongPressKeyTracker
import com.fetch.tv.ui.util.contentTextDirection
import com.fetch.tv.ui.util.rememberRawSvgPainter
import java.util.Locale
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import com.fetch.tv.ui.util.isSelectKey

private const val MAX_VISIBLE_HERO_GENRES = 6

/** How small the logo draws while a trailer plays, from its bottom-start corner. */
private const val TRAILER_LOGO_SCALE = 0.5f

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun HeroContentSection(
    meta: Meta,
    nextEpisode: Video?,
    nextToWatch: NextToWatch?,
    bestMatch: com.fetch.tv.core.streams.BestMatchPreview? = null,
    onPlayClick: () -> Unit,
    isPlayEnabled: Boolean = true,
    /** A series gets the short hero, with its episodes right below. */
    isSeries: Boolean = false,
    /** Opens every source for what Play starts; null hides the button. */
    onSourcesClick: (() -> Unit)? = null,
    /** Play gaining or losing focus, which can start the Best match search. */
    onPlayFocusChanged: (Boolean) -> Unit = {},
    /** When nothing can play the title, a button beside Play opens the addon settings. */
    onOpenAddonSettings: (() -> Unit)? = null,
    onPlayLongPress: (() -> Unit)? = null,
    isInLibrary: Boolean,
    onToggleLibrary: () -> Unit,
    onLibraryLongPress: () -> Unit,
    /** The profile's rating, 1 to 10, shown on the Rate button (#652). */
    userRating: Int? = null,
    /** Opens the rating picker; null hides the button (no tracker that takes ratings). */
    onRateClick: (() -> Unit)? = null,
    isMovieWatched: Boolean,
    isMovieWatchedPending: Boolean,
    onToggleMovieWatched: () -> Unit,
    /** Holding the watched button on an unwatched film: "Mark as watched on…". */
    onMovieWatchedLongPress: () -> Unit = {},
    trailerAvailable: Boolean = false,
    onTrailerClick: () -> Unit = {},
    showRandomEpisodeButton: Boolean = false,
    episodeShuffle: com.fetch.tv.domain.model.EpisodeShuffleSettings = com.fetch.tv.domain.model.EpisodeShuffleSettings(),
    shuffleActionPending: Boolean = false,
    onRandomEpisodeClick: () -> Unit = {},
    randomEpisodeFocusRequester: FocusRequester? = null,
    hideLogoDuringTrailer: Boolean = false,
    mdbListRatings: MDBListRatings? = null,
    mdbListRatingOrder: List<String> = com.fetch.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER,
    hideMetaInfoImdb: Boolean = false,
    tmdbRating: Float? = null,
    showFullReleaseDate: Boolean = true,
    isTrailerPlaying: Boolean = false,
    playButtonFocusRequester: FocusRequester? = null,
    restorePlayFocusToken: Int = 0,
    onHeroActionFocused: () -> Unit = {},
    onPlayFocusRestored: () -> Unit = {},
    onShowFullDescription: () -> Unit = {},
    onTruncationChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val logoModel = remember(context, meta.logo) {
        meta.logo?.let { logo ->
            ImageRequest.Builder(context)
                .data(logo)
                .crossfade(true)
                .build()
        }
    }
    var logoLoadFailed by remember(meta.logo) { mutableStateOf(false) }
    val shouldShowLogo =
        !meta.logo.isNullOrBlank() &&
            !logoLoadFailed &&
            !(isTrailerPlaying && hideLogoDuringTrailer)
    val libraryAddPainter = rememberRawSvgPainter(rawIconRes = com.fetch.tv.R.raw.library_add_plus)
    val trailerPainter = rememberRawSvgPainter(rawIconRes = com.fetch.tv.R.raw.trailer_play_button)
    val synopsisFocusRequester = remember { FocusRequester() }
    var synopsisTruncated by remember(meta.description) { mutableStateOf(false) }

    val fullMotion = FetchTheme.fullMotion
    // The details fade out first, and only then does the hero take its trailer layout, so
    // nothing still visible jumps. Coming back, the layout returns at once and they fade in.
    val heroDetailsVisibility = remember { MutableTransitionState(!isTrailerPlaying) }
    SideEffect {
        heroDetailsVisibility.targetState = !isTrailerPlaying
    }
    val trailerLayout = isTrailerPlaying && !heroDetailsVisibility.currentState
    // A series keeps its hero short so the season tabs and the top of the episode row show on
    // entry: picking an episode is the likeliest thing to do there. It grows only when its
    // content needs more room. During a trailer the hero fills the screen so the logo sits at
    // the bottom on screens taller than the hero (lower-density TV boxes).
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val heroHeightModifier = when {
        trailerLayout -> Modifier.height(maxOf(MOVIE_HERO_HEIGHT, screenHeight))
        isSeries -> Modifier.heightIn(min = SERIES_HERO_HEIGHT)
        else -> Modifier.height(MOVIE_HERO_HEIGHT)
    }
    val logoScale = animateFloatAsState(
        targetValue = if (trailerLayout) TRAILER_LOGO_SCALE else 1f,
        animationSpec = if (fullMotion) FetchMotion.moveTween() else snap(),
        label = "logoScale"
    )
    val logoOrigin = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        TransformOrigin(1f, 1f)
    } else {
        TransformOrigin(0f, 1f)
    }
    // The logo's layout top within the hero, and the glide that draws it from where it was.
    var heroCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var logoLayoutTop by remember { mutableFloatStateOf(Float.NaN) }
    // The glide runs in an effect, never from the layout pass: placement only reads it.
    // Before, the offset lambda created the Animatable, wrote state and launched coroutines
    // while placing, which can trigger extra relayouts.
    val logoGlide = remember { Animatable(0f) }
    var logoGlideReady by remember { mutableStateOf(false) }
    LaunchedEffect(logoLayoutTop, fullMotion) {
        val target = logoLayoutTop
        when {
            target.isNaN() || !fullMotion -> logoGlideReady = false
            !logoGlideReady -> {
                logoGlide.snapTo(target)
                logoGlideReady = true
            }
            // A new target mid-glide cancels this and continues from where the logo is.
            else -> logoGlide.animateTo(target, FetchMotion.moveTween())
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(heroHeightModifier)
            .onPlaced { heroCoordinates = it },
        verticalArrangement = Arrangement.Bottom
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = FetchTheme.spacing.xxxl, end = FetchTheme.spacing.xxxl, bottom = FetchTheme.spacing.lg),
            verticalArrangement = Arrangement.Bottom
        ) {
            // Logo/Title — always visible during trailer, animates size
            if (shouldShowLogo) {
                AsyncImage(
                    model = logoModel,
                    contentDescription = meta.name,
                    onError = { logoLoadFailed = true },
                    modifier = Modifier
                        // Positions are measured from the hero, so scrolling the page never moves the glide.
                        .onPlaced { coordinates ->
                            val hero = heroCoordinates ?: return@onPlaced
                            logoLayoutTop = hero.localPositionOf(coordinates, Offset.Zero).y
                        }
                        .offset {
                            val target = logoLayoutTop
                            if (!logoGlideReady || target.isNaN()) return@offset IntOffset.Zero
                            // Drawn where the glide is, so a snapped layout never shows a jump.
                            IntOffset(0, (logoGlide.value - target).roundToInt())
                        }
                        .padding(bottom = if (trailerLayout) FetchTheme.spacing.xl else FetchTheme.spacing.lg)
                        // 100dp slot minus the 16dp resting padding: today's resting image area.
                        .height(84.dp)
                        .fillMaxWidth(0.4f)
                        .graphicsLayer {
                            scaleX = logoScale.value
                            scaleY = logoScale.value
                            transformOrigin = logoOrigin
                        },
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart
                )
            } else {
                // Text title hides entirely during trailer
                AnimatedVisibility(
                    visible = !isTrailerPlaying,
                    enter = fadeIn(FetchMotion.enterTween()),
                    exit = fadeOut(FetchMotion.exitTween())
                ) {
                    Text(
                        text = meta.name,
                        style = MaterialTheme.typography.displayMedium,
                        color = FetchTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = FetchTheme.spacing.sm)
                    )
                }
            }

            // The way out of the trailer stays on screen even when the logo is hidden.
            AnimatedVisibility(
                visible = trailerLayout,
                enter = fadeIn(FetchMotion.enterTween()),
                // Leaves at once, so the returning logo moves in one glide, not two.
                exit = ExitTransition.None
            ) {
                Text(
                    text = stringResource(R.string.hero_press_back_trailer),
                    style = MaterialTheme.typography.labelMedium,
                    color = FetchTheme.colors.TextTertiary,
                    modifier = Modifier.padding(bottom = FetchTheme.spacing.sm)
                )
            }

            // Everything below the logo fades out during trailer
            AnimatedVisibility(
                visibleState = heroDetailsVisibility,
                enter = fadeIn(FetchMotion.enterTween()),
                exit = fadeOut(FetchMotion.exitTween())
            ) {
                Column {
                    // Title, then what it is, then what it's about, then what to do: the order
                    // a viewer reads it. The synopsis is short here; "Read more" opens the rest.
                    MetaInfoRow(
                        meta = meta,
                        hideImdbRating = hideMetaInfoImdb,
                        showFullReleaseDate = showFullReleaseDate,
                        tmdbRating = tmdbRating
                    )

                    if (mdbListRatings?.isEmpty() == false) {
                        Spacer(modifier = Modifier.height(FetchTheme.spacing.sm))
                        MDBListRatingsRow(ratings = mdbListRatings, order = mdbListRatingOrder)
                    }

                    val description = meta.description?.takeIf { it.isNotBlank() }
                    if (description != null) {
                        Spacer(modifier = Modifier.height(FetchTheme.spacing.md))
                        SynopsisDescription(
                            description = description,
                            onShowFullDescription = onShowFullDescription,
                            maxLines = if (isSeries) SERIES_HERO_SYNOPSIS_LINES else HERO_SYNOPSIS_LINES,
                            focusRequester = synopsisFocusRequester,
                            downFocusRequester = playButtonFocusRequester,
                            onFocused = onHeroActionFocused,
                            onTruncationChanged = {
                                synopsisTruncated = it
                                onTruncationChanged(it)
                            },
                            modifier = Modifier.fillMaxWidth(0.6f)
                        )
                    }
                    // Up from the actions reaches the synopsis only when it can open; otherwise
                    // Up stays put rather than leaving for the sidebar.
                    val actionsUp = if (description != null && synopsisTruncated) {
                        synopsisFocusRequester
                    } else {
                        FocusRequester.Cancel
                    }

                    Spacer(modifier = Modifier.height(FetchTheme.spacing.lg))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // A disabled Play can't take focus, so when nothing can play the title the
                        // fix-it button takes Play's place as the hero's focus anchor.
                        val showAddonSetup = !isPlayEnabled && onOpenAddonSettings != null
                        PlayButton(
                            text = if (isPlayEnabled) nextToWatch?.displayText else stringResource(R.string.playback_unavailable),
                            bestMatch = bestMatch,
                            enabled = isPlayEnabled,
                            onClick = onPlayClick,
                            onLongPress = onPlayLongPress,
                            focusRequester = if (showAddonSetup) null else playButtonFocusRequester,
                            restoreFocusToken = if (showAddonSetup) 0 else restorePlayFocusToken,
                            onFocusRestored = {
                                onHeroActionFocused()
                                onPlayFocusRestored()
                            },
                            onFocusChanged = onPlayFocusChanged,
                            upFocusRequester = actionsUp
                        )

                        if (onOpenAddonSettings != null && !isPlayEnabled) {
                            LaunchedEffect(restorePlayFocusToken) {
                                if (restorePlayFocusToken > 0) {
                                    playButtonFocusRequester?.requestFocusAfterFrames()
                                }
                            }
                            DetailButton(
                                onClick = onOpenAddonSettings,
                                modifier = Modifier
                                    .then(
                                        if (playButtonFocusRequester != null) {
                                            Modifier.focusRequester(playButtonFocusRequester)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .focusProperties { up = actionsUp }
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            onHeroActionFocused()
                                            onPlayFocusRestored()
                                        }
                                    },
                                contentPadding = PaddingValues(horizontal = FetchTheme.spacing.lg, vertical = 14.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.playback_unavailable_open_addons),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1
                                )
                            }
                        }

                        ActionIconButton(
                            icon = if (isInLibrary) Icons.Default.Check else null,
                            painter = if (!isInLibrary) {
                                libraryAddPainter
                            } else {
                                null
                            },
                            contentDescription = if (isInLibrary) stringResource(R.string.hero_remove_from_library) else stringResource(R.string.hero_add_to_library),
                            onClick = onToggleLibrary,
                            onLongPress = onLibraryLongPress,
                            onFocused = onHeroActionFocused,
                            upFocusRequester = actionsUp,
                            label = if (isInLibrary) stringResource(R.string.hero_in_library) else stringResource(R.string.hero_add_to_library)
                        )

                        // One overflow for everything past Play and the Watchlist: the row was up
                        // to seven peers, each a stop for the remote and none of them the point.
                        val canShowSources = onSourcesClick != null && isPlayEnabled
                        val hasMore = canShowSources || meta.apiType == "movie" || trailerAvailable || showRandomEpisodeButton ||
                            onRateClick != null
                        if (hasMore) {
                            var moreOpen by remember { mutableStateOf(false) }
                            // Shuffle's overlay hands focus back here when it closes.
                            val ownMoreFocusRequester = remember { FocusRequester() }
                            val moreFocusRequester = randomEpisodeFocusRequester ?: ownMoreFocusRequester
                            ActionIconButton(
                                icon = Icons.Default.MoreHoriz,
                                contentDescription = stringResource(R.string.hero_more),
                                onClick = { moreOpen = true },
                                onFocused = onHeroActionFocused,
                                focusRequester = moreFocusRequester,
                                upFocusRequester = actionsUp,
                                label = stringResource(R.string.hero_more)
                            )
                            val moreScope = rememberCoroutineScope()
                            if (moreOpen) {
                                // Back to More once the dialog has gone, a frame or two later.
                                val close: () -> Unit = {
                                    moreOpen = false
                                    moreScope.launch { moreFocusRequester.requestFocusAfterFrames() }
                                }
                                HeroMoreMenu(
                                    title = meta.name,
                                    onDismiss = close,
                                    sourcesLabel = if (canShowSources) sourcesLabel(bestMatch) else null,
                                    onSources = { moreOpen = false; onSourcesClick?.invoke() },
                                    watchedLabel = if (meta.apiType == "movie" && !isMovieWatchedPending) {
                                        stringResource(if (isMovieWatched) R.string.hero_mark_unwatched else R.string.hero_mark_watched)
                                    } else {
                                        null
                                    },
                                    onWatched = { close(); onToggleMovieWatched() },
                                    // The picker is its own dialog, so the menu closes first.
                                    rateLabel = onRateClick?.let {
                                        if (userRating != null) {
                                            stringResource(R.string.rating_action_rated, userRating)
                                        } else {
                                            stringResource(R.string.rating_action_rate)
                                        }
                                    },
                                    onRate = { moreOpen = false; onRateClick?.invoke() },
                                    trailerLabel = if (trailerAvailable) stringResource(R.string.hero_play_trailer) else null,
                                    onTrailer = { moreOpen = false; onTrailerClick() },
                                    shuffleLabel = if (showRandomEpisodeButton && !shuffleActionPending) {
                                        stringResource(if (episodeShuffle.enabled) R.string.shuffle_stop else R.string.random_episode_title)
                                    } else {
                                        null
                                    },
                                    // Stopping leaves focus on More; starting opens Shuffle's
                                    // own overlay, which takes focus and hands it back.
                                    onShuffle = {
                                        if (episodeShuffle.enabled) close() else moreOpen = false
                                        onRandomEpisodeClick()
                                    }
                                )
                            }
                        }
                    }

                    bestMatch?.skipped?.takeIf { isPlayEnabled }?.let { skipped ->
                        val context = LocalContext.current
                        val reason = remember(skipped, context) { skipped.reason.label(context, skipped.descriptor) }
                        Text(
                            text = stringResource(
                                R.string.best_match_skipped,
                                skipped.pictureLabels.joinToString(" "),
                                reason
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = FetchTheme.colors.TextSecondary,
                            // Two lines fit the longest reason at the 1.3x text scale.
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth(0.6f)
                                .padding(top = FetchTheme.spacing.sm)
                        )
                    }
                }
            }
        }
    }
}

/** The hero keeps the synopsis short; "Read more" opens the rest. */
private const val HERO_SYNOPSIS_LINES = 3

/** A series has less room above its episodes, so its synopsis is shorter still. */
private const val SERIES_HERO_SYNOPSIS_LINES = 2

private val MOVIE_HERO_HEIGHT = 540.dp
private val SERIES_HERO_HEIGHT = 280.dp

/**
 * Opens every source for what Play starts. Names how many there are once the Best match search
 * has finished, so the list is a known size before it opens; it never searches by itself.
 */
/**
 * What the sources entry says: how many there are once the Best match search has finished, so the
 * list is a known size before it opens. It never searches by itself.
 */
@Composable
private fun sourcesLabel(bestMatch: com.fetch.tv.core.streams.BestMatchPreview?): String {
    val finished = bestMatch?.takeIf { it.isFinal }
    return when {
        finished == null -> stringResource(R.string.sources_title)
        // The search finished and found nothing to play: say so rather than offer a count.
        !finished.hasPick && finished.sourceCount == 0 -> stringResource(R.string.detail_sources_none)
        !finished.hasPick -> pluralStringResource(R.plurals.detail_sources_ruled_out, finished.sourceCount, finished.sourceCount)
        finished.sourceCount > 0 -> pluralStringResource(R.plurals.detail_sources_count, finished.sourceCount, finished.sourceCount)
        else -> stringResource(R.string.sources_title)
    }
}

/** The detail page's overflow: each entry is there only when it applies to this title. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun HeroMoreMenu(
    title: String,
    onDismiss: () -> Unit,
    sourcesLabel: String?,
    onSources: () -> Unit,
    watchedLabel: String?,
    onWatched: () -> Unit,
    rateLabel: String?,
    onRate: () -> Unit,
    trailerLabel: String?,
    onTrailer: () -> Unit,
    shuffleLabel: String?,
    onShuffle: () -> Unit
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocusAfterFrames() }
    val entries = listOfNotNull(
        sourcesLabel?.let { it to onSources },
        watchedLabel?.let { it to onWatched },
        rateLabel?.let { it to onRate },
        trailerLabel?.let { it to onTrailer },
        shuffleLabel?.let { it to onShuffle }
    )
    FetchDialog(onDismiss = onDismiss, title = title, scrollable = true) {
        entries.forEachIndexed { index, (label, action) ->
            FetchButton(
                onClick = action,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
            ) {
                Text(label)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun PlayButton(
    text: String?,
    modifier: Modifier = Modifier,
    bestMatch: com.fetch.tv.core.streams.BestMatchPreview? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    restoreFocusToken: Int = 0,
    onFocusRestored: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    /** Where Up goes: the synopsis above when it can open, otherwise nowhere. */
    upFocusRequester: FocusRequester = FocusRequester.Cancel
) {
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()

    LaunchedEffect(restoreFocusToken) {
        if (restoreFocusToken > 0 && focusRequester != null) {
            focusRequester.requestFocusAfterFrames()
        }
    }
    val playPainter = rememberRawSvgPainter(rawIconRes = com.fetch.tv.R.raw.ic_player_play)
    // Where the button is, so the Fetching panel can grow out of it; not state, nothing redraws.
    val launchBounds = remember { arrayOfNulls<Rect>(1) }
    val focusedPlayFill = focusedAccentFill(FetchTheme.colors.Secondary, FetchTheme.colors.OnSecondary)

    Button(
        enabled = enabled,
        onClick = {
            if (longPressTriggered) {
                longPressTriggered = false
            } else {
                launchBounds[0]?.let { PlayLaunchOrigin.launchFrom(it) }
                onClick()
            }
        },
        modifier = modifier
            .onGloballyPositioned { launchBounds[0] = it.boundsInWindow() }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                if (it.isFocused) {
                    onFocusRestored()
                }
                onFocusChanged(it.isFocused)
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0 && isSelectKey(native.keyCode)) {
                    longPressTriggered = false
                }
                if (enabled && onLongPress != null && native.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        longPressTriggered = true
                        if (native.repeatCount == 0) onLongPress()
                        return@onPreviewKeyEvent true
                    }
                }
                if (enabled && onLongPress != null &&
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

                if (native.action == AndroidKeyEvent.ACTION_UP && longPressTriggered) {
                    if (isSelectOrMenuKey(native.keyCode)) {
                        longPressTriggered = false
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }
            .focusProperties { up = upFocusRequester },
        // The primary action is always the accent. Focus lifts it a step towards white as well as
        // ringing it, so a focused Play reads as focused even where the ring is hard to see.
        colors = ButtonDefaults.colors(
            containerColor = FetchTheme.colors.Secondary,
            focusedContainerColor = focusedPlayFill,
            contentColor = FetchTheme.colors.OnSecondary,
            focusedContentColor = FetchTheme.colors.OnSecondary
        ),
        shape = ButtonDefaults.shape(
            shape = FetchTheme.shapes.button
        ),
        // The theme's control scale, not tv-material's 1.1x, which pushed the focused button into
        // "In library" beside it and to within about 12 dp of the screen's bottom edge.
        scale = ButtonDefaults.scale(focusedScale = com.fetch.tv.ui.components.FetchFocusSpec.controlScale),
        // On a light accent (White, Emerald, Amber) the ring sits a gap outside the button.
        border = ButtonDefaults.border(
            focusedBorder = com.fetch.tv.ui.components.FetchFocusSpec.border(
                FetchTheme.shapes.button,
                focusedFill = focusedPlayFill
            )
        ),
        contentPadding = PaddingValues(horizontal = FetchTheme.spacing.xl, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
            modifier = Modifier.animateContentSize(
                animationSpec = tween(
                    durationMillis = FetchMotion.tokens.durations.fast,
                    easing = FetchMotion.tokens.easings.standard
                )
            )
        ) {
            Icon(
                painter = playPainter,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            AnimatedVisibility(
                visible = text != null,
                enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
                exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick))
            ) {
                Column {
                    Text(
                        text = text ?: "",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    // A reused link or a remembered release group decides instead of Best match:
                    // say so rather than leave the line blank.
                    val deciderNote = when (bestMatch?.decidedBy) {
                        BestMatchDecider.REUSED_LINK -> stringResource(R.string.best_match_decided_by_reused_link)
                        BestMatchDecider.BINGE_GROUP -> stringResource(R.string.best_match_decided_by_binge_group)
                        else -> null
                    }
                    val specLine = bestMatch?.takeIf { deciderNote == null }?.let { rememberBestMatchSpecLine(it) }
                    AnimatedVisibility(
                        visible = specLine != null || deciderNote != null,
                        enter = fadeIn(animationSpec = tween(FetchMotion.tokens.durations.fast)),
                        exit = fadeOut(animationSpec = tween(FetchMotion.tokens.durations.quick))
                    ) {
                        // The accent would vanish on the accent button, so Cached keeps the content colour.
                        val contentColor = LocalContentColor.current
                        if (deciderNote != null) {
                            Text(
                                text = deciderNote,
                                style = FetchTheme.textStyles.spec.copy(fontWeight = FontWeight.SemiBold),
                                color = contentColor,
                                maxLines = 1
                            )
                        }
                        specLine?.let { line ->
                            SpecStrip(
                                line = line,
                                style = FetchTheme.textStyles.spec.copy(fontWeight = FontWeight.SemiBold),
                                color = contentColor,
                                cachedColor = contentColor,
                                modifier = Modifier.alpha(if (bestMatch?.isFinal == true) 1f else 0.7f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun ActionIconButtonPainter(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    enabled: Boolean = true,
    upFocusRequester: FocusRequester = FocusRequester.Cancel
) {
    var isFocused by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .size(FetchTheme.spacing.xxxl)
                .onFocusChanged { state ->
                    isFocused = state.isFocused
                    if (state.isFocused) onFocused()
                }
                .focusProperties { up = upFocusRequester },
            // Focus is white, as everywhere; red stays for the main action.
            colors = IconButtonDefaults.colors(
                containerColor = FetchTheme.colors.BackgroundCard,
                focusedContainerColor = FetchTheme.colors.Highlight,
                contentColor = FetchTheme.colors.TextPrimary,
                focusedContentColor = FetchTheme.colors.OnHighlight
            ),
            border = IconButtonDefaults.border(
                focusedBorder = Border(
                    border = FetchTheme.focusRing.border(),
                    shape = CircleShape
                )
            ),
            shape = IconButtonDefaults.shape(
                shape = CircleShape
            )
        ) {
            Icon(
                painter = painter,
                contentDescription = contentDescription,
                modifier = Modifier.size(22.dp)
            )
        }
        ActionFocusLabel(text = contentDescription, visible = isFocused)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun ActionIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    painter: Painter? = null,
    contentDescription: String,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    onFocused: () -> Unit = {},
    focusRequester: FocusRequester? = null,
    upFocusRequester: FocusRequester = FocusRequester.Cancel,
    /** Shown inside a pill instead of beside a round button on focus ("Add to Library"). */
    label: String? = null
) {
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()
    var isFocused by remember { mutableStateOf(false) }
    val click = {
        if (longPressTriggered) {
            longPressTriggered = false
        } else {
            onClick()
        }
    }
    val keyModifier = Modifier
        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
        .onFocusChanged { state ->
            isFocused = state.isFocused
            if (state.isFocused) onFocused()
        }
        .onPreviewKeyEvent { event ->
            val native = event.nativeKeyEvent
            if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0 && isSelectKey(native.keyCode)) {
                longPressTriggered = false
            }
            if (onLongPress != null && native.action == AndroidKeyEvent.ACTION_DOWN) {
                if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                    longPressTriggered = true
                    if (native.repeatCount == 0) onLongPress()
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

            if (native.action == AndroidKeyEvent.ACTION_UP && longPressTriggered) {
                if (isSelectOrMenuKey(native.keyCode)) {
                    longPressTriggered = false
                    return@onPreviewKeyEvent true
                }
            }
            false
        }
        .focusProperties { up = upFocusRequester }

    if (label != null) {
        Button(
            onClick = click,
            enabled = enabled,
            modifier = keyModifier,
            colors = ButtonDefaults.colors(
                containerColor = FetchTheme.colors.BackgroundCard,
                focusedContainerColor = FetchTheme.colors.Highlight,
                contentColor = FetchTheme.colors.TextPrimary,
                focusedContentColor = FetchTheme.colors.OnHighlight
            ),
            shape = ButtonDefaults.shape(shape = FetchTheme.shapes.button),
            border = ButtonDefaults.border(
                focusedBorder = Border(
                    border = FetchTheme.focusRing.border(),
                    shape = FetchTheme.shapes.button
                )
            ),
            contentPadding = PaddingValues(horizontal = FetchTheme.spacing.lg, vertical = 14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
            ) {
                when {
                    painter != null -> Icon(painter = painter, contentDescription = null, modifier = Modifier.size(18.dp))
                    icon != null -> Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1
                )
            }
        }
        return
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = click,
            enabled = enabled,
            modifier = keyModifier.size(FetchTheme.spacing.xxxl),
            // Focus and "on" are the neutral Highlight, as everywhere; red stays for Play. The ring
            // tells a focused button from a selected one.
            colors = IconButtonDefaults.colors(
                containerColor = if (selected) FetchTheme.colors.Highlight else FetchTheme.colors.BackgroundCard,
                focusedContainerColor = FetchTheme.colors.Highlight,
                contentColor = if (selected) FetchTheme.colors.OnHighlight else FetchTheme.colors.TextPrimary,
                focusedContentColor = FetchTheme.colors.OnHighlight
            ),
            border = IconButtonDefaults.border(
                focusedBorder = Border(
                    border = FetchTheme.focusRing.border(),
                    shape = CircleShape
                )
            ),
            shape = IconButtonDefaults.shape(
                shape = CircleShape
            )
        ) {
            when {
                painter != null -> Icon(
                    painter = painter,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(22.dp)
                )
                icon != null -> Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(FetchTheme.spacing.xl)
                )
            }
        }
        ActionFocusLabel(text = contentDescription, visible = isFocused)
    }
}

/**
 * The name of a round hero action, slid out beside it while it has focus, the way the sidebar
 * labels its icons. The button already carries the name as its content description.
 */
@Composable
private fun ActionFocusLabel(text: String, visible: Boolean) {
    // In and out of layout in one frame, with focus, so the buttons after it shift once instead of
    // sliding under the focus ring; only the fade and slide animate, in the draw layer.
    if (visible) {
        Text(
            text = text,
            color = FetchTheme.colors.TextPrimary,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(start = FetchTheme.spacing.sm)
                .focusLabelEntrance()
                .clearAndSetSemantics { }
                .background(FetchTheme.colors.BackgroundCard, FetchTheme.shapes.navItem)
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.xs)
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MetaInfoRow(
    meta: Meta,
    hideImdbRating: Boolean,
    showFullReleaseDate: Boolean = true,
    tmdbRating: Float? = null
) {
    val context = LocalContext.current
    val genreLabels = remember(meta.genres) {
        meta.genres
            .take(MAX_VISIBLE_HERO_GENRES)
            .map { localizedGenreLabel(context, it) }
    }
    val runtimeText = remember(meta.runtime) { meta.runtime?.let { formatRuntime(it) } }
    val yearText = remember(meta.releaseInfo, meta.released, meta.type, showFullReleaseDate) {
        if (showFullReleaseDate && meta.type == ContentType.MOVIE) {
            meta.released
                ?.let { runCatching { java.time.OffsetDateTime.parse(it).toLocalDate() }.getOrNull() }
                ?.let { val locale = java.util.Locale.getDefault(); java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMMy"), locale).format(java.util.Date(it.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())) }
                ?: formatYearRange(meta.releaseInfo)
        } else {
            formatYearRange(meta.releaseInfo)
        }
    }
    val imdbRating = if (hideImdbRating) null else meta.imdbRating
    val reserveImdbRatingHeight = meta.imdbRating != null
    val shouldShowImdbRating = imdbRating != null
    val shouldShowTmdbRating = tmdbRating != null
    val tmdbModel = remember(context) {
        ImageRequest.Builder(context)
            .data(com.fetch.tv.R.raw.mdblist_tmdb)
            .build()
    }
    val ageRatingBadge = remember(meta.ageRating) {
        meta.ageRating?.trim()?.takeIf { it.isNotBlank() }
    }
    val isSeries = meta.type == ContentType.SERIES || meta.type == ContentType.TV
    val strStatusEnded = stringResource(if (isSeries) R.string.series_status_ended else R.string.movie_status_ended)
    val strStatusContinuing = stringResource(if (isSeries) R.string.series_status_continuing else R.string.movie_status_continuing)
    val strStatusCurrent = stringResource(if (isSeries) R.string.series_status_current else R.string.movie_status_current)
    val strStatusCancelled = stringResource(if (isSeries) R.string.series_status_cancelled else R.string.movie_status_cancelled)
    val strStatusReleased = stringResource(if (isSeries) R.string.series_status_released else R.string.movie_status_released)
    val strStatusPlanned = stringResource(if (isSeries) R.string.series_status_planned else R.string.movie_status_planned)
    val strStatusRumored = stringResource(if (isSeries) R.string.series_status_rumored else R.string.movie_status_rumored)
    val strStatusInProduction = stringResource(if (isSeries) R.string.series_status_in_production else R.string.movie_status_in_production)
    val strStatusPostProduction = stringResource(if (isSeries) R.string.series_status_post_production else R.string.movie_status_post_production)
    val displayLocale = LocalConfiguration.current.locales[0]
    val statusBadge = remember(meta.status, isSeries) {
        when (meta.status?.trim()?.lowercase()) {
            "ended" -> strStatusEnded.uppercase(displayLocale)
            "continuing", "returning series" -> strStatusContinuing.uppercase(displayLocale)
            "current" -> strStatusCurrent.uppercase(displayLocale)
            "cancelled", "canceled" -> strStatusCancelled.uppercase(displayLocale)
            "released" -> strStatusReleased.uppercase(displayLocale)
            "planned" -> strStatusPlanned.uppercase(displayLocale)
            "rumored" -> strStatusRumored.uppercase(displayLocale)
            "in production" -> strStatusInProduction.uppercase(displayLocale)
            "post production" -> strStatusPostProduction.uppercase(displayLocale)
            else -> meta.status?.trim()?.takeIf { it.isNotBlank() }?.uppercase(displayLocale)
        }
    }
    Log.d("HeroBadge", "name=${meta.name} ageRating=${meta.ageRating} status=${meta.status} ageRatingBadge=$ageRatingBadge statusBadge=$statusBadge")
    val secondaryItems = remember(runtimeText, meta.country, meta.language, displayLocale) {
        buildList<String> {
            runtimeText?.takeIf { it.isNotBlank() }?.let { add(it) }
            meta.country?.trim()?.takeIf { it.isNotBlank() }?.let { add(normalizeCountryLabel(it)) }
            meta.language?.trim()?.takeIf { it.isNotBlank() }?.let { add(it.uppercase(displayLocale)) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
        // Primary row: Genres, Release, Ratings
        Row(
            modifier = if (reserveImdbRatingHeight) Modifier.height(30.dp) else Modifier,
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (genreLabels.isNotEmpty()) {
                // One Text per genre with the shared divider, so every gap in the row matches.
                genreLabels.forEachIndexed { index, genre ->
                    if (index > 0) {
                        MetaInfoDivider()
                    }
                    Text(
                        text = genre,
                        modifier = if (index == genreLabels.lastIndex) Modifier.weight(1f, fill = false) else Modifier,
                        style = MaterialTheme.typography.labelLarge,
                        color = FetchTheme.extendedColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (yearText != null || shouldShowImdbRating || shouldShowTmdbRating) {
                    MetaInfoDivider()
                }
            }

            yearText?.let { year ->
                Text(
                    text = year,
                    style = MaterialTheme.typography.labelLarge,
                    color = FetchTheme.extendedColors.textSecondary
                )
                if (shouldShowImdbRating || shouldShowTmdbRating) {
                    MetaInfoDivider()
                }
            }

            imdbRating?.let { rating ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
                ) {
                    ImdbRatingSourceLabel(
                        modifier = Modifier.size(30.dp)
                    )
                    val ratingText = remember(rating) { String.format(Locale.getDefault(), "%.1f", rating) }
                    Text(
                        text = ratingText,
                        style = MaterialTheme.typography.labelLarge,
                        color = FetchTheme.extendedColors.textSecondary
                    )
                }
            }

            tmdbRating?.let { rating ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
                ) {
                    AsyncImage(
                        model = tmdbModel,
                        contentDescription = null,
                        modifier = Modifier.size(FetchTheme.spacing.xl),
                        contentScale = ContentScale.Fit
                    )
                    val ratingText = remember(rating) { (rating * 10).toInt().toString() }
                    Text(
                        text = ratingText,
                        style = MaterialTheme.typography.labelLarge,
                        color = FetchTheme.extendedColors.textSecondary
                    )
                }
            }
        }

        // Secondary row: Runtime, Age Rating, Status, Country, Language
        if (ageRatingBadge != null || statusBadge != null || secondaryItems.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (ageRatingBadge != null && statusBadge != null) {
                    CombinedMetaBadge(
                        leftText = ageRatingBadge,
                        leftColor = FetchTheme.colors.TextSecondary,
                        rightText = statusBadge,
                        rightColor = FetchTheme.colors.TextPrimary
                    )
                } else {
                    ageRatingBadge?.let { badge ->
                        HeroMetaBadge(text = badge)
                    }
                    statusBadge?.let { badge ->
                        HeroMetaBadge(
                            text = badge,
                            contentColor = FetchTheme.colors.TextPrimary
                        )
                    }
                }
                if ((ageRatingBadge != null || statusBadge != null) && secondaryItems.isNotEmpty()) {
                    MetaInfoDivider()
                }
                secondaryItems.forEachIndexed { index, value ->
                    Text(
                        text = value,
                        style = MaterialTheme.typography.labelLarge,
                        color = FetchTheme.extendedColors.textSecondary
                    )
                    if (index < secondaryItems.lastIndex) {
                        MetaInfoDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroMetaBadge(
    text: String,
    contentColor: Color = FetchTheme.colors.TextSecondary
) {
    Box(
        modifier = Modifier
            .border(
                border = BorderStroke(FetchTheme.spacing.hairline, contentColor.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(FetchTheme.radii.sm)
            )
            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
private fun CombinedMetaBadge(
    leftText: String,
    leftColor: Color = FetchTheme.colors.TextSecondary,
    rightText: String,
    rightColor: Color = FetchTheme.colors.TextPrimary
) {
    val dividerColor = leftColor.copy(alpha = 0.55f)
    Row(
        modifier = Modifier
            .border(
                border = BorderStroke(FetchTheme.spacing.hairline, dividerColor),
                shape = RoundedCornerShape(FetchTheme.radii.sm)
            )
            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        Text(
            text = leftText,
            style = MaterialTheme.typography.labelMedium,
            color = leftColor,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .width(FetchTheme.spacing.hairline)
                .height(FetchTheme.spacing.md)
                .background(dividerColor)
        )
        Text(
            text = rightText,
            style = MaterialTheme.typography.labelMedium,
            color = rightColor,
            maxLines = 1
        )
    }
}

private fun normalizeCountryLabel(raw: String): String {
    val displayLocale = Locale.getDefault()
    return raw
        .split(",")
        .joinToString(", ") { part ->
            val code = part.trim()
            if (code.matches(Regex("[A-Za-z]{2}"))) {
                Locale("", code).getDisplayCountry(displayLocale).takeIf { it.isNotBlank() } ?: code
            } else {
                code
            }
        }
}

private fun isSelectOrMenuKey(keyCode: Int): Boolean {
    return isSelectKey(keyCode) || keyCode == AndroidKeyEvent.KEYCODE_MENU
}


private fun formatYearRange(releaseInfo: String?): String? {
    if (releaseInfo.isNullOrBlank()) return null
    return releaseInfo.trim()
}

/**
 * Null when the runtime is zero or unparseable-as-positive.
 *
 * TMDB answers with runtime 0, not null, for a title whose length it does not know yet, so
 * every branch below could reach the end with a total of zero and render a literal "0m" in the
 * metadata row. The caller already drops a null.
 */
private fun formatRuntime(runtime: String): String? {
    val trimmed = runtime.trim()
    // Already in "Xh Ym" or "Xh" format
    if (trimmed.contains('h') || trimmed.contains('m')) {
        val hours = Regex("(\\d+)\\s*h").find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val mins = Regex("(\\d+)\\s*m").find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + mins
        if (total > 0) return formatRuntimeMinutes(total)
    }
    // "H:MM" or "HH:MM" format
    if (trimmed.contains(':')) {
        val parts = trimmed.split(':')
        val hours = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val mins = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + mins
        if (total > 0) return formatRuntimeMinutes(total)
    }
    // Plain number (minutes)
    val minutes = trimmed.filter { it.isDigit() }.toIntOrNull() ?: return runtime
    if (minutes <= 0) return null
    return formatRuntimeMinutes(minutes)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MetaInfoDivider() {
    Text(
        text = "•",
        style = MaterialTheme.typography.labelLarge,
        color = FetchTheme.extendedColors.textTertiary
    )
}

/** "4K · Dolby Vision · Atmos · Cached": the file Best match will start, in plain words. */
@Composable
private fun rememberBestMatchSpecLine(preview: com.fetch.tv.core.streams.BestMatchPreview): SpecLine? {
    val cachedLabel = stringResource(R.string.best_match_cached)
    return remember(preview, cachedLabel) {
        SpecLine.of(preview.buttonLabels, preview.isCached, cachedLabel)
    }
}

/**
 * Focused Play's fill: the accent a step lighter, as far as its label keeps 4.5:1, or a step darker
 * where lightening would cost that (a light accent with dark text). Either way the fill moves on
 * focus, so focus doesn't rest on the ring alone; it stays the accent.
 */
internal fun focusedAccentFill(accent: Color, label: Color): Color {
    val lighter = listOf(0.2f, 0.15f, 0.1f)
        .map { androidx.compose.ui.graphics.lerp(accent, com.fetch.tv.ui.theme.FetchPrimitives.white, it) }
        // A white accent can't get lighter; it darkens instead.
        .firstOrNull { it != accent && com.fetch.tv.ui.theme.contrastRatio(label, it) >= com.fetch.tv.ui.theme.MIN_TEXT_CONTRAST }
    return lighter ?: androidx.compose.ui.graphics.lerp(accent, com.fetch.tv.ui.theme.FetchPrimitives.black, 0.15f)
}
