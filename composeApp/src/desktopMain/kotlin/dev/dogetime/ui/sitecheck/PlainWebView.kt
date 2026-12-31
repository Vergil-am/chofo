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
import org.cef.browser.CefBrowser
import org.cef.browser.CefRendering
import org.cef.handler.CefRenderHandlerAdapter
import org.cef.handler.CefScreenInfo
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JPanel

@Composable
internal actual fun PlainWebView(state: WebViewState, navigator: WebViewNavigator, hidden: Boolean, modifier: Modifier) {
    // The library leaves the browser running when the WebView goes away, as in PlayerWebView.
    val url = (state.content as WebContent.Url).url
    val browser = remember { arrayOfNulls<KCEFBrowser>(1) }
    DisposableEffect(browser) {
        onDispose {
            // One in a window can't be closed for sure (see below), so its page is replaced by an empty one.
            if (!hidden) browser[0]?.loadURL(KCEFBrowser.BLANK_URI)
            browser[0]?.dispose()
        }
    }
    WebView(
        state = state,
        navigator = navigator,
        modifier = modifier,
        onCreated = { created: KCEFBrowser ->
            browser[0] = created
            // The library closes the browser before the call above, which JCEF refuses without this, and it then
            // ignores that call: the page would run until the app is closed. Not for one in a window, as JCEF
            // may ask the app's window to close along with it.
            if (hidden) created.setCloseAllowed()
        },
        // The library's own browser forgets its cookies; this one keeps them for the next check.
        factory = { param ->
            if (hidden) {
                param.client.createBrowser(url, CefRendering.CefRenderingWithHandler(UnseenPage, JPanel()), param.transparent)
                    .also { it.createImmediately() } // nothing on screen would start it
            } else {
                param.client.createBrowser(url, param.rendering, param.transparent)
            }
        },
    )
}

/**
 * Lets Chromium run a page without a window. A normal one is a window of its own, which Compose can neither
 * cover nor make transparent. What it draws is dropped; to the site, it's a page of an ordinary size.
 */
private object UnseenPage : CefRenderHandlerAdapter() {
    private val bounds = Rectangle(0, 0, 1280, 720)

    override fun getViewRect(browser: CefBrowser?) = Rectangle(bounds)

    override fun getScreenInfo(browser: CefBrowser?, screenInfo: CefScreenInfo): Boolean {
        screenInfo.Set(1.0, 24, 8, false, Rectangle(bounds), Rectangle(bounds))
        return true
    }

    override fun getScreenPoint(browser: CefBrowser?, viewPoint: Point) = Point(viewPoint)
}

/** Only for what's shown while the web engine starts: the page itself isn't on screen, see [UnseenPage]. */
internal actual val HiddenPageModifier: Modifier = Modifier.size(1.dp).alpha(0f)

/** Asked from Chromium's developer tools: JCEF's own cookie manager leaves partitioned cookies out. */
internal actual suspend fun pageCookies(state: WebViewState, url: String): Map<String, String> {
    val browser: KCEFBrowser = state.nativeWebView
    val params = buildJsonObject { putJsonArray("urls") { add(url) } }
    val answer = browser.devToolsClient.executeDevToolsMethod("Network.getCookies", params.toString()).await()
    return Json.parseToJsonElement(answer).jsonObject["cookies"]?.jsonArray.orEmpty().map { it.jsonObject }
        .associate { it.getValue("name").jsonPrimitive.content to it.getValue("value").jsonPrimitive.content }
}
