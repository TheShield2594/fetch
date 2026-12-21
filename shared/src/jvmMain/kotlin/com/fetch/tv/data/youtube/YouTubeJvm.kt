package com.fetch.tv.data.youtube

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** This [Locale] as YouTube's `hl` and `gl`. */
fun Locale.toYouTubeLocale(): YouTubeLocale = YouTubeLocale(language, country)

/**
 * Runs the call on OkHttp's dispatcher and reads the answer there, so no coroutine thread blocks
 * on the network: cancelling the waiting coroutine cancels the call, even mid-body. The status
 * code and the body as text. For the JVM-only YouTube calls (captions, community posts).
 */
internal suspend fun Call.awaitText(): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            val result = try {
                response.use { it.code to it.body?.string().orEmpty() }
            } catch (e: IOException) {
                continuation.resumeWithException(e)
                return
            }
            continuation.resume(result)
        }

        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }
    })
}
