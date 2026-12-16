package com.auras.orbit.performance;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Collections;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class OrbitReleaseProfileSwitchTest {
    @Test public void switchesOwnedProfilesOneHundredTimes() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        QualificationGuard.requireDisposableUser(context);
        assertEquals("true", InstrumentationRegistry.getArguments().getString("profileSwitch", ""));
        String id = context.getSharedPreferences("matched_catalogue_fixture_v1", Context.MODE_PRIVATE)
                .getString("profile", "");
        assertFalse("Seed fixture first", id.isEmpty());
        LocalProfileStore profiles = new LocalProfileStore(context);
        assertEquals(1, profiles.getProfiles().size());
        assertEquals(id, profiles.getActiveProfileId());
        assertEquals("Orbit matched catalogue fixture v1", profiles.getActiveProfile().name);
        LocalProfileStore.Profile other = profiles.createProfile("Orbit switch qualification");
        assertNotNull(other);
        OrbitMetadataCacheDatabase cache = null;
        try {
            cache = new OrbitMetadataCacheDatabase(context);
            MediaItem item = new MediaItem("qualification-switch", "Switch fixture", MediaKind.MOVIE,
                    "qualification://switch", "", "", "");
            String source = "qualification-switch";
            long now = System.currentTimeMillis();
            assertNull(cache.readProviderDisplay(id, source, item, now));
            assertNull(cache.readProviderDisplay(other.id, source, item, now));
            cache.saveProviderDisplay(other.id, source, item, item, now);
            assertNull(cache.readProviderDisplay(id, source, item, now));
            for (int i = 0; i < 100; i++) {
                String selected = (i % 2 == 0) ? other.id : id;
                profiles.selectProfile(selected);
                assertEquals(selected, profiles.getActiveProfileId());
                OrbitMetadataCacheDatabase.Display display =
                        cache.readProviderDisplay(selected, source, item, now);
                if (selected.equals(other.id)) {
                    assertNotNull(display);
                    assertEquals(item.title, display.title);
                } else assertNull(display);
            }
        } finally {
            try {
                if (cache != null) cache.clearProfile(other.id);
            } finally {
                try {
                    assertTrue(profiles.rollbackArchiveProfileMerge(Collections.singleton(other.id), id));
                } finally {
                    if (cache != null) cache.close();
                }
            }
        }
    }
}
