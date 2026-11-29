package com.fetch.tv.ui.screens.phone

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.qr.QrCodeGenerator
import com.fetch.tv.core.server.PhoneAddonRequest
import com.fetch.tv.core.server.PhoneHubController
import com.fetch.tv.core.server.PhoneHubState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class PhoneHubViewModel @Inject constructor(
    private val controller: PhoneHubController
) : ViewModel() {
    val state: StateFlow<PhoneHubState> = controller.state

    val qrCode: StateFlow<Bitmap?> = controller.state
        .map { it.url }
        .distinctUntilChanged()
        .map { url -> url?.let { QrCodeGenerator.generate(it, 512) } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** A code for the phone's remote and keyboard page, which types into the TV's focused field. */
    val remoteQrCode: StateFlow<Bitmap?> = qrCodeFor("remote")

    private fun qrCodeFor(path: String): StateFlow<Bitmap?> = controller.state
        .map { it.urlFor(path) }
        .distinctUntilChanged()
        .map { url -> url?.let { QrCodeGenerator.generate(it, 384) } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pendingAddon: StateFlow<PhoneAddonRequest?> = controller.pendingAddon

    fun confirmPendingAddon() = controller.confirmPendingAddon()

    fun rejectPendingAddon() = controller.rejectPendingAddon()

    fun onScreenOpened() = controller.onScreenOpened()

    fun onScreenClosed() = controller.onScreenClosed()

    fun retry() = controller.retry()

    fun stop() = controller.stop()
}
