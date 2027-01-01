package com.argon.luvio.auth

import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.argon.luvio.R
import com.argon.luvio.data.sources.MonochromeSession

/** Shows Monochrome's quick check as a small dialog, only when it wants a tap. */
@Composable
fun MonochromeCheckHost() {
    LifecycleStartEffect(Unit) {
        MonochromeSession.screenShowing(true)
        onStopOrDispose { MonochromeSession.screenShowing(false) }
    }
    val running by MonochromeSession.running.collectAsStateWithLifecycle()
    val check = running?.takeIf { it.needsTap } ?: return
    var hidden by remember(check.view) { mutableStateOf(false) }
    if (hidden) return
    Dialog(onDismissRequest = { hidden = true }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.monochrome_check_title), Modifier.padding(bottom = 12.dp))
                key(check.view) {
                    AndroidView(
                        modifier = Modifier.size(
                            MonochromeSession.CARD_WIDTH_DP.dp,
                            MonochromeSession.CARD_HEIGHT_DP.dp,
                        ),
                        factory = {
                            (check.view.parent as? ViewGroup)?.removeView(check.view)
                            check.view
                        },
                    )
                }
            }
        }
    }
}
