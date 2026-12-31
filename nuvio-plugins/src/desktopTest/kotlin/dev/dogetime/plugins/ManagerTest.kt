package dev.dogetime.plugins

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManagerTest {
    private class MemoryStorage : PluginStorage {
        val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private var manifest = """
        {"name":"Test Repo","version":"1.0.0","scrapers":[
          {"id":"one","name":"One","version":"1.0","filename":"providers/one.js","supportedTypes":["movie","tv"],"enabled":true},
          {"id":"two","name":"Two","version":"1.0","filename":"https://other.example.com/two.js","supportedTypes":["movie"],"enabled":false},
          {"id":"ios","name":"iOS only","version":"1.0","filename":"ios.js","supportedPlatforms":["ios"]},
          {"id":"series","name":"Series","version":"1.0","filename":"series.js","supportedTypes":["series"]}
        ]}
    """.trimIndent()
    /** Whether the partial repository's working plugin answers; switched off to fail a refresh. */
    private var partialOkUp = true
    private var oneCode = "module.exports = { getStreams: async (id, type) => [{ name: 'one ' + type, url: 'https://cdn.example.com/' + id }] };"

    private val http = HttpClient(
        MockEngine { request ->
            when (request.url.toString()) {
                "https://repo.example.com/plugins/manifest.json" -> respond(manifest)
                "https://repo.example.com/plugins/providers/one.js" -> respond(oneCode)
                "https://other.example.com/two.js" -> respond("module.exports = { getStreams: async () => [] };")
                "https://repo.example.com/plugins/series.js" -> respond("module.exports = { getStreams: async (id, type) => [{ name: type, url: 'https://x.example.com/' }] };")
                "https://repo.example.com/array/manifest.json" -> respond(
                    """[{"id":"t","name":"Template","version":"1","filename":"providers/t.js","enabled":true}]""",
                )
                "https://repo.example.com/array/providers/t.js" -> respond("module.exports = { getStreams: async () => [] };")
                "https://repo.example.com/partial/manifest.json" -> respond(
                    """{"name":"Partial","version":"1","scrapers":[
                       {"id":"ok","name":"Works","version":"1","filename":"ok.js"},
                       {"id":"gone","name":"Gone","version":"1","filename":"gone.js"}]}""",
                )
                "https://repo.example.com/partial/ok.js" ->
                    if (partialOkUp) respond("module.exports = { getStreams: async () => [{ url: 'https://cdn.example.com/ok' }] };")
                    else respond("down", HttpStatusCode.ServiceUnavailable)
                "https://repo.example.com/allbad/manifest.json" -> respond(
                    """{"name":"All bad","version":"1","scrapers":[
                       {"id":"a","name":"A","version":"1","filename":"a.js"},{"id":"b","name":"B","version":"1","filename":"b.js"}]}""",
                )
                else -> respond("missing", HttpStatusCode.NotFound)
            }
        },
    )
    private val storage = MemoryStorage()

    private fun manager(defaults: List<String> = emptyList(), later: List<String> = emptyList(), firstRun: List<String> = defaults) = PluginManager(
        http,
        storage,
        createPluginEngine(http, PluginEnvironment()),
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        defaults,
        later,
        firstRun,
    )

    private val defaults = listOf(
        "https://repo.example.com/plugins/manifest.json",
        "https://repo.example.com/array/manifest.json",
    )

    private suspend fun PluginManager.awaitRepositories(count: Int) =
        withTimeout(10_000) { state.first { it.repositories.size == count } }

    @Test
    fun repositoriesCanBeReorderedAndKeepTheirPlaceWhenRefreshed() = runBlocking {
        val m = manager()
        val (first, second) = defaults
        m.addRepository(first)
        m.addRepository(second)
        assertEquals(listOf("one", "t"), m.scrapersFor(TYPE_MOVIE).map { it.id })

        m.moveRepository(second, -1)
        m.moveRepository(second, -1) // already first
        m.refresh(second)
        assertEquals(listOf(second, first), m.state.value.repositories.map { it.manifestUrl })
        assertEquals(listOf("t", "one"), m.scrapersFor(TYPE_MOVIE).map { it.id })
        assertEquals(listOf(second, first), manager().loadedState.first().repositories.map { it.manifestUrl }, "saved")
    }

    @Test
    fun aRepositorySwitchedOffRunsNothingAndKeepsItsPluginsSwitches() = runBlocking {
        val m = manager()
        val url = defaults.first()
        m.addRepository(url)
        m.setScraperEnabled("$url#series", false)

        m.setRepositoryEnabled(url, false)
        m.refresh(url)
        assertEquals(emptyList(), m.scrapersFor(TYPE_TV), "still off after a refresh")

        m.setRepositoryEnabled(url, true)
        assertEquals(listOf("one"), m.scrapersFor(TYPE_TV).map { it.id })
    }

    @Test
    fun addsARepositoryAndRunsItsPlugins() = runBlocking {
        val m = manager()
        val repo = m.addRepository("repo.example.com/plugins/")
        assertEquals("https://repo.example.com/plugins/manifest.json", repo.manifestUrl)
        assertEquals("Test Repo", repo.name)

        val scrapers = m.state.value.scrapers
        assertEquals(listOf("one", "two", "series"), scrapers.map { it.id }, "the iOS-only plugin is skipped")
        assertFalse(scrapers.first { it.id == "two" }.enabled, "switched off in the manifest")

        assertEquals(listOf("one"), m.scrapersFor(TYPE_MOVIE).map { it.id })
        assertEquals(listOf("one", "series"), m.scrapersFor(TYPE_TV).map { it.id })

        val one = scrapers.first { it.id == "one" }
        val streams = m.streams(one.key, PluginRequest("550", TYPE_MOVIE))
        assertEquals("https://cdn.example.com/550", streams.single().url)
        assertEquals("one movie", streams.single().name)

        val series = scrapers.first { it.id == "series" }
        assertEquals("series", m.streams(series.key, PluginRequest("1399", TYPE_TV, 1, 1)).single().name)
    }

    @Test
    fun keepsChoicesAcrossRefreshAndRestart() = runBlocking {
        val m = manager()
        m.addRepository("https://repo.example.com/plugins/manifest.json")
        val one = m.state.value.scrapers.first { it.id == "one" }
        m.setScraperEnabled(one.key, false)
        assertTrue(m.scrapersFor(TYPE_MOVIE).isEmpty())

        // A refresh picks up new code but keeps the user's choice.
        oneCode = "module.exports = { getStreams: async () => [{ url: 'https://cdn.example.com/v2' }] };"
        m.refresh("https://repo.example.com/plugins/manifest.json")
        assertFalse(m.state.value.scrapers.first { it.id == "one" }.enabled)
        m.setScraperEnabled(one.key, true)

        // A new manager reads everything back from storage.
        val again = manager()
        assertEquals(listOf("one"), again.scrapersFor(TYPE_MOVIE).map { it.id })
        assertEquals("https://cdn.example.com/v2", again.streams(one.key, PluginRequest("1", TYPE_MOVIE)).single().url)

        // The master switch hides everything.
        again.setEnabled(false)
        assertTrue(again.scrapersFor(TYPE_MOVIE).isEmpty())
    }

    @Test
    fun removingARepositoryDeletesItsCode() = runBlocking {
        val m = manager()
        m.addRepository("https://repo.example.com/plugins/manifest.json")
        assertTrue(storage.values.keys.any { it.startsWith(PluginManager.STORAGE_PREFIX + "code:") })
        m.removeRepository("https://repo.example.com/plugins/manifest.json")
        assertTrue(m.state.value.repositories.isEmpty())
        assertTrue(m.state.value.scrapers.isEmpty())
        assertTrue(storage.values.keys.none { it.startsWith(PluginManager.STORAGE_PREFIX + "code:") })
        assertTrue(storage.values.keys.all { it.startsWith(PluginManager.STORAGE_PREFIX) })
    }

    @Test
    fun acceptsABareArrayManifest() = runBlocking {
        val m = manager()
        val repo = m.addRepository("https://repo.example.com/array/manifest.json")
        assertEquals("repo.example.com", repo.name)
        assertEquals(listOf("t"), m.state.value.scrapers.map { it.id })
    }

    @Test
    fun badLinksGiveClearErrors() = runBlocking {
        val m = manager()
        assertFailsWith<PluginException> { m.addRepository("https://repo.example.com/nothing/manifest.json") }
        assertFailsWith<PluginException> { m.addRepository("") }
        m.addRepository("https://repo.example.com/plugins/manifest.json")
        assertFailsWith<PluginException> { m.addRepository("https://repo.example.com/plugins/") }
        // A failed refresh keeps what was there.
        manifest = "not json"
        assertFailsWith<PluginException> { m.refresh("https://repo.example.com/plugins/manifest.json") }
        assertEquals(3, m.state.value.scrapers.size)
        assertNull(m.scraper("nope"))
    }

    @Test
    fun aPluginThatFailsToDownloadDoesNotStopTheRest() = runBlocking {
        val m = manager()
        val repo = m.addRepository("https://repo.example.com/partial/manifest.json")
        assertEquals(listOf("Gone"), repo.failedPlugins)
        assertEquals(listOf("ok"), m.state.value.scrapers.map { it.id }, "the one that downloaded is installed")
        val works = m.state.value.scrapers.single()
        assertEquals("https://cdn.example.com/ok", m.streams(works.key, PluginRequest("1", TYPE_MOVIE)).single().url)

        // A refresh where it fails to download keeps the version already installed.
        partialOkUp = false
        val refreshed = m.refresh("https://repo.example.com/partial/manifest.json")
        assertEquals(listOf("Works", "Gone"), refreshed.failedPlugins)
        assertEquals("https://cdn.example.com/ok", m.streams(works.key, PluginRequest("1", TYPE_MOVIE)).single().url)

        // When it's back, the next refresh clears the list.
        partialOkUp = true
        assertEquals(listOf("Gone"), m.refresh("https://repo.example.com/partial/manifest.json").failedPlugins)
        assertEquals(listOf("Gone"), m.state.value.repositories.single().failedPlugins, "saved, for the settings screen")
    }

    @Test
    fun aRepositoryWhereNothingDownloadsIsAnError() = runBlocking {
        val m = manager()
        val error = assertFailsWith<PluginException> { m.addRepository("https://repo.example.com/allbad/manifest.json") }
        assertTrue("All bad" in error.message!!, error.message)
        assertTrue(m.state.value.repositories.isEmpty())
    }

    @Test
    fun theDefaultRepositoriesAreAddedOnTheFirstRunOnly() = runBlocking {
        val first = manager(defaults)
        // Added in the order they're listed.
        assertEquals(defaults, first.awaitRepositories(2).repositories.map { it.manifestUrl })
        assertTrue(first.scrapersFor(TYPE_MOVIE).isNotEmpty())

        // Removed by the user: it stays removed on the next launch.
        first.removeRepository(defaults[0])
        val second = manager(defaults)
        delay(500)
        assertEquals(listOf(defaults[1]), second.state.value.repositories.map { it.manifestUrl })

        // "Restore the built-in repositories" puts it back in its place.
        second.restoreDefaults()
        assertEquals(defaults, second.state.value.repositories.map { it.manifestUrl })
    }

    @Test
    fun aDefaultAddedInALaterVersionIsAddedOnceToExistingInstalls() = runBlocking {
        // An install from before the second default existed.
        manager(defaults.take(1)).awaitRepositories(1)

        // The update adds it: it's installed once, next to what was there.
        val updated = manager(defaults, later = defaults.drop(1))
        assertEquals(defaults, updated.awaitRepositories(2).repositories.map { it.manifestUrl })

        // Removed by the user: it stays removed after that.
        updated.removeRepository(defaults[1])
        delay(300)
        val again = manager(defaults, later = defaults.drop(1))
        delay(500)
        assertEquals(listOf(defaults[0]), again.state.value.repositories.map { it.manifestUrl })
    }

    @Test
    fun aLaterDefaultListedFirstGoesAboveTheOtherDefaults() = runBlocking {
        val own = "https://repo.example.com/partial/manifest.json"
        manager(defaults.drop(1)).apply { awaitRepositories(1) }.addRepository(own)

        val updated = manager(defaults, later = defaults.take(1))
        assertEquals(defaults + own, updated.awaitRepositories(3).repositories.map { it.manifestUrl })
    }

    private fun PluginManager.urls() = state.value.repositories.map { it.manifestUrl }

    @Test
    fun onlyTheFirstRunRepositoriesAreAddedUnasked() = runBlocking {
        val m = manager(defaults, defaults.take(1), firstRun = defaults.take(1))
        m.awaitRepositories(1)
        delay(300)
        assertEquals(defaults.take(1), m.urls())
        val next = manager(defaults, defaults.take(1), firstRun = defaults.take(1))
        next.loadedState.first()
        delay(300)
        assertEquals(defaults.take(1), next.urls())
    }

    @Test
    fun theChosenRepositoriesReplaceTheFirstRunOnes() = runBlocking {
        val m = manager(defaults, defaults.take(1), firstRun = defaults.take(1))
        m.awaitRepositories(1)
        m.chooseDefaults(defaults.drop(1))
        assertEquals(defaults.drop(1), m.urls())

        val next = manager(defaults, defaults.take(1), firstRun = defaults.take(1))
        next.loadedState.first()
        delay(300)
        assertEquals(defaults.drop(1), next.urls(), "the one turned down doesn't come back")
    }

    @Test
    fun choosingNoneSticks() = runBlocking {
        manager(defaults, defaults.take(1), firstRun = defaults.take(1)).chooseDefaults(emptyList())
        val next = manager(defaults, defaults.take(1), firstRun = defaults.take(1))
        next.loadedState.first()
        delay(300)
        assertEquals(emptyList(), next.urls())
    }

    @Test
    fun aChosenRepositoryThatIsDownIsTriedAtTheNextLaunch() = runBlocking {
        val working = manifest
        manifest = "down"
        manager(defaults, firstRun = emptyList()).chooseDefaults(defaults)
        manifest = working
        manager(defaults, firstRun = emptyList()).awaitRepositories(2)
        // Once it's there, removing it sticks.
        manager(defaults, firstRun = emptyList()).apply { loadedState.first(); delay(300); removeRepository(defaults.first()) }
        val last = manager(defaults, firstRun = emptyList())
        last.loadedState.first()
        delay(300)
        assertEquals(defaults.drop(1), last.urls())
    }

    @Test
    fun anOfflineFirstRunTriesTheDefaultsAgainNextTime() = runBlocking {
        val offline = manager(listOf("https://repo.example.com/nothing/manifest.json"))
        delay(500)
        assertTrue(offline.state.value.repositories.isEmpty())
        assertTrue(storage.values.isEmpty(), "nothing saved, so it's still a first run")

        assertEquals(defaults, manager(defaults).awaitRepositories(2).repositories.map { it.manifestUrl })
    }

    @Test
    fun manifestHelpers() {
        assertEquals("https://a.example.com/r/p/x.js", codeUrl("https://a.example.com/r/manifest.json?v=2", "./p/x.js"))
        assertEquals("https://b.example.com/x.js", codeUrl("https://a.example.com/r/manifest.json", "https://b.example.com/x.js"))
        assertEquals("https://a.example.com/r/manifest.json", manifestUrlFrom("a.example.com/r"))
        assertEquals("https://a.example.com/r/custom.json", manifestUrlFrom("https://a.example.com/r/custom.json"))
    }
}
