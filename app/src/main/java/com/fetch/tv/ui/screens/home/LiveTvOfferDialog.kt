package com.fetch.tv.ui.screens.home

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvOffer
import com.fetch.tv.ui.components.FetchButton
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.updater.ui.LocalUpdateDialogShowing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LiveTvOfferViewModel @Inject constructor(private val liveTvOffer: LiveTvOffer) : ViewModel() {
    val offer: StateFlow<LiveTvOffer.Offer?> =
        liveTvOffer.current.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun turnOn(offer: LiveTvOffer.Offer) {
        viewModelScope.launch { liveTvOffer.turnOn(offer) }
    }

    fun answered(offer: LiveTvOffer.Offer) {
        viewModelScope.launch { liveTvOffer.answered(offer) }
    }
}

/** Offers to turn on Live TV, once, when an addon with live channels is installed (#1681). */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun LiveTvOfferHost(
    /** Whether Home is drawn and nothing else is open over it. */
    canShow: Boolean,
    onOpenSettings: () -> Unit,
    viewModel: LiveTvOfferViewModel = hiltViewModel()
) {
    val pending by viewModel.offer.collectAsStateWithLifecycle()
    val offer = pending
    // What's new comes first; the offer waits until it is closed.
    if (!canShow || offer == null || LocalUpdateDialogShowing.current) return

    val turnOnFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { turnOnFocus.requestFocus() } }
    FetchDialog(
        onDismiss = { viewModel.answered(offer) },
        title = stringResource(R.string.live_tv_offer_title),
        subtitle = stringResource(R.string.live_tv_offer_body, offer.addonName)
    ) {
        FetchButton(
            onClick = { viewModel.turnOn(offer) },
            modifier = Modifier.fillMaxWidth().focusRequester(turnOnFocus)
        ) { Text(stringResource(R.string.live_tv_offer_turn_on)) }
        FetchButton(
            onClick = {
                viewModel.answered(offer)
                onOpenSettings()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.live_tv_open_settings)) }
        FetchButton(
            onClick = { viewModel.answered(offer) },
            modifier = Modifier.fillMaxWidth()
        ) { Text(stringResource(R.string.live_tv_offer_later)) }
    }
}
