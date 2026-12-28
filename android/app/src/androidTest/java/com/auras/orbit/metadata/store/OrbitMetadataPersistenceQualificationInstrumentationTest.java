package com.auras.orbit.metadata.store;

import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabase.CursorFactory;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.database.sqlite.SQLiteFullException;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Android SQLite qualification for P5, using an isolated database directory per test. */
@RunWith(AndroidJUnit4.class)
public final class OrbitMetadataPersistenceQualificationInstrumentationTest {
    private static final String TAG = "P5MetadataStoreTest";
    private static final String PROFILE_ID = "p5-profile";
    private static final String PROVIDER_ID = "p5-provider";
    private static final String STABLE_ID = "p5-title";
    private static final String DETAIL_URL = "https://provider.invalid/title/p5";

    // Independently computed SHA-256 values for the existing length-delimited source-key format.
    private static final String PROFILE_SCOPE_SHA256 =
            "2279955fd7e2f672edb2b38f734f515d6814139a5aa6ba23f5c16ba05972d616";
    private static final String SOURCE_KEY_SHA256 =
            "d09683ffd6fd96330598e6cd9fd74754498f239234213fca4a08c67e09441ef9";

    private final List<SQLiteOpenHelper> openedHelpers = new ArrayList<>();
    private Context targetContext;
    private File isolatedRoot;
    private String libraryCollectionId;

    @Before public void setUpIsolatedDatabases() {
        targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        isolatedRoot = new File(targetContext.getCacheDir(), "p5-" + UUID.randomUUID());
        assertTrue("Could not create the P5 fixture directory", isolatedRoot.mkdirs());
    }

    @After public void closeAndRemoveIsolatedDatabases() {
        for (int index = openedHelpers.size() - 1; index >= 0; index--) {
            try { openedHelpers.get(index).close(); } catch (RuntimeException ignored) { }
        }
        openedHelpers.clear();
        if (isolatedRoot != null && isolatedRoot.exists()) {
            assertTrue("P5 fixture databases were not fully closed and removed",
                    deleteRecursively(isolatedRoot));
        }
    }

    @Test public void versionOneUpgradePreservesDisplayCorrectionAndCreatesVersionFourTables()
            throws Exception {
        IsolatedDatabaseContext context = newIsolatedContext("v1");
        createVersionOneFixture(context);

        OrbitMetadataUserDecisions decisions = newDecisions(context);
        SQLiteDatabase migrated = decisions.getWritableDatabase();
        assertEquals("v1 must migrate additively through the v2/v3/v4 steps",
                4, migrated.getVersion());
        assertEquals("the existing display correction must survive v1-to-v4",
                "User correction from v1", decisions.read(PROFILE_ID, PROVIDER_ID,
                        STABLE_ID, DETAIL_URL, OrbitMetadataUserDecisions.Field.TITLE));
        assertNull("v1 did not contain a TMDB decision", decisions.readTmdbLink(PROFILE_ID,
                PROVIDER_ID, STABLE_ID, DETAIL_URL, "MOVIE"));
        assertTableExists(migrated, "user_catalog_link");
        assertTableExists(migrated, "user_decision_history");
        assertTableExists(migrated, "user_identity_assignment");
        assertTableExists(migrated, "identity_correction_history");
    }

    @Test public void versionTwoUpgradePreservesTypedLinkAndDisplayCorrection() throws Exception {
        IsolatedDatabaseContext context = newIsolatedContext("v2");
        createVersionTwoFixture(context);

        OrbitMetadataUserDecisions decisions = newDecisions(context);
        SQLiteDatabase migrated = decisions.getWritableDatabase();
        assertEquals("v2 must migrate additively to v4",
                4, migrated.getVersion());
        assertEquals("the existing display correction must survive v2-to-v4",
                "User correction from v2", decisions.read(PROFILE_ID, PROVIDER_ID,
                        STABLE_ID, DETAIL_URL, OrbitMetadataUserDecisions.Field.TITLE));
        OrbitMetadataUserDecisions.TmdbLink link = decisions.readTmdbLink(PROFILE_ID,
                PROVIDER_ID, STABLE_ID, DETAIL_URL, "SERIES");
        assertNotNull("the explicit typed link must survive v2-to-v4", link);
        assertEquals(7301, link.id);
        assertEquals("SERIES", link.kind);
        assertEquals(4L, link.revision);
        assertTrue("the test fixture's decision must remain a rejection", link.rejected);
        assertTableExists(migrated, "user_decision_history");
        assertTableExists(migrated, "user_identity_assignment");
        assertTableExists(migrated, "identity_correction_history");
    }

    @Test public void versionTwoMetadataCacheUpgradeAddsProviderIdentityWithoutDroppingRows() {
        IsolatedDatabaseContext context = newIsolatedContext("metadata-cache-v2");
        SQLiteDatabase fixture = context.openOrCreateDatabase(
                OrbitMetadataCacheDatabase.DATABASE_NAME, Context.MODE_PRIVATE, null);
        fixture.execSQL("CREATE TABLE source_display (legacy_value TEXT NOT NULL)");
        fixture.execSQL("INSERT INTO source_display(legacy_value) VALUES('keep-me')");
        fixture.setVersion(2);
        fixture.close();

        OrbitMetadataCacheDatabase cache = newCache(context);
        SQLiteDatabase upgraded = cache.getWritableDatabase();
        assertEquals(3, upgraded.getVersion());
        assertTableExists(upgraded, "provider_catalog_identity");
        try (Cursor rows = upgraded.rawQuery(
                "SELECT legacy_value FROM source_display", null)) {
            assertTrue(rows.moveToFirst());
            assertEquals("keep-me", rows.getString(0));
        }
        cache.saveProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                "tt0133093", "MOVIE", 603, 10_000_000L);
        OrbitMetadataCacheDatabase.ProviderCatalogIdentity migrated =
                cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                        "tt0133093", "MOVIE", 10_000_001L);
        assertNotNull(migrated);
        assertEquals(603, migrated.catalogId);
    }

    @Test public void providerCatalogIdentityIsExactProfileProviderIdKindAndTtlScoped() {
        IsolatedDatabaseContext context = newIsolatedContext("provider-catalog-identity");
        OrbitMetadataCacheDatabase cache = newCache(context);
        long now = 10_000_000L;
        cache.saveProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                "tt0133093", "MOVIE", 603, now);
        cache.saveProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID + "-miss",
                "tt0000001", "SERIES", 0, now);

        OrbitMetadataCacheDatabase.ProviderCatalogIdentity match =
                cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                        "tt0133093", "MOVIE", now + 1L);
        assertNotNull(match);
        assertEquals(603, match.catalogId);
        assertEquals("visible poster cards can use the cached typed mapping without a listing IMDb ID",
                603, cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                        "MOVIE", now + 1L).catalogId);
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                "tt0133094", "MOVIE", now + 1L));
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                "tt0133093", "SERIES", now + 1L));
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID + "-other", PROVIDER_ID,
                STABLE_ID, "tt0133093", "MOVIE", now + 1L));
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID + "-other",
                STABLE_ID, "tt0133093", "MOVIE", now + 1L));
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID,
                STABLE_ID + "-other", "tt0133093", "MOVIE", now + 1L));

        OrbitMetadataCacheDatabase.ProviderCatalogIdentity miss =
                cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID + "-miss",
                        "tt0000001", "SERIES", now + 1L);
        assertNotNull(miss);
        assertFalse(miss.matched());
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID + "-miss",
                "tt0000001", "SERIES", now + 24L * 60L * 60_000L + 1L));
        assertNull(cache.readProviderCatalogIdentity(PROFILE_ID, PROVIDER_ID, STABLE_ID,
                "tt0133093", "MOVIE", now + 7L * 24L * 60L * 60_000L + 1L));
    }

    @Test public void refreshDropsRemovedCatalogFieldsAndKeepsMediaKindsSeparate() {
        OrbitMetadataCacheDatabase cache = newCache(newIsolatedContext("catalog-refresh"));
        saveCacheFixture(cache, 1_000L);
        cache.saveCatalogTitle(new TitleCatalogRecord(123, "SERIES", "Series",
                "Series overview", "", "", ""), 1_001L);
        cache.saveCatalogTitle(new TitleCatalogRecord(123, "MOVIE", "Updated",
                "", "", "", ""), 1_002L);
        TitleCatalogRecord updated = cache.readCatalogTitle(123, "MOVIE", 1_003L);
        assertEquals("Updated", updated.title);
        assertEquals("", updated.synopsis);
        assertEquals("", updated.year);
        assertEquals("", updated.posterUrl);
        assertEquals("", updated.backdropUrl);
        assertEquals("Series overview", cache.readCatalogTitle(123, "SERIES", 1_003L).synopsis);
    }

    @Test public void catalogQuotaEvictsWholeOldestRecordsAndKeepsNewest() {
        OrbitMetadataCacheDatabase cache = newCache(newIsolatedContext("catalog-quota"));
        String synopsis = new String(new char[24_000]).replace('\0', '\u754c');
        cache.resetCacheOnly();
        for (int id = 1; id <= 120; id++) {
            cache.saveCatalogTitle(new TitleCatalogRecord(id, "MOVIE", "Film " + id,
                    synopsis, "", "", ""), id);
        }
        assertNull(cache.readCatalogTitle(1, "MOVIE", 121L));
        assertEquals(synopsis, cache.readCatalogTitle(120, "MOVIE", 121L).synopsis);
        try (Cursor rows = cache.getReadableDatabase().rawQuery("SELECT COUNT(*), "
                + "COUNT(DISTINCT catalog_scope), SUM(length(CAST(value AS BLOB))+256) "
                + "FROM catalog_field", null)) {
            assertTrue(rows.moveToFirst());
            assertEquals(rows.getLong(1) * 2, rows.getLong(0));
            assertTrue(rows.getLong(2) <= 8L * 1024 * 1024);
        }
    }

    @Test public void physicalCatalogFootprintAndPageReuseUnderRepeatedWrites() {
        IsolatedDatabaseContext context = newIsolatedContext("physical-churn");
        OrbitMetadataCacheDatabase cache = newCache(context);
        SQLiteDatabase db = cache.getWritableDatabase();
        String synopsis = new String(new char[4096]).replace('\0', 's');
        long peakDb = 0L, peakWal = 0L, warmDb = 0L;
        long now = 1_000_000L;
        for (int i = 1; i <= 20_000; i++) {
            int id = i <= 10_000 ? i : (i - 10_000);
            cache.saveCatalogTitle(new TitleCatalogRecord(id, "MOVIE", "Film " + i,
                    synopsis + i, "2024", "", ""), now + i);
            if (i > 10_000) {
                TitleCatalogRecord current = cache.readCatalogTitle(id, "MOVIE", now + i);
                assertNotNull("Most recent replacement must survive quota eviction", current);
                assertEquals("Film " + i, current.title);
            }
            if (i % 100 == 0) {
                File file = context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME);
                peakDb = Math.max(peakDb, file.length());
                peakWal = Math.max(peakWal, new File(file.getPath() + "-wal").length());
                if (i == 10_000) warmDb = file.length();
            }
        }
        long finalPages = scalarLong(db, "PRAGMA page_count");
        long freePages = scalarLong(db, "PRAGMA freelist_count");
        File file = context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME);
        long finalBytes = file.length() + new File(file.getPath() + "-wal").length()
                + new File(file.getPath() + "-shm").length();
        Log.i(TAG, "Physical churn: writes=20000 reads=10000 peakDb=" + peakDb
                + " peakWal=" + peakWal + " warmDb=" + warmDb + " totalBytes=" + finalBytes
                + " pages=" + finalPages + " freePages=" + freePages);
        assertTrue("Repeated replacement should reuse pages, not linearly grow storage",
                peakDb <= warmDb + 8L * 1024 * 1024);
        assertTrue("Ordinary catalog workload physical footprint must be bounded",
                finalBytes < 32L * 1024 * 1024);
        assertTrue(scalarLong(db, "SELECT COUNT(DISTINCT catalog_scope) FROM catalog_field") <= 2500L);
    }

    @Test public void heldReaderDoesNotPermitUnboundedDisposableWalGrowth() throws Exception {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 35);
        IsolatedDatabaseContext context = newIsolatedContext("held-reader");
        OrbitMetadataCacheDatabase cache = newCache(context);
        SQLiteDatabase db = cache.getWritableDatabase();
        String synopsis = new String(new char[4096]).replace('\0', 'w');
        cache.saveCatalogTitle(new TitleCatalogRecord(1, "MOVIE", "Seed",
                synopsis, "2024", "", ""), 1L);
        final long holdMs = Long.parseLong(InstrumentationRegistry.getArguments()
                .getString("metadata_hold_ms", "0"));
        assertTrue("Requested hold is within the supported qualification range",
                holdMs >= 0L && holdMs <= 1_800_000L);
        java.util.concurrent.CountDownLatch pinned = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                db.beginTransactionReadOnly();
                try {
                    assertTrue(scalarLong(db, "SELECT COUNT(*) FROM catalog_field") > 0);
                    pinned.countDown();
                    if (!release.await(180_000L + holdMs, java.util.concurrent.TimeUnit.MILLISECONDS))
                        throw new AssertionError("Reader hold timed out");
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            } catch (Throwable error) { readerFailure.set(error); pinned.countDown(); }
        }, "metadata-pinned-reader");
        reader.start();
        File file = context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME);
        File wal = new File(file.getPath() + "-wal");
        long peakWal = 0;
        long start = android.os.SystemClock.elapsedRealtime();
        int writes = 3999;
        try {
            assertTrue(pinned.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertNull(readerFailure.get());
            for (int i = 2; i <= 4000; i++) {
                cache.saveCatalogTitle(new TitleCatalogRecord(i, "MOVIE", "Film " + i,
                        synopsis, "2024", "", ""), i);
                if (i % 25 == 0) peakWal = Math.max(peakWal, wal.length());
            }

            long deadline = android.os.SystemClock.elapsedRealtime() + holdMs;
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                int id = 4002 + writes++;
                cache.saveCatalogTitle(new TitleCatalogRecord(id, "MOVIE", "Film " + id,
                        synopsis, "2024", "", ""), id);
                peakWal = Math.max(peakWal, wal.length());
                assertTrue("Pinned reader WAL pressure must remain bounded throughout the hold",
                        peakWal <= 64L * 1024 * 1024);
                assertNull(readerFailure.get());
                android.os.SystemClock.sleep(100L);
            }
        } finally {
            release.countDown();
            reader.join(15_000);
        }
        assertFalse("Pinned reader must be released", reader.isAlive());
        assertNull(readerFailure.get());
        Log.i(TAG, "Held reader: writes=" + writes + " peakWal=" + peakWal
                + " heldMs=" + (android.os.SystemClock.elapsedRealtime() - start));
        // Verify subsequent writes resume and SQLite can reclaim the pinned pages.
        cache.saveCatalogTitle(new TitleCatalogRecord(4001, "MOVIE", "After reader",
                synopsis, "2024", "", ""), 4001L);
        assertNotNull(cache.readCatalogTitle(4001, "MOVIE", 4001L));
        try (Cursor rows = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
            assertTrue(rows.moveToFirst());
            assertEquals("Released reader must permit checkpoint", 0, rows.getInt(0));
        }
        assertTrue("Disposable WAL must not grow unbounded while the reader is pinned",
                peakWal <= 64L * 1024 * 1024);
        assertTrue("WAL should be reclaimable after reader release", wal.length() <= 4096L);
    }

    @Test public void repeatedEvictionAndProfileScopeQualification() {
        IsolatedDatabaseContext context = newIsolatedContext("eviction-profile-churn");
        OrbitMetadataCacheDatabase cache = newCache(context);
        OrbitMetadataUserDecisions decisions = newDecisions(context);
        SQLiteDatabase db = cache.getWritableDatabase();
        String synopsis = new String(new char[4096]).replace('\0', 'e');
        MediaItem seed = new MediaItem(STABLE_ID, "Fixture", MediaKind.MOVIE, DETAIL_URL, "", "2024", "");
        for (int i = 0; i < 2; i++) {
            String profile = "profile-" + i;
            cache.saveProviderDisplay(profile, PROVIDER_ID, seed,
                    new MediaItem(STABLE_ID, "Profile " + i, MediaKind.MOVIE, DETAIL_URL, "", "2024", ""), 1L);
            decisions.put(profile, PROVIDER_ID, STABLE_ID, DETAIL_URL,
                    OrbitMetadataUserDecisions.Field.TITLE, "Correction " + i, 1L);
        }
        File file = context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME);
        long peakBytes = 0L;
        for (int cycle = 0; cycle < 20; cycle++) {
            int first = cycle * 2500 + 1;
            int last = first + 2499;
            for (int id = first; id <= last; id++) {
                cache.saveCatalogTitle(new TitleCatalogRecord(id, "MOVIE", "Film " + id,
                        synopsis, "2024", "", ""), id);
            }
            assertNotNull("Newest title remains available", cache.readCatalogTitle(last, "MOVIE", last));
            if (cycle > 0) assertNull("Prior cycle's oldest title is evicted",
                    cache.readCatalogTitle(first - 2500, "MOVIE", last));
            assertTrue(scalarLong(db, "SELECT COUNT(DISTINCT catalog_scope) FROM catalog_field") <= 2500L);
            peakBytes = Math.max(peakBytes, file.length() + new File(file.getPath() + "-wal").length()
                    + new File(file.getPath() + "-shm").length());
            assertTrue("Repeated quota eviction must bound physical storage", peakBytes < 32L * 1024 * 1024);
            for (int step = 0; step < 5; step++) {
                int index = (cycle * 5 + step) % 2;
                String profile = "profile-" + index;
                OrbitMetadataCacheDatabase.Display display = cache.readProviderDisplay(profile, PROVIDER_ID, seed, last);
                assertNotNull(display);
                assertEquals("Profile " + index, display.title);
                assertEquals("Correction " + index, decisions.read(profile, PROVIDER_ID, STABLE_ID,
                        DETAIL_URL, OrbitMetadataUserDecisions.Field.TITLE));
            }
            Log.i(TAG, "Eviction cycle " + (cycle + 1) + "/20 complete, peakBytes=" + peakBytes);
        }
        Log.i(TAG, "Extended eviction: cycles=20 writes=50000 profileScopeSwitches=100 peakBytes=" + peakBytes);
    }

    @Test public void walCacheAndDurableOverridesSurviveHelperCloseAndReopen() {
        IsolatedDatabaseContext context = newIsolatedContext("wal-reopen");
        OrbitMetadataCacheDatabase cache = newCache(context);
        OrbitMetadataUserDecisions decisions = newDecisions(context);
        LocalLibraryStore library = newLibrary(context);
        saveDurableFixture(decisions, library);
        saveCacheFixture(cache, 1_000_000L);

        assertTrue("the disposable metadata cache must use WAL",
                cache.getWritableDatabase().isWriteAheadLoggingEnabled());
        assertTrue("the durable correction store must use WAL",
                decisions.getWritableDatabase().isWriteAheadLoggingEnabled());
        cache.close();
        decisions.close();
        library.close();

        OrbitMetadataCacheDatabase reopenedCache = newCache(context);
        OrbitMetadataUserDecisions reopenedDecisions = newDecisions(context);
        LocalLibraryStore reopenedLibrary = newLibrary(context);
        OrbitMetadataCacheDatabase.Display display = reopenedCache.readProviderDisplay(
                PROFILE_ID, PROVIDER_ID, providerItem("Seed title", "Small synopsis"), 1_000_001L);
        assertNotNull("the SQLite WAL cache must rehydrate the provider display after reopen", display);
        assertEquals("Provider display title", display.title);
        assertTrue(display.fresh);
        TitleCatalogRecord catalog = reopenedCache.readCatalogTitle(123, "MOVIE", 1_000_001L);
        assertNotNull("the catalog display must survive WAL reopen", catalog);
        assertEquals("Catalog title", catalog.title);
        assertDurableFixture(reopenedDecisions, reopenedLibrary);
    }

    @Test public void cacheCorruptionRecoveryRebuildsOnlyDisposableCache() throws Exception {
        IsolatedDatabaseContext context = newIsolatedContext("corrupt-recovery");
        OrbitMetadataCacheDatabase cache = newCache(context);
        OrbitMetadataUserDecisions decisions = newDecisions(context);
        LocalLibraryStore library = newLibrary(context);
        saveDurableFixture(decisions, library);
        saveCacheFixture(cache, 2_000_000L);
        cache.close();
        decisions.close();
        library.close();

        File cacheFile = context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME);
        try (FileOutputStream output = new FileOutputStream(cacheFile, false)) {
            output.write(new byte[]{0x4f, 0x52, 0x42, 0x49, 0x54, 0x00, 0x01});
            output.getFD().sync();
        }
        assertDatabaseCorrupt(cacheFile);

        assertTrue("confirmed metadata-cache corruption must recover by rebuilding only that cache",
                cache.recoverCorruptCache(context));
        cache.close();
        OrbitMetadataCacheDatabase reopenedCache = newCache(context);
        OrbitMetadataUserDecisions reopenedDecisions = newDecisions(context);
        LocalLibraryStore reopenedLibrary = newLibrary(context);
        assertNull("the rebuilt disposable cache must not retain corrupted cache rows",
                reopenedCache.readProviderDisplay(PROFILE_ID, PROVIDER_ID,
                        providerItem("Seed title", "Small synopsis"), 2_000_001L));
        assertNull("the rebuilt disposable cache must not retain corrupted catalog rows",
                reopenedCache.readCatalogTitle(123, "MOVIE", 2_000_001L));
        assertDurableFixture(reopenedDecisions, reopenedLibrary);
    }

    @Test public void sqliteFullCacheWriteRollsBackAndLeavesLibraryAndCorrectionsReadable() {
        IsolatedDatabaseContext context = newIsolatedContext("sqlite-full");
        OrbitMetadataCacheDatabase cache = newCache(context);
        OrbitMetadataUserDecisions decisions = newDecisions(context);
        LocalLibraryStore library = newLibrary(context);
        saveDurableFixture(decisions, library);
        saveCacheFixture(cache, 3_000_000L);

        SQLiteDatabase db = cache.getWritableDatabase();
        db.disableWriteAheadLogging(); // One test connection makes the page cap deterministic.
        assertFalse("the bounded-page fixture must use SQLite's single connection",
                db.isWriteAheadLoggingEnabled());
        long pageSize = db.getPageSize();
        long existingPages = scalarLong(db, "PRAGMA page_count");
        long freePages = scalarLong(db, "PRAGMA freelist_count");
        long maximumBytes = pageSize * existingPages;

        StringBuilder largeSynopsis = new StringBuilder(24_000);
        for (int index = 0; index < 24_000; index++) largeSynopsis.append('x');
        String fullWriteStableId = STABLE_ID + "-sqlite-full-candidate";
        MediaItem fullWriteSeed = new MediaItem(fullWriteStableId, "Seed for full write",
                MediaKind.MOVIE, DETAIL_URL + "/full", "", "2020", "Small synopsis");
        MediaItem enlargedDetails = new MediaItem(fullWriteStableId, "New title at page limit",
                MediaKind.MOVIE, DETAIL_URL, "", "", largeSynopsis.toString());
        boolean sawSqliteFull = false;
        long appliedMaximumBytes = db.setMaximumSize(maximumBytes);
        Log.i(TAG, "SQLITE_FULL fixture before write: pageSize=" + pageSize
                + " pageCount=" + existingPages + " freelistCount=" + freePages
                + " maxPageCount=" + scalarLong(db, "PRAGMA max_page_count")
                + " appliedMaxBytes=" + appliedMaximumBytes);
        assertTrue("the test must constrain SQLite to its existing page count",
                appliedMaximumBytes <= maximumBytes + pageSize);
        try {
            cache.saveProviderDisplay(PROFILE_ID, PROVIDER_ID,
                    fullWriteSeed, enlargedDetails, 3_000_001L);
        } catch (SQLiteFullException full) {
            sawSqliteFull = true;
        }
        Log.i(TAG, "SQLITE_FULL fixture after write: pageCount="
                + scalarLong(db, "PRAGMA page_count") + " freelistCount="
                + scalarLong(db, "PRAGMA freelist_count") + " sawSqliteFull=" + sawSqliteFull);
        assertTrue("the bounded SQLite page limit must exercise the SQLITE_FULL write path", sawSqliteFull);

        cache.close();
        decisions.close();
        library.close();
        OrbitMetadataCacheDatabase reopenedCache = newCache(context);
        OrbitMetadataUserDecisions reopenedDecisions = newDecisions(context);
        LocalLibraryStore reopenedLibrary = newLibrary(context);
        OrbitMetadataCacheDatabase.Display priorDisplay = reopenedCache.readProviderDisplay(
                PROFILE_ID, PROVIDER_ID, providerItem("Seed title", "Small synopsis"), 3_000_002L);
        assertNotNull("a failed write must leave the previous good cache snapshot readable", priorDisplay);
        assertEquals("Provider display title", priorDisplay.title);
        assertNull("the failed cache insert must roll back its candidate row",
                reopenedCache.readProviderDisplay(PROFILE_ID, PROVIDER_ID,
                        fullWriteSeed, 3_000_002L));
        assertDurableFixture(reopenedDecisions, reopenedLibrary);
    }

    @Test public void sqliteFullCatalogSynopsisRollsBackEarlierTitleField() {
        IsolatedDatabaseContext context = newIsolatedContext("sqlite-full-catalog");
        OrbitMetadataCacheDatabase cache = newCache(context);
        OrbitMetadataUserDecisions decisions = newDecisions(context);
        LocalLibraryStore library = newLibrary(context);
        saveDurableFixture(decisions, library);
        saveCacheFixture(cache, 5_000_000L);

        SQLiteDatabase db = cache.getWritableDatabase();
        db.disableWriteAheadLogging();
        assertFalse("the bounded-page fixture must use SQLite's single connection",
                db.isWriteAheadLoggingEnabled());
        long pageSize = db.getPageSize();
        long pageCount = scalarLong(db, "PRAGMA page_count");
        long freePages = scalarLong(db, "PRAGMA freelist_count");
        assertEquals("the catalog failure fixture must start without reusable free pages", 0L, freePages);

        AtomicReference<String> lastAttemptedField = new AtomicReference<>("");
        AtomicInteger successfulTitleFields = new AtomicInteger();
        AtomicInteger successfulSynopsisFields = new AtomicInteger();
        db.setCustomScalarFunction("p5_catalog_field_attempt", field -> {
            lastAttemptedField.set(field);
            return field;
        });
        db.setCustomScalarFunction("p5_catalog_field_success", field -> {
            if ("title".equals(field)) successfulTitleFields.incrementAndGet();
            if ("synopsis".equals(field)) successfulSynopsisFields.incrementAndGet();
            return field;
        });
        db.execSQL("CREATE TEMP TRIGGER p5_catalog_before_insert_probe "
                + "BEFORE INSERT ON main.catalog_field "
                + "WHEN NEW.source_ref='tmdb:movie:123' "
                + "BEGIN SELECT p5_catalog_field_attempt(NEW.field); END");
        db.execSQL("CREATE TEMP TRIGGER p5_catalog_after_insert_probe "
                + "AFTER INSERT ON main.catalog_field "
                + "WHEN NEW.source_ref='tmdb:movie:123' "
                + "BEGIN SELECT p5_catalog_field_success(NEW.field); END");

        long maximumBytes = (pageCount + 4L) * pageSize;
        long appliedMaximumBytes = db.setMaximumSize(maximumBytes);
        assertTrue("the page cap must allow title replacement but deny the large synopsis",
                appliedMaximumBytes <= maximumBytes + pageSize);
        assertEquals("the SQLite page cap must be the requested four-page growth window",
                pageCount + 4L, scalarLong(db, "PRAGMA max_page_count"));

        StringBuilder largeSynopsis = new StringBuilder(24_000);
        for (int index = 0; index < 24_000; index++) largeSynopsis.append('s');
        boolean sawSqliteFull = false;
        try {
            cache.saveCatalogTitle(new TitleCatalogRecord(123, "MOVIE", "Changed title",
                    largeSynopsis.toString(), "", "", ""), 5_000_001L);
        } catch (SQLiteFullException full) {
            sawSqliteFull = true;
        }
        Log.i(TAG, "Catalog SQLITE_FULL stage: attempted=" + lastAttemptedField.get()
                + " insertedTitle=" + successfulTitleFields.get()
                + " insertedSynopsis=" + successfulSynopsisFields.get()
                + " sawSqliteFull=" + sawSqliteFull);

        assertTrue("saveCatalogTitle must hit SQLITE_FULL on the synopsis field", sawSqliteFull);
        assertEquals("the title INSERT must succeed before the later synopsis INSERT is attempted",
                1, successfulTitleFields.get());
        assertEquals("the page-limit error must occur on the following synopsis field",
                "synopsis", lastAttemptedField.get());
        assertEquals("the oversized synopsis must not finish inserting",
                0, successfulSynopsisFields.get());

        cache.close();
        decisions.close();
        library.close();
        OrbitMetadataCacheDatabase reopenedCache = newCache(context);
        OrbitMetadataUserDecisions reopenedDecisions = newDecisions(context);
        LocalLibraryStore reopenedLibrary = newLibrary(context);
        TitleCatalogRecord priorCatalog = reopenedCache.readCatalogTitle(123, "MOVIE", 5_000_002L);
        assertNotNull("the original catalog record must remain after the failed transaction", priorCatalog);
        assertEquals("an earlier title replacement must roll back with the synopsis failure",
                "Catalog title", priorCatalog.title);
        assertEquals("the original synopsis must remain after rollback", "Catalog synopsis",
                priorCatalog.synopsis);
        assertDurableFixture(reopenedDecisions, reopenedLibrary);
    }

    @Test public void metadataResetClearsOnlyCacheAndPreservesLibraryAndOverrides() {
        IsolatedDatabaseContext context = newIsolatedContext("reset-cache-only");
        OrbitMetadataCacheDatabase cache = newCache(context);
        OrbitMetadataUserDecisions decisions = newDecisions(context);
        LocalLibraryStore library = newLibrary(context);
        saveDurableFixture(decisions, library);
        saveCacheFixture(cache, 4_000_000L);

        cache.resetCacheOnly();

        assertNull("metadata reset must clear cached provider details",
                cache.readProviderDisplay(PROFILE_ID, PROVIDER_ID,
                        providerItem("Seed title", "Small synopsis"), 4_000_001L));
        assertNull("metadata reset must clear cached catalog details",
                cache.readCatalogTitle(123, "MOVIE", 4_000_001L));
        cache.close();
        decisions.close();
        library.close();
        OrbitMetadataCacheDatabase reopenedCache = newCache(context);
        OrbitMetadataUserDecisions reopenedDecisions = newDecisions(context);
        LocalLibraryStore reopenedLibrary = newLibrary(context);
        assertNull("cache reset remains empty after helper close and reopen",
                reopenedCache.readProviderDisplay(PROFILE_ID, PROVIDER_ID,
                        providerItem("Seed title", "Small synopsis"), 4_000_002L));
        assertDurableFixture(reopenedDecisions, reopenedLibrary);
    }

    private void createVersionOneFixture(Context context) {
        SQLiteDatabase db = openFixtureDatabase(context);
        db.execSQL("CREATE TABLE user_display_override ("
                + "profile_scope TEXT NOT NULL CHECK(length(profile_scope)=64),"
                + "source_key TEXT NOT NULL CHECK(length(source_key)=64),"
                + "field TEXT NOT NULL CHECK(field IN ('TITLE','SYNOPSIS','GENRE','CAST','BACKDROP')) ,"
                + "display_value TEXT NOT NULL CHECK(length(display_value) BETWEEN 1 AND 24000),"
                + "revision INTEGER NOT NULL CHECK(revision>0),"
                + "modified_ms INTEGER NOT NULL CHECK(modified_ms>=0),"
                + "PRIMARY KEY(profile_scope,source_key,field))");
        insertOldDisplayOverride(db, "User correction from v1");
        db.setVersion(1);
        db.close();
    }

    private void createVersionTwoFixture(Context context) {
        SQLiteDatabase db = openFixtureDatabase(context);
        db.execSQL("CREATE TABLE user_display_override ("
                + "profile_scope TEXT NOT NULL CHECK(length(profile_scope)=64),"
                + "source_key TEXT NOT NULL CHECK(length(source_key)=64),"
                + "field TEXT NOT NULL CHECK(field IN ('TITLE','SYNOPSIS','GENRE','CAST','BACKDROP')) ,"
                + "display_value TEXT NOT NULL CHECK(length(display_value) BETWEEN 1 AND 24000),"
                + "revision INTEGER NOT NULL CHECK(revision>0),"
                + "modified_ms INTEGER NOT NULL CHECK(modified_ms>=0),"
                + "PRIMARY KEY(profile_scope,source_key,field))");
        db.execSQL("CREATE TABLE user_catalog_link ("
                + "profile_scope TEXT NOT NULL CHECK(length(profile_scope)=64),"
                + "source_key TEXT NOT NULL CHECK(length(source_key)=64),"
                + "catalog TEXT NOT NULL CHECK(catalog='TMDB'),"
                + "media_kind TEXT NOT NULL CHECK(media_kind IN ('MOVIE','SERIES')) ,"
                + "catalog_id INTEGER NOT NULL CHECK(catalog_id BETWEEN 1 AND 2147483647),"
                + "decision TEXT NOT NULL CHECK(decision IN ('LINK','REJECT')) ,"
                + "revision INTEGER NOT NULL CHECK(revision>0),"
                + "modified_ms INTEGER NOT NULL CHECK(modified_ms>=0),"
                + "PRIMARY KEY(profile_scope,source_key,catalog,media_kind))");
        insertOldDisplayOverride(db, "User correction from v2");
        ContentValues link = new ContentValues();
        link.put("profile_scope", PROFILE_SCOPE_SHA256);
        link.put("source_key", SOURCE_KEY_SHA256);
        link.put("catalog", "TMDB");
        link.put("media_kind", "SERIES");
        link.put("catalog_id", 7301);
        link.put("decision", "REJECT");
        link.put("revision", 4);
        link.put("modified_ms", 100L);
        db.insertOrThrow("user_catalog_link", null, link);
        db.setVersion(2);
        db.close();
    }

    private static SQLiteDatabase openFixtureDatabase(Context context) {
        File file = context.getDatabasePath(OrbitMetadataUserDecisions.DATABASE_NAME);
        return SQLiteDatabase.openOrCreateDatabase(file, null);
    }

    private static void insertOldDisplayOverride(SQLiteDatabase db, String title) {
        ContentValues row = new ContentValues();
        row.put("profile_scope", PROFILE_SCOPE_SHA256);
        row.put("source_key", SOURCE_KEY_SHA256);
        row.put("field", "TITLE");
        row.put("display_value", title);
        row.put("revision", 3);
        row.put("modified_ms", 100L);
        db.insertOrThrow("user_display_override", null, row);
    }

    private void saveCacheFixture(OrbitMetadataCacheDatabase cache, long nowMs) {
        MediaItem seed = providerItem("Seed title", "Small synopsis");
        MediaItem details = providerItem("Provider display title", "Provider details");
        cache.saveProviderDisplay(PROFILE_ID, PROVIDER_ID, seed, details, nowMs);
        cache.saveCatalogTitle(new TitleCatalogRecord(123, "MOVIE", "Catalog title",
                "Catalog synopsis", "2024", "https://image.tmdb.org/t/p/w500/poster.jpg",
                "https://image.tmdb.org/t/p/w500/backdrop.jpg"), nowMs);
    }

    private void saveDurableFixture(OrbitMetadataUserDecisions decisions,
                                    LocalLibraryStore library) {
        decisions.put(PROFILE_ID, PROVIDER_ID, STABLE_ID, DETAIL_URL,
                OrbitMetadataUserDecisions.Field.TITLE, "Manual display title", 100L);
        decisions.putTmdbLink(PROFILE_ID, PROVIDER_ID, STABLE_ID, DETAIL_URL,
                "MOVIE", 991, false, 100L);
        decisions.putTmdbLink(PROFILE_ID, PROVIDER_ID, STABLE_ID, DETAIL_URL,
                "MOVIE", 992, true, 200L);
        LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(STABLE_ID,
                PROVIDER_ID, "Saved Library title", "MOVIE", DETAIL_URL,
                "https://provider.invalid/poster/p5.jpg", "2020", "Saved synopsis", "Saved creator");
        library.saveTitle(PROFILE_ID, title);
        assertTrue("playback progress fixture must persist", library.recordPlaybackProgress(
                PROFILE_ID, title, 125_000L, 600_000L, "episode-5", "Episode five", 2, 5));
        assertTrue("favorite fixture must persist", library.setFavorite(PROFILE_ID, STABLE_ID, true));
        assertTrue("watch status fixture must persist", library.setWatchStatus(
                PROFILE_ID, STABLE_ID, LocalLibraryStore.STATUS_WATCHING));
        LocalLibraryStore.Collection collection = library.createCollection(PROFILE_ID,
                "P5 durable fixture collection");
        libraryCollectionId = collection.id;
        assertTrue("collection membership fixture must persist", library.addToCollection(
                PROFILE_ID, libraryCollectionId, STABLE_ID));
    }

    private void assertDurableFixture(OrbitMetadataUserDecisions decisions,
                                      LocalLibraryStore library) {
        assertEquals("durable display correction", "Manual display title",
                decisions.read(PROFILE_ID, PROVIDER_ID, STABLE_ID, DETAIL_URL,
                        OrbitMetadataUserDecisions.Field.TITLE));
        OrbitMetadataUserDecisions.TmdbLink link = decisions.readTmdbLink(PROFILE_ID,
                PROVIDER_ID, STABLE_ID, DETAIL_URL, "MOVIE");
        assertNotNull("the typed user decision must remain present", link);
        assertEquals(992, link.id);
        assertEquals("MOVIE", link.kind);
        assertTrue("the latest explicit TMDB decision is a rejection", link.rejected);
        assertEquals("the accepted link followed by the rejection must advance its revision",
                2L, link.revision);
        LocalLibraryStore.SavedTitle saved = library.getSavedTitle(PROFILE_ID, STABLE_ID);
        assertNotNull("the saved Library row must remain present", saved);
        assertEquals("Saved Library title", saved.title);
        assertEquals("provider source ID must survive", PROVIDER_ID, saved.sourceId);
        assertEquals("media type must survive", "MOVIE", saved.mediaType);
        assertEquals("detail action URL must survive", DETAIL_URL, saved.detailUrl);
        assertEquals("poster URL must survive", "https://provider.invalid/poster/p5.jpg", saved.posterUrl);
        assertEquals("year must survive", "2020", saved.year);
        assertEquals("synopsis must survive", "Saved synopsis", saved.synopsis);
        assertEquals("creator must survive", "Saved creator", saved.creator);
        assertTrue("favorite state must survive", saved.favorite);
        assertEquals(LocalLibraryStore.STATUS_WATCHING, saved.watchStatus);
        assertEquals("saved title playback progress must survive", 125_000L, saved.progressMs);
        assertEquals("saved title duration must survive", 600_000L, saved.durationMs);
        assertEquals("resume episode ID must survive", "episode-5", saved.resumeEpisodeId);
        assertEquals("resume episode title must survive", "Episode five", saved.resumeEpisodeTitle);
        assertEquals(2, saved.resumeSeason);
        assertEquals(5, saved.resumeEpisodeNumber);
        assertNotNull("the one saved collection must survive", libraryCollectionId);
        assertTrue("collection membership must survive", library.isInCollection(
                PROFILE_ID, libraryCollectionId, STABLE_ID));
        List<LocalLibraryStore.SavedTitle> collectionTitles = library.getCollectionTitles(
                PROFILE_ID, libraryCollectionId);
        assertEquals("collection membership title count must survive", 1, collectionTitles.size());
        assertEquals("collection title must survive", "Saved Library title", collectionTitles.get(0).title);
        assertEquals("continue-watching state must survive", STABLE_ID,
                library.getContinueWatching(PROFILE_ID, 10).get(0).stableId);

        JSONObject archive = library.exportArchiveState();
        JSONArray savedTitles = archive.optJSONArray("savedTitles");
        JSONArray playback = archive.optJSONArray("playbackProgress");
        JSONArray collections = archive.optJSONArray("collections");
        JSONArray memberships = archive.optJSONArray("collectionMemberships");
        assertNotNull("backup payload must retain saved Library rows", savedTitles);
        assertNotNull("backup payload must retain playback rows", playback);
        assertNotNull("backup payload must retain collections", collections);
        assertNotNull("backup payload must retain collection memberships", memberships);
        assertEquals(1, savedTitles.length());
        assertEquals(1, playback.length());
        assertEquals(1, collections.length());
        assertEquals(1, memberships.length());
        JSONObject savedBackupRow = savedTitles.optJSONObject(0);
        JSONObject playbackBackupRow = playback.optJSONObject(0);
        assertNotNull(savedBackupRow);
        assertNotNull(playbackBackupRow);
        assertEquals(STABLE_ID, savedBackupRow.optString("stableId"));
        assertEquals(PROVIDER_ID, savedBackupRow.optString("sourceId"));
        assertEquals("MOVIE", savedBackupRow.optString("mediaType"));
        assertEquals(DETAIL_URL, savedBackupRow.optString("detailUrl"));
        assertTrue(savedBackupRow.optBoolean("favorite"));
        assertEquals(LocalLibraryStore.STATUS_WATCHING, savedBackupRow.optString("watchStatus"));
        assertEquals(125_000L, savedBackupRow.optLong("progressMs"));
        assertEquals("episode-5", playbackBackupRow.optString("resumeEpisodeId"));
        assertEquals(2, playbackBackupRow.optInt("resumeSeason"));
        assertEquals(5, playbackBackupRow.optInt("resumeEpisodeNumber"));
        JSONObject collectionBackupRow = collections.optJSONObject(0);
        JSONObject membershipBackupRow = memberships.optJSONObject(0);
        assertNotNull(collectionBackupRow);
        assertNotNull(membershipBackupRow);
        assertEquals(libraryCollectionId, collectionBackupRow.optString("collectionId"));
        assertEquals("P5 durable fixture collection", collectionBackupRow.optString("name"));
        assertEquals(libraryCollectionId, membershipBackupRow.optString("collectionId"));
        assertEquals(STABLE_ID, membershipBackupRow.optString("stableId"));
    }

    private static MediaItem providerItem(String title, String synopsis) {
        return new MediaItem(STABLE_ID, title, MediaKind.MOVIE, DETAIL_URL,
                "", "2020", synopsis);
    }

    private IsolatedDatabaseContext newIsolatedContext(String name) {
        File directory = new File(isolatedRoot, name);
        assertTrue("Could not create isolated database path " + name, directory.mkdirs());
        return new IsolatedDatabaseContext(targetContext, directory);
    }

    private OrbitMetadataCacheDatabase newCache(Context context) {
        OrbitMetadataCacheDatabase helper = new OrbitMetadataCacheDatabase(context);
        openedHelpers.add(helper);
        return helper;
    }

    private OrbitMetadataUserDecisions newDecisions(Context context) {
        OrbitMetadataUserDecisions helper = new OrbitMetadataUserDecisions(context);
        openedHelpers.add(helper);
        return helper;
    }

    private LocalLibraryStore newLibrary(Context context) {
        LocalLibraryStore helper = new LocalLibraryStore(context);
        openedHelpers.add(helper);
        return helper;
    }

    private static void assertTableExists(SQLiteDatabase db, String tableName) {
        try (Cursor cursor = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                new String[]{tableName})) {
            assertTrue("Expected migrated table " + tableName, cursor.moveToFirst());
        }
    }

    private static long scalarLong(SQLiteDatabase db, String query) {
        try (Cursor cursor = db.rawQuery(query, null)) {
            assertTrue("SQLite scalar query returned no row: " + query, cursor.moveToFirst());
            return cursor.getLong(0);
        }
    }

    private static void assertDatabaseCorrupt(File file) {
        SQLiteDatabase probe = null;
        boolean corruptionDetected = false;
        try {
            probe = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                    SQLiteDatabase.OPEN_READONLY, new DatabaseErrorHandler() {
                        @Override public void onCorruption(SQLiteDatabase database) {
                            // Keep the fixture intact; production recovery runs after this probe.
                        }
                    });
            try (Cursor ignored = probe.rawQuery("PRAGMA integrity_check", null)) {
                if (ignored.moveToFirst()) ignored.getString(0);
            }
        } catch (SQLiteDatabaseCorruptException expected) {
            corruptionDetected = true;
        } finally {
            if (probe != null) probe.close();
        }
        assertTrue("the corruption fixture must trigger SQLite's corruption classification",
                corruptionDetected);
    }

    private static boolean deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) if (!deleteRecursively(child)) return false;
        }
        return file.delete() || !file.exists();
    }

    /** Redirects SQLiteOpenHelper to the test's private directory, never app databases. */
    private static final class IsolatedDatabaseContext extends ContextWrapper {
        private final File directory;

        IsolatedDatabaseContext(Context base, File directory) {
            super(base);
            this.directory = directory;
        }

        @Override public Context getApplicationContext() { return this; }

        @Override public File getDatabasePath(String name) {
            return new File(directory, name);
        }

        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                CursorFactory factory) {
            return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory);
        }

        @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                CursorFactory factory, DatabaseErrorHandler errorHandler) {
            return SQLiteDatabase.openOrCreateDatabase(
                    getDatabasePath(name).getAbsolutePath(), factory, errorHandler);
        }

        @Override public boolean deleteDatabase(String name) {
            File database = getDatabasePath(name);
            String[] suffixes = {"", "-journal", "-shm", "-wal"};
            for (String suffix : suffixes) {
                File candidate = new File(database.getPath() + suffix);
                if (candidate.exists() && !candidate.delete()) return false;
            }
            return true;
        }
    }
}
