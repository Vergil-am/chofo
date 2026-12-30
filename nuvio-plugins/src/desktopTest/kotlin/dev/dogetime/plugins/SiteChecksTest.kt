package dev.dogetime.plugins

import dev.dogetime.plugins.engine.QuickJsPluginEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Plugins on sites behind Cloudflare's check: guarded.example.com lets in only what its check gave out. */
class SiteChecksTest {
    private val scraper = PluginScraper(key = "test#sample", repositoryUrl = "test", id = "sample", name = "Sample", version = "1")
    private val movie = PluginRequest(tmdbId = "550", type = TYPE_MOVIE)
    private val requests = mutableListOf<HttpRequestData>()
    private val asked = mutableListOf<String>()
    private var accepted = "good"
    private var answer: suspend (String) -> SiteCheckAnswer = { passed("good") }

    private val http = HttpClient(
        MockEngine { request ->
            synchronized(requests) { requests += request }
            val url = request.url.toString()
            val allowed = "cf_clearance=$accepted" in request.headers[HttpHeaders.Cookie].orEmpty() && request.headers[HttpHeaders.UserAgent] == BROWSER
            when {
                url == "https://old.example.com/" -> respond(
                    "<script>window._cf_chl_opt = {};</script>", HttpStatusCode.Forbidden, headersOf(HttpHeaders.Server, "cloudflare"),
                )
                url == "https://blocked.example.com/" -> respond("Sorry, you have been blocked", HttpStatusCode.Forbidden, headersOf(HttpHeaders.Server, "cloudflare"))
                url == "https://jump.example.com/" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://open.example.com/"))
                "guarded.example.com" in url && !allowed -> respond("Just a moment...", HttpStatusCode.Forbidden, headersOf("cf-mitigated", "challenge"))
                else -> respond("let in")
            }
        },
    )

    private val storage = object : PluginStorage {
        val values = mutableMapOf<String, String>()
        override suspend fun read(key: String) = values[key]
        override suspend fun write(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
    }

    private fun checks() = SiteChecks(storage) { url -> synchronized(asked) { asked += url }; answer(url) }
    private fun engine(checks: SiteChecks = checks(), timeoutMs: Long = 10_000) =
        QuickJsPluginEngine(http, PluginEnvironment(siteChecks = checks), timeoutMs)

    private fun passed(value: String) = SiteCheckAnswer.Passed(SiteClearance(mapOf("cf_clearance" to value, "lang" to "en"), BROWSER))

    /** A plugin that fetches [url] and returns the answer as its stream's name. */
    private fun fetching(url: String, options: String = "{}", stream: String = "https://cdn.example.com/a.mp4") =
        "module.exports = { getStreams: async () => { const r = await fetch('$url', $options); return [{ name: await r.text(), url: '$stream' }]; } };"

    private fun PluginEngine.run(code: String) = runBlocking { getStreams(scraper, code, movie) }

    @Test
    fun theRequestIsSentAgainWithTheBrowsersCookiesAndUserAgent() {
        val options = "{ headers: { 'user-agent': 'Plugin', 'sec-ch-ua': 'Plugin', Cookie: 'lang=ar; cf_clearance=stale', Referer: 'https://x.example.com/' } }"
        assertEquals("let in", engine().run(fetching("https://guarded.example.com/watch", options)).single().name)
        assertEquals(listOf("https://guarded.example.com/watch"), asked)
        val second = requests.last().headers
        assertEquals("cf_clearance=good; lang=ar", second[HttpHeaders.Cookie]) // the plugin's own cookie stays
        assertEquals(listOf(BROWSER), second.getAll(HttpHeaders.UserAgent))
        assertEquals(null, second["sec-ch-ua"])
        assertEquals("https://x.example.com/", second[HttpHeaders.Referrer])
    }

    @Test
    fun theCookiesAreKeptForLaterButOnlyForThatSite() {
        engine().run(fetching("https://www.guarded.example.com/"))
        // Another start of the app: a new SiteChecks over the same storage.
        val later = engine()
        assertEquals("let in", later.run(fetching("https://api.guarded.example.com/list")).single().name)
        later.run(fetching("https://notguarded.example.org/"))
        later.run(fetching("https://jump.example.com/"))
        assertEquals(1, asked.size)
        requests.takeLast(3).forEach { assertEquals(null, it.headers[HttpHeaders.Cookie], it.url.toString()) }
    }

    @Test
    fun streamsOnTheSiteCarryTheCookies() {
        val streams = engine().run(fetching("https://guarded.example.com/", stream = "https://guarded.example.com/v.mp4"))
        assertEquals(BROWSER, streams.single().headers[HttpHeaders.UserAgent])
        assertTrue("cf_clearance=good" in streams.single().headers[HttpHeaders.Cookie].orEmpty())
        assertEquals(emptyMap(), engine().run(fetching("https://guarded.example.com/")).single().headers)
    }

    @Test
    fun theUsersTimeDoesNotCount() {
        answer = { delay(1_500); passed("good") }
        // Both the plugin's own limit on the request and the run's are shorter than the user takes.
        val code = """
            module.exports = { getStreams: async () => {
              const c = new AbortController(); const t = setTimeout(() => c.abort(), 500);
              const r = await fetch('https://guarded.example.com/', { signal: c.signal }); clearTimeout(t);
              return [{ name: await r.text(), url: 'https://cdn.example.com/a.mp4' }];
            } };
        """.trimIndent()
        assertEquals("let in", engine(timeoutMs = 1_000).run(code).single().name)
        // Afterwards the limit still applies.
        assertFailsWith<PluginException> { engine(timeoutMs = 500).run("module.exports = { getStreams: () => new Promise(() => {}) };") }
        assertFailsWith<PluginException> { engine(timeoutMs = 500).run("module.exports = { getStreams: () => { while (true) {} } };") }
    }

    @Test
    fun severalPluginsOnOneSiteAskOnce() = runBlocking {
        answer = { delay(200); passed("good") }
        val engine = engine()
        val names = (1..5).map { async { engine.getStreams(scraper, fetching("https://guarded.example.com/$it"), movie).single().name } }.awaitAll()
        assertEquals(List(5) { "let in" }, names)
        assertEquals(1, asked.size)
    }

    @Test
    fun aSkippedSiteIsNotAskedAboutAgain() {
        answer = { SiteCheckAnswer.Skipped() }
        val engine = engine()
        repeat(2) { assertEquals("Just a moment...", engine.run(fetching("https://guarded.example.com/")).single().name) }
        assertEquals(1, asked.size)
        engine.run(fetching("https://old.example.com/")) // another site is
        assertEquals(2, asked.size)
    }

    @Test
    fun aSiteThatNeedsTheUserIsListedUntilTheyUnlockIt() = runBlocking {
        answer = { SiteCheckAnswer.Skipped() }
        val checks = checks()
        val engine = engine(checks)
        val code = fetching("https://www.guarded.example.com/film")
        suspend fun run() = engine.getStreams(scraper, code, movie).single().name
        assertEquals("Just a moment...", run()) // the plugin goes on without
        val site = checks.blocked.first().single()
        assertEquals("guarded.example.com" to "https://www.guarded.example.com/film", site.site to site.url)
        delay(5)
        run()
        assertTrue(checks.blocked.first().single().metAt > site.metAt)
        checks.accept(site.url, passed("good").clearance)
        assertEquals(emptyList(), checks.blocked.first())
        assertEquals(setOf("guarded.example.com"), checks.unlocked.first())
        assertEquals("let in", run())
        assertEquals(1, asked.size)
    }

    @Test
    fun aSiteNotReallyTriedIsTriedAgain() {
        answer = { SiteCheckAnswer.Skipped(askAgain = true) }
        val engine = engine()
        engine.run(fetching("https://guarded.example.com/"))
        answer = { passed("good") }
        assertEquals("let in", engine.run(fetching("https://guarded.example.com/")).single().name)
    }

    @Test
    fun oneSiteDoesNotWaitForAnother() = runBlocking {
        answer = { if ("old" in it) awaitCancellation() else passed("good") }
        val engine = engine()
        val stuck = launch { engine.getStreams(scraper, fetching("https://old.example.com/"), movie) }
        withTimeout(5_000) { while (asked.isEmpty()) delay(10) }
        assertEquals("let in", withTimeout(5_000) { engine.getStreams(scraper, fetching("https://guarded.example.com/"), movie) }.single().name)
        stuck.cancel()
    }

    @Test
    fun aCheckThatDoesNotHelpIsNotRepeated() {
        answer = { passed("bad") }
        val engine = engine()
        repeat(2) { engine.run(fetching("https://guarded.example.com/")) }
        assertEquals(1, asked.size)
        assertTrue("bad" !in storage.values.values.joinToString())
    }

    @Test
    fun expiredCookiesAreReplaced() {
        val engine = engine()
        engine.run(fetching("https://guarded.example.com/"))
        accepted = "newer"
        answer = { passed("newer") }
        assertEquals("let in", engine.run(fetching("https://guarded.example.com/")).single().name)
        assertEquals(2, asked.size)
    }

    @Test
    fun aPostOpensAPageOfTheSite() {
        val engine = engine()
        val options = "{ method: 'POST', body: 'a=1', headers: { Referer: 'https://guarded.example.com/film' } }"
        assertEquals("let in", engine.run(fetching("https://guarded.example.com/ajax", options)).single().name)
        assertEquals(listOf("https://guarded.example.com/film"), asked)
        assertEquals("POST", requests.last().method.value)
    }

    @Test
    fun onlyChecksAreShown() {
        engine().run(fetching("https://blocked.example.com/"))
        assertEquals(emptyList(), asked)
        engine().run(fetching("https://old.example.com/")) // without the header, told by the page
        assertEquals(1, asked.size)
    }

    @Test
    fun leavingTakesTheCheckAway() = runBlocking<Unit> {
        val shown = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        answer = { try { shown.complete(Unit); awaitCancellation() } finally { closed.complete(Unit) } }
        val run = launch { engine().getStreams(scraper, fetching("https://guarded.example.com/"), movie) }
        withTimeout(5_000) { shown.await() }
        run.cancel()
        withTimeout(2_000) { closed.await() }
    }

    private companion object {
        const val BROWSER = "Mozilla/5.0 (Browser)"
    }
}
