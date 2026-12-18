package com.lagradost.cloudstream3.desktop.stremio

/** Exact protocol identity; never substitutes season 1 / episode 1 or title search guesses. */
internal data class StremioPlaybackIdentity private constructor(
    val imdbId: String,
    val season: Int?,
    val episode: Int?,
) {
    val type: String get() = if (season == null) "movie" else "series"
    val videoId: String get() = if (season == null) imdbId else "$imdbId:$season:$episode"

    companion object {
        private val imdbPattern = Regex("tt[0-9]+")
        fun fromCoordinates(imdbId: String?, season: Int?, episode: Int?): StremioPlaybackIdentity? {
            val clean = imdbId?.trim()?.lowercase()?.takeIf(imdbPattern::matches) ?: return null
            if ((season == null) != (episode == null) || (season != null && season < 0) ||
                (episode != null && episode <= 0)
            ) {
                return null
            }
            return StremioPlaybackIdentity(clean, season, episode)
        }

        fun fromPayload(payload: String): StremioPlaybackIdentity? {
            val parts = payload.trim().split(':')
            return when (parts.size) {
                1 -> fromCoordinates(parts[0], null, null)
                3 -> fromCoordinates(
                    parts[0],
                    parts[1].toIntOrNull() ?: return null,
                    parts[2].toIntOrNull() ?: return null,
                )
                else -> null
            }
        }
    }
}
