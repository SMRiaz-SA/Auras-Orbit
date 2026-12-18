package com.auras.orbit.metadata

import com.lagradost.cloudstream3.metaproviders.createOrbitTmdbClient
import com.uwetrottmann.tmdb2.Tmdb
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import retrofit2.Call
import retrofit2.Response

/** Exact-ID, display-only episode stills from official TMDB TV season details. */
class TmdbEpisodeArtworkRepository(
    private val tmdb: Tmdb,
) {
    private val activeCall = AtomicReference<Call<*>?>(null)
    private val cancellationRequested = AtomicBoolean(false)

    constructor() : this(createOrbitTmdbClient())

    fun cancelActiveCall() {
        cancellationRequested.set(true)
        activeCall.getAndSet(null)?.cancel()
    }

    /** Only the provider's current episode coordinates are eligible for display. */
    fun load(seriesId: Int, providerPositions: Set<Long>): Map<Long, String> {
        require(seriesId > 0) { "A positive linked TMDB series ID is required" }
        if (providerPositions.isEmpty()) return emptyMap()
        cancellationRequested.set(false)
        val seasonNumbers = providerPositions.asSequence()
            .map { (it ushr 32).toInt() }
            .filter { it in 0..MAX_SEASON_NUMBER }
            .distinct()
            .sorted()
            .take(MAX_SEASONS)
        val stills = LinkedHashMap<Long, String>()
        for (seasonNumber in seasonNumbers) {
            checkNotCancelled()
            val call = tmdb.tvSeasonsService().season(seriesId, seasonNumber, "en-US")
            activeCall.set(call)
            if (cancellationRequested.get()) call.cancel()
            val season = try {
                call.execute().requireBody()
            } finally {
                activeCall.compareAndSet(call, null)
            }
            checkNotCancelled()
            for (episode in season.episodes.orEmpty()) {
                val episodeNumber = episode.episode_number ?: continue
                if (episodeNumber !in 1..MAX_EPISODE_NUMBER) continue
                val reportedSeason = episode.season_number
                if (reportedSeason != null && reportedSeason != seasonNumber) continue
                val position = positionKey(seasonNumber, episodeNumber)
                if (position !in providerPositions) continue
                val path = episode.still_path?.takeIf(::isSafeStillPath) ?: continue
                stills[position] =
                    "https://image.tmdb.org/t/p/original$path"
                if (stills.size >= MAX_EPISODES) break
            }
            if (stills.size >= MAX_EPISODES) break
        }
        return Collections.unmodifiableMap(stills)
    }

    /** Independent canonical episode evidence, separate from display-only artwork. */
    data class EpisodeEvidence(val title: String, val airDateMs: Long)

    @Throws(IOException::class)
    fun loadEvidence(seriesId: Int, season: Int, number: Int): EpisodeEvidence? {
        if (seriesId <= 0 || season !in 1..MAX_SEASON_NUMBER || number !in 1..MAX_EPISODE_NUMBER) return null
        checkNotCancelled()
        val call = tmdb.tvSeasonsService().season(seriesId, season, "en-US")
        activeCall.set(call)
        if (cancellationRequested.get() || Thread.currentThread().isInterrupted) call.cancel()
        val response = try { call.execute().requireBody() } finally { activeCall.compareAndSet(call, null) }
        checkNotCancelled()
        val exact = response.episodes.orEmpty().filter {
            it.episode_number == number && it.season_number == season
        }.singleOrNull() ?: return null
        return EpisodeEvidence(exact.name.orEmpty(), exact.air_date?.time ?: 0L)
    }

    private fun checkNotCancelled() {
        if (cancellationRequested.get() || Thread.currentThread().isInterrupted) {
            throw IOException("TMDB episode artwork request cancelled")
        }
    }

    private fun <T : Any> Response<T>.requireBody(): T {
        if (!isSuccessful) {
            val code = code()
            errorBody()?.close()
            throw IOException("TMDB episode artwork request failed ($code)")
        }
        return body() ?: throw IOException("TMDB episode artwork response was empty")
    }

    private fun isSafeStillPath(path: String): Boolean = path.length in 2..201
        && path.startsWith('/')
        && path.matches(Regex("/[A-Za-z0-9._/-]{1,200}"))
        && !path.contains("..")

    companion object {
        @JvmStatic
        fun positionKey(season: Int, episode: Int): Long =
            (season.toLong() shl 32) or (episode.toLong() and 0xffffffffL)

        private const val MAX_SEASON_NUMBER = 999
        private const val MAX_EPISODE_NUMBER = 9999
        private const val MAX_SEASONS = 100
        private const val MAX_EPISODES = 5000
    }
}
