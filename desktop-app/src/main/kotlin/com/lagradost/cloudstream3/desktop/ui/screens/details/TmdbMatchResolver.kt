package com.lagradost.cloudstream3.desktop.ui.screens.details

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.desktop.utils.StringUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object TmdbMatchResolver {

    data class TmdbMatch(val id: Int, val isMovie: Boolean)

    suspend fun resolve(
        loaded: LoadResponse,
        cleanName: String,
        isAnime: Boolean,
        isTv: Boolean,
        tempYear: Int?,
        directTmdbId: Int?,
        directImdbId: String?,
        apiKey: String,
    ): TmdbMatch? = withContext(Dispatchers.IO) {
        val isExplicitMovie = loaded.type == TvType.Movie || loaded.type == TvType.AnimeMovie
        val isExplicitTv = loaded.type in setOf(TvType.TvSeries, TvType.Anime, TvType.AsianDrama, TvType.Cartoon)

        var resolvedMatchId: Int? = null
        var resolvedIsMovie = isExplicitMovie

        // A claimed IMDb ID must resolve to exactly one typed result. Never let a
        // conflicting claim fall through to a popularity-ranked title search.
        if (directImdbId != null) {
            if (!Regex("tt[0-9]{7,8}").matches(directImdbId)) return@withContext null
            TmdbRateLimiter.acquire()
            val findUrl = "https://api.themoviedb.org/3/find/$directImdbId?api_key=$apiKey&external_source=imdb_id"
            val findData = app.get(findUrl).parsedSafe<JsonNode>() ?: return@withContext null
            val movies = findData.get("movie_results")?.takeIf { it.isArray } ?: return@withContext null
            val series = findData.get("tv_results")?.takeIf { it.isArray } ?: return@withContext null
            if (movies.size().toLong() + series.size().toLong() != 1L) return@withContext null
            resolvedIsMovie = movies.size() == 1
            if ((isExplicitMovie && !resolvedIsMovie) || (isExplicitTv && resolvedIsMovie)) {
                return@withContext null
            }
            val node = if (resolvedIsMovie) movies[0] else series[0]
            val mediaType = node.get("media_type")
            if (mediaType != null && !mediaType.isNull &&
                mediaType.asText() != (if (resolvedIsMovie) "movie" else "tv")
            ) {
                return@withContext null
            }
            val candidateTitle = node.get(if (resolvedIsMovie) "title" else "name")?.asText()
                ?: return@withContext null
            val candidateYear = node.get(if (resolvedIsMovie) "release_date" else "first_air_date")
                ?.asText()?.take(4)?.toIntOrNull()
            if ((resolvedIsMovie && tempYear != null && candidateYear != null && tempYear != candidateYear) ||
                !StringUtils.isTitleMatch(cleanName, candidateTitle, tempYear, candidateYear, isTv = !resolvedIsMovie)
            ) {
                return@withContext null
            }
            resolvedMatchId = node.get("id")?.takeIf { it.isIntegralNumber && it.canConvertToInt() }
                ?.asInt()?.takeIf { it > 0 } ?: return@withContext null
            if (directTmdbId != null && directTmdbId != resolvedMatchId) return@withContext null
        }

        // A direct TMDB claim still requires response identity/title validation in enrichment.
        if (resolvedMatchId == null && directTmdbId != null) {
            if (directTmdbId <= 0) return@withContext null
            resolvedMatchId = directTmdbId
        }

        // One complete canonical title/year lookup. Do not hide an ambiguous result
        // by retrying with a truncated title or different popularity ranking.
        if (resolvedMatchId == null) {
            if (tempYear == null || cleanName.isBlank()) return@withContext null
            val endpoint = if (isExplicitMovie) {
                "movie"
            } else if (isExplicitTv) {
                "tv"
            } else {
                "multi"
            }
            val query = java.net.URLEncoder.encode(cleanName, "UTF-8")
            val yearParam = when (endpoint) {
                "movie" -> "&year=$tempYear"
                "tv" -> "&first_air_date_year=$tempYear"
                else -> ""
            }
            TmdbRateLimiter.acquire()
            val page = app.get("https://api.themoviedb.org/3/search/$endpoint?api_key=$apiKey&query=$query&page=1&language=en-US$yearParam").parsedSafe<JsonNode>()
            val match = findUniqueMatch(page, loaded.type, isAnime, tempYear, cleanName) ?: return@withContext null
            resolvedMatchId = match.get("id").asInt()
            resolvedIsMovie = when (match.get("media_type")?.asText()) {
                "movie" -> true
                "tv" -> false
                else -> match.hasNonNull("title") && !match.hasNonNull("name")
            }
        }

        if (resolvedMatchId != null) TmdbMatch(resolvedMatchId, resolvedIsMovie) else null
    }

    /** Automatic display enrichment is conservative: no popularity-based remake selection. */
    internal fun findUniqueMatch(
        page: JsonNode?,
        loadedType: TvType,
        isAnime: Boolean,
        year: Int?,
        canonicalTitle: String,
    ): JsonNode? {
        if (year == null || page == null) return null
        if (page.get("page")?.takeIf { it.isIntegralNumber }?.asInt() != 1 ||
            page.get("total_pages")?.takeIf { it.isIntegralNumber }?.asInt() != 1
        ) {
            return null
        }
        val results = page.get("results")?.takeIf { it.isArray && it.size() <= 20 } ?: return null
        if (page.get("total_results")?.takeIf { it.isIntegralNumber }?.asInt() != results.size()) return null
        val explicitMovie = loadedType == TvType.Movie || loadedType == TvType.AnimeMovie
        val explicitTv = loadedType in setOf(TvType.TvSeries, TvType.Anime, TvType.AsianDrama, TvType.Cartoon)
        fun normalize(title: String) = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit)
        val expected = normalize(canonicalTitle)
        if (expected.isEmpty()) return null
        val matches = results.filter { node ->
            val id = node.get("id")?.takeIf { it.isIntegralNumber && it.canConvertToInt() }?.asInt()
            val type = node.get("media_type")?.takeUnless { it.isNull }?.asText()
                ?: when {
                    node.hasNonNull("title") && !node.hasNonNull("name") -> "movie"
                    node.hasNonNull("name") && !node.hasNonNull("title") -> "tv"
                    else -> null
                }
            if (id == null || id <= 0 || type !in setOf("movie", "tv") ||
                (explicitMovie && type != "movie") || (explicitTv && type != "tv")
            ) {
                return@filter false
            }
            val names = if (type == "movie") listOf("title", "original_title") else listOf("name", "original_name")
            val date = node.get(if (type == "movie") "release_date" else "first_air_date")?.asText()
            if (date?.take(4)?.toIntOrNull() != year ||
                names.none { field -> node.get(field)?.takeIf { it.isTextual }?.asText()?.let { normalize(it) == expected } == true }
            ) {
                return@filter false
            }
            !isAnime || node.get("genre_ids")?.any { it.asInt() == 16 } == true
        }
        return matches.singleOrNull()
    }
}
