package dev.dogetime.plugins.engine

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.alias.asyncFunc
import com.dokar.quickjs.alias.func
import dev.dogetime.plugins.PluginEngine
import dev.dogetime.plugins.PluginEnvironment
import dev.dogetime.plugins.PluginException
import dev.dogetime.plugins.PluginRequest
import dev.dogetime.plugins.PluginScraper
import dev.dogetime.plugins.PluginStream
import dev.dogetime.plugins.PluginSubtitle
import io.ktor.client.HttpClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.Executors

/**
 * Runs each plugin call in a fresh QuickJS runtime: nothing is shared between plugins or between
 * calls. Calls are limited to [MAX_CONCURRENT] at once and [TIMEOUT_MS] each. The time limit starts
 * when a call gets its turn, so waiting behind other plugins never counts against it.
 */
internal class QuickJsPluginEngine(
    http: HttpClient,
    private val environment: PluginEnvironment,
    private val timeoutMs: Long = TIMEOUT_MS,
) : PluginEngine {
    private val fetchClient = FetchBridge.clientFrom(http)
    private val semaphore = Semaphore(MAX_CONCURRENT)

    override suspend fun getStreams(scraper: PluginScraper, code: String, request: PluginRequest): List<PluginStream> =
        semaphore.withPermit {
            withContext(dispatcher) {
                try {
                    withTimeout(timeoutMs) { run(scraper, code, request) }
                } catch (e: TimeoutCancellationException) {
                    throw PluginException("${scraper.name} took too long to answer.", e)
                }
            }
        }

    private suspend fun run(scraper: PluginScraper, code: String, request: PluginRequest): List<PluginStream> {
        val fetch = FetchBridge(fetchClient)
        val dom = DomBridge()
        val result = CompletableDeferred<String>()
        val raw = try {
            val js = createRuntime()
            try {
                with(js) {
                    evaluationTimeoutMillis = timeoutMs
                    memoryLimit = MEMORY_LIMIT_BYTES
                    bind(scraper, fetch, dom, result)
                    evaluate<Any?>(Polyfill.source, "polyfill.js", false)
                    evaluate<Any?>(globals(scraper), "globals.js", false)
                    evaluate<Any?>(wrapModule(code), "${scraper.id}.js", false)
                    evaluate<Any?>(callScript(request), "call.js", false)
                    result.await()
                }
            } finally {
                closeRuntime(js)
            }
        } catch (e: QuickJsException) {
            throw PluginException("${scraper.name} failed: ${e.message}", e)
        }
        return parseStreams(raw)
    }

    /**
     * quickjs-kt (1.1.0) keeps some JNI class references in process-wide slots that every
     * runtime replaces as it starts, and frees as it closes. Two runtimes starting or closing at
     * once on different threads free the same reference twice: Android aborts the app ("JNI
     * ERROR: invalid global reference ... in call to DeleteGlobalRef from initGlobals"), first
     * seen with several plugins at once on a TV. So runtimes start and close one at a time; the
     * plugins still run side by side.
     */
    private fun createRuntime(): QuickJs = synchronized(runtimeLifecycleLock) { QuickJs.create(dispatcher) }

    private fun closeRuntime(js: QuickJs) = synchronized(runtimeLifecycleLock) { js.close() }

    private fun QuickJs.bind(scraper: PluginScraper, fetch: FetchBridge, dom: DomBridge, result: CompletableDeferred<String>) {
        func("__host_log") { args -> environment.log(scraper.key, "[${args.str(0)}] ${args.str(1)}"); null }
        func("__host_done") { args -> result.complete(args.str(0)); null }
        func("__host_fail") { args -> result.completeExceptionally(PluginException("${scraper.name} failed: ${args.str(0)}")); null }
        asyncFunc("__host_sleep") { args -> delay(args.long(0).coerceIn(0, timeoutMs)); null }

        asyncFunc("__host_fetch") { args ->
            fetch.fetch(args.str(0), args.str(1), args.str(2), args.str(3), args.str(4), args.str(5))
        }
        func("__host_fetch_body") { args -> fetch.body(args.long(0).toInt()) }
        func("__host_url_parse") { args -> parseUrl(args.str(0), args.str(1)) }

        func("__host_digest") { args -> CryptoBridge.digest(args.str(0), args.str(1)) }
        func("__host_hmac") { args -> CryptoBridge.hmac(args.str(0), args.str(1), args.str(2)) }
        func("__host_pbkdf2") { args ->
            CryptoBridge.pbkdf2(args.str(0), args.str(1), args.str(2), args.long(3).toInt(), args.long(4).toInt())
        }
        func("__host_aes") { args -> CryptoBridge.aes(args[0] == true, args.str(1), args.str(2), args.str(3), args.str(4)) }
        func("__host_random") { args -> CryptoBridge.randomHex(args.long(0).toInt()) }

        func("__host_dom_load") { args -> dom.load(args.str(0)) }
        func("__host_dom_fragment") { args -> dom.fragment(args.str(0)) }
        func("__host_dom_find") { args -> dom.find(args.str(0), args.str(1)) }
        func("__host_dom_rel") { args -> dom.rel(args.str(0), args.str(1), args.str(2)) }
        func("__host_dom_text") { args -> dom.text(args.str(0)) }
        func("__host_dom_html") { args -> dom.html(args.long(0).toInt(), args[1] == true) }
        func("__host_dom_attr") { args -> dom.attr(args.long(0).toInt(), args.str(1)) }
        func("__host_dom_attrs") { args -> dom.attrs(args.long(0).toInt()) }
        func("__host_dom_tag") { args -> dom.tag(args.long(0).toInt()) }
        func("__host_dom_index") { args -> dom.index(args.long(0).toInt()) }
        func("__host_dom_is") { args -> dom.matchesId(args.long(0).toInt(), args.str(1)) }
    }

    private fun globals(scraper: PluginScraper): String {
        val values = buildJsonObject {
            put("TMDB_API_KEY", environment.tmdbApiKey)
            put("SCRAPER_ID", scraper.id)
        }
        return """
            (function (g) {
              var v = $values;
              g.TMDB_API_KEY = v.TMDB_API_KEY;
              g.SCRAPER_ID = v.SCRAPER_ID;
              g.SCRAPER_SETTINGS = {};
            })(globalThis);
        """.trimIndent()
    }

    // CommonJS, as plugins are bundled: they assign `module.exports = { getStreams }`.
    private fun wrapModule(code: String): String =
        "var module = { exports: {} }; var exports = module.exports;\n" +
            "(function (module, exports, require) {\n$code\n})(module, exports, require);\n"

    private fun callScript(request: PluginRequest): String {
        val args = buildJsonObject {
            put("tmdbId", request.tmdbId)
            put("mediaType", request.type)
            put("season", request.season?.let(::JsonPrimitive) ?: JsonNull)
            put("episode", request.episode?.let(::JsonPrimitive) ?: JsonNull)
        }
        return """
            (async function () {
              var a = $args;
              try {
                var fn = (module.exports && module.exports.getStreams) || module.exports.default && module.exports.default.getStreams || globalThis.getStreams;
                if (typeof fn !== 'function') throw new Error("the plugin doesn't export getStreams");
                var r = await fn(a.tmdbId, a.mediaType, a.season === null ? undefined : a.season, a.episode === null ? undefined : a.episode);
                __host_done(JSON.stringify(Array.isArray(r) ? r : []));
              } catch (e) {
                __host_fail(e && e.message ? e.message : String(e));
              }
            })();
        """.trimIndent()
    }

    companion object {
        // Plugins mostly wait on the network, so a dozen at once keeps a long list moving.
        const val MAX_CONCURRENT = 12
        private val runtimeLifecycleLock = Any()
        const val TIMEOUT_MS = 30_000L
        private const val MEMORY_LIMIT_BYTES = 256L * 1024 * 1024

        private val dispatcher = Executors.newFixedThreadPool(MAX_CONCURRENT) { r ->
            Thread(r, "nuvio-plugin").apply { isDaemon = true }
        }.asCoroutineDispatcher()

        private val json = Json { ignoreUnknownKeys = true }

        /** Reads the JSON array `getStreams` resolved to. Entries without a URL are dropped. */
        internal fun parseStreams(raw: String): List<PluginStream> {
            val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
            return array.mapNotNull { element ->
                val o = element as? JsonObject ?: return@mapNotNull null
                val url = when (val u = o["url"]) {
                    is JsonPrimitive -> u.contentOrNull
                    is JsonObject -> u.string("url")
                    else -> null
                }?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val proxyHeaders = ((o["behaviorHints"] as? JsonObject)?.get("proxyHeaders") as? JsonObject)?.get("request")
                PluginStream(
                    url = url,
                    name = o.string("name"),
                    title = o.string("title") ?: o.string("description"),
                    quality = o.string("quality"),
                    size = o.string("size"),
                    language = o.string("language") ?: o.string("lang"),
                    provider = o.string("provider"),
                    type = o.string("type"),
                    seeders = (o["seeders"] as? JsonPrimitive)?.intOrNull ?: o.string("seeders")?.toIntOrNull(),
                    infoHash = o.string("infoHash"),
                    headers = o["headers"].stringMap().ifEmpty { proxyHeaders.stringMap() },
                    subtitles = (o["subtitles"] as? JsonArray).orEmpty().mapNotNull { s ->
                        val so = s as? JsonObject ?: return@mapNotNull null
                        PluginSubtitle(
                            url = so.string("url") ?: return@mapNotNull null,
                            language = so.string("language") ?: so.string("lang") ?: "Unknown",
                            name = so.string("name") ?: so.string("label"),
                            headers = so["headers"].stringMap(),
                        )
                    },
                )
            }
        }

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("[object") }

        private fun JsonElement?.stringMap(): Map<String, String> =
            (this as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap().orEmpty()

        private fun Array<Any?>.str(i: Int): String = getOrNull(i)?.toString() ?: ""
        private fun Array<Any?>.long(i: Int): Long = (getOrNull(i) as? Number)?.toLong() ?: 0L
    }
}
