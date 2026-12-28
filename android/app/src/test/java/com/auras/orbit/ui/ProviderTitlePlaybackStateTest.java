package com.auras.orbit.ui;

import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public final class ProviderTitlePlaybackStateTest {
    @Test public void unfinishedMovieUsesResumeAndItsSavedPosition() {
        MediaItem movie = movie();
        ProviderTitlePlaybackState.Progress progress = progress(
                movie, "", -1, -1, 84_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection =
                ProviderTitlePlaybackState.resolve(movie, progress, Collections.emptySet());

        assertEquals("Resume", selection.buttonLabel);
        assertTrue(selection.resume);
        assertEquals(84_000L, ProviderTitlePlaybackState.startPositionMs(
                movie, progress, null, false, Collections.emptySet()));
    }

    @Test public void completedMovieStartsAtZero() {
        MediaItem movie = movie();
        ProviderTitlePlaybackState.Progress progress = progress(
                movie, "", -1, -1, 120_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection =
                ProviderTitlePlaybackState.resolve(movie, progress, Collections.emptySet());

        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
        assertEquals(0L, ProviderTitlePlaybackState.startPositionMs(
                movie, progress, null, false, Collections.emptySet()));
    }

    @Test public void unfinishedSeriesSelectsAndLabelsTheSavedEpisode() {
        MediaItem.EpisodeItem episode = episode("episode-205", 2, 5, "sub", "payload-205");
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"), episode));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-205", selection.episode.stableId);
        assertEquals("Resume", selection.buttonLabel);
        assertTrue(selection.resume);
    }

    @Test public void zeroPositionSavedEpisodeIdentitySelectsEpisodeAndUsesPlay() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205", 2, 5, "sub", "payload-205")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205", 2, 5, 0L, 120_000L, "NONE");

        assertTrue(ProviderTitlePlaybackState.hasSeriesPlaybackReference(series, progress));
        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-205", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
    }

    @Test public void zeroPositionWithoutEpisodeIdentityUsesFirstPlayableEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205", 2, 5, "sub", "payload-205")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "", -1, -1, 0L, 120_000L, "NONE");

        assertFalse(ProviderTitlePlaybackState.hasSeriesPlaybackReference(series, progress));
        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-101", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
    }

    @Test public void ninetyPercentProgressSelectsNextEpisodeInSameVariant() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205", 2, 5, "sub", "payload-205"),
                episode("episode-206-dub", 2, 6, "dub", "payload-206-dub"),
                episode("episode-206-sub", 2, 6, "sub", "payload-206-sub")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205", 2, 5, 108_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-206-sub", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
    }

    @Test public void completedPlaybackRowStillAdvancesFromSavedEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-102", 1, 2, "sub", "payload-102")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-101", 1, 1, 120_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-102", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
    }

    @Test public void completedUnavailableEpisodeAdvancesToNextPlayableEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-102", 1, 2, "sub", ""),
                episode("episode-103-dub", 1, 3, "dub", "payload-103-dub"),
                episode("episode-103-sub", 1, 3, "sub", "payload-103-sub")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-102", 1, 2, 108_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-103-sub", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
    }

    @Test public void markedWatchedEpisodeSelectsNextPlayableEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205", 2, 5, "sub", "payload-205"),
                episode("episode-206", 2, 6, "sub", "payload-206")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.singleton("episode-205"));

        assertEquals("episode-206", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
    }

    @Test public void clearingSavedEpisodeWatchedStateRestoresResumeTarget() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-102", 1, 2, "sub", "payload-102")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-101", 1, 1, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection whileWatched = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.singleton("episode-101"));
        ProviderTitlePlaybackState.Selection afterClearingWatched =
                ProviderTitlePlaybackState.resolve(series, progress, Collections.emptySet());

        assertEquals("episode-102", whileWatched.episode.stableId);
        assertEquals("Play", whileWatched.buttonLabel);
        assertEquals("episode-101", afterClearingWatched.episode.stableId);
        assertEquals("Resume", afterClearingWatched.buttonLabel);
        assertTrue(afterClearingWatched.resume);
    }

    @Test public void noHistorySelectsFirstUnwatchedPlayableEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-102", 1, 2, "sub", "payload-102")));

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, null, Collections.singleton("episode-101"));

        assertEquals("episode-102", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
    }

    @Test public void noHistoryWithAllPlayableEpisodesWatchedFallsBackToFirstPlayable() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-102", 1, 2, "sub", "payload-102")));

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, null, new HashSet<>(Arrays.asList("episode-101", "episode-102")));

        assertEquals("episode-101", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
    }

    @Test public void watchedTargetResolutionPreservesValidUnwatchedManualSelection() {
        MediaItem.EpisodeItem manualTarget = episode(
                "episode-103", 1, 3, "sub", "payload-103");
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                manualTarget));

        MediaItem.EpisodeItem target = ProviderTitlePlaybackState.resolveWatchedEpisodeTarget(
                series, manualTarget, Collections.singleton("episode-101"));

        assertSame(manualTarget, target);
    }

    @Test public void watchedTargetAdvancesToNextUnwatchedEpisodeInPreferredVariantOrder() {
        MediaItem.EpisodeItem current = episode("episode-201-sub", 2, 1, "sub", "payload-201");
        MediaItem.EpisodeItem nextOtherVariant = episode(
                "episode-202-dub", 2, 2, "dub", "payload-202-dub");
        MediaItem.EpisodeItem laterSameVariant = episode(
                "episode-204-sub", 2, 4, "sub", "payload-204-sub");
        MediaItem.EpisodeItem watchedSameVariant = episode(
                "episode-203-sub", 2, 3, "sub", "payload-203-sub");
        MediaItem series = series(Arrays.asList(current, nextOtherVariant,
                laterSameVariant, watchedSameVariant));

        MediaItem.EpisodeItem target = ProviderTitlePlaybackState.resolveWatchedEpisodeTarget(
                series, current, new HashSet<>(Arrays.asList(
                        "episode-201-sub", "episode-203-sub")));

        assertSame(laterSameVariant, target);
    }

    @Test public void watchedTargetWithoutLaterEpisodeFallsBackToFirstUnwatchedPlayable() {
        MediaItem.EpisodeItem firstUnwatched = episode(
                "episode-101", 1, 1, "sub", "payload-101");
        MediaItem.EpisodeItem current = episode("episode-103", 1, 3, "sub", "payload-103");
        MediaItem series = series(Arrays.asList(firstUnwatched,
                episode("episode-102", 1, 2, "sub", "payload-102"), current));

        MediaItem.EpisodeItem target = ProviderTitlePlaybackState.resolveWatchedEpisodeTarget(
                series, current, new HashSet<>(Arrays.asList("episode-102", "episode-103")));

        assertSame(firstUnwatched, target);
    }

    @Test public void seasonAndEpisodeFallbackFindsSavedEpisodeWhenStableIdChanges() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("new-provider-id", 2, 5, "sub", "payload-205")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "old-provider-id", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("new-provider-id", selection.episode.stableId);
        assertEquals("Resume", selection.buttonLabel);
    }

    @Test public void duplicateVariantsWithMismatchedSavedIdDoNotResumeArbitraryVariant() {
        MediaItem series = series(Arrays.asList(
                episode("episode-205-dub", 2, 5, "dub", "payload-205-dub"),
                episode("episode-205-sub", 2, 5, "sub", "payload-205-sub")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "stale-episode-id", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-205-dub", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
        assertFalse(ProviderTitlePlaybackState.isResumeTarget(
                series, progress, selection.episode, Collections.emptySet()));
    }

    @Test public void exactSavedEpisodeIdSelectsItsVariantWhenCoordinatesDuplicate() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205-dub", 2, 5, "dub", "payload-205-dub"),
                episode("episode-205-sub", 2, 5, "sub", "payload-205-sub")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205-sub", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-205-sub", selection.episode.stableId);
        assertEquals("Resume", selection.buttonLabel);
        assertTrue(selection.resume);
    }

    @Test public void unavailableDuplicateVariantMakesCoordinateFallbackAmbiguous() {
        MediaItem series = series(Arrays.asList(
                episode("episode-205-sub", 2, 5, "sub", "payload-205-sub"),
                episode("episode-205-dub", 2, 5, "dub", "")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "stale-episode-id", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-205-sub", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
        assertFalse(selection.resume);
        assertFalse(ProviderTitlePlaybackState.isResumeTarget(
                series, progress, selection.episode, Collections.emptySet()));
    }

    @Test public void missingOrUnplayableSavedEpisodeFallsBackToFirstPlayableEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205", 2, 5, "sub", "")));
        ProviderTitlePlaybackState.Progress missing = progress(
                series, "missing", 7, 3, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection missingSelection = ProviderTitlePlaybackState.resolve(
                series, missing, Collections.emptySet());
        ProviderTitlePlaybackState.Selection unavailableSelection = ProviderTitlePlaybackState.resolve(
                series, progress(series, "episode-205", 2, 5, 30_000L, 120_000L, "NONE"),
                Collections.emptySet());

        assertEquals("episode-101", missingSelection.episode.stableId);
        assertEquals("Play", missingSelection.buttonLabel);
        assertEquals("episode-101", unavailableSelection.episode.stableId);
        assertFalse(unavailableSelection.resume);
    }

    @Test public void completedSeriesFallsBackToFirstPlayableEpisode() {
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"),
                episode("episode-205", 2, 5, "sub", "payload-205")));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205", 2, 5, 108_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-101", selection.episode.stableId);
        assertEquals("Play", selection.buttonLabel);
    }

    @Test public void startOverKeepsDisplayedSeriesEpisodeButResetsPosition() {
        MediaItem.EpisodeItem displayedEpisode = episode(
                "episode-205", 2, 5, "sub", "payload-205");
        MediaItem series = series(Arrays.asList(
                episode("episode-101", 1, 1, "sub", "payload-101"), displayedEpisode));
        ProviderTitlePlaybackState.Progress progress = progress(
                series, "episode-205", 2, 5, 30_000L, 120_000L, "NONE");

        ProviderTitlePlaybackState.Selection selection = ProviderTitlePlaybackState.resolve(
                series, progress, Collections.emptySet());

        assertEquals("episode-205", selection.episode.stableId);
        assertEquals(0L, ProviderTitlePlaybackState.startPositionMs(
                series, progress, selection.episode, true, Collections.emptySet()));
        assertEquals(30_000L, ProviderTitlePlaybackState.startPositionMs(
                series, progress, selection.episode, false, Collections.emptySet()));
    }

    private static MediaItem movie() {
        return new MediaItem("movie-id", "Movie", MediaKind.MOVIE,
                "https://provider.invalid/movie", "", "", "");
    }

    private static MediaItem series(List<MediaItem.EpisodeItem> episodes) {
        return new MediaItem("series-id", "Series", MediaKind.SERIES,
                "https://provider.invalid/series", "", "", "", "",
                Collections.emptyList(), 0, "", "", "", Collections.emptyMap(), "",
                Collections.emptyList(), Collections.emptyList(), episodes);
    }

    private static MediaItem.EpisodeItem episode(String id, int season, int number,
            String variant, String providerData) {
        return new MediaItem.EpisodeItem(id, "Episode " + number, season, number,
                "", "", 0, "", 0L, variant, providerData);
    }

    private static ProviderTitlePlaybackState.Progress progress(MediaItem title,
            String episodeId, int season, int episode, long positionMs, long durationMs,
            String watchStatus) {
        return new ProviderTitlePlaybackState.Progress(title.stableId, episodeId, season,
                episode, positionMs, durationMs, watchStatus);
    }
}
