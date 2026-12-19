import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.followRedirects
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Bridge between the QuickJS scraper and Ktor.
 *
 * Contract used by the witanime-scraper.js / anime4up-scraper.js:
 *   __http(reqJson) -> resJson
 *
 * reqJson  : {"url","method","headers","body","redirect"?}
 * resJson  : {"status","body","final_url","headers"}
 *
 * Cookies are handled by Ktor's HttpCookies plugin; do NOT also send a
 * "cookie" header from JS when this client is used.
 */
class WitanimeHttpBridge(private val client: HttpClient) {

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun request(reqJson: String): String {
        val req = json.parseToJsonElement(reqJson).jsonObject
        val url = req["url"]!!.jsonPrimitive.content
        val method = HttpMethod.parse(req["method"]?.jsonPrimitive?.contentOrNull ?: "GET")
        val body = req["body"]?.jsonPrimitive?.contentOrNull
        val headers = req["headers"]?.jsonObject
        val redirect = req["redirect"]?.jsonPrimitive?.contentOrNull

        val response = client.request(url) {
            this.method = method
            if (redirect == "manual") followRedirects = false
            headers?.forEach { (name, value) ->
                value.jsonPrimitive.contentOrNull?.let { header(name, it) }
            }
            if (body != null) setBody(body)
        }

        val text = response.bodyAsText()
        return buildJsonObject {
            put("status", response.status.value)
            put("final_url", response.request.url.toString())
            put("body", text)
            put("headers", buildJsonObject {
                response.headers.entries().forEach { (name, values) ->
                    put(name.lowercase(), buildJsonArray { values.forEach { add(it) } })
                }
            })
        }.toString()
    }
}

/** HttpClient with redirects + in-memory cookies (needed for the CSRF/session dance). */
fun witanimeHttpClient(engineClient: HttpClient): HttpClient = engineClient.config {
    expectSuccess = false
    followRedirects = true
    install(HttpCookies) {
        storage = AcceptAllCookiesStorage()
    }
}

/*
 * Wiring with quickjs-kt (io.github.dokar3:quickjs-kt):
 *
 *   suspend fun scrapeEpisode(
 *       quickJsCode: String,
 *       watchUrl: String,
 *       bridge: WitanimeHttpBridge,
 *   ): String = quickJs {
 *       asyncFunction<String, String>("__http") { bridge.request(it) }
 *       evaluate<Unit>(quickJsCode, filename = "witanime-scraper.js")
 *       evaluate<String>(
 *           "JSON.stringify(await Witanime.scrapeUrl(${Json.encodeToString(watchUrl)}))"
 *       )
 *   }
 *
 * quickjs-kt supports top-level await, so the call above returns the JSON string.
 *
 * If your app has a logged-in WebView and its cookies live in Android's
 * CookieManager, seed the bridge instead of the JS header:
 *
 *   CookieManager.getInstance().getCookie("https://witanime.site")
 *       .orEmpty()
 *       .split("; ")
 *       .forEach { pair ->
 *           val i = pair.indexOf('=')
 *           if (i > 0) client.cookieStorage.addCookie(
 *               "https://witanime.site",
 *               Cookie(pair.substring(0, i), pair.substring(i + 1))
 *           )
 *       }
 *
 * (Or pass { cookieHeader: "<raw cookie>" } to scrapeUrl and set
 * { manageCookies: false } in the JS options.)
 *
 * ---------------------------------------------------------------------------
 * Playback user-agent
 *
 * anime4up-scraper.js sends Anime4up.USER_AGENT (an Android Chrome UA) by
 * default. mixdrop/mxcontent signs its direct MP4 URLs to that UA, so the media
 * player must send the SAME user-agent or the CDN returns 403:
 *
 *   val ua = Anime4up.USER_AGENT            // exported by the JS bundle
 *
 *   // Media3/ExoPlayer
 *   val dataSource = DefaultHttpDataSource.Factory().setUserAgent(ua)
 *   val hls = HlsMediaSource.Factory(dataSource)
 *       .createMediaSource(MediaItem.fromUri(hlsUrl))
 *
 * Set the Ktor engine's UA to the same value if you also use it for media, or
 * read `user_agent` from resolveMegamax()'s `best` object.
 *
 * The HLS URLs from anime4up1/2/3 have no .m3u8 suffix, so always build an
 * HlsMediaSource rather than letting ExoPlayer infer the type.
 */
