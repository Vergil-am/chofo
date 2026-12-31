package dev.dogetime.plugins

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/** Where the manager keeps its data: a string key-value store. A null value deletes the key. */
interface PluginStorage {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String?)
}

/**
 * The plugin repositories the user added, their plugins, and running them.
 *
 * Loads the saved state when created, then refreshes repositories that are older than
 * [REFRESH_AFTER_MS]. On the very first run (nothing saved yet) it adds [firstRunRepositories]
 * instead, until [chooseDefaults] says otherwise. Defaults that came in a later version ([laterDefaults]) are added once to installs
 * that already exist. All keys it writes start with [STORAGE_PREFIX].
 */
class PluginManager(
    private val http: HttpClient,
    private val storage: PluginStorage,
    private val engine: PluginEngine?,
    scope: CoroutineScope,
    /** The built-in manifest links, in their order; a removed one stays removed (see [restoreDefaults]). */
    val defaultRepositories: List<String> = emptyList(),
    /**
     * The [defaultRepositories] added after the first version: an existing install gets each one
     * once (it never had the first-run defaults' chance at it); removing it afterwards sticks.
     */
    private val laterDefaults: List<String> = emptyList(),
    /** The [defaultRepositories] added without asking on the first run. */
    private val firstRunRepositories: List<String> = defaultRepositories,
) {
    private val _state = MutableStateFlow(PluginsState())
    val state: StateFlow<PluginsState> = _state.asStateFlow()

    /** [state], once the saved state has been read: never the empty placeholder from before that. */
    val loadedState: Flow<PluginsState> = flow {
        loaded.await()
        emitAll(_state)
    }

    /** False where no engine exists (iOS): the settings then say plugins aren't available. */
    val isSupported: Boolean get() = engine != null

    private val loaded = CompletableDeferred<Unit>()
    private val mutex = Mutex()
    private val codeMutex = Mutex()

    /** Held while built-in repositories are added or taken away, so a choice isn't undone by a download that was running. */
    private val defaultsMutex = Mutex()
    private val codeCache = mutableMapOf<String, String>()
    private val animeLookup = AnimeLookup(http)

    init {
        scope.launch {
            var firstRun = false
            try {
                val saved = storage.read(KEY_STATE)
                firstRun = saved == null
                _state.value = saved?.let { runCatching { json.decodeFromString<PluginsState>(it) }.getOrNull() } ?: PluginsState()
            } finally {
                loaded.complete(Unit)
            }
            if (engine == null) return@launch
            // Nothing is saved until a repository is added, so an offline first run tries again next time.
            if (firstRun) {
                defaultsMutex.withLock {
                    // Unless the user chose meanwhile.
                    if (storage.read(KEY_CHOSEN) == null && storage.read(KEY_STATE) == null) addDefaults(firstRunRepositories)
                }
            } else {
                defaultsMutex.withLock {
                    addDefaults(chosen())
                    addLaterDefaults()
                }
                refreshAll(onlyStale = true)
            }
        }
    }

    /**
     * The plugins that should be offered for [type] (`movie` / `tv`): switched on, like their
     * repository and the master switch, in the repositories' order. Hayase extensions only for anime ([isAnime]).
     */
    suspend fun scrapersFor(type: String, isAnime: Boolean = false): List<PluginScraper> {
        loaded.await()
        if (engine == null) return emptyList()
        return _state.value.activeScrapers.filter { it.runsFor(type, isAnime) }
    }

    suspend fun scraper(key: String): PluginScraper? {
        loaded.await()
        return _state.value.scrapers.firstOrNull { it.key == key }
    }

    /**
     * Runs the plugin [scraperKey] for [request]. Throws [PluginException] when it fails.
     * [onStreams] gets the streams it hands over before it's done (see [PluginEngine.getStreams]).
     */
    suspend fun streams(scraperKey: String, request: PluginRequest, onStreams: (List<PluginStream>) -> Unit = {}): List<PluginStream> {
        val engine = engine ?: throw PluginException("Plugins aren't available on this device.")
        val scraper = scraper(scraperKey) ?: throw PluginException("That plugin isn't installed anymore.")
        val code = code(scraper) ?: throw PluginException("${scraper.name}'s code is missing. Refresh its repository.")
        if (scraper.isHayase) {
            // Hayase extensions search by AniList / AniDB ids and titles, which only anime (from Kitsu) has.
            val kitsuId = request.kitsuId ?: return emptyList()
            val query = animeLookup.query(kitsuId, request.type, request.episode)
            return engine.getStreams(scraper, code, request.copy(hayaseQuery = query), onStreams)
        }
        return engine.getStreams(scraper, code, request.copy(type = scraper.mediaTypeFor(request.type)), onStreams)
    }

    /** Reads the manifest at [input] (a manifest link, or the folder it's in) and installs its plugins. */
    suspend fun addRepository(input: String): PluginRepository {
        loaded.await()
        val url = manifestUrlFrom(input)
        if (_state.value.repositories.any { it.manifestUrl == url }) throw PluginException("That repository is already added.")
        return fetchRepository(url)
    }

    /**
     * Adds the [defaultRepositories] that aren't there, one after another so they keep their order
     * (each one's plugins still download in parallel). One that can't be downloaded is skipped quietly.
     */
    suspend fun restoreDefaults() {
        loaded.await()
        defaultsMutex.withLock { addDefaults(defaultRepositories) }
    }

    /**
     * Keeps exactly [urls] of the [defaultRepositories]: the ones missing are added, the others removed. One
     * that can't be downloaded now is tried again at the next launch. Repositories the user added stay.
     */
    suspend fun chooseDefaults(urls: Collection<String>) {
        loaded.await()
        val wanted = defaultRepositories.filter { it in urls }
        // Before waiting for a running download: it's what counts if the app is closed meanwhile.
        storage.write(KEY_CHOSEN, json.encodeToString(wanted))
        defaultsMutex.withLock {
            // All of them were just offered.
            markOffered(laterDefaults)
            // Saved even when nothing is chosen, so the next launch isn't a first run again.
            mutex.withLock { save(_state.value) }
            _state.value.repositories.map { it.manifestUrl }.filter { it in defaultRepositories && it !in wanted }.forEach { removeRepository(it) }
            addDefaults(wanted)
        }
    }

    /** The chosen repositories that aren't installed yet. */
    private suspend fun chosen(): List<String> =
        storage.read(KEY_CHOSEN)?.let { runCatching { json.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty()

    private suspend fun noLongerWaiting(url: String) {
        val waiting = chosen()
        if (url in waiting) storage.write(KEY_CHOSEN, json.encodeToString(waiting - url))
    }

    private suspend fun addDefaults(urls: List<String>) {
        for (url in urls) {
            if (_state.value.repositories.any { it.manifestUrl == url }) {
                noLongerWaiting(url)
                continue
            }
            try {
                fetchRepository(url)
                noLongerWaiting(url)
                if (url in laterDefaults) markOffered(listOf(url))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or gone: left out; restoring or the next first run tries again.
            }
        }
    }

    /** Adds the [laterDefaults] this install hasn't been offered yet; one that fails is tried next launch. */
    private suspend fun addLaterDefaults() {
        val offered = offered()
        for (url in laterDefaults) {
            if (url in offered) continue
            try {
                if (_state.value.repositories.none { it.manifestUrl == url }) fetchRepository(url)
                // Recorded as soon as it's installed, so removing it right away still sticks.
                markOffered(listOf(url))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or gone: tried again next launch.
            }
        }
    }

    private suspend fun offered(): Set<String> =
        storage.read(KEY_OFFERED)?.let { runCatching { json.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty().toSet()

    private suspend fun markOffered(urls: List<String>) {
        val before = offered()
        if (before.containsAll(urls)) return
        storage.write(KEY_OFFERED, json.encodeToString((before + urls).toList()))
    }

    suspend fun removeRepository(manifestUrl: String) = mutex.withLock {
        val s = _state.value
        val gone = s.scrapers.filter { it.repositoryUrl == manifestUrl }
        gone.forEach { deleteCode(it.key) }
        save(s.copy(repositories = s.repositories.filterNot { it.manifestUrl == manifestUrl }, scrapers = s.scrapers - gone.toSet()))
    }

    /** Reads [manifestUrl] again and updates its plugins, keeping what the user switched on or off. */
    suspend fun refresh(manifestUrl: String): PluginRepository = fetchRepository(manifestUrl)

    /** Refreshes every repository, or only those not read for [REFRESH_AFTER_MS]. Failures are kept quiet. */
    suspend fun refreshAll(onlyStale: Boolean = false) {
        loaded.await()
        val now = Clock.System.now().toEpochMilliseconds()
        val due = _state.value.repositories.filter { !onlyStale || now - it.updatedAt >= REFRESH_AFTER_MS }
        coroutineScope {
            due.map { repo ->
                async {
                    try {
                        fetchRepository(repo.manifestUrl)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun setEnabled(enabled: Boolean) = mutex.withLock { save(_state.value.copy(enabled = enabled)) }

    /** Switches all of a repository's plugins on or off at once, keeping each one's own switch. */
    suspend fun setRepositoryEnabled(manifestUrl: String, enabled: Boolean) = mutex.withLock {
        val s = _state.value
        save(s.copy(repositories = s.repositories.map { if (it.manifestUrl == manifestUrl) it.copy(enabled = enabled) else it }))
    }

    /** Moves a repository [by] places down the list (up when negative), stopping at either end. */
    suspend fun moveRepository(manifestUrl: String, by: Int) = mutex.withLock {
        val s = _state.value
        val from = s.repositories.indexOfFirst { it.manifestUrl == manifestUrl }
        if (from < 0) return@withLock
        val to = (from + by).coerceIn(s.repositories.indices)
        if (to != from) save(s.copy(repositories = s.repositories.toMutableList().apply { add(to, removeAt(from)) }))
    }

    suspend fun setScraperEnabled(key: String, enabled: Boolean) = mutex.withLock {
        val s = _state.value
        save(s.copy(scrapers = s.scrapers.map { if (it.key == key) it.copy(enabled = enabled && it.manifestEnabled) else it }))
    }

    /**
     * Reads [manifestUrl] and installs or updates its plugins. Each plugin downloads on its own: one
     * that fails is skipped (or, on a refresh, keeps the version it had) and named in
     * [PluginRepository.failedPlugins]. Fails only when the manifest can't be read, or when not one
     * plugin could be downloaded and none was installed before.
     */
    private suspend fun fetchRepository(manifestUrl: String): PluginRepository {
        val manifest = parseManifest(download(manifestUrl, "the repository"), fallbackName = hostOf(manifestUrl))
        val wanted = manifest.scrapers.filter { it.runsOn(currentPlatform) }
        // Download every plugin before changing anything, so a failed refresh keeps the old versions.
        val downloads = coroutineScope {
            wanted.map { s ->
                async {
                    val code = try {
                        download(codeUrl(manifestUrl, s.filename), s.name)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    s to code
                }
            }.awaitAll()
        }
        val failed = downloads.filter { it.second == null }.map { it.first.name }
        val repo = PluginRepository(
            manifestUrl = manifestUrl,
            name = manifest.name,
            version = manifest.version,
            description = manifest.description,
            updatedAt = Clock.System.now().toEpochMilliseconds(),
            failedPlugins = failed,
        )
        mutex.withLock {
            val s = _state.value
            val previous = s.scrapers.filter { it.repositoryUrl == manifestUrl }.associateBy { it.key }
            val scrapers = downloads.mapNotNull { (m, code) ->
                val key = "$manifestUrl#${m.id}"
                val before = previous[key]
                if (code == null) return@mapNotNull before // Not downloaded: keep the installed version, if any.
                writeCode(key, code)
                PluginScraper(
                    key = key,
                    repositoryUrl = manifestUrl,
                    id = m.id,
                    name = m.name,
                    version = m.version,
                    description = m.description,
                    logo = m.logo,
                    supportedTypes = m.supportedTypes,
                    formats = m.formats,
                    contentLanguage = m.contentLanguage,
                    enabled = m.enabled && (before?.enabled ?: true),
                    manifestEnabled = m.enabled,
                    saysSeries = m.saysSeries,
                    kind = m.kind,
                    options = m.options,
                )
            }
            if (scrapers.isEmpty() && wanted.isNotEmpty()) {
                throw PluginException("Couldn't download any of ${manifest.name}'s plugins. Check your connection and try again.")
            }
            (previous.keys - scrapers.map { it.key }.toSet()).forEach { deleteCode(it) }
            val repos = s.repositories.filterNot { it.manifestUrl == manifestUrl }
            val index = s.repositories.indexOfFirst { it.manifestUrl == manifestUrl }
            save(
                s.copy(
                    repositories = repos.toMutableList().apply {
                        if (index >= 0) add(index, repo.copy(enabled = s.repositories[index].enabled))
                        else add(placeForNew(manifestUrl, repos), repo)
                    },
                    scrapers = s.scrapers.filterNot { it.repositoryUrl == manifestUrl } + scrapers,
                ),
            )
        }
        return repo
    }

    /** Where a new repository goes: a default one before the defaults listed after it, any other last. */
    private fun placeForNew(manifestUrl: String, repos: List<PluginRepository>): Int {
        val rank = defaultRepositories.indexOf(manifestUrl)
        if (rank < 0) return repos.size
        return repos.indexOfFirst { defaultRepositories.indexOf(it.manifestUrl) > rank }.takeIf { it >= 0 } ?: repos.size
    }

    private suspend fun download(url: String, what: String): String {
        val response = try {
            http.get(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw PluginException("Couldn't download $what. Check the link and your connection.", e)
        }
        if (!response.status.isSuccess()) throw PluginException("Couldn't download $what (error ${response.status.value}).")
        return response.bodyAsText()
    }

    private suspend fun code(scraper: PluginScraper): String? = codeMutex.withLock {
        codeCache[scraper.key] ?: storage.read(KEY_CODE + scraper.key)?.also { codeCache[scraper.key] = it }
    }

    private suspend fun writeCode(key: String, code: String) = codeMutex.withLock {
        storage.write(KEY_CODE + key, code)
        codeCache[key] = code
    }

    private suspend fun deleteCode(key: String) = codeMutex.withLock {
        storage.write(KEY_CODE + key, null)
        codeCache.remove(key)
    }

    private suspend fun save(state: PluginsState) {
        _state.value = state
        storage.write(KEY_STATE, json.encodeToString(state))
    }

    /** A name for a repository whose manifest has none: `owner/repo` for GitHub links, else the host. */
    private fun hostOf(url: String): String {
        val parts = url.substringAfter("://").split('/')
        return when (parts[0]) {
            "raw.githubusercontent.com", "github.com", "cdn.jsdelivr.net" ->
                parts.drop(if (parts.getOrNull(1) == "gh") 2 else 1).take(2).joinToString("/").substringBefore('@')
            else -> parts[0]
        }.ifEmpty { parts[0] }
    }

    companion object {
        /** Every key the manager writes starts with this. */
        const val STORAGE_PREFIX = "nuvio_plugins_"
        private const val KEY_STATE = STORAGE_PREFIX + "state"
        private const val KEY_CODE = STORAGE_PREFIX + "code:"
        private const val KEY_CHOSEN = STORAGE_PREFIX + "chosen_defaults"
        private const val KEY_OFFERED = STORAGE_PREFIX + "later_defaults_offered"
        const val REFRESH_AFTER_MS = 6 * 60 * 60 * 1000L
        private val json = Json { ignoreUnknownKeys = true }
    }
}
