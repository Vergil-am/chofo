package dev.dogetime.ui.sitecheck

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.multiplatform.webview.cookie.WebViewCookieManager
import com.multiplatform.webview.web.WebView
import com.multiplatform.webview.web.WebViewNavigator
import com.multiplatform.webview.web.WebViewState

@Composable
internal actual fun PlainWebView(state: WebViewState, navigator: WebViewNavigator, hidden: Boolean, modifier: Modifier) {
    WebView(state = state, navigator = navigator, modifier = modifier)
}

internal actual val HiddenPageModifier: Modifier = Modifier.size(1.dp).alpha(0f)

internal actual suspend fun pageCookies(state: WebViewState, url: String): Map<String, String> =
    WebViewCookieManager().getCookies(url).associate { it.name to it.value }
