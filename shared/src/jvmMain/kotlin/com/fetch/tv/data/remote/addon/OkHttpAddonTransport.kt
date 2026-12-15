package com.fetch.tv.data.remote.addon

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [AddonTransport] on OkHttp, as Retrofit's suspend calls ran: the call is enqueued, cancelled
 * with the coroutine, and the body read as text in the response's charset (UTF-8 by default).
 */
class OkHttpAddonTransport(private val client: OkHttpClient) : AddonTransport {
    override suspend fun get(url: String): AddonHttpResponse = suspendCancellableCoroutine { cont ->
        val call = client.newCall(Request.Builder().url(url).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use { AddonHttpResponse(it.code, it.body?.string().orEmpty()) }
                } catch (e: IOException) {
                    cont.resumeWithException(e)
                    return
                }
                cont.resume(answer)
            }
        })
    }

    companion object {
        /** The desktop app's addon timeouts. */
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/** An [AddonClient] on OkHttp: [httpClient] makes the requests. */
fun AddonClient.Companion.create(httpClient: OkHttpClient = OkHttpAddonTransport.defaultHttpClient()): AddonClient =
    AddonClient(OkHttpAddonTransport(httpClient))
