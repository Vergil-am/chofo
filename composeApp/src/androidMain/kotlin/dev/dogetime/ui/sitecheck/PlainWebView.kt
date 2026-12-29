package dev.dogetime.ui.sitecheck

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.multiplatform.webview.cookie.WebViewCookieManager
import com.multiplatform.webview.web.WebViewNavigator
import com.multiplatform.webview.web.WebViewState
import com.multiplatform.webview.web.WebView as ComposeWebView

@Composable
internal actual fun PlainWebView(state: WebViewState, navigator: WebViewNavigator, modifier: Modifier) {
    ComposeWebView(
        state = state,
        navigator = navigator,
        modifier = modifier,
        captureBackPresses = false,
        // The check itself runs in a frame from Cloudflare's own site.
        onCreated = { webView: WebView -> CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true) },
    )
}

internal actual suspend fun pageCookies(state: WebViewState, url: String): Map<String, String> =
    WebViewCookieManager().getCookies(url).associate { it.name to it.value }
