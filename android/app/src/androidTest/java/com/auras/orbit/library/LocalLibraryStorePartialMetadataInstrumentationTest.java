package com.auras.orbit.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.UUID;

/** Partial provider refreshes keep already saved title artwork and metadata. */
@RunWith(AndroidJUnit4.class)
public final class LocalLibraryStorePartialMetadataInstrumentationTest {
    @Test
    public void savingPartialProviderResultDoesNotErasePreviouslySavedPosterOrText() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalLibraryStore library = new LocalLibraryStore(target);
        String profileId = "partial-art-profile-" + UUID.randomUUID();
        String stableId = "partial-art-title-" + UUID.randomUUID();
        String poster = "orbit-library-artwork:" + repeat('a', 64) + ":" + repeat('b', 64);
        try {
            library.saveTitle(profileId, new LocalLibraryStore.SavedTitle(stableId,
                    "fixture-provider", "Star Trek: Strange New Worlds", "SERIES",
                    "https://provider.invalid/title/strange-new-worlds", poster,
                    "2022", "A complete saved description."));

            library.saveTitle(profileId, new LocalLibraryStore.SavedTitle(stableId,
                    "", "Star Trek: Strange New Worlds", "UNKNOWN",
                    "", "", "", ""));

            LocalLibraryStore.SavedTitle saved = library.getSavedTitle(profileId, stableId);
            assertNotNull("the title remains in the library", saved);
            assertEquals("the prior retained poster remains available", poster, saved.posterUrl);
            assertEquals("the prior year remains available", "2022", saved.year);
            assertEquals("the prior description remains available",
                    "A complete saved description.", saved.synopsis);
            assertEquals("the provider identity remains available", "fixture-provider",
                    saved.sourceId);
            assertEquals("the known media type remains available", "SERIES", saved.mediaType);
            assertEquals("the provider locator remains available",
                    "https://provider.invalid/title/strange-new-worlds", saved.detailUrl);

            String replacementPoster = "orbit-library-artwork:" + repeat('c', 64)
                    + ":" + repeat('d', 64);
            library.saveTitle(profileId, new LocalLibraryStore.SavedTitle(stableId,
                    "fixture-provider-refreshed", "Star Trek: Strange New Worlds", "SERIES",
                    "https://provider.invalid/title/strange-worlds-refreshed", replacementPoster,
                    "2023", "A refreshed description."));

            LocalLibraryStore.SavedTitle refreshed = library.getSavedTitle(profileId, stableId);
            assertNotNull("the refreshed title remains in the library", refreshed);
            assertEquals("a valid replacement poster can still update the saved title",
                    replacementPoster, refreshed.posterUrl);
            assertEquals("non-empty year metadata can be refreshed", "2023", refreshed.year);
            assertEquals("non-empty synopsis metadata can be refreshed",
                    "A refreshed description.", refreshed.synopsis);
            assertEquals("a non-empty provider identity can be refreshed",
                    "fixture-provider-refreshed", refreshed.sourceId);
            assertEquals("a non-empty provider locator can be refreshed",
                    "https://provider.invalid/title/strange-worlds-refreshed", refreshed.detailUrl);
        } finally {
            library.removeSavedTitle(profileId, stableId);
            library.close();
        }
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }
}
