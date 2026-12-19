package dev.dogetime.plugins

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HayaseTest {
    private class MemoryStorage : PluginStorage {
        val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private val manifest = """
        [
          {"manifestVersion":2,"name":"Fake Nyaa","id":"fake-nyaa","version":"1.2.0","type":"torrent","accuracy":"medium",
           "languages":["US"],"icon":"https://x.example.com/i.png","code":"https://ext.example.com/dist/nyaa.js",
           "options":{"sortByDate":{"type":"boolean","description":"Sort","default":true}}},
          {"manifestVersion":2,"name":"Usenet","id":"nzb","version":"1","type":"nzb","code":"https://ext.example.com/dist/nzb.js"}
        ]
    """.trimIndent()

    // Shaped like an esbuild bundle: `export { x as default }`.
    private val extension = """
        var BASE = 'https://search.example.com';
        async function search (query, options, kind) {
          const res = await query.fetch(BASE + '/?q=' + encodeURIComponent(query.titles[0]) + '&ep=' + query.episode + '&kind=' + kind + '&aid=' + query.anidbAid + '&eid=' + query.anidbEid + '&sort=' + options.sortByDate);
          const rows = await res.json();
          return rows.map(r => ({ title: r.t, link: r.link, hash: r.h, seeders: r.s, leechers: 0, downloads: 0, size: r.size, date: new Date(0), accuracy: 'medium', type: kind === 'batch' ? 'batch' : undefined }));
        }
        var fake_default = {
          single (query, options) { return search(query, options, 'single') },
          batch (query, options) { return search(query, options, 'batch') },
        };
        export {
          fake_default as default
        };
    """.trimIndent()

    private val requested: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    @Volatile private var anilistBody: String? = null

    private val http = HttpClient(
        MockEngine { request: HttpRequestData ->
            val url = request.url.toString()
            requested += url
            when {
                url == "https://ext.example.com/index.json" -> respond(manifest)
                url == "https://ext.example.com/dist/nyaa.js" -> respond(extension)
                url == "https://api.ani.zip/mappings?kitsu_id=46474" -> respond(
                    """{"titles":{"x-jat":"Sousou no Frieren","en":"Frieren"},"episodeCount":28,
                       "episodes":{"1":{"anidbEid":271418,"absoluteEpisodeNumber":1},"2":{"anidbEid":271419,"absoluteEpisodeNumber":2}},
                       "mappings":{"kitsu_id":46474,"anilist_id":154587,"anidb_id":17617,"type":"TV"}}""",
                )
                url == "https://graphql.anilist.co" -> {
                    anilistBody = (request.body as TextContent).text
                    respond(
                        """{"data":{"Media":{"id":154587,"format":"TV","status":"FINISHED","episodes":28,"duration":24,"seasonYear":2023,
                           "title":{"romaji":"Sousou no Frieren","english":"Frieren: Beyond Journey's End","native":"葬送のフリーレン","userPreferred":"Sousou no Frieren"},
                           "synonyms":["Frieren at the Funeral"]}}}""",
                    )
                }
                url.startsWith("https://search.example.com/") && "kind=single" in url -> respond(
                    """[{"t":"[SubsPlease] Sousou no Frieren - 02 (1080p)","link":"https://search.example.com/download/1.torrent","h":"AAAA1111","s":120,"size":1450000000},
                        {"t":"[Dupe] same hash","link":"magnet:?xt=urn:btih:aaaa1111","s":1}]""",
                )
                url.startsWith("https://search.example.com/") && "kind=batch" in url -> respond(
                    """[{"t":"[Group] Sousou no Frieren (01-28) [1080p]","link":"magnet:?xt=urn:btih:bbbb2222&tr=udp%3A%2F%2Ft.example.com","s":40,"size":30000000000}]""",
                )
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        },
    )

    private val manager = PluginManager(http, MemoryStorage(), createPluginEngine(http, PluginEnvironment()), CoroutineScope(SupervisorJob() + Dispatchers.Default))

    @Test
    fun installsAHayaseManifestAndSearchesAnAnimeEpisode() = runBlocking {
        val repo = manager.addRepository("https://ext.example.com/index.json")
        assertEquals("ext.example.com", repo.name)
        val scrapers = manager.state.value.scrapers
        assertEquals(listOf("Fake Nyaa"), scrapers.map { it.name }, "NZB extensions are left out")
        val nyaa = scrapers.single()
        assertTrue(nyaa.isHayase)
        assertEquals("""{"sortByDate":true}""", nyaa.options)

        // Not offered for regular TV, only anime.
        assertEquals(emptyList(), manager.scrapersFor(TYPE_TV).map { it.name })
        assertEquals(listOf("Fake Nyaa"), manager.scrapersFor(TYPE_TV, isAnime = true).map { it.name })
        assertEquals(emptyList(), manager.streams(nyaa.key, PluginRequest("1396", TYPE_TV, 1, 2)))

        val streams = manager.streams(nyaa.key, PluginRequest("46474", TYPE_TV, 1, 2, kitsuId = "46474"))
        assertEquals(listOf("aaaa1111", "bbbb2222"), streams.map { it.infoHash })

        val single = streams[0]
        assertTrue(single.url.startsWith("magnet:?xt=urn:btih:aaaa1111&dn="), single.url)
        assertTrue("&tr=" in single.url, "a magnet without trackers gets some")
        assertEquals("[SubsPlease] Sousou no Frieren - 02 (1080p)", single.name)
        assertEquals(120, single.seeders)
        assertEquals("1.35 GB", single.size)

        val batch = streams[1]
        assertEquals("magnet:?xt=urn:btih:bbbb2222&tr=udp%3A%2F%2Ft.example.com", batch.url)
        assertEquals("Batch", batch.title)

        val search = requested.firstOrNull { "kind=single" in it } ?: error(requested.toString())
        assertTrue("q=Sousou%20no%20Frieren" in search, search)
        assertTrue("ep=2" in search && "aid=17617" in search && "eid=271419" in search && "sort=true" in search, search)
        assertTrue(anilistBody!!.contains("154587"))
    }

    @Test
    fun convertsEsModuleExports() {
        val code = dev.dogetime.plugins.engine.QuickJsPluginEngine.esModuleToCommonJs(
            "export default new class X { single () {} }\nexport const helper = 1;\nexport { a as default, b };",
        )
        assertEquals(
            "module.exports.default = new class X { single () {} }\nconst helper = 1;\nmodule.exports.default = a;",
            code,
        )
    }
}
