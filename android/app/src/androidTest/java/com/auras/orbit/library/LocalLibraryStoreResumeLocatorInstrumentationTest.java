package com.auras.orbit.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;

/** Profile/provider isolation checks for Continue Watching's retained provider locator. */
@RunWith(AndroidJUnit4.class)
public final class LocalLibraryStoreResumeLocatorInstrumentationTest {
    private static final long PROGRESS_MS = 12_000L;
    private static final long DURATION_MS = 90_000L;

    @Test
    public void blankLocatorRetainsOnlyMatchingProfileStableIdAndProviderLocator() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String suffix = UUID.randomUUID().toString();
        String profileA = "cw-locator-profile-a-" + suffix;
        String profileB = "cw-locator-profile-b-" + suffix;
        String providerA = "cw-locator-provider-a-" + suffix;
        String providerB = "cw-locator-provider-b-" + suffix;
        String profileStableId = "cw-locator-shared-title-" + suffix;
        String stableIdA = "cw-locator-stable-a-" + suffix;
        String stableIdB = "cw-locator-stable-b-" + suffix;
        String providerStableId = "cw-locator-provider-title-" + suffix;
        String expectedLocator = "https://cw-locator-fixture.invalid/title/" + suffix;

        try {
            LocalLibraryStore.SavedTitle originalProfileRow = title(profileStableId, providerA,
                    expectedLocator);
            assertTrue(library.recordPlaybackProgress(profileA, originalProfileRow,
                    PROGRESS_MS, DURATION_MS, "", "", -1, -1));
            assertTrue("a blank locator update for the same profile, stable ID, and provider succeeds",
                    library.recordPlaybackProgress(profileA, title(profileStableId, providerA, ""),
                            PROGRESS_MS + 1L, DURATION_MS, "", "", -1, -1));
            assertEquals("the matching progress row keeps its current provider locator", expectedLocator,
                    requireProgress(library, profileA, profileStableId).detailUrl);

            assertTrue("the same stable ID can have an independent progress row in another profile",
                    library.recordPlaybackProgress(profileB, title(profileStableId, providerA, ""),
                            PROGRESS_MS, DURATION_MS, "", "", -1, -1));
            assertEquals("a matching title/provider in another profile receives no locator",
                    "", requireProgress(library, profileB, profileStableId).detailUrl);
            assertEquals("the second profile does not change the original profile locator", expectedLocator,
                    requireProgress(library, profileA, profileStableId).detailUrl);

            assertTrue(library.recordPlaybackProgress(profileA, title(stableIdA, providerA,
                    expectedLocator), PROGRESS_MS, DURATION_MS, "", "", -1, -1));
            assertTrue(library.recordPlaybackProgress(profileA, title(stableIdB, providerA, ""),
                    PROGRESS_MS, DURATION_MS, "", "", -1, -1));
            assertEquals("a different stable ID cannot inherit the locator", "",
                    requireProgress(library, profileA, stableIdB).detailUrl);
            assertEquals("updating another stable ID leaves the original locator intact", expectedLocator,
                    requireProgress(library, profileA, stableIdA).detailUrl);

            assertTrue(library.recordPlaybackProgress(profileA, title(providerStableId, providerA,
                    expectedLocator), PROGRESS_MS, DURATION_MS, "", "", -1, -1));
            assertTrue(library.recordPlaybackProgress(profileA, title(providerStableId, providerB, ""),
                    PROGRESS_MS + 1L, DURATION_MS, "", "", -1, -1));
            assertEquals("changing provider identity does not retain the prior provider locator", "",
                    requireProgress(library, profileA, providerStableId).detailUrl);
        } finally {
            library.removeContinueWatching(profileA, profileStableId);
            library.removeContinueWatching(profileB, profileStableId);
            library.removeContinueWatching(profileA, stableIdA);
            library.removeContinueWatching(profileA, stableIdB);
            library.removeContinueWatching(profileA, providerStableId);
            assertNull("the fixture leaves no playback row in profile A",
                    library.getPlaybackProgress(profileA, profileStableId));
            assertNull("the fixture leaves no playback row in profile B",
                    library.getPlaybackProgress(profileB, profileStableId));
            library.close();
        }
    }

    private static LocalLibraryStore.SavedTitle title(String stableId, String providerId,
            String detailUrl) {
        return new LocalLibraryStore.SavedTitle(stableId, providerId,
                "Continue Watching Locator Fixture", "MOVIE", detailUrl, "", "2026", "");
    }

    private static LocalLibraryStore.SavedTitle requireProgress(LocalLibraryStore library,
            String profileId, String stableId) {
        LocalLibraryStore.SavedTitle progress = library.getPlaybackProgress(profileId, stableId);
        assertNotNull("the expected fixture progress row exists", progress);
        return progress;
    }
}
