package dev.dogetime.data

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import kotlinx.serialization.Serializable

private const val KITSU_BASE_URL = "https://kitsu.app/api/edge"

class KitsuApi(private val client: HttpClient) {

    suspend fun popular(limit: Int = 20, offset: Int = 0): KitsuListResponse =
        client.get("$KITSU_BASE_URL/anime") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("sort", "-userCount")
            parameter("page[limit]", limit)
            parameter("page[offset]", offset)
        }.body()

    suspend fun topRated(limit: Int = 20, offset: Int = 0): KitsuListResponse =
        client.get("$KITSU_BASE_URL/anime") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("sort", "-averageRating")
            parameter("page[limit]", limit)
            parameter("page[offset]", offset)
        }.body()

    suspend fun currentlyAiring(limit: Int = 20, offset: Int = 0): KitsuListResponse =
        client.get("$KITSU_BASE_URL/anime") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("filter[status]", "current")
            parameter("sort", "-userCount")
            parameter("page[limit]", limit)
            parameter("page[offset]", offset)
        }.body()

    /** Anime that started in [season], most followed first. */
    suspend fun season(season: AnimeSeason, limit: Int = 20, offset: Int = 0): KitsuListResponse =
        client.get("$KITSU_BASE_URL/anime") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("filter[season]", season.name)
            parameter("filter[seasonYear]", season.year)
            parameter("sort", "-userCount")
            parameter("page[limit]", limit)
            parameter("page[offset]", offset)
        }.body()

    suspend fun upcoming(limit: Int = 20, offset: Int = 0): KitsuListResponse =
        client.get("$KITSU_BASE_URL/anime") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("filter[status]", "upcoming")
            parameter("sort", "-userCount")
            parameter("page[limit]", limit)
            parameter("page[offset]", offset)
        }.body()

    suspend fun search(query: String, limit: Int = 20, offset: Int = 0): KitsuListResponse =
        client.get("$KITSU_BASE_URL/anime") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("filter[text]", query)
            parameter("page[limit]", limit)
            parameter("page[offset]", offset)
        }.body()

    suspend fun details(kitsuId: Int): KitsuSingleResponse =
        client.get("$KITSU_BASE_URL/anime/$kitsuId") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
        }.body()

    suspend fun episodes(kitsuId: Int, limit: Int = 20, offset: Int = 0): KitsuEpisodeListResponse =
        client.get("$KITSU_BASE_URL/anime/$kitsuId/episodes") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("page[limit]", limit.coerceAtMost(20))
            parameter("page[offset]", offset)
            parameter("sort", "number")
        }.body()

    /** Episodes across all anime, latest air date first (some are dated in the future). */
    suspend fun recentEpisodes(limit: Int = 20, offset: Int = 0): KitsuEpisodeListResponse =
        client.get("$KITSU_BASE_URL/episodes") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("sort", "-airdate")
            parameter("include", "media")
            parameter("page[limit]", limit.coerceAtMost(20))
            parameter("page[offset]", offset)
        }.body()

    /** One anime's episodes, latest air date first; episodes without a date are left out. */
    suspend fun latestEpisodes(kitsuId: Int, limit: Int = 3): KitsuEpisodeListResponse =
        client.get("$KITSU_BASE_URL/episodes") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
            parameter("filter[mediaId]", kitsuId)
            parameter("filter[mediaType]", "Anime")
            parameter("sort", "-airdate")
            parameter("page[limit]", limit.coerceAtMost(20))
        }.body()

    suspend fun genres(kitsuId: Int): KitsuGenreListResponse =
        client.get("$KITSU_BASE_URL/anime/$kitsuId/genres") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
        }.body()

    suspend fun categories(kitsuId: Int): KitsuCategoryListResponse =
        client.get("$KITSU_BASE_URL/anime/$kitsuId/categories") {
            header("User-Agent", "Mozilla/5.0")
            header("Accept", "application/vnd.api+json")
        }.body()
}

/** A quarter of the year, as anime seasons are named: winter starts in January, fall in October. */
data class AnimeSeason(val name: String, val year: Int) {
    companion object {
        /** The season of [isoDate] (`YYYY-MM-DD`). */
        fun of(isoDate: String): AnimeSeason {
            val (year, month) = isoDate.split('-').map { it.toInt() }
            return AnimeSeason(listOf("winter", "spring", "summer", "fall")[(month - 1) / 3], year)
        }
    }
}

@Serializable
data class KitsuListResponse(
    val data: List<KitsuAnimeResource> = emptyList(),
    val meta: KitsuMeta? = null,
)

@Serializable
data class KitsuSingleResponse(
    val data: KitsuAnimeResource,
)

@Serializable
data class KitsuMeta(
    val count: Int? = null,
)

@Serializable
data class KitsuAnimeResource(
    val id: String,
    val type: String = "anime",
    val attributes: KitsuAnimeAttributes,
)

@Serializable
data class KitsuAnimeAttributes(
    val slug: String? = null,
    val synopsis: String? = null,
    val description: String? = null,
    val canonicalTitle: String? = null,
    val titles: Map<String, String?> = emptyMap(),
    val averageRating: String? = null,
    val startDate: String? = null,
    val status: String? = null,
    val posterImage: KitsuImage? = null,
    val coverImage: KitsuImage? = null,
    val episodeCount: Int? = null,
    val episodeLength: Int? = null,
    val subtype: String? = null,
    val ageRatingGuide: String? = null,
    val userCount: Int? = null,
)

@Serializable
data class KitsuImage(
    val tiny: String? = null,
    val small: String? = null,
    val medium: String? = null,
    val large: String? = null,
    val original: String? = null,
)

@Serializable
data class KitsuEpisodeListResponse(
    val data: List<KitsuEpisodeResource> = emptyList(),
    /** The episodes' shows, when asked for with `include=media`. */
    val included: List<KitsuAnimeResource> = emptyList(),
)

@Serializable
data class KitsuEpisodeResource(
    val id: String,
    val attributes: KitsuEpisodeAttributes,
    val relationships: KitsuEpisodeRelationships? = null,
)

@Serializable
data class KitsuEpisodeRelationships(
    val media: KitsuRelationship? = null,
)

@Serializable
data class KitsuRelationship(
    val data: KitsuResourceId? = null,
)

@Serializable
data class KitsuResourceId(
    val type: String,
    val id: String,
)

@Serializable
data class KitsuEpisodeAttributes(
    val canonicalTitle: String? = null,
    val synopsis: String? = null,
    val description: String? = null,
    val seasonNumber: Int? = null,
    val number: Int? = null,
    val airdate: String? = null,
    val length: Int? = null,
    val thumbnail: KitsuImage? = null,
)

@Serializable
data class KitsuGenreListResponse(
    val data: List<KitsuGenreResource> = emptyList(),
)

@Serializable
data class KitsuGenreResource(
    val id: String,
    val attributes: KitsuGenreAttributes,
)

@Serializable
data class KitsuGenreAttributes(
    val name: String,
)

@Serializable
data class KitsuCategoryListResponse(
    val data: List<KitsuCategoryResource> = emptyList(),
)

@Serializable
data class KitsuCategoryResource(
    val id: String,
    val attributes: KitsuCategoryAttributes,
)

@Serializable
data class KitsuCategoryAttributes(
    val title: String,
)
