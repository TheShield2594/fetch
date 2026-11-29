package com.fetch.tv.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.data.local.AnimeSkipSettingsDataStore
import com.fetch.tv.data.remote.api.AnimeSkipApi
import com.fetch.tv.data.remote.api.AnimeSkipRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AnimeSkipSettingsViewModel @Inject constructor(
    private val dataStore: AnimeSkipSettingsDataStore,
    private val animeSkipApi: AnimeSkipApi
) : ViewModel() {

    private val _clientId = MutableStateFlow("")
    val clientId: StateFlow<String> = _clientId.asStateFlow()

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _validating = MutableStateFlow(false)
    val validating: StateFlow<Boolean> = _validating.asStateFlow()

    private val _validationError = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val validationError: SharedFlow<Unit> = _validationError.asSharedFlow()
    private var validationJob: Job? = null

    init {
        viewModelScope.launch {
            dataStore.clientId.collectLatest { _clientId.update { _ -> it } }
        }
        viewModelScope.launch {
            dataStore.enabled.collectLatest { _enabled.update { _ -> it } }
        }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { dataStore.setEnabled(value) }
    }

    fun validateAndSave(value: String, onSuccess: () -> Unit) {
        val trimmed = value.trim()
        validationJob?.cancel()
        if (trimmed.isBlank()) {
            _validating.value = false
            viewModelScope.launch { dataStore.setClientId("") }
            onSuccess()
            return
        }
        validationJob = viewModelScope.launch {
            _validating.value = true
            val valid = try {
                val response = animeSkipApi.query(
                    clientId = trimmed,
                    body = AnimeSkipRequest(
                        query = "{ findShowsByExternalId(service: ANILIST, serviceId: \"1\") { id } }"
                    )
                )
                response.isSuccessful && response.body()?.data != null
            } catch (e: CancellationException) {
                _validating.value = false
                throw e
            } catch (e: Exception) { false }
            _validating.value = false
            if (valid) {
                dataStore.setClientId(trimmed)
                onSuccess()
            } else {
                _validationError.tryEmit(Unit)
            }
        }
    }

    /** Cancel in the dialog: the check stops and the ID is not saved after the dialog is gone (#887). */
    fun cancelValidation() {
        validationJob?.cancel()
        validationJob = null
        _validating.value = false
    }
}
