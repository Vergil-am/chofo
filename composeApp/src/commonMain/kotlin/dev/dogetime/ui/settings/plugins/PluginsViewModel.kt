package dev.dogetime.ui.settings.plugins

import dev.dogetime.core.ViewModel
import dev.dogetime.plugins.PluginException
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.PluginRepository
import dev.dogetime.plugins.PluginRequest
import dev.dogetime.plugins.PluginScraper
import dev.dogetime.plugins.PluginsState
import dev.dogetime.plugins.TYPE_MOVIE
import dev.dogetime.plugins.TYPE_TV
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PluginsUiState(
    val isAdding: Boolean = false,
    /** Manifest URLs being refreshed. */
    val refreshing: Set<String> = emptySet(),
    val error: String? = null,
    val notice: String? = null,
    /** Scraper key → result of its last test ("12 streams", or the error). Null while it runs. */
    val tests: Map<String, String?> = emptyMap(),
)

/** Settings → Plugins: Nuvio plugin repositories, their plugins, and testing them. */
class PluginsViewModel(private val manager: PluginManager) : ViewModel() {
    val plugins: StateFlow<PluginsState> = manager.state
    val isSupported: Boolean get() = manager.isSupported

    private val _ui = MutableStateFlow(PluginsUiState())
    val ui: StateFlow<PluginsUiState> = _ui.asStateFlow()

    /** Adds the repository at [url]; [onDone] clears the text field. */
    fun add(url: String, onDone: () -> Unit) {
        if (_ui.value.isAdding || url.isBlank()) return
        _ui.update { it.copy(isAdding = true, error = null, notice = null) }
        scope.launch {
            val result = attempt { manager.addRepository(url) }
            _ui.update {
                if (result.isSuccess) {
                    val repo = result.getOrThrow()
                    val count = manager.state.value.scrapers.count { s -> s.repositoryUrl == repo.manifestUrl }
                    it.copy(isAdding = false, notice = "Added ${repo.name} ($count plugin${if (count == 1) "" else "s"})" + skipped(repo))
                } else {
                    it.copy(isAdding = false, error = result.exceptionOrNull()?.message)
                }
            }
            if (result.isSuccess) onDone()
        }
    }

    fun refresh(repo: PluginRepository) {
        if (repo.manifestUrl in _ui.value.refreshing) return
        _ui.update { it.copy(refreshing = it.refreshing + repo.manifestUrl, error = null, notice = null) }
        scope.launch {
            val result = attempt { manager.refresh(repo.manifestUrl) }
            _ui.update {
                it.copy(
                    refreshing = it.refreshing - repo.manifestUrl,
                    notice = result.getOrNull()?.let { updated -> "Updated ${repo.name}" + skipped(updated) },
                    error = result.exceptionOrNull()?.message,
                )
            }
        }
    }

    /** Whether a built-in repository was removed, so "Restore" has something to do. */
    fun hasMissingDefaults(state: PluginsState): Boolean =
        manager.defaultRepositories.any { url -> state.repositories.none { it.manifestUrl == url } }

    fun restoreDefaults() {
        if (_ui.value.isAdding) return
        _ui.update { it.copy(isAdding = true, error = null, notice = null) }
        scope.launch {
            val before = manager.state.value.repositories.size
            attempt { manager.restoreDefaults() }
            val added = manager.state.value.repositories.size - before
            _ui.update {
                it.copy(
                    isAdding = false,
                    notice = if (added > 0) "Restored $added repositor${if (added == 1) "y" else "ies"}" else null,
                    error = if (added == 0) "Couldn't download the built-in repositories. Check your connection." else null,
                )
            }
        }
    }

    fun remove(repo: PluginRepository) {
        scope.launch { manager.removeRepository(repo.manifestUrl) }
        _ui.update { it.copy(error = null, notice = "Removed ${repo.name}") }
    }

    fun setEnabled(enabled: Boolean) {
        scope.launch { manager.setEnabled(enabled) }
    }

    fun setRepositoryEnabled(repo: PluginRepository, enabled: Boolean) {
        scope.launch { manager.setRepositoryEnabled(repo.manifestUrl, enabled) }
    }

    /** Moves [repo] [by] places down the list (up when negative). */
    fun move(repo: PluginRepository, by: Int) {
        scope.launch { manager.moveRepository(repo.manifestUrl, by) }
    }

    fun setScraperEnabled(scraper: PluginScraper, enabled: Boolean) {
        scope.launch { manager.setScraperEnabled(scraper.key, enabled) }
    }

    /** Runs [scraper] on a well-known title, to see whether it works. */
    fun test(scraper: PluginScraper) {
        if (_ui.value.tests.containsKey(scraper.key) && _ui.value.tests[scraper.key] == null) return
        _ui.update { it.copy(tests = it.tests + (scraper.key to null)) }
        scope.launch {
            // Fight Club for movies; Breaking Bad's first episode for shows; Hayase extensions search
            // anime, so Frieren's first episode (Kitsu 46474).
            val request = when {
                scraper.isHayase -> PluginRequest("46474", TYPE_TV, 1, 1, kitsuId = "46474")
                scraper.supports(TYPE_MOVIE) -> PluginRequest("550", TYPE_MOVIE)
                else -> PluginRequest("1396", TYPE_TV, 1, 1)
            }
            val result = attempt { manager.streams(scraper.key, request) }
            val text = result.fold(
                onSuccess = { streams -> if (streams.isEmpty()) "No streams found" else "${streams.size} stream${if (streams.size == 1) "" else "s"} found" },
                onFailure = { it.message ?: "Failed" },
            )
            _ui.update { it.copy(tests = it.tests + (scraper.key to text)) }
        }
    }

    /** ", 2 couldn't be downloaded" when some of [repo]'s plugins failed to download. */
    private fun skipped(repo: PluginRepository): String =
        if (repo.failedPlugins.isEmpty()) "" else ". ${repo.failedPlugins.size} couldn't be downloaded; the rest are ready"

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: PluginException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(Exception("Something went wrong: ${e.message ?: e::class.simpleName}", e))
    }
}
