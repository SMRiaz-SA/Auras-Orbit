package com.auras.orbit.stremio;

import android.content.Context;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.tvhome.TvHomeIntegration;
import com.auras.orbit.providers.HomeRequest;
import com.auras.orbit.providers.HomePage;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.SearchRequest;
import com.auras.orbit.providers.SearchType;
import java.util.ArrayList;
import java.util.List;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Explicit disposable TV lane. Cinemeta supplies metadata and catalogues only. */
@RunWith(AndroidJUnit4.class)
public final class TvLiveCatalogueQualificationTest {
    @Test public void publicCatalogueHomeSearchAndDetails() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Assume.assumeTrue("Explicit disposable TV lane required",
                "com.auras.orbit.queuerender".equals(context.getPackageName())
                && "true".equals(InstrumentationRegistry.getArguments().getString("orbitLiveCatalogue"))
                && TvHomeIntegration.supported(context));
        StremioAddonService service = new StremioAddonService(context);
        assertTrue("Existing add-ons must be preserved", service.getInstalledAddons().isEmpty());
        StremioAddonService.Preview preview =
                service.previewManifest("https://v3-cinemeta.strem.io/manifest.json");
        assertEquals("com.linvo.cinemeta", preview.manifest.id);
        StremioAddonRegistry.InstalledAddon installed = service.install(preview);
        try {
            StremioModels.Manifest manifest = service.refresh(installed);
            StremioMediaProvider provider = new StremioMediaProvider(service, installed, manifest);
            ArrayList<String> failures = new ArrayList<>();
            try {
                HomePage home = provider.loadHomePage(HomeRequest.forSessionHome());
                int cards = 0;
                for (com.auras.orbit.providers.HomeSection section : home.sections) cards += section.items.size();
                Log.i("OrbitLiveCatalogue", "Home sections=" + home.sections.size() + " cards=" + cards
                        + " retry=" + home.retryAvailable);
                if (cards == 0) failures.add("Home returned no titles, retry=" + home.retryAvailable);
            } catch (Exception error) {
                failures.add("Home: " + error.getMessage());
            }
            try {
                List<MediaItem> search = provider.search(new SearchRequest("Interstellar", SearchType.MOVIES, 1));
                if (search.isEmpty()) {
                    failures.add("Search returned no titles");
                } else {
                    MediaItem seed = search.get(0);
                    MediaItem details = provider.loadDetails(seed.detailUrl);
                    if (details == null || !seed.stableId.equals(details.stableId)) {
                        failures.add("Details identity mismatch");
                    } else {
                        Log.i("OrbitLiveCatalogue", "Search results=" + search.size()
                                + " details identity verified playback=" + provider.descriptor().playback);
                    }
                }
            } catch (Exception error) {
                failures.add("Search or details: " + error.getMessage());
            }
            assertTrue(failures.toString(), failures.isEmpty());
        } finally {
            service.uninstall(installed.installationId);
            assertTrue("Fixture add-on cleanup failed", service.getInstalledAddons().isEmpty());
        }
    }
}
