package com.fetch.tv.ui.screens.settings

import android.content.Context
import com.fetch.tv.MainDispatcherRule
import com.fetch.tv.data.local.TraktAuthDataStore
import com.fetch.tv.data.local.TraktAuthState
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.remote.dto.trakt.TraktDeviceCodeResponseDto
import com.fetch.tv.data.repository.TraktAuthService
import com.fetch.tv.data.repository.TraktProgressService
import com.fetch.tv.data.repository.TraktTokenPollResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The TV's Trakt sign-in poll loop (#882, #952): what ends the wait and what doesn't. */
@OptIn(ExperimentalCoroutinesApi::class)
class TraktPollLoopTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private val awaiting = TraktAuthState(deviceCode = "device", userCode = "ABCD", pollInterval = 5)
    private val authState = MutableStateFlow(awaiting)
    private val authService = mockk<TraktAuthService>(relaxed = true) {
        every { hasRequiredCredentials() } returns true
        coEvery { getCurrentAuthState() } answers { authState.value }
    }
    private val authStore = mockk<TraktAuthDataStore>(relaxed = true) {
        every { state } returns authState
    }
    private val progress = mockk<TraktProgressService>(relaxed = true)
    private val settings = mockk<TraktSettingsDataStore>(relaxed = true) {
        every { continueWatchingDaysCap } returns flowOf(30)
        every { showMetaComments } returns flowOf(true)
        every { moreLikeThisSource } returns flowOf(TraktSettingsDataStore.DEFAULT_MORE_LIKE_THIS_SOURCE)
    }
    private val context = mockk<Context>(relaxed = true) {
        every { getString(any()) } answers { "string-${firstArg<Int>()}" }
        every { getString(any(), *anyVararg()) } answers { "string-${firstArg<Int>()}" }
    }

    private fun polls(vararg results: TraktTokenPollResult) {
        val queue = ArrayDeque(results.toList())
        coEvery { authService.pollDeviceToken() } answers { queue.removeFirstOrNull() ?: TraktTokenPollResult.Pending }
    }

    private fun viewModel() = TraktViewModel(authService, authStore, progress, settings, context)

    @Test
    fun `network errors short of the limit keep polling until the code is approved`() = runTest(mainDispatcher.dispatcher) {
        val blip = TraktTokenPollResult.NetworkError("offline")
        polls(blip, blip, blip, blip, TraktTokenPollResult.Approved("viewer"))

        val vm = viewModel()
        advanceUntilIdle()

        coVerify(exactly = 5) { authService.pollDeviceToken() }
        assertFalse(vm.uiState.value.isPolling)
        assertNull(vm.uiState.value.errorMessage)
        coVerify(exactly = 1) { progress.refreshNow() }
    }

    @Test
    fun `a good poll between network errors starts the count again`() = runTest(mainDispatcher.dispatcher) {
        val blip = TraktTokenPollResult.NetworkError("offline")
        polls(blip, blip, blip, blip, TraktTokenPollResult.Pending, blip, blip, blip, blip, TraktTokenPollResult.Approved("viewer"))

        val vm = viewModel()
        advanceUntilIdle()

        coVerify(exactly = 10) { authService.pollDeviceToken() }
        assertNull(vm.uiState.value.errorMessage)
    }

    @Test
    fun `five network errors in a row end the wait with a retry message`() = runTest(mainDispatcher.dispatcher) {
        val blip = TraktTokenPollResult.NetworkError("offline")
        polls(blip, blip, blip, blip, blip, TraktTokenPollResult.Approved("viewer"))

        val vm = viewModel()
        advanceUntilIdle()

        coVerify(exactly = 5) { authService.pollDeviceToken() }
        assertFalse(vm.uiState.value.isPolling)
        assertEquals("string-${com.fetch.tv.R.string.trakt_error_network_retry}", vm.uiState.value.errorMessage)
    }

    @Test
    fun `a denied code ends the wait at once`() = runTest(mainDispatcher.dispatcher) {
        polls(TraktTokenPollResult.Denied)

        val vm = viewModel()
        advanceUntilIdle()

        coVerify(exactly = 1) { authService.pollDeviceToken() }
        assertEquals("string-${com.fetch.tv.R.string.trakt_error_denied}", vm.uiState.value.errorMessage)
    }

    @Test
    fun `a code ended elsewhere stops the loop without polling`() = runTest(mainDispatcher.dispatcher) {
        coEvery { authService.getCurrentAuthState() } returns TraktAuthState()
        polls()

        val vm = viewModel()
        advanceUntilIdle()

        coVerify(exactly = 0) { authService.pollDeviceToken() }
        assertFalse(vm.uiState.value.isPolling)
    }

    /** Renewal as the real store does it: the expired flow cleared, then the new code saved. */
    private fun newCodes() {
        coEvery { authStore.clearDeviceFlow() } answers { authState.value = TraktAuthState() }
        coEvery { authService.startDeviceAuth() } answers {
            authState.value = TraktAuthState(
                deviceCode = "device-2",
                userCode = "EFGH",
                pollInterval = 5,
                expiresAt = System.currentTimeMillis() + 600_000L
            )
            Result.success(
                TraktDeviceCodeResponseDto(
                    deviceCode = "device-2",
                    userCode = "EFGH",
                    verificationUrl = "https://trakt.tv/activate",
                    expiresIn = 600,
                    interval = 5
                )
            )
        }
    }

    @Test
    fun `an expired code is replaced while the dialog is open`() = runTest(mainDispatcher.dispatcher) {
        newCodes()
        // Each poll records which device code it ran against.
        val polledCodes = mutableListOf<String?>()
        val queue = ArrayDeque(listOf(TraktTokenPollResult.Expired, TraktTokenPollResult.Approved("viewer")))
        coEvery { authService.pollDeviceToken() } answers {
            polledCodes += authState.value.deviceCode
            queue.removeFirstOrNull() ?: TraktTokenPollResult.Pending
        }

        val vm = viewModel()
        vm.onSignInDialogVisible(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { authStore.clearDeviceFlow() }
        coVerify(exactly = 1) { authService.startDeviceAuth() }
        assertNull(vm.uiState.value.errorMessage)
        // The dialog shows the replacement, and the poll after renewal used the renewed code.
        assertEquals("EFGH", vm.uiState.value.deviceUserCode)
        assertEquals(listOf("device", "device-2"), polledCodes)
        coVerify(exactly = 1) { progress.refreshNow() }
    }

    @Test
    fun `a code past its stored expiry is replaced while the dialog is open`() = runTest(mainDispatcher.dispatcher) {
        newCodes()
        authState.value = awaiting.copy(expiresAt = System.currentTimeMillis() - 1_000L)
        polls(TraktTokenPollResult.Approved("viewer"))

        val vm = viewModel()
        vm.onSignInDialogVisible(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { authService.startDeviceAuth() }
        coVerify(exactly = 1) { authService.pollDeviceToken() }
        assertNull(vm.uiState.value.errorMessage)
        assertEquals("EFGH", vm.uiState.value.deviceUserCode)
    }

    @Test
    fun `an expired code with the dialog closed asks for no new one`() = runTest(mainDispatcher.dispatcher) {
        newCodes()
        polls(TraktTokenPollResult.Expired)

        val vm = viewModel()
        advanceUntilIdle()

        coVerify(exactly = 0) { authService.startDeviceAuth() }
        assertEquals("string-${com.fetch.tv.R.string.trakt_error_code_expired}", vm.uiState.value.errorMessage)
    }

    @Test
    fun `the open dialog replaces only a few expired codes in a row`() = runTest(mainDispatcher.dispatcher) {
        newCodes()
        val expired = TraktTokenPollResult.Expired
        polls(expired, expired, expired, expired, expired)

        val vm = viewModel()
        vm.onSignInDialogVisible(true)
        advanceUntilIdle()

        coVerify(exactly = MAX_AUTO_CODE_RENEWALS) { authService.startDeviceAuth() }
        coVerify(exactly = MAX_AUTO_CODE_RENEWALS + 1) { authService.pollDeviceToken() }
        assertFalse(vm.uiState.value.isPolling)
        assertEquals("string-${com.fetch.tv.R.string.trakt_error_code_expired}", vm.uiState.value.errorMessage)
    }
}
