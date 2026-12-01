package com.fetch.tv.ui.screens.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.server.givesStreams
import com.fetch.tv.data.local.ExperienceModeDataStore
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.mediaserver.ServerRepository
import com.fetch.tv.domain.model.ExperienceMode
import com.fetch.tv.domain.repository.AddonRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * The wizard's steps. [INVITE] asks one question first; the answer picks the rest:
 * [PAIR] for someone invited to a Fetch, or [SERVER], [SOURCES] and [EXPERIENCE] for setting
 * it up yourself. Ratings and tracking keys are no longer asked for here: they live in Settings.
 */
enum class FirstRunStep { INVITE, PAIR, SERVER, SOURCES, EXPERIENCE }

/** The answer to "Have a Fetch invite?". */
enum class FirstRunPath { INVITED, OWN }

/**
 * The steps for an answer, or for none yet. Pure, so the order is unit-tested.
 *
 * A profile behind a parent PIN can't change settings from here, so it only picks the
 * experience, as before the wizard; the phone pages would refuse it anyway.
 */
fun firstRunSteps(restricted: Boolean, path: FirstRunPath?): List<FirstRunStep> = when {
    restricted -> listOf(FirstRunStep.EXPERIENCE)
    path == FirstRunPath.INVITED -> listOf(FirstRunStep.INVITE, FirstRunStep.PAIR)
    path == FirstRunPath.OWN -> listOf(FirstRunStep.INVITE, FirstRunStep.SERVER, FirstRunStep.SOURCES, FirstRunStep.EXPERIENCE)
    else -> listOf(FirstRunStep.INVITE)
}

/** What is set up so far, shown on the steps so a phone change shows up on the TV as it happens. */
data class FirstRunStatus(
    val addonCount: Int = 0,
    val streamAddonCount: Int = 0,
    val mediaServers: List<String> = emptyList()
)

@HiltViewModel
class FirstRunWizardViewModel @Inject constructor(
    private val experienceModeDataStore: ExperienceModeDataStore,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    addonRepository: AddonRepository,
    serverRepository: ServerRepository,
    parentalControls: ParentalControls
) : ViewModel() {
    /** Whether this profile is behind a parent PIN; see [firstRunSteps]. */
    val restricted: Boolean = parentalControls.needsGate()

    val status: StateFlow<FirstRunStatus> = combine(
        addonRepository.getInstalledAddons(),
        serverRepository.uiState
    ) { addons, servers ->
        FirstRunStatus(
            addonCount = addons.size,
            streamAddonCount = addons.count { it.enabled && it.givesStreams() },
            mediaServers = servers.connections.map { it.name }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FirstRunStatus())

    /**
     * Finishes the wizard. [explicit] is a choice on the Experience step; anything else (Skip,
     * finishing the invite path) keeps a mode that is already set, such as one the account's
     * sync brought down while this TV paired, and only fills in Essential when there is none.
     * [invited] finishes the invite path: whatever makes Play work comes with the account, so
     * the "Set up addons" screen doesn't stand between a friend and Home (Home still offers it).
     */
    suspend fun choose(mode: ExperienceMode, explicit: Boolean = true, invited: Boolean = false) {
        if (explicit || experienceModeDataStore.mode.first() == null) experienceModeDataStore.setMode(mode)
        if (invited) experienceModeDataStore.setAddonSetupSkipped(true)
        layoutPreferenceDataStore.markHomeSetUp()
    }
}
