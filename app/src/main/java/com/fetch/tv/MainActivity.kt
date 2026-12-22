package com.fetch.tv

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.edit
import androidx.core.graphics.drawable.toDrawable
import androidx.tv.material3.MaterialTheme
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.fetch.tv.core.parental.shouldShowStartupPicker
import com.fetch.tv.core.parental.startupNeedsParentPin
import com.fetch.tv.ui.screens.ambient.AmbientIdleController
import com.fetch.tv.ui.screens.ambient.AmbientModeHost
import com.fetch.tv.ui.screens.ambient.LocalAmbientIdleController
import com.fetch.tv.ui.components.LocalStartupLoadingState
import com.fetch.tv.ui.components.LocalStartupSplashEnabled
import com.fetch.tv.ui.components.StartupLoadingState
import com.fetch.tv.ui.components.FloatingSidebarButton
import com.fetch.tv.ui.components.FetchMark
import com.fetch.tv.ui.components.FetchWordmark
import com.fetch.tv.ui.components.sidebarFocusEntry
import com.fetch.tv.ui.components.sidebarScrimBrush
import com.fetch.tv.ui.components.StartupDestination
import com.fetch.tv.ui.components.shouldShowStartupSplash
import com.fetch.tv.ui.components.startupDestinationForRoute
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.metrics.performance.JankStats
import androidx.metrics.performance.PerformanceMetricsState
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.tv.material3.DrawerValue
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.ModalNavigationDrawer
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import androidx.tv.material3.contentColorFor
import androidx.tv.material3.rememberDrawerState
import com.fetch.tv.R
import com.fetch.tv.core.deeplink.DeepLinkHandler
import com.fetch.tv.ui.screens.phone.PhoneAddonConfirmContent
import com.fetch.tv.core.deeplink.DeepLinkParser
import com.fetch.tv.core.player.PlayerWindowBackdrop
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.remote.RemoteCommand
import com.fetch.tv.core.remote.RemoteCommandBus
import com.fetch.tv.core.tracking.TrackingProgressRefreshCoordinator
import com.fetch.tv.core.tracking.TrackingRefreshIntent
import com.fetch.tv.data.local.ExperienceModeDataStore
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.ThemeDataStore
import com.fetch.tv.domain.model.AppFont
import com.fetch.tv.domain.model.AppTheme
import com.fetch.tv.domain.model.CustomThemeColors
import com.fetch.tv.domain.model.ExperienceMode
import com.fetch.tv.domain.model.ProfileBackgroundSelection
import com.fetch.tv.domain.model.resolveProfileBackgroundSelection
import com.fetch.tv.domain.model.resolveAppTheme
import com.fetch.tv.domain.deeplink.AppDeepLink
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.ui.components.FetchScrollDefaults
import com.fetch.tv.ui.components.LocalLandscapePosterMode
import com.fetch.tv.ui.components.LocalAlwaysBackdropWithLogo
import com.fetch.tv.ui.components.ProfileAvatarCircle
import com.fetch.tv.core.lifecycle.AppForeground
import com.fetch.tv.ui.navigation.FetchNavHost
import com.fetch.tv.ui.navigation.rememberNavHostViewModelStoreOwner
import com.fetch.tv.ui.navigation.RootBackAction
import com.fetch.tv.ui.navigation.rootBackAction
import com.fetch.tv.ui.navigation.Screen
import com.fetch.tv.ui.screens.addon.EssentialAddonSetupScreen
import com.fetch.tv.ui.screens.profile.ProfileSelectionScreen
import com.fetch.tv.ui.theme.FetchComponents
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.brandWordmarkResource
import com.fetch.tv.ui.util.LocalFastHorizontalNavigationEnabled
import com.fetch.tv.ui.util.LocalRecompositionHighlighterEnabled
import com.fetch.tv.ui.util.rememberDrawerItemFocusRequesters
import com.fetch.tv.ui.util.rememberRawSvgPainter
import com.fetch.tv.updater.UpdateViewModel
import com.fetch.tv.updater.ui.UpdateBannerHost
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

val LocalSidebarExpanded = compositionLocalOf { false }
val LocalContentFocusRequester = compositionLocalOf { FocusRequester.Default }

data class SplashBackground(
    val profileColorHex: String? = null,
    val backgroundUrl: String? = null,
    val backgroundCacheKey: String? = null,
    val brandWordmarkRes: Int? = null
)
val LocalSplashBackground = compositionLocalOf { SplashBackground() }

private const val SIDEBAR_AUTO_COLLAPSE_DELAY_MS = 3_000L

// Android TV's largest text setting is 1.3, so every system text size is honoured; the cap only
// guards against phone-sized scales (up to 2.0) reaching TV layouts.
private const val MAX_SUPPORTED_FONT_SCALE = 1.3f

/** How much bigger text is on a Simple profile, still within [MAX_SUPPORTED_FONT_SCALE]. */
private const val SIMPLE_PROFILE_FONT_SCALE = 1.2f

private const val STATE_LAUNCH_PENDING = "fetch.launch_pending"
private const val STATE_DEEP_LINK_PENDING = "fetch.deep_link_pending"

data class DrawerItem(
    val route: String,
    val label: String,
    val iconRes: Int? = null,
    val icon: ImageVector? = null
)

private data class SurfaceModes(
    val amoledMode: Boolean,
    val amoledSurfacesMode: Boolean,
    val highContrast: Boolean,
    val reduceMotion: Boolean
)

private data class MainUiPrefs(
    val theme: AppTheme = com.fetch.tv.domain.model.DEFAULT_APP_THEME,
    val customThemeColors: CustomThemeColors = CustomThemeColors.Default,
    val font: AppFont = AppFont.SCHIBSTED_GROTESK,
    val amoledMode: Boolean = false,
    val amoledSurfacesMode: Boolean = false,
    val highContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val homeSetUp: Boolean? = null,
    val experienceMode: ExperienceMode? = null,
    val experienceModeLoaded: Boolean = false,
    val addonSetupSkipped: Boolean = false,
    val sidebarCollapsed: Boolean = false,
    val sidebarDiscoverShown: Boolean = true,
    val sidebarLibraryShown: Boolean = true,
    val smoothBringIntoViewEnabled: Boolean = true,
    val fastHorizontalNavigationEnabled: Boolean = false,
    val composeHighlighterEnabled: Boolean = false,
    val landscapePosterMode: Boolean = false,
    val alwaysBackdropWithLogo: Boolean = false,
    val trailerCropToFill: Boolean = true
)

@AndroidEntryPoint
open class MainActivity : ComponentActivity() {

    @Inject
    lateinit var themeDataStore: ThemeDataStore

    @Inject
    lateinit var layoutPreferenceDataStore: LayoutPreferenceDataStore

    // Fields wrapped in dagger.Lazy are only used after the first frame (resume refreshes, deep
    // links, the phone remote, the YouTube sidebar entry). Field injection runs in onCreate, so an
    // eager field would build each of these graphs on the main thread before anything is drawn.
    @Inject
    lateinit var youTubeAuthDataStore: dagger.Lazy<com.fetch.tv.data.local.YouTubeAuthDataStore>

    @Inject
    lateinit var liveTvSettings: dagger.Lazy<com.fetch.tv.core.livetv.LiveTvSettingsDataStore>

    @Inject
    lateinit var liveTvRepository: dagger.Lazy<com.fetch.tv.core.livetv.LiveTvRepository>

    @Inject
    lateinit var liveTvReminders: dagger.Lazy<com.fetch.tv.core.livetv.LiveTvReminders>

    @Inject
    lateinit var serverRepository: dagger.Lazy<com.fetch.tv.data.mediaserver.ServerRepository>

    @Inject
    lateinit var experienceModeDataStore: ExperienceModeDataStore

    @Inject
    lateinit var addonRepository: AddonRepository

    @Inject
    lateinit var trackingProgressRefreshCoordinator: dagger.Lazy<TrackingProgressRefreshCoordinator>

    @Inject
    lateinit var fetchWebsiteSyncService: dagger.Lazy<com.fetch.tv.data.website.FetchWebsiteSyncService>

    @Inject
    lateinit var scrobbleOutbox: dagger.Lazy<com.fetch.tv.core.tracking.ScrobbleOutbox>

    @Inject
    lateinit var titleRatings: dagger.Lazy<com.fetch.tv.core.tracking.TitleRatingRepository>

    @Inject
    lateinit var profileManager: ProfileManager

    @Inject
    lateinit var profilePinManager: com.fetch.tv.core.parental.ProfilePinManager

    @Inject
    lateinit var parentalControls: com.fetch.tv.core.parental.ParentalControls

    @Inject
    lateinit var remoteCommandBus: dagger.Lazy<RemoteCommandBus>

    @Inject
    lateinit var trailerPlayerPool: com.fetch.tv.core.player.TrailerPlayerPool

    @Inject
    lateinit var externalPlaybackTracker: com.fetch.tv.core.player.ExternalPlaybackTracker

    @Inject
    lateinit var deepLinkHandler: dagger.Lazy<DeepLinkHandler>

    @Inject
    lateinit var helpSessionController: dagger.Lazy<com.fetch.tv.core.help.HelpSessionController>

    private val pendingDeepLinkUrl = MutableStateFlow<String?>(null)
    private val pendingLaunchIntent = MutableStateFlow<Intent?>(null)

    private lateinit var jankStats: JankStats

    /** Activity-level launcher for external video players. Survives all navigation changes. */
    private val externalPlayerLauncher = registerForActivityResult(
        com.fetch.tv.core.player.ExternalPlayerResultContract()
    ) { result ->
        Log.d("MainActivity", "External player ActivityResult: $result")
        externalPlaybackTracker.onActivityResult(result)
    }

    /** True until the first onResume after onCreate completes. */
    private var isFirstResumeAfterCreate = false

    /** Set once the window has drawn its first frame; see [watchForFirstFrame]. */
    private var firstFrameDrawn = false

    /** The resume refresh that arrived before the first frame and waits for it. */
    private var pendingResumeRefresh: TrackingRefreshIntent? = null

    // Whether this activity's launch extras still wait to be navigated to.
    private var launchExtrasPending = false

    @OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
    override fun attachBaseContext(newBase: Context) {
        val tag = LocaleCache.localeTag.takeIf { it != LocaleCache.UNSET }

        if (!tag.isNullOrEmpty()) {
            val locale = Locale.forLanguageTag(tag)
            Locale.setDefault(locale)
            val config = Configuration(newBase.resources.configuration)
            config.setLocale(locale)
            super.attachBaseContext(newBase.createConfigurationContext(config))
        } else {
            // Cache not ready yet (very early cold start) — use system locale
            // The IO coroutine in Application.onCreate will finish before any activity
            // is usually created, but if not, we just use system locale until next launch
            super.attachBaseContext(newBase)
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        isFirstResumeAfterCreate = true
        window?.setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())

        // Wire the Activity-level launcher to the tracker
        externalPlaybackTracker.activityLauncher = externalPlayerLauncher

        window?.decorView?.post {
            val snapshot = com.fetch.tv.core.player.DisplayCapabilities.detect(this)
            com.fetch.tv.core.player.DisplayCapabilities.logSummary(snapshot)
        }

        // Extract extras set by the Continue Watching launcher channel preview programs.
        // A recreated activity (e.g. after the system killed the app behind a screensaver) still
        // carries the original launch intent. Replaying one that was already handled would
        // navigate back to the episode the session started on instead of the restored one
        // (NuvioTV#3502), so a recreated activity only acts on what was still pending.
        val launchIntent = intent?.takeIf {
            savedInstanceState == null || savedInstanceState.getBoolean(STATE_LAUNCH_PENDING)
        }
        val launchContentId = launchIntent?.getStringExtra("contentId")
        val launchContentType = launchIntent?.getStringExtra("contentType")
        val launchMode = launchIntent?.getStringExtra("launchMode")
        val launchVideoId = launchIntent?.getStringExtra("videoId")
        val launchName = launchIntent?.getStringExtra("name")
        val launchPoster = launchIntent?.getStringExtra("poster")
        val launchBackdrop = launchIntent?.getStringExtra("backdrop")
        val launchLogo = launchIntent?.getStringExtra("logo")
        val launchSeason = launchIntent?.getIntExtra("season", -1)?.takeIf { it >= 0 }
        val launchEpisode = launchIntent?.getIntExtra("episode", -1)?.takeIf { it >= 0 }
        val launchEpisodeTitle = launchIntent?.getStringExtra("episodeTitle")
        launchExtrasPending = launchContentId != null && launchContentType != null
        captureDeepLinkIntent(
            intent?.takeIf {
                savedInstanceState == null || savedInstanceState.getBoolean(STATE_DEEP_LINK_PENDING)
            }
        )

        watchForFirstFrame()

        setContent {
            var hasSelectedProfileThisSession by rememberSaveable { mutableStateOf(false) }
            var startupSession by remember { mutableIntStateOf(0) }
            // Triggered immediately on profile click (before system confirms selection).
            var splashTriggered by remember { mutableStateOf(false) }
            // Overrides splash background with the currently focused profile
            // so the splash matches the profile selection background.
            var focusedSplashColor by remember { mutableStateOf<String?>(null) }
            var focusedSplashBgUrl by remember { mutableStateOf<String?>(null) }
            var focusedSplashCacheKey by remember { mutableStateOf<String?>(null) }
            var focusedSplashTheme by remember { mutableStateOf<AppTheme?>(null) }
            val context = LocalContext.current
            val resources = LocalResources.current

            val activeProfileId by profileManager.activeProfileId.collectAsStateWithLifecycle()
            val startupSplashSetting by profileManager.startupSplashEnabled.collectAsStateWithLifecycle()
            // The splash belongs to the app's cold start. A profile switch (a new startup session)
            // goes straight to the picker and then Home, which shows its own loading state.
            val startupSplashEnabled = startupSplashSetting && startupSession == 0
            val startupLoadingState = remember(activeProfileId, startupSession) { StartupLoadingState() }
            val profiles by profileManager.profiles.collectAsStateWithLifecycle()
            val loadedProfiles by profileManager.loadedProfiles.collectAsStateWithLifecycle()
            val loadedActiveProfileId by profileManager.loadedActiveProfileId.collectAsStateWithLifecycle()
            val hasEverSelectedProfile by profileManager.hasEverSelectedProfile.collectAsStateWithLifecycle()
            val rememberLastProfileEnabled by profileManager.rememberLastProfileEnabled.collectAsStateWithLifecycle()
            val activeProfile = remember(activeProfileId, profiles) {
                profiles.firstOrNull { it.id == activeProfileId }
            }
            // "Lock unrestricted profiles" can also lock the remembered profile behind the parent
            // PIN. Null until read from disk, so that profile is never auto-entered early either.
            val profileOpenLock by remember { parentalControls.profileOpenLock }.collectAsStateWithLifecycle(initialValue = null)
            // The PIN states come from the same snapshot as profileOpenLock, so the parent-PIN check
            // and the profile's own PIN check can never see different versions (for example just
            // after the activity restarts collecting). Null until read from disk, so a PIN-locked
            // profile is never auto-entered early.
            val profilePinStates = profileOpenLock?.pinEnabled

            // Judged on the loaded active id, not the placeholder default (see loadedActiveProfileId).
            val activeProfileHasPin = remember(loadedActiveProfileId, profilePinStates) {
                loadedActiveProfileId?.let { profilePinStates?.get(it) } == true
            }

            // Also null until the real profile list and active profile are read: judged against
            // the primary-only placeholder list, a restricted sibling would be missed and the
            // remembered profile auto-entered without the parent PIN.
            val activeProfileNeedsParentPin = remember(profileOpenLock, loadedProfiles, loadedActiveProfileId) {
                startupNeedsParentPin(profileOpenLock, loadedActiveProfileId, loadedProfiles?.map { it.id })
            }

            var profileSwitchedManually by remember { mutableStateOf(false) }
            // A locked profile is opened from the picker, which asks for its PIN or the parent's.
            val shouldAutoSelectProfile = rememberLastProfileEnabled &&
                hasEverSelectedProfile && profilePinStates != null && !activeProfileHasPin &&
                activeProfileNeedsParentPin == false &&
                !hasSelectedProfileThisSession && !profileSwitchedManually
            if (shouldAutoSelectProfile && !splashTriggered) {
                splashTriggered = true
                hasSelectedProfileThisSession = true
            }

            val activeProfileAvatarImageUrl = remember(activeProfile) {
                activeProfile?.avatarUrl?.takeIf { it.isNotBlank() }
                    ?: activeProfile?.avatarId?.let(com.fetch.tv.data.local.BundledAvatars::imageUrl)
            }

            val mainUiPrefsFlow = remember(
                activeProfileId,
                startupSession,
                themeDataStore,
                layoutPreferenceDataStore,
                experienceModeDataStore
            ) {
                val activeThemeFlow = themeDataStore.themeSelection.map { selection ->
                    selection.copy(theme = resolveAppTheme(selection.theme))
                }
                // Group flows into two batches to reduce intermediate flow allocations.
                // Each batch uses a single combine() instead of chaining .combine() calls,
                // which avoids N intermediate flow objects and redundant emissions on startup.
                val surfaceModesFlow = combine(
                    themeDataStore.amoledMode,
                    themeDataStore.amoledSurfacesMode,
                    themeDataStore.highContrast,
                    themeDataStore.reduceMotion,
                    ::SurfaceModes
                )
                val themeAndExperienceFlow = combine(
                    activeThemeFlow,
                    themeDataStore.selectedFont,
                    surfaceModesFlow,
                    experienceModeDataStore.mode,
                ) { themeSelection, font, (amoledMode, amoledSurfacesMode, highContrast, reduceMotion), experienceMode ->
                    MainUiPrefs(
                        theme = themeSelection.theme ?: com.fetch.tv.domain.model.DEFAULT_APP_THEME,
                        customThemeColors = themeSelection.customColors,
                        font = font,
                        amoledMode = amoledMode,
                        amoledSurfacesMode = amoledSurfacesMode,
                        highContrast = highContrast,
                        reduceMotion = reduceMotion,
                        experienceMode = experienceMode,
                        experienceModeLoaded = true,
                    )
                }
                val layoutAndFeaturesFlow = combine(
                    layoutPreferenceDataStore.homeSetUp,
                    layoutPreferenceDataStore.sidebarCollapsedByDefault,
                    layoutPreferenceDataStore.sidebarDiscoverShown,
                    layoutPreferenceDataStore.sidebarLibraryShown,
                ) { homeSetUp, sidebarCollapsed, discoverShown, libraryShown ->
                    MainUiPrefs(
                        homeSetUp = homeSetUp,
                        sidebarCollapsed = sidebarCollapsed,
                        sidebarDiscoverShown = discoverShown,
                        sidebarLibraryShown = libraryShown,
                    )
                }
                val extraFeaturesFlow = combine(
                    experienceModeDataStore.addonSetupSkipped,
                    layoutPreferenceDataStore.smoothBringIntoViewEnabled,
                    layoutPreferenceDataStore.fastHorizontalNavigationEnabled,
                    layoutPreferenceDataStore.composeHighlighterEnabled,
                ) { addonSetupSkipped, smoothBringIntoView, fastHorizontalNav, composeHighlighter ->
                    MainUiPrefs(
                        addonSetupSkipped = addonSetupSkipped,
                        smoothBringIntoViewEnabled = smoothBringIntoView,
                        fastHorizontalNavigationEnabled = fastHorizontalNav,
                        composeHighlighterEnabled = composeHighlighter,
                    )
                }
                val landscapePrefsFlow = combine(
                    layoutPreferenceDataStore.modernLandscapePostersEnabled,
                    layoutPreferenceDataStore.alwaysShowLandscapeClearlogo,
                    layoutPreferenceDataStore.trailerCropToFill
                ) { landscape, backdropWithLogo, trailerCrop -> Triple(landscape, backdropWithLogo, trailerCrop) }

                combine(
                    themeAndExperienceFlow,
                    layoutAndFeaturesFlow,
                    extraFeaturesFlow,
                    landscapePrefsFlow
                ) { themePrefs, layoutPrefs, extraPrefs, (landscapePosterMode, alwaysBackdropWithLogo, trailerCropToFill) ->
                    themePrefs.copy(
                        homeSetUp = layoutPrefs.homeSetUp,
                        sidebarCollapsed = layoutPrefs.sidebarCollapsed,
                        sidebarDiscoverShown = layoutPrefs.sidebarDiscoverShown,
                        sidebarLibraryShown = layoutPrefs.sidebarLibraryShown,
                        addonSetupSkipped = extraPrefs.addonSetupSkipped,
                        smoothBringIntoViewEnabled = extraPrefs.smoothBringIntoViewEnabled,
                        fastHorizontalNavigationEnabled = extraPrefs.fastHorizontalNavigationEnabled,
                        composeHighlighterEnabled = extraPrefs.composeHighlighterEnabled,
                        landscapePosterMode = landscapePosterMode,
                        alwaysBackdropWithLogo = alwaysBackdropWithLogo,
                        trailerCropToFill = trailerCropToFill
                    )
                }
            }
            val mainUiPrefs by key(activeProfileId, startupSession) {
                mainUiPrefsFlow.collectAsStateWithLifecycle(initialValue = MainUiPrefs(homeSetUp = null))
            }
            val installedAddons by key(activeProfileId, startupSession) {
                remember(addonRepository) {
                    addonRepository.getInstalledAddons()
                }.collectAsStateWithLifecycle(initialValue = null)
            }

            FetchTheme(
                appTheme = mainUiPrefs.theme,
                customThemeColors = mainUiPrefs.customThemeColors,
                appFont = mainUiPrefs.font,
                amoledMode = mainUiPrefs.amoledMode,
                amoledSurfacesMode = mainUiPrefs.amoledSurfacesMode,
                highContrast = mainUiPrefs.highContrast,
                reduceMotion = mainUiPrefs.reduceMotion
            ) {
                val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
                val fullMotion = FetchTheme.fullMotion
                val bringIntoViewSpec = when {
                    !mainUiPrefs.smoothBringIntoViewEnabled -> defaultBringIntoViewSpec
                    fullMotion -> FetchScrollDefaults.smoothScrollSpec
                    else -> FetchScrollDefaults.reducedMotionScrollSpec
                }
                val systemDensity = LocalDensity.current
                // A Simple profile reads bigger, up to the same cap as the system's own text size.
                val simpleProfile = activeProfile?.isSimple == true
                val clampedFontScaleDensity = remember(systemDensity, simpleProfile) {
                    val scale = if (simpleProfile) SIMPLE_PROFILE_FONT_SCALE else 1f
                    Density(
                        density = systemDensity.density,
                        fontScale = (systemDensity.fontScale * scale).coerceAtMost(MAX_SUPPORTED_FONT_SCALE)
                    )
                }
                val highlighterEnabled = BuildConfig.IS_DEBUG_BUILD && mainUiPrefs.composeHighlighterEnabled
                com.fetch.tv.ui.util.RecompositionHighlighterFlag.enabled = highlighterEnabled
                val profileBgSelection = resolveProfileBackgroundSelection(activeProfile)
                // Cache splash background in SharedPreferences so the splash
                // can show the correct background on cold start when
                // "remember last profile" skips the profile selection screen.
                val splashPrefs = remember {
                    context.getSharedPreferences("startup_splash", android.content.Context.MODE_PRIVATE)
                }
                val splashPreferencesReady = mainUiPrefs.homeSetUp != null && mainUiPrefs.experienceModeLoaded
                val splashBackground = remember(
                    profileBgSelection, activeProfile, activeProfileId,
                    focusedSplashColor, focusedSplashBgUrl, focusedSplashCacheKey,
                    focusedSplashTheme, splashPreferencesReady, mainUiPrefs.theme
                ) {
                    // Only a custom picture: the background catalog came from the sync server, which is gone.
                    val bgUrl = (profileBgSelection as? ProfileBackgroundSelection.Custom)?.url
                    val colorHex = activeProfile?.avatarColorHex
                    // Only overwrite bg_url when we have a real value or when
                    // we know the profile has no background at all.
                    if (splashPreferencesReady && colorHex != null) {
                        splashPrefs.edit { putString("color_$activeProfileId", colorHex) }
                    }
                    if (splashPreferencesReady && bgUrl != null) {
                        splashPrefs.edit { putString("bg_url_$activeProfileId", bgUrl) }
                    } else if (splashPreferencesReady && activeProfile != null) {
                        splashPrefs.edit { remove("bg_url_$activeProfileId") }
                    }
                    val activeTheme = mainUiPrefs.theme
                    if (splashPreferencesReady && activeTheme != com.fetch.tv.domain.model.DEFAULT_APP_THEME) {
                        splashPrefs.edit { putString("theme_$activeProfileId", activeTheme.name) }
                    } else if (splashPreferencesReady) {
                        splashPrefs.edit { remove("theme_$activeProfileId") }
                    }
                    // Fall back to cached values only on cold start (no focused override)
                    val hasFocusedOverride = focusedSplashColor != null
                    val fallbackColor = if (colorHex == null && !hasFocusedOverride) splashPrefs.getString("color_$activeProfileId", null) else null
                    val fallbackBg = if (
                        bgUrl == null && !hasFocusedOverride && !splashPreferencesReady
                    ) splashPrefs.getString("bg_url_$activeProfileId", null) else null
                    val resolvedBgUrl = if (hasFocusedOverride) focusedSplashBgUrl else (bgUrl ?: fallbackBg)
                    // Resolve branded logo: focused theme (profile screen) > active theme > cached theme > default
                    val resolvedTheme = focusedSplashTheme
                        ?: activeTheme.takeIf { splashPreferencesReady }
                        ?: AppTheme.fromStoredName(splashPrefs.getString("theme_$activeProfileId", null))
                        ?: com.fetch.tv.domain.model.DEFAULT_APP_THEME
                    SplashBackground(
                        profileColorHex = if (hasFocusedOverride) focusedSplashColor else (colorHex ?: fallbackColor),
                        backgroundUrl = resolvedBgUrl,
                        backgroundCacheKey = if (hasFocusedOverride) focusedSplashCacheKey else bgUrl?.let { "custom-profile-background-$it" },
                        brandWordmarkRes = resolvedTheme.brandWordmarkResource
                    )
                }
                CompositionLocalProvider(
                    LocalDensity provides clampedFontScaleDensity,
                    LocalBringIntoViewSpec provides bringIntoViewSpec,
                    LocalFastHorizontalNavigationEnabled provides mainUiPrefs.fastHorizontalNavigationEnabled,
                    LocalRecompositionHighlighterEnabled provides highlighterEnabled,
                    LocalLandscapePosterMode provides mainUiPrefs.landscapePosterMode,
                    LocalAlwaysBackdropWithLogo provides mainUiPrefs.alwaysBackdropWithLogo,
                    com.fetch.tv.ui.components.LocalTrailerCropToFill provides mainUiPrefs.trailerCropToFill,
                    LocalAmbientIdleController provides ambientIdleController,
                    com.fetch.tv.core.player.LocalTrailerPlayerPool provides trailerPlayerPool,
                    LocalSplashBackground provides splashBackground,
                    LocalStartupLoadingState provides startupLoadingState,
                    LocalStartupSplashEnabled provides startupSplashEnabled,
                    com.fetch.tv.ui.components.LocalSimpleProfile provides simpleProfile,
                    // "Best picture · Cinema sound · Starts now" in Essential mode and on a Simple profile.
                    com.fetch.tv.ui.components.LocalPlainSpecLines provides
                        (simpleProfile || mainUiPrefs.experienceMode == ExperienceMode.ESSENTIAL)
                ) {
                val transparentPlayerBackdrop = PlayerWindowBackdrop.isTransparentRequested
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RectangleShape,
                    colors = SurfaceDefaults.colors(
                        containerColor = if (transparentPlayerBackdrop) {
                            Color.Transparent
                        } else {
                            FetchTheme.colors.Background
                        },
                        contentColor = contentColorFor(FetchTheme.colors.Background)
                    )
                ) {
                    // Wrap everything in a Box. This prevents any black flash between
                    // profile selection and the home content
                    Box(modifier = Modifier.fillMaxSize()) {

                    var startupDestination = StartupDestination.Loading
                    val surfaceContentReady = profilePinStates != null &&
                        activeProfileNeedsParentPin != null

                    if (!surfaceContentReady) {
                        // Still reading the PIN and lock states; nothing to show yet.
                    } else {

                    val shouldShowProfileSelection =
                        // Loaded values only: the placeholder list holds just the primary profile.
                        // A profile that needs the parent PIN always goes through the PIN-gated picker.
                        shouldShowStartupPicker(
                            selectedThisSession = hasSelectedProfileThisSession,
                            loadedProfileCount = loadedProfiles?.size,
                            activeProfileHasPin = activeProfileHasPin,
                            needsParentPin = activeProfileNeedsParentPin
                        )

                    if (shouldShowProfileSelection) {
                        startupDestination = if (splashTriggered) StartupDestination.Loading else StartupDestination.ProfileSelection
                        ProfileSelectionScreen(
                            onProfileClicked = {
                                splashTriggered = true
                            },
                            onProfileSelectionFailed = {
                                splashTriggered = false
                            },
                            onProfileFocusChanged = { colorHex, bgUrl, cacheKey ->
                                if (!splashTriggered) {
                                    focusedSplashColor = colorHex
                                    focusedSplashBgUrl = bgUrl
                                    focusedSplashCacheKey = cacheKey
                                }
                            },
                            onProfileThemeFocused = { theme ->
                                if (!splashTriggered) {
                                    focusedSplashTheme = theme
                                }
                            },
                            onProfileSelected = {
                                hasSelectedProfileThisSession = true
                            }
                        )
                    } else {

                    val layoutChosen = mainUiPrefs.homeSetUp
                    val prefsLoading = layoutChosen == null || !mainUiPrefs.experienceModeLoaded || installedAddons == null
                    if (!prefsLoading) {
                    val effectiveExperienceMode = mainUiPrefs.experienceMode
                        ?: if (layoutChosen) ExperienceMode.ADVANCED else null
                    val needsExperienceSelection = effectiveExperienceMode == null
                    val needsEssentialAddonSetup =
                        effectiveExperienceMode == ExperienceMode.ESSENTIAL &&
                            installedAddons.orEmpty().isEmpty() &&
                            !mainUiPrefs.addonSetupSkipped
                    val pendingDeepLink by pendingDeepLinkUrl.collectAsStateWithLifecycle()

                    LaunchedEffect(pendingDeepLink) {
                        val url = pendingDeepLink ?: return@LaunchedEffect
                        val deepLink = DeepLinkParser.parse(url)
                        if (deepLink is AppDeepLink.AddonInstall && (needsEssentialAddonSetup || !layoutChosen)) {
                            // Never installs on its own: the handler asks the TV first (see below).
                            val result = deepLinkHandler.get().requestInstall(deepLink.manifestUrl)
                            if (pendingDeepLinkUrl.value == url) {
                                pendingDeepLinkUrl.value = null
                            }
                            result?.let { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                        }
                    }

                    // Any app or web page can fire a stremio:// or fetch:// link, so an addon it
                    // names is installed only once someone at the TV says yes.
                    val deepLinkAddon by deepLinkHandler.get().pendingAddon.collectAsStateWithLifecycle()
                    deepLinkAddon?.let { request ->
                        PhoneAddonConfirmContent(
                            request = request,
                            title = stringResource(R.string.link_addon_confirm_title),
                            onConfirm = {
                                lifecycleScope.launch {
                                    deepLinkHandler.get().confirmPending(request.id)?.let { result ->
                                        Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            onReject = { deepLinkHandler.get().rejectPending(request.id) }
                        )
                    }

                    if (needsEssentialAddonSetup) {
                        startupDestination = StartupDestination.Setup
                        EssentialAddonSetupScreen(
                            onSkip = {
                                lifecycleScope.launch {
                                    experienceModeDataStore.setAddonSetupSkipped(true)
                                }
                            }
                        )
                    } else {
                    val sidebarCollapsed = mainUiPrefs.sidebarCollapsed

                    val startDestination = if (needsExperienceSelection) {
                        Screen.ExperienceModeSelection.route
                    } else {
                        Screen.Home.route
                    }
                    val navController = rememberNavController()
                    // The NavHost's ViewModels belong to this branch: cleared when it leaves
                    // composition (the profile picker), so no old Home keeps running (#809).
                    val navViewModelStoreOwner = rememberNavHostViewModelStoreOwner(this@MainActivity)
                    var optimisticRoute by remember { mutableStateOf<String?>(null) }
                    val navBackStackEntry by navController.currentBackStackEntryAsState()
                    val actualRoute = navBackStackEntry?.destination?.route
                    val currentRoute = optimisticRoute ?: actualRoute
                    startupDestination = startupDestinationForRoute(actualRoute ?: startDestination)

                    LaunchedEffect(actualRoute) {
                        optimisticRoute = null
                        ambientIdleController.onInteraction()
                    }

                    // Auto-play next episode for EXTERNAL players: the tracker resolves the
                    // next episode and we navigate into the same Screen.Stream auto-play route
                    // the internal onPlaybackEnded path uses. Collected from the root composable
                    // so it survives StreamScreen's self-pop and a process kill (metadata is
                    // recovered from disk and the event replayed).
                    LaunchedEffect(navController) {
                        externalPlaybackTracker.autoPlayNext.collect { next ->
                            if (!externalPlaybackTracker.claimAutoPlayNextNavigation(next)) {
                                return@collect
                            }
                            Log.d(
                                "MainActivity",
                                "autoPlayNext received: S${next.nextSeason}E${next.nextEpisode} " +
                                    "videoId=${next.nextVideoId}; navigating to Stream"
                            )
                            navController.navigate(
                                Screen.Stream.createRoute(
                                    videoId = next.nextVideoId,
                                    contentType = next.contentType,
                                    title = next.contentName,
                                    poster = next.poster,
                                    backdrop = next.backdrop,
                                    logo = next.logo,
                                    season = next.nextSeason,
                                    episode = next.nextEpisode,
                                    year = next.year,
                                    contentId = next.contentId,
                                    contentName = next.contentName,
                                    returnToDetailOnBack = next.contentType.equals("series", ignoreCase = true),
                                    profileId = next.profileId
                                )
                            ) {
                                // Replace any lingering Stream screen (e.g. the previous
                                // episode's, restored from the backstack after a process restart).
                                popUpTo(Screen.Stream.route) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }

                    // Navigate to content when launched from the Continue Watching channel row.
                    LaunchedEffect(navController) {
                        if (launchContentId != null && launchContentType != null && layoutChosen) {
                            if (launchMode == "stream" && launchVideoId != null && launchName != null) {
                                navController.navigate(
                                    Screen.Stream.createRoute(
                                        videoId = launchVideoId,
                                        contentType = launchContentType,
                                        title = launchName,
                                        poster = launchPoster,
                                        backdrop = launchBackdrop,
                                        logo = launchLogo,
                                        season = launchSeason,
                                        episode = launchEpisode,
                                        episodeName = launchEpisodeTitle,
                                        contentId = launchContentId,
                                        contentName = launchName,
                                        returnToDetailOnBack = launchContentType.equals("series", ignoreCase = true),
                                        returnToHomeOnBack = true
                                    )
                                )
                            } else {
                                navController.navigate(
                                    Screen.Detail.createRoute(
                                        itemId = launchContentId,
                                        itemType = launchContentType
                                    )
                                )
                            }
                            launchExtrasPending = false
                        }
                    }

                    val pendingLaunch by pendingLaunchIntent.collectAsStateWithLifecycle()
                    LaunchedEffect(navController, layoutChosen, pendingLaunch) {
                        val intent = pendingLaunch ?: return@LaunchedEffect
                        if (!layoutChosen) return@LaunchedEffect
                        pendingLaunchIntent.value = null
                        val contentId = intent.getStringExtra("contentId") ?: return@LaunchedEffect
                        val contentType = intent.getStringExtra("contentType") ?: return@LaunchedEffect
                        val videoId = intent.getStringExtra("videoId")
                        val name = intent.getStringExtra("name")
                        if (videoId != null && name != null) {
                            navController.navigate(
                                Screen.Stream.createRoute(
                                    videoId = videoId,
                                    contentType = contentType,
                                    title = name,
                                    poster = intent.getStringExtra("poster"),
                                    backdrop = intent.getStringExtra("backdrop"),
                                    logo = intent.getStringExtra("logo"),
                                    season = intent.getIntExtra("season", -1).takeIf { it >= 0 },
                                    episode = intent.getIntExtra("episode", -1).takeIf { it >= 0 },
                                    episodeName = intent.getStringExtra("episodeTitle"),
                                    contentId = contentId,
                                    contentName = name,
                                    returnToDetailOnBack = contentType.equals("series", ignoreCase = true),
                                    returnToHomeOnBack = true
                                )
                            )
                        } else {
                            navController.navigate(
                                Screen.Detail.createRoute(
                                    itemId = contentId,
                                    itemType = contentType
                                )
                            )
                        }
                    }

                    LaunchedEffect(navController) {
                        // Phone remote: keys and text become key events in this window only.
                        remoteCommandBus.get().commands.collect { command ->
                            when (command) {
                                is RemoteCommand.Key -> injectRemoteKey(command.key.keyCode)
                                is RemoteCommand.Text -> injectRemoteText(command.text)
                                is RemoteCommand.Search -> navController.navigate(Screen.Search.route) {
                                    launchSingleTop = true
                                }
                                is RemoteCommand.SettingsSearch -> navController.navigate(Screen.Settings.route) {
                                    launchSingleTop = true
                                }
                                // A title sent from the phone opens like a link from another app.
                                is RemoteCommand.OpenTitle ->
                                    pendingDeepLinkUrl.value = DeepLinkParser.metaUrl(command.type, command.id)
                            }
                        }
                    }

                    LaunchedEffect(navController, layoutChosen, pendingDeepLink) {
                        val url = pendingDeepLink ?: return@LaunchedEffect
                        if (!layoutChosen) return@LaunchedEffect
                        when (val deepLink = DeepLinkParser.parse(url)) {
                            is AppDeepLink.Meta -> {
                                pendingDeepLinkUrl.value = null
                                navController.navigate(
                                    Screen.Detail.createRoute(
                                        itemId = deepLink.id,
                                        itemType = deepLink.type,
                                        addonBaseUrl = deepLink.addonBaseUrl
                                    )
                                ) {
                                    launchSingleTop = true
                                }
                            }
                            is AppDeepLink.Search -> {
                                pendingDeepLinkUrl.value = null
                                // The search screen picks the query up from the bus, as from the phone.
                                remoteCommandBus.get().send(RemoteCommand.Search(deepLink.query))
                                navController.navigate(Screen.Search.route) {
                                    launchSingleTop = true
                                }
                            }
                            is AppDeepLink.AddonInstall -> {
                                // Restricted and read-only profiles are refused inside requestInstall();
                                // otherwise the TV is asked to confirm before anything is installed.
                                val result = deepLinkHandler.get().requestInstall(deepLink.manifestUrl)
                                if (pendingDeepLinkUrl.value == url) {
                                    pendingDeepLinkUrl.value = null
                                }
                                if (result == null) {
                                    navController.navigate(Screen.AddonManager.route) {
                                        launchSingleTop = true
                                    }
                                } else {
                                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                                }
                            }
                            null -> {
                                pendingDeepLinkUrl.value = null
                            }
                        }
                    }

                    val view = LocalView.current
                    LaunchedEffect(currentRoute) {
                        val holder = PerformanceMetricsState.getHolderForHierarchy(view)
                        if (currentRoute != null) {
                            holder.state?.putState("Screen", currentRoute)
                        }
                    }

                    // YouTube is in the sidebar only while this profile is signed in to it. Null until
                    // the sign-in has been read, so a restored YouTube screen isn't closed early.
                    val youTubeSignedIn by remember(youTubeAuthDataStore) {
                        youTubeAuthDataStore.get().isSignedIn
                    }.collectAsStateWithLifecycle(initialValue = null)
                    val parentalRestrictions by parentalControls.activeRestrictions.collectAsStateWithLifecycle()
                    val youTubeInSidebar = youTubeSignedIn == true &&
                        !parentalRestrictions.isRestricted
                    LaunchedEffect(youTubeSignedIn, youTubeInSidebar, currentRoute) {
                        if (youTubeSignedIn == null || youTubeInSidebar) return@LaunchedEffect
                        if (currentRoute == Screen.YouTube.route) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = false }
                                launchSingleTop = true
                            }
                        }
                    }

                    // YouTube Kids (#972) instead, on a kids profile whose parent turned it on in its
                    // kids rules. It needs no YouTube sign-in. Regular YouTube stays hidden there.
                    // Null until the profile and its rules have loaded, so a restored YouTube Kids
                    // screen isn't closed on the defaults read before them.
                    val youTubeKidsEnabled by parentalControls.youTubeKidsEnabled.collectAsStateWithLifecycle()
                    val youTubeKidsInSidebar = youTubeKidsEnabled == true
                    LaunchedEffect(youTubeKidsEnabled, currentRoute) {
                        if (youTubeKidsEnabled != false) return@LaunchedEffect
                        if (currentRoute == Screen.YouTubeKids.route) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = false }
                                launchSingleTop = true
                            }
                        }
                    }

                    // Live TV, like YouTube, is in the sidebar only when the profile turned it on and
                    // there is a source: a live-TV addon, or a media server with channels (#660).
                    val liveTvEnabled by remember(liveTvSettings) { liveTvSettings.get().enabled }
                        .collectAsStateWithLifecycle(initialValue = null)
                    val liveTvHasSources by remember(liveTvRepository) {
                        liveTvRepository.get().hasSources
                    }.collectAsStateWithLifecycle(initialValue = null)
                    // Servers are only asked about Live TV once a profile has turned it on.
                    LaunchedEffect(liveTvEnabled) {
                        if (liveTvEnabled == true) liveTvRepository.get().probeServers()
                    }
                    val liveTvInSidebar = liveTvEnabled == true && liveTvHasSources == true &&
                        !parentalRestrictions.isRestricted
                    LaunchedEffect(liveTvEnabled, liveTvHasSources, liveTvInSidebar, currentRoute) {
                        if (liveTvEnabled == null || liveTvHasSources == null || liveTvInSidebar) return@LaunchedEffect
                        if (currentRoute == Screen.LiveTv.route) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = false }
                                launchSingleTop = true
                            }
                        }
                    }

                    // Servers is in the sidebar while a media server is enabled: browsing a
                    // server's libraries used to be a Library tab that came and went the same way.
                    val serversState by remember(serverRepository) { serverRepository.get().uiState }
                        .collectAsStateWithLifecycle()
                    val serversInSidebar = serversState.enabledConnections.isNotEmpty()
                    // Servers restored before the profile's servers are read waits for them,
                    // rather than leaving the page over a list that hasn't loaded yet.
                    LaunchedEffect(serversInSidebar, serversState.loaded, currentRoute) {
                        if (serversState.loaded && !serversInSidebar && currentRoute == Screen.Servers.route) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = false }
                                launchSingleTop = true
                            }
                        }
                    }

                    // Discover and the Library can be hidden to keep the sidebar short. Hidden from the
                    // website while open here, the page gives way to Home like the others.
                    val discoverInSidebar = mainUiPrefs.sidebarDiscoverShown
                    val libraryInSidebar = mainUiPrefs.sidebarLibraryShown
                    LaunchedEffect(discoverInSidebar, libraryInSidebar, currentRoute) {
                        val hidden = (!discoverInSidebar && currentRoute == Screen.Discover.route) ||
                            (!libraryInSidebar && currentRoute == Screen.Library.route)
                        if (hidden) {
                            navController.navigate(Screen.Home.route) {
                                popUpTo(navController.graph.startDestinationId) { saveState = false }
                                launchSingleTop = true
                            }
                        }
                    }

                    val rootRoutes = remember(youTubeInSidebar, youTubeKidsInSidebar, liveTvInSidebar, serversInSidebar) {
                        buildSet {
                            add(Screen.Home.route)
                            add(Screen.Search.route)
                            add(Screen.Discover.route)
                            add(Screen.Library.route)
                            if (serversInSidebar) {
                                add(Screen.Servers.route)
                            }
                            add(Screen.Settings.route)
                            if (youTubeInSidebar) {
                                add(Screen.YouTube.route)
                            }
                            if (youTubeKidsInSidebar) {
                                add(Screen.YouTubeKids.route)
                            }
                            if (liveTvInSidebar) {
                                add(Screen.LiveTv.route)
                            }
                        }
                    }

                    val strNavHome = stringResource(R.string.nav_home)
                    val strNavDiscover = stringResource(R.string.nav_discover)
                    val strNavSearch = stringResource(R.string.nav_search)
                    val strNavLibrary = stringResource(R.string.nav_library)
                    val strNavSettings = stringResource(R.string.nav_settings)
                    val strNavYouTube = stringResource(R.string.nav_youtube)
                    val strNavYouTubeKids = stringResource(R.string.nav_youtube_kids)
                    val strNavLiveTv = stringResource(R.string.nav_live_tv)
                    val strNavServers = stringResource(R.string.library_source_servers)
                    val drawerItems = remember(
                        strNavHome,
                        strNavDiscover,
                        strNavSearch,
                        strNavLibrary,
                        strNavSettings,
                        strNavYouTube,
                        youTubeInSidebar,
                        strNavYouTubeKids,
                        youTubeKidsInSidebar,
                        strNavLiveTv,
                        liveTvInSidebar,
                        strNavServers,
                        serversInSidebar,
                        discoverInSidebar,
                        libraryInSidebar
                    ) {
                        buildList {
                            add(
                                DrawerItem(
                                    route = Screen.Home.route,
                                    label = strNavHome,
                                    icon = Icons.Default.Home
                                )
                            )
                            add(
                                DrawerItem(
                                    route = Screen.Search.route,
                                    label = strNavSearch,
                                    icon = Icons.Default.Search
                                )
                            )
                            if (discoverInSidebar) {
                                add(
                                    DrawerItem(
                                        route = Screen.Discover.route,
                                        label = strNavDiscover,
                                        icon = Icons.Default.Explore
                                    )
                                )
                            }
                            if (libraryInSidebar) {
                                add(
                                    DrawerItem(
                                        route = Screen.Library.route,
                                        label = strNavLibrary,
                                        icon = Icons.Default.VideoLibrary
                                    )
                                )
                            }
                            if (serversInSidebar) {
                                add(
                                    DrawerItem(
                                        route = Screen.Servers.route,
                                        label = strNavServers,
                                        icon = Icons.Default.Dns
                                    )
                                )
                            }
                            if (youTubeInSidebar) {
                                add(
                                    DrawerItem(
                                        route = Screen.YouTube.route,
                                        label = strNavYouTube,
                                        iconRes = R.raw.sidebar_youtube
                                    )
                                )
                            }
                            if (youTubeKidsInSidebar) {
                                add(
                                    DrawerItem(
                                        route = Screen.YouTubeKids.route,
                                        label = strNavYouTubeKids,
                                        iconRes = R.raw.sidebar_youtube
                                    )
                                )
                            }
                            if (liveTvInSidebar) {
                                add(
                                    DrawerItem(
                                        route = Screen.LiveTv.route,
                                        label = strNavLiveTv,
                                        icon = Icons.Default.LiveTv
                                    )
                                )
                            }
                            add(
                                DrawerItem(
                                    route = Screen.Settings.route,
                                    label = strNavSettings,
                                    icon = Icons.Default.Settings
                                )
                            )
                        }
                    }
                    val selectedDrawerRoute = drawerItems.firstOrNull { item ->
                        currentRoute == item.route || currentRoute?.startsWith("${item.route}/") == true
                    }?.route
                    val selectedDrawerItem = drawerItems.firstOrNull { it.route == selectedDrawerRoute } ?: drawerItems.first()

                    val confirmExitEnabled by profileManager.confirmExitEnabled.collectAsStateWithLifecycle()
                    var backPressedOnce by remember { mutableStateOf(false) }
                    LaunchedEffect(backPressedOnce) {
                        if (backPressedOnce) {
                            delay(2000L)
                            backPressedOnce = false
                        }
                    }
                    val handleExitApp: () -> Unit = {
                        if (!confirmExitEnabled || backPressedOnce) {
                            finishAffinity()
                            finishAndRemoveTask()
                            if (confirmExitEnabled) {
                                // Kill the process to free RAM on low-memory devices.
                                android.os.Process.killProcess(android.os.Process.myPid())
                            }
                        } else {
                            backPressedOnce = true
                            Toast.makeText(this@MainActivity, getString(R.string.confirm_exit_toast), Toast.LENGTH_SHORT).show()
                        }
                    }

                    val updateViewModel: UpdateViewModel = hiltViewModel(this@MainActivity)
                    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()
                    val updateBannerState = updateState.copy(
                        showBanner = updateState.showBanner && currentRoute?.startsWith("player/") != true
                    )

                    UpdateBannerHost(
                        state = updateBannerState,
                        onDismissBanner = updateViewModel::dismissBanner,
                        onDownload = updateViewModel::downloadUpdate,
                        onCancelDownload = updateViewModel::cancelDownload,
                        onInstall = updateViewModel::installUpdateOrRequestPermission,
                        onDismissUnknownSources = updateViewModel::dismissUnknownSourcesDialog,
                        onOpenUnknownSources = updateViewModel::openUnknownSourcesSettings,
                        onFeedbackShown = updateViewModel::consumeFeedbackMessage,
                        // Over Home only, once the startup splash has finished: never over the
                        // player, first-run setup or a screen someone is in the middle of.
                        whatsNewAllowed = currentRoute == Screen.Home.route &&
                            (!startupSplashEnabled || startupLoadingState.complete),
                        onDismissWhatsNew = updateViewModel::dismissWhatsNew,
                        onLoadInstalledNotes = updateViewModel::loadInstalledNotes
                    ) {
                        val switchProfileNow = {
                            startupSession++
                            splashTriggered = false
                            profileSwitchedManually = true
                            focusedSplashColor = null
                            focusedSplashBgUrl = null
                            focusedSplashCacheKey = null
                            focusedSplashTheme = null
                            hasSelectedProfileThisSession = false
                        }
                        com.fetch.tv.ui.screens.profile.ParentalGateHost {
                        // Leaving a restricted profile needs the parent PIN.
                        val parentalGate = com.fetch.tv.ui.screens.profile.LocalParentalGate.current
                        val handleSwitchProfile: () -> Unit = { parentalGate.runGuarded(switchProfileNow) }
                        Box(modifier = Modifier.fillMaxSize()) {
                            FetchSidebarScaffold(
                                longPressBackHeld = longPressBackHeld,
                                navController = navController,
                                navViewModelStoreOwner = navViewModelStoreOwner,
                                startDestination = startDestination,
                                currentRoute = currentRoute,
                                rootRoutes = rootRoutes,
                                drawerItems = drawerItems,
                                selectedDrawerRoute = selectedDrawerRoute,
                                sidebarCollapsed = sidebarCollapsed,
                                hideBuiltInHeaders = false,
                                activeProfileName = activeProfile?.name ?: "",
                                activeProfileColorHex = activeProfile?.avatarColorHex ?: com.fetch.tv.domain.model.PROFILE_AVATAR_COLORS[1],
                                activeProfileAvatarImageUrl = activeProfileAvatarImageUrl,
                                showProfileSelector = profiles.size > 1,
                                kidsProfile = parentalRestrictions.isKidsProfile,
                                onSwitchProfile = handleSwitchProfile,
                                onNavigate = { optimisticRoute = it },
                                onExitApp = handleExitApp
                            )

                            val autoNextOverlay by externalPlaybackTracker.autoNextOverlay.collectAsStateWithLifecycle()
                            autoNextOverlay?.let { ov ->
                                com.fetch.tv.ui.screens.player.LoadingOverlay(
                                    visible = true,
                                    backdropUrl = ov.backdrop,
                                    logoUrl = ov.logo,
                                    title = ov.title,
                                    message = ov.message ?: stringResource(R.string.external_auto_next_loading),
                                    progress = ov.progress,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            val isTrailerPlaying by trailerPlayerPool.isTrailerPlaying.collectAsStateWithLifecycle()
                            // The YouTube player, paused or not: ambient mode would close it (#743).
                            val isYouTubeShowing by com.fetch.tv.ui.screens.youtube.YouTubePlayerPresence.isShowing
                                .collectAsStateWithLifecycle()
                            LaunchedEffect(isTrailerPlaying, isYouTubeShowing) {
                                if (!isTrailerPlaying && !isYouTubeShowing) ambientIdleController.onInteraction()
                            }
                            AmbientModeHost(
                                controller = ambientIdleController,
                                allowed = currentRoute?.startsWith("player/") != true &&
                                    autoNextOverlay == null &&
                                    !isTrailerPlaying &&
                                    !isYouTubeShowing,
                                onShown = { trailerPlayerPool.stop() }
                            )
                            // A programme with a reminder has started (#1680): ask over whatever is on
                            // screen, once the startup splash has finished.
                            if (!startupSplashEnabled || startupLoadingState.complete) {
                                com.fetch.tv.ui.screens.livetv.LiveTvReminderPrompt(liveTvReminders.get(), navController)
                            }
                        }
                        }
                    }
                }
                    // Ask a helper: while someone is helping from the website, the TV says so.
                    // Shown over everything, the player too: it says someone else can change things.
                    com.fetch.tv.ui.help.HelperBanner(controller = helpSessionController.get())
            }
        }
    }

                    LaunchedEffect(startupDestination, startupLoadingState) {
                        if (startupDestination == StartupDestination.Content) {
                            startupLoadingState.complete = true
                        }
                    }
                    val showSplash = shouldShowStartupSplash(
                        enabled = startupSplashEnabled,
                        complete = startupLoadingState.complete,
                        destination = startupDestination
                    )
                    val splashFade = animateFloatAsState(
                        targetValue = if (showSplash) 1f else 0f,
                        animationSpec = if (showSplash) {
                            snap()
                        } else {
                            tween(
                                durationMillis = FetchMotion.tokens.durations.splashExit,
                                easing = FetchMotion.tokens.easings.out
                            )
                        },
                        label = "startupSplashAlpha"
                    )
                    // Composition only needs to know whether the splash is still up; the alpha is read
                    // in the draw layer, so the fade doesn't recompose this scope on every frame.
                    val splashFadeVisible by remember { derivedStateOf { splashFade.value > 0f } }
                    val splashOnScreen = showSplash || splashFadeVisible
                    LaunchedEffect(splashOnScreen, startupDestination) {
                        if (!splashOnScreen && startupDestination != StartupDestination.ProfileSelection) {
                            focusedSplashColor = null
                            focusedSplashBgUrl = null
                            focusedSplashCacheKey = null
                            focusedSplashTheme = null
                        }
                    }
                    if (splashOnScreen) {
                        com.fetch.tv.ui.components.StartupSplashScreen(
                            profileColorHex = splashBackground.profileColorHex,
                            profileBackgroundUrl = splashBackground.backgroundUrl,
                            backgroundCacheKey = splashBackground.backgroundCacheKey,
                            brandWordmarkRes = splashBackground.brandWordmarkRes,
                            modifier = Modifier.graphicsLayer {
                                alpha = if (showSplash) 1f else splashFade.value
                            }
                        )
                    }
                    }
                }
                }
            }
        }

        // Debug builds only: in release it cost a listener on every frame and a formatted log
        // line for every janky one, which nobody reads (#454). Measure release frame timing with
        // FrameTimingBenchmark instead (docs/performance.md, section 4).
        if (BuildConfig.IS_DEBUG_BUILD) {
            jankStats = JankStats.createAndTrack(window) { frameData ->
                if (frameData.isJank) {
                    Log.w(
                        "JankStats",
                        "JANK: ${frameData.frameDurationUiNanos / 1_000_000}ms | states: ${frameData.states}"
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ambientIdleController.dismiss()
        if (::jankStats.isInitialized) jankStats.isTrackingEnabled = true
        val refreshIntent = if (isFirstResumeAfterCreate) {
            isFirstResumeAfterCreate = false
            TrackingRefreshIntent.INVALIDATED
        } else {
            TrackingRefreshIntent.AUTOMATIC
        }
        if (firstFrameDrawn) {
            refreshOnResume(refreshIntent)
        } else {
            // A cold start resumes before anything is drawn. Building the website sync and
            // tracking graphs then would delay the first frame, so wait for it. An INVALIDATED
            // refresh already waiting is stronger than a later AUTOMATIC one, so it is kept.
            pendingResumeRefresh = pendingResumeRefresh ?: refreshIntent
        }
    }

    private fun refreshOnResume(refreshIntent: TrackingRefreshIntent) {
        lifecycleScope.launch {
            fetchWebsiteSyncService.get().requestSync()
        }
        lifecycleScope.launch {
            trackingProgressRefreshCoordinator.get().refreshConnected(refreshIntent)
        }
        // Watched marks a tracker didn't take last time (#619).
        scrobbleOutbox.get().requestDrain()
        // Ratings made while a tracker couldn't be reached (#652).
        titleRatings.get().requestDrain()
    }

    /**
     * Sets [firstFrameDrawn] after the window's first draw and runs the resume refresh that was
     * waiting for it. The work is posted rather than run inside onDraw, which may not change the
     * view tree (removing the listener included), and so runs once that frame is done.
     */
    private fun watchForFirstFrame() {
        val decorView = window?.decorView ?: run {
            firstFrameDrawn = true
            return
        }
        val listener = object : android.view.ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                decorView.post {
                    if (firstFrameDrawn) return@post
                    firstFrameDrawn = true
                    decorView.viewTreeObserver.removeOnDrawListener(this)
                    val pending = pendingResumeRefresh ?: return@post
                    pendingResumeRefresh = null
                    refreshOnResume(pending)
                }
            }
        }
        decorView.viewTreeObserver.addOnDrawListener(listener)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLinkIntent(intent)
        captureLaunchIntent(intent)
    }

    private fun captureDeepLinkIntent(intent: Intent?) {
        // The system search and the Assistant send ACTION_SEARCH with the words as an extra;
        // "Play … on Fetch" sends MEDIA_PLAY_FROM_SEARCH the same way (#768). Either opens the
        // search for those words. A play request with no words just opens Fetch.
        if (intent?.action == Intent.ACTION_SEARCH ||
            intent?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
        ) {
            val query = intent.getStringExtra(android.app.SearchManager.QUERY)?.trim()?.takeIf(String::isNotBlank) ?: return
            pendingDeepLinkUrl.value = DeepLinkParser.searchUrl(query)
            return
        }
        val url = intent?.dataString?.trim()?.takeIf(String::isNotBlank) ?: return
        pendingDeepLinkUrl.value = url
    }

    private fun captureLaunchIntent(intent: Intent?) {
        val contentId = intent?.getStringExtra("contentId") ?: return
        val launchMode = intent.getStringExtra("launchMode") ?: return
        if (launchMode != "stream") return
        pendingLaunchIntent.value = intent
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCH_PENDING, launchExtrasPending || pendingLaunchIntent.value != null)
        outState.putBoolean(STATE_DEEP_LINK_PENDING, pendingDeepLinkUrl.value != null)
    }

    override fun onPause() {
        super.onPause()
        if (::jankStats.isInitialized) jankStats.isTrackingEnabled = false
    }

    // Intercept Back at the Activity level, before any Compose BackHandler, so the auto-next loader
    // can always be dismissed. Compose back-dispatch ordering kept putting the destination screen's
    // handler above the loader's, so Back never reached it.
    // Tracks whether a long-press Back sequence is in progress. When true, all Back
    // key events are consumed at the Activity level so that repeated DOWN events from a
    // held Back key don't cascade through Compose BackHandlers (e.g. opening the sidebar
    // and then immediately exiting the app).
    val longPressBackHeld = mutableStateOf(false)

    private val ambientIdleController = AmbientIdleController()

    override fun onUserInteraction() {
        super.onUserInteraction()
        ambientIdleController.onInteraction()
    }

    private fun injectRemoteKey(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        dispatchRemoteKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        dispatchRemoteKeyEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0))
    }

    /** Types [text] into the focused field. Characters the virtual keymap can't produce are skipped. */
    private fun injectRemoteText(text: String) {
        val keyMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        text.forEach { character ->
            keyMap.getEvents(charArrayOf(character))?.forEach { dispatchRemoteKeyEvent(it) }
        }
    }

    /**
     * Phone-remote input goes to an open dialog's window when there is one: a dialog is a window of
     * its own, so events sent to the activity never reached a field in it (#901).
     */
    private fun dispatchRemoteKeyEvent(event: KeyEvent) {
        val dialogView = com.fetch.tv.core.remote.RemoteKeyTargets.current()
        if (dialogView != null) dialogView.rootView.dispatchKeyEvent(event) else dispatchKeyEvent(event)
    }

    // Activity.dispatchKeyEvent is public framework API. androidx.core's ComponentActivity
    // re-declares it @RestrictTo, so lint flags this override and its super call as
    // RestrictedApi; that is a lint false positive.
    // GestureBackNavigation: the Back intercepts below must run before every Compose
    // BackHandler (see longPressBackHeld above), and they consume the raw DOWN repeats of a
    // held Back. An OnBackPressedCallback can do neither: the most recently registered
    // callback wins, and it sees only the completed Back.
    @SuppressLint("RestrictedApi", "GestureBackNavigation")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ambientIdleController.consumeKeyEvent(event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (longPressBackHeld.value) {
                if (event.action == KeyEvent.ACTION_UP) longPressBackHeld.value = false
                return true
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            externalPlaybackTracker.autoNextOverlay.value != null
        ) {
            if (event.action == KeyEvent.ACTION_UP) {
                Log.d("ExtAutoNext", "dispatchKeyEvent BACK -> dismissAutoNextOverlay (loader showing)")
                externalPlaybackTracker.dismissAutoNextOverlay()
            }
            return true
        }
        // A trailer is playing (a focused poster, the hero, a detail backdrop): the sound key flips
        // its sound in place, without restarting it (#747).
        if (com.fetch.tv.core.player.TrailerSound.isToggleKey(event.keyCode) &&
            trailerPlayerPool.isTrailerPlaying.value
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                trailerPlayerPool.toggleSound(currentlyMuted = trailerPlayerPool.isPlayingMuted())
            }
            return true
        }
        // Released while its press was turned into OK: release OK too, so the card's click lands.
        if (event.action == KeyEvent.ACTION_UP && playKeyDownTranslated && playKeyAsSelect(event) != null) {
            playKeyDownTranslated = false
            if (super.dispatchKeyEvent(event)) return true
            return super.dispatchKeyEvent(playKeyAsSelect(event)!!)
        }
        if (super.dispatchKeyEvent(event)) return true
        // On browse screens nothing takes Play/Pause, so it opens the focused card like OK does.
        // The player and detail screens handle these keys themselves and never get here. Only a
        // press nobody took is turned into OK, so a stray release can't click anything.
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val playAsSelect = playKeyAsSelect(event) ?: return false
        val handled = super.dispatchKeyEvent(playAsSelect)
        if (handled && event.repeatCount == 0) playKeyDownTranslated = true
        return handled
    }

    /** True between a Play/Pause press turned into OK and its release. */
    private var playKeyDownTranslated = false

    private fun playKeyAsSelect(event: KeyEvent): KeyEvent? {
        if (event.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && event.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY) return null
        return KeyEvent(
            event.downTime,
            event.eventTime,
            event.action,
            KeyEvent.KEYCODE_DPAD_CENTER,
            event.repeatCount,
            event.metaState,
            event.deviceId,
            event.scanCode,
            event.flags,
            event.source
        )
    }

    override fun onStart() {
        // Returning from an external player: raise the auto-next loader before the player's
        // result is dispatched and before the window repaints, so the transition shows the
        // loader instantly with no episode-list flash. No-op unless a series episode is being
        // tracked; onActivityResult keeps it for a completion or dismisses it otherwise.
        externalPlaybackTracker.raiseAutoNextOverlayOnReturn()
        super.onStart()
        AppForeground.set(true)
    }

    override fun onStop() {
        externalPlaybackTracker.onExternalPlayerCoveredApp()
        super.onStop()
        AppForeground.set(false)
        // Leaving the app or turning the screen off ends a parent's unlock on a kids profile.
        parentalControls.lockGate()
        // Going to the background also reconciles the launcher's Continue Watching channel
        // once, so Projectivy repaints it with fresh progress: AndroidTvChannelSyncService
        // follows AppForeground for that.
    }
}

@Composable
private fun SidebarFocusRecoveryEffect(
    drawerItems: List<DrawerItem>,
    selectedDrawerRoute: String?,
    drawerItemFocusRequesters: Map<String, FocusRequester>,
    sidebarOwnsFocus: Boolean
) {
    LaunchedEffect(drawerItems, sidebarOwnsFocus, selectedDrawerRoute) {
        if (!sidebarOwnsFocus) {
            return@LaunchedEffect
        }
        if (selectedDrawerRoute != null && drawerItems.any { it.route == selectedDrawerRoute }) {
            return@LaunchedEffect
        }
        val fallbackRoute = drawerItems.firstOrNull()?.route ?: return@LaunchedEffect
        val requester = drawerItemFocusRequesters[fallbackRoute] ?: return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        runCatching { requester.requestFocus() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
/**
 * Fetch's sidebar: a column of round icons that floats over the left edge of the root screens.
 * The current page keeps an accent fill; when focus moves in, the focused icon shows its label
 * beside it. Back or Left opens it, Right or picking a page closes it.
 */
@Composable
private fun FetchSidebarScaffold(
    longPressBackHeld: MutableState<Boolean>,
    navController: NavHostController,
    navViewModelStoreOwner: ViewModelStoreOwner,
    startDestination: String,
    currentRoute: String?,
    rootRoutes: Set<String>,
    drawerItems: List<DrawerItem>,
    selectedDrawerRoute: String?,
    sidebarCollapsed: Boolean,
    hideBuiltInHeaders: Boolean,
    activeProfileName: String,
    activeProfileColorHex: String,
    activeProfileAvatarImageUrl: String?,
    showProfileSelector: Boolean,
    kidsProfile: Boolean,
    onSwitchProfile: () -> Unit,
    onNavigate: (String) -> Unit,
    onExitApp: () -> Unit
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerItemFocusRequesters = rememberDrawerItemFocusRequesters(drawerItems)
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val showSidebar = currentRoute in rootRoutes

    LaunchedEffect(currentRoute) {
        longPressBackHeld.value = false
        drawerState.setValue(DrawerValue.Closed)
    }

    val sidebarTokens = FetchComponents.tokens.sidebar
    val profileButtonLabel = if (kidsProfile) stringResource(R.string.sidebar_switch_profile) else activeProfileName
    val closedDrawerWidth = if (sidebarCollapsed) FetchTheme.spacing.none else sidebarTokens.collapsedWidth
    val openDrawerWidth = sidebarTokens.expandedWidth

    val focusManager = LocalFocusManager.current
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val contentFocusRequester = remember { FocusRequester() }
    var pendingContentFocusTransfer by remember { mutableStateOf(false) }
    // The page area, which remembers its last focused item (focusRestorer below), so closing
    // the rail with Right can put focus back where the user left it.
    val contentRestoreRequester = remember { FocusRequester() }
    var pendingContentFocusRestore by remember { mutableStateOf(false) }
    var pendingSidebarFocusRequest by remember { mutableStateOf(false) }


    // Back on a sidebar page: see rootBackAction. Only Home with the sidebar open leaves the app.
    BackHandler(enabled = currentRoute in rootRoutes) {
        val sidebarOpen = drawerState.currentValue == DrawerValue.Open
        if (sidebarOpen && longPressBackHeld.value) return@BackHandler
        when (
            rootBackAction(
                currentRoute = currentRoute,
                previousRoute = navController.previousBackStackEntry?.destination?.route,
                sidebarOpen = sidebarOpen
            )
        ) {
            RootBackAction.OPEN_SIDEBAR -> {
                pendingSidebarFocusRequest = true
                drawerState.setValue(DrawerValue.Open)
            }
            RootBackAction.CLOSE_SIDEBAR -> {
                // Move focus into the page while the sidebar item still has it; the rail's buttons
                // stop being focusable once it closes. Home has a requester to fall back on.
                val movedIntoPage = focusManager.moveFocus(
                    if (isRtl) FocusDirection.Left else FocusDirection.Right
                )
                pendingContentFocusTransfer = !movedIntoPage
                drawerState.setValue(DrawerValue.Closed)
            }
            RootBackAction.POP -> navController.popBackStack()
            RootBackAction.GO_HOME -> navigateToDrawerRoute(navController, currentRoute, Screen.Home.route)
            RootBackAction.EXIT -> onExitApp()
        }
    }

    LaunchedEffect(drawerState.currentValue, pendingContentFocusTransfer) {
        if (!pendingContentFocusTransfer || drawerState.currentValue != DrawerValue.Closed) {
            return@LaunchedEffect
        }
        repeat(2) { withFrameNanos { } }
        runCatching { contentFocusRequester.requestFocus() }
        pendingContentFocusTransfer = false
    }

    // Right closes the rail; focus goes back to the page's last focused item (or the page's
    // entry focus when it has none), so nothing is left focused on a collapsed or hidden rail.
    LaunchedEffect(drawerState.currentValue, pendingContentFocusRestore) {
        if (!pendingContentFocusRestore || drawerState.currentValue != DrawerValue.Closed) {
            return@LaunchedEffect
        }
        // Cleared on cancellation too: a rail reopened mid-restore must not pull focus to the
        // page on some later, unrelated close.
        try {
            val restored = contentRestoreRequester.requestFocusAfterFrames(frames = 1)
            if (!restored) {
                focusManager.moveFocus(if (isRtl) FocusDirection.Left else FocusDirection.Right)
            }
        } finally {
            pendingContentFocusRestore = false
        }
    }

    LaunchedEffect(drawerState.currentValue, selectedDrawerRoute, showSidebar, pendingSidebarFocusRequest) {
        if (!showSidebar || !pendingSidebarFocusRequest || drawerState.currentValue != DrawerValue.Open) {
            return@LaunchedEffect
        }
        val targetRoute = selectedDrawerRoute ?: drawerItems.firstOrNull()?.route ?: run {
            pendingSidebarFocusRequest = false
            return@LaunchedEffect
        }
        val requester = drawerItemFocusRequesters[targetRoute] ?: run {
            pendingSidebarFocusRequest = false
            return@LaunchedEffect
        }
        repeat(2) { withFrameNanos { } }
        runCatching { requester.requestFocus() }
        pendingSidebarFocusRequest = false
    }

    SidebarFocusRecoveryEffect(
        drawerItems = drawerItems,
        selectedDrawerRoute = selectedDrawerRoute,
        drawerItemFocusRequesters = drawerItemFocusRequesters,
        sidebarOwnsFocus = showSidebar && drawerState.currentValue == DrawerValue.Open
    )

    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimBrush = sidebarScrimBrush(FetchTheme.colors.Background, FetchTheme.focus.railContentDim),
        drawerContent = { drawerValue ->
            if (showSidebar) {
                val isExpanded = drawerValue == DrawerValue.Open
                val drawerWidth = if (isExpanded) openDrawerWidth else closedDrawerWidth
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(drawerWidth)
                        .background(
                            Brush.horizontalGradient(
                                0f to FetchTheme.colors.Background.copy(alpha = if (isExpanded) 0f else 0.85f),
                                1f to Color.Transparent
                            )
                        )
                        .selectableGroup()
                        .sidebarFocusEntry(selectedDrawerRoute?.let(drawerItemFocusRequesters::get))
                        .onPreviewKeyEvent { keyEvent ->
                            val closeKey = if (isRtl) Key.DirectionLeft else Key.DirectionRight
                            if (keyEvent.key == closeKey && keyEvent.type == KeyEventType.KeyDown) {
                                drawerState.setValue(DrawerValue.Closed)
                                pendingContentFocusTransfer = false
                                pendingContentFocusRestore = true
                                true
                            } else {
                                false
                            }
                        }
                ) {
                    // The logo, above the rail on every root page: the dog alone while the rail is
                    // narrow (the name at that size was too small to read across a room), and the
                    // dot-matrix name beside it once the rail opens. Both follow the theme's colour.
                    //
                    // The logo and the buttons share one column: the buttons are centred in the
                    // height left under the logo, not in the whole screen, so a long rail (Live TV,
                    // YouTube and a profile on a 540dp-tall Fire TV) never runs up into the logo.
                    // Taller still than that space, the buttons scroll with focus.
                    Column(modifier = Modifier.fillMaxHeight()) {
                    Row(
                        modifier = Modifier
                            .padding(start = sidebarTokens.floatingInset + FetchTheme.spacing.xs, top = FetchTheme.spacing.xl),
                        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FetchMark(size = FetchTheme.sizes.controls.icon - FetchTheme.spacing.xs)
                        if (isExpanded) FetchWordmark()
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = FetchTheme.spacing.md, bottom = sidebarTokens.floatingInset),
                        contentAlignment = Alignment.CenterStart
                    ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(start = sidebarTokens.floatingInset),
                        verticalArrangement = Arrangement.spacedBy(sidebarTokens.floatingGap),
                        horizontalAlignment = Alignment.Start
                    ) {
                        val profileButton: @Composable () -> Unit = {
                            FloatingSidebarButton(
                                label = profileButtonLabel,
                                selected = false,
                                expanded = isExpanded,
                                onClick = {
                                    onSwitchProfile()
                                    drawerState.setValue(DrawerValue.Closed)
                                }
                            ) { _ ->
                                ProfileAvatarCircle(
                                    name = activeProfileName,
                                    colorHex = activeProfileColorHex,
                                    size = FetchTheme.sizes.controls.icon - FetchTheme.spacing.xs,
                                    avatarImageUrl = activeProfileAvatarImageUrl,
                                    imageCrossfade = false
                                )
                            }
                        }
                        // A kids profile has the way back to a parent first, where it's easy to find.
                        // Leaving still asks for the parent PIN.
                        if (kidsProfile && activeProfileName.isNotEmpty()) {
                            profileButton()
                            Spacer(modifier = Modifier.height(sidebarTokens.floatingGap))
                        }
                        drawerItems.forEach { item ->
                            key(item.route) {
                                FloatingSidebarButton(
                                    label = item.label,
                                    selected = selectedDrawerRoute == item.route,
                                    expanded = isExpanded,
                                    onClick = {
                                        keyboardController?.hide()
                                        onNavigate(item.route)
                                        navigateToDrawerRoute(
                                            navController = navController,
                                            currentRoute = currentRoute,
                                            targetRoute = item.route
                                        )
                                        drawerState.setValue(DrawerValue.Closed)
                                        pendingContentFocusTransfer = currentRoute == item.route
                                    },
                                    modifier = Modifier.focusRequester(
                                        drawerItemFocusRequesters.getValue(item.route)
                                    )
                                ) { tint ->
                                    DrawerItemIcon(
                                        iconRes = item.iconRes,
                                        icon = item.icon,
                                        tint = tint,
                                        brush = null,
                                        modifier = Modifier.size(sidebarTokens.iconSize)
                                    )
                                }
                            }
                        }
                        if (!kidsProfile && showProfileSelector && activeProfileName.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(sidebarTokens.floatingGap))
                            profileButton()
                        }
                    }
                    }
                    }
                }
            }
        }
    ) {
        // Snaps on purpose: animating this padding re-laid-out both screens of the NavHost
        // crossfade every frame, and the crossfade already covers the change.
        val contentStartPadding = if (showSidebar && !sidebarCollapsed) {
            sidebarTokens.contentOffset
        } else {
            FetchTheme.spacing.none
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = contentStartPadding)
                .onPreviewKeyEvent { keyEvent ->
                    // Long-press Back on a root route directly opens the sidebar,
                    // bypassing the "scroll row to start" BackHandler in home content.
                    if (keyEvent.key == Key.Back) {
                        if (
                            keyEvent.type == KeyEventType.KeyDown &&
                            showSidebar &&
                            drawerState.currentValue == DrawerValue.Closed &&
                            currentRoute in rootRoutes &&
                            keyEvent.nativeKeyEvent.isLongPress
                        ) {
                            if (!longPressBackHeld.value) {
                                longPressBackHeld.value = true
                                pendingSidebarFocusRequest = true
                                drawerState.setValue(DrawerValue.Open)
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (longPressBackHeld.value) {
                            if (keyEvent.type == KeyEventType.KeyUp) longPressBackHeld.value = false
                            return@onPreviewKeyEvent true
                        }
                    }
                    false
                }
                .onKeyEvent { keyEvent ->
                    val openKey = if (isRtl) Key.DirectionRight else Key.DirectionLeft
                    if (
                        showSidebar &&
                        drawerState.currentValue == DrawerValue.Closed &&
                        keyEvent.type == KeyEventType.KeyDown &&
                        keyEvent.key == openKey
                    ) {
                        if (focusManager.moveFocus(if (isRtl) FocusDirection.Right else FocusDirection.Left)) {
                            true
                        } else {
                            pendingSidebarFocusRequest = true
                            drawerState.setValue(DrawerValue.Open)
                            true
                        }
                    } else {
                        false
                    }
                }
                .focusRequester(contentRestoreRequester)
                .focusRestorer()
                .focusGroup()
        ) {
            CompositionLocalProvider(
                LocalSidebarExpanded provides (drawerState.currentValue == DrawerValue.Open),
                LocalContentFocusRequester provides contentFocusRequester,
                LocalViewModelStoreOwner provides navViewModelStoreOwner
            ) {
                FetchNavHost(
                    navController = navController,
                    startDestination = startDestination,
                    hideBuiltInHeaders = hideBuiltInHeaders
                )
            }
        }
    }
}

private fun navigateToDrawerRoute(
    navController: NavHostController,
    currentRoute: String?,
    targetRoute: String
) {
    if (currentRoute == targetRoute) {
        if (targetRoute == Screen.Home.route) {
            // Scroll Home to top by clearing saved focus/scroll state on the ViewModel.
            val homeEntry = try {
                navController.getBackStackEntry(Screen.Home.route)
            } catch (_: IllegalArgumentException) {
                // "home" not yet on the back stack (e.g. nav graph not fully initialized).
                return
            }
            val homeViewModel = androidx.lifecycle.ViewModelProvider(homeEntry)[com.fetch.tv.ui.screens.home.HomeViewModel::class.java]
            homeViewModel.requestScrollToTop()
        }
        return
    }
    try {
        navController.navigate(targetRoute) {
            popUpTo(navController.graph.startDestinationId) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    } catch (e: IllegalArgumentException) {
        Log.w("FetchNavigation", "Route not found in nav graph: $targetRoute", e)
    }
}

@Composable
private fun DrawerItemIcon(
    iconRes: Int?,
    icon: ImageVector?,
    modifier: Modifier = Modifier,
    tint: Color = androidx.tv.material3.LocalContentColor.current,
    brush: Brush? = null
) {
    val iconModifier = if (brush == null) {
        modifier
    } else {
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                onDrawWithContent {
                    drawContent()
                    drawRect(brush = brush, blendMode = BlendMode.SrcIn)
                }
            }
    }
    val iconTint = if (brush == null) tint else Color.White
    when {
        icon != null -> Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = iconModifier
        )

        iconRes != null -> Icon(
            painter = rememberRawSvgPainter(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = iconModifier
        )
    }
}

object LocaleCache {
    const val UNSET = "__UNSET__"

    @Volatile
    var localeTag: String = UNSET
}
