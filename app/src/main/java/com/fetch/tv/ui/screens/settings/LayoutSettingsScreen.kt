package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import com.fetch.tv.data.local.LayoutResetGroup
import com.fetch.tv.ui.screens.addon.QrCodeOverlay
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames

@Composable
fun LayoutSettingsContent(
    viewModel: LayoutSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    essentialMode: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val streamBadgeUiState by viewModel.streamBadgeUiState.collectAsStateWithLifecycle()
    val customPosterQrState by viewModel.customPosterQrState.collectAsStateWithLifecycle()
    val sections = visibleLayoutSections(essentialMode = essentialMode)
    // The rows that open the QR views: focus goes back to them when a view closes.
    val streamBadgeConfigureFocusRequester = remember { FocusRequester() }
    val customPosterConfigureFocusRequester = remember { FocusRequester() }
    var restoreFocusTo by remember { mutableStateOf<FocusRequester?>(null) }
    val qrViewOpen = streamBadgeUiState.isQrModeActive || customPosterQrState.isActive

    LaunchedEffect(qrViewOpen, restoreFocusTo) {
        val target = restoreFocusTo ?: return@LaunchedEffect
        if (qrViewOpen) return@LaunchedEffect
        target.requestFocusAfterFrames(frames = 1)
        restoreFocusTo = null
    }

    val pageTitle = stringResource(R.string.layout_title)
    val drillIn = rememberSettingsDrillInState()
    // Outside the host, so the Layout list keeps its scroll position while a section is open and
    // Back finds the section's row still composed, wherever it was on the list.
    val rootListState = rememberLazyListState()
    // Each section is a sub-page under Layout (#896), opened from a row that says what is set in it.
    SettingsDrillInHost(
        state = drillIn,
        rootTitle = pageTitle,
        titleFor = { key ->
            LayoutSection.entries.firstOrNull { it.name == key }?.let { stringResource(it.title) }
                ?: stringResource(R.string.layout_hidden_next_up)
        },
        entryFocusRequester = initialFocusRequester
    ) { level, levelFocusRequester ->
        val section = level?.let { key -> LayoutSection.entries.firstOrNull { it.name == key } }
        if (level == LAYOUT_HIDDEN_NEXT_UP) {
            HiddenNextUpSettingsContent(
                uiState = uiState,
                onEvent = viewModel::onEvent,
                initialFocusRequester = levelFocusRequester
            )
        } else if (section == null) {
            SettingsLazyPage(
                title = stringResource(R.string.layout_title),
                subtitle = stringResource(
                    if (essentialMode) R.string.layout_selection_subtitle else R.string.layout_subtitle
                ),
                initialFocusRequester = levelFocusRequester.takeUnless { essentialMode },
                listState = rootListState
            ) {
                if (essentialMode) {
                    item(key = "essential") {
                        Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
                            LayoutEssentialSection(
                                uiState = uiState,
                                onEvent = viewModel::onEvent,
                                firstRowFocusRequester = levelFocusRequester
                            )
                        }
                    }
                }
                items(items = sections, key = { it.name }) { item ->
                    SettingsDrillInRow(
                        key = item.name,
                        title = stringResource(item.title),
                        subtitle = stringResource(item.description),
                        summary = layoutSectionSummaryText(layoutSectionSummary(item, uiState, streamBadgeUiState)),
                        icon = item.icon,
                        searchTitles = layoutSectionSearchTitles[item].orEmpty().map { stringResource(it) },
                        modifier = Modifier.testTag(LayoutSettingsTestTags.section(item))
                    )
                }
            }
        } else {
            SettingsPage(
                title = stringResource(section.title),
                subtitle = stringResource(section.description),
                initialFocusRequester = levelFocusRequester
            ) {
                LayoutSectionContent(
                    section = section,
                    uiState = uiState,
                    streamBadgeUiState = streamBadgeUiState,
                    customPosterQrState = customPosterQrState,
                    streamBadgeConfigureFocusRequester = streamBadgeConfigureFocusRequester,
                    customPosterConfigureFocusRequester = customPosterConfigureFocusRequester,
                    viewModel = viewModel
                )
                LayoutSectionResetButton(section, viewModel)
            }
        }
    }

    // Over the whole screen in a focusable popup, as the addon manager shows it: laid out in
    // the page column, the scrim covered only part of the pane and the rail stayed focusable.
    if (streamBadgeUiState.isQrModeActive) {
        Popup(properties = PopupProperties(focusable = true)) {
            QrCodeOverlay(
                qrBitmap = streamBadgeUiState.qrCodeBitmap,
                serverUrl = streamBadgeUiState.serverUrl,
                // This TV's page couldn't start from the website's code: say why, keep the
                // website's code, and leave "Use this TV's page instead" there to try again.
                instruction = streamBadgeUiState.serverError?.takeIf { streamBadgeUiState.opensWebsite }
                    ?: stringResource(
                        if (streamBadgeUiState.opensWebsite) R.string.stream_badge_qr_instruction_website
                        else R.string.stream_badge_qr_instruction
                    ),
                onClose = {
                    restoreFocusTo = streamBadgeConfigureFocusRequester
                    viewModel.stopStreamBadgeQrMode()
                },
                qrSize = 168.dp,
                secondaryAction = if (streamBadgeUiState.opensWebsite) {
                    com.fetch.tv.ui.components.StateAction(stringResource(R.string.stream_badge_qr_use_this_tv)) {
                        viewModel.startStreamBadgeQrMode(useThisTv = true)
                    }
                } else {
                    null
                }
            )
        }
    }

    if (customPosterQrState.isActive) {
        Popup(properties = PopupProperties(focusable = true)) {
            QrCodeOverlay(
                qrBitmap = customPosterQrState.qrCodeBitmap,
                serverUrl = customPosterQrState.serverUrl,
                instruction = stringResource(R.string.custom_poster_qr_instruction),
                onClose = {
                    restoreFocusTo = customPosterConfigureFocusRequester
                    viewModel.stopCustomPosterQrMode()
                },
                qrSize = 168.dp
            )
        }
    }
}

@Composable
private fun LayoutSectionContent(
    section: LayoutSection,
    uiState: LayoutSettingsUiState,
    streamBadgeUiState: StreamBadgeSettingsUiState,
    customPosterQrState: CustomPosterQrState,
    streamBadgeConfigureFocusRequester: FocusRequester,
    customPosterConfigureFocusRequester: FocusRequester,
    viewModel: LayoutSettingsViewModel
) {
    val onEvent: (LayoutSettingsEvent) -> Unit = viewModel::onEvent
    when (section) {
        LayoutSection.HOME_LAYOUT -> LayoutHomeLayoutSection(uiState, onEvent)
        LayoutSection.HOME_CONTENT -> LayoutHomeContentSection(uiState, onEvent)
        LayoutSection.SIDEBAR -> LayoutSidebarSection(uiState, onEvent)
        LayoutSection.CONTINUE_WATCHING -> SettingsPreviewSample(
            sample = {
                ContinueWatchingCardSample(
                    cardStyle = uiState.continueWatchingCardStyle,
                    widthDp = uiState.posterCardWidthDp,
                    heightDp = uiState.posterCardHeightDp,
                    cornerRadiusDp = uiState.posterCardCornerRadiusDp,
                    useEpisodeThumbnails = uiState.useEpisodeThumbnailsInCw
                )
            }
        ) {
            LayoutContinueWatchingSection(uiState, onEvent)
        }
        LayoutSection.FOCUSED_POSTER -> LayoutFocusedPosterSection(uiState, onEvent)
        LayoutSection.POSTER_CARD -> SettingsPreviewSample(sample = { PosterCardSample(uiState) }) {
            LayoutPosterCardSection(uiState, onEvent)
        }
        LayoutSection.CUSTOM_POSTERS -> LayoutCustomPosterSection(
            uiState = uiState,
            onEvent = onEvent,
            onConfigureViaPhone = viewModel::startCustomPosterQrMode,
            configureError = customPosterQrState.serverError,
            configureFocusRequester = customPosterConfigureFocusRequester
        )
        LayoutSection.DETAIL_PAGE -> LayoutDetailPageSection(uiState, onEvent)
        LayoutSection.STREAMS -> LayoutStreamsSection(
            streamBadgeUiState = streamBadgeUiState,
            onShowFileSizeBadgesChange = viewModel::setShowFileSizeBadges,
            onShowAddonLogoChange = viewModel::setShowAddonLogo,
            onBadgePlacementSelected = viewModel::setStreamBadgePlacement,
            onConfigureBadges = { viewModel.startStreamBadgeQrMode() },
            configureFocusRequester = streamBadgeConfigureFocusRequester
        )
    }
}

/** What a Layout sub-page's "Reset to default" puts back (#900); null where the page has its own. */
internal val LayoutSection.resetGroup: LayoutResetGroup?
    get() = when (this) {
        LayoutSection.HOME_LAYOUT -> LayoutResetGroup.HOME_LAYOUT
        LayoutSection.HOME_CONTENT -> LayoutResetGroup.HOME_CONTENT
        LayoutSection.SIDEBAR -> LayoutResetGroup.SIDEBAR
        LayoutSection.CONTINUE_WATCHING -> LayoutResetGroup.CONTINUE_WATCHING
        LayoutSection.FOCUSED_POSTER -> LayoutResetGroup.FOCUSED_POSTER
        LayoutSection.DETAIL_PAGE -> LayoutResetGroup.DETAIL_PAGE
        // Poster card has its own reset, Custom posters its Clear, and Streams a reset of its own
        // store below.
        LayoutSection.POSTER_CARD, LayoutSection.CUSTOM_POSTERS, LayoutSection.STREAMS -> null
    }

/** "Reset to default" at the foot of a Layout sub-page: asks first, then puts back the rows above it. */
@Composable
private fun LayoutSectionResetButton(section: LayoutSection, viewModel: LayoutSettingsViewModel) {
    val group = section.resetGroup
    val onConfirm: () -> Unit = when {
        group != null -> { { viewModel.onEvent(LayoutSettingsEvent.ResetToDefaults(group)) } }
        section == LayoutSection.STREAMS -> viewModel::resetStreamBadgeDisplay
        else -> return
    }
    SettingsResetButton(
        text = stringResource(R.string.playback_reset_to_default),
        confirmTitle = stringResource(R.string.playback_reset_to_default),
        onConfirm = onConfirm
    )
}

@Composable
private fun layoutSectionSummaryText(summary: LayoutSectionSummary): String = when (summary) {
    is LayoutSectionSummary.OnOff -> stringResource(
        if (summary.on) R.string.layout_summary_on else R.string.layout_summary_off
    )
    is LayoutSectionSummary.Switches -> stringResource(R.string.layout_summary_switches, summary.on, summary.total)
    is LayoutSectionSummary.CardSize -> stringResource(R.string.layout_summary_card, summary.widthDp, summary.cornerRadiusDp)
    is LayoutSectionSummary.Screens -> if (summary.screens == 0) {
        stringResource(R.string.layout_summary_off)
    } else {
        pluralStringResource(R.plurals.layout_summary_screens, summary.screens, summary.screens)
    }
}
