package dev.dogetime.plugins

import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/** What a browser has once its user got past a site's check: the site ties the cookies to the user agent. */
@Serializable
data class SiteClearance(val cookies: Map<String, String>, val userAgent: String)

sealed interface SiteCheckAnswer {
    data class Passed(val clearance: SiteClearance) : SiteCheckAnswer

    /** The user doesn't want to do this one, or any for now ([all]). */
    data class Skipped(val all: Boolean = false) : SiteCheckAnswer
}

/** Opens [url] in a web view for the user, and answers once they're past its check or give up. */
fun interface SiteCheckPrompter {
    suspend fun ask(url: String): SiteCheckAnswer
}

/**
 * Cloudflare's "are you human" pages, met by plugins. The user passes one in a web view, and that
 * web view's cookies and user agent then go with every plugin request to the site, until the site
 * asks again. One page is shown at a time, however many plugins are waiting.
 */
class SiteChecks(
    private val storage: PluginStorage,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val prompter: SiteCheckPrompter,
) {
    /** By site: the host, without `www.`. Null until read from [storage]. */
    private val clearances = MutableStateFlow<Map<String, SiteClearance>?>(null)
    private val asking = Mutex()

    /** Sites not to ask about again until a time, after a skip or a check that didn't help. */
    private val quietUntil = mutableMapOf<String, Long>() // guarded by [asking]

    /** How many times the user was asked, to tell their time from a plugin's own. */
    var timesAsked = 0
        private set

    /** What's kept for the site of [url], if anything. */
    suspend fun clearanceFor(url: String): SiteClearance? {
        load()
        return find(url)?.value
    }

    /**
     * Gets the user past the check at [url]. [refused] is what the refused request was sent with.
     * Null when there's nothing new to try the request with.
     */
    suspend fun pass(url: String, refused: SiteClearance?): SiteClearance? {
        val site = siteOf(url) ?: return null
        load()
        return asking.withLock {
            // Another request to the same site may have been waiting with this one.
            find(url)?.value?.takeIf { it != refused }?.let { return@withLock it }
            val time = now()
            if (listOf(site, ALL_SITES).any { (quietUntil[it] ?: 0L) > time }) return@withLock null
            timesAsked++
            when (val answer = prompter.ask(url)) {
                is SiteCheckAnswer.Passed -> answer.clearance.also { save(site, it) }
                is SiteCheckAnswer.Skipped -> {
                    quietUntil[if (answer.all) ALL_SITES else site] = now() + QUIET_MS
                    null
                }
            }
        }
    }

    /** The site still refuses requests sent with [clearance], so asking again wouldn't help for now. */
    suspend fun didNotHelp(url: String, clearance: SiteClearance) {
        val site = siteOf(url) ?: return
        asking.withLock { quietUntil[site] = now() + QUIET_MS }
        val entry = find(url)?.takeIf { it.value == clearance } ?: return
        save(entry.key, null)
    }

    /** [headers] for [url], with its site's clearance if there is one. */
    fun headersFor(url: String, headers: Map<String, String>): Map<String, String> =
        find(url)?.value?.let { headers.with(it) } ?: headers

    private fun find(url: String): Map.Entry<String, SiteClearance>? {
        val host = siteOf(url) ?: return null
        return clearances.value.orEmpty().entries
            .filter { host == it.key || host.endsWith("." + it.key) }
            .maxByOrNull { it.key.length }
    }

    private suspend fun load() {
        if (clearances.value != null) return
        val saved = storage.read(STORAGE_KEY)
            ?.let { runCatching { json.decodeFromString<Map<String, SiteClearance>>(it) }.getOrNull() }
        clearances.compareAndSet(null, saved.orEmpty())
    }

    private suspend fun save(site: String, clearance: SiteClearance?) {
        clearances.update { all ->
            val others = all.orEmpty() - site
            if (clearance == null) others else (others + (site to clearance)).entries.toList().takeLast(MAX_SITES).associate { it.toPair() }
        }
        storage.write(STORAGE_KEY, json.encodeToString(clearances.value.orEmpty()))
    }

    companion object {
        private const val STORAGE_KEY = "nuvio_plugins_site_checks"
        private const val ALL_SITES = "*"
        private const val QUIET_MS = 30 * 60_000L
        private const val MAX_SITES = 50
        private val json = Json { ignoreUnknownKeys = true }

        /** Null for anything but https: the cookies are only for secure connections. */
        private fun siteOf(url: String): String? {
            val parsed = runCatching { Url(url) }.getOrNull() ?: return null
            if (parsed.protocol.name != "https") return null
            return parsed.host.lowercase().removePrefix("www.").takeIf { it.isNotEmpty() }
        }
    }
}

/**
 * These headers as the browser that passed the check would send them: its user agent, and its
 * cookies. A cookie the plugin set itself is kept, except Cloudflare's own.
 */
internal fun Map<String, String>.with(clearance: SiteClearance): Map<String, String> {
    val own = entries.firstOrNull { it.key.equals(HttpHeaders.Cookie, ignoreCase = true) }?.value.orEmpty()
        .split(';').mapNotNull { pair ->
            val name = pair.substringBefore('=').trim()
            if (name.isEmpty() || '=' !in pair) null else name to pair.substringAfter('=').trim()
        }.toMap()
    val cookies = clearance.cookies + own.filterKeys { it !in clearance.cookies || !it.isCloudflareCookie() }
    val kept = filterKeys { name ->
        !name.equals(HttpHeaders.Cookie, ignoreCase = true) &&
            !name.equals(HttpHeaders.UserAgent, ignoreCase = true) &&
            // They name the browser too, and would contradict the user agent.
            !name.startsWith("sec-ch-ua", ignoreCase = true)
    }
    return kept + (HttpHeaders.UserAgent to clearance.userAgent) +
        if (cookies.isEmpty()) emptyMap() else mapOf(HttpHeaders.Cookie to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
}

private fun String.isCloudflareCookie() = startsWith("cf_") || startsWith("__cf")
