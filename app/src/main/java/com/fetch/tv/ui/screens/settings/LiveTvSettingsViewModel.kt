package com.fetch.tv.ui.screens.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.livetv.AddonGuideSource
import com.fetch.tv.core.livetv.LiveTvRepository
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A live-TV addon in settings and the XMLTV guide address set for it (#684); null when none is. */
@Immutable
data class LiveTvGuideAddon(val baseUrl: String, val name: String, val xmltvUrl: String?)

@Immutable
data class LiveTvSettingsUiState(
    /** Live TV in the sidebar (#660), and whether there is a source for it to show. */
    val enabled: Boolean = LiveTvSettingsDataStore.DEFAULT_ENABLED,
    val available: Boolean = false,
    /** Opens on the last channel instead of the guide (#1695). */
    val startOnLastChannel: Boolean = LiveTvSettingsDataStore.DEFAULT_START_ON_LAST_CHANNEL,
    /** Teams whose games come first on Home (#1677). */
    val favouriteTeams: List<String> = emptyList(),
    /** Live-TV addons, each with the XMLTV guide set for it, if any (#684). */
    val guideAddons: List<LiveTvGuideAddon> = emptyList()
)

/** Settings, Live TV (#1692). */
@HiltViewModel
class LiveTvSettingsViewModel @Inject constructor(
    private val repository: LiveTvRepository,
    private val settings: LiveTvSettingsDataStore,
    private val addonGuide: AddonGuideSource
) : ViewModel() {
    init {
        repository.probeServers()
    }

    val state: StateFlow<LiveTvSettingsUiState> = combine(
        combine(settings.enabled, settings.startOnLastChannel, settings.favouriteTeams, ::Triple),
        repository.hasSources,
        repository.addonSources,
        settings.xmltvUrls
    ) { (enabled, startOnLast, teams), available, sources, urls ->
        LiveTvSettingsUiState(
            enabled = enabled,
            available = available,
            startOnLastChannel = startOnLast,
            favouriteTeams = teams,
            // One guide per addon: an addon with several channel catalogs shares it.
            guideAddons = sources.distinctBy { it.addon.baseUrl }.map { source ->
                LiveTvGuideAddon(source.addon.baseUrl, source.addon.displayName, urls[source.addon.baseUrl])
            }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), LiveTvSettingsUiState())

    fun setEnabled(on: Boolean) {
        viewModelScope.launch { settings.setEnabled(on) }
    }

    fun setStartOnLastChannel(on: Boolean) {
        viewModelScope.launch { settings.setStartOnLastChannel(on) }
    }

    fun setFavouriteTeams(text: String) {
        viewModelScope.launch { settings.setFavouriteTeams(text) }
    }

    /** A blank [url] removes the addon's guide. */
    fun setXmltvUrl(addonBaseUrl: String, url: String) {
        viewModelScope.launch {
            settings.setXmltvUrl(addonBaseUrl, url)
            // Read the file again even when the address is the same, so Save also refreshes it.
            addonGuide.clearGuides()
        }
    }
}
