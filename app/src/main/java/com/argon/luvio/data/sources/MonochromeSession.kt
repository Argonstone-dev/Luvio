package com.argon.luvio.data.sources

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.argon.luvio.BuildConfig
import com.argon.luvio.data.Http
import com.argon.luvio.data.TrackLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Monochrome's quick check (Cloudflare Turnstile) and the session it hands out.
 * The check runs on Monochrome's own page in a WebView; its token is traded for
 * the value Conductor v2 calls carry as `s`.
 *
 * Adapted from Mochy Music's MonochromeModule and WebCheckRunner (GPL-3.0).
 */
object MonochromeSession {

    private const val TAG = "Luvio"
    private const val CHECK_URL = "https://monochrome.st/challenge"
    private const val SESSION_URL = "https://conductor.monochrome.st/session"
    private const val TOKEN_FIELD = "cf-turnstile-response"
    private const val PREFS = "luvio_monochrome"
    private const val RENEW_AHEAD_S = 30L * 60
    private const val NO_SESSION_S = 40L * 60
    private const val TIMEOUT_MS = 90_000L
    private const val QUIET_TIMEOUT_MS = 20_000L
    private const val RETRY_REST_MS = 60_000L
    private const val POLL_MS = 400L
    private const val SHOWN_HEIGHT_PX = 8
    const val CARD_WIDTH_DP = 300
    const val CARD_HEIGHT_DP = 65

    /** The check running now; the card shows [view] once [needsTap]. */
    data class Check(val view: WebView, val needsTap: Boolean)

    private val current = MutableStateFlow<Check?>(null)
    val running = current.asStateFlow()

    /** Screens able to show the card right now. */
    @Volatile
    private var screens = 0

    private var app: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private var checking: Deferred<String?>? = null
    private var lastFailedAt = 0L

    fun init(context: Context) {
        app = context.applicationContext
    }

    fun screenShowing(showing: Boolean) {
        screens = (screens + if (showing) 1 else -1).coerceAtLeast(0)
    }

    private fun prefs() = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * A session value (blank when Monochrome says none is needed), or null when
     * the check hasn't passed within [waitMs]. The check itself carries on.
     */
    suspend fun get(waitMs: Long, force: Boolean = false): String? {
        val now = System.currentTimeMillis() / 1000
        val store = prefs() ?: return null
        val expires = store.getLong("expires", 0L)
        val held = store.getString("session", null)?.takeIf { expires > now }
        if (held != null && expires - RENEW_AHEAD_S > now) return held
        val check = start(force)
        if (held != null) return held
        return check?.let { withTimeoutOrNull(waitMs) { it.await() } }
    }

    fun forget() {
        prefs()?.edit()?.clear()?.apply()
    }

    @Synchronized
    private fun start(force: Boolean): Deferred<String?>? {
        checking?.takeIf { it.isActive }?.let { return it }
        if (!force && SystemClock.elapsedRealtime() - lastFailedAt < RETRY_REST_MS && lastFailedAt != 0L) return null
        val result = CompletableDeferred<String?>()
        checking = result
        scope.launch {
            val value = runCatching { newSession() }
                .onFailure { TrackLog.w(TAG, "Monochrome quick check failed: ${it.message}") }
                .getOrNull()
            lastFailedAt = if (value == null) SystemClock.elapsedRealtime() else 0L
            result.complete(value)
        }
        return result
    }

    private suspend fun newSession(): String? {
        val context = app ?: return null
        val token = CompletableDeferred<String?>()
        withContext(Dispatchers.Main) { open(context, token) }
        val passed = try {
            withTimeoutOrNull(TIMEOUT_MS) { token.await() }
        } finally {
            main.post { close() }
        } ?: return null

        val request = Request.Builder()
            .url(SESSION_URL)
            .header("Accept", "application/json")
            .header("User-Agent", "Luvio/v${BuildConfig.VERSION_NAME}")
            .post(JSONObject().put("token", passed).toString().toRequestBody("application/json".toMediaType()))
            .build()
        Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                TrackLog.w(TAG, "Monochrome turned the quick check down (${response.code})")
                return null
            }
            val body = JSONObject(response.body.string())
            val value = if (body.isNull("session")) "" else body.optString("session")
            val now = System.currentTimeMillis() / 1000
            val expires = body.optLong("expires").takeIf { value.isNotEmpty() && it > now } ?: (now + NO_SESSION_S)
            prefs()?.edit()?.putString("session", value)?.putLong("expires", expires)?.apply()
            return value
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(context: Context, token: CompletableDeferred<String?>) {
        val view = runCatching { WebView(context) }.getOrNull()
        if (view == null) {
            token.complete(null)
            return
        }
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.userAgentString = "${view.settings.userAgentString} Luvio/v${BuildConfig.VERSION_NAME}"
        view.setBackgroundColor(Color.TRANSPARENT)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame
        }
        // Laid out before any screen shows it, so the check can pass unseen.
        val density = context.resources.displayMetrics.density
        val width = (CARD_WIDTH_DP * density).toInt()
        val height = (CARD_HEIGHT_DP * density).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
        current.value = Check(view, needsTap = false)
        view.loadUrl(CHECK_URL)
        poll(view, token, SystemClock.elapsedRealtime())
    }

    private fun poll(view: WebView, token: CompletableDeferred<String?>, startedAt: Long) {
        if (token.isCompleted || current.value?.view !== view) return
        val script = "(function(){var f=document.getElementsByName('$TOKEN_FIELD')[0];" +
            "return [f?f.value:'',document.body?document.body.scrollHeight:0];})()"
        view.evaluateJavascript(script) { result ->
            val reading = runCatching { JSONArray(result) }.getOrNull()
            val found = reading?.optString(0).orEmpty()
            if (found.isNotEmpty()) {
                token.complete(found)
                return@evaluateJavascript
            }
            val needsTap = (reading?.optInt(1) ?: 0) > SHOWN_HEIGHT_PX
            current.value = Check(view, needsTap)
            // Nobody can tap it with the app out of sight.
            if (screens == 0 && (needsTap || SystemClock.elapsedRealtime() - startedAt > QUIET_TIMEOUT_MS)) {
                token.complete(null)
                return@evaluateJavascript
            }
            main.postDelayed({ poll(view, token, startedAt) }, POLL_MS)
        }
    }

    private fun close() {
        val check = current.value ?: return
        current.value = null
        main.postDelayed({
            (check.view.parent as? ViewGroup)?.removeView(check.view)
            check.view.destroy()
        }, 300)
    }
}
