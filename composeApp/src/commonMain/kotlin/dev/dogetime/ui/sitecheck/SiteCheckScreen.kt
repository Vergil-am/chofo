package dev.dogetime.ui.sitecheck

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.multiplatform.webview.web.WebViewNavigator
import com.multiplatform.webview.web.WebViewState
import com.multiplatform.webview.web.rememberWebViewNavigator
import com.multiplatform.webview.web.rememberWebViewState
import dev.dogetime.core.PlatformBackHandler
import dev.dogetime.core.WebEngineGate
import dev.dogetime.plugins.SiteCheckAnswer
import dev.dogetime.plugins.SiteClearance
import dev.dogetime.ui.components.ChoicePill
import io.ktor.http.Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private const val POLL_MS = 500L
private const val COOKIES_TIMEOUT_MS = 3_000L

/**
 * A site's "are you human" page over the whole app, for the user to pass. It closes by itself once
 * the site lets them in, and answers [request] with the cookies the page was given.
 */
@Composable
fun SiteCheckScreen(request: SiteCheckPrompt.Request, modifier: Modifier = Modifier) {
    val skip = { request.answer(SiteCheckAnswer.Skipped()) }
    PlatformBackHandler(enabled = true) { skip() }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${hostOf(request.url)} wants to check you're human", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Complete the check below. This closes by itself, then the site's streams load.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChoicePill("Not now", selected = false, onClick = { skip() })
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                WebEngineGate { CheckPage(request) }
            }
        }
    }
}

/**
 * The checks tried out of sight. Goes under the app's own content: on Android the pages are full size,
 * only not drawn.
 */
@Composable
fun BackgroundSiteChecks(prompt: SiteCheckPrompt) {
    val requests by prompt.unseen.collectAsState()
    requests.forEach { request ->
        key(request) {
            Box(HiddenPageModifier) { WebEngineGate { CheckPage(request, hidden = true) } }
        }
    }
}

@Composable
private fun CheckPage(request: SiteCheckPrompt.Request, hidden: Boolean = false) {
    val state = rememberWebViewState(request.url)
    val navigator = rememberWebViewNavigator()
    state.webSettings.apply {
        isJavaScriptEnabled = true
        androidWebSettings.domStorageEnabled = true
        desktopWebSettings.disablePopupWindows = true
    }
    PlainWebView(state, navigator, hidden, Modifier.fillMaxSize())

    LaunchedEffect(request) {
        while (true) {
            delay(POLL_MS)
            val page = navigator.pageStatus() ?: continue
            if (page.isPastCheck) {
                val cookies = withTimeoutOrNull(COOKIES_TIMEOUT_MS) { pageCookies(state, request.url) } ?: continue
                request.answer(SiteCheckAnswer.Passed(SiteClearance(cookies, page.userAgent)))
                break
            }
        }
    }
}

private suspend fun WebViewNavigator.pageStatus(): PageStatus? = withTimeoutOrNull(2_000) {
    val result = CompletableDeferred<String>()
    evaluateJavaScript(PAGE_STATUS_JS) { result.complete(it) }
    parsePageStatus(result.await())
}

internal class PageStatus(val isPastCheck: Boolean, val userAgent: String)

/** Reads [PAGE_STATUS_JS]'s answer, which Android gives as a quoted JSON string. */
internal fun parsePageStatus(raw: String): PageStatus? {
    val text = raw.trim().removeSurrounding("\"")
    val userAgent = text.substringAfter('|', "").trim()
    if (userAgent.isEmpty()) return null
    return PageStatus(isPastCheck = text.substringBefore('|') == "open", userAgent = userAgent)
}

/** "open" on a loaded page of the site, "check" on Cloudflare's or before one is loaded; then the user agent. */
internal const val PAGE_STATUS_JS =
    "((document.readyState === 'complete' && location.protocol.indexOf('http') === 0 && " +
        "typeof window._cf_chl_opt === 'undefined' && " +
        "!document.querySelector('script[src*=\"/orchestrate/\"], #challenge-error-text')) ? 'open' : 'check') + '|' + navigator.userAgent"

private fun hostOf(url: String): String = runCatching { Url(url).host.removePrefix("www.") }.getOrDefault("The site")

/** A web view with nothing added to the page, unlike the player's. A [hidden] one takes no focus or touches. */
@Composable
internal expect fun PlainWebView(state: WebViewState, navigator: WebViewNavigator, hidden: Boolean, modifier: Modifier)

/** Keeps a page running without being seen. */
internal expect val HiddenPageModifier: Modifier

/**
 * Every cookie the page sends to [url], by name. Cloudflare's are "partitioned" (kept apart per
 * site), which plain cookie readers can leave out.
 */
internal expect suspend fun pageCookies(state: WebViewState, url: String): Map<String, String>
