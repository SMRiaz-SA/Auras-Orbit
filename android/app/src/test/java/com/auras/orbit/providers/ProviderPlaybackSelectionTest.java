package com.auras.orbit.providers;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public final class ProviderPlaybackSelectionTest {
    private static MediaItem.EpisodeItem episode(String id, int number) {
        return new MediaItem.EpisodeItem(id, "Episode " + number, 1, number,
                "", "", 0, "", 0L, "", "payload");
    }

    private static MediaItem series(String id, MediaItem.EpisodeItem... episodes) {
        return item(id, MediaKind.SERIES, episodes);
    }

    private static MediaItem item(String id, MediaKind kind, MediaItem.EpisodeItem... episodes) {
        return new MediaItem(id, "Title", kind, "", "", "", "", "",
                Collections.emptyList(), 0, "", "", "", Collections.emptyMap(), "",
                Collections.emptyList(), Collections.emptyList(), Arrays.asList(episodes));
    }

    @Test public void refreshedMovieKeepsIdentityButRejectsDifferentTitleOrKind() {
        MediaItem movie = item("movie", MediaKind.MOVIE);
        assertTrue(ProviderPlaybackSelection.sameTitle(movie, item("movie", MediaKind.MOVIE)));
        assertFalse(ProviderPlaybackSelection.sameTitle(movie, item("other", MediaKind.MOVIE)));
        assertFalse(ProviderPlaybackSelection.sameTitle(movie, series("movie")));
        assertFalse(ProviderPlaybackSelection.sameTitle(movie, null));
    }

    @Test public void refreshedDetailsKeepTheSelectedEpisode() {
        MediaItem.EpisodeItem oldEpisode = episode("s1e2", 2);
        MediaItem.EpisodeItem refreshedEpisode = episode("s1e2", 2);
        MediaItem oldTitle = series("series", episode("s1e1", 1), oldEpisode);
        MediaItem refreshed = series("series", episode("s1e1", 1), refreshedEpisode);
        assertTrue(ProviderPlaybackSelection.sameTitle(oldTitle, refreshed));
        assertTrue(ProviderPlaybackSelection.sameEpisode(oldTitle, refreshed,
                oldEpisode, refreshedEpisode));
        assertSame(refreshedEpisode, ProviderPlaybackSelection.findEpisode(refreshed, "s1e2"));
    }

    @Test public void rejectsDifferentTitlesEpisodesAndMissingSelections() {
        MediaItem.EpisodeItem selected = episode("s1e2", 2);
        MediaItem title = series("series", selected);
        assertFalse(ProviderPlaybackSelection.sameTitle(title, series("other", selected)));
        assertFalse(ProviderPlaybackSelection.sameEpisode(title, series("other", selected),
                selected, selected));
        assertFalse(ProviderPlaybackSelection.sameEpisode(title, title, selected, episode("s1e1", 1)));
        assertFalse(ProviderPlaybackSelection.sameEpisode(title, title, selected, null));
        assertNull(ProviderPlaybackSelection.findEpisode(title, "missing"));
    }
}
