@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.fetch.tv.R
import com.fetch.tv.core.tracking.TrackingCapability
import com.fetch.tv.core.tracking.StremioLinkState
import com.fetch.tv.core.tracking.TrackingImportOrigin
import com.fetch.tv.core.tracking.TrackingImportStatus
import com.fetch.tv.core.tracking.TrackingProviderId
import com.fetch.tv.data.local.MoreLikeThisSourcePreference
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.WatchProgressSource
import com.fetch.tv.data.simkl.SimklAnimeIdPreference
import com.fetch.tv.data.simkl.SimklConnectionMode
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.theme.FetchTheme

@Composable
fun TrackingSettingsContent(
    traktViewModel: TraktViewModel = hiltViewModel(),
    simklViewModel: SimklSettingsViewModel = hiltViewModel(),
    mdbListViewModel: MdbListTrackerViewModel = hiltViewModel(),
    trackingViewModel: TrackingSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    essentialMode: Boolean = false
) {
    val traktState by traktViewModel.uiState.collectAsStateWithLifecycle()
    val simklState by simklViewModel.uiState.collectAsStateWithLifecycle()
    val mdbListState by mdbListViewModel.uiState.collectAsStateWithLifecycle()
    val mdbListLibraryLists by mdbListViewModel.libraryLists.collectAsStateWithLifecycle()
    val trackingState by trackingViewModel.uiState.collectAsStateWithLifecycle()
    val importStatus by trackingViewModel.importStatus.collectAsStateWithLifecycle()
    val stremioLink by trackingViewModel.stremioLink.collectAsStateWithLifecycle()
    val aniList by trackingViewModel.aniList.collectAsStateWithLifecycle()
    val mal by trackingViewModel.mal.collectAsStateWithLifecycle()
    var animeDialog by remember { mutableStateOf<AnimeService?>(null) }
    val ownTraktFocusRequester = remember { FocusRequester() }
    val traktFocusRequester = initialFocusRequester ?: ownTraktFocusRequester
    val simklFocusRequester = remember { FocusRequester() }
    val mdbListFocusRequester = remember { FocusRequester() }
    val aniListFocusRequester = remember { FocusRequester() }
    val malFocusRequester = remember { FocusRequester() }
    val libraryFocusRequester = remember { FocusRequester() }
    val watchProgressFocusRequester = remember { FocusRequester() }
    val importFocusRequester = remember { FocusRequester() }
    val continueWatchingFocusRequester = remember { FocusRequester() }
    val moreLikeThisFocusRequester = remember { FocusRequester() }
    val animeIdFocusRequester = remember { FocusRequester() }
    val mdbListLibraryListsFocusRequester = remember { FocusRequester() }

    var activeProvider by remember { mutableStateOf<TrackingProviderId?>(null) }
    var dismissOnConnected by remember { mutableStateOf<TrackingProviderId?>(null) }
    var disconnectProvider by remember { mutableStateOf<TrackingProviderId?>(null) }
    var restoreFocusTarget by remember { mutableStateOf<TrackingFocusTarget?>(null) }
    var showLibrarySourceDialog by remember { mutableStateOf(false) }
    var showWatchProgressDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showDaysCapDialog by remember { mutableStateOf(false) }
    var showMoreLikeThisSourceDialog by remember { mutableStateOf(false) }
    var showAnimeIdDialog by remember { mutableStateOf(false) }
    var showMdbListLibraryListsDialog by remember { mutableStateOf(false) }

    val hasOverlay = activeProvider != null ||
        disconnectProvider != null ||
        showLibrarySourceDialog ||
        showWatchProgressDialog ||
        showImportDialog ||
        stremioLink !is StremioLinkState.Idle ||
        animeDialog != null ||
        importStatus is TrackingImportStatus.Done ||
        importStatus is TrackingImportStatus.Failed ||
        showDaysCapDialog ||
        showMoreLikeThisSourceDialog ||
        showAnimeIdDialog ||
        showMdbListLibraryListsDialog

    LaunchedEffect(
        activeProvider,
        dismissOnConnected,
        traktState.mode,
        simklState.mode,
        mdbListState.isConnected
    ) {
        val connected = when (dismissOnConnected) {
            TrackingProviderId.TRAKT -> traktState.mode == TraktConnectionMode.CONNECTED
            TrackingProviderId.SIMKL -> simklState.mode == SimklConnectionMode.CONNECTED
            TrackingProviderId.MDBLIST -> mdbListState.isConnected
            // Signed in by pairing under Settings → Account, never from here.
            TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL, null -> false
        }
        if (activeProvider == dismissOnConnected && connected) {
            activeProvider = null
            dismissOnConnected = null
        }
    }

    LaunchedEffect(hasOverlay, restoreFocusTarget) {
        val target = restoreFocusTarget ?: return@LaunchedEffect
        if (hasOverlay) return@LaunchedEffect
        // The row is back in the layout once the overlay has gone; wait for frames, not a fixed time.
        val requester = when (target) {
            TrackingFocusTarget.TRAKT -> traktFocusRequester
            TrackingFocusTarget.SIMKL -> simklFocusRequester
            TrackingFocusTarget.MDBLIST -> mdbListFocusRequester
            TrackingFocusTarget.ANILIST -> aniListFocusRequester
            TrackingFocusTarget.MAL -> malFocusRequester
            TrackingFocusTarget.LIBRARY -> libraryFocusRequester
            TrackingFocusTarget.WATCH_PROGRESS -> watchProgressFocusRequester
            TrackingFocusTarget.IMPORT -> importFocusRequester
            TrackingFocusTarget.CONTINUE_WATCHING -> continueWatchingFocusRequester
            TrackingFocusTarget.MORE_LIKE_THIS -> moreLikeThisFocusRequester
            TrackingFocusTarget.ANIME_ID -> animeIdFocusRequester
            TrackingFocusTarget.MDBLIST_LIBRARY_LISTS -> mdbListLibraryListsFocusRequester
        }
        requester.requestFocusAfterFrames(frames = 1)
        restoreFocusTarget = null
    }

    val openProvider: (TrackingProviderId) -> Unit = openProvider@{ provider ->
        restoreFocusTarget = when (provider) {
            TrackingProviderId.TRAKT -> TrackingFocusTarget.TRAKT
            TrackingProviderId.SIMKL -> TrackingFocusTarget.SIMKL
            TrackingProviderId.MDBLIST -> TrackingFocusTarget.MDBLIST
            // Paired under Settings → Account; it has no account dialog here.
            TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL -> return@openProvider
        }
        activeProvider = provider
        disconnectProvider = null
        when (provider) {
            TrackingProviderId.TRAKT -> {
                dismissOnConnected = trackingDismissOnConnected(
                    provider,
                    connected = traktState.mode == TraktConnectionMode.CONNECTED
                )
                if (traktState.mode == TraktConnectionMode.DISCONNECTED && !traktState.isLoading) {
                    traktViewModel.onConnectClick()
                }
            }
            TrackingProviderId.SIMKL -> {
                // Essential mode opens the connected account dialog too (#881): dismissing it on
                // "connected" closed it as it opened, hiding Sync now and Disconnect.
                dismissOnConnected = trackingDismissOnConnected(
                    provider,
                    connected = simklState.mode == SimklConnectionMode.CONNECTED
                )
                if (simklState.mode == SimklConnectionMode.DISCONNECTED && !simklState.isLoading) {
                    simklViewModel.onConnect()
                }
            }
            TrackingProviderId.MDBLIST -> {
                dismissOnConnected = trackingDismissOnConnected(provider, connected = mdbListState.isConnected)
                if (dismissOnConnected == null) {
                    mdbListViewModel.onAccountOpened()
                } else {
                    mdbListViewModel.onConnect()
                }
            }
            TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL -> Unit
        }
    }

    TrackingSettingsOverview(
        essentialMode = essentialMode,
        aniList = aniList,
        aniListFocusRequester = aniListFocusRequester,
        onAniListClick = {
            restoreFocusTarget = TrackingFocusTarget.ANILIST
            animeDialog = AnimeService.ANILIST
        },
        mal = mal,
        malFocusRequester = malFocusRequester,
        onMalClick = {
            restoreFocusTarget = TrackingFocusTarget.MAL
            animeDialog = AnimeService.MAL
        },
        traktState = traktState,
        simklState = simklState,
        mdbListState = mdbListState,
        trackingState = trackingState,
        traktFocusRequester = traktFocusRequester,
        simklFocusRequester = simklFocusRequester,
        mdbListFocusRequester = mdbListFocusRequester,
        libraryFocusRequester = libraryFocusRequester,
        watchProgressFocusRequester = watchProgressFocusRequester,
        continueWatchingFocusRequester = continueWatchingFocusRequester,
        moreLikeThisFocusRequester = moreLikeThisFocusRequester,
        onTraktClick = { openProvider(TrackingProviderId.TRAKT) },
        onSimklClick = { openProvider(TrackingProviderId.SIMKL) },
        onMdbListClick = { openProvider(TrackingProviderId.MDBLIST) },
        onLibrarySourceClick = {
            restoreFocusTarget = TrackingFocusTarget.LIBRARY
            showLibrarySourceDialog = true
        },
        onWatchProgressClick = {
            restoreFocusTarget = TrackingFocusTarget.WATCH_PROGRESS
            showWatchProgressDialog = true
        },
        importStatus = importStatus,
        importFocusRequester = importFocusRequester,
        onImportClick = {
            restoreFocusTarget = TrackingFocusTarget.IMPORT
            showImportDialog = true
        },
        onContinueWatchingWindowClick = {
            restoreFocusTarget = TrackingFocusTarget.CONTINUE_WATCHING
            showDaysCapDialog = true
        },
        onCommentsChanged = traktViewModel::onShowMetaCommentsChanged,
        onMoreLikeThisClick = {
            restoreFocusTarget = TrackingFocusTarget.MORE_LIKE_THIS
            showMoreLikeThisSourceDialog = true
        },
        animeIdFocusRequester = animeIdFocusRequester,
        onAnimeIdClick = {
            restoreFocusTarget = TrackingFocusTarget.ANIME_ID
            showAnimeIdDialog = true
        },
        mdbListLibraryLists = mdbListLibraryLists,
        mdbListLibraryListsFocusRequester = mdbListLibraryListsFocusRequester,
        onMdbListLibraryListsClick = {
            restoreFocusTarget = TrackingFocusTarget.MDBLIST_LIBRARY_LISTS
            mdbListViewModel.onLibraryListsOpened()
            showMdbListLibraryListsDialog = true
        }
    )

    when (activeProvider) {
        TrackingProviderId.TRAKT -> {
            TraktAccountDialog(
                state = traktState,
                onStartConnection = traktViewModel::onConnectClick,
                onRetryPolling = traktViewModel::onRetryPolling,
                onSync = traktViewModel::onSyncNow,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.TRAKT
                },
                onDismiss = {
                    if (traktState.mode != TraktConnectionMode.CONNECTED) {
                        traktViewModel.onCancelDeviceFlow()
                    }
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        TrackingProviderId.SIMKL -> {
            SimklAccountDialog(
                state = simklState,
                onStartConnection = simklViewModel::onConnect,
                onRetryPolling = simklViewModel::onRetryPolling,
                onSync = simklViewModel::onSyncNow,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.SIMKL
                },
                onDismiss = {
                    if (simklState.mode != SimklConnectionMode.CONNECTED) {
                        simklViewModel.onCancel()
                    }
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        TrackingProviderId.MDBLIST -> {
            MdbListAccountDialog(
                state = mdbListState,
                onStartConnection = mdbListViewModel::onConnect,
                onRetryPolling = mdbListViewModel::onRetryPolling,
                onSync = mdbListViewModel::onSyncNow,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.MDBLIST
                },
                onDismiss = {
                    if (!mdbListState.isConnected) mdbListViewModel.onCancel()
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL, null -> Unit
    }

    disconnectProvider?.let { provider ->
        FetchDialog(
            onDismiss = {
                disconnectProvider = null
                activeProvider = provider
            },
            title = stringResource(
                when (provider) {
                    TrackingProviderId.TRAKT -> R.string.trakt_disconnect_title
                    TrackingProviderId.SIMKL -> R.string.simkl_disconnect_title
                    TrackingProviderId.MDBLIST -> R.string.mdblist_disconnect_title
                    // Signed out under Settings → Account; this dialog never opens for it.
                    TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL -> error("Signed out elsewhere; this dialog never opens for it")
                }
            ),
            subtitle = stringResource(
                when (provider) {
                    TrackingProviderId.TRAKT -> R.string.trakt_disconnect_subtitle
                    TrackingProviderId.SIMKL -> R.string.simkl_disconnect_subtitle
                    TrackingProviderId.MDBLIST -> R.string.mdblist_disconnect_subtitle
                    // Signed out under Settings → Account; this dialog never opens for it.
                    TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL -> error("Signed out elsewhere; this dialog never opens for it")
                }
            ),
            width = FetchTheme.components.dialog.width,
            suppressFirstKeyUp = false
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = {
                        disconnectProvider = null
                        activeProvider = provider
                    }
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.trakt_disconnect),
                    onClick = {
                        disconnectProvider = null
                        when (provider) {
                            TrackingProviderId.TRAKT -> traktViewModel.onDisconnectClick()
                            TrackingProviderId.SIMKL -> simklViewModel.onDisconnect()
                            TrackingProviderId.MDBLIST -> mdbListViewModel.onDisconnect()
                            TrackingProviderId.FETCH_WEBSITE, TrackingProviderId.ANILIST, TrackingProviderId.MAL -> Unit
                        }
                    },
                    destructive = true
                )
            }
        }
    }

    if (showLibrarySourceDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_library_source_dialog_title),
            subtitle = stringResource(R.string.tracking_library_source_dialog_subtitle),
            options = trackingState.availableLibrarySourceModes.map { mode ->
                SettingsPickerOption(mode, librarySourceLabel(mode))
            },
            selectedValue = trackingState.librarySourceMode,
            onOptionSelected = { mode ->
                trackingViewModel.selectLibrarySourceMode(mode)
                showLibrarySourceDialog = false
            },
            onDismiss = { showLibrarySourceDialog = false },
            width = 620.dp,
            maxHeight = 340.dp
        )
    }

    if (showWatchProgressDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_watch_progress_dialog_title),
            subtitle = stringResource(R.string.tracking_watch_progress_dialog_subtitle),
            options = trackingState.availableWatchProgressSources.map { source ->
                SettingsPickerOption(source, watchProgressSourceLabel(source))
            },
            selectedValue = trackingState.watchProgressSource,
            onOptionSelected = { source ->
                trackingViewModel.selectWatchProgressSource(source)
                showWatchProgressDialog = false
            },
            onDismiss = { showWatchProgressDialog = false },
            width = 660.dp,
            maxHeight = 360.dp
        )
    }

    if (showImportDialog) {
        val target = watchProgressSourceLabel(trackingState.watchProgressSource)
        SettingsSingleChoiceDialog<TrackingImportOrigin?>(
            title = stringResource(R.string.tracking_import_dialog_title, target),
            subtitle = stringResource(R.string.tracking_import_dialog_subtitle, target),
            options = trackingState.importSources.map { source ->
                SettingsPickerOption<TrackingImportOrigin?>(
                    TrackingImportOrigin.Connected(source),
                    watchProgressSourceLabel(source)
                )
            } + listOfNotNull(
                SettingsPickerOption<TrackingImportOrigin?>(
                    TrackingImportOrigin.AniList,
                    stringResource(R.string.anilist_name)
                ).takeIf { aniList.connected },
                SettingsPickerOption<TrackingImportOrigin?>(
                    TrackingImportOrigin.MyAnimeList,
                    stringResource(R.string.mal_name)
                ).takeIf { mal.connected },
                SettingsPickerOption<TrackingImportOrigin?>(
                    TrackingImportOrigin.Stremio,
                    stringResource(R.string.tracking_import_stremio_option)
                )
            ),
            selectedValue = null,
            onOptionSelected = { origin ->
                when (origin) {
                    is TrackingImportOrigin.Connected -> trackingViewModel.importFrom(origin.source)
                    TrackingImportOrigin.Stremio -> trackingViewModel.startStremioImport()
                    TrackingImportOrigin.AniList -> trackingViewModel.importFromAniList()
                    TrackingImportOrigin.MyAnimeList -> trackingViewModel.importFromMal()
                    null -> Unit
                }
                showImportDialog = false
            },
            onDismiss = { showImportDialog = false }
        )
    }

    animeDialog?.let { service ->
        AnimeAccountDialog(
            service = service,
            state = if (service == AnimeService.ANILIST) aniList else mal,
            onDisconnect = {
                when (service) {
                    AnimeService.ANILIST -> trackingViewModel.disconnectAniList()
                    AnimeService.MAL -> trackingViewModel.disconnectMal()
                }
                animeDialog = null
            },
            onDismiss = { animeDialog = null }
        )
    }

    if (stremioLink !is StremioLinkState.Idle) {
        StremioLinkDialog(
            state = stremioLink,
            onRetry = trackingViewModel::startStremioImport,
            onDismiss = {
                restoreFocusTarget = TrackingFocusTarget.IMPORT
                trackingViewModel.cancelStremioImport()
            }
        )
    }

    when (val status = importStatus) {
        is TrackingImportStatus.Done -> TrackingImportResultDialog(
            title = stringResource(R.string.tracking_import_done_title),
            lines = trackingImportResultLines(status),
            onDismiss = {
                restoreFocusTarget = TrackingFocusTarget.IMPORT
                trackingViewModel.acknowledgeImport()
            }
        )
        is TrackingImportStatus.Failed -> TrackingImportResultDialog(
            title = stringResource(R.string.tracking_import_failed_title),
            lines = listOf(
                when (val origin = status.source) {
                    is TrackingImportOrigin.Connected -> stringResource(
                        R.string.tracking_import_failed_subtitle,
                        watchProgressSourceLabel(origin.source),
                        watchProgressSourceLabel(status.target)
                    )
                    TrackingImportOrigin.Stremio -> stringResource(
                        R.string.tracking_import_stremio_failed_subtitle,
                        watchProgressSourceLabel(status.target)
                    )
                    TrackingImportOrigin.AniList, TrackingImportOrigin.MyAnimeList -> stringResource(
                        R.string.tracking_import_failed_subtitle,
                        importOriginLabel(origin),
                        watchProgressSourceLabel(status.target)
                    )
                }
            ),
            onDismiss = {
                restoreFocusTarget = TrackingFocusTarget.IMPORT
                trackingViewModel.acknowledgeImport()
            }
        )
        else -> Unit
    }

    if (showDaysCapDialog) {
        val options = remember {
            listOf(
                14,
                30,
                60,
                90,
                180,
                365,
                TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL
            )
        }
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_cw_window_title),
            subtitle = stringResource(R.string.trakt_cw_window_subtitle),
            options = options.map { days ->
                SettingsPickerOption(days, continueWatchingWindowLabel(days))
            },
            selectedValue = traktState.continueWatchingDaysCap,
            onOptionSelected = { days ->
                traktViewModel.onContinueWatchingDaysCapSelected(days)
                showDaysCapDialog = false
            },
            onDismiss = { showDaysCapDialog = false },
            width = 620.dp,
            maxHeight = 420.dp
        )
    }

    if (showMoreLikeThisSourceDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_more_like_this_source_dialog_title),
            subtitle = stringResource(R.string.trakt_more_like_this_source_dialog_subtitle),
            // Only the sources that can answer, as the other source pickers do; the saved one
            // stays listed so the current choice is still shown (#888).
            options = listOfNotNull(
                SettingsPickerOption(
                    MoreLikeThisSourcePreference.TRAKT,
                    stringResource(R.string.trakt_more_like_this_source_trakt)
                ).takeIf {
                    traktState.mode == TraktConnectionMode.CONNECTED ||
                        traktState.moreLikeThisSource == MoreLikeThisSourcePreference.TRAKT
                },
                SettingsPickerOption(
                    MoreLikeThisSourcePreference.TMDB,
                    stringResource(R.string.trakt_more_like_this_source_tmdb)
                ),
                SettingsPickerOption(
                    MoreLikeThisSourcePreference.SIMKL,
                    stringResource(R.string.trakt_more_like_this_source_simkl)
                ).takeIf {
                    simklState.mode == SimklConnectionMode.CONNECTED ||
                        traktState.moreLikeThisSource == MoreLikeThisSourcePreference.SIMKL
                }
            ),
            selectedValue = traktState.moreLikeThisSource,
            onOptionSelected = { source ->
                traktViewModel.onMoreLikeThisSourceSelected(source)
                showMoreLikeThisSourceDialog = false
            },
            onDismiss = { showMoreLikeThisSourceDialog = false },
            width = 620.dp,
            maxHeight = 320.dp
        )
    }

    if (showMdbListLibraryListsDialog) {
        MdbListLibraryListsDialog(
            state = mdbListLibraryLists,
            onToggle = mdbListViewModel::onToggleLibraryList,
            onDismiss = { showMdbListLibraryListsDialog = false }
        )
    }

    if (showAnimeIdDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.tracking_simkl_anime_id_title),
            subtitle = stringResource(R.string.tracking_simkl_anime_id_subtitle),
            options = listOf(
                SettingsPickerOption(
                    SimklAnimeIdPreference.IMDB,
                    stringResource(R.string.tracking_simkl_anime_id_imdb)
                ),
                SettingsPickerOption(
                    SimklAnimeIdPreference.MAL,
                    stringResource(R.string.tracking_simkl_anime_id_mal)
                ),
                SettingsPickerOption(
                    SimklAnimeIdPreference.KITSU,
                    stringResource(R.string.tracking_simkl_anime_id_kitsu)
                ),
                SettingsPickerOption(
                    SimklAnimeIdPreference.TVDB,
                    stringResource(R.string.tracking_simkl_anime_id_tvdb)
                )
            ),
            selectedValue = trackingState.simklAnimeIdPreference,
            onOptionSelected = { preference ->
                trackingViewModel.selectSimklAnimeIdPreference(preference)
                showAnimeIdDialog = false
            },
            onDismiss = { showAnimeIdDialog = false },
            width = 620.dp,
            maxHeight = 360.dp
        )
    }
}

@Composable
internal fun TrackingSettingsOverview(
    aniList: AnimeAccountUiState = AnimeAccountUiState(),
    aniListFocusRequester: FocusRequester = remember { FocusRequester() },
    onAniListClick: () -> Unit = {},
    mal: AnimeAccountUiState = AnimeAccountUiState(),
    malFocusRequester: FocusRequester = remember { FocusRequester() },
    onMalClick: () -> Unit = {},
    traktState: TraktUiState,
    simklState: SimklSettingsUiState,
    mdbListState: MdbListTrackerUiState,
    trackingState: TrackingSettingsUiState,
    traktFocusRequester: FocusRequester,
    simklFocusRequester: FocusRequester,
    mdbListFocusRequester: FocusRequester,
    libraryFocusRequester: FocusRequester,
    watchProgressFocusRequester: FocusRequester,
    continueWatchingFocusRequester: FocusRequester,
    moreLikeThisFocusRequester: FocusRequester,
    onTraktClick: () -> Unit,
    onSimklClick: () -> Unit,
    onMdbListClick: () -> Unit,
    onLibrarySourceClick: () -> Unit,
    onWatchProgressClick: () -> Unit,
    onContinueWatchingWindowClick: () -> Unit,
    onCommentsChanged: (Boolean) -> Unit,
    onMoreLikeThisClick: () -> Unit,
    onAnimeIdClick: () -> Unit,
    animeIdFocusRequester: FocusRequester = remember { FocusRequester() },
    mdbListLibraryLists: MdbListLibraryListsUiState = MdbListLibraryListsUiState(),
    mdbListLibraryListsFocusRequester: FocusRequester = remember { FocusRequester() },
    onMdbListLibraryListsClick: () -> Unit = {},
    importStatus: TrackingImportStatus = TrackingImportStatus.Idle,
    importFocusRequester: FocusRequester = remember { FocusRequester() },
    onImportClick: () -> Unit = {},
    // Essential mode keeps only the account connections; sources and features stay in Advanced.
    essentialMode: Boolean = false
) {
    val listState = rememberLazyListState()
    SettingsRowTargetScroller(listState)
    val traktPresentation = traktConnectionPresentation(traktState)
    val simklPresentation = simklConnectionPresentation(simklState)
    val mdbListPresentation = mdbListConnectionPresentation(mdbListState)
    val traktConnected = traktState.mode == TraktConnectionMode.CONNECTED
    val traktProgressActive = trackingState.watchProgressSource == WatchProgressSource.TRAKT

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.settings_tracking_title),
            subtitle = stringResource(R.string.settings_tracking_description)
        )
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(TrackingSettingsTestTags.OVERVIEW_LIST),
                contentPadding = PaddingValues(bottom = FetchTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item(key = "tracking_accounts") {
                    SettingsGroupCard(
                        title = stringResource(R.string.tracking_accounts_title),
                        subtitle = stringResource(R.string.tracking_accounts_subtitle)
                    ) {
                        SettingsActionRow(
                            title = stringResource(R.string.trakt_name),
                            subtitle = traktPresentation.subtitle,
                            value = traktPresentation.value,
                            valueColor = traktPresentation.color,
                            leadingRawIconRes = R.raw.trakt_tv_favicon,
                            leadingArtworkSize = 40.dp,
                            onClick = onTraktClick,
                            modifier = Modifier
                                .focusRequester(traktFocusRequester)
                                .testTag(TrackingSettingsTestTags.TRAKT_PROVIDER)
                        )
                        SettingsActionRow(
                            title = stringResource(R.string.simkl_name),
                            subtitle = simklPresentation.subtitle,
                            value = simklPresentation.value,
                            valueColor = simklPresentation.color,
                            leadingRawIconRes = R.raw.simkl_tv_glyph,
                            leadingArtworkSize = 40.dp,
                            onClick = onSimklClick,
                            modifier = Modifier
                                .focusRequester(simklFocusRequester)
                                .testTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
                        )
                        SettingsActionRow(
                            title = stringResource(R.string.mdblist_name),
                            subtitle = mdbListPresentation.subtitle,
                            value = mdbListPresentation.value,
                            valueColor = mdbListPresentation.color,
                            leadingRawIconRes = R.raw.mdblist_logo,
                            leadingArtworkSize = 40.dp,
                            onClick = onMdbListClick,
                            modifier = Modifier
                                .focusRequester(mdbListFocusRequester)
                                .testTag(TrackingSettingsTestTags.MDBLIST_PROVIDER)
                        )
                        // Hidden in builds without an AniList client id.
                        if (aniList.configured) {
                            SettingsActionRow(
                                title = stringResource(R.string.anilist_name),
                                // No name yet: the description, not "Connected as " with nothing after it (#888).
                                subtitle = if (aniList.connected && !aniList.username.isNullOrBlank()) {
                                    stringResource(R.string.anilist_connected_as, aniList.username.orEmpty())
                                } else {
                                    stringResource(R.string.anilist_description)
                                },
                                value = stringResource(
                                    if (aniList.connected) R.string.tracking_status_connected else R.string.tracking_status_disconnected
                                ),
                                valueColor = if (aniList.connected) FetchTheme.colors.Success else FetchTheme.colors.TextSecondary,
                                onClick = onAniListClick,
                                modifier = Modifier
                                    .focusRequester(aniListFocusRequester)
                                    .testTag(TrackingSettingsTestTags.ANILIST_PROVIDER)
                            )
                        }
                        if (mal.configured) {
                            SettingsActionRow(
                                title = stringResource(R.string.mal_name),
                                // No name yet: the description, not "Connected as " with nothing after it (#888).
                                subtitle = if (mal.connected && !mal.username.isNullOrBlank()) {
                                    stringResource(R.string.anilist_connected_as, mal.username.orEmpty())
                                } else {
                                    stringResource(R.string.mal_description)
                                },
                                value = stringResource(
                                    if (mal.connected) R.string.tracking_status_connected else R.string.tracking_status_disconnected
                                ),
                                valueColor = if (mal.connected) FetchTheme.colors.Success else FetchTheme.colors.TextSecondary,
                                onClick = onMalClick,
                                modifier = Modifier
                                    .focusRequester(malFocusRequester)
                                    .testTag(TrackingSettingsTestTags.MAL_PROVIDER)
                            )
                        }
                    }
                }
                if (!essentialMode) item(key = "tracking_sources") {
                    SettingsGroupCard(
                        title = stringResource(R.string.tracking_sources_title),
                        subtitle = stringResource(R.string.tracking_sources_subtitle)
                    ) {
                        SettingsActionRow(
                            title = stringResource(R.string.trakt_library_source_title),
                            subtitle = stringResource(R.string.trakt_library_source_subtitle),
                            value = librarySourceLabel(trackingState.librarySourceMode),
                            enabled = trackingState.isReady,
                            onClick = onLibrarySourceClick,
                            modifier = Modifier
                                .focusRequester(libraryFocusRequester)
                                .testTag(TrackingSettingsTestTags.LIBRARY_SOURCE)
                        )
                        SettingsActionRow(
                            title = stringResource(R.string.trakt_watch_progress_title),
                            subtitle = stringResource(R.string.trakt_watch_progress_subtitle),
                            value = watchProgressSourceLabel(trackingState.watchProgressSource),
                            enabled = trackingState.isReady,
                            onClick = onWatchProgressClick,
                            modifier = Modifier
                                .focusRequester(watchProgressFocusRequester)
                                .testTag(TrackingSettingsTestTags.WATCH_PROGRESS_SOURCE)
                        )
                        // Always offered: a Stremio account can be imported without connecting anything.
                        run {
                            val importing = importStatus is TrackingImportStatus.Running
                            SettingsActionRow(
                                title = stringResource(R.string.tracking_import_title),
                                subtitle = stringResource(
                                    R.string.tracking_import_subtitle,
                                    watchProgressSourceLabel(trackingState.watchProgressSource)
                                ),
                                value = if (importing) stringResource(R.string.tracking_import_running) else null,
                                enabled = trackingState.isReady && !importing,
                                onClick = onImportClick,
                                modifier = Modifier
                                    .focusRequester(importFocusRequester)
                                    .testTag(TrackingSettingsTestTags.IMPORT_HISTORY)
                            )
                        }
                        if (traktConnected || simklState.mode == SimklConnectionMode.CONNECTED) {
                            SettingsActionRow(
                                title = stringResource(R.string.trakt_more_like_this_source_title),
                                subtitle = stringResource(R.string.trakt_more_like_this_source_subtitle),
                                value = moreLikeThisSourceLabel(traktState.moreLikeThisSource),
                                enabled = true,
                                onClick = onMoreLikeThisClick,
                                modifier = Modifier
                                    .focusRequester(moreLikeThisFocusRequester)
                                    .testTag(TrackingSettingsTestTags.MORE_LIKE_THIS)
                            )
                        }
                    }
                }
                if (traktConnected && !essentialMode) {
                    item(key = "tracking_trakt_features") {
                        SettingsGroupCard(
                            title = stringResource(R.string.tracking_trakt_features_title),
                            subtitle = stringResource(R.string.tracking_trakt_features_subtitle)
                        ) {
                            SettingsActionRow(
                                title = stringResource(R.string.trakt_continue_watching_window),
                                subtitle = if (!traktProgressActive) {
                                    stringResource(R.string.tracking_trakt_progress_required)
                                } else {
                                    stringResource(R.string.trakt_continue_watching_subtitle)
                                },
                                value = continueWatchingWindowLabel(traktState.continueWatchingDaysCap),
                                enabled = traktProgressActive,
                                onClick = onContinueWatchingWindowClick,
                                modifier = Modifier
                                    .focusRequester(continueWatchingFocusRequester)
                                    .testTag(TrackingSettingsTestTags.CONTINUE_WATCHING)
                            )
                            SettingsToggleRow(
                                title = stringResource(R.string.trakt_comments_title),
                                subtitle = stringResource(R.string.trakt_comments_subtitle),
                                checked = traktState.showMetaComments,
                                enabled = true,
                                onToggle = {
                                    onCommentsChanged(!traktState.showMetaComments)
                                },
                                modifier = Modifier.testTag(TrackingSettingsTestTags.COMMENTS)
                            )
                        }
                    }
                }
                if (simklState.mode == SimklConnectionMode.CONNECTED && !essentialMode) {
                    item(key = "tracking_simkl_features") {
                        SettingsGroupCard(
                            title = stringResource(R.string.tracking_simkl_features_title),
                            subtitle = stringResource(R.string.tracking_simkl_features_subtitle)
                        ) {
                            SettingsActionRow(
                                title = stringResource(R.string.tracking_simkl_anime_id_title),
                                subtitle = stringResource(R.string.tracking_simkl_anime_id_subtitle),
                                value = animeIdPreferenceLabel(trackingState.simklAnimeIdPreference),
                                onClick = onAnimeIdClick,
                                modifier = Modifier
                                    .focusRequester(animeIdFocusRequester)
                                    .testTag("tracking_simkl_anime_id")
                            )
                        }
                    }
                }
                if (mdbListState.isConnected && !essentialMode) {
                    item(key = "tracking_mdblist_features") {
                        SettingsGroupCard(
                            title = stringResource(R.string.tracking_mdblist_features_title),
                            subtitle = stringResource(R.string.tracking_mdblist_features_subtitle)
                        ) {
                            SettingsActionRow(
                                title = stringResource(R.string.mdblist_library_lists),
                                subtitle = stringResource(R.string.mdblist_library_lists_description),
                                value = mdbListLibraryLists.lists.takeIf { it.isNotEmpty() }?.let { lists ->
                                    stringResource(R.string.mdblist_library_lists_summary, lists.count { it.visible }, lists.size)
                                },
                                onClick = onMdbListLibraryListsClick,
                                modifier = Modifier
                                    .focusRequester(mdbListLibraryListsFocusRequester)
                                    .testTag(TrackingSettingsTestTags.MDBLIST_LIBRARY_LISTS)
                            )
                        }
                    }
                }
            }
            SettingsVerticalScrollIndicators(state = listState)
        }
    }
}

private data class TrackingConnectionPresentation(
    val subtitle: String,
    val value: String,
    val color: Color
)

@Composable
private fun traktConnectionPresentation(state: TraktUiState): TrackingConnectionPresentation {
    return when {
        state.isLoading && state.mode != TraktConnectionMode.CONNECTED -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.tracking_connecting_provider, stringResource(R.string.trakt_name)),
            value = stringResource(R.string.tracking_status_connecting),
            color = FetchTheme.colors.Info
        )
        state.mode == TraktConnectionMode.CONNECTED -> TrackingConnectionPresentation(
            subtitle = stringResource(
                R.string.trakt_connected_as,
                state.username ?: stringResource(R.string.trakt_user_fallback)
            ),
            value = stringResource(R.string.tracking_status_connected),
            color = FetchTheme.colors.Success
        )
        state.mode == TraktConnectionMode.AWAITING_APPROVAL -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.tracking_finish_connection),
            value = stringResource(R.string.tracking_status_waiting),
            color = FetchTheme.colors.Warning
        )
        state.reconnectRequired && !state.username.isNullOrBlank() -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.trakt_reconnect_required_as, state.username),
            value = stringResource(R.string.tracking_status_reconnect),
            color = FetchTheme.colors.Warning
        )
        else -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.trakt_description),
            value = stringResource(R.string.tracking_status_disconnected),
            color = FetchTheme.colors.TextSecondary
        )
    }
}

@Composable
private fun simklConnectionPresentation(state: SimklSettingsUiState): TrackingConnectionPresentation {
    return when {
        state.isLoading && state.mode != SimklConnectionMode.CONNECTED -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.tracking_connecting_provider, stringResource(R.string.simkl_name)),
            value = stringResource(R.string.tracking_status_connecting),
            color = FetchTheme.colors.Info
        )
        state.mode == SimklConnectionMode.CONNECTED -> TrackingConnectionPresentation(
            subtitle = stringResource(
                R.string.simkl_connected_as,
                state.username ?: stringResource(R.string.simkl_user_fallback)
            ),
            value = stringResource(R.string.tracking_status_connected),
            color = FetchTheme.colors.Success
        )
        state.mode == SimklConnectionMode.AWAITING_APPROVAL -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.tracking_finish_connection),
            value = stringResource(R.string.tracking_status_waiting),
            color = FetchTheme.colors.Warning
        )
        else -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.simkl_description),
            value = stringResource(R.string.tracking_status_disconnected),
            color = FetchTheme.colors.TextSecondary
        )
    }
}

@Composable
private fun mdbListConnectionPresentation(state: MdbListTrackerUiState): TrackingConnectionPresentation = when {
    state.isLoading && !state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.tracking_connecting_provider, stringResource(R.string.mdblist_name)),
        stringResource(R.string.tracking_status_connecting), FetchTheme.colors.Info
    )
    state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.mdblist_connected_as, state.username ?: stringResource(R.string.mdblist_account_fallback)),
        stringResource(R.string.tracking_status_connected), FetchTheme.colors.Success
    )
    state.session != null -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.tracking_finish_connection),
        stringResource(R.string.tracking_status_waiting), FetchTheme.colors.Warning
    )
    else -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.mdblist_tracking_description),
        stringResource(R.string.tracking_status_disconnected), FetchTheme.colors.TextSecondary
    )
}

@Composable
private fun watchProgressSourceLabel(source: WatchProgressSource): String = when (source) {
    WatchProgressSource.TRAKT -> stringResource(R.string.trakt_name)
    WatchProgressSource.SIMKL -> stringResource(R.string.simkl_name)
    WatchProgressSource.MDBLIST -> stringResource(R.string.mdblist_name)
    WatchProgressSource.FETCH_SYNC -> stringResource(R.string.trakt_watch_progress_source_fetch)
    WatchProgressSource.FETCH_WEBSITE -> stringResource(R.string.website_name)
}

@Composable
private fun importOriginLabel(origin: TrackingImportOrigin): String = when (origin) {
    is TrackingImportOrigin.Connected -> watchProgressSourceLabel(origin.source)
    TrackingImportOrigin.Stremio -> stringResource(R.string.stremio_name)
    TrackingImportOrigin.AniList -> stringResource(R.string.anilist_name)
    TrackingImportOrigin.MyAnimeList -> stringResource(R.string.mal_name)
}

@Composable
private fun librarySourceLabel(mode: LibrarySourceMode): String = when (mode) {
    LibrarySourceMode.TRAKT -> stringResource(R.string.trakt_name)
    LibrarySourceMode.SIMKL -> stringResource(R.string.simkl_name)
    LibrarySourceMode.MDBLIST -> stringResource(R.string.mdblist_name)
    LibrarySourceMode.LOCAL -> stringResource(R.string.trakt_library_source_fetch)
    LibrarySourceMode.FETCH_WEBSITE -> stringResource(R.string.website_name)
}

@Composable
private fun moreLikeThisSourceLabel(source: MoreLikeThisSourcePreference): String = when (source) {
    MoreLikeThisSourcePreference.TRAKT -> stringResource(R.string.trakt_name)
    MoreLikeThisSourcePreference.TMDB -> stringResource(R.string.trakt_more_like_this_source_tmdb)
    MoreLikeThisSourcePreference.SIMKL -> stringResource(R.string.trakt_more_like_this_source_simkl)
}

@Composable
private fun continueWatchingWindowLabel(days: Int): String {
    return if (days == TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL) {
        stringResource(R.string.trakt_all_history)
    } else {
        stringResource(R.string.trakt_days_format, days)
    }
}

@Composable
private fun animeIdPreferenceLabel(preference: SimklAnimeIdPreference): String = when (preference) {
    SimklAnimeIdPreference.IMDB -> stringResource(R.string.tracking_simkl_anime_id_imdb)
    SimklAnimeIdPreference.MAL -> stringResource(R.string.tracking_simkl_anime_id_mal)
    SimklAnimeIdPreference.KITSU -> stringResource(R.string.tracking_simkl_anime_id_kitsu)
    SimklAnimeIdPreference.TVDB -> stringResource(R.string.tracking_simkl_anime_id_tvdb)
}

private enum class TrackingFocusTarget {
    TRAKT,
    SIMKL,
    MDBLIST,
    ANILIST,
    MAL,
    LIBRARY,
    WATCH_PROGRESS,
    IMPORT,
    CONTINUE_WATCHING,
    MORE_LIKE_THIS,
    ANIME_ID,
    MDBLIST_LIBRARY_LISTS
}

/**
 * The provider whose account dialog should close itself once it connects, or null when it is
 * already connected and the dialog should stay open to show Sync now and Disconnect. Applies the
 * same way in Essential and Advanced mode.
 */
internal fun trackingDismissOnConnected(provider: TrackingProviderId, connected: Boolean): TrackingProviderId? =
    if (connected) null else provider

internal object TrackingSettingsTestTags {
    const val OVERVIEW_LIST = "tracking_overview_list"
    const val TRAKT_PROVIDER = "tracking_provider_trakt"
    const val SIMKL_PROVIDER = "tracking_provider_simkl"
    const val MDBLIST_PROVIDER = "tracking_provider_mdblist"
    const val ANILIST_PROVIDER = "tracking_provider_anilist"
    const val MAL_PROVIDER = "tracking_provider_mal"
    const val MDBLIST_LIBRARY_LISTS = "tracking_mdblist_library_lists"
    const val LIBRARY_SOURCE = "tracking_source_library"
    const val WATCH_PROGRESS_SOURCE = "tracking_source_watch_progress"
    const val IMPORT_HISTORY = "tracking_import_history"
    const val CONTINUE_WATCHING = "tracking_trakt_continue_watching"
    const val COMMENTS = "tracking_trakt_comments"
    const val MORE_LIKE_THIS = "tracking_trakt_more_like_this"
}

@Composable
private fun TrackingImportResultDialog(
    title: String,
    lines: List<String>,
    onDismiss: () -> Unit
) {
    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        suppressFirstKeyUp = false
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            lines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.TextSecondary
                )
            }
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.action_close),
                onClick = onDismiss
            )
        }
    }
}

@Composable
private fun trackingImportResultLines(status: TrackingImportStatus.Done): List<String> {
    val result = status.result
    val sourceLabel = importOriginLabel(result.source)
    val targetLabel = watchProgressSourceLabel(result.target)
    return buildList {
        add(stringResource(R.string.tracking_import_done_from, sourceLabel, targetLabel))
        if (TrackingCapability.WATCHED_READ in result.unsupported || TrackingCapability.WATCHED_WRITE in result.unsupported) {
            add(stringResource(R.string.tracking_import_unsupported_watched))
        } else {
            add(stringResource(R.string.tracking_import_done_watched, result.watchedImported, result.watchedSkipped))
        }
        if (TrackingCapability.PROGRESS_READ in result.unsupported || TrackingCapability.PROGRESS_WRITE in result.unsupported) {
            add(stringResource(R.string.tracking_import_unsupported_progress))
        } else {
            add(stringResource(R.string.tracking_import_done_progress, result.progressImported, result.progressSkipped))
        }
        if (result.unreadable > 0) add(stringResource(R.string.tracking_import_done_unreadable, result.unreadable))
        if (result.failed > 0) add(stringResource(R.string.tracking_import_done_failed, targetLabel, result.failed))
    }
}
