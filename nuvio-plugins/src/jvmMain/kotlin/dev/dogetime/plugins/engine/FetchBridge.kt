package dev.dogetime.plugins.engine

import dev.dogetime.plugins.SiteChecks
import dev.dogetime.plugins.SiteClearance
import dev.dogetime.plugins.with
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.charset
import io.ktor.http.contentType
import io.ktor.http.hostWithPort
import io.ktor.http.takeFrom
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.TextContent
import io.ktor.http.ContentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Base64

/**
 * `fetch` for plugins, through the app's HTTP client. Redirects are followed here, one hop at a time,
 * so every hop can be checked: plugins may not reach this device, the local network, or anything
 * that isn't http(s).
 */
internal class FetchBridge(
    private val client: HttpClient,
    private val siteChecks: SiteChecks? = null,
    private val clock: PausableClock = PausableClock(),
    /** The key of the plugin it's for. */
    private val plugin: String? = null,
) {

    /** Bodies kept for `arrayBuffer()`, which asks for them by id. Lives as long as one plugin run. */
    private val bodies = mutableListOf<ByteArray>()

    fun body(id: Int): String = Base64.getEncoder().encodeToString(synchronized(bodies) { bodies.getOrNull(id) } ?: ByteArray(0))

    suspend fun fetch(
        url: String,
        method: String,
        headersJson: String,
        bodyKind: String,
        body: String,
        redirect: String,
    ): String = try {
        perform(url, method, parseHeaders(headersJson), bodyKind, body, redirect == "follow")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        buildJsonObject { put("error", e.message ?: e::class.simpleName ?: "error") }.toString()
    }

    private suspend fun perform(
        startUrl: String,
        startMethod: String,
        headers: Map<String, String>,
        bodyKind: String,
        body: String,
        follow: Boolean,
    ): String {
        var url = startUrl
        var method = startMethod
        var sendBody = bodyKind != "none"
        var redirected = false
        repeat(MAX_REDIRECTS + 1) {
            checkAllowed(url)
            val response = sendPastCheck(url, method, headers, bodyKind.takeIf { sendBody }, body)
            val location = response.headers[HttpHeaders.Location]
            if (follow && response.status.value in 300..399 && location != null) {
                url = Url(url).let { base -> io.ktor.http.URLBuilder(base).takeFrom(location).buildString() }
                if (response.status.value == 303 || ((response.status.value == 301 || response.status.value == 302) && method == "POST")) {
                    method = "GET"
                    sendBody = false
                }
                redirected = true
                return@repeat
            }
            return toJson(response, url, redirected)
        }
        throw IllegalStateException("too many redirects")
    }

    /** Sends the request, and once more if the site answered with a check that the user then passed. */
    private suspend fun sendPastCheck(url: String, method: String, headers: Map<String, String>, bodyKind: String?, body: String): HttpResponse {
        val known = siteChecks?.clearanceFor(url)
        val response = send(url, method, headers, known, bodyKind, body)
        if (siteChecks == null || !response.isCloudflareCheck()) return response
        val page = if (method == "GET") url else pageBehind(url, headers)
        val clearance = clock.paused { siteChecks.pass(page, refused = known, plugin) } ?: return response
        val second = send(url, method, headers, clearance, bodyKind, body)
        if (second.isCloudflareCheck()) siteChecks.didNotHelp(url, clearance)
        return second
    }

    /** A page a browser can open to meet the same check as a POST to [url]: the one it's sent from, else the home page. */
    private fun pageBehind(url: String, headers: Map<String, String>): String {
        val target = Url(url)
        val referer = headers.entries.firstOrNull { it.key.equals(HttpHeaders.Referrer, ignoreCase = true) }?.value
        return referer?.takeIf { runCatching { Url(it) }.getOrNull()?.let { r -> r.host == target.host && r.protocol == target.protocol } == true }
            ?: "${target.protocol.name}://${target.hostWithPort}/"
    }

    private suspend fun send(
        url: String,
        method: String,
        pluginHeaders: Map<String, String>,
        clearance: SiteClearance?,
        bodyKind: String?,
        body: String,
    ): HttpResponse {
        val headers = clearance?.let { pluginHeaders.with(it) } ?: pluginHeaders
        return client.request {
            this.url.takeFrom(url)
            this.method = HttpMethod.parse(method)
            var hasUserAgent = false
            headers.forEach { (name, value) ->
                if (name.equals(HttpHeaders.ContentLength, ignoreCase = true) || name.equals(HttpHeaders.Host, ignoreCase = true)) return@forEach
                if (name.equals(HttpHeaders.ContentType, ignoreCase = true) && bodyKind != null) return@forEach
                if (name.equals(HttpHeaders.UserAgent, ignoreCase = true)) hasUserAgent = true
                header(name, value)
            }
            if (!hasUserAgent) header(HttpHeaders.UserAgent, DEFAULT_USER_AGENT)
            if (bodyKind != null) {
                val type = headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, ignoreCase = true) }?.value
                    ?.let { runCatching { ContentType.parse(it) }.getOrNull() }
                setBody(
                    when (bodyKind) {
                        "base64" -> ByteArrayContent(Base64.getDecoder().decode(body), type ?: ContentType.Application.OctetStream)
                        else -> TextContent(body, type ?: ContentType.Text.Plain.withParameter("charset", "UTF-8"))
                    },
                )
            }
        }
    }

    /**
     * Whether this is Cloudflare's check rather than the site's answer. Its "you have been blocked"
     * pages don't count: there's nothing to pass on those.
     */
    private suspend fun HttpResponse.isCloudflareCheck(): Boolean {
        if (headers["cf-mitigated"].equals("challenge", ignoreCase = true)) return true
        if (status.value != 403 && status.value != 503) return false
        if (headers[HttpHeaders.Server]?.startsWith("cloudflare", ignoreCase = true) != true) return false
        return "_cf_chl_opt" in String(bodyAsBytes(), Charsets.UTF_8)
    }

    private suspend fun toJson(response: HttpResponse, url: String, redirected: Boolean): String {
        val bytes = response.bodyAsBytes()
        // Several fetches can finish at once (Promise.all), on different threads.
        val id = synchronized(bodies) { bodies += bytes; bodies.size - 1 }
        val charset = response.contentType()?.charset() ?: Charsets.UTF_8
        return buildJsonObject {
            put("id", id)
            put("status", response.status.value)
            put("statusText", response.status.description)
            put("url", url)
            put("redirected", redirected)
            put("body", String(bytes, charset))
            put(
                "headers",
                JsonObject(
                    response.headers.names().associate { name ->
                        name.lowercase() to JsonPrimitive(response.headers.getAll(name).orEmpty().joinToString(", "))
                    },
                ),
            )
        }.toString()
    }

    private suspend fun checkAllowed(url: String) {
        val parsed = Url(url)
        val scheme = parsed.protocol.name
        require(scheme == "http" || scheme == "https") { "only http(s) links are allowed" }
        val host = parsed.host
        require(host.isNotBlank()) { "the link has no host" }
        val addresses = withContext(Dispatchers.IO) {
            try {
                InetAddress.getAllByName(host).toList()
            } catch (_: Exception) {
                emptyList() // Unknown host: let the request fail with its own error.
            }
        }
        require(addresses.none(::isPrivate)) { "plugins can't reach this device or the local network" }
    }

    private fun isPrivate(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isAnyLocalAddress) return true
        val b = address.address
        return when (address) {
            is Inet6Address -> (b[0].toInt() and 0xfe) == 0xfc // fc00::/7, unique local
            else -> (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64 // 100.64.0.0/10 (CGNAT, Tailscale)
        }
    }

    private fun parseHeaders(text: String): Map<String, String> = runCatching {
        (json.parseToJsonElement(text) as JsonObject).mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    companion object {
        /** The client plugins fetch with: no automatic redirects (done by hand) and no exception on 4xx/5xx. */
        fun clientFrom(http: HttpClient): HttpClient = http.config {
            followRedirects = false
            expectSuccess = false
        }

        private const val MAX_REDIRECTS = 10
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
