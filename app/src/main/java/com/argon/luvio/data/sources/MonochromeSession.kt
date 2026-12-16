package com.argon.luvio.data.sources

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import com.argon.luvio.BuildConfig
import com.argon.luvio.auth.EncryptedPrefs
import com.argon.luvio.data.Http
import com.argon.luvio.data.TrackLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Turnstile session shared by Monochrome search, play and the verification UI. */
internal object MonochromeSession {

    data class VerificationRequest internal constructor(val id: Long)

    data class Session internal constructor(val value: String, val expiresAtMs: Long)

    private data class Waiting(
        val request: VerificationRequest,
        val result: CompletableFuture<Session?>,
    )

    private val lock = Any()
    private val ids = AtomicLong()
    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy {
        Http.transportClient.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
    }

    @Volatile
    private var preferences: SharedPreferences? = null

    private var current: Session? = null
    private var waiting: Waiting? = null

    val pending = MutableStateFlow<VerificationRequest?>(null)

    fun init(context: Context) {
        val prefs = EncryptedPrefs.open(context, PREFS_NAME, PLAIN_PREFS_NAME)
        synchronized(lock) {
            preferences = prefs
            current = read(prefs)
        }
    }

    /** A still-usable session, including Monochrome's short-lived "no session required" answer. */
    fun cached(): Session? = synchronized(lock) {
        val stored = current ?: preferences?.let(::read)?.also { current = it }
        stored?.takeIf { it.expiresAtMs > System.currentTimeMillis() + RENEW_AHEAD_MS }
    }

    /**
     * Gets a session or holds the network caller while the listener completes
     * Turnstile in the activity's WebView. Call only from a worker thread.
     */
    fun acquire(force: Boolean): Session? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            TrackLog.w(TAG, "Monochrome verification requested on the main thread")
            return null
        }
        val future = synchronized(lock) {
            if (!force) cached()?.let { return it }
            if (force) clearLocked()
            waiting?.result ?: CompletableFuture<Session?>().also { result ->
                val request = VerificationRequest(ids.incrementAndGet())
                waiting = Waiting(request, result)
                pending.value = request
                TrackLog.d(TAG, "Monochrome is waiting for Turnstile verification")
            }
        }
        return try {
            future.get(VERIFY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            synchronized(lock) {
                if (waiting?.result === future) {
                    waiting = null
                    pending.value = null
                    future.complete(null)
                }
            }
            TrackLog.w(TAG, "Monochrome verification did not finish: ${e.message}")
            null
        }
    }

    fun cancel(requestId: Long) {
        val future = synchronized(lock) {
            val active = waiting?.takeIf { it.request.id == requestId } ?: return
            waiting = null
            pending.value = null
            active.result
        }
        future.complete(null)
    }

    /** Exchange a Turnstile token for a conductor session and wake waiting requests. */
    fun complete(requestId: Long, token: String): Result<Unit> {
        if (token.isBlank()) return fail(requestId, IOException("Monochrome returned an empty verification token"))
        val active = synchronized(lock) { waiting?.takeIf { it.request.id == requestId } }
            ?: return Result.failure(IOException("Monochrome verification is no longer active"))

        return try {
            val body = buildJsonObject { put("token", token) }.toString()
                .toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url(SESSION_URL)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(body)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val root = json.parseToJsonElement(response.body.string()) as? JsonObject
                    ?: throw IOException("Invalid session response")
                val value = root.string("session").orEmpty()
                val nowSeconds = System.currentTimeMillis() / 1000
                val expiresAt = root.long("expires")
                    ?.takeIf { it > nowSeconds }
                    ?.times(1000)
                    ?: (System.currentTimeMillis() + NO_SESSION_TTL_MS)
                val session = Session(value, expiresAt)
                synchronized(lock) {
                    if (waiting?.request?.id != requestId) throw IOException("Monochrome verification was cancelled")
                    current = session
                    preferences?.edit()
                        ?.putString(KEY_SESSION, value)
                        ?.putLong(KEY_EXPIRES_AT, expiresAt)
                        ?.apply()
                    waiting = null
                    pending.value = null
                }
                active.result.complete(session)
                TrackLog.d(TAG, "Monochrome session established")
                Result.success(Unit)
            }
        } catch (e: Exception) {
            fail(requestId, e)
        }
    }

    private fun fail(requestId: Long, error: Exception): Result<Unit> {
        val future = synchronized(lock) {
            val active = waiting?.takeIf { it.request.id == requestId } ?: return Result.failure(error)
            waiting = null
            pending.value = null
            active.result
        }
        future.complete(null)
        TrackLog.w(TAG, "Monochrome session exchange failed: ${error.message}")
        return Result.failure(error)
    }

    private fun clearLocked() {
        current = null
        preferences?.edit()
            ?.remove(KEY_SESSION)
            ?.remove(KEY_EXPIRES_AT)
            ?.apply()
    }

    private fun read(prefs: SharedPreferences): Session? {
        val value = prefs.getString(KEY_SESSION, null) ?: return null
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        return Session(value, expiresAt).takeIf { expiresAt > System.currentTimeMillis() }
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.longOrNull

    private const val TAG = "Luvio"
    private const val PREFS_NAME = "luvio_monochrome"
    private const val PLAIN_PREFS_NAME = "luvio_monochrome_plain"
    private const val KEY_SESSION = "session"
    private const val KEY_EXPIRES_AT = "session_expires_at"
    private const val SESSION_URL = "https://conductor.monochrome.st/session"
    private const val RENEW_AHEAD_MS = 30 * 60 * 1000L
    private const val NO_SESSION_TTL_MS = 40 * 60 * 1000L
    private const val VERIFY_TIMEOUT_SECONDS = 90L
    private const val USER_AGENT = "Luvio/v${BuildConfig.VERSION_NAME}"
    private val JSON_MEDIA_TYPE = "application/json".toMediaType()
}
