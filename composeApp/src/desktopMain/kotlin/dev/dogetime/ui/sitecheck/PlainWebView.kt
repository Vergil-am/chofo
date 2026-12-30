package dev.dogetime.ui.sitecheck

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.multiplatform.webview.web.WebContent
import com.multiplatform.webview.web.WebView
import com.multiplatform.webview.web.WebViewNavigator
import com.multiplatform.webview.web.WebViewState
import dev.datlag.kcef.KCEFBrowser
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.putJsonArray

@Composable
internal actual fun PlainWebView(state: WebViewState, navigator: WebViewNavigator, hidden: Boolean, modifier: Modifier) {
    // The library leaves the browser running when the WebView goes away, as in PlayerWebView.
    val url = (state.content as WebContent.Url).url
    val browser = remember { arrayOfNulls<KCEFBrowser>(1) }
    DisposableEffect(browser) {
        onDispose { browser[0]?.dispose() }
    }
    WebView(
        state = state,
        navigator = navigator,
        modifier = modifier,
        onCreated = { created: KCEFBrowser -> browser[0] = created },
        // The library's own browser forgets its cookies; this one keeps them for the next check.
        factory = { param -> param.client.createBrowser(url, param.rendering, param.transparent) },
    )
}

/** The browser draws its own window, which can't be covered: it's shrunk to a dot, as in the player's page. */
internal actual val HiddenPageModifier: Modifier = Modifier.size(1.dp).alpha(0f)

/** Asked from Chromium's developer tools: JCEF's own cookie manager leaves partitioned cookies out. */
internal actual suspend fun pageCookies(state: WebViewState, url: String): Map<String, String> {
    val browser: KCEFBrowser = state.nativeWebView
    val params = buildJsonObject { putJsonArray("urls") { add(url) } }
    val answer = browser.devToolsClient.executeDevToolsMethod("Network.getCookies", params.toString()).await()
    return Json.parseToJsonElement(answer).jsonObject["cookies"]?.jsonArray.orEmpty().map { it.jsonObject }
        .associate { it.getValue("name").jsonPrimitive.content to it.getValue("value").jsonPrimitive.content }
}
