package com.fetch.tv.screenshots

import com.fetch.tv.ui.screens.home.bestMatchKey
import com.fetch.tv.ui.screens.home.LocalReadyBestMatchKeys
import androidx.compose.runtime.CompositionLocalProvider
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.requestFocus
import com.fetch.tv.core.streams.BestMatchPreview
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.tv.material3.Icon
import com.fetch.tv.R
import com.fetch.tv.ui.components.FloatingSidebarButton
import com.fetch.tv.ui.components.FetchMark
import com.fetch.tv.ui.components.FetchWordmark
import com.fetch.tv.ui.components.sidebarScrimBrush
import com.fetch.tv.ui.components.ProfileAvatarCircle
import com.fetch.tv.ui.theme.FetchComponents
import com.fetch.tv.ui.util.rememberRawSvgPainter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.core.qr.QrCodeGenerator
import com.fetch.tv.core.server.PhoneHubState
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.ui.screens.setup.FirstRunStatus
import com.fetch.tv.ui.screens.setup.FirstRunStep
import com.fetch.tv.ui.screens.setup.FirstRunWizardContent
import com.fetch.tv.ui.screens.ambient.AmbientClock
import com.fetch.tv.ui.screens.player.LoadingOverlay
import com.fetch.tv.ui.screens.stream.StreamCard
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.domain.model.DEFAULT_APP_THEME
import com.fetch.tv.domain.model.NextToWatch
import com.fetch.tv.ui.screens.detail.HeroContentSection
import com.fetch.tv.ui.screens.home.HomeRow
import com.fetch.tv.ui.screens.home.HomeScreenFocusState
import com.fetch.tv.ui.screens.home.HomeUiState
import com.fetch.tv.ui.screens.home.ModernCarouselRowBuildCache
import com.fetch.tv.ui.screens.home.ModernHomeContent
import com.fetch.tv.ui.screens.home.ModernHomePresentationInput
import com.fetch.tv.ui.screens.home.buildModernHomePresentation
import com.fetch.tv.ui.components.SourceChipItem
import com.fetch.tv.ui.components.SourceChipStatus
import com.fetch.tv.ui.screens.stream.FetchingPanel
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the README screenshots from the app's own composables with sample data.
 * Opt-in: `FETCH_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ReadmeScreenshots*'`
 * writes PNGs to docs/screenshots/. Normal test runs skip it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The app ships conscrypt-android, whose JNI library does not exist on the JVM.
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ReadmeScreenshots {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun onlyWhenAsked() {
        assumeTrue("Set FETCH_SCREENSHOTS=1 to render the README screenshots", System.getenv("FETCH_SCREENSHOTS") != null)
        SampleArtwork.install(compose.activity.applicationContext)
    }

    @Test
    fun home() = render("home") { SampleHome() }

    @Test
    fun sidebar() = render("sidebar", focusOn = "Discover") {
        Box(Modifier.fillMaxSize().background(FetchTheme.colors.Background)) {
            // The scaffold pads root screens by this much so the icon column has its own lane.
            Box(Modifier.fillMaxSize().padding(start = FetchComponents.tokens.sidebar.contentOffset)) { SampleHome() }
            // Same fade and column as FetchSidebarScaffold while the sidebar has focus.
            Box(Modifier.fillMaxSize().background(sidebarScrimBrush(FetchTheme.colors.Background, FetchTheme.focus.railContentDim)))
            // The open rail's logo, as MainActivity draws it: the mark, then the name.
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = FetchComponents.tokens.sidebar.floatingInset + FetchTheme.spacing.xs, top = FetchTheme.spacing.xl),
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FetchMark(size = FetchTheme.sizes.controls.icon - FetchTheme.spacing.xs)
                FetchWordmark()
            }
            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = FetchComponents.tokens.sidebar.floatingInset),
                verticalArrangement = Arrangement.spacedBy(FetchComponents.tokens.sidebar.floatingGap)
            ) {
                SidebarSampleItem("Home", selected = true) { tint ->
                    Icon(Icons.Default.Home, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                SidebarSampleItem("Search") { tint ->
                    Icon(androidx.compose.material.icons.Icons.Default.Search, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                SidebarSampleItem("Discover") { tint ->
                    Icon(Icons.Default.Explore, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                SidebarSampleItem("Library") { tint ->
                    Icon(androidx.compose.material.icons.Icons.Default.VideoLibrary, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                SidebarSampleItem("Settings") { tint ->
                    Icon(androidx.compose.material.icons.Icons.Default.Settings, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.height(FetchComponents.tokens.sidebar.floatingGap))
                SidebarSampleItem("Alex") { _ ->
                    ProfileAvatarCircle(name = "Alex", colorHex = "#C26A3D", size = 40.dp)
                }
            }
        }
    }

    @Composable
    private fun SidebarSampleItem(label: String, selected: Boolean = false, leading: @Composable (Color) -> Unit) {
        FloatingSidebarButton(label = label, selected = selected, expanded = true, onClick = {}, leading = leading)
    }

    @Test
    fun detail() = render("detail") { SampleDetail() }

    // Ambient Mode's clock face, at a fixed time.
    @Test
    fun ambientClock() = render("ambient-clock", focusFirst = false) {
        val resume = (Samples.continueWatching.first() as com.fetch.tv.ui.screens.home.ContinueWatchingItem.InProgress).progress
        AmbientClock(resume = resume, now = { SAMPLE_EVENING })
    }

    @Test
    fun fetchingPanel() = render("fetching") { SampleFetching() }

    /** The moment before: no best stream yet, the FETCH dots carrying their band of light. */
    @Test
    fun fetchingSearching() = render("fetching-searching") { SampleFetching(found = false) }

    @Composable
    private fun SampleFetching(found: Boolean = true) {
        val meta = Samples.detailMeta
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(FetchTheme.colors.Background)
        ) {
            // Same layout as StreamScreen: the logo centres above the measured panel.
            var panelHeight by remember { mutableStateOf(0.dp) }
            val density = LocalDensity.current
            LoadingOverlay(
                visible = true,
                backdropUrl = meta.background,
                logoUrl = meta.logo,
                title = meta.name,
                modifier = Modifier.fillMaxSize(),
                bottomInset = if (panelHeight > 0.dp) panelHeight + 48.dp else 0.dp
            )
            FetchingPanel(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 48.dp, start = 48.dp, end = 48.dp)
                    .onSizeChanged { panelHeight = with(density) { it.height.toDp() } },
                sourceChips = listOf(
                    SourceChipItem("Jellyfin", SourceChipStatus.SUCCESS),
                    SourceChipItem("Torrentio", SourceChipStatus.SUCCESS),
                    SourceChipItem("Comet", SourceChipStatus.SUCCESS),
                    SourceChipItem("MediaFusion", SourceChipStatus.LOADING),
                    SourceChipItem("Peerflix", SourceChipStatus.LOADING)
                ),
                bestSoFar = if (!found) null else BestMatchPreview(
                    videoId = "tt0000001:2:6",
                    // The three cuts BestMatchPreviewer makes of one file.
                    labels = listOf("4K", "DV P8", "TrueHD Atmos", "18.2 GB"),
                    specLabels = listOf("4K", "DV P8", "TrueHD Atmos"),
                    buttonLabels = listOf("4K", "Dolby Vision", "Atmos"),
                    isCached = true,
                    addonName = "Torrentio",
                    sourceCount = 14,
                    isFinal = false
                ),
                deadlineElapsedMs = null,
                onPlayNow = {},
                onShowAllSources = {}
            )
        }
    }

    @Test
    fun sources() = render("sources") {
        val meta = Samples.detailMeta
        Box(Modifier.fillMaxSize().background(FetchTheme.colors.Background)) {
            AsyncImage(
                model = meta.background,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(Modifier.fillMaxSize().background(FetchTheme.colors.Background.copy(alpha = 0.55f)))
            // Same split as StreamScreen: the real title column, then the source list.
            Row(Modifier.fillMaxSize()) {
                com.fetch.tv.ui.screens.stream.LeftContentSection(
                    title = meta.name,
                    logo = meta.logo,
                    isEpisode = true,
                    season = 2,
                    episode = 6,
                    episodeName = "Hollow Ground",
                    runtime = 52,
                    genres = null,
                    year = null,
                    modifier = Modifier.weight(0.36f).fillMaxHeight()
                )
                Column(
                    modifier = Modifier
                        .weight(0.64f)
                        .fillMaxHeight()
                        .padding(24.dp)
                        .background(FetchTheme.colors.BackgroundElevated.copy(alpha = 0.94f), RoundedCornerShape(FetchTheme.radii.md))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // The real list, so the screenshot shows Best match's pick and the quality sections.
                    com.fetch.tv.ui.screens.stream.StreamsList(
                        streams = Samples.streams,
                        streamExclusions = emptyMap(),
                        sections = com.fetch.tv.ui.screens.stream.sourceSections(
                            Samples.streams, emptyMap(), bestMatchFirst = true, addonFilter = null
                        ),
                        onStreamSelected = {},
                        showFileSizeBadges = false,
                        badgePlacement = StreamBadgePlacement.BOTTOM
                    )
                }
            }
        }
    }

    @Test
    fun firstRun() = render("first-run", focusFirst = false) {
        // The first screen a fresh install shows: the one question.
        Box(Modifier.fillMaxSize().background(FetchTheme.colors.Background)) {
            FirstRunWizardContent(
                step = FirstRunStep.INVITE,
                steps = listOf(FirstRunStep.INVITE),
                status = FirstRunStatus(),
                qrCode = null,
                phoneState = PhoneHubState(),
                websiteSignedIn = null,
                serverPairing = {},
                onAnswer = {},
                onBack = {},
                onNext = {},
                onChoose = {}
            )
        }
    }

    private fun render(
        name: String,
        focusFirst: Boolean = true,
        focusOn: String? = null,
        appTheme: AppTheme = DEFAULT_APP_THEME,
        content: @Composable () -> Unit
    ) {
        // A fixed evening, so the clocks on screen don't change every run.
        compose.setContent {
            CompositionLocalProvider(com.fetch.tv.ui.components.LocalWallClock provides { SAMPLE_EVENING }) {
                FetchTheme(appTheme = appTheme) { content() }
            }
        }
        // Let images load and enter animations settle before drawing.
        repeat(6) {
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        if (focusOn != null) {
            compose.onNodeWithContentDescription(focusOn).requestFocus()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        } else if (focusFirst) {
            // On a TV something always has focus; show the focus ring the way a remote would.
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)).onFirst().requestFocus()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        // Draw the window in software: Robolectric has no hardware redraw for captureToImage to wait on.
        val root = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { root.draw(Canvas(bitmap)) }
        val out = File(System.getProperty("user.dir"), "../docs/screenshots/$name.png").canonicalFile
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Wrote $out (${bitmap.width}x${bitmap.height})")
    }
}

/** 9:47 pm on a Thursday, at an even second so the Ambient Mode clock's colon is lit. */
private val SAMPLE_EVENING: Long = java.time.LocalDateTime.of(2026, 10, 29, 21, 47, 0)
    .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
