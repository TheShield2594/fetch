package com.fetch.tv.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.data.local.DeviceLocalPlayerPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The languages picked lately in any settings language picker (#901), so the next picker can pin
 * them near the top instead of making the remote scroll through about 85 names again. Kept on the
 * device, as the TV's own convenience rather than a profile setting.
 */
@HiltViewModel
class RecentLanguagesViewModel @Inject constructor(
    private val preferences: DeviceLocalPlayerPreferences
) : ViewModel() {
    val recent: StateFlow<List<String>> = preferences.recentLanguages
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun onPicked(code: String) {
        viewModelScope.launch {
            preferences.setRecentLanguages(recentLanguagesAfterPick(preferences.recentLanguages.first(), code))
        }
    }
}
