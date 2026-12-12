package com.auras.orbit.ui;

import com.auras.orbit.OrbitApplication;
import com.auras.orbit.navigation.ShellRoute;
import com.auras.orbit.providers.MediaKind;
import com.auras.orbit.providers.MediaItem;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ProviderCatalogCardRequestBatchTest {
    @Test
    public void oneDisplayCardCanHaveIndependentPendingReadsOnHomeAndSearch() {
        String displayKey = OrbitApplication.providerCatalogDisplayKey(
                "profile", "provider", "same-card");

        String homePendingKey = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .providerCatalogCardPendingKey(ShellRoute.HOME, displayKey);
        String searchPendingKey = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .providerCatalogCardPendingKey(ShellRoute.SEARCH, displayKey);

        assertFalse(homePendingKey.equals(searchPendingKey));
        assertEquals(homePendingKey, OrbitShellActivity.ProviderCatalogCardRequestBatch
                .providerCatalogCardPendingKey(ShellRoute.HOME, displayKey));
    }

    @Test
    public void homeStartedResultMayRefreshSearchButNotHelpOrSettings() {
        assertTrue(OrbitShellActivity.ProviderCatalogCardRequestBatch
                .canRefreshProviderCardsFor(ShellRoute.HOME, ShellRoute.SEARCH,
                        true, true, false));
        assertFalse(OrbitShellActivity.ProviderCatalogCardRequestBatch
                .canRefreshProviderCardsFor(ShellRoute.HOME, ShellRoute.HELP,
                        true, true, false));
        assertFalse(OrbitShellActivity.ProviderCatalogCardRequestBatch
                .canRefreshProviderCardsFor(ShellRoute.HOME, ShellRoute.SETTINGS,
                        true, true, false));
        assertFalse(OrbitShellActivity.ProviderCatalogCardRequestBatch
                .canRefreshProviderCardsFor(ShellRoute.HOME, ShellRoute.SEARCH,
                        false, true, false));
        assertFalse(OrbitShellActivity.ProviderCatalogCardRequestBatch
                .canRefreshProviderCardsFor(ShellRoute.HOME, ShellRoute.SEARCH,
                        true, false, false));
        assertFalse(OrbitShellActivity.ProviderCatalogCardRequestBatch
                .canRefreshProviderCardsFor(ShellRoute.HOME, ShellRoute.SEARCH,
                        true, true, true));
    }

    @Test
    public void coalescedBatchKeepsBoundCardsOnceAndInArrivalOrder() {
        MediaItem firstBound = item("first");
        MediaItem secondBound = item("second");
        OrbitShellActivity.ProviderCatalogCardRequestBatch batch =
                new OrbitShellActivity.ProviderCatalogCardRequestBatch("profile", ShellRoute.HOME);

        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", firstBound));
        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", firstBound));
        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", secondBound));

        List<OrbitApplication.ProviderCatalogCardSeed> requested = batch.drain();

        assertEquals(2, requested.size());
        assertEquals("first", requested.get(0).item.stableId);
        assertEquals("second", requested.get(1).item.stableId);
        assertTrue(batch.drain().isEmpty());
    }

    @Test
    public void removedFlushCallbackCanBeRescheduledWithoutAnotherBind() {
        OrbitShellActivity.ProviderCatalogCardRequestBatch batch =
                new OrbitShellActivity.ProviderCatalogCardRequestBatch("profile", ShellRoute.HOME);
        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", item("pending")));

        assertTrue(batch.markFlushScheduled());
        batch.markFlushCallbackCancelled();

        assertTrue(batch.markFlushScheduled());
        assertEquals(1, batch.drain().size());
        assertFalse(batch.markFlushScheduled());
    }

    private static MediaItem item(String stableId) {
        return new MediaItem(stableId, stableId, MediaKind.MOVIE, "", "", "", "");
    }
}
