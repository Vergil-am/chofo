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
 * [REFRESH_AFTER_MS]. On the very first run (nothing saved yet) it adds [defaultRepositories]
 * instead. All keys it writes start with [STORAGE_PREFIX].
 */
class PluginManager(
    private val http: HttpClient,
    private val storage: PluginStorage,
    private val engine: PluginEngine?,
    scope: CoroutineScope,
    /** Manifest links added on the first run; a removed one stays removed (see [restoreDefaults]). */
    val defaultRepositories: List<String> = emptyList(),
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
    private val codeCache = mutableMapOf<String, String>()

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
            if (firstRun) restoreDefaults() else refreshAll(onlyStale = true)
        }
    }

    /** The plugins that should be offered for [type] (`movie` / `tv`): switched on, and the master switch on. */
    suspend fun scrapersFor(type: String): List<PluginScraper> {
        loaded.await()
        val s = _state.value
        if (!s.enabled || engine == null) return emptyList()
        return s.scrapers.filter { it.enabled && it.supports(type) }
    }

    suspend fun scraper(key: String): PluginScraper? {
        loaded.await()
        return _state.value.scrapers.firstOrNull { it.key == key }
    }

    /** Runs the plugin [scraperKey] for [request]. Throws [PluginException] when it fails. */
    suspend fun streams(scraperKey: String, request: PluginRequest): List<PluginStream> {
        val engine = engine ?: throw PluginException("Plugins aren't available on this device.")
        val scraper = scraper(scraperKey) ?: throw PluginException("That plugin isn't installed anymore.")
        val code = code(scraper) ?: throw PluginException("${scraper.name}'s code is missing. Refresh its repository.")
        return engine.getStreams(scraper, code, request.copy(type = scraper.mediaTypeFor(request.type)))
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
        for (url in defaultRepositories) {
            if (_state.value.repositories.any { it.manifestUrl == url }) continue
            try {
                fetchRepository(url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or gone: left out; restoring or the next first run tries again.
            }
        }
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
                    repositories = if (index >= 0) repos.toMutableList().apply { add(index, repo) } else repos + repo,
                    scrapers = s.scrapers.filterNot { it.repositoryUrl == manifestUrl } + scrapers,
                ),
            )
        }
        return repo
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

    private fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/')

    companion object {
        /** Every key the manager writes starts with this. */
        const val STORAGE_PREFIX = "nuvio_plugins_"
        private const val KEY_STATE = STORAGE_PREFIX + "state"
        private const val KEY_CODE = STORAGE_PREFIX + "code:"
        const val REFRESH_AFTER_MS = 6 * 60 * 60 * 1000L
        private val json = Json { ignoreUnknownKeys = true }
    }
}
