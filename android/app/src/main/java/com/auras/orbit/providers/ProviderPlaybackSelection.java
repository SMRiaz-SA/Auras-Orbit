package com.auras.orbit.providers;

/** Compares provider-local selections across a details refresh. The caller must also
 * verify the profile, provider registration and details generation. */
public final class ProviderPlaybackSelection {
    private ProviderPlaybackSelection() {}

    public static boolean sameTitle(MediaItem expected, MediaItem current) {
        return expected != null && current != null && expected.kind == current.kind
                && !expected.stableId.isEmpty() && expected.stableId.equals(current.stableId);
    }

    public static boolean sameEpisode(MediaItem expectedTitle, MediaItem currentTitle,
            MediaItem.EpisodeItem expected, MediaItem.EpisodeItem current) {
        return sameTitle(expectedTitle, currentTitle) && currentTitle.kind == MediaKind.SERIES
                && expected != null && current != null && !expected.stableId.isEmpty()
                && expected.stableId.equals(current.stableId);
    }

    public static MediaItem.EpisodeItem findEpisode(MediaItem title, String episodeId) {
        if (title == null || title.kind != MediaKind.SERIES || episodeId == null
                || episodeId.isEmpty()) return null;
        for (MediaItem.EpisodeItem episode : title.episodes) {
            if (episodeId.equals(episode.stableId)) return episode;
        }
        return null;
    }
}
