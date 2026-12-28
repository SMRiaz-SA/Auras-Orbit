package com.auras.orbit;

import android.content.Context;
import android.content.ContextWrapper;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.metadata.store.OrbitMetadataUserDecisions;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class MetadataStoreSchedulerInstrumentationTest {
    @Test public void appSavesAndReadsRealSqliteDecisionsWithSaturatedBackgroundQueue() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory = new File(target.getCacheDir(), "metadata-priority-" + UUID.randomUUID());
        assertTrue(directory.mkdirs());
        Context context = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getDatabasePath(String name) { return new File(directory, name); }
            @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                    SQLiteDatabase.CursorFactory factory) {
                return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory);
            }
            @Override public SQLiteDatabase openOrCreateDatabase(String name, int mode,
                    SQLiteDatabase.CursorFactory factory, android.database.DatabaseErrorHandler handler) {
                return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getAbsolutePath(), factory, handler);
            }
        };
        OrbitApplication app = new OrbitApplication();
        OrbitMetadataUserDecisions decisions = new OrbitMetadataUserDecisions(context);
        OrbitMetadataCacheDatabase cache = new OrbitMetadataCacheDatabase(context);
        set(app, "metadataUserDecisions", decisions);
        set(app, "metadataCacheDatabase", cache);
        Field field = OrbitApplication.class.getDeclaredField("metadataWorker");
        field.setAccessible(true);
        MetadataStoreScheduler scheduler = (MetadataStoreScheduler) field.get(app);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch saved = new CountDownLatch(3), read = new CountDownLatch(1);
        java.util.List<Boolean> results = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        AtomicReference<OrbitApplication.MetadataDisplaySnapshot> snapshot = new AtomicReference<>();
        MediaItem seed = new MediaItem("fixture", "Fixture", MediaKind.MOVIE,
                "https://provider.invalid/fixture", "", "2024", "");
        try {
            scheduler.execute(() -> {
                started.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 128; i++) scheduler.execute(() -> {});
            app.updateUserTmdbLink("profile", "provider", seed, 603, false,
                    ok -> { results.add(ok); saved.countDown(); });
            app.updateUserTmdbLink("profile", "provider", seed, 603, true,
                    ok -> { results.add(ok); saved.countDown(); });
            app.updateUserDisplayCorrection("profile", "provider", seed,
                    OrbitMetadataUserDecisions.Field.TITLE, "Corrected",
                    ok -> { results.add(ok); saved.countDown(); });
            app.readSafeMetadataDisplay("profile", "provider", seed,
                    value -> { snapshot.set(value); read.countDown(); });
            release.countDown();
            assertTrue(saved.await(15, TimeUnit.SECONDS));
            assertTrue(read.await(15, TimeUnit.SECONDS));
            assertEquals(java.util.Arrays.asList(true, true, true), results);
            assertNotNull(snapshot.get());
            assertTrue(snapshot.get().tmdbDecisionReadSucceeded);
            assertNotNull(snapshot.get().tmdbLink);
            assertTrue(snapshot.get().tmdbLink.rejected);
            assertEquals("Corrected", snapshot.get().userTitle);
        } finally {
            release.countDown();
            scheduler.shutdownNow();
            cache.close(); decisions.close();
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
    }

    private static void set(OrbitApplication app, String name, Object value) throws Exception {
        Field field = OrbitApplication.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(app, value);
    }
}
