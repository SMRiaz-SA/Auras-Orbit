package com.auras.orbit.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;

/** Migration and profile/title/episode round-trip checks for resume source fingerprints. */
@RunWith(AndroidJUnit4.class)
public final class LocalLibraryStoreResumeSourceFingerprintInstrumentationTest {
    @Test public void versionTenProgressMigratesWithAnEmptyFingerprint() {
        SQLiteDatabase database = SQLiteDatabase.create(null);
        LocalLibraryStore library = new LocalLibraryStore(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        try {
            createVersionTenTables(database);
            ContentValues progress = new ContentValues();
            progress.put("profile_id", "legacy-profile");
            progress.put("stable_id", "legacy-series");
            progress.put("source_id", "legacy-provider");
            progress.put("title", "Legacy Series");
            progress.put("media_type", "SERIES");
            progress.put("progress_ms", 12000L);
            progress.put("duration_ms", 90000L);
            progress.put("continuation_state", LocalLibraryStore.CONTINUATION_IN_PROGRESS);
            progress.put("resume_episode_id", "episode-1");
            progress.put("updated_at", 42L);
            database.insert("playback_progress", null, progress);

            library.onUpgrade(database, 10, 11);

            assertTrue(hasColumn(database, "playback_progress", "resume_source_fingerprint"));
            assertTrue(hasColumn(database, "saved_titles", "resume_source_fingerprint"));
            assertTrue(hasColumn(database, "episode_watch_states", "progress_source_fingerprint"));
            try (Cursor cursor = database.rawQuery("SELECT progress_ms,resume_source_fingerprint "
                    + "FROM playback_progress WHERE stable_id='legacy-series'", null)) {
                assertTrue(cursor.moveToFirst());
                assertEquals(12000L, cursor.getLong(0));
                assertEquals("", cursor.getString(1));
            }
            try (Cursor cursor = database.rawQuery("SELECT progress_ms,progress_source_fingerprint "
                    + "FROM episode_watch_states WHERE episode_stable_id='episode-1'", null)) {
                assertTrue(cursor.moveToFirst());
                assertEquals(12000L, cursor.getLong(0));
                assertEquals("", cursor.getString(1));
            }
        } finally {
            database.close();
            library.close();
        }
    }

    @Test public void roundTripsTheFingerprintForTheExactResumeEpisode() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profile = "resume-source-profile-" + suffix;
        String stableId = "resume-source-series-" + suffix;
        String firstEpisodeFingerprint = fingerprint('1');
        String nextEpisodeFingerprint = fingerprint('2');
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(stableId,
                "resume-source-provider-" + suffix, "Resume Source Fixture", "SERIES",
                "https://example.invalid/title/" + suffix, "", "2026", "");
        try {
            assertTrue(library.recordPlaybackProgress(profile, title, 2500L, 90000L,
                    "episode-2", "Episode 2", 1, 2, null, nextEpisodeFingerprint));
            assertTrue(library.recordPlaybackProgress(profile, title, 12000L, 90000L,
                    "episode-1", "Episode 1", 1, 1, null, firstEpisodeFingerprint));
            assertEquals(firstEpisodeFingerprint,
                    requireProgress(library, profile, stableId).resumeSourceFingerprint);

            assertTrue(library.recordPlaybackCompletion(profile, title, 90000L, 90000L,
                    "episode-1", "Episode 1", 1, 1, "episode-2", "Episode 2", 1, 2, ""));

            LocalLibraryStore.SavedTitle resumed = requireProgress(library, profile, stableId);
            assertEquals("episode-2", resumed.resumeEpisodeId);
            assertEquals(nextEpisodeFingerprint, resumed.resumeSourceFingerprint);
            LocalLibraryStore.SavedTitle continueWatching =
                    library.getContinueWatchingTitle(profile, stableId);
            assertNotNull(continueWatching);
            assertEquals(nextEpisodeFingerprint, continueWatching.resumeSourceFingerprint);
        } finally {
            library.removeContinueWatching(profile, stableId);
            library.close();
        }
    }

    private static LocalLibraryStore.SavedTitle requireProgress(LocalLibraryStore library,
            String profile, String stableId) {
        LocalLibraryStore.SavedTitle result = library.getPlaybackProgress(profile, stableId);
        assertNotNull(result);
        return result;
    }

    private static String fingerprint(char digit) {
        char[] value = new char[64];
        java.util.Arrays.fill(value, digit);
        return "pl1-" + new String(value);
    }

    private static boolean hasColumn(SQLiteDatabase database, String table, String column) {
        try (Cursor cursor = database.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameIndex = cursor.getColumnIndexOrThrow("name");
            while (cursor.moveToNext()) if (column.equals(cursor.getString(nameIndex))) return true;
        }
        return false;
    }

    private static void createVersionTenTables(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE saved_titles (profile_id TEXT, stable_id TEXT, "
                + "source_id TEXT, title TEXT, creator TEXT, media_type TEXT, detail_url TEXT, "
                + "poster_url TEXT, year TEXT, synopsis TEXT, saved_at INTEGER, favorite INTEGER, "
                + "watch_status TEXT, progress_ms INTEGER, duration_ms INTEGER, continuation_state TEXT, "
                + "resume_episode_id TEXT, resume_episode_title TEXT, resume_artwork_ref TEXT, "
                + "resume_season INTEGER, resume_episode_number INTEGER, updated_at INTEGER, "
                + "PRIMARY KEY(profile_id,stable_id))");
        database.execSQL("CREATE TABLE playback_progress (profile_id TEXT, stable_id TEXT, "
                + "source_id TEXT, title TEXT, creator TEXT, media_type TEXT, detail_url TEXT, "
                + "poster_url TEXT, year TEXT, synopsis TEXT, saved_at INTEGER, favorite INTEGER, "
                + "watch_status TEXT, progress_ms INTEGER, duration_ms INTEGER, continuation_state TEXT, "
                + "resume_episode_id TEXT, resume_episode_title TEXT, resume_artwork_ref TEXT, "
                + "resume_season INTEGER, resume_episode_number INTEGER, updated_at INTEGER, "
                + "PRIMARY KEY(profile_id,stable_id))");
        database.execSQL("CREATE TABLE episode_watch_states (profile_id TEXT, title_stable_id TEXT, "
                + "episode_stable_id TEXT, watched INTEGER, updated_at INTEGER, progress_ms INTEGER, "
                + "duration_ms INTEGER, progress_updated_at INTEGER, progress_source_id TEXT, "
                + "PRIMARY KEY(profile_id,title_stable_id,episode_stable_id))");
    }
}
