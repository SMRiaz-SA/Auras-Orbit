package com.lagradost.cloudstream3.desktop.ui.screens.person

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.desktop.ui.screens.details.TmdbEnrichmentService
import com.lagradost.cloudstream3.desktop.ui.screens.details.TmdbRateLimiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A provider claim is evidence to compare, never authority to play or transfer provider data. */
internal enum class FilmographyIdentityResult { VERIFIED, CONFLICT, UNVERIFIED }

internal object FilmographyIdentityVerifier {
    private val imdbPattern = Regex("tt[0-9]{7,8}")

    suspend fun verify(imdbClaim: String?, expectedId: Int, movie: Boolean): FilmographyIdentityResult =
        withContext(Dispatchers.IO) {
            val imdbId = imdbClaim?.trim()?.takeIf { imdbPattern.matches(it) }
                ?: return@withContext FilmographyIdentityResult.UNVERIFIED
            if (expectedId <= 0) return@withContext FilmographyIdentityResult.UNVERIFIED
            try {
                TmdbRateLimiter.acquire()
                val url = "https://api.themoviedb.org/3/find/$imdbId?api_key=${TmdbEnrichmentService.TMDB_API_KEY}&external_source=imdb_id"
                val body = app.get(url, timeout = 7000L).parsedSafe<JsonNode>()
                compare(body, expectedId, movie)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                FilmographyIdentityResult.UNVERIFIED
            }
        }

    fun compare(body: JsonNode?, expectedId: Int, movie: Boolean): FilmographyIdentityResult {
        if (expectedId <= 0 || body == null) return FilmographyIdentityResult.UNVERIFIED
        val movies = body.get("movie_results")?.takeIf { it.isArray }
            ?: return FilmographyIdentityResult.UNVERIFIED
        val series = body.get("tv_results")?.takeIf { it.isArray }
            ?: return FilmographyIdentityResult.UNVERIFIED
        if (movies.size().toLong() + series.size().toLong() != 1L) {
            return FilmographyIdentityResult.UNVERIFIED
        }
        val expected = if (movie) movies else series
        if (expected.size() != 1) return FilmographyIdentityResult.CONFLICT
        val node = expected[0]
        val type = node.get("media_type")
        if (type != null && !type.isNull && type.asText() != (if (movie) "movie" else "tv")) {
            return FilmographyIdentityResult.CONFLICT
        }
        val id = node.get("id")?.takeIf { it.isIntegralNumber && it.canConvertToInt() }
            ?.asInt()?.takeIf { it > 0 } ?: return FilmographyIdentityResult.UNVERIFIED
        return if (id == expectedId) FilmographyIdentityResult.VERIFIED else FilmographyIdentityResult.CONFLICT
    }
}
