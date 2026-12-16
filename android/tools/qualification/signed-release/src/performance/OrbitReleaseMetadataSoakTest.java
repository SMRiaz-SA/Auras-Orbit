package com.auras.orbit.performance;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class OrbitReleaseMetadataSoakTest {
    @Test public void boundedThirtyMinuteCacheSoak() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        QualificationGuard.requireDisposableUser(context);
        assertEquals("Explicit soak opt-in required", "true",
                InstrumentationRegistry.getArguments().getString("metadataSoak", ""));
        String id = context.getSharedPreferences("matched_catalogue_fixture_v1", Context.MODE_PRIVATE)
                .getString("profile", "");
        assertFalse("Seed fixture first", id.isEmpty());
        LocalProfileStore profiles = new LocalProfileStore(context);
        assertEquals(id, profiles.getActiveProfileId());
        assertNotNull(profiles.getActiveProfile());
        assertEquals("Orbit matched catalogue fixture v1", profiles.getActiveProfile().name);
        LocalLibraryStore library = new LocalLibraryStore(context);
        OrbitMetadataCacheDatabase cache = new OrbitMetadataCacheDatabase(context);
        try {
            List<LocalLibraryStore.SavedTitle> titles = library.getSavedTitles(id);
            assertEquals(240, titles.size());
            for (LocalLibraryStore.SavedTitle title : titles) {
                assertTrue(title.stableId.startsWith("stremio-item-"));
                assertTrue(title.sourceId.startsWith("stremio-"));
                assertTrue(title.posterUrl.startsWith("http://127.0.0.1:18766/art/"));
            }
            long start = SystemClock.elapsedRealtime();
            long operations = 0;
            int offset = 0;
            do {
                for (int i = 0; i < 24; i++) {
                    LocalLibraryStore.SavedTitle title = titles.get(offset++ % titles.size());
                    MediaItem item = new MediaItem(title.stableId, title.title,
                            MediaKind.valueOf(title.mediaType), title.detailUrl, title.posterUrl,
                            title.year, title.synopsis);
                    long now = System.currentTimeMillis();
                    cache.saveProviderDisplay(id, title.sourceId, item, item, now);
                    OrbitMetadataCacheDatabase.Display display =
                            cache.readProviderDisplay(id, title.sourceId, item, now);
                    assertNotNull(display);
                    assertEquals(title.title, display.title);
                    operations++;
                }
                Runtime runtime = Runtime.getRuntime();
                Log.i("OrbitReleaseSoak", "elapsedMs=" + (SystemClock.elapsedRealtime() - start)
                        + " pairs=" + operations + " usedHeap=" + (runtime.totalMemory() - runtime.freeMemory())
                        + " maxHeap=" + runtime.maxMemory()
                        + " nativeHeap=" + android.os.Debug.getNativeHeapAllocatedSize()
                        + " dbBytes=" + context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME).length()
                        + " walBytes=" + new java.io.File(context.getDatabasePath(OrbitMetadataCacheDatabase.DATABASE_NAME).getPath() + "-wal").length());
                SystemClock.sleep(10000);
            } while (SystemClock.elapsedRealtime() - start < 30 * 60 * 1000L);
            assertEquals(240, library.getSavedTitles(id).size());
            for (LocalLibraryStore.SavedTitle title : titles) {
                MediaItem item = new MediaItem(title.stableId, title.title, MediaKind.valueOf(title.mediaType),
                        title.detailUrl, title.posterUrl, title.year, title.synopsis);
                OrbitMetadataCacheDatabase.Display display = cache.readProviderDisplay(id, title.sourceId, item, System.currentTimeMillis());
                assertNotNull(display);
                assertEquals(title.title, display.title);
            }
        } finally {
            cache.close();
            library.close();
        }
    }
}

