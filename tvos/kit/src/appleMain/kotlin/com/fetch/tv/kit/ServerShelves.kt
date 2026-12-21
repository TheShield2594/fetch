package com.fetch.tv.kit

import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.client.ServerAuthException
import com.fetch.tv.data.mediaserver.client.ServerException as ClientServerException
import com.fetch.tv.data.mediaserver.ServerException as SharedServerException

/**
 * One shelf of the Servers page, as the Android TV's `ServerShelf`: a picked library of one of
 * the open profile's enabled media servers, with its first page of titles or why it failed.
 */
class ServerShelfSummary(
    /** "accountId|libraryId", the same as [catalog]'s id. */
    val key: String,
    /** The server's name, then the library's: "Den · Movies". */
    val title: String,
    /** Browses the whole library in View all (the same catalog Home's "Recently added" opens). */
    val catalog: CatalogSummary,
    val serverId: String,
    val items: List<MetaSummary>,
    /** Whether the library has more titles than [items]: the shelf then offers View all. */
    val hasMore: Boolean,
    /** One of [ServerShelfActions] when the library couldn't be read; null when it was. */
    val failure: String?
) {
    val failed: Boolean get() = failure != null
}

/**
 * What a failed shelf offers, as the Android TV's `ServerShelvesContent`: [RETRY] for a server
 * that didn't answer or sent something broken, [SIGN_IN] when it rejected the sign-in, [SETTINGS]
 * when the library is gone, not allowed or not supported.
 */
object ServerShelfActions {
    const val RETRY = "retry"
    const val SIGN_IN = "sign_in"
    const val SETTINGS = "settings"
}

/** [error] as the Android TV's [ServerFailure], from the HTTP status the device clients keep. */
internal fun serverShelfFailure(error: Throwable): ServerFailure = when (error) {
    is SharedServerException -> error.failure
    is ServerAuthException -> ServerFailure.AUTH_REQUIRED
    is ClientServerException -> when (error.status) {
        null -> if (error.message.orEmpty().startsWith("Couldn't reach")) ServerFailure.UNREACHABLE else ServerFailure.FAILED
        401 -> ServerFailure.AUTH_REQUIRED
        403 -> ServerFailure.FORBIDDEN
        404 -> ServerFailure.NOT_FOUND
        else -> ServerFailure.FAILED
    }
    else -> ServerFailure.FAILED
}

/** The action [failure] offers, as the Android TV's shelf does. */
internal fun serverShelfAction(failure: ServerFailure): String = when (failure) {
    ServerFailure.AUTH_REQUIRED -> ServerShelfActions.SIGN_IN
    ServerFailure.FORBIDDEN, ServerFailure.NOT_FOUND, ServerFailure.UNSUPPORTED -> ServerShelfActions.SETTINGS
    ServerFailure.UNREACHABLE, ServerFailure.INCOMPLETE, ServerFailure.FAILED -> ServerShelfActions.RETRY
}
