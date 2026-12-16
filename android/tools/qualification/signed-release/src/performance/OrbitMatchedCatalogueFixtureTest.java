package com.auras.orbit.performance;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import com.auras.orbit.providers.HomeRequest;
import com.auras.orbit.providers.HomeSection;
import com.auras.orbit.stremio.StremioAddonService;
import com.auras.orbit.stremio.StremioAddonRegistry;
import com.auras.orbit.stremio.StremioMediaProvider;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.List;

import static org.junit.Assert.*;

/** Explicitly opted-in persistent fixture. Run one phase per instrumentation invocation. */
@RunWith(AndroidJUnit4.class)
public final class OrbitMatchedCatalogueFixtureTest {
    private static final String NAME = "Orbit matched catalogue fixture v1";
    private static final String URL = "http://127.0.0.1:18766/manifest.json";
    private static final String MANIFEST = "com.auras.orbit.fixture.matched";
    private static final int TITLES = 240;
    private static final int CONTINUE = 24;

    @Test public void runPhase() throws Exception {
        String phase = InstrumentationRegistry.getArguments().getString("matchedCataloguePhase", "");
        assertTrue("Explicit matchedCataloguePhase=seed,verify,cleanup required",
                phase.equals("seed") || phase.equals("verify") || phase.equals("cleanup"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        QualificationGuard.requireDisposableUser(context);
        String pkg = context.getPackageName();
        assertTrue("Disposable debug package required", pkg.equals("com.auras.orbit"));
        LocalProfileStore profiles = new LocalProfileStore(context);
        SharedPreferences marker = context.getSharedPreferences("matched_catalogue_fixture_v1", Context.MODE_PRIVATE);
        String id = marker.getString("profile", "");
        if (id.isEmpty()) {
            assertEquals("Only seed may initialize the fixture", "seed", phase);
            assertTrue("Refusing existing profiles", profiles.getProfiles().isEmpty());
            assertTrue("Refusing installed addons", new StremioAddonService(context).getInstalledAddons().isEmpty());
            for (String name : new String[]{"orbit_local_library.db", OrbitMetadataCacheDatabase.DATABASE_NAME}) {
                File file = context.getDatabasePath(name);
                requireEmptyDatabase(file);
            }
            LocalProfileStore.Profile profile = profiles.createProfile(NAME);
            assertNotNull(profile);
            id = profile.id;
            if (!marker.edit().putString("profile", id).commit()) {
                profiles.rollbackArchiveProfileMerge(java.util.Collections.singleton(id), "");
                fail("Could not persist ownership marker");
            }
            profiles.selectProfile(id);
        }
        List<LocalProfileStore.Profile> existing = profiles.getProfiles();
        assertEquals("Refusing mixed profile state", 1, existing.size());
        assertEquals(id, existing.get(0).id);
        assertEquals(NAME, existing.get(0).name);
        assertEquals(id, profiles.getActiveProfileId());

        String installation = sha256(URL);
        String expectedSource = "stremio-" + sha256(id + "\n" + "stremio-" + installation).substring(0, 32);
        java.util.Set<String> expectedIds = new java.util.HashSet<>();
        String[] catalogs = {"films", "series", "documentaries"};
        String[] types = {"movie", "series", "movie"};
        for (int c = 0; c < catalogs.length; c++) {
            for (int n = 0; n < 80; n++) {
                expectedIds.add("stremio-item-" + sha256(installation + "\n" + types[c]
                        + "\nmatched-" + catalogs[c] + "-" + n).substring(0, 32));
            }
        }
        LocalLibraryStore library = new LocalLibraryStore(context);
        OrbitMetadataCacheDatabase cache = new OrbitMetadataCacheDatabase(context);
        try {
            if (phase.equals("cleanup")) {
                for (LocalLibraryStore.SavedTitle title : library.getSavedTitles(id)) {
                    assertTrue("Refusing non-fixture title", expectedSource.equals(title.sourceId)
                            && expectedIds.contains(title.stableId));
                }
                // Delete only the owned profile's rows. Preserve other database contents.
                SQLiteDatabase db = library.getWritableDatabase();
                db.beginTransaction();
                try {
                    for (String table : new String[]{"collection_memberships", "collections",
                            "playback_progress", "episode_watch_states", "recent_searches", "saved_titles"}) {
                        db.delete(table, "profile_id=?", new String[]{id});
                    }
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
                cache.clearProfile(id);
                StremioAddonService service = new StremioAddonService(context);
                for (StremioAddonRegistry.InstalledAddon addon : service.getInstalledAddons()) {
                    if (MANIFEST.equals(addon.manifestId) && installation.equals(addon.installationId)) {
                        service.uninstall(addon.installationId);
                    }
                }
                assertTrue(profiles.rollbackArchiveProfileMerge(
                        java.util.Collections.singleton(id), ""));
                assertTrue(marker.edit().clear().commit());
                return;
            }
            if (phase.equals("seed")) {
                StremioAddonService service = new StremioAddonService(context);
                StremioAddonRegistry.InstalledAddon addon = null;
                for (StremioAddonRegistry.InstalledAddon candidate : service.getInstalledAddons()) {
                    assertEquals("Refusing unrelated addon", MANIFEST, candidate.manifestId);
                    assertEquals("Refusing unrelated installation", installation, candidate.installationId);
                    addon = candidate;
                }
                if (addon == null) {
                    StremioAddonService.Preview preview = service.previewManifest(URL);
                    assertEquals(MANIFEST, preview.manifest.id);
                    addon = service.install(preview);
                }
                StremioMediaProvider provider = new StremioMediaProvider(service, addon, service.refresh(addon));
                String source = "stremio-" + sha256(id + "\n" + provider.descriptor().id).substring(0, 32);
                List<MediaItem> items = new java.util.ArrayList<>();
                for (HomeSection section : provider.loadHome(new HomeRequest(1, "", java.util.Collections.emptyList()))) {
                    items.addAll(section.items);
                }
                assertEquals("Expected three 80-item catalogs", TITLES, items.size());
                long now = System.currentTimeMillis();
                for (int i = 0; i < items.size(); i++) {
                    MediaItem item = items.get(i);
                    LocalLibraryStore.SavedTitle title = new LocalLibraryStore.SavedTitle(
                            item.stableId, source, item.title, item.kind.name(), item.detailUrl,
                            item.posterUrl, item.year, item.overview, "Fixture Studio");
                    library.saveTitle(id, title);
                    if (i < CONTINUE) {
                        assertTrue(library.recordPlaybackProgress(id, title, 120_000L + i * 1000L,
                                2_400_000L, "episode-1", "Episode 1", 1, 1));
                    }
                    cache.saveProviderDisplay(id, source, item, item, now);
                }
            }
            List<LocalLibraryStore.SavedTitle> titles = library.getSavedTitles(id);
            assertEquals(TITLES, titles.size());
            assertEquals(CONTINUE, library.getContinueWatching(id, TITLES).size());
            long now = System.currentTimeMillis();
            for (LocalLibraryStore.SavedTitle title : titles) {
                assertTrue(expectedIds.contains(title.stableId));
                assertTrue(expectedSource.equals(title.sourceId));
                assertTrue(title.posterUrl.startsWith("http://127.0.0.1:18766/art/"));
                MediaItem item = new MediaItem(title.stableId, title.title,
                        MediaKind.valueOf(title.mediaType), title.detailUrl, title.posterUrl,
                        title.year, title.synopsis);
                OrbitMetadataCacheDatabase.Display display = cache.readProviderDisplay(id, title.sourceId, item, now);
                assertNotNull("Missing provider snapshot " + title.stableId, display);
                assertEquals(title.title, display.title);
            }
        } finally {
            cache.close();
            library.close();
        }
    }

    private static void requireEmptyDatabase(File file) {
        if (!file.exists()) return;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                corrupted -> { throw new android.database.sqlite.SQLiteException("Corrupt fixture database"); });
             android.database.Cursor tables = db.rawQuery(
                     "SELECT name FROM sqlite_master WHERE type='table'", null)) {
            while (tables.moveToNext()) {
                String name = tables.getString(0);
                if (name.equals("android_metadata") || name.startsWith("sqlite_")) continue;
                String quoted = "\"" + name.replace("\"", "\"\"") + "\"";
                try (android.database.Cursor rows = db.rawQuery("SELECT 1 FROM " + quoted + " LIMIT 1", null)) {
                    assertFalse("Refusing populated database table " + name, rows.moveToFirst());
                }
            }
        }
    }

    private static String sha256(String value) throws Exception {
        byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }
}
