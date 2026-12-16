package com.argon.luvio.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.argon.luvio.BuildConfig
import com.argon.luvio.R
import org.json.JSONTokener

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun MonochromeVerifyDialog(
    requestId: Long,
    onToken: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val handler = remember(requestId) { Handler(Looper.getMainLooper()) }
    val latestOnToken by rememberUpdatedState(onToken)
    var finishing by remember(requestId) { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    Text(
                        stringResource(R.string.monochrome_verify_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                    )
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterEnd)) {
                        Text(stringResource(R.string.cancel))
                    }
                }
                Text(
                    stringResource(R.string.monochrome_verify_instruction),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Box(Modifier.fillMaxSize()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = false
                                settings.userAgentString = "${settings.userAgentString} Luvio/v${BuildConfig.VERSION_NAME}"
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                webViewClient = object : WebViewClient() {
                                    private val poll = object : Runnable {
                                        override fun run() {
                                            if (finishing) return
                                            evaluateJavascript(
                                                "(function(){var f=document.getElementsByName('cf-turnstile-response')[0];return JSON.stringify(f?f.value:'');})()",
                                            ) { result ->
                                                val token = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull()
                                                if (!token.isNullOrBlank()) {
                                                    finishing = true
                                                    latestOnToken(token)
                                                } else {
                                                    handler.postDelayed(this, POLL_INTERVAL_MS)
                                                }
                                            }
                                        }
                                    }

                                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                        handler.removeCallbacks(poll)
                                    }

                                    override fun onPageFinished(view: WebView, url: String) {
                                        handler.post(poll)
                                    }

                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                        request.isForMainFrame && !request.url.scheme.equals("https", ignoreCase = true)
                                }
                                loadUrl(CHECK_URL)
                            }
                        },
                        onRelease = {
                            handler.removeCallbacksAndMessages(null)
                            it.stopLoading()
                            it.destroy()
                        },
                    )
                    if (finishing) {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                }
            }
        }
    }
}

private const val CHECK_URL = "https://monochrome.st/challenge"
private const val POLL_INTERVAL_MS = 400L
