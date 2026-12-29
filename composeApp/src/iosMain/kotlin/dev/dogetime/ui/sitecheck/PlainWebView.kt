package dev.dogetime.ui.sitecheck

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.multiplatform.webview.cookie.WebViewCookieManager
import com.multiplatform.webview.web.WebView
import com.multiplatform.webview.web.WebViewNavigator
import com.multiplatform.webview.web.WebViewState

@Composable
internal actual fun PlainWebView(state: WebViewState, navigator: WebViewNavigator, modifier: Modifier) {
    WebView(state = state, navigator = navigator, modifier = modifier)
}

internal actual suspend fun pageCookies(state: WebViewState, url: String): Map<String, String> =
    WebViewCookieManager().getCookies(url).associate { it.name to it.value }
