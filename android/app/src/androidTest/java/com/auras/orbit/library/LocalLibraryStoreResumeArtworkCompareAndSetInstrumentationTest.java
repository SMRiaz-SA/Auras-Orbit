package com.auras.orbit.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;

/** A late resume-artwork cache result cannot replace a newer episode's artwork state. */
@RunWith(AndroidJUnit4.class)
public final class LocalLibraryStoreResumeArtworkCompareAndSetInstrumentationTest {
    private static final long DURATION_MS = 2_700_000L;

    @Test
    public void staleEpisodeArtworkUpdateDoesNotReplaceCurrentEpisodeProgress() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profileId = "resume-art-profile-" + suffix;
        String stableId = "resume-art-series-" + suffix;
        String staleArtwork = artworkReference('a');
        try {
            library.saveTitle(profileId, title(stableId));
            assertTrue(library.recordPlaybackProgress(profileId, title(stableId),
                    600_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, ""));
            LocalLibraryStore.SavedTitle earlier = library.getPlaybackProgress(profileId, stableId);
            assertNotNull("the earlier episode progress exists", earlier);

            assertTrue(library.recordPlaybackProgress(profileId, title(stableId),
                    120_000L, DURATION_MS, "episode-s01e05", "Fixture Episode 05",
                    1, 5, ""));

            assertFalse("a late result for S01E04 is rejected after progress moved to S01E05",
                    library.compareAndSetResumeArtworkRef(profileId, stableId,
                            earlier.sourceId, earlier.updatedAt, earlier.resumeEpisodeId,
                            earlier.resumeEpisodeTitle,
                            earlier.resumeSeason, earlier.resumeEpisodeNumber,
                            earlier.resumeArtworkRef, staleArtwork));

            LocalLibraryStore.SavedTitle current = library.getPlaybackProgress(profileId, stableId);
            assertNotNull("the current episode progress remains available", current);
            assertEquals("S01E05 remains the current episode", "episode-s01e05",
                    current.resumeEpisodeId);
            assertEquals("the stale artwork is not attached to S01E05", "",
                    current.resumeArtworkRef);
            assertEquals("the saved-title projection also stays on the current episode", "",
                    library.getSavedTitle(profileId, stableId).resumeArtworkRef);
        } finally {
            library.removeContinueWatching(profileId, stableId);
            library.removeSavedTitle(profileId, stableId);
            library.close();
        }
    }

    @Test
    public void matchingArtworkUpdateChangesOnlyTheExpectedProfilesEpisode() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profileId = "resume-art-match-profile-" + suffix;
        String otherProfileId = "resume-art-other-profile-" + suffix;
        String stableId = "resume-art-shared-series-" + suffix;
        String expectedArtwork = artworkReference('b');
        try {
            library.saveTitle(profileId, title(stableId));
            library.saveTitle(otherProfileId, title(stableId));
            assertTrue(library.recordPlaybackProgress(profileId, title(stableId),
                    600_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, ""));
            assertTrue(library.recordPlaybackProgress(otherProfileId, title(stableId),
                    600_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, ""));
            LocalLibraryStore.SavedTitle expected =
                    library.getPlaybackProgress(profileId, stableId);
            assertNotNull("the expected progress snapshot exists", expected);

            assertTrue("artwork can be attached when the exact progress snapshot still matches",
                    library.compareAndSetResumeArtworkRef(profileId, stableId, expected.sourceId,
                            expected.updatedAt,
                            expected.resumeEpisodeId, expected.resumeEpisodeTitle,
                            expected.resumeSeason, expected.resumeEpisodeNumber,
                            expected.resumeArtworkRef, expectedArtwork));

            assertFalse("a second result from the consumed empty-artwork snapshot is rejected",
                    library.compareAndSetResumeArtworkRef(profileId, stableId, expected.sourceId,
                            expected.updatedAt,
                            expected.resumeEpisodeId, expected.resumeEpisodeTitle,
                            expected.resumeSeason, expected.resumeEpisodeNumber,
                            expected.resumeArtworkRef, artworkReference('c')));

            assertEquals(expectedArtwork,
                    library.getPlaybackProgress(profileId, stableId).resumeArtworkRef);
            assertEquals("the saved-title projection receives the matching artwork",
                    expectedArtwork, library.getSavedTitle(profileId, stableId).resumeArtworkRef);
            assertEquals("the same stable ID in another profile is unaffected", "",
                    library.getPlaybackProgress(otherProfileId, stableId).resumeArtworkRef);
        } finally {
            library.removeContinueWatching(profileId, stableId);
            library.removeContinueWatching(otherProfileId, stableId);
            library.removeSavedTitle(profileId, stableId);
            library.removeSavedTitle(otherProfileId, stableId);
            library.close();
        }
    }

    @Test
    public void artworkUpdateCannotCrossProviderWhenStableEpisodeTupleMatches() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profileId = "resume-art-source-profile-" + suffix;
        String stableId = "resume-art-source-series-" + suffix;
        String staleArtwork = artworkReference('d');
        try {
            library.saveTitle(profileId, title(stableId));
            assertTrue(library.recordPlaybackProgress(profileId, title(stableId),
                    600_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, ""));
            LocalLibraryStore.SavedTitle earlier = library.getPlaybackProgress(profileId, stableId);
            assertNotNull("the provider's episode progress exists", earlier);

            ContentValues replacementSource = new ContentValues();
            replacementSource.put("source_id", "replacement-provider");
            library.getWritableDatabase().update("playback_progress", replacementSource,
                    "profile_id=? AND stable_id=?", new String[]{profileId, stableId});
            library.getWritableDatabase().update("saved_titles", replacementSource,
                    "profile_id=? AND stable_id=?", new String[]{profileId, stableId});

            assertFalse("a late image result cannot cross a provider switch with a matching episode tuple",
                    library.compareAndSetResumeArtworkRef(profileId, stableId,
                            earlier.sourceId, earlier.updatedAt, earlier.resumeEpisodeId,
                            earlier.resumeEpisodeTitle,
                            earlier.resumeSeason, earlier.resumeEpisodeNumber,
                            earlier.resumeArtworkRef, staleArtwork));
            assertEquals("the replacement provider keeps its existing resume art",
                    "", library.getPlaybackProgress(profileId, stableId).resumeArtworkRef);
        } finally {
            library.removeContinueWatching(profileId, stableId);
            library.removeSavedTitle(profileId, stableId);
            library.close();
        }
    }

    @Test
    public void recordingSameEpisodeFromAnotherProviderKeepsArtworkOutOfSavedTitle() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profileId = "resume-art-progress-source-profile-" + suffix;
        String stableId = "resume-art-progress-source-series-" + suffix;
        String providerAArtwork = artworkReference('e');
        String providerBArtwork = artworkReference('9');
        try {
            LocalLibraryStore.SavedTitle originalTitle = title(stableId, "provider-a");
            LocalLibraryStore.SavedTitle replacementTitle = title(stableId, "provider-b");
            library.saveTitle(profileId, originalTitle);
            assertTrue(library.recordPlaybackProgress(profileId, originalTitle,
                    600_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, providerAArtwork));

            assertTrue(library.recordPlaybackProgress(profileId, replacementTitle,
                    120_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, providerBArtwork));

            LocalLibraryStore.SavedTitle current = library.getPlaybackProgress(profileId, stableId);
            assertNotNull("replacement-provider progress exists", current);
            assertEquals("the new provider owns the progress row", "provider-b", current.sourceId);
            assertEquals("the replacement provider keeps its own artwork",
                    providerBArtwork, current.resumeArtworkRef);

            LocalLibraryStore.SavedTitle savedTitle = library.getSavedTitle(profileId, stableId);
            assertNotNull("the saved list entry remains available", savedTitle);
            assertEquals("the saved list entry remains owned by its original provider",
                    "provider-a", savedTitle.sourceId);
            assertEquals("replacement-provider artwork is not mirrored into the saved entry",
                    providerAArtwork, savedTitle.resumeArtworkRef);
            assertEquals("the saved provider's prior progress remains unchanged",
                    600_000L, savedTitle.progressMs);
        } finally {
            library.removeContinueWatching(profileId, stableId);
            library.removeSavedTitle(profileId, stableId);
            library.close();
        }
    }

    @Test
    public void playbackArtworkCasSucceedsWhenSavedTitleBelongsToAnotherProvider() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profileId = "resume-art-cas-split-profile-" + suffix;
        String stableId = "resume-art-cas-split-series-" + suffix;
        String expectedArtwork = artworkReference('f');
        try {
            LocalLibraryStore.SavedTitle originalTitle = title(stableId, "provider-a");
            LocalLibraryStore.SavedTitle replacementTitle = title(stableId, "provider-b");
            library.saveTitle(profileId, originalTitle);
            assertTrue(library.recordPlaybackProgress(profileId, originalTitle,
                    600_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, ""));
            assertTrue(library.recordPlaybackProgress(profileId, replacementTitle,
                    120_000L, DURATION_MS, "episode-s01e04", "Fixture Episode 04",
                    1, 4, ""));
            LocalLibraryStore.SavedTitle current = library.getPlaybackProgress(profileId, stableId);
            assertNotNull("replacement-provider progress exists", current);

            assertTrue("a foreign saved-title projection does not block playback artwork",
                    library.compareAndSetResumeArtworkRef(profileId, stableId,
                            current.sourceId, current.updatedAt, current.resumeEpisodeId,
                            current.resumeEpisodeTitle, current.resumeSeason,
                            current.resumeEpisodeNumber, current.resumeArtworkRef,
                            expectedArtwork));

            assertEquals(expectedArtwork,
                    library.getPlaybackProgress(profileId, stableId).resumeArtworkRef);
            assertEquals("saved-title projection from another provider is untouched", "",
                    library.getSavedTitle(profileId, stableId).resumeArtworkRef);
        } finally {
            library.removeContinueWatching(profileId, stableId);
            library.removeSavedTitle(profileId, stableId);
            library.close();
        }
    }

    private static LocalLibraryStore.SavedTitle title(String stableId) {
        return title(stableId, "fixture-provider");
    }

    private static LocalLibraryStore.SavedTitle title(String stableId, String sourceId) {
        return new LocalLibraryStore.SavedTitle(stableId, sourceId,
                "Fixture Series", "SERIES",
                "https://provider.invalid/title/fixture-series", "", "2022", "");
    }

    private static String artworkReference(char value) {
        return "orbit-library-artwork:" + repeat(value, 64) + ":" + repeat(value, 64);
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }
}
