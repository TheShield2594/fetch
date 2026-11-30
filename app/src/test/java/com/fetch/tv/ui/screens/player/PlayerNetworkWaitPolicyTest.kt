package com.fetch.tv.ui.screens.player

import androidx.media3.common.PlaybackException
import com.fetch.tv.core.network.NetworkReach
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerNetworkWaitPolicyTest {

    @Test
    fun ioErrorsAreNetworkErrors() {
        assertTrue(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertTrue(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
    }

    @Test
    fun otherIoCodesCountWhileTheNetworkIsDown() {
        // A failure in the IO range is only held while Android reports no network, when an HTTP
        // status or a missing file can't be told apart from the drop that caused it.
        assertTrue(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertTrue(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertTrue(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE))
    }

    @Test
    fun parsingAndDecodingErrorsAreNot() {
        assertFalse(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertFalse(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(PlayerNetworkWaitPolicy.isNetworkError(PlaybackException.ERROR_CODE_UNSPECIFIED))
    }

    @Test
    fun onlyOfflineCountsAsLost() {
        assertTrue(PlayerNetworkWaitPolicy.isLost(NetworkReach.OFFLINE))
        // A network Android could not validate may still serve a LAN media server.
        assertFalse(PlayerNetworkWaitPolicy.isLost(NetworkReach.UNCONFIRMED))
        assertFalse(PlayerNetworkWaitPolicy.isLost(NetworkReach.ONLINE))
    }
}
