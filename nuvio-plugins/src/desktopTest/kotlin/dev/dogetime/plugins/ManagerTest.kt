package dev.dogetime.plugins

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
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
                else -> respond("missing", HttpStatusCode.NotFound)
            }
        },
    )
    private val storage = MemoryStorage()

    private fun manager() = PluginManager(
        http,
        storage,
        createPluginEngine(http, PluginEnvironment()),
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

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
    fun manifestHelpers() {
        assertEquals("https://a.example.com/r/p/x.js", codeUrl("https://a.example.com/r/manifest.json?v=2", "./p/x.js"))
        assertEquals("https://b.example.com/x.js", codeUrl("https://a.example.com/r/manifest.json", "https://b.example.com/x.js"))
        assertEquals("https://a.example.com/r/manifest.json", manifestUrlFrom("a.example.com/r"))
        assertEquals("https://a.example.com/r/custom.json", manifestUrlFrom("https://a.example.com/r/custom.json"))
    }
}
