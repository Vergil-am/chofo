package dev.dogetime.plugins

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock

/**
 * Builds the query Hayase extensions are called with (Hayase's `TorrentQuery`) from a Kitsu id:
 * ani.zip maps it to AniList and AniDB ids and AniDB's episode ids, and AniList gives the titles
 * and the media details extensions check (format, episode count, status).
 *
 * What's looked up is kept for [CACHE_MS], so the episodes of one show cost one lookup.
 */
internal class AnimeLookup(private val http: HttpClient) {
    private val mutex = Mutex()
    private val cache = mutableMapOf<String, Pair<Long, Anime>>()

    /**
     * The query, as JSON, for episode [episode] of the Kitsu entry [kitsuId] (or the film, when
     * [type] is a movie). Its `__batch` says whether to ask for batches too: for finished series.
     */
    suspend fun query(kitsuId: String, type: String, episode: Int?): String {
        val anime = anime(kitsuId)
        val isMovie = normalizeType(type) == TYPE_MOVIE || anime.format == "MOVIE"
        val ep = if (isMovie) 1 else (episode ?: 1)
        val info = anime.episodes[ep]
        return buildJsonObject {
            put("anilistId", anime.anilistId)
            put("anidbAid", anime.anidbAid)
            put("anidbEid", info?.anidbEid)
            put("titles", buildJsonArray { anime.titles.forEach { add(JsonPrimitive(it)) } })
            put("episode", ep)
            put("absoluteEpisodeNumber", info?.absolute)
            put("episodeCount", anime.episodeCount)
            put("resolution", "")
            put("exclusions", JsonArray(emptyList()))
            put("type", "sub")
            put("format", anime.format)
            put("startYear", anime.startYear)
            put("media", anime.media)
            put("__batch", !isMovie && anime.status == "FINISHED" && (anime.episodeCount ?: 0) > 1)
        }.toString()
    }

    private suspend fun anime(kitsuId: String): Anime = mutex.withLock {
        val now = Clock.System.now().toEpochMilliseconds()
        cache[kitsuId]?.takeIf { now - it.first < CACHE_MS }?.let { return it.second }
        val anime = fetch(kitsuId)
        cache[kitsuId] = now to anime
        anime
    }

    private suspend fun fetch(kitsuId: String): Anime {
        val zip = getJson("https://api.ani.zip/mappings?kitsu_id=$kitsuId")
            ?: throw PluginException("Couldn't match this anime to AniList. Try again later.")
        val mappings = zip["mappings"] as? JsonObject
        val anilistId = mappings?.int("anilist_id")
            ?: throw PluginException("This anime isn't on AniList, which Hayase extensions search by.")
        val episodes = (zip["episodes"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
            val number = key.toIntOrNull() ?: return@mapNotNull null
            val o = value as? JsonObject ?: return@mapNotNull null
            number to EpisodeIds(o.int("anidbEid"), o.int("absoluteEpisodeNumber"))
        }.toMap()
        val media = anilist(anilistId)
        val title = media?.get("title") as? JsonObject
        val zipTitles = zip["titles"] as? JsonObject
        val titles = (
            listOf("romaji", "english", "userPreferred", "native").mapNotNull { title?.str(it) } +
                (media?.get("synonyms") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } +
                listOf("x-jat", "en", "ja").mapNotNull { zipTitles?.str(it) }
            ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (titles.isEmpty()) throw PluginException("Couldn't find this anime's titles.")
        return Anime(
            anilistId = anilistId,
            anidbAid = mappings.int("anidb_id"),
            titles = titles,
            episodes = episodes,
            episodeCount = media?.int("episodes") ?: zip.int("episodeCount"),
            format = media?.str("format") ?: mappings.str("type"),
            status = media?.str("status"),
            startYear = media?.int("seasonYear"),
            media = media ?: JsonNull,
        )
    }

    /** AniList's media [id], in the shape Hayase hands extensions as `query.media`; null if it can't be read. */
    private suspend fun anilist(id: Int): JsonObject? {
        val body = buildJsonObject {
            put("query", ANILIST_QUERY)
            put("variables", buildJsonObject { put("id", id) })
        }.toString()
        val text = try {
            val response = http.post("https://graphql.anilist.co") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            if (!response.status.isSuccess()) return null
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        return runCatching { json.parseToJsonElement(text).jsonObject["data"]?.jsonObject?.get("Media") as? JsonObject }.getOrNull()
    }

    private suspend fun getJson(url: String): JsonObject? = try {
        val response = http.get(url)
        if (response.status.isSuccess()) json.parseToJsonElement(response.bodyAsText()) as? JsonObject else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private data class EpisodeIds(val anidbEid: Int?, val absolute: Int?)

    private data class Anime(
        val anilistId: Int,
        val anidbAid: Int?,
        val titles: List<String>,
        val episodes: Map<Int, EpisodeIds>,
        val episodeCount: Int?,
        val format: String?,
        val status: String?,
        val startYear: Int?,
        val media: JsonElement,
    )

    private companion object {
        const val CACHE_MS = 6 * 60 * 60 * 1000L
        val json = Json { ignoreUnknownKeys = true }
        val ANILIST_QUERY = """
            query (${'$'}id: Int) { Media(id: ${'$'}id, type: ANIME) {
              id idMal format status episodes duration seasonYear isAdult
              title { romaji english native userPreferred } synonyms
              startDate { year month day } endDate { year month day }
            } }
        """.trimIndent()

        fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    }
}
