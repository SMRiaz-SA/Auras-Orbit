package com.auras.orbit.library;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ContinueWatchingCompletionInstrumentationTest {
    @Test public void successorIsVisibleAtZeroAndSurvivesReopen() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String profile = "cw-" + UUID.randomUUID();
        String other = "other-" + profile;
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                "series", "fixture", "Continue Fixture", "Series", "", "", "", "");
        LocalLibraryStore store = new LocalLibraryStore(context);
        try {
            store.saveTitle(profile, title);
            store.recordPlaybackProgress(profile, title, 88000L, 100000L, "e1", "First", 1, 1, "");
            LocalLibraryStore.SavedTitle previous = store.getPlaybackProgress(profile, "series");
            assertTrue(store.recordPlaybackCompletion(profile, title, 90000L, 100000L,
                    "e1", "First", 1, 1, "e2", "Next", 2, 1, ""));
            assertTrue(store.isEpisodeWatched(profile, "series", "e1"));
            assertFalse(store.isEpisodeWatched(profile, "series", "e2"));
            assertTrue(store.hasContinueWatching(profile, "series"));
            assertFalse(store.hasContinueWatching(other, "series"));
            assertFalse(store.compareAndSetResumeArtworkRef(profile, "series",
                    previous.sourceId, previous.updatedAt, previous.resumeEpisodeId,
                    previous.resumeEpisodeTitle, previous.resumeSeason, previous.resumeEpisodeNumber,
                    previous.resumeArtworkRef, "orbit-library-artwork:" + profile + ":old"));
            store.close();
            store = new LocalLibraryStore(context);
            LocalLibraryStore.SavedTitle next = store.getContinueWatching(profile, 8).get(0);
            assertTrue(next.isNextEpisode());
            assertEquals("e2", next.resumeEpisodeId);
            assertEquals("Next", next.resumeEpisodeTitle);
            assertEquals(2, next.resumeSeason);
            assertEquals(0L, next.progressMs);
            assertEquals(0L, next.durationMs);
            assertEquals("", next.resumeArtworkRef);
            assertTrue(store.getSavedTitle(profile, "series").isNextEpisode());
            store.recordPlaybackProgress(profile, title, 0L, 100000L, "e2", "Next", 2, 1, "");
            assertTrue(store.getContinueWatching(profile, 8).get(0).isNextEpisode());
            store.recordPlaybackProgress(profile, title, 12000L, 100000L, "e2", "Next", 2, 1, "");
            assertFalse(store.getContinueWatching(profile, 8).get(0).isNextEpisode());
            assertEquals(12000L, store.getContinueWatching(profile, 8).get(0).progressMs);
            assertTrue(store.recordPlaybackCompletion(profile, title, 90000L, 100000L,
                    "e2", "Next", 2, 1, "", "", -1, -1, ""));
            assertFalse(store.hasContinueWatching(profile, "series"));
            assertEquals(LocalLibraryStore.CONTINUATION_CAUGHT_UP,
                    store.getPlaybackProgress(profile, "series").continuationState);
            assertTrue(store.isEpisodeWatched(profile, "series", "e1"));
            assertTrue(store.isEpisodeWatched(profile, "series", "e2"));
        } finally { store.close(); }
    }

    @Test public void partlyWatchedSuccessorPreservesItsPositionAndDuration() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String profile = "cw-" + UUID.randomUUID();
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                "series", "fixture", "Continue Fixture", "Series", "", "", "", "");
        try (LocalLibraryStore store = new LocalLibraryStore(context)) {
            store.recordPlaybackProgress(profile, title, 23000L, 120000L, "e2", "Next", 1, 2, "");
            store.recordPlaybackProgress(profile, title, 88000L, 100000L, "e1", "First", 1, 1, "");
            assertTrue(store.recordPlaybackCompletion(profile, title, 90000L, 100000L,
                    "e1", "First", 1, 1, "e2", "Next", 1, 2, ""));
            LocalLibraryStore.SavedTitle next = store.getContinueWatching(profile, 8).get(0);
            assertEquals("e2", next.resumeEpisodeId);
            assertFalse(next.isNextEpisode());
            assertEquals(23000L, next.progressMs);
            assertEquals(120000L, next.durationMs);
            assertEquals(23000L, store.getEpisodeResumePosition(profile, "series", "fixture", "e2"));
        }
    }

    @Test public void clearNextEpisodeKeepsWatchedHistoryAndMovieCompletionHidesCard() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String profile = "cw-" + UUID.randomUUID();
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                "series", "fixture", "Continue Fixture", "Series", "", "", "", "");
        LocalLibraryStore.SavedTitle movie = new LocalLibraryStore.SavedTitle(
                "movie", "fixture", "Movie Fixture", "Movie", "", "", "", "");
        LocalLibraryStore store = new LocalLibraryStore(context);
        try {
            store.recordPlaybackCompletion(profile, title, 90000L, 100000L,
                    "e1", "First", 1, 1, "e2", "Next", 1, 2, "");
            assertEquals(1, store.clearContinueWatching(profile));
            assertFalse(store.hasContinueWatching(profile, "series"));
            assertTrue(store.isEpisodeWatched(profile, "series", "e1"));
            store.recordPlaybackProgress(profile, movie, 89000L, 100000L, "", "", -1, -1, "");
            assertTrue(store.hasContinueWatching(profile, "movie"));
            store.recordPlaybackCompletion(profile, movie, 90000L, 100000L,
                    "", "", -1, -1, "", "", -1, -1, "");
            assertFalse(store.hasContinueWatching(profile, "movie"));
        } finally { store.close(); }
    }
    @Test public void legacyCompletionReconcilesOnceAndCaughtUpCanAdvance() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String profile = "cw-" + UUID.randomUUID();
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                "series", "fixture", "Legacy Fixture", "Series", "", "", "", "");
        LocalLibraryStore store = new LocalLibraryStore(context);
        try {
            store.recordPlaybackProgress(profile, title, 97000L, 100000L, "e1", "First", 1, 1, "");
            LocalLibraryStore.SavedTitle legacy = store.getPlaybackProgress(profile, "series");
            LocalLibraryStore.SavedTitle next = store.reconcileCompletedPlayback(profile, legacy,
                    "e2", "Next", 1, 2);
            assertTrue(next.isNextEpisode());
            assertTrue(store.isEpisodeWatched(profile,"series","e1"));
            assertEquals("e2", next.resumeEpisodeId);
            store.reconcileCompletedPlayback(profile, legacy, "wrong", "Wrong", 2, 1);
            assertEquals("e2",store.getPlaybackProgress(profile,"series").resumeEpisodeId);
            store.recordPlaybackCompletion(profile,title,95000L,100000L,"e2","Next",1,2,"","",-1,-1,"");
            LocalLibraryStore.SavedTitle caughtUp=store.getPlaybackProgress(profile,"series");
            assertFalse(store.hasContinueWatching(profile,"series"));
            assertEquals("e3",store.reconcileCompletedPlayback(profile,caughtUp,"e3","New",2,1).resumeEpisodeId);
            assertTrue(store.hasContinueWatching(profile,"series"));
        } finally { store.close(); }
    }

}
