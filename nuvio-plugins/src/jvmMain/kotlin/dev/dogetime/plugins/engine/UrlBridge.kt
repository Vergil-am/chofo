package dev.dogetime.plugins.engine

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI

/** Splits a URL into the parts the shim's `URL` class exposes. Answers `{"error": …}` for an invalid one. */
internal fun parseUrl(input: String, base: String): String = try {
    val uri = if (base.isBlank()) URI(input.trim()) else URI(base.trim()).resolve(input.trim())
    require(uri.isAbsolute && uri.host != null) { "not an absolute URL" }
    val scheme = uri.scheme.lowercase()
    val defaultPort = (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)
    val userInfo = uri.rawUserInfo.orEmpty()
    buildJsonObject {
        put("protocol", "$scheme:")
        put("username", userInfo.substringBefore(':'))
        put("password", if (':' in userInfo) userInfo.substringAfter(':') else "")
        put("hostname", uri.host.lowercase())
        put("port", if (uri.port < 0 || defaultPort) "" else uri.port.toString())
        put("pathname", uri.rawPath.ifEmpty { "/" })
        put("search", uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "")
        put("hash", uri.rawFragment?.takeIf { it.isNotEmpty() }?.let { "#$it" } ?: "")
    }.toString()
} catch (e: Exception) {
    buildJsonObject { put("error", e.message ?: "invalid URL") }.toString()
}
