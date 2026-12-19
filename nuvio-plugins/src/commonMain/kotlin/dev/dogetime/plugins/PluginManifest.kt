package dev.dogetime.plugins

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** A repository's `manifest.json`, reduced to what dogetime uses. */
internal data class ParsedManifest(
    val name: String,
    val version: String?,
    val description: String?,
    val scrapers: List<ManifestScraper>,
)

internal data class ManifestScraper(
    val id: String,
    val name: String,
    val version: String,
    val description: String?,
    /** Where the code is: relative to the manifest, or a full URL. */
    val filename: String,
    val supportedTypes: List<String>,
    /** The manifest lists "series"; Nuvio then calls the plugin with that word for TV shows. */
    val saysSeries: Boolean,
    val enabled: Boolean,
    val logo: String?,
    val formats: List<String>,
    val contentLanguage: List<String>,
    val supportedPlatforms: List<String>,
    val disabledPlatforms: List<String>,
    val kind: String = KIND_NUVIO,
    /** Hayase option defaults, as a JSON object. */
    val options: String? = null,
) {
    /** Whether the manifest allows running it on [platform] ("android", "desktop"…). */
    fun runsOn(platform: String): Boolean {
        val p = platform.lowercase()
        if (supportedPlatforms.isNotEmpty() && supportedPlatforms.none { it.equals(p, ignoreCase = true) }) return false
        return disabledPlatforms.none { it.equals(p, ignoreCase = true) }
    }
}

/**
 * Reads a Nuvio repository manifest. Accepts the usual object (`{name, version, scrapers: […]}`)
 * and a bare array of scrapers, which some repositories (and Nuvio's own template) use.
 * A Hayase extension manifest (an array of `{id, name, type, code…}`) is read too: its torrent
 * extensions become [KIND_HAYASE] scrapers; its NZB and URL extensions are left out.
 * [fallbackName] names a repository whose manifest has no name.
 */
internal fun parseManifest(text: String, fallbackName: String): ParsedManifest {
    val root = try {
        Json.parseToJsonElement(text)
    } catch (e: Exception) {
        throw PluginException("That link isn't a plugin manifest (it isn't JSON).", e)
    }
    val (meta, list) = when (root) {
        is JsonObject -> root to (root["scrapers"] as? JsonArray ?: root["providers"] as? JsonArray ?: JsonArray(emptyList()))
        is JsonArray -> null to root
        else -> throw PluginException("That link isn't a plugin manifest.")
    }
    val scrapers = list.mapNotNull { (it as? JsonObject)?.toScraper() }
    if (scrapers.isEmpty()) throw PluginException("That manifest doesn't list any plugins.")
    return ParsedManifest(
        name = meta?.string("name") ?: fallbackName,
        version = meta?.string("version"),
        description = meta?.string("description"),
        scrapers = scrapers,
    )
}

private fun JsonObject.toScraper(): ManifestScraper? {
    val id = string("id") ?: return null
    if (string("filename") == null && string("file") == null && string("code") != null) return toHayaseScraper(id)
    val filename = string("filename") ?: string("file") ?: return null
    val rawTypes = strings("supportedTypes").map { it.lowercase() }
    return ManifestScraper(
        id = id,
        name = string("name") ?: id,
        version = string("version") ?: "0",
        description = string("description"),
        filename = filename,
        supportedTypes = rawTypes.map(::normalizeType).distinct().ifEmpty { listOf(TYPE_MOVIE, TYPE_TV) },
        saysSeries = "series" in rawTypes,
        enabled = (this["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
        logo = string("logo"),
        formats = strings("formats").ifEmpty { strings("supportedFormats") },
        contentLanguage = strings("contentLanguage"),
        supportedPlatforms = strings("supportedPlatforms"),
        disabledPlatforms = strings("disabledPlatforms"),
    )
}

/** A Hayase extension: `code` is where its ES module is; only `torrent` extensions are kept. */
private fun JsonObject.toHayaseScraper(id: String): ManifestScraper? {
    if ((string("type") ?: "torrent").lowercase() != "torrent") return null
    val defaults = (this["options"] as? JsonObject)?.let { options ->
        JsonObject(options.mapNotNull { (key, spec) -> (spec as? JsonObject)?.get("default")?.let { key to it } }.toMap())
    }
    return ManifestScraper(
        id = id,
        name = string("name") ?: id,
        version = string("version") ?: "0",
        description = string("description"),
        filename = string("code")!!,
        supportedTypes = listOf(TYPE_MOVIE, TYPE_TV),
        saysSeries = false,
        enabled = (this["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
        logo = string("icon"),
        formats = listOf("torrent"),
        contentLanguage = strings("languages"),
        supportedPlatforms = emptyList(),
        disabledPlatforms = emptyList(),
        kind = KIND_HAYASE,
        options = defaults?.takeIf { it.isNotEmpty() }?.toString(),
    )
}

/** Where a scraper's code is, for a manifest read from [manifestUrl]. */
internal fun codeUrl(manifestUrl: String, filename: String): String {
    if (filename.startsWith("http://") || filename.startsWith("https://")) return filename
    val base = manifestUrl.substringBefore('?').substringBefore('#').substringBeforeLast('/')
    return "$base/${filename.removePrefix("./").trimStart('/')}"
}

/** Makes a pasted link into the manifest's URL: adds `/manifest.json` to a bare folder link. */
internal fun manifestUrlFrom(input: String): String {
    var url = input.trim()
    if (url.isEmpty()) throw PluginException("Paste the repository's link.")
    if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
    val path = url.substringBefore('?')
    if (!path.endsWith(".json")) url = path.trimEnd('/') + "/manifest.json"
    return url
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.strings(key: String): List<String> = when (val v: JsonElement? = this[key]) {
    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
    is JsonPrimitive -> listOfNotNull(v.contentOrNull?.trim()?.takeIf(String::isNotEmpty))
    else -> emptyList()
}
