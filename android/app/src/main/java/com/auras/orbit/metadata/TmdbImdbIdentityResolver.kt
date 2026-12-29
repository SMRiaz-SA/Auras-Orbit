package com.auras.orbit.metadata

import com.lagradost.cloudstream3.metaproviders.createOrbitTmdbClient
import com.uwetrottmann.tmdb2.Tmdb
import com.uwetrottmann.tmdb2.entities.FindResults
import com.uwetrottmann.tmdb2.enumerations.ExternalSource
import retrofit2.Call
import java.io.IOException
import java.util.Collections

/** Resolves an IMDb title ID to one exact, typed TMDb movie or TV-series ID. */
class TmdbImdbIdentityResolver internal constructor(
    private val source: TmdbImdbIdentitySource,
) {
    constructor() : this(RetrofitTmdbImdbIdentitySource(createOrbitTmdbClient()))

    constructor(tmdb: Tmdb) : this(RetrofitTmdbImdbIdentitySource(tmdb))

    /** Returns null when TMDb has no single result of the requested kind. */
    @Throws(IOException::class)
    fun resolve(imdbId: String, kind: String): Int? = resolve(imdbId, kind, null)

    @Throws(IOException::class)
    internal fun resolve(
        imdbId: String,
        kind: String,
        cancellation: TmdbLookupCancellation?,
    ): Int? = exactTmdbId(findCandidates(imdbId, kind, cancellation), kind)

    /** True = one matching typed work, false = a conflicting typed work, null = no proof. */
    @Throws(IOException::class)
    fun compare(imdbId: String, kind: String, expectedId: Int): Boolean? {
        require(expectedId > 0) { "A positive expected title ID is required" }
        val typedCandidates = findCandidates(imdbId, kind, null)
            .asSequence()
            .filter { (it.kind == MOVIE || it.kind == SERIES) && it.id?.let { id -> id > 0 } == true }
            .toList()
        val candidates = typedCandidates
            .asSequence()
            .filter { it.kind == kind }
            .mapNotNull { it.id?.takeIf { id -> id > 0 } }
            .distinct()
            .toList()
        if (candidates.size != 1) return if (candidates.isEmpty() && typedCandidates.isNotEmpty()) false else null
        return candidates.single() == expectedId
    }

    private fun findCandidates(imdbId: String, kind: String,
                               cancellation: TmdbLookupCancellation?): List<TmdbExternalIdCandidate> {
        require(IMDB_ID.matches(imdbId) && (kind == MOVIE || kind == SERIES)) {
            "A validated IMDb ID and movie or TV kind are required"
        }
        cancellation?.ensureActive()
        val response = source.find(imdbId, cancellation)
        if (response.statusCode == 429) {
            throw TmdbImdbIdentityFailure.RateLimited(response.retryAfterHeader)
        }
        if (response.statusCode !in 200..299) {
            throw TmdbImdbIdentityFailure.HttpStatus(response.statusCode)
        }
        return response.candidates
    }

    private fun exactTmdbId(candidates: List<TmdbExternalIdCandidate>, kind: String): Int? {
        val ids = candidates.asSequence()
            .filter { it.kind == kind }
            .mapNotNull { it.id?.takeIf { id -> id > 0 } }
            .distinct()
            .toList()
        return ids.singleOrNull()
    }

    private companion object {
        const val MOVIE = "MOVIE"
        const val SERIES = "SERIES"
        val IMDB_ID = Regex("tt[0-9]{7,8}")
    }
}

internal interface TmdbLookupCancellation {
    @Throws(IOException::class)
    fun ensureActive()

    @Throws(IOException::class)
    fun attach(cancelCall: () -> Unit)

    fun detach(cancelCall: () -> Unit)
}

internal fun interface TmdbImdbIdentitySource {
    @Throws(IOException::class)
    fun find(imdbId: String, cancellation: TmdbLookupCancellation?): TmdbExternalIdResponse
}

internal data class TmdbExternalIdCandidate(val id: Int?, val kind: String)

internal data class TmdbExternalIdResponse(
    val statusCode: Int,
    val candidates: List<TmdbExternalIdCandidate> = emptyList(),
    val retryAfterHeader: String? = null,
)

sealed class TmdbImdbIdentityFailure(
    message: String,
    val statusCode: Int?,
    cause: Throwable? = null,
) : IOException(message, cause) {
    class RateLimited(val retryAfterHeader: String?) :
        TmdbImdbIdentityFailure("TMDb IMDb lookup was rate limited (429)", 429) {
        val retryAfterSeconds: Long? = retryAfterHeader?.trim()?.toLongOrNull()
            ?.takeIf { it >= 0L }
    }

    class HttpStatus(statusCode: Int) :
        TmdbImdbIdentityFailure("TMDb IMDb lookup failed ($statusCode)", statusCode)
}

private class RetrofitTmdbImdbIdentitySource(
    private val tmdb: Tmdb,
) : TmdbImdbIdentitySource {
    override fun find(
        imdbId: String,
        cancellation: TmdbLookupCancellation?,
    ): TmdbExternalIdResponse {
        val call: Call<FindResults> = tmdb.findService().find(
            imdbId, ExternalSource.IMDB_ID, "en-US")
        val cancelCall = { call.cancel() }
        cancellation?.attach(cancelCall)
        val response = try {
            cancellation?.ensureActive()
            call.execute()
        } finally {
            cancellation?.detach(cancelCall)
        }
        if (!response.isSuccessful) response.errorBody()?.close()
        val body = if (response.isSuccessful) response.body() else null
        val candidates = ArrayList<TmdbExternalIdCandidate>()
        if (body != null) {
            body.movie_results.orEmpty().forEach { result ->
                candidates.add(TmdbExternalIdCandidate(
                    result.id,
                    if (result.media_type == null || result.media_type == "movie") MOVIE else OTHER,
                ))
            }
            body.tv_results.orEmpty().forEach { result ->
                candidates.add(TmdbExternalIdCandidate(
                    result.id,
                    if (result.media_type == null || result.media_type == "tv") SERIES else OTHER,
                ))
            }
        }
        return TmdbExternalIdResponse(response.code(), Collections.unmodifiableList(candidates),
            response.headers()["Retry-After"])
    }

    private companion object {
        const val MOVIE = "MOVIE"
        const val SERIES = "SERIES"
        const val OTHER = "OTHER"
    }
}
