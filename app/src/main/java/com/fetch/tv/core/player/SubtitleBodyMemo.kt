package com.fetch.tv.core.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * Decoded subtitle bodies shared by everything in one player that reads the same file (#727):
 * the sidecar renderer, AutoSync and the timing dialog each used to download it again.
 *
 * Concurrent requests for one key share a single load. If the loading caller is cancelled, a
 * waiting caller loads the body itself rather than failing. Finished bodies are kept, least
 * recently used first out, within [maxEntries] and [maxTotalChars].
 */
class SubtitleBodyMemo(
    private val maxEntries: Int = 6,
    private val maxTotalChars: Long = 4L * 1024 * 1024
) {
    private val lock = Any()
    private val done = LinkedHashMap<String, String>(16, 0.75f, true)
    private val inFlight = HashMap<String, CompletableDeferred<String>>()
    private var totalChars = 0L

    suspend fun getOrLoad(key: String, load: suspend () -> String): String {
        while (true) {
            var owned = false
            val deferred = synchronized(lock) {
                done[key]?.let { return it }
                inFlight[key] ?: CompletableDeferred<String>().also {
                    inFlight[key] = it
                    owned = true
                }
            }
            if (!owned) {
                try {
                    return deferred.await()
                } catch (cancelled: CancellationException) {
                    // The loader was cancelled, not us: take over the load.
                    if (!currentCoroutineContext().isActive) throw cancelled
                    continue
                }
            }
            try {
                val body = load()
                synchronized(lock) {
                    inFlight.remove(key)
                    store(key, body)
                }
                deferred.complete(body)
                return body
            } catch (t: Throwable) {
                synchronized(lock) { inFlight.remove(key) }
                deferred.completeExceptionally(t)
                throw t
            }
        }
    }

    fun clear() = synchronized(lock) {
        done.clear()
        totalChars = 0L
    }

    internal fun cachedKeys(): List<String> = synchronized(lock) { done.keys.toList() }

    private fun store(key: String, body: String) {
        if (body.length > maxTotalChars) return
        done.remove(key)?.let { totalChars -= it.length }
        done[key] = body
        totalChars += body.length
        val iterator = done.entries.iterator()
        while ((done.size > maxEntries || totalChars > maxTotalChars) && iterator.hasNext()) {
            val eldest = iterator.next()
            if (eldest.key == key) continue
            totalChars -= eldest.value.length
            iterator.remove()
        }
    }
}
