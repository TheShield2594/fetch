package com.fetch.tv.data.remote.http

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** [HttpTransport] on OkHttp: the call is enqueued and cancelled with the coroutine. */
class OkHttpTransport(private val client: OkHttpClient) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request.toOkHttp())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use {
                        HttpResponse(
                            it.code,
                            it.body?.string().orEmpty(),
                            it.headers.names().associateWith { name -> it.headers(name).joinToString(", ") }
                        )
                    }
                } catch (e: IOException) {
                    cont.resumeWithException(e)
                    return
                }
                cont.resume(answer)
            }
        })
    }

    private fun HttpRequest.toOkHttp(): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val requestBody = when {
            body != null -> body.toRequestBody(contentType.toMediaType())
            method in BODY_METHODS -> "".toRequestBody(contentType.toMediaType())
            else -> null
        }
        return builder.method(method, requestBody).build()
    }
}

private val BODY_METHODS = setOf("POST", "PUT", "PATCH")
