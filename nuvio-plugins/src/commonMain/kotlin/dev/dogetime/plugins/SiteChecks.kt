package dev.dogetime.plugins

import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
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

    /** Not passed. The site isn't asked about again for a while, unless it wasn't really tried ([askAgain]). */
    data class Skipped(val askAgain: Boolean = false) : SiteCheckAnswer
}

/** Gets past the check at [url] if it can without bothering the user. Those it can't are in [SiteChecks.blocked]. */
fun interface SiteCheckPrompter {
    suspend fun ask(url: String): SiteCheckAnswer
}

/**
 * A site whose check needs the user. [url] is a page to pass it on; [metAt] is when a plugin last ran into it.
 * [plugins] are the keys of those that did.
 */
data class BlockedSite(val site: String, val url: String, val metAt: Long, val plugins: Set<String> = emptySet())

/**
 * Cloudflare's "are you human" pages, met by plugins. A web view opens the page: many let a real browser
 * through by themselves, and for the others the site is listed in [blocked], for the user to unlock when they
 * want to. That web view's cookies and user agent then go with every plugin request to the site, until the
 * site asks again. Each site is tried once, however many plugins are waiting for it.
 */
class SiteChecks(
    private val storage: PluginStorage,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val prompter: SiteCheckPrompter,
) {
    /** By site: the host, without `www.`. Null until read from [storage]. */
    private val clearances = MutableStateFlow<Map<String, SiteClearance>?>(null)
    private val lock = Mutex()

    /** One per site, held while it's asked about. */
    private val asking = mutableMapOf<String, Mutex>() // guarded by [lock]

    /** Sites not to ask about again until a time, after a skip or a check that didn't help. */
    private val quietUntil = mutableMapOf<String, Long>() // guarded by [lock]

    private val _blocked = MutableStateFlow<Map<String, BlockedSite>>(emptyMap())

    /** The sites only the user can get past the check of. */
    val blocked: Flow<List<BlockedSite>> = _blocked.map { it.values.toList() }

    /** The sites whose check was passed. */
    val unlocked: Flow<Set<String>> = flow {
        load()
        emitAll(clearances.map { it.orEmpty().keys })
    }

    /** How many checks were met, to tell the time they take from a plugin's own. */
    var timesAsked = 0
        private set

    /** What's kept for the site of [url], if anything. */
    suspend fun clearanceFor(url: String): SiteClearance? {
        load()
        return find(url)?.value
    }

    /**
     * Gets past the check at [url]. [refused] is what the refused request was sent with, by [plugin] (its key).
     * Null when there's nothing new to try the request with.
     */
    suspend fun pass(url: String, refused: SiteClearance?, plugin: String? = null): SiteClearance? {
        val site = siteOf(url) ?: return null
        load()
        return lock.withLock { asking.getOrPut(site) { Mutex() } }.withLock {
            // Another request to the same site may have been waiting with this one.
            find(url)?.value?.takeIf { it != refused }?.let { return@withLock it }
            val isQuiet = lock.withLock { ((quietUntil[site] ?: 0L) > now()).also { if (!it) timesAsked++ } }
            if (isQuiet) {
                _blocked.update { all -> all[site]?.let { all + (site to it.copy(metAt = now(), plugins = it.plugins + setOfNotNull(plugin))) } ?: all }
                return@withLock null
            }
            when (val answer = prompter.ask(url)) {
                is SiteCheckAnswer.Passed -> answer.clearance.also { accept(url, it) }
                is SiteCheckAnswer.Skipped -> {
                    if (!answer.askAgain) lock.withLock { quietUntil[site] = now() + QUIET_MS }
                    _blocked.update { it + (site to BlockedSite(site, url, now(), it[site]?.plugins.orEmpty() + setOfNotNull(plugin))) }
                    null
                }
            }
        }
    }

    /** The check at [url] was passed, with [clearance]. */
    suspend fun accept(url: String, clearance: SiteClearance) {
        val site = siteOf(url) ?: return
        load()
        lock.withLock { quietUntil.remove(site) }
        save(site, clearance)
        _blocked.update { it - site }
    }

    /** The site still refuses requests sent with [clearance], so asking again wouldn't help for now, nor would the user. */
    suspend fun didNotHelp(url: String, clearance: SiteClearance) {
        val site = siteOf(url) ?: return
        lock.withLock { quietUntil[site] = now() + QUIET_MS }
        _blocked.update { it - site }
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
