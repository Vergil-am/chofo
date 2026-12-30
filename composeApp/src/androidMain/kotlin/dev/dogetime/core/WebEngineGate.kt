package dev.dogetime.core

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.webkit.WebViewCompat
import dev.dogetime.AndroidApp

/**
 * Phones always have the system WebView, but some Android TV sets ship without one, and creating
 * a WebView there crashes the app: those get a message instead.
 */
@Composable
actual fun WebEngineGate(content: @Composable () -> Unit) {
    val available = remember { canOpenWebViewsUnasked() }
    if (available) {
        content()
        return
    }
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            text = "This source needs Android System WebView, which this device doesn't have. Pick a torrent or direct link instead.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
    }
}

actual fun canOpenWebViewsUnasked(): Boolean =
    runCatching { WebViewCompat.getCurrentWebViewPackage(AndroidApp.context) != null }.getOrDefault(false)
