package com.fetch.tv.ui.screens.livetv

import androidx.annotation.StringRes
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvSourceException
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.ui.screens.player.PlayerErrorKind
import com.fetch.tv.ui.screens.player.playerErrorKindForHttpStatus
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Why a source's channels couldn't be loaded (#1692), in the viewer's terms. The failures are told
 * apart as the player tells them apart ([PlayerErrorKind]); the words are about a list of channels.
 */
enum class LiveTvError(@StringRes val headline: Int, @StringRes val advice: Int) {
    SIGNED_OUT(R.string.live_tv_error_signed_out, R.string.live_tv_error_advice_sign_in),
    REFUSED(R.string.live_tv_error_refused, R.string.live_tv_error_advice_setup),
    GONE(R.string.live_tv_error_gone, R.string.live_tv_error_advice_setup),
    BUSY(R.string.live_tv_error_busy, R.string.live_tv_error_advice_wait),
    NOT_RESPONDING(R.string.live_tv_error_not_responding, R.string.live_tv_error_advice_wait),
    NO_CONNECTION(R.string.live_tv_error_no_connection, R.string.live_tv_error_advice_connection),
    GENERIC(R.string.live_tv_error_generic, R.string.live_tv_error_advice_wait)
}

internal fun liveTvError(error: Throwable): LiveTvError = when (error) {
    is ServerException -> when (error.failure) {
        ServerFailure.AUTH_REQUIRED -> LiveTvError.SIGNED_OUT
        ServerFailure.FORBIDDEN, ServerFailure.UNSUPPORTED -> LiveTvError.REFUSED
        ServerFailure.NOT_FOUND -> LiveTvError.GONE
        ServerFailure.UNREACHABLE -> LiveTvError.NOT_RESPONDING
        ServerFailure.INCOMPLETE, ServerFailure.FAILED -> LiveTvError.GENERIC
    }
    is LiveTvSourceException -> when (val status = error.httpStatus) {
        // No answer at all: the request itself failed.
        null -> LiveTvError.NO_CONNECTION
        401 -> LiveTvError.REFUSED
        else -> when (playerErrorKindForHttpStatus(status)) {
            PlayerErrorKind.LINK_REMOVED, PlayerErrorKind.LINK_EXPIRED -> LiveTvError.GONE
            PlayerErrorKind.RATE_LIMITED -> LiveTvError.BUSY
            PlayerErrorKind.SERVER_UNAVAILABLE -> LiveTvError.NOT_RESPONDING
            PlayerErrorKind.ACCESS_BLOCKED -> LiveTvError.REFUSED
            else -> LiveTvError.GENERIC
        }
    }
    is SocketTimeoutException -> LiveTvError.NOT_RESPONDING
    is IOException -> LiveTvError.NO_CONNECTION
    else -> LiveTvError.GENERIC
}
