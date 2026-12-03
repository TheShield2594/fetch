package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.util.readWordmarkPngBytes
import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS
import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.core.qr.QrCodeGenerator
import com.fetch.tv.core.server.DeviceIpAddress
import com.fetch.tv.core.server.StreamBadgeConfigServer
import com.fetch.tv.core.streams.StreamBadgePlacement
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.LayoutResetGroup
import com.fetch.tv.data.local.StreamBadgeSettingsDataStore
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.TrailerSettingsDataStore
import com.fetch.tv.domain.model.ContinueWatchingCardStyle
import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.model.DetailImdbRatingsVisibility
import com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle
import com.fetch.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.fetch.tv.domain.model.HomeImdbRatingsVisibility
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LayoutSettingsUiState(
    val sidebarCollapsedByDefault: Boolean = false,
    /** Live TV in the sidebar (#660), and whether there is a source for it to show. */
    val liveTvEnabled: Boolean = com.fetch.tv.core.livetv.LiveTvSettingsDataStore.DEFAULT_ENABLED,
    val liveTvAvailable: Boolean = false,
    /** Live-TV addons, each with the XMLTV guide set for it, if any (#684). */
    val liveTvGuideAddons: List<LiveTvGuideAddon> = emptyList(),
    val modernLandscapePostersEnabled: Boolean = true,
    val heroSectionEnabled: Boolean = true,
    val modernHeroFullScreenBackdropEnabled: Boolean = true,
    val posterLabelsEnabled: Boolean = true,
    val catalogAddonNameEnabled: Boolean = true,
    val browseHeroEnabled: Boolean = true,
    val catalogTypeSuffixEnabled: Boolean = true,
    val focusedPosterBackdropExpandEnabled: Boolean = true,
    val focusedPosterBackdropExpandDelaySeconds: Int = 3,
    val focusedPosterBackdropTrailerEnabled: Boolean = false,
    val focusedPosterBackdropTrailerMuted: Boolean = true,
    val focusedPosterBackdropTrailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget =
        FocusedPosterTrailerPlaybackTarget.HERO_MEDIA,
    val posterCardWidthDp: Int = 126,
    val posterCardHeightDp: Int = 189,
    val posterCardCornerRadiusDp: Int = THEME_CARD_CORNER_RADIUS,
    val blurUnwatchedEpisodes: Boolean = false,
    val searchSystemKeyboard: Boolean = false,
    val randomEpisodeEnabled: Boolean = false,
    val episodeOptionsOverlayStyle: EpisodeOptionsOverlayStyle = EpisodeOptionsOverlayStyle.BLUR,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
    val blurContinueWatchingNextUp: Boolean = false,
    val useEpisodeThumbnailsInCw: Boolean = true,
    val detailPageTrailerButtonEnabled: Boolean = true,
    val detailPageTrailerAutoplayEnabled: Boolean = true,
    val detailPageTrailerAutoplayDelaySeconds: Int = 7,
    val detailPageTrailerPlayInBackground: Boolean = false,
    val detailPageTrailerPauseOnScroll: Boolean = true,
    val trailer4kEnabled: Boolean = true,
    val preferExternalMetaAddonDetail: Boolean = false,
    val hideUnreleasedContent: Boolean = false,
    val showFullReleaseDate: Boolean = true,
    val nextUpFromFurthestEpisode: Boolean = true,
    val showUnairedNextUp: Boolean = true,
    /** Shows removed from Up Next on this profile, newest first (TheShield2594/fetch#648). */
    val hiddenNextUp: List<com.fetch.tv.data.local.NextUpDismissal> = emptyList(),
    val continueWatchingEnabled: Boolean = true,
    val continueWatchingSortMode: ContinueWatchingSortMode = ContinueWatchingSortMode.DEFAULT,
    val continueWatchingCardStyle: ContinueWatchingCardStyle = ContinueWatchingCardStyle.CARD,
    val customPosterUrlPattern: String = "",
    val customPosterEnabledScreens: Set<com.fetch.tv.core.poster.CustomPosterScreen> =
        com.fetch.tv.core.poster.CustomPosterScreen.ALL,
    val alwaysShowLandscapeClearlogo: Boolean = false,
    val trailerCropToFill: Boolean = true,
)

/** A live-TV addon in settings and the XMLTV guide address set for it (#684); null when none is. */
data class LiveTvGuideAddon(val baseUrl: String, val name: String, val xmltvUrl: String?)

sealed class LayoutSettingsEvent {
    data class SetSidebarCollapsed(val collapsed: Boolean) : LayoutSettingsEvent()
    data class SetLiveTvEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    /** A blank [url] removes the addon's guide. */
    data class SetLiveTvXmltvUrl(val addonBaseUrl: String, val url: String) : LayoutSettingsEvent()
    data class SetModernLandscapePostersEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetHeroSectionEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetModernHeroFullScreenBackdropEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetPosterLabelsEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetCatalogAddonNameEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetBrowseHeroEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetCatalogTypeSuffixEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetFocusedPosterBackdropExpandEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetFocusedPosterBackdropExpandDelaySeconds(val seconds: Int) : LayoutSettingsEvent()
    data class SetFocusedPosterBackdropTrailerEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetFocusedPosterBackdropTrailerMuted(val muted: Boolean) : LayoutSettingsEvent()
    data class SetFocusedPosterBackdropTrailerPlaybackTarget(
        val target: FocusedPosterTrailerPlaybackTarget
    ) : LayoutSettingsEvent()
    data class SetPosterCardWidth(val widthDp: Int) : LayoutSettingsEvent()
    data class SetPosterCardCornerRadius(val cornerRadiusDp: Int) : LayoutSettingsEvent()
    data class SetBlurUnwatchedEpisodes(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetSearchSystemKeyboard(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetRandomEpisodeEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetEpisodeOptionsOverlayStyle(val style: EpisodeOptionsOverlayStyle) : LayoutSettingsEvent()
    data class SetHomeImdbRatingsVisibility(val visibility: HomeImdbRatingsVisibility) : LayoutSettingsEvent()
    data class SetDetailImdbRatingsVisibility(val visibility: DetailImdbRatingsVisibility) : LayoutSettingsEvent()
    data class SetBlurContinueWatchingNextUp(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetUseEpisodeThumbnailsInCw(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetDetailPageTrailerButtonEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetDetailPageTrailerAutoplayEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetDetailPageTrailerAutoplayDelaySeconds(val seconds: Int) : LayoutSettingsEvent()
    data class SetDetailPageTrailerPlayInBackground(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetDetailPageTrailerPauseOnScroll(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetTrailer4kEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetPreferExternalMetaAddonDetail(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetHideUnreleasedContent(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetShowFullReleaseDate(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetNextUpFromFurthestEpisode(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetShowUnairedNextUp(val enabled: Boolean) : LayoutSettingsEvent()
    data class RestoreHiddenNextUp(val contentId: String) : LayoutSettingsEvent()
    data class SetContinueWatchingEnabled(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetContinueWatchingSortMode(val mode: ContinueWatchingSortMode) : LayoutSettingsEvent()
    data class SetContinueWatchingCardStyle(val style: ContinueWatchingCardStyle) : LayoutSettingsEvent()
    data class SetAlwaysShowLandscapeClearlogo(val enabled: Boolean) : LayoutSettingsEvent()
    data class SetTrailerCropToFill(val enabled: Boolean) : LayoutSettingsEvent()
    data object ResetPosterCardStyle : LayoutSettingsEvent()
    /** A Layout sub-page's "Reset to default" (#900). */
    data class ResetToDefaults(val group: LayoutResetGroup) : LayoutSettingsEvent()
    data class SetCustomPosterUrlPattern(val pattern: String) : LayoutSettingsEvent()
    data object ClearCustomPosterSettings : LayoutSettingsEvent()
    data class SetCustomPosterScreenEnabled(
        val screen: com.fetch.tv.core.poster.CustomPosterScreen,
        val enabled: Boolean
    ) : LayoutSettingsEvent()
}

@HiltViewModel
class LayoutSettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val trailerSettingsDataStore: TrailerSettingsDataStore,
    private val metaRepository: com.fetch.tv.domain.repository.MetaRepository,
    private val profileManager: com.fetch.tv.core.profile.ProfileManager,
    private val liveTvSettings: com.fetch.tv.core.livetv.LiveTvSettingsDataStore,
    private val liveTvRepository: com.fetch.tv.core.livetv.LiveTvRepository,
    private val websiteStore: com.fetch.tv.data.website.FetchWebsiteStore,
    private val addonGuide: com.fetch.tv.core.livetv.AddonGuideSource
) : ViewModel() {

    private val _uiState = MutableStateFlow(LayoutSettingsUiState())
    val uiState: StateFlow<LayoutSettingsUiState> = _uiState.asStateFlow()
    private var streamBadgeServer: StreamBadgeConfigServer? = null
    private var logoBytes: ByteArray? = null

    private val _streamBadgeUiState = MutableStateFlow(StreamBadgeSettingsUiState())
    val streamBadgeUiState: StateFlow<StreamBadgeSettingsUiState> = _streamBadgeUiState.asStateFlow()

    private inline fun updateUiStateIfChanged(
        update: (LayoutSettingsUiState) -> LayoutSettingsUiState
    ) {
        _uiState.update { current ->
            val next = update(current)
            if (next == current) current else next
        }
    }

    init {
        loadLogoBytes()
        viewModelScope.launch {
            streamBadgeSettingsDataStore.settings.collectLatest { settings ->
                _streamBadgeUiState.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.sidebarCollapsedByDefault.distinctUntilChanged().collectLatest { collapsed ->
                updateUiStateIfChanged { it.copy(sidebarCollapsedByDefault = collapsed) }
            }
        }
        viewModelScope.launch {
            liveTvSettings.enabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(liveTvEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            liveTvRepository.probeServers()
            liveTvRepository.hasSources.collectLatest { available ->
                updateUiStateIfChanged { it.copy(liveTvAvailable = available) }
            }
        }
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(liveTvRepository.addonSources, liveTvSettings.xmltvUrls) { sources, urls ->
                // One guide per addon: an addon with several channel catalogs shares it.
                sources.distinctBy { it.addon.baseUrl }.map { source ->
                    LiveTvGuideAddon(source.addon.baseUrl, source.addon.displayName, urls[source.addon.baseUrl])
                }
            }.distinctUntilChanged().collectLatest { addons ->
                updateUiStateIfChanged { it.copy(liveTvGuideAddons = addons) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.modernLandscapePostersEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(modernLandscapePostersEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.heroSectionEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(heroSectionEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(modernHeroFullScreenBackdropEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.posterLabelsEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(posterLabelsEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.catalogAddonNameEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(catalogAddonNameEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.browseHeroEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(browseHeroEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.catalogTypeSuffixEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(catalogTypeSuffixEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(focusedPosterBackdropExpandEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.focusedPosterBackdropExpandDelaySeconds.distinctUntilChanged().collectLatest { seconds ->
                updateUiStateIfChanged { it.copy(focusedPosterBackdropExpandDelaySeconds = seconds) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(focusedPosterBackdropTrailerEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.focusedPosterBackdropTrailerMuted.distinctUntilChanged().collectLatest { muted ->
                updateUiStateIfChanged { it.copy(focusedPosterBackdropTrailerMuted = muted) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.focusedPosterBackdropTrailerPlaybackTarget.distinctUntilChanged().collectLatest { target ->
                updateUiStateIfChanged { it.copy(focusedPosterBackdropTrailerPlaybackTarget = target) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardWidthDp.distinctUntilChanged().collectLatest { widthDp ->
                updateUiStateIfChanged { it.copy(posterCardWidthDp = widthDp) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardHeightDp.distinctUntilChanged().collectLatest { heightDp ->
                updateUiStateIfChanged { it.copy(posterCardHeightDp = heightDp) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardCornerRadiusDp.distinctUntilChanged().collectLatest { cornerRadiusDp ->
                updateUiStateIfChanged { it.copy(posterCardCornerRadiusDp = cornerRadiusDp) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.blurUnwatchedEpisodes.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(blurUnwatchedEpisodes = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.searchSystemKeyboard.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(searchSystemKeyboard = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.randomEpisodeEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(randomEpisodeEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.episodeOptionsOverlayStyle.distinctUntilChanged().collectLatest { style ->
                updateUiStateIfChanged { it.copy(episodeOptionsOverlayStyle = style) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.homeImdbRatingsVisibility.distinctUntilChanged().collectLatest { visibility ->
                updateUiStateIfChanged { it.copy(homeImdbRatingsVisibility = visibility) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.detailImdbRatingsVisibility.distinctUntilChanged().collectLatest { visibility ->
                updateUiStateIfChanged { it.copy(detailImdbRatingsVisibility = visibility) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.blurContinueWatchingNextUp.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(blurContinueWatchingNextUp = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.useEpisodeThumbnailsInCw.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(useEpisodeThumbnailsInCw = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.detailPageTrailerButtonEnabled.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(detailPageTrailerButtonEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            trailerSettingsDataStore.settings.distinctUntilChanged().collectLatest { settings ->
                updateUiStateIfChanged {
                    it.copy(
                        detailPageTrailerAutoplayEnabled = settings.enabled,
                        detailPageTrailerAutoplayDelaySeconds = settings.delaySeconds,
                        detailPageTrailerPlayInBackground = settings.playInBackground,
                        detailPageTrailerPauseOnScroll = settings.pauseOnScroll,
                        trailer4kEnabled = settings.allow4k
                    )
                }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.preferExternalMetaAddonDetail.collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(preferExternalMetaAddonDetail = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.hideUnreleasedContent.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(hideUnreleasedContent = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.showFullReleaseDate.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(showFullReleaseDate = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.nextUpFromFurthestEpisode.collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(nextUpFromFurthestEpisode = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.showUnairedNextUp.distinctUntilChanged().collectLatest { enabled ->
                updateUiStateIfChanged { it.copy(showUnairedNextUp = enabled) }
            }
        }
        viewModelScope.launch {
            traktSettingsDataStore.nextUpDismissals.distinctUntilChanged().collectLatest { dismissals ->
                updateUiStateIfChanged { it.copy(hiddenNextUp = dismissals.all) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.continueWatchingEnabled
                .distinctUntilChanged()
                .collect { enabled ->
                    updateUiStateIfChanged { it.copy(continueWatchingEnabled = enabled) }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.continueWatchingSortMode
                .distinctUntilChanged()
                .collect { mode ->
                    updateUiStateIfChanged { it.copy(continueWatchingSortMode = mode) }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.continueWatchingCardStyle
                .distinctUntilChanged()
                .collect { style ->
                    updateUiStateIfChanged { it.copy(continueWatchingCardStyle = style) }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.customPosterUrlPattern
                .distinctUntilChanged()
                .collect { pattern ->
                    updateUiStateIfChanged { it.copy(customPosterUrlPattern = pattern) }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.customPosterEnabledScreens
                .distinctUntilChanged()
                .collect { screens ->
                    updateUiStateIfChanged { it.copy(customPosterEnabledScreens = screens) }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.alwaysShowLandscapeClearlogo
                .distinctUntilChanged()
                .collect { enabled ->
                    updateUiStateIfChanged { it.copy(alwaysShowLandscapeClearlogo = enabled) }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.trailerCropToFill
                .distinctUntilChanged()
                .collect { enabled ->
                    updateUiStateIfChanged { it.copy(trailerCropToFill = enabled) }
                }
        }
    }

    fun onEvent(event: LayoutSettingsEvent) {
        when (event) {
            is LayoutSettingsEvent.SetSidebarCollapsed -> setSidebarCollapsed(event.collapsed)
            is LayoutSettingsEvent.SetLiveTvEnabled -> viewModelScope.launch { liveTvSettings.setEnabled(event.enabled) }
            is LayoutSettingsEvent.SetLiveTvXmltvUrl -> viewModelScope.launch {
                liveTvSettings.setXmltvUrl(event.addonBaseUrl, event.url)
                // Read the file again even when the address is the same, so Save also refreshes it.
                addonGuide.clearGuides()
            }
            is LayoutSettingsEvent.SetModernLandscapePostersEnabled -> setModernLandscapePostersEnabled(event.enabled)
            is LayoutSettingsEvent.SetModernHeroFullScreenBackdropEnabled -> setModernHeroFullScreenBackdropEnabled(event.enabled)
            is LayoutSettingsEvent.SetHeroSectionEnabled -> setHeroSectionEnabled(event.enabled)
            is LayoutSettingsEvent.SetPosterLabelsEnabled -> setPosterLabelsEnabled(event.enabled)
            is LayoutSettingsEvent.SetCatalogAddonNameEnabled -> setCatalogAddonNameEnabled(event.enabled)
            is LayoutSettingsEvent.SetBrowseHeroEnabled -> {
                if (_uiState.value.browseHeroEnabled != event.enabled) {
                    viewModelScope.launch { layoutPreferenceDataStore.setBrowseHeroEnabled(event.enabled) }
                }
            }
            is LayoutSettingsEvent.SetCatalogTypeSuffixEnabled -> setCatalogTypeSuffixEnabled(event.enabled)
            is LayoutSettingsEvent.SetFocusedPosterBackdropExpandEnabled -> setFocusedPosterBackdropExpandEnabled(event.enabled)
            is LayoutSettingsEvent.SetFocusedPosterBackdropExpandDelaySeconds -> setFocusedPosterBackdropExpandDelaySeconds(event.seconds)
            is LayoutSettingsEvent.SetFocusedPosterBackdropTrailerEnabled -> setFocusedPosterBackdropTrailerEnabled(event.enabled)
            is LayoutSettingsEvent.SetFocusedPosterBackdropTrailerMuted -> setFocusedPosterBackdropTrailerMuted(event.muted)
            is LayoutSettingsEvent.SetFocusedPosterBackdropTrailerPlaybackTarget ->
                setFocusedPosterBackdropTrailerPlaybackTarget(event.target)
            is LayoutSettingsEvent.SetPosterCardWidth -> setPosterCardWidth(event.widthDp)
            is LayoutSettingsEvent.SetPosterCardCornerRadius -> setPosterCardCornerRadius(event.cornerRadiusDp)
            is LayoutSettingsEvent.SetBlurUnwatchedEpisodes -> setBlurUnwatchedEpisodes(event.enabled)
            is LayoutSettingsEvent.SetSearchSystemKeyboard -> setSearchSystemKeyboard(event.enabled)
            is LayoutSettingsEvent.SetRandomEpisodeEnabled -> setRandomEpisodeEnabled(event.enabled)
            is LayoutSettingsEvent.SetEpisodeOptionsOverlayStyle -> setEpisodeOptionsOverlayStyle(event.style)
            is LayoutSettingsEvent.SetHomeImdbRatingsVisibility -> setHomeImdbRatingsVisibility(event.visibility)
            is LayoutSettingsEvent.SetDetailImdbRatingsVisibility -> setDetailImdbRatingsVisibility(event.visibility)
            is LayoutSettingsEvent.SetBlurContinueWatchingNextUp -> setBlurContinueWatchingNextUp(event.enabled)
            is LayoutSettingsEvent.SetUseEpisodeThumbnailsInCw -> setUseEpisodeThumbnailsInCw(event.enabled)
            is LayoutSettingsEvent.SetDetailPageTrailerButtonEnabled -> setDetailPageTrailerButtonEnabled(event.enabled)
            is LayoutSettingsEvent.SetDetailPageTrailerAutoplayEnabled -> setDetailPageTrailerAutoplayEnabled(event.enabled)
            is LayoutSettingsEvent.SetDetailPageTrailerAutoplayDelaySeconds -> setDetailPageTrailerAutoplayDelaySeconds(event.seconds)
            is LayoutSettingsEvent.SetDetailPageTrailerPlayInBackground -> setDetailPageTrailerPlayInBackground(event.enabled)
            is LayoutSettingsEvent.SetDetailPageTrailerPauseOnScroll -> setDetailPageTrailerPauseOnScroll(event.enabled)
            is LayoutSettingsEvent.SetTrailer4kEnabled -> setTrailer4kEnabled(event.enabled)
            is LayoutSettingsEvent.SetPreferExternalMetaAddonDetail -> setPreferExternalMetaAddonDetail(event.enabled)
            is LayoutSettingsEvent.SetHideUnreleasedContent -> setHideUnreleasedContent(event.enabled)
            is LayoutSettingsEvent.SetShowFullReleaseDate -> setShowFullReleaseDate(event.enabled)
            is LayoutSettingsEvent.SetNextUpFromFurthestEpisode -> setNextUpFromFurthestEpisode(event.enabled)
            is LayoutSettingsEvent.SetShowUnairedNextUp -> setShowUnairedNextUp(event.enabled)
            is LayoutSettingsEvent.RestoreHiddenNextUp -> viewModelScope.launch {
                traktSettingsDataStore.restoreNextUpDismissal(event.contentId)
            }
            is LayoutSettingsEvent.SetContinueWatchingEnabled -> setContinueWatchingEnabled(event.enabled)
            is LayoutSettingsEvent.SetContinueWatchingSortMode -> setContinueWatchingSortMode(event.mode)
            is LayoutSettingsEvent.SetContinueWatchingCardStyle -> setContinueWatchingCardStyle(event.style)
            is LayoutSettingsEvent.SetAlwaysShowLandscapeClearlogo -> setAlwaysShowLandscapeClearlogo(event.enabled)
            is LayoutSettingsEvent.SetTrailerCropToFill -> setTrailerCropToFill(event.enabled)
            LayoutSettingsEvent.ResetPosterCardStyle -> resetPosterCardStyle()
            is LayoutSettingsEvent.ResetToDefaults -> viewModelScope.launch {
                layoutPreferenceDataStore.resetToDefaults(event.group)
                // The rows on these pages kept in other stores.
                when (event.group) {
                    LayoutResetGroup.SIDEBAR -> liveTvSettings.setEnabled(com.fetch.tv.core.livetv.LiveTvSettingsDataStore.DEFAULT_ENABLED)
                    LayoutResetGroup.DETAIL_PAGE -> trailerSettingsDataStore.resetToDefaults()
                    else -> Unit
                }
            }
            is LayoutSettingsEvent.SetCustomPosterUrlPattern -> setCustomPosterUrlPattern(event.pattern)
            LayoutSettingsEvent.ClearCustomPosterSettings -> clearCustomPosterSettings()
            is LayoutSettingsEvent.SetCustomPosterScreenEnabled -> setCustomPosterScreenEnabled(event.screen, event.enabled)
        }
    }

    /**
     * Badge packs are managed on the website when this TV is paired with one (#1036): the code
     * then opens its Streams page, which applies here on the next sync. Unpaired, or with
     * [useThisTv], the code opens this TV's own page on the local network, as before.
     */
    fun startStreamBadgeQrMode(useThisTv: Boolean = false) {
        val websitePage = websiteStore.session.value?.websiteUrl
            ?.let(com.fetch.tv.data.website.FetchServerAddress::streamSettingsUrl)
        if (websitePage != null && !useThisTv) {
            stopStreamBadgeServer()
            _streamBadgeUiState.update {
                it.copy(
                    isQrModeActive = true,
                    qrCodeBitmap = QrCodeGenerator.generate(websitePage, 512),
                    serverUrl = websitePage,
                    serverError = null,
                    opensWebsite = true
                )
            }
            return
        }
        // Cleared first, so a second failed press is a fresh error, not the same one left over.
        // The website's code, if showing, stays until this TV's page is ready to take its place.
        _streamBadgeUiState.update { it.copy(serverError = null) }
        val ip = DeviceIpAddress.get(context)
        if (ip == null) {
            _streamBadgeUiState.update { it.copy(serverError = context.getString(R.string.error_network_required)) }
            return
        }
        stopStreamBadgeServer()
        streamBadgeServer = StreamBadgeConfigServer.startOnAvailablePort(
            currentSettingsProvider = { _streamBadgeUiState.value.settings },
            onSettingsChanged = { settings ->
                _streamBadgeUiState.update { it.copy(settings = settings) }
                viewModelScope.launch { streamBadgeSettingsDataStore.setSettings(settings) }
            },
            context = context,
            logoProvider = { logoBytes }
        )
        val server = streamBadgeServer
        if (server == null) {
            _streamBadgeUiState.update { it.copy(serverError = context.getString(R.string.error_server_ports_unavailable)) }
            return
        }
        val url = server.pairingUrl(ip)
        _streamBadgeUiState.update {
            it.copy(
                isQrModeActive = true,
                qrCodeBitmap = QrCodeGenerator.generate(url, 512),
                serverUrl = url,
                serverError = null,
                opensWebsite = false
            )
        }
    }

    fun stopStreamBadgeQrMode() {
        stopStreamBadgeServer()
        _streamBadgeUiState.update {
            it.copy(
                isQrModeActive = false,
                qrCodeBitmap = null,
                serverUrl = null,
                opensWebsite = false
            )
        }
    }

    /** Layout › Streams' "Reset to default" (#900); the phone-built badge rules stay. */
    fun resetStreamBadgeDisplay() {
        viewModelScope.launch { streamBadgeSettingsDataStore.resetDisplayToDefaults() }
    }

    fun setShowFileSizeBadges(enabled: Boolean) {
        viewModelScope.launch { streamBadgeSettingsDataStore.setShowFileSizeBadges(enabled) }
    }

    fun setShowAddonLogo(enabled: Boolean) {
        viewModelScope.launch { streamBadgeSettingsDataStore.setShowAddonLogo(enabled) }
    }

    fun setStreamBadgePlacement(placement: StreamBadgePlacement) {
        viewModelScope.launch { streamBadgeSettingsDataStore.setStreamBadgePlacement(placement) }
    }

    private fun loadLogoBytes() {
        logoBytes = context.readWordmarkPngBytes()
    }

    private fun stopStreamBadgeServer() {
        streamBadgeServer?.stop()
        streamBadgeServer = null
    }

    private fun setSidebarCollapsed(collapsed: Boolean) {
        if (_uiState.value.sidebarCollapsedByDefault == collapsed) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setSidebarCollapsedByDefault(collapsed)
        }
    }

    private fun setModernLandscapePostersEnabled(enabled: Boolean) {
        if (_uiState.value.modernLandscapePostersEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setModernLandscapePostersEnabled(enabled)
        }
    }

    private fun setModernHeroFullScreenBackdropEnabled(enabled: Boolean) {
        if (_uiState.value.modernHeroFullScreenBackdropEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setModernHeroFullScreenBackdropEnabled(enabled)
        }
    }

    private fun setHeroSectionEnabled(enabled: Boolean) {
        if (_uiState.value.heroSectionEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setHeroSectionEnabled(enabled)
        }
    }

    private fun setPosterLabelsEnabled(enabled: Boolean) {
        if (_uiState.value.posterLabelsEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setPosterLabelsEnabled(enabled)
        }
    }

    private fun setCatalogAddonNameEnabled(enabled: Boolean) {
        if (_uiState.value.catalogAddonNameEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setCatalogAddonNameEnabled(enabled)
        }
    }

    private fun setCatalogTypeSuffixEnabled(enabled: Boolean) {
        if (_uiState.value.catalogTypeSuffixEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setCatalogTypeSuffixEnabled(enabled)
        }
    }

    private fun setFocusedPosterBackdropExpandEnabled(enabled: Boolean) {
        if (_uiState.value.focusedPosterBackdropExpandEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setFocusedPosterBackdropExpandEnabled(enabled)
        }
    }

    private fun setFocusedPosterBackdropExpandDelaySeconds(seconds: Int) {
        if (_uiState.value.focusedPosterBackdropExpandDelaySeconds == seconds) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setFocusedPosterBackdropExpandDelaySeconds(seconds)
        }
    }

    private fun setFocusedPosterBackdropTrailerEnabled(enabled: Boolean) {
        if (_uiState.value.focusedPosterBackdropTrailerEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setFocusedPosterBackdropTrailerEnabled(enabled, profileManager.currentProfileId())
        }
    }

    private fun setFocusedPosterBackdropTrailerMuted(muted: Boolean) {
        if (_uiState.value.focusedPosterBackdropTrailerMuted == muted) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setFocusedPosterBackdropTrailerMuted(muted)
        }
    }

    private fun setFocusedPosterBackdropTrailerPlaybackTarget(target: FocusedPosterTrailerPlaybackTarget) {
        if (_uiState.value.focusedPosterBackdropTrailerPlaybackTarget == target) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setFocusedPosterBackdropTrailerPlaybackTarget(target)
        }
    }

    private fun setPosterCardWidth(widthDp: Int) {
        if (_uiState.value.posterCardWidthDp == widthDp) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setPosterCardWidthDp(widthDp)
            layoutPreferenceDataStore.setPosterCardHeightDp((widthDp * 3) / 2)
        }
    }

    private fun setPosterCardCornerRadius(cornerRadiusDp: Int) {
        if (_uiState.value.posterCardCornerRadiusDp == cornerRadiusDp) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setPosterCardCornerRadiusDp(cornerRadiusDp)
        }
    }

    private fun setDetailPageTrailerButtonEnabled(enabled: Boolean) {
        if (_uiState.value.detailPageTrailerButtonEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setDetailPageTrailerButtonEnabled(enabled)
        }
    }

    private fun setDetailPageTrailerAutoplayEnabled(enabled: Boolean) {
        if (_uiState.value.detailPageTrailerAutoplayEnabled == enabled) return
        viewModelScope.launch {
            trailerSettingsDataStore.setEnabled(enabled)
        }
    }

    private fun setDetailPageTrailerAutoplayDelaySeconds(seconds: Int) {
        if (_uiState.value.detailPageTrailerAutoplayDelaySeconds == seconds) return
        viewModelScope.launch {
            trailerSettingsDataStore.setDelaySeconds(seconds)
        }
    }

    private fun setDetailPageTrailerPlayInBackground(enabled: Boolean) {
        if (_uiState.value.detailPageTrailerPlayInBackground == enabled) return
        viewModelScope.launch {
            trailerSettingsDataStore.setPlayInBackground(enabled)
        }
    }

    private fun setDetailPageTrailerPauseOnScroll(enabled: Boolean) {
        if (_uiState.value.detailPageTrailerPauseOnScroll == enabled) return
        viewModelScope.launch {
            trailerSettingsDataStore.setPauseOnScroll(enabled)
        }
    }

    private fun setTrailer4kEnabled(enabled: Boolean) {
        if (_uiState.value.trailer4kEnabled == enabled) return
        viewModelScope.launch {
            trailerSettingsDataStore.setAllow4k(enabled)
        }
    }

    private fun setSearchSystemKeyboard(enabled: Boolean) {
        if (_uiState.value.searchSystemKeyboard == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setSearchSystemKeyboard(enabled)
        }
    }

    private fun setBlurUnwatchedEpisodes(enabled: Boolean) {
        if (_uiState.value.blurUnwatchedEpisodes == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setBlurUnwatchedEpisodes(enabled)
        }
    }

    private fun setEpisodeOptionsOverlayStyle(style: EpisodeOptionsOverlayStyle) {
        if (_uiState.value.episodeOptionsOverlayStyle == style) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setEpisodeOptionsOverlayStyle(style)
        }
    }

    private fun setRandomEpisodeEnabled(enabled: Boolean) {
        if (_uiState.value.randomEpisodeEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setRandomEpisodeEnabled(enabled)
        }
    }

    private fun setHomeImdbRatingsVisibility(visibility: HomeImdbRatingsVisibility) {
        if (_uiState.value.homeImdbRatingsVisibility == visibility) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setHomeImdbRatingsVisibility(visibility)
        }
    }

    private fun setDetailImdbRatingsVisibility(visibility: DetailImdbRatingsVisibility) {
        if (_uiState.value.detailImdbRatingsVisibility == visibility) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setDetailImdbRatingsVisibility(visibility)
        }
    }

    private fun setBlurContinueWatchingNextUp(enabled: Boolean) {
        if (_uiState.value.blurContinueWatchingNextUp == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setBlurContinueWatchingNextUp(enabled)
        }
    }

    private fun setUseEpisodeThumbnailsInCw(enabled: Boolean) {
        if (_uiState.value.useEpisodeThumbnailsInCw == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setUseEpisodeThumbnailsInCw(enabled)
        }
    }

    private fun setPreferExternalMetaAddonDetail(enabled: Boolean) {
        if (_uiState.value.preferExternalMetaAddonDetail == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setPreferExternalMetaAddonDetail(enabled)
            metaRepository.clearCache()
        }
    }

    private fun setHideUnreleasedContent(enabled: Boolean) {
        if (_uiState.value.hideUnreleasedContent == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setHideUnreleasedContent(enabled)
        }
    }

    private fun setShowFullReleaseDate(enabled: Boolean) {
        if (_uiState.value.showFullReleaseDate == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setShowFullReleaseDate(enabled)
        }
    }

    private fun setNextUpFromFurthestEpisode(enabled: Boolean) {
        if (_uiState.value.nextUpFromFurthestEpisode == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setNextUpFromFurthestEpisode(enabled)
        }
    }

    private fun setShowUnairedNextUp(enabled: Boolean) {
        if (_uiState.value.showUnairedNextUp == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setShowUnairedNextUp(enabled)
        }
    }

    private fun setContinueWatchingEnabled(enabled: Boolean) {
        if (_uiState.value.continueWatchingEnabled == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setContinueWatchingEnabled(enabled)
        }
    }

    private fun setContinueWatchingCardStyle(style: ContinueWatchingCardStyle) {
        if (_uiState.value.continueWatchingCardStyle == style) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setContinueWatchingCardStyle(style)
        }
    }

    private fun setTrailerCropToFill(enabled: Boolean) {
        if (_uiState.value.trailerCropToFill == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setTrailerCropToFill(enabled)
        }
    }

    private fun setAlwaysShowLandscapeClearlogo(enabled: Boolean) {
        if (_uiState.value.alwaysShowLandscapeClearlogo == enabled) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setAlwaysShowLandscapeClearlogo(enabled)
        }
    }

    private fun setContinueWatchingSortMode(mode: ContinueWatchingSortMode) {
        if (_uiState.value.continueWatchingSortMode == mode) return
        viewModelScope.launch {
            layoutPreferenceDataStore.setContinueWatchingSortMode(mode)
        }
    }

    private fun resetPosterCardStyle() {
        if (
            _uiState.value.posterCardWidthDp == 126 &&
            _uiState.value.posterCardHeightDp == 189 &&
            _uiState.value.posterCardCornerRadiusDp == THEME_CARD_CORNER_RADIUS &&
            _uiState.value.modernLandscapePostersEnabled &&
            !_uiState.value.alwaysShowLandscapeClearlogo
        ) {
            return
        }
        // Every setting above the button, as its text says, landscape toggles included (#888).
        viewModelScope.launch {
            layoutPreferenceDataStore.setPosterCardWidthDp(126)
            layoutPreferenceDataStore.setPosterCardHeightDp(189)
            layoutPreferenceDataStore.setPosterCardCornerRadiusDp(THEME_CARD_CORNER_RADIUS)
            layoutPreferenceDataStore.setModernLandscapePostersEnabled(true)
            layoutPreferenceDataStore.setAlwaysShowLandscapeClearlogo(false)
        }
    }

    private fun setCustomPosterUrlPattern(pattern: String) {
        viewModelScope.launch {
            layoutPreferenceDataStore.setCustomPosterUrlPattern(pattern)
        }
    }

    private fun clearCustomPosterSettings() {
        viewModelScope.launch {
            layoutPreferenceDataStore.clearCustomPosterSettings()
        }
    }

    private fun setCustomPosterScreenEnabled(screen: com.fetch.tv.core.poster.CustomPosterScreen, enabled: Boolean) {
        viewModelScope.launch {
            val current = _uiState.value.customPosterEnabledScreens
            val updated = if (enabled) current + screen else current - screen
            layoutPreferenceDataStore.setCustomPosterEnabledScreens(updated)
        }
    }

    // -- Custom poster QR mode --

    private var customPosterServer: com.fetch.tv.core.server.CustomPosterConfigServer? = null

    private val _customPosterQrState = MutableStateFlow(CustomPosterQrState())
    val customPosterQrState: StateFlow<CustomPosterQrState> = _customPosterQrState.asStateFlow()

    fun startCustomPosterQrMode() {
        _customPosterQrState.update { it.copy(serverError = null) }
        val ip = DeviceIpAddress.get(context)
        if (ip == null) {
            _customPosterQrState.update { it.copy(serverError = context.getString(com.fetch.tv.R.string.error_network_required)) }
            return
        }
        stopCustomPosterServer()
        customPosterServer = com.fetch.tv.core.server.CustomPosterConfigServer.startOnAvailablePort(
            currentPatternProvider = { _uiState.value.customPosterUrlPattern },
            onPatternChanged = { pattern ->
                _uiState.update { it.copy(customPosterUrlPattern = pattern) }
                viewModelScope.launch { layoutPreferenceDataStore.setCustomPosterUrlPattern(pattern) }
            },
            context = context
        )
        val server = customPosterServer
        if (server == null) {
            _customPosterQrState.update { it.copy(serverError = context.getString(com.fetch.tv.R.string.error_server_ports_unavailable)) }
            return
        }
        val url = server.pairingUrl(ip)
        _customPosterQrState.update {
            it.copy(
                isActive = true,
                qrCodeBitmap = com.fetch.tv.core.qr.QrCodeGenerator.generate(url, 512),
                serverUrl = url,
                serverError = null
            )
        }
    }

    fun stopCustomPosterQrMode() {
        stopCustomPosterServer()
        _customPosterQrState.update {
            it.copy(isActive = false, qrCodeBitmap = null, serverUrl = null)
        }
    }

    private fun stopCustomPosterServer() {
        customPosterServer?.stop()
        customPosterServer = null
    }

    override fun onCleared() {
        stopStreamBadgeServer()
        stopCustomPosterServer()
        super.onCleared()
    }
}

data class StreamBadgeSettingsUiState(
    val settings: StreamBadgeSettings = StreamBadgeSettings(),
    val isQrModeActive: Boolean = false,
    val qrCodeBitmap: Bitmap? = null,
    val serverUrl: String? = null,
    val serverError: String? = null,
    /** The code opens the paired website's Streams page rather than this TV's own page. */
    val opensWebsite: Boolean = false
) {
    val rules: StreamBadgeRules
        get() = settings.rules

    val showFileSizeBadges: Boolean
        get() = settings.showFileSizeBadges

    val showAddonLogo: Boolean
        get() = settings.showAddonLogo

    val badgePlacement: StreamBadgePlacement
        get() = settings.badgePlacement
}

data class CustomPosterQrState(
    val isActive: Boolean = false,
    val qrCodeBitmap: android.graphics.Bitmap? = null,
    val serverUrl: String? = null,
    val serverError: String? = null
)
