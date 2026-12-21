package com.fetch.tv.kit

import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.client.ServerAuthException
import com.fetch.tv.data.mediaserver.client.ServerException
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerShelvesTest {

    @Test
    fun failuresFollowTheHttpStatusAsTheAndroidTvDoes() {
        assertEquals(ServerFailure.AUTH_REQUIRED, serverShelfFailure(ServerAuthException("Jellyfin rejected the sign-in")))
        assertEquals(ServerFailure.AUTH_REQUIRED, serverShelfFailure(ServerException("no", 401)))
        assertEquals(ServerFailure.FORBIDDEN, serverShelfFailure(ServerException("no", 403)))
        assertEquals(ServerFailure.NOT_FOUND, serverShelfFailure(ServerException("gone", 404)))
        assertEquals(ServerFailure.FAILED, serverShelfFailure(ServerException("Plex request failed (HTTP 500)", 500)))
        assertEquals(ServerFailure.UNREACHABLE, serverShelfFailure(ServerException("Couldn't reach the Plex server")))
        assertEquals(ServerFailure.FAILED, serverShelfFailure(IllegalStateException("broken")))
        assertEquals(
            ServerFailure.NOT_FOUND,
            serverShelfFailure(com.fetch.tv.data.mediaserver.ServerException(ServerFailure.NOT_FOUND))
        )
    }

    @Test
    fun eachFailureOffersTheAndroidTvsAction() {
        assertEquals(ServerShelfActions.SIGN_IN, serverShelfAction(ServerFailure.AUTH_REQUIRED))
        for (failure in listOf(ServerFailure.FORBIDDEN, ServerFailure.NOT_FOUND, ServerFailure.UNSUPPORTED)) {
            assertEquals(ServerShelfActions.SETTINGS, serverShelfAction(failure))
        }
        for (failure in listOf(ServerFailure.UNREACHABLE, ServerFailure.INCOMPLETE, ServerFailure.FAILED)) {
            assertEquals(ServerShelfActions.RETRY, serverShelfAction(failure))
        }
    }
}
