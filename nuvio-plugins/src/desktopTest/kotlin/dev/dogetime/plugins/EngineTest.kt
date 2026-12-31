package dev.dogetime.plugins

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EngineTest {
    private val scraper = PluginScraper(key = "test#sample", repositoryUrl = "test", id = "sample", name = "Sample", version = "1")
    private val movie = PluginRequest(tmdbId = "550", type = TYPE_MOVIE)
    private val logs = mutableListOf<String>()

    private val http = HttpClient(
        MockEngine { request ->
            val url = request.url.toString()
            when {
                url == "https://api.example.com/movie/550" -> respond(
                    """{"sources":[{"file":"https://cdn.example.com/a.m3u8","label":"1080p"},{"file":"https://cdn.example.com/b.mp4","label":"720p"}]}""",
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url == "https://site.example.com/watch" -> respond(
                    """
                    <html><body>
                      <ul class="servers">
                        <li><a class="srv" href="/e/1" data-quality="1080p">Server One</a></li>
                        <li><a class="srv" href="/e/2" data-quality="720p">Server Two</a></li>
                      </ul>
                      <script>var player = {"file":"https://cdn.example.com/c.m3u8"};</script>
                    </body></html>
                    """.trimIndent(),
                    headers = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8"),
                )
                url == "https://site.example.com/old" -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/new"))
                url == "https://site.example.com/new" -> respond("arrived")
                url == "https://site.example.com/echo" -> respond(
                    """{"method":"${request.method.value}","ua":"${request.headers[HttpHeaders.UserAgent]}","referer":"${request.headers[HttpHeaders.Referrer]}"}""",
                )
                url == "https://site.example.com/bytes" -> respond(ByteReadChannel(byteArrayOf(1, 2, 3, (-1).toByte())))
                url == "https://site.example.com/hangs" -> { delay(20_000); respond("too late") }
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        },
    )

    private val engine = createPluginEngine(http, PluginEnvironment(tmdbApiKey = "tmdb-key", log = { _, line -> logs += line }))!!

    private fun run(code: String, request: PluginRequest = movie) = runBlocking { engine.getStreams(scraper, code, request) }

    @Test
    fun anAbandonedRequestDoesNotHoldBackTheAnswer() {
        val started = System.currentTimeMillis()
        val streams = run(
            """
            module.exports = { getStreams: async function () {
              fetch('https://site.example.com/hangs').catch(function () {});
              setTimeout(function () {}, 20000);
              await fetch('https://site.example.com/echo');
              return [{ name: 'Fast', url: 'https://cdn.example.com/fast.mp4' }];
            } };
            """.trimIndent(),
        )
        assertEquals(listOf("https://cdn.example.com/fast.mp4"), streams.map { it.url })
        assertTrue(System.currentTimeMillis() - started < 10_000, "waited for the abandoned request")
    }

    @Test
    fun handsOverStreamsBeforeThePluginIsDone() {
        val early = mutableListOf<String>()
        var earlyWhenDone = -1
        val code = """
            module.exports = { getStreams: async function () {
              var out = [];
              for (var i = 1; i <= 2; i++) {
                var s = { name: 'S' + i, url: 'https://cdn.example.com/' + i + '.mp4' };
                out.push(s); onStream(s);
                await new Promise(function (r) { setTimeout(r, 50); });
              }
              console.log('done');
              return out;
            } };
        """.trimIndent()
        val quick = createPluginEngine(http, PluginEnvironment(log = { _, line -> if ("done" in line) earlyWhenDone = early.size }))!!
        val streams = runBlocking { quick.getStreams(scraper, code, movie) { batch -> early += batch.map { it.url } } }
        assertEquals(2, earlyWhenDone)
        assertEquals(streams.map { it.url }, early)
    }

    @Test
    fun pluginsSeeWhatTheAppCanPlay() {
        val streams = run(
            """
            module.exports = { getStreams: async function () {
              return (globalThis.APP_FEATURES || []).includes('mega') ? [{ name: 'Mega', url: 'https://mega.nz/file/AbCdEfGh#key' }] : [];
            } };
            """,
        )
        assertEquals(listOf("https://mega.nz/file/AbCdEfGh#key"), streams.map { it.url })
    }

    @Test
    fun runsAnAsyncPluginThatFetchesJson() {
        val streams = run(
            """
            async function getStreams(tmdbId, mediaType, season, episode) {
              const res = await fetch('https://api.example.com/' + mediaType + '/' + tmdbId);
              const data = await res.json();
              return data.sources.map(s => ({
                name: 'Sample ' + s.label, title: 'Sample', url: s.file, quality: s.label,
                headers: { Referer: 'https://site.example.com/' },
              }));
            }
            module.exports = { getStreams };
            """,
        )
        assertEquals(listOf("https://cdn.example.com/a.m3u8", "https://cdn.example.com/b.mp4"), streams.map { it.url })
        assertEquals("1080p", streams[0].quality)
        assertEquals(mapOf("Referer" to "https://site.example.com/"), streams[0].headers)
    }

    @Test
    fun runsAPromiseChainPluginWithCheerio() {
        val streams = run(
            """
            var cheerio = require('cheerio-without-node-native');
            function getStreams(tmdbId, mediaType) {
              return fetch('https://site.example.com/watch').then(function (r) { return r.text(); }).then(function (html) {
                var ${'$'} = cheerio.load(html);
                var out = [];
                ${'$'}('ul.servers a.srv').each(function (i, el) {
                  out.push({ name: ${'$'}(el).text().trim(), url: 'https://site.example.com' + ${'$'}(el).attr('href'), quality: ${'$'}(el).data('quality') });
                });
                var script = ${'$'}('script').text();
                out.push({ name: 'From script', url: JSON.parse(script.match(/player = (\{.*?\});/)[1]).file });
                out.push({ name: 'Count', url: 'https://x.example.com/' + ${'$'}('li').length + '/' + ${'$'}('a').first().parent().is('li') });
                return out;
              });
            }
            module.exports.getStreams = getStreams;
            """,
        )
        assertEquals(
            listOf(
                "https://site.example.com/e/1",
                "https://site.example.com/e/2",
                "https://cdn.example.com/c.m3u8",
                "https://x.example.com/2/true",
            ),
            streams.map { it.url },
        )
        assertEquals(listOf("Server One", "Server Two"), streams.take(2).map { it.name })
        assertEquals("1080p", streams[0].quality)
    }

    @Test
    fun cryptoJsMatchesOpenSsl() {
        val streams = run(
            """
            const CryptoJS = require('crypto-js');
            async function getStreams() {
              const key = CryptoJS.enc.Hex.parse('000102030405060708090a0b0c0d0e0f');
              const iv = CryptoJS.enc.Hex.parse('0f0e0d0c0b0a09080706050403020100');
              const checks = {
                md5: CryptoJS.MD5('abc').toString(),
                hmac: CryptoJS.HmacSHA256('message', 'key').toString(),
                pbkdf2: CryptoJS.PBKDF2('password', 'salt', { keySize: 4, iterations: 1000, hasher: CryptoJS.algo.SHA256 }).toString(),
                aesKey: CryptoJS.AES.encrypt('hello', key, { iv: iv }).toString(),
                aesKeyBack: CryptoJS.AES.decrypt('GBVHzmpUOMsiJBhWs1zEiQ==', key, { iv: iv }).toString(CryptoJS.enc.Utf8),
                passphrase: CryptoJS.AES.decrypt('U2FsdGVkX18VhM8jCE9hTMfLfe/cMc/g+KRR1LiOWMERoaQEaVwnqiD4Lj8OZ6Go', 'secret').toString(CryptoJS.enc.Utf8),
                roundTrip: CryptoJS.AES.decrypt(CryptoJS.AES.encrypt('round trip ✓', 'pw').toString(), 'pw').toString(CryptoJS.enc.Utf8),
                b64: CryptoJS.enc.Base64.stringify(CryptoJS.enc.Utf8.parse('héllo')),
                atob: atob(btoa('plain')),
                buffer: Buffer.from('aGVsbG8=', 'base64').toString('utf8'),
                text: new TextDecoder().decode(new TextEncoder().encode('ünï')),
              };
              return Object.keys(checks).map(k => ({ name: k, url: 'https://r.example.com/' + encodeURIComponent(checks[k]) }));
            }
            module.exports = { getStreams };
            """,
        )
        val got = streams.associate { it.name!! to java.net.URLDecoder.decode(it.url.removePrefix("https://r.example.com/"), "UTF-8") }
        assertEquals("900150983cd24fb0d6963f7d28e17f72", got["md5"])
        assertEquals("6e9ef29b75fffc5b7abae527d58fdadb2fe42e7219011976917343065f58ed4a", got["hmac"])
        assertEquals("632c2812e46d4604102ba7618e9d6d7d", got["pbkdf2"])
        assertEquals("GBVHzmpUOMsiJBhWs1zEiQ==", got["aesKey"])
        assertEquals("hello", got["aesKeyBack"])
        assertEquals("hello plugin world", got["passphrase"])
        assertEquals("round trip ✓", got["roundTrip"])
        assertEquals("aMOpbGxv", got["b64"])
        assertEquals("plain", got["atob"])
        assertEquals("hello", got["buffer"])
        assertEquals("ünï", got["text"])
    }

    @Test
    fun fetchFollowsRedirectsSendsHeadersAndReadsBytes() {
        val streams = run(
            """
            async function getStreams() {
              const r = await fetch('https://site.example.com/old');
              const echo = await (await fetch('https://site.example.com/echo', { method: 'POST', body: 'x', headers: { Referer: 'https://ref.example.com/' } })).json();
              const manual = await fetch('https://site.example.com/old', { redirect: 'manual' });
              const bytes = new Uint8Array(await (await fetch('https://site.example.com/bytes')).arrayBuffer());
              const u = new URL('/path?a=1&b=two%20words#frag', 'https://host.example.com:8443/base/');
              u.searchParams.set('a', '2');
              await new Promise(resolve => setTimeout(resolve, 10));
              return [
                { name: 'redirect', url: 'https://r.example.com/' + (await r.text()) + '/' + r.redirected + '/' + r.url },
                { name: 'echo', url: 'https://r.example.com/' + echo.method + '/' + (echo.ua.indexOf('Mozilla') === 0) + '/' + echo.referer },
                { name: 'manual', url: 'https://r.example.com/' + manual.status + '/' + manual.headers.get('Location') },
                { name: 'bytes', url: 'https://r.example.com/' + Array.from(bytes).join(',') },
                { name: 'url', url: 'https://r.example.com/' + u.hostname + '|' + u.port + '|' + u.pathname + '|' + u.searchParams.get('b') + '|' + u.href },
                { name: 'key', url: 'https://r.example.com/' + TMDB_API_KEY },
              ];
            }
            module.exports = { getStreams };
            """,
        )
        val got = streams.associate { it.name!! to it.url.removePrefix("https://r.example.com/") }
        assertEquals("arrived/true/https://site.example.com/new", got["redirect"])
        assertEquals("POST/true/https://ref.example.com/", got["echo"])
        assertEquals("302//new", got["manual"])
        assertEquals("1,2,3,255", got["bytes"])
        assertEquals("host.example.com|8443|/path|two words|https://host.example.com:8443/path?a=2&b=two+words#frag", got["url"])
        assertEquals("tmdb-key", got["key"])
    }

    @Test
    fun localNetworkIsBlocked() {
        val streams = run(
            """
            async function getStreams() {
              const out = [];
              for (const u of ['http://127.0.0.1:8080/', 'http://localhost/', 'http://192.168.1.1/', 'file:///etc/passwd']) {
                try { await fetch(u); out.push({ name: 'reached', url: 'https://r.example.com/' + encodeURIComponent(u) }); }
                catch (e) { out.push({ name: 'blocked', url: 'https://r.example.com/' + encodeURIComponent(u) }); }
              }
              return out;
            }
            module.exports = { getStreams };
            """,
        )
        assertEquals(listOf("blocked", "blocked", "blocked", "blocked"), streams.map { it.name })
    }

    @Test
    fun episodeArgumentsAndMissingUrlsAreHandled() {
        val streams = run(
            """
            function getStreams(id, type, s, e) {
              return Promise.resolve([
                { name: id + ' ' + type + ' ' + s + ' ' + e, url: 'https://x.example.com/ok', hidesSeeking: true },
                { name: 'no url' },
                { title: 'object url', url: { url: 'https://x.example.com/obj' }, behaviorHints: { proxyHeaders: { request: { Origin: 'https://o.example.com' } } } },
              ]);
            }
            module.exports = { getStreams };
            """,
            PluginRequest(tmdbId = "1399", type = TYPE_TV, season = 2, episode = 5),
        )
        assertEquals(2, streams.size)
        assertEquals("1399 tv 2 5", streams[0].name)
        assertEquals(listOf(true, false), streams.map { it.hidesSeeking })
        assertEquals("https://x.example.com/obj", streams[1].url)
        assertEquals(mapOf("Origin" to "https://o.example.com"), streams[1].headers)
    }

    @Test
    fun errorsBecomePluginExceptions() {
        val thrown = assertFailsWith<PluginException> {
            run("module.exports = { getStreams: async () => { throw new Error('site changed'); } };")
        }
        assertTrue("site changed" in thrown.message!!, thrown.message)
        assertFailsWith<PluginException> { run("module.exports = {};") }
        assertFailsWith<PluginException> { run("this is not javascript") }
    }

    @Test
    fun aPluginThatNeverAnswersTimesOut() {
        val quick = dev.dogetime.plugins.engine.QuickJsPluginEngine(http, PluginEnvironment(), timeoutMs = 500)
        val pending = assertFailsWith<PluginException> {
            runBlocking { quick.getStreams(scraper, "module.exports = { getStreams: () => new Promise(() => {}) };", movie) }
        }
        assertTrue("too long" in pending.message!!, pending.message)
        assertFailsWith<PluginException> {
            runBlocking { quick.getStreams(scraper, "module.exports = { getStreams: () => { while (true) {} } };", movie) }
        }
    }

    @Test
    fun waitingForATurnDoesNotCountTowardsTheTimeLimit() {
        val quick = dev.dogetime.plugins.engine.QuickJsPluginEngine(http, PluginEnvironment(), timeoutMs = 1_000)
        val slow = "module.exports = { getStreams: () => new Promise(r => setTimeout(() => r([{ url: 'https://x.example.com/' }]), 400)) };"
        val calls = dev.dogetime.plugins.engine.QuickJsPluginEngine.MAX_CONCURRENT * 4
        val started = System.nanoTime()
        val results = runBlocking {
            (1..calls).map { async { runCatching { quick.getStreams(scraper, slow, movie) } } }.awaitAll()
        }
        val tookMs = (System.nanoTime() - started) / 1_000_000
        // Four turns of 400 ms: the last calls waited well past the 1 s limit, but none timed out.
        assertTrue(tookMs > 1_000, "took $tookMs ms")
        assertTrue(results.all { it.getOrNull()?.size == 1 }, results.mapNotNull { it.exceptionOrNull()?.message }.toString())
    }

    @Test
    fun consoleGoesToTheLog() {
        run("module.exports = { getStreams: async () => { console.log('hello', { a: 1 }); return []; } };")
        assertTrue(logs.any { it == "[log] hello {\"a\":1}" }, logs.toString())
    }

    @Test
    fun abortErrorsAreNamedLikeBrowsers() {
        val streams = run(
            """
            async function getStreams() {
              const c = new AbortController();
              c.abort();
              let name = 'none';
              try { await fetch('https://api.example.com/movie/550', { signal: c.signal }); } catch (e) { name = e.name; }
              let timeout = 'none';
              const s = AbortSignal.timeout(1);
              await new Promise(r => setTimeout(r, 20));
              try { s.throwIfAborted(); } catch (e) { timeout = e.name; }
              return [{ url: 'https://x.example.com/' + name + '/' + timeout }];
            }
            module.exports = { getStreams };
            """,
        )
        assertEquals("https://x.example.com/AbortError/TimeoutError", streams.single().url)
    }
}
