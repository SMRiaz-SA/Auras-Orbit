package com.auras.orbit.artwork;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class VideoActionArtworkPriorityTest {
    @Test
    public void acceptsTmdbOnlyCandidateWithoutProviderFallbackUrls() {
        assertTrue(VideoActionArtworkPriority.hasCandidates(true, Collections.emptyList()));
        assertFalse(VideoActionArtworkPriority.hasCandidates(false, Collections.emptyList()));
    }

    @Test
    public void tmdbStillIsResolvedEvenWhenProviderArtworkListIsEmpty() {
        assertTrue(VideoActionArtworkPriority.shouldResolve("", "tmdb-still",
                false, ""));
    }

    @Test
    public void uncachedEpisodeStillIsResolvedBeforeRetainedSeriesBackground() {
        assertTrue(VideoActionArtworkPriority.shouldResolve("series-background", "",
                true, ""));

        List<String> providerPriority = Arrays.asList(
                "episode-still", "series-background", "series-poster");
        assertFalse("a lower-priority series image cannot block an episode still",
                VideoActionArtworkPriority.shouldKeepCurrent("series-background", "",
                        "series-poster", providerPriority, 0));
    }

    @Test
    public void retainsTmdbOrAnEqualOrHigherPriorityProviderCandidate() {
        List<String> providerPriority = Arrays.asList(
                "episode-still", "series-background", "series-poster");
        assertTrue(VideoActionArtworkPriority.shouldKeepCurrent("tmdb-still", "tmdb-still",
                "series-poster", providerPriority, 0));
        assertTrue(VideoActionArtworkPriority.shouldKeepCurrent("episode-still", "",
                "series-poster", providerPriority, 1));
        assertTrue(VideoActionArtworkPriority.shouldKeepCurrent("other-retained-episode-art", "",
                "series-poster", providerPriority, 1));
    }
}
