@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.player

import androidx.compose.runtime.mutableIntStateOf
import com.fetch.tv.ui.components.FetchFocusSpec
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.theme.contrastRatio
import com.fetch.tv.ui.theme.FetchMotion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import kotlin.math.roundToInt
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.local.SUBTITLE_LANGUAGE_FORCED
import com.fetch.tv.data.local.SubtitleMode
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.screens.player.autosync.AutoSyncedChip
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

private const val SubtitleOffLanguageKey = "__off__"
private const val SubtitleUnknownLanguageKey = "__unknown__"
/** "All languages" row shown when "Show only preferred languages" hides some (#717). */
private const val SubtitleAllLanguagesKey = "__all__"

@Composable
internal fun SubtitleSelectionOverlay(
    visible: Boolean,
    internalTracks: List<TrackInfo>,
    selectedInternalIndex: Int,
    addonSubtitles: List<Subtitle>,
    selectedAddonSubtitle: Subtitle?,
    subtitleStyle: SubtitleStyleSettings,
    modifier: Modifier = Modifier,
    isEditingHdrStyle: Boolean = false,
    subtitleDelayMs: Int,
    installedSubtitleAddonOrder: List<String>,
    isLoadingAddons: Boolean,
    addonSubtitlesFailed: Boolean = false,
    onRetryAddonSubtitles: () -> Unit = {},
    loadingAddonSubtitleUrl: String? = null,
    useLibass: Boolean = false,
    isUsingMpv: Boolean = false,
    assAddonSubtitleUrls: Set<String> = emptySet(),
    onInternalTrackSelected: (Int) -> Unit,
    onAddonSubtitleSelected: (Subtitle) -> Unit,
    onDisableSubtitles: () -> Unit,
    onEvent: (PlayerEvent) -> Unit,
    onDismiss: () -> Unit,
) {
    // Kept across opens, so the style rail returns to where it was last left.
    val persistedStyleFocusKey = rememberSaveable { mutableStateOf<String?>(null) }
    // The session below is rebuilt from the tracks, addon list and style on every recomposition
    // it is in, so it is only composed while the panel is on screen. On open it is composed
    // hidden for one frame first, so the panel animates in; on close it stays for the exit
    // animation.
    var panelShown by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            panelShown = true
        } else if (panelShown) {
            delay(SUBTITLE_OVERLAY_EXIT_HOLD_MS)
            panelShown = false
        }
    }
    if (visible || panelShown) {
        SubtitleSelectionOverlaySession(
            visible = visible && panelShown,
            internalTracks = internalTracks,
            selectedInternalIndex = selectedInternalIndex,
            addonSubtitles = addonSubtitles,
            selectedAddonSubtitle = selectedAddonSubtitle,
            subtitleStyle = subtitleStyle,
            modifier = modifier,
            isEditingHdrStyle = isEditingHdrStyle,
            subtitleDelayMs = subtitleDelayMs,
            installedSubtitleAddonOrder = installedSubtitleAddonOrder,
            isLoadingAddons = isLoadingAddons,
            addonSubtitlesFailed = addonSubtitlesFailed,
            onRetryAddonSubtitles = onRetryAddonSubtitles,
            loadingAddonSubtitleUrl = loadingAddonSubtitleUrl,
            useLibass = useLibass,
            assAddonSubtitleUrls = assAddonSubtitleUrls,
            isUsingMpv = isUsingMpv,
            onInternalTrackSelected = onInternalTrackSelected,
            onAddonSubtitleSelected = onAddonSubtitleSelected,
            onDisableSubtitles = onDisableSubtitles,
            onEvent = onEvent,
            onDismiss = onDismiss,
            persistedStyleFocusKeyState = persistedStyleFocusKey
        )
    }
}

/** Longer than the side panel's exit animation, so the panel slides out with its content. */
private const val SUBTITLE_OVERLAY_EXIT_HOLD_MS = 1_000L

@Composable
private fun SubtitleSelectionOverlaySession(
    visible: Boolean,
    internalTracks: List<TrackInfo>,
    selectedInternalIndex: Int,
    addonSubtitles: List<Subtitle>,
    selectedAddonSubtitle: Subtitle?,
    subtitleStyle: SubtitleStyleSettings,
    modifier: Modifier = Modifier,
    isEditingHdrStyle: Boolean = false,
    subtitleDelayMs: Int,
    installedSubtitleAddonOrder: List<String>,
    isLoadingAddons: Boolean,
    addonSubtitlesFailed: Boolean = false,
    onRetryAddonSubtitles: () -> Unit = {},
    loadingAddonSubtitleUrl: String? = null,
    useLibass: Boolean = false,
    isUsingMpv: Boolean = false,
    assAddonSubtitleUrls: Set<String> = emptySet(),
    onInternalTrackSelected: (Int) -> Unit,
    onAddonSubtitleSelected: (Subtitle) -> Unit,
    onDisableSubtitles: () -> Unit,
    onEvent: (PlayerEvent) -> Unit,
    onDismiss: () -> Unit,
    persistedStyleFocusKeyState: MutableState<String?>
) {
    val noneLabel = stringResource(R.string.subtitle_none)
    val unknownLabel = stringResource(R.string.subtitle_language_unknown)
    val builtInLabel = stringResource(R.string.subtitle_built_in)
    val forcedLabel = stringResource(R.string.sub_forced_lang)
    val sdhLabel = stringResource(R.string.player_track_sdh)
    val commentaryLabel = stringResource(R.string.player_track_commentary)
    val metaContext = LocalContext.current
    val resources = LocalResources.current
    val joinMeta: (List<String?>) -> String = { parts -> metaContext.joinPlayerMeta(parts) }
    var persistedStyleFocusKey by persistedStyleFocusKeyState
    val sessionPreferredLanguage = remember(visible) { subtitleStyle.preferredLanguage }
    val sessionSecondaryPreferredLanguage = remember(visible) { subtitleStyle.secondaryPreferredLanguage }
    val sessionShowOnlyPreferredLanguages = remember(visible) { subtitleStyle.showOnlyPreferredLanguages }
    val sessionSelectedInternalIndex = remember(visible) { selectedInternalIndex }
    val sessionInternalTracks = remember(visible) { internalTracks.map(TrackInfo::copy) }
    val sessionAddonSubtitles = remember(visible, addonSubtitles) { addonSubtitles.map(Subtitle::copy) }
    val sessionSelectedAddonSubtitle = remember(visible) { selectedAddonSubtitle?.copy() }
    val sessionInstalledSubtitleAddonOrder = remember(visible) { installedSubtitleAddonOrder.toList() }
    val sessionIsLoadingAddons = isLoadingAddons
    val sessionSelectedSubtitleLanguageKey = remember(visible) {
        selectedSubtitleLanguageKey(
            internalTracks = sessionInternalTracks,
            selectedInternalIndex = sessionSelectedInternalIndex,
            selectedAddonSubtitle = sessionSelectedAddonSubtitle
        )
    }
    var showAllLanguages by remember(visible) { mutableStateOf(false) }
    // Keys shown before "All languages" was picked; focus then moves to the first newly shown one.
    var languageKeysBeforeExpand by remember(visible) { mutableStateOf<Set<String>?>(null) }
    val languageItems = remember(visible, sessionAddonSubtitles, showAllLanguages) {
        buildSubtitleLanguageRailItems(
            internalTracks = sessionInternalTracks,
            addonSubtitles = sessionAddonSubtitles,
            preferredLanguage = sessionPreferredLanguage,
            secondaryPreferredLanguage = sessionSecondaryPreferredLanguage,
            showOnlyPreferredLanguages = sessionShowOnlyPreferredLanguages && !showAllLanguages,
            currentLanguageKey = sessionSelectedSubtitleLanguageKey,
            noneLabel = noneLabel,
            unknownLabel = unknownLabel,
            allLanguagesLabel = { count -> resources.getString(R.string.subtitle_all_languages, count) }
        )
    }
    // Rail-level addon status: a language only appears once it has a subtitle, so with no
    // embedded tracks the options rail never opens to show loading, empty or failure (#715).
    val addonRailStatus = when {
        sessionIsLoadingAddons -> AddonSubtitleRailStatus.LOADING
        addonSubtitlesFailed -> AddonSubtitleRailStatus.FAILED
        sessionAddonSubtitles.isEmpty() &&
            languageItems.none { it.key != SubtitleOffLanguageKey && it.key != SubtitleAllLanguagesKey } ->
            AddonSubtitleRailStatus.EMPTY
        else -> null
    }
    val sessionInitialLanguageKey = remember(visible, languageItems, sessionSelectedSubtitleLanguageKey) {
        sessionSelectedSubtitleLanguageKey.takeIf { key -> languageItems.any { it.key == key } }
            ?: languageItems.firstOrNull { it.key != SubtitleOffLanguageKey && it.key != SubtitleAllLanguagesKey }?.key
            ?: SubtitleOffLanguageKey
    }
    val sessionInitialSelectedOptionId = remember(
        visible,
        sessionInitialLanguageKey,
        sessionSelectedSubtitleLanguageKey
    ) {
        val optionId = selectedSubtitleOptionId(
            internalTracks = sessionInternalTracks,
            selectedInternalIndex = sessionSelectedInternalIndex,
            selectedAddonSubtitle = sessionSelectedAddonSubtitle
        )
        optionId.takeIf { sessionInitialLanguageKey == sessionSelectedSubtitleLanguageKey }
    }
    fun buildSessionOptions(languageKey: String, activeSelectedOptionId: String?): List<SubtitleOptionRailItem> {
        return buildSubtitleOptionRailItems(
            selectedLanguageKey = languageKey,
            internalTracks = sessionInternalTracks,
            addonSubtitles = sessionAddonSubtitles,
            installedAddonOrder = sessionInstalledSubtitleAddonOrder,
            selectedOptionId = activeSelectedOptionId,
            builtInLabel = builtInLabel,
            forcedLabel = forcedLabel,
            sdhLabel = sdhLabel,
            commentaryLabel = commentaryLabel,
            joinMeta = joinMeta
        )
    }

    val sessionInitialSubtitleOptions = remember(
        visible,
        sessionInitialLanguageKey,
        sessionInitialSelectedOptionId
    ) {
        buildSessionOptions(sessionInitialLanguageKey, sessionInitialSelectedOptionId)
    }
    val sessionInitialOptionTargetId = remember(visible) {
        sessionInitialSelectedOptionId
            ?.takeIf { id -> sessionInitialSubtitleOptions.any { it.id == id } }
            ?: sessionInitialSubtitleOptions.firstOrNull()?.id
    }
    var selectedLanguageKey by remember(visible) {
        mutableStateOf(sessionInitialLanguageKey)
    }
    var selectedOptionId by remember(visible) {
        mutableStateOf(sessionInitialSelectedOptionId)
    }
    // The mark follows the player's actual selection while the panel is open, so a track Auto or On
    // picks after a mode change (or Off clearing one) shows here. Focus memory is not touched.
    var lastObservedSelection by remember(visible) { mutableStateOf(selectedInternalIndex to selectedAddonSubtitle) }
    LaunchedEffect(visible, selectedInternalIndex, selectedAddonSubtitle) {
        if (!visible) return@LaunchedEffect
        val observed = selectedInternalIndex to selectedAddonSubtitle
        if (observed == lastObservedSelection) return@LaunchedEffect
        lastObservedSelection = observed
        selectedOptionId = selectedSubtitleOptionId(
            internalTracks = internalTracks,
            selectedInternalIndex = selectedInternalIndex,
            selectedAddonSubtitle = selectedAddonSubtitle
        )
    }
    val subtitleOptions = remember(
        selectedLanguageKey,
        selectedOptionId,
        sessionInternalTracks,
        sessionAddonSubtitles,
        sessionInstalledSubtitleAddonOrder
    ) {
        buildSessionOptions(selectedLanguageKey, selectedOptionId)
    }
    var lastFocusedLanguageKey by remember(visible) {
        mutableStateOf(sessionInitialLanguageKey.takeIf { key -> languageItems.any { it.key == key } })
    }
    var optionFocusMemory by remember(visible) {
        mutableStateOf<Map<String, String>>(
            sessionInitialOptionTargetId
                ?.let { mapOf(sessionInitialLanguageKey to it) }
                ?: emptyMap()
        )
    }
    var optionEntryLanguageKey by remember(visible) { mutableStateOf(sessionInitialLanguageKey) }
    var styleEntryOptionId by remember(visible) { mutableStateOf(sessionInitialOptionTargetId) }
    var activeRail by remember(visible) { mutableStateOf<OverlayFocusRail?>(null) }
    var activeOptionFocusId by remember(visible) { mutableStateOf<String?>(sessionInitialOptionTargetId) }
    var activeStyleFocusKey by remember(visible) { mutableStateOf<String?>(null) }
    var lastStyleFocusKey by remember(visible) { mutableStateOf(persistedStyleFocusKey) }
    var revealStyleRail by remember(visible) {
        mutableStateOf(sessionInitialSelectedOptionId != null)
    }
    var languageFocusToken by remember(visible) { mutableIntStateOf(0) }
    var optionFocusToken by remember(visible) { mutableIntStateOf(0) }
    var styleFocusToken by remember(visible) { mutableIntStateOf(0) }
    var pendingLanguageFocusKey by remember(visible) { mutableStateOf<String?>(null) }
    var pendingOptionFocusId by remember(visible) { mutableStateOf<String?>(null) }
    var pendingOptionFocusLanguageKey by remember(visible) { mutableStateOf<String?>(null) }
    var pendingStyleFocusKey by remember(visible) { mutableStateOf<String?>(null) }
    val overlaySessionKey = remember(visible) { Any() }
    val languageInitialVisibleIndex = remember(visible, languageItems, sessionInitialLanguageKey) {
        preferredVisibleStartIndex(languageItems.indexOfFirst { it.key == sessionInitialLanguageKey })
    }
    val optionInitialVisibleIndex = remember(visible, sessionInitialSubtitleOptions, sessionInitialSelectedOptionId) {
        preferredVisibleStartIndex(sessionInitialSubtitleOptions.indexOfFirst { it.id == sessionInitialSelectedOptionId })
    }
    val languageListState = remember(overlaySessionKey) {
        LazyListState(firstVisibleItemIndex = languageInitialVisibleIndex)
    }
    val optionListState = remember(overlaySessionKey) {
        LazyListState(firstVisibleItemIndex = optionInitialVisibleIndex)
    }
    val styleListState = remember(overlaySessionKey) {
        LazyListState(firstVisibleItemIndex = 0)
    }
    val languageItemRequesters = rememberFocusRequesterMap(languageItems.map { it.key })
    val optionItemRequesters = rememberFocusRequesterMap(subtitleOptions.map { it.id })
    val styleRequesters = rememberStyleFocusRequesters()
    val optionRailVisible = selectedLanguageKey != SubtitleOffLanguageKey
    val styleRailVisible = optionRailVisible &&
        (revealStyleRail || subtitleOptions.any { it.id == selectedOptionId })
    val optionTargetId: String? = remember(subtitleOptions, optionFocusMemory, selectedLanguageKey, selectedOptionId) {
        selectedOptionId?.takeIf { id -> subtitleOptions.any { it.id == id } }
            ?: optionFocusMemory[selectedLanguageKey]?.takeIf { id -> subtitleOptions.any { it.id == id } }
            ?: subtitleOptions.firstOrNull()?.id
    }
    val styleTargetKey = remember(lastStyleFocusKey) {
        lastStyleFocusKey ?: StyleFocusKey.DelaySet
    }
    val isStyleDisabledByLibass = remember(
        useLibass,
        isUsingMpv,
        subtitleOptions,
        selectedOptionId,
        sessionInternalTracks,
        internalTracks,
        selectedInternalIndex,
        selectedAddonSubtitle,
        assAddonSubtitleUrls
    ) {
        val selectedOption = subtitleOptions.firstOrNull { it.id == selectedOptionId }
        SubtitleStyleLock.isLockedByAss(
            useLibass = useLibass,
            isUsingMpv = isUsingMpv,
            optionCodec = selectedOption?.takeIf { it.kind == SubtitleOptionKind.INTERNAL }
                ?.internalTrackIndex?.let { sessionInternalTracks.getOrNull(it) }?.codec,
            optionAddonUrl = selectedOption?.takeIf { it.kind == SubtitleOptionKind.ADDON }?.addonSubtitle?.url,
            liveCodec = internalTracks.getOrNull(selectedInternalIndex)?.codec,
            liveAddonUrl = selectedAddonSubtitle?.url,
            assUrlsByContent = assAddonSubtitleUrls
        )
    }

    fun requestLanguageFocus(targetKey: String?) {
        val resolvedKey = targetKey
            ?.takeIf { key -> languageItems.any { it.key == key } }
            ?: languageItems.firstOrNull()?.key
            ?: return
        pendingLanguageFocusKey = resolvedKey
        languageFocusToken += 1
    }

    fun requestOptionFocus(
        targetId: String?,
        languageKey: String = selectedLanguageKey,
        reason: String
    ) {
        val resolvedId = targetId ?: subtitleOptions.firstOrNull()?.id
            ?: return
        if (pendingOptionFocusId == resolvedId && pendingOptionFocusLanguageKey == languageKey) {
            return
        }
        if (
            activeRail == OverlayFocusRail.OPTION &&
            languageKey == selectedLanguageKey &&
            activeOptionFocusId == resolvedId
        ) {
            return
        }
        pendingOptionFocusId = resolvedId
        pendingOptionFocusLanguageKey = languageKey
        optionFocusToken += 1
    }

    fun requestStyleFocus(targetKey: String?, reason: String) {
        // ASS/SSA keeps its own look, but Delay is timing and stays reachable (#718).
        val requestedKey = if (isStyleDisabledByLibass) StyleFocusKey.DelaySet else targetKey ?: StyleFocusKey.DelaySet
        val resolvedKey = when {
            requestedKey.startsWith("${StyleFocusKey.OutlineColorPrefix}:") && !subtitleStyle.outlineEnabled -> {
                StyleFocusKey.OutlineToggle
            }
            requestedKey.isHdrBrightnessFocusKey() && !isEditingHdrStyle -> StyleFocusKey.OpacityDecrease
            else -> requestedKey
        }.takeIf { key -> styleRequesters.containsKey(key) } ?: StyleFocusKey.DelaySet
        if (
            pendingStyleFocusKey == resolvedKey &&
            activeRail == OverlayFocusRail.STYLE &&
            activeStyleFocusKey == resolvedKey
        ) {
            return
        }
        pendingStyleFocusKey = resolvedKey
        styleFocusToken += 1
    }

    fun moveFocusToLanguageRail() {
        requestLanguageFocus(optionEntryLanguageKey)
    }

    fun moveFocusToOptionRail() {
        optionEntryLanguageKey = lastFocusedLanguageKey ?: selectedLanguageKey
        requestOptionFocus(
            targetId = optionTargetId,
            languageKey = selectedLanguageKey,
            reason = "language_to_option"
        )
    }

    fun moveFocusBackToOptionRail() {
        val targetId = styleEntryOptionId?.takeIf { id -> subtitleOptions.any { it.id == id } }
            ?: optionTargetId
        requestOptionFocus(
            targetId = targetId,
            languageKey = selectedLanguageKey,
            reason = "style_to_option"
        )
    }

    fun moveFocusToStyleRail() {
        styleEntryOptionId = optionFocusMemory[selectedLanguageKey]?.takeIf { id ->
            subtitleOptions.any { it.id == id }
        } ?: selectedOptionId?.takeIf { id ->
            subtitleOptions.any { it.id == id }
        } ?: subtitleOptions.firstOrNull()?.id
        revealStyleRail = true
        requestStyleFocus(targetKey = styleTargetKey, reason = "option_to_style")
    }

    PlayerSidePanel(visible = visible, width = PlayerPanelWidth.Detail, modifier = modifier) {
        LaunchedEffect(visible) {
            if (!visible) return@LaunchedEffect
            if (sessionInitialLanguageKey != SubtitleOffLanguageKey && sessionInitialSelectedOptionId != null) {
                requestOptionFocus(
                    targetId = sessionInitialSelectedOptionId,
                    languageKey = sessionInitialLanguageKey,
                    reason = "overlay_open"
                )
            } else {
                requestLanguageFocus(sessionInitialLanguageKey)
            }
        }

        // Once per open: languageItems is rebuilt on every addon response, and scrolling back to
        // the initial language each time pulled the rail away from where the user had moved (#720).
        var initialLanguageScrolled by remember(visible) { mutableStateOf(false) }
        LaunchedEffect(visible, sessionInitialLanguageKey, languageItems) {
            if (!visible || initialLanguageScrolled) return@LaunchedEffect
            val targetIndex = languageItems.indexOfFirst { it.key == sessionInitialLanguageKey }
            if (targetIndex >= 0) {
                // Set once the scroll completes: a cancelled scroll (the list changed) retries.
                languageListState.scrollItemIntoView(targetIndex)
                initialLanguageScrolled = true
            }
        }

        LaunchedEffect(visible, selectedOptionId) {
            if (visible && selectedOptionId != null) {
                revealStyleRail = true
            }
        }

        LaunchedEffect(languageItems) {
            val keysBefore = languageKeysBeforeExpand ?: return@LaunchedEffect
            languageKeysBeforeExpand = null
            requestLanguageFocus(
                languageItems.firstOrNull { it.key !in keysBefore }?.key ?: SubtitleOffLanguageKey
            )
        }

        LaunchedEffect(visible, styleRailVisible, styleFocusToken, isStyleDisabledByLibass) {
            if (!visible || !styleRailVisible || styleFocusToken <= 0) return@LaunchedEffect
            val targetKey = pendingStyleFocusKey ?: return@LaunchedEffect
            val requester = styleRequesters[targetKey] ?: run {
                pendingStyleFocusKey = null
                return@LaunchedEffect
            }
            val targetIndex = styleListIndexForFocusKey(targetKey, hasHdrBrightnessItem = isEditingHdrStyle)
            repeat(8) { attempt ->
                styleListState.scrollItemIntoView(targetIndex)
                requester.requestFocusAfterFrames(frames = if (attempt == 0) 2 else 1)
                if (activeRail == OverlayFocusRail.STYLE && activeStyleFocusKey == targetKey) {
                    pendingStyleFocusKey = null
                    return@LaunchedEffect
                }
            }
            pendingStyleFocusKey = null
        }

        Column(verticalArrangement = Arrangement.Top) {
            PlayerPanelHeader(
                title = stringResource(R.string.subtitle_dialog_title),
                onClose = onDismiss
            )

            SubtitleModeSwitch(
                mode = subtitleStyle.mode,
                onModeSelected = { mode ->
                    // Off drops the full subtitle now, so the list stops marking it. Focus memory
                    // is left alone. Auto and On pick asynchronously; the mark follows on reopen.
                    if (mode == SubtitleMode.OFF) {
                        selectedOptionId = null
                        revealStyleRail = false
                    }
                    onEvent(PlayerEvent.OnSetSubtitleMode(mode))
                }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SubtitleLanguageRail(
                    items = languageItems,
                    selectedLanguageKey = selectedLanguageKey,
                    listState = languageListState,
                    itemFocusRequesters = languageItemRequesters,
                    focusTargetKey = pendingLanguageFocusKey,
                    focusToken = languageFocusToken,
                    onFocusRequestConsumed = {
                        pendingLanguageFocusKey = null
                    },
                    addonStatus = addonRailStatus,
                    onRetryAddons = onRetryAddonSubtitles,
                    onMoveRight = if (optionRailVisible && subtitleOptions.isNotEmpty()) ::moveFocusToOptionRail else null,
                    onLanguageSelected = onLanguageSelected@{ languageKey ->
                        if (languageKey == SubtitleAllLanguagesKey) {
                            languageKeysBeforeExpand = languageItems.map { it.key }.toSet()
                            showAllLanguages = true
                            return@onLanguageSelected
                        }
                        selectedLanguageKey = languageKey
                        lastFocusedLanguageKey = languageKey
                        optionEntryLanguageKey = languageKey
                        activeRail = OverlayFocusRail.LANGUAGE
                        if (languageKey == SubtitleOffLanguageKey) {
                            selectedOptionId = null
                            revealStyleRail = false
                            onDisableSubtitles()
                        } else {
                            val nextOptions = buildSessionOptions(languageKey, selectedOptionId)
                            // Browsing another language does not change what is playing, so the
                            // active track's id is kept; it is simply not in this language's list.
                            val nextSelectedId = selectedOptionId?.takeIf { id ->
                                nextOptions.any { it.id == id }
                            }
                            val nextTargetId = nextSelectedId
                                ?: optionFocusMemory[languageKey]?.takeIf { id ->
                                    nextOptions.any { it.id == id }
                                }
                                ?: nextOptions.firstOrNull()?.id
                            if (nextTargetId != null) {
                                optionFocusMemory = optionFocusMemory + (languageKey to nextTargetId)
                            }
                            revealStyleRail = nextSelectedId != null
                            requestOptionFocus(
                                targetId = nextTargetId,
                                languageKey = languageKey,
                                reason = "language_select"
                            )
                        }
                    },
                    onLanguageFocused = onLanguageFocused@{ key ->
                        if (key == SubtitleAllLanguagesKey) {
                            activeRail = OverlayFocusRail.LANGUAGE
                            return@onLanguageFocused
                        }
                        lastFocusedLanguageKey = key
                        optionEntryLanguageKey = key
                        activeRail = OverlayFocusRail.LANGUAGE
                        activeStyleFocusKey = null
                        // A language's options show as soon as it is focused, so Right reaches
                        // them without an OK first (#772). Off still needs OK: focusing it
                        // mustn't turn subtitles off.
                        if (key != SubtitleOffLanguageKey && key != selectedLanguageKey) {
                            selectedLanguageKey = key
                        }
                    }
                )

                RailFadeIn(visible = optionRailVisible) {
                    SubtitleOptionsRail(
                        selectedLanguageKey = selectedLanguageKey,
                        options = subtitleOptions,
                        isLoadingAddons = sessionIsLoadingAddons,
                        loadingAddonSubtitleUrl = loadingAddonSubtitleUrl,
                        listState = optionListState,
                        itemFocusRequesters = optionItemRequesters,
                        focusTargetId = pendingOptionFocusId,
                        focusLanguageKey = pendingOptionFocusLanguageKey,
                        focusToken = optionFocusToken,
                        onFocusRequestConsumed = {
                            pendingOptionFocusId = null
                            pendingOptionFocusLanguageKey = null
                        },
                        onOptionFocused = {
                            optionFocusMemory = optionFocusMemory + (selectedLanguageKey to it)
                            styleEntryOptionId = it
                            activeOptionFocusId = it
                            activeRail = OverlayFocusRail.OPTION
                            activeStyleFocusKey = null
                        },
                        onMoveLeft = ::moveFocusToLanguageRail,
                        onMoveRight = ::moveFocusToStyleRail,
                        onInternalTrackSelected = { optionId, trackIndex ->
                            selectedOptionId = optionId
                            optionFocusMemory = optionFocusMemory + (selectedLanguageKey to optionId)
                            styleEntryOptionId = optionId
                            activeOptionFocusId = optionId
                            activeRail = OverlayFocusRail.OPTION
                            onInternalTrackSelected(trackIndex)
                            revealStyleRail = true
                        },
                        onAddonSubtitleSelected = { optionId, subtitle ->
                            // No optimistic mark: it follows the player's selection (the effect on
                            // selectedAddonSubtitle above), so a download that fails, or mpv still
                            // loading, never shows as selected (#716).
                            optionFocusMemory = optionFocusMemory + (selectedLanguageKey to optionId)
                            styleEntryOptionId = optionId
                            activeOptionFocusId = optionId
                            activeRail = OverlayFocusRail.OPTION
                            onAddonSubtitleSelected(subtitle)
                            revealStyleRail = true
                        },
                        onOptionLongPressed = { optionId ->
                            activeOptionFocusId = optionId
                            activeRail = OverlayFocusRail.OPTION
                            if (optionId == selectedOptionId) {
                                selectedOptionId = null
                                revealStyleRail = false
                                onDisableSubtitles()
                            }
                        }
                    )
                }

                RailFadeIn(visible = styleRailVisible) {
                    SubtitleStyleRail(
                        subtitleStyle = subtitleStyle,
                        isEditingHdrStyle = isEditingHdrStyle,
                        subtitleDelayMs = subtitleDelayMs,
                        listState = styleListState,
                        onMoveLeft = ::moveFocusBackToOptionRail,
                        focusRequesters = styleRequesters,
                        onStyleFocused = {
                            activeRail = OverlayFocusRail.STYLE
                            activeStyleFocusKey = it
                            pendingStyleFocusKey = null
                            lastStyleFocusKey = it
                            persistedStyleFocusKey = it
                        },
                        onEvent = onEvent,
                        isStyleDisabledByLibass = isStyleDisabledByLibass,
                        // mpv draws the system caption style too (#936), so its look is greyed out alike.
                        isLookFromSystemStyle = systemCaptionStyleApplies(metaContext, subtitleStyle)
                    )
                }
            }
        }
    }
}

@Composable
private fun RailFadeIn(
    visible: Boolean,
    content: @Composable () -> Unit
) {
    // AnimatedVisibility retargets from the current alpha when a rail is toggled mid-fade.
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(FetchMotion.tokens.durations.quick, easing = FetchMotion.tokens.easings.out)),
        exit = fadeOut(tween(FetchMotion.tokens.durations.quick, easing = FetchMotion.tokens.easings.out)),
        modifier = Modifier
            // A rail that is fading out must not take D-pad focus.
            .focusProperties { onEnter = { if (!visible) cancelFocusChange() } }
            .focusGroup()
    ) {
        content()
    }
}

@Composable
private fun SubtitleLanguageRail(
    items: List<SubtitleLanguageRailItem>,
    selectedLanguageKey: String,
    listState: LazyListState,
    itemFocusRequesters: Map<String, FocusRequester>,
    focusTargetKey: String?,
    focusToken: Int,
    onFocusRequestConsumed: () -> Unit,
    addonStatus: AddonSubtitleRailStatus?,
    onRetryAddons: () -> Unit,
    onMoveRight: (() -> Unit)?,
    onLanguageSelected: (String) -> Unit,
    onLanguageFocused: (String) -> Unit
) {
    LaunchedEffect(focusToken) {
        if (focusToken <= 0) return@LaunchedEffect
        val targetKey = focusTargetKey ?: return@LaunchedEffect
        val targetIndex = items.indexOfFirst { it.key == targetKey }
            .takeIf { it >= 0 }
            ?: run {
                onFocusRequestConsumed()
                return@LaunchedEffect
            }
        listState.scrollItemIntoView(targetIndex)
        itemFocusRequesters[targetKey]?.requestFocusAfterFrames()
        onFocusRequestConsumed()
    }

    // Retry (#715, #951): the status row stays focusable while the retry loads, so focus does not
    // jump to another row when Retry is replaced; when loading ends, focus moves on purpose.
    val statusFocusRequester = remember { FocusRequester() }
    var holdFocusOnStatus by remember { mutableStateOf(false) }
    LaunchedEffect(addonStatus, holdFocusOnStatus) {
        if (!holdFocusOnStatus) return@LaunchedEffect
        when (addonStatus) {
            AddonSubtitleRailStatus.LOADING, AddonSubtitleRailStatus.FAILED -> {
                listState.scrollItemIntoView(items.size)
                statusFocusRequester.requestFocusAfterFrames()
                if (addonStatus == AddonSubtitleRailStatus.FAILED) holdFocusOnStatus = false
            }
            else -> {
                // Loaded: the last language row, where the addon languages were added. The hold
                // is cleared after the request, since clearing it restarts this effect.
                items.lastOrNull()?.let { last ->
                    listState.scrollItemIntoView(items.lastIndex)
                    itemFocusRequesters[last.key]?.requestFocusAfterFrames()
                }
                holdFocusOnStatus = false
            }
        }
    }

    RailColumn(width = 140.dp, title = stringResource(R.string.subtitle_tab_languages)) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs),
            contentPadding = PaddingValues(top = FetchTheme.spacing.sm, bottom = FetchTheme.spacing.sm),
            modifier = Modifier
                .heightIn(max = 720.dp)
        ) {
            items(items = items, key = { item -> item.key }) { item ->
                SubtitleLanguageCard(
                    item = item,
                    isSelected = item.key == selectedLanguageKey,
                    onClick = { onLanguageSelected(item.key) },
                    focusRequester = itemFocusRequesters[item.key],
                    onMoveRight = onMoveRight.takeIf { item.key != SubtitleAllLanguagesKey },
                    onFocused = { onLanguageFocused(item.key) }
                )
            }
            when (addonStatus) {
                AddonSubtitleRailStatus.LOADING -> item(key = "addon_status") {
                    if (holdFocusOnStatus) {
                        // Takes the focus the Retry row had until the retry finishes.
                        SubtitleLanguageCard(
                            item = SubtitleLanguageRailItem(
                                key = "addon_retry",
                                label = stringResource(R.string.subtitle_loading_addon),
                                count = 0
                            ),
                            isSelected = false,
                            onClick = {},
                            focusRequester = statusFocusRequester,
                            onMoveRight = null,
                            onFocused = {}
                        )
                    } else {
                        OverlayLoadingCard(text = stringResource(R.string.subtitle_loading_addon))
                    }
                }
                AddonSubtitleRailStatus.EMPTY -> item(key = "addon_status") {
                    OverlayEmptyCard(text = stringResource(R.string.subtitle_no_addon))
                }
                AddonSubtitleRailStatus.FAILED -> item(key = "addon_status") {
                    Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)) {
                        OverlayEmptyCard(text = stringResource(R.string.subtitle_addon_load_failed))
                        SubtitleLanguageCard(
                            item = SubtitleLanguageRailItem(
                                key = "addon_retry",
                                label = stringResource(R.string.subtitle_addon_retry),
                                count = 0
                            ),
                            isSelected = false,
                            onClick = {
                                holdFocusOnStatus = true
                                onRetryAddons()
                            },
                            focusRequester = statusFocusRequester,
                            onMoveRight = null,
                            onFocused = {}
                        )
                    }
                }
                null -> Unit
            }
        }
    }
}

@Composable
private fun SubtitleOptionsRail(
    selectedLanguageKey: String,
    options: List<SubtitleOptionRailItem>,
    isLoadingAddons: Boolean,
    loadingAddonSubtitleUrl: String?,
    listState: LazyListState,
    itemFocusRequesters: Map<String, FocusRequester>,
    focusTargetId: String?,
    focusLanguageKey: String?,
    focusToken: Int,
    onFocusRequestConsumed: () -> Unit,
    onOptionFocused: (String) -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onInternalTrackSelected: (String, Int) -> Unit,
    onAddonSubtitleSelected: (String, Subtitle) -> Unit,
    onOptionLongPressed: (String) -> Unit
) {
    LaunchedEffect(focusToken) {
        if (focusToken <= 0) return@LaunchedEffect
        val requestLanguageKey = focusLanguageKey
            ?: run {
                onFocusRequestConsumed()
                return@LaunchedEffect
            }
        if (requestLanguageKey != selectedLanguageKey) {
            onFocusRequestConsumed()
            return@LaunchedEffect
        }
        val targetId = focusTargetId
            ?.takeIf { id -> options.any { it.id == id } }
            ?: run {
                onFocusRequestConsumed()
                return@LaunchedEffect
            }
        val targetIndex = options.indexOfFirst { it.id == targetId }
            .takeIf { it >= 0 }
            ?: run {
                onFocusRequestConsumed()
                return@LaunchedEffect
            }
        listState.scrollItemIntoView(targetIndex)
        itemFocusRequesters[targetId]?.requestFocusAfterFrames()
        onFocusRequestConsumed()
    }

    RailColumn(width = 220.dp, title = stringResource(R.string.subtitle_dialog_title)) {
        when {
            selectedLanguageKey == SubtitleOffLanguageKey -> {
                OverlayEmptyCard(text = stringResource(R.string.subtitle_none))
            }

            options.isEmpty() && isLoadingAddons -> {
                OverlayLoadingCard(text = stringResource(R.string.subtitle_loading_addon))
            }

            options.isEmpty() -> {
                OverlayEmptyCard(text = stringResource(R.string.subtitle_no_addon))
            }

            else -> {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs),
                    contentPadding = PaddingValues(top = FetchTheme.spacing.sm, bottom = FetchTheme.spacing.sm),
                    modifier = Modifier
                        .heightIn(max = 720.dp)
                ) {
                    items(items = options, key = { option -> option.id }) { option ->
                        SubtitleOptionCard(
                            item = option,
                            isLoading = loadingAddonSubtitleUrl != null &&
                                option.addonSubtitle?.url == loadingAddonSubtitleUrl,
                            focusRequester = itemFocusRequesters[option.id],
                            onMoveLeft = onMoveLeft,
                            onMoveRight = onMoveRight,
                            onFocused = { onOptionFocused(option.id) },
                            onClick = {
                                when (option.kind) {
                                    SubtitleOptionKind.INTERNAL -> {
                                        option.internalTrackIndex?.let { trackIndex ->
                                            onInternalTrackSelected(option.id, trackIndex)
                                        }
                                    }

                                    SubtitleOptionKind.ADDON -> {
                                        option.addonSubtitle?.let { subtitle ->
                                            onAddonSubtitleSelected(option.id, subtitle)
                                        }
                                    }
                                }
                            },
                            onLongClick = { onOptionLongPressed(option.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleStyleRail(
    subtitleStyle: SubtitleStyleSettings,
    isEditingHdrStyle: Boolean,
    subtitleDelayMs: Int,
    listState: LazyListState,
    onMoveLeft: () -> Unit,
    focusRequesters: Map<String, FocusRequester>,
    onStyleFocused: (String) -> Unit,
    onEvent: (PlayerEvent) -> Unit,
    isStyleDisabledByLibass: Boolean = false,
    /**
     * The TV's caption style replaces size, colours and outline on the standard player (#453), so
     * those steppers would change nothing on screen (#780). Delay and position stay the app's.
     */
    isLookFromSystemStyle: Boolean = false
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moveLeftKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_RIGHT else android.view.KeyEvent.KEYCODE_DPAD_LEFT
    val dispatchStyleEvent: (PlayerEvent) -> Unit = { event ->
        if (!isStyleDisabledByLibass) {
            onEvent(event)
        }
    }
    // Locked cards are dimmed and skipped by D-pad focus; the Delay card is never locked (#718).
    val styleCardModifier = if (isStyleDisabledByLibass) {
        Modifier.alpha(0.35f).focusProperties { canFocus = false }
    } else {
        Modifier
    }
    val dispatchLookEvent: (PlayerEvent) -> Unit = { event -> if (!isLookFromSystemStyle) dispatchStyleEvent(event) }
    val lookCardModifier = if (isLookFromSystemStyle && !isStyleDisabledByLibass) Modifier.alpha(0.35f) else styleCardModifier
    RailColumn(
        width = 212.dp,
        title = stringResource(R.string.subtitle_style_title)
    ) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = FetchTheme.spacing.sm),
            modifier = Modifier
                .heightIn(max = 720.dp)
        ) {
            item {
                Card(
                    onClick = { onEvent(PlayerEvent.OnShowSubtitleDelayOverlay) },
                    colors = playerChoiceRowColors(selected = false),
                    shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(requireNotNull(focusRequesters[StyleFocusKey.DelaySet]))
                        .onPreviewKeyEvent { event ->
                            when (event.nativeKeyEvent.keyCode) {
                                moveLeftKey -> {
                                    when (event.nativeKeyEvent.action) {
                                        android.view.KeyEvent.ACTION_DOWN -> {
                                            onMoveLeft()
                                            true
                                        }

                                        android.view.KeyEvent.ACTION_UP -> true
                                        else -> false
                                    }
                                }

                                else -> false
                            }
                        }
                        .onFocusChanged { if (it.isFocused) onStyleFocused(StyleFocusKey.DelaySet) },
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = FetchTheme.spacing.md, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.subtitle_tab_delay),
                            style = MaterialTheme.typography.bodyMedium,
                            color = FetchTheme.colors.Player.TextPrimary
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = formatSubtitleDelay(subtitleDelayMs),
                                style = MaterialTheme.typography.bodyMedium,
                                color = FetchTheme.colors.Player.TextTertiary
                            )
                        }
                    }
                }
            }
            if (isStyleDisabledByLibass) {
                // Says why the cards below are dimmed (#718).
                item {
                    Text(
                        text = stringResource(R.string.subtitle_style_locked_ass),
                        style = MaterialTheme.typography.bodySmall,
                        color = FetchTheme.colors.Player.TextTertiary,
                        modifier = Modifier.padding(horizontal = FetchTheme.spacing.xs)
                    )
                }
            }
            item {
                OverlaySectionCard(
                    title = stringResource(R.string.subtitle_style_font_size),
                    modifier = lookCardModifier
                ) {
                    StepperRow(
                        label = stringResource(R.string.subtitle_style_font_size),
                        value = "${subtitleStyle.size}%",
                        onDecrease = { dispatchLookEvent(PlayerEvent.OnSetSubtitleSize(subtitleStyle.size - 10)) },
                        onIncrease = { dispatchLookEvent(PlayerEvent.OnSetSubtitleSize(subtitleStyle.size + 10)) },
                        onMoveLeft = onMoveLeft,
                        decrementFocusRequester = focusRequesters[StyleFocusKey.FontSizeDecrease],
                        incrementFocusRequester = focusRequesters[StyleFocusKey.FontSizeIncrease],
                        decrementFocusKey = StyleFocusKey.FontSizeDecrease,
                        incrementFocusKey = StyleFocusKey.FontSizeIncrease,
                        onFocusChanged = onStyleFocused
                    )
                }
            }
            item {
                OverlaySectionCard(
                    title = stringResource(R.string.subtitle_style_bold),
                    modifier = lookCardModifier
                ) {
                    ToggleChip(
                        label = if (subtitleStyle.bold) stringResource(R.string.subtitle_style_on) else stringResource(R.string.subtitle_style_off),
                        isEnabled = subtitleStyle.bold,
                        onMoveLeft = onMoveLeft,
                        focusRequester = focusRequesters[StyleFocusKey.Bold],
                        focusKey = StyleFocusKey.Bold,
                        onFocused = onStyleFocused,
                        onClick = { dispatchLookEvent(PlayerEvent.OnSetSubtitleBold(!subtitleStyle.bold)) }
                    )
                }
            }
            item {
                OverlaySectionCard(
                    title = if (isEditingHdrStyle) {
                        stringResource(R.string.subtitle_style_text_color_hdr)
                    } else {
                        stringResource(R.string.subtitle_style_text_color)
                    },
                    modifier = lookCardModifier
                ) {
                    ColorChipRow(
                        colors = SubtitleTextColorPresets,
                        selectedColor = subtitleStyle.textColor,
                        onMoveLeft = onMoveLeft,
                        focusRequesters = focusRequesters,
                        focusKeyPrefix = StyleFocusKey.TextColorPrefix,
                        onFocused = onStyleFocused,
                        onColorSelected = { color -> dispatchLookEvent(PlayerEvent.OnSetSubtitleTextColor(color)) }
                    )
                }
            }
            item {
                OverlaySectionCard(
                    title = if (isEditingHdrStyle) {
                        stringResource(R.string.subtitle_style_text_opacity_hdr)
                    } else {
                        stringResource(R.string.subtitle_style_text_opacity)
                    },
                    modifier = lookCardModifier
                ) {
                    val currentColor = Color(subtitleStyle.textColor)
                    val currentAlphaPercent = (currentColor.alpha * 100f).roundToInt().coerceIn(0, 100)
                    StepperRow(
                        label = if (isEditingHdrStyle) {
                            stringResource(R.string.subtitle_style_text_opacity_hdr)
                        } else {
                            stringResource(R.string.subtitle_style_text_opacity)
                        },
                        value = "$currentAlphaPercent%",
                        onDecrease = {
                            val newAlpha = (currentAlphaPercent - 10).coerceAtLeast(0) / 100f
                            dispatchLookEvent(PlayerEvent.OnSetSubtitleTextColor(currentColor.copy(alpha = newAlpha).toArgb()))
                        },
                        onIncrease = {
                            val newAlpha = (currentAlphaPercent + 10).coerceAtMost(100) / 100f
                            dispatchLookEvent(PlayerEvent.OnSetSubtitleTextColor(currentColor.copy(alpha = newAlpha).toArgb()))
                        },
                        onMoveLeft = onMoveLeft,
                        decrementFocusRequester = focusRequesters[StyleFocusKey.OpacityDecrease],
                        incrementFocusRequester = focusRequesters[StyleFocusKey.OpacityIncrease],
                        decrementFocusKey = StyleFocusKey.OpacityDecrease,
                        incrementFocusKey = StyleFocusKey.OpacityIncrease,
                        onFocusChanged = onStyleFocused
                    )
                }
            }
            if (isEditingHdrStyle) {
                item {
                    OverlaySectionCard(
                        title = stringResource(R.string.subtitle_style_brightness_hdr),
                        modifier = lookCardModifier
                    ) {
                        StepperRow(
                            label = stringResource(R.string.subtitle_style_brightness_hdr),
                            value = "${subtitleStyle.hdrBrightness}%",
                            onDecrease = {
                                dispatchLookEvent(PlayerEvent.OnSetSubtitleHdrBrightness(subtitleStyle.hdrBrightness - 10))
                            },
                            onIncrease = {
                                dispatchLookEvent(PlayerEvent.OnSetSubtitleHdrBrightness(subtitleStyle.hdrBrightness + 10))
                            },
                            onMoveLeft = onMoveLeft,
                            decrementFocusRequester = focusRequesters[StyleFocusKey.HdrBrightnessDecrease],
                            incrementFocusRequester = focusRequesters[StyleFocusKey.HdrBrightnessIncrease],
                            decrementFocusKey = StyleFocusKey.HdrBrightnessDecrease,
                            incrementFocusKey = StyleFocusKey.HdrBrightnessIncrease,
                            onFocusChanged = onStyleFocused
                        )
                    }
                }
            }
            item {
                OverlaySectionCard(
                    title = stringResource(R.string.subtitle_style_outline),
                    modifier = lookCardModifier
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)) {
                        ToggleChip(
                            label = if (subtitleStyle.outlineEnabled) stringResource(R.string.subtitle_style_on) else stringResource(R.string.subtitle_style_off),
                            isEnabled = subtitleStyle.outlineEnabled,
                            onMoveLeft = onMoveLeft,
                            focusRequester = focusRequesters[StyleFocusKey.OutlineToggle],
                            focusKey = StyleFocusKey.OutlineToggle,
                            onFocused = onStyleFocused,
                            onClick = { dispatchLookEvent(PlayerEvent.OnSetSubtitleOutlineEnabled(!subtitleStyle.outlineEnabled)) }
                        )
                        ColorChipRow(
                            colors = SubtitleOutlineColorPresets,
                            selectedColor = subtitleStyle.outlineColor,
                            enabled = subtitleStyle.outlineEnabled,
                            onMoveLeft = onMoveLeft,
                            focusRequesters = focusRequesters,
                            focusKeyPrefix = StyleFocusKey.OutlineColorPrefix,
                            onFocused = onStyleFocused,
                            // The chips only take clicks while the outline is on.
                            onColorSelected = { color ->
                                if (!subtitleStyle.outlineEnabled) {
                                    dispatchLookEvent(PlayerEvent.OnSetSubtitleOutlineEnabled(true))
                                }
                                dispatchLookEvent(PlayerEvent.OnSetSubtitleOutlineColor(color))
                            }
                        )
                    }
                }
            }
            item {
                OverlaySectionCard(
                    title = stringResource(R.string.subtitle_style_bottom_offset),
                    modifier = styleCardModifier
                ) {
                    StepperRow(
                        label = stringResource(R.string.subtitle_style_bottom_offset),
                        value = subtitleStyle.verticalOffset.toString(),
                        onDecrease = { dispatchStyleEvent(PlayerEvent.OnSetSubtitleVerticalOffset(subtitleStyle.verticalOffset - 5)) },
                        onIncrease = { dispatchStyleEvent(PlayerEvent.OnSetSubtitleVerticalOffset(subtitleStyle.verticalOffset + 5)) },
                        onMoveLeft = onMoveLeft,
                        decrementFocusRequester = focusRequesters[StyleFocusKey.OffsetDecrease],
                        incrementFocusRequester = focusRequesters[StyleFocusKey.OffsetIncrease],
                        decrementFocusKey = StyleFocusKey.OffsetDecrease,
                        incrementFocusKey = StyleFocusKey.OffsetIncrease,
                        onFocusChanged = onStyleFocused
                    )
                }
            }
            item {
                Card(
                    onClick = { dispatchStyleEvent(PlayerEvent.OnResetSubtitleDefaults) },
                    colors = playerChoiceRowColors(selected = false),
                    shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
                    modifier = Modifier
                        .then(styleCardModifier)
                        .focusRequester(requireNotNull(focusRequesters[StyleFocusKey.Reset]))
                        .onPreviewKeyEvent { event ->
                            when (event.nativeKeyEvent.keyCode) {
                                moveLeftKey -> {
                                    when (event.nativeKeyEvent.action) {
                                        android.view.KeyEvent.ACTION_DOWN -> {
                                            onMoveLeft()
                                            true
                                        }

                                        android.view.KeyEvent.ACTION_UP -> true
                                        else -> false
                                    }
                                }

                                else -> false
                            }
                        }
                        .onFocusChanged { if (it.isFocused) onStyleFocused(StyleFocusKey.Reset) },
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
                ) {
                    Text(
                        text = stringResource(R.string.subtitle_reset_defaults),
                        style = MaterialTheme.typography.bodyMedium,
                        color = FetchTheme.colors.Player.TextPrimary,
                        modifier = Modifier.padding(horizontal = FetchTheme.spacing.md, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RailColumn(
    width: androidx.compose.ui.unit.Dp,
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = FetchTheme.colors.TextTertiary
        )
        content()
    }
}

@Composable
private fun SubtitleLanguageCard(
    item: SubtitleLanguageRailItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
    onMoveRight: (() -> Unit)?,
    onFocused: () -> Unit
) {
    val textColor = playerChoiceRowContentColor(selected = isSelected)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moveToOptionsKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_LEFT else android.view.KeyEvent.KEYCODE_DPAD_RIGHT

    Card(
        onClick = onClick,
        modifier = Modifier
            .playerChoiceSemantics(selected = isSelected)
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                when (event.nativeKeyEvent.keyCode) {
                    moveToOptionsKey -> {
                        val moveRight = onMoveRight ?: return@onPreviewKeyEvent false
                        when (event.nativeKeyEvent.action) {
                            android.view.KeyEvent.ACTION_DOWN -> {
                                moveRight()
                                true
                            }

                            android.view.KeyEvent.ACTION_UP -> true
                            else -> false
                        }
                    }

                    else -> false
                }
            }
            .onFocusChanged {
                if (it.isFocused) {
                    onFocused()
                }
            },
        colors = playerChoiceRowColors(selected = isSelected),
        shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
        border = playerChoiceRowBorder(selected = isSelected),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyLarge,
                color = textColor,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (item.count > 0) {
                androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(6.dp))
                CountBadge(count = item.count, selected = isSelected)
            }
        }
    }
}

@Composable
private fun SubtitleOptionCard(
    item: SubtitleOptionRailItem,
    isLoading: Boolean,
    focusRequester: FocusRequester?,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val titleColor = playerChoiceRowContentColor(selected = item.isSelected)
    val metaColor = if (item.isSelected) {
        FetchTheme.colors.OnSelectedRowMuted
    } else {
        FetchTheme.colors.TextTertiary
    }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moveLeftKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_RIGHT else android.view.KeyEvent.KEYCODE_DPAD_LEFT
    val moveRightKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_LEFT else android.view.KeyEvent.KEYCODE_DPAD_RIGHT

    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier
            .playerChoiceSemantics(selected = item.isSelected)
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                when (event.nativeKeyEvent.keyCode) {
                    moveLeftKey -> {
                        when (event.nativeKeyEvent.action) {
                            android.view.KeyEvent.ACTION_DOWN -> {
                                onMoveLeft()
                                true
                            }

                            android.view.KeyEvent.ACTION_UP -> true
                            else -> false
                        }
                    }

                    moveRightKey -> {
                        when (event.nativeKeyEvent.action) {
                            android.view.KeyEvent.ACTION_DOWN -> {
                                onMoveRight()
                                true
                            }

                            android.view.KeyEvent.ACTION_UP -> true
                            else -> false
                        }
                    }

                    else -> false
                }
            }
            .onFocusChanged {
                if (it.isFocused) {
                    onFocused()
                }
            },
        colors = playerChoiceRowColors(selected = item.isSelected),
        shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
        border = playerChoiceRowBorder(selected = item.isSelected),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FetchTheme.spacing.md, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row( // AutoSync hook: room for the "Auto synced" chip beside the source
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SourceChip(label = item.sourceLabel, selected = item.isSelected)
                    item.addonSubtitle?.let { AutoSyncedChip(it.url, item.isSelected) } // AutoSync hook
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = titleColor
                )
                if (!item.meta.isNullOrBlank()) {
                    Text(
                        text = item.meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = metaColor
                    )
                }
            }
            if (isLoading) {
                LoadingIndicator(modifier = Modifier.size(FetchTheme.spacing.lg))
            } else if (item.isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = FetchTheme.colors.OnSelectedRow
                )
            }
        }
    }
}

@Composable
private fun CountBadge(
    count: Int,
    selected: Boolean
) {
    Box(
        modifier = Modifier
            .background(
                color = if (selected) {
                    FetchTheme.colors.SelectedRowChip
                } else {
                    FetchTheme.colors.Secondary.copy(alpha = 0.85f)
                },
                shape = RoundedCornerShape(FetchTheme.radii.full)
            )
            .padding(horizontal = FetchTheme.spacing.sm, vertical = 3.dp)
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = FetchTheme.colors.OnSecondary
        )
    }
}

@Composable
private fun SourceChip(label: String, selected: Boolean = false) {
    Box(
        modifier = Modifier
            .background(
                if (selected) {
                    FetchTheme.colors.SelectedRowChip
                } else {
                    FetchTheme.colors.Player.Control
                },
                RoundedCornerShape(FetchTheme.radii.full)
            )
            .then(
                if (selected) {
                    Modifier.border(
                        width = FetchTheme.spacing.hairline,
                        color = FetchTheme.colors.OnSecondary.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(FetchTheme.radii.full)
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = FetchTheme.spacing.sm, vertical = 3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) {
                FetchTheme.colors.OnSelectedRow
            } else {
                FetchTheme.colors.Player.TextTertiary
            }
        )
    }
}

@Composable
private fun OverlayLoadingCard(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.md),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LoadingIndicator(modifier = Modifier.size(FetchTheme.spacing.xl), contentDescription = null)
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.TextTertiary
            )
        }
    }
}

@Composable
private fun OverlayEmptyCard(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FetchTheme.spacing.sm, vertical = FetchTheme.spacing.md)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = FetchTheme.colors.TextTertiary
        )
    }
}

@Composable
private fun OverlaySectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.Player.TextPrimary
        )
        content()
    }
}

@Composable
private fun StepperRow(
    label: String,
    value: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    valueWidth: Dp = 84.dp,
    onMoveLeft: (() -> Unit)? = null,
    decrementFocusRequester: FocusRequester? = null,
    incrementFocusRequester: FocusRequester? = null,
    decrementFocusKey: String? = null,
    incrementFocusKey: String? = null,
    onFocusChanged: ((String) -> Unit)? = null
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StepperButton(
            icon = Icons.Default.Remove,
            contentDescription = stringResource(R.string.cd_decrease_setting, label),
            value = value,
            onClick = onDecrease,
            onMoveLeft = onMoveLeft,
            focusRequester = decrementFocusRequester,
            focusKey = decrementFocusKey,
            onFocused = onFocusChanged
        )
        Box(
            modifier = Modifier
                .width(valueWidth)
                .background(FetchTheme.colors.Player.Control, RoundedCornerShape(FetchTheme.radii.md))
                .padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = FetchTheme.colors.Player.TextPrimary
            )
        }
        StepperButton(
            icon = Icons.Default.Add,
            contentDescription = stringResource(R.string.cd_increase_setting, label),
            value = value,
            onClick = onIncrease,
            focusRequester = incrementFocusRequester,
            focusKey = incrementFocusKey,
            onFocused = onFocusChanged
        )
    }
}

@Composable
private fun StepperButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    /** What the setting is now: read with the button, and again when a press changes it. */
    value: String,
    onClick: () -> Unit,
    onMoveLeft: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    focusKey: String? = null,
    onFocused: ((String) -> Unit)? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moveLeftKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_RIGHT else android.view.KeyEvent.KEYCODE_DPAD_LEFT

    IconButton(
        onClick = onClick,
        modifier = Modifier
            .semantics { stateDescription = value }
            .size(40.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                when (event.nativeKeyEvent.keyCode) {
                    moveLeftKey -> {
                        val moveLeft = onMoveLeft ?: return@onPreviewKeyEvent false
                        when (event.nativeKeyEvent.action) {
                            android.view.KeyEvent.ACTION_DOWN -> {
                                moveLeft()
                                true
                            }

                            android.view.KeyEvent.ACTION_UP -> true
                            else -> false
                        }
                    }

                    else -> false
                }
            }
            .then(
                if (isFocused) {
                    Modifier.border(
                        FetchTheme.focusRing.border(),
                        RoundedCornerShape(FetchTheme.radii.md)
                    )
                } else {
                    Modifier
                }
            )
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused && focusKey != null) {
                    onFocused?.invoke(focusKey)
                }
            },
        colors = IconButtonDefaults.colors(
            containerColor = FetchTheme.colors.Player.Control,
            focusedContainerColor = FetchTheme.colors.Player.Focus,
            contentColor = FetchTheme.colors.Player.TextPrimary,
            focusedContentColor = FetchTheme.colors.Player.OnFocus
        ),
        shape = IconButtonDefaults.shape(shape = RoundedCornerShape(FetchTheme.radii.md)),
        scale = IconButtonDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}

/**
 * One press between Auto, Off and On (#771), above the language list, with a line saying what the
 * chosen mode does. Picking a language or track below still overrides it for this title.
 */
@Composable
private fun SubtitleModeSwitch(
    mode: SubtitleMode,
    onModeSelected: (SubtitleMode) -> Unit
) {
    val hint = when (mode) {
        SubtitleMode.AUTO -> R.string.subtitle_mode_auto_hint
        SubtitleMode.OFF -> R.string.subtitle_mode_off_hint
        SubtitleMode.ON -> R.string.subtitle_mode_on_hint
    }
    Column(
        modifier = Modifier.padding(bottom = FetchTheme.spacing.md),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)) {
            listOf(
                SubtitleMode.AUTO to R.string.subtitle_mode_auto,
                SubtitleMode.OFF to R.string.subtitle_mode_off,
                SubtitleMode.ON to R.string.subtitle_mode_on
            ).forEach { (option, label) ->
                ToggleChip(
                    label = stringResource(label),
                    isEnabled = option == mode,
                    onClick = { if (option != mode) onModeSelected(option) }
                )
            }
        }
        Text(
            text = stringResource(hint),
            style = MaterialTheme.typography.bodySmall,
            color = FetchTheme.colors.Player.TextSecondary
        )
    }
}

@Composable
private fun ToggleChip(
    label: String,
    isEnabled: Boolean,
    onMoveLeft: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    focusKey: String? = null,
    onFocused: ((String) -> Unit)? = null,
    onClick: () -> Unit
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moveLeftKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_RIGHT else android.view.KeyEvent.KEYCODE_DPAD_LEFT
    Card(
        onClick = onClick,
        modifier = Modifier.playerChoiceSemantics(selected = isEnabled).then(if (focusRequester != null) {
            Modifier
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    when (event.nativeKeyEvent.keyCode) {
                        moveLeftKey -> {
                            val moveLeft = onMoveLeft ?: return@onPreviewKeyEvent false
                            when (event.nativeKeyEvent.action) {
                                android.view.KeyEvent.ACTION_DOWN -> {
                                    moveLeft()
                                    true
                                }

                                android.view.KeyEvent.ACTION_UP -> true
                                else -> false
                            }
                        }

                        else -> false
                    }
                }
                .onFocusChanged {
                    if (it.isFocused && focusKey != null) onFocused?.invoke(focusKey)
                }
        } else {
            Modifier
                .onPreviewKeyEvent { event ->
                    when (event.nativeKeyEvent.keyCode) {
                        moveLeftKey -> {
                            val moveLeft = onMoveLeft ?: return@onPreviewKeyEvent false
                            when (event.nativeKeyEvent.action) {
                                android.view.KeyEvent.ACTION_DOWN -> {
                                    moveLeft()
                                    true
                                }

                                android.view.KeyEvent.ACTION_UP -> true
                                else -> false
                            }
                        }

                        else -> false
                    }
                }
                .onFocusChanged {
                    if (it.isFocused && focusKey != null) onFocused?.invoke(focusKey)
                }
        }),
        colors = playerChoiceRowColors(selected = isEnabled),
        shape = CardDefaults.shape(RoundedCornerShape(FetchTheme.radii.md)),
        border = playerChoiceRowBorder(selected = isEnabled),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = playerChoiceRowContentColor(selected = isEnabled),
            modifier = Modifier.padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.sm)
        )
    }
}

@Composable
private fun ColorChipRow(
    colors: List<Color>,
    selectedColor: Int,
    enabled: Boolean = true,
    onMoveLeft: (() -> Unit)? = null,
    focusRequesters: Map<String, FocusRequester>,
    focusKeyPrefix: String,
    onFocused: ((String) -> Unit)? = null,
    onColorSelected: (Int) -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(horizontal = FetchFocusSpec.ringOutset)
    ) {
        itemsIndexed(colors) { index, color ->
            val focusKey = "$focusKeyPrefix:${color.toArgb()}"
            ColorChip(
                color = if (enabled) color else color.copy(alpha = 0.35f),
                description = stringResource(R.string.cd_profile_color_position, index + 1, colors.size),
                isSelected = color.toArgb() == selectedColor,
                enabled = enabled,
                onMoveLeft = if (color == colors.firstOrNull()) onMoveLeft else null,
                focusRequester = focusRequesters[focusKey],
                focusKey = focusKey,
                onFocused = onFocused,
                onClick = { onColorSelected(color.toArgb()) }
            )
        }
    }
}

@Composable
internal fun ColorChip(
    color: Color,
    /** What TalkBack calls the chip, which has no text of its own ("Color 2 of 8"). */
    description: String,
    isSelected: Boolean,
    enabled: Boolean,
    onMoveLeft: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    focusKey: String? = null,
    onFocused: ((String) -> Unit)? = null,
    onClick: () -> Unit
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val moveLeftKey = if (isRtl) android.view.KeyEvent.KEYCODE_DPAD_RIGHT else android.view.KeyEvent.KEYCODE_DPAD_LEFT
    // What is seen: a see-through colour over the panel.
    val shownColor = color.compositeOver(FetchTheme.colors.BackgroundElevated)

    Card(
        onClick = { if (enabled) onClick() },
        colors = CardDefaults.colors(
            containerColor = color,
            focusedContainerColor = color
        ),
        modifier = Modifier
            .playerChoiceSemantics(selected = isSelected)
            .semantics { contentDescription = description }
            .size(FetchTheme.spacing.xxl)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                when (event.nativeKeyEvent.keyCode) {
                    moveLeftKey -> {
                        val moveLeft = onMoveLeft ?: return@onPreviewKeyEvent false
                        when (event.nativeKeyEvent.action) {
                            android.view.KeyEvent.ACTION_DOWN -> {
                                moveLeft()
                                true
                            }

                            android.view.KeyEvent.ACTION_UP -> true
                            else -> false
                        }
                    }

                    else -> false
                }
            }
            .onFocusChanged {
                if (it.isFocused && focusKey != null) {
                    onFocused?.invoke(focusKey)
                }
            },
        shape = CardDefaults.shape(CircleShape),
        // The ring means focus and the check means selected, so a chip can show both (#1742).
        border = CardDefaults.border(
            // Keeps a colour close to the panel's own visible at rest.
            border = FetchFocusSpec.restingBorder(CircleShape),
            focusedBorder = FetchFocusSpec.border(CircleShape, focusedFill = shownColor)
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        if (isSelected) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Check,
                    // The chip itself already says it is selected.
                    contentDescription = null,
                    tint = listOf(FetchTheme.colors.OnHighlight, FetchTheme.colors.Highlight)
                        .maxBy { contrastRatio(it, shownColor) },
                    modifier = Modifier.size(FetchTheme.spacing.lg)
                )
            }
        }
    }
}

private object StyleFocusKey {
    const val FontSizeDecrease = "font_size_decrease"
    const val FontSizeIncrease = "font_size_increase"
    const val Bold = "bold"
    const val OutlineToggle = "outline_toggle"
    const val OffsetDecrease = "offset_decrease"
    const val OffsetIncrease = "offset_increase"
    const val DelaySet = "delay_set"
    const val Reset = "reset"
    const val TextColorPrefix = "text_color"
    const val OpacityDecrease = "opacity_decrease"
    const val OpacityIncrease = "opacity_increase"
    const val HdrBrightnessDecrease = "hdr_brightness_decrease"
    const val HdrBrightnessIncrease = "hdr_brightness_increase"
    const val OutlineColorPrefix = "outline_color"
}

private enum class OverlayFocusRail {
    LANGUAGE,
    OPTION,
    STYLE
}

private fun String.isHdrBrightnessFocusKey(): Boolean =
    this == StyleFocusKey.HdrBrightnessDecrease || this == StyleFocusKey.HdrBrightnessIncrease

/** The HDR brightness item sits right after opacity, shifting every later item down by one. */
private fun styleListIndexForFocusKey(focusKey: String, hasHdrBrightnessItem: Boolean): Int {
    if (focusKey.isHdrBrightnessFocusKey()) return 5
    val index = styleListIndexForFocusKey(focusKey)
    return if (hasHdrBrightnessItem && index >= 5) index + 1 else index
}

private fun styleListIndexForFocusKey(focusKey: String): Int {
    return when {
        focusKey == StyleFocusKey.DelaySet -> 0
        focusKey == StyleFocusKey.FontSizeDecrease || focusKey == StyleFocusKey.FontSizeIncrease -> 1
        focusKey == StyleFocusKey.Bold -> 2
        focusKey.startsWith("${StyleFocusKey.TextColorPrefix}:") -> 3
        focusKey == StyleFocusKey.OpacityDecrease || focusKey == StyleFocusKey.OpacityIncrease -> 4
        focusKey == StyleFocusKey.OutlineToggle || focusKey.startsWith("${StyleFocusKey.OutlineColorPrefix}:") -> 5
        focusKey == StyleFocusKey.OffsetDecrease || focusKey == StyleFocusKey.OffsetIncrease -> 6
        focusKey == StyleFocusKey.Reset -> 7
        else -> 0
    }
}

@Composable
private fun rememberFocusRequesterMap(keys: List<String>): Map<String, FocusRequester> {
    return remember(keys) { keys.associateWith { FocusRequester() } }
}

@Composable
private fun rememberStyleFocusRequesters(): Map<String, FocusRequester> {
    return remember {
        listOf(
            StyleFocusKey.FontSizeDecrease,
            StyleFocusKey.FontSizeIncrease,
            StyleFocusKey.Bold,
            StyleFocusKey.OpacityDecrease,
            StyleFocusKey.OpacityIncrease,
            StyleFocusKey.HdrBrightnessDecrease,
            StyleFocusKey.HdrBrightnessIncrease,
            StyleFocusKey.OutlineToggle,
            StyleFocusKey.OffsetDecrease,
            StyleFocusKey.OffsetIncrease,
            StyleFocusKey.DelaySet,
            StyleFocusKey.Reset
        ).associateWith { FocusRequester() } +
            SubtitleTextColorPresets.associate { color ->
                "${StyleFocusKey.TextColorPrefix}:${color.toArgb()}" to FocusRequester()
            } +
            SubtitleOutlineColorPresets.associate { color ->
                "${StyleFocusKey.OutlineColorPrefix}:${color.toArgb()}" to FocusRequester()
            }
    }
}

private suspend fun androidx.compose.foundation.lazy.LazyListState.scrollItemIntoView(
    targetIndex: Int,
    contextItemsBefore: Int = 1
) {
    if (layoutInfo.visibleItemsInfo.any { it.index == targetIndex }) return
    scrollToItem((targetIndex - contextItemsBefore).coerceAtLeast(0))
}

private fun preferredVisibleStartIndex(targetIndex: Int): Int {
    if (targetIndex < 0) return 0
    return (targetIndex - 1).coerceAtLeast(0)
}

private enum class AddonSubtitleRailStatus { LOADING, EMPTY, FAILED }

internal data class SubtitleLanguageRailItem(
    val key: String,
    val label: String,
    val count: Int
)

private enum class SubtitleOptionKind {
    INTERNAL,
    ADDON
}

private data class SubtitleOptionRailItem(
    val id: String,
    val kind: SubtitleOptionKind,
    val title: String,
    val sourceLabel: String,
    val meta: String?,
    val isSelected: Boolean,
    val internalTrackIndex: Int? = null,
    val addonSubtitle: Subtitle? = null
)

internal fun buildSubtitleLanguageRailItems(
    internalTracks: List<TrackInfo>,
    addonSubtitles: List<Subtitle>,
    preferredLanguage: String,
    secondaryPreferredLanguage: String?,
    showOnlyPreferredLanguages: Boolean,
    currentLanguageKey: String,
    noneLabel: String,
    unknownLabel: String,
    allLanguagesLabel: (Int) -> String = { count -> "All languages ($count)" }
): List<SubtitleLanguageRailItem> {
    val counts = linkedMapOf<String, Int>()
    internalTracks.forEach { track ->
        val key = normalizeOverlayLanguageKeyForTrack(track)
        counts[key] = (counts[key] ?: 0) + 1
    }
    addonSubtitles.forEach { subtitle ->
        val key = normalizeOverlayLanguageKey(subtitle.lang)
        counts[key] = (counts[key] ?: 0) + 1
    }

    val preferredOrder = preferredOverlayLanguageOrder(
        preferredLanguage = preferredLanguage,
        secondaryPreferredLanguage = secondaryPreferredLanguage
    )

    val filteredEntries = if (showOnlyPreferredLanguages) {
        val preferredKeys = preferredOrder.toSet()
        counts.entries.filter { entry ->
            entry.key in preferredKeys || entry.key == currentLanguageKey
        }
    } else {
        counts.entries
    }
    // Never leave only "Off": with no preferred language present, every language shows (#717).
    val languageEntries = filteredEntries.ifEmpty { counts.entries }
    val hidesLanguages = languageEntries.size < counts.size

    val sortedItems = languageEntries
        .sortedWith(
            compareBy<Map.Entry<String, Int>>(
                { entry ->
                    val preferredIndex = preferredOrder.indexOf(entry.key)
                    if (preferredIndex >= 0) preferredIndex else Int.MAX_VALUE
                },
                { entry -> subtitleLanguageSortLabel(entry.key) }
            )
        )
        .map { (key, count) ->
            SubtitleLanguageRailItem(
                key = key,
                label = subtitleLanguageLabel(key, unknownLabel),
                count = count
            )
        }

    // Some languages hidden by the filter: one row opens the full list (#717).
    val allLanguagesItem = if (hidesLanguages) {
        listOf(
            SubtitleLanguageRailItem(
                key = SubtitleAllLanguagesKey,
                label = allLanguagesLabel(counts.size),
                count = 0
            )
        )
    } else {
        emptyList()
    }

    return listOf(
        SubtitleLanguageRailItem(
            key = SubtitleOffLanguageKey,
            label = noneLabel,
            count = 0
        )
    ) + sortedItems + allLanguagesItem
}

private fun preferredOverlayLanguageOrder(
    preferredLanguage: String,
    secondaryPreferredLanguage: String?
): List<String> {
    fun toOverlayLanguageKey(language: String?): String? {
        if (language.isNullOrBlank()) return null
        val normalized = PlayerSubtitleUtils.normalizeLanguageCode(language)
        if (normalized == "none" || normalized == SUBTITLE_LANGUAGE_FORCED) return null
        return normalizeOverlayLanguageKey(language)
            .takeUnless { it == SubtitleUnknownLanguageKey }
    }

    return listOfNotNull(
        toOverlayLanguageKey(preferredLanguage),
        toOverlayLanguageKey(secondaryPreferredLanguage)
    ).distinct()
}

private fun buildSubtitleOptionRailItems(
    selectedLanguageKey: String,
    internalTracks: List<TrackInfo>,
    addonSubtitles: List<Subtitle>,
    installedAddonOrder: List<String>,
    selectedOptionId: String?,
    builtInLabel: String,
    forcedLabel: String,
    sdhLabel: String,
    commentaryLabel: String,
    joinMeta: (List<String?>) -> String
): List<SubtitleOptionRailItem> {
    if (selectedLanguageKey == SubtitleOffLanguageKey) return emptyList()

    val addonOrderMap = installedAddonOrder.withIndex().associate { (index, name) -> name to index }
    fun toAddonItem(subtitle: Subtitle): SubtitleOptionRailItem {
        val optionId = addonSubtitleOptionId(subtitle)
        return SubtitleOptionRailItem(
            id = optionId,
            kind = SubtitleOptionKind.ADDON,
            title = if (subtitle.isStreamProvided) {
                streamProvidedSubtitleTitle(subtitle)
            } else {
                Subtitle.languageCodeToName(PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang))
            },
            sourceLabel = if (subtitle.isStreamProvided) builtInLabel else subtitle.addonName,
            // The release the file was timed for, when the addon says, rather than its opaque id (#774).
            meta = joinMeta(
                listOf(subtitle.releaseName, if (subtitle.hearingImpaired) sdhLabel else null)
            ).takeIf { it.isNotBlank() },
            isSelected = optionId == selectedOptionId,
            addonSubtitle = subtitle
        )
    }

    val matchingAddonSubtitles = addonSubtitles
        .filter { normalizeOverlayLanguageKey(it.lang) == selectedLanguageKey }
        .distinctBy { addonSubtitleOptionId(it) }

    val streamProvidedItems = matchingAddonSubtitles
        .filter { it.isStreamProvided }
        .map(::toAddonItem)

    val internalItems = internalTracks
        .filter { normalizeOverlayLanguageKeyForTrack(it) == selectedLanguageKey }
        .map { track ->
            SubtitleOptionRailItem(
                id = "internal:${track.index}",
                kind = SubtitleOptionKind.INTERNAL,
                title = track.name,
                sourceLabel = builtInLabel,
                meta = joinMeta(
                    listOf(
                        track.codec,
                        if (track.isForced) forcedLabel else null,
                        if (track.isSdh) sdhLabel else null,
                        if (track.isCommentary) commentaryLabel else null
                    )
                ).ifBlank { null },
                isSelected = "internal:${track.index}" == selectedOptionId,
                internalTrackIndex = track.index
            )
        }

    val addonFetchedItems = matchingAddonSubtitles
        .filter { !it.isStreamProvided }
        .withIndex()
        .sortedWith(
            compareBy(
                { (_, subtitle) -> addonOrderMap[subtitle.addonName] ?: Int.MAX_VALUE },
                { (index, _) -> index }
            )
        )
        .map { (_, subtitle) -> toAddonItem(subtitle) }

    return internalItems + streamProvidedItems + addonFetchedItems
}

private fun selectedSubtitleLanguageKey(
    internalTracks: List<TrackInfo>,
    selectedInternalIndex: Int,
    selectedAddonSubtitle: Subtitle?
): String {
    val selectedAddonKey = selectedAddonSubtitle?.let { normalizeOverlayLanguageKey(it.lang) }
    if (selectedAddonKey != null) return selectedAddonKey

    val selectedInternalKey = internalTracks
        .firstOrNull { it.index == selectedInternalIndex }
        ?.let { normalizeOverlayLanguageKeyForTrack(it) }
        ?: internalTracks.firstOrNull { it.isSelected }
            ?.let { normalizeOverlayLanguageKeyForTrack(it) }
    if (selectedInternalKey != null) return selectedInternalKey

    return SubtitleOffLanguageKey
}

private fun selectedSubtitleOptionId(
    internalTracks: List<TrackInfo>,
    selectedInternalIndex: Int,
    selectedAddonSubtitle: Subtitle?
): String? {
    selectedAddonSubtitle?.let { subtitle ->
        return addonSubtitleOptionId(subtitle)
    }

    internalTracks
        .firstOrNull { it.index == selectedInternalIndex }
        ?.let { track ->
            return "internal:${track.index}"
        }

    internalTracks
        .firstOrNull { it.isSelected }
        ?.let { track ->
            return "internal:${track.index}"
        }

    return null
}

private fun addonSubtitleOptionId(subtitle: Subtitle): String {
    return "addon:${subtitle.addonName}:${subtitle.id}:${subtitle.url}"
}

private fun streamProvidedSubtitleTitle(subtitle: Subtitle): String {
    val name = subtitle.addonName.trim()
    if (name.isNotBlank() && !name.equals("Plugin", ignoreCase = true)) {
        return name
    }
    return subtitle.lang
}

private fun normalizeOverlayLanguageKey(language: String?): String {
    if (language.isNullOrBlank()) return SubtitleUnknownLanguageKey
    val normalized = PlayerSubtitleUtils.normalizeLanguageCode(language)
    return when (normalized) {
        "pt-br", "es-419" -> normalized
        else -> normalized
            .substringBefore('-')
            .substringBefore('_')
            .ifBlank { SubtitleUnknownLanguageKey }
    }
}

/**
 * Variant-aware language key for embedded tracks. Inspects name/label/trackId
 * to detect regional accents (e.g. Brazilian Portuguese, Latin American Spanish)
 * even when the language field is generic ("por", "spa").
 */
private fun normalizeOverlayLanguageKeyForTrack(track: TrackInfo): String {
    val variant = PlayerSubtitleUtils.detectTrackLanguageVariant(
        language = track.language,
        name = track.name,
        trackId = track.trackId
    )
    return when (variant) {
        "pt-br", "es-419" -> variant
        else -> variant
            .substringBefore('-')
            .substringBefore('_')
            .ifBlank { SubtitleUnknownLanguageKey }
    }
}

private fun subtitleLanguageLabel(key: String, unknownLabel: String): String {
    return when (key) {
        SubtitleUnknownLanguageKey -> unknownLabel
        else -> Subtitle.languageCodeToName(key)
    }
}

private fun subtitleLanguageSortLabel(key: String): String = when (key) {
    SubtitleUnknownLanguageKey -> "\uFFFF"
    else -> Subtitle.languageCodeToName(key).lowercase()
}
