package com.argon.luvio.platform

import com.argon.luvio.data.Http
import kotlinx.coroutines.Dispatchers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class HttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val contentType: String? = null,
    val callTimeoutMs: Long? = null,
    val connectTimeoutMs: Long? = null,
)

class HttpResponse(
    val code: Int,
    val headers: Map<String, List<String>>,
    val body: ByteArray,
    val finalUrl: String,
) {
    val isSuccessful get() = code in 200..299
    fun text(): String = body.decodeToString()
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

class HttpException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Blocking HTTP over Luvio's shared OkHttp transport. */
object NetHttp {
    private val derived = ConcurrentHashMap<Pair<Long?, Long?>, okhttp3.OkHttpClient>()

    private fun clientFor(call: Long?, connect: Long?): okhttp3.OkHttpClient =
        if (call == null && connect == null) Http.transportClient
        else derived.getOrPut(call to connect) {
            Http.transportClient.newBuilder().apply {
                call?.let { callTimeout(it, TimeUnit.MILLISECONDS) }
                connect?.let { connectTimeout(it, TimeUnit.MILLISECONDS) }
            }.build()
        }

    fun execute(request: HttpRequest): HttpResponse {
        try {
            val body = request.body ?: if (request.method in setOf("POST", "PUT", "PATCH")) ByteArray(0) else null
            val req = Request.Builder().url(request.url)
                .method(request.method, body?.toRequestBody(request.contentType?.toMediaTypeOrNull()))
                .apply { request.headers.forEach { (k, v) -> header(k, v) } }
                .build()
            clientFor(request.callTimeoutMs, request.connectTimeoutMs).newCall(req).execute().use { r ->
                return HttpResponse(
                    r.code,
                    r.headers.toMultimap(),
                    r.body?.bytes() ?: ByteArray(0),
                    r.request.url.toString(),
                )
            }
        } catch (e: IOException) {
            throw HttpException(e.message ?: "http failure", e)
        } catch (e: IllegalArgumentException) {
            throw HttpException(e.message ?: "bad request", e)
        }
    }
}

/** IO dispatcher alias used by the lossless broker code ported from Luvio. */
val ioDispatcher get() = Dispatchers.IO


fun currentTimeMillis(): Long = System.currentTimeMillis()
