package com.fetch.tv.core.tracking

import com.fetch.tv.data.stremio.StremioAccountClient
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Why waiting for a Stremio link code ended without a sign-in. */
class StremioLinkException(val reason: Reason) : Exception("Stremio link: $reason") {
    enum class Reason { NETWORK, EXPIRED }
}

/**
 * The one-off import of a Stremio account's library, as the Android TV's
 * `TrackingImportService.startStremioLink` runs it: wait for the link code to be approved, read
 * the library once, and sign the session out again.
 */
class StremioImporter(private val client: StremioAccountClient, private val now: () -> Long) {

    /** The auth key once [code] is approved. Throws [StremioLinkException] when that doesn't happen. */
    suspend fun awaitApproval(code: String): String {
        val expiresAt = now() + StremioAccountClient.LINK_TIMEOUT_MS
        var failures = 0
        // Counted too, so a clock that stands still (or is set back) can't keep it waiting.
        var polls = StremioAccountClient.LINK_TIMEOUT_MS / StremioAccountClient.LINK_POLL_MS
        while (now() < expiresAt && polls-- > 0) {
            delay(StremioAccountClient.LINK_POLL_MS)
            val key = try {
                client.readLinkCode(code).also { failures = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (++failures >= StremioAccountClient.LINK_MAX_FAILURES) throw StremioLinkException(StremioLinkException.Reason.NETWORK)
                null
            }
            if (key != null) return key
        }
        throw StremioLinkException(StremioLinkException.Reason.EXPIRED)
    }

    /**
     * The library as an import snapshot. [episodes] finds a series' episodes, which place its
     * watched bits; one that fails, finds none or takes too long leaves the series unreadable.
     */
    suspend fun read(authKey: String, episodes: suspend (id: String) -> List<Video>?): TrackingImportSnapshot {
        val items = client.library(authKey)
        val lookups = Semaphore(StremioAccountClient.META_CONCURRENCY)
        val videos = coroutineScope {
            items.filter { it.isSeries && (!it.watched.isNullOrBlank() || it.timeOffset > 0L) }
                .map { item -> async { item.id to lookups.withPermit { quietly { episodes(item.id) } } } }
                .awaitAll()
                .toMap()
        }
        return buildStremioSnapshot(items) { item -> videos[item.id] }
    }

    /**
     * Ends the session, even when the import was cancelled. False when Stremio refused or wasn't
     * reached: not retried, as the key isn't kept and Stremio ends the session in time itself.
     */
    suspend fun signOut(authKey: String): Boolean = withContext(NonCancellable) {
        try {
            client.logout(authKey)
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun quietly(block: suspend () -> List<Video>?): List<Video>? = try {
        withTimeoutOrNull(StremioAccountClient.META_TIMEOUT_MS) { block()?.takeIf { it.isNotEmpty() } }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
