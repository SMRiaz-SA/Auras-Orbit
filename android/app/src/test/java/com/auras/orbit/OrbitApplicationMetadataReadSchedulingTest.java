package com.auras.orbit;

import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class OrbitApplicationMetadataReadSchedulingTest {
    @Test
    public void cachedProviderCardReadsPublishSmallChunksBeforeTheBatchFinishes() {
        List<OrbitApplication.ProviderCatalogCardReadUpdate> updates = new ArrayList<>();
        OrbitApplication.ProviderCatalogCardReadBatch batch =
                new OrbitApplication.ProviderCatalogCardReadBatch(2, updates::add);
        OrbitApplication.ProviderCatalogCardDisplay firstDisplay =
                new OrbitApplication.ProviderCatalogCardDisplay(null, null, null, null, false);
        OrbitApplication.ProviderCatalogCardDisplay secondDisplay =
                new OrbitApplication.ProviderCatalogCardDisplay(null, null, null, null, false);

        batch.complete("first", firstDisplay);
        assertTrue(updates.isEmpty());

        batch.complete("second", secondDisplay);

        assertEquals(1, updates.size());
        assertFalse(updates.get(0).complete);
        assertEquals(2, updates.get(0).completedKeys.size());
        assertSame(firstDisplay, updates.get(0).records.get("first"));
        assertSame(secondDisplay, updates.get(0).records.get("second"));

        batch.complete("third", null);
        assertEquals(1, updates.size());

        batch.finish();

        assertEquals(2, updates.size());
        assertTrue(updates.get(1).complete);
        assertEquals(1, updates.get(1).completedKeys.size());
        assertEquals("third", updates.get(1).completedKeys.get(0));
        assertTrue(updates.get(1).records.isEmpty());
    }

    @Test
    public void queuedEditRunsBetweenCardReadChunksAndOnlyConfirmedMissesAreComplete() {
        ArrayDeque<Runnable> queue = new ArrayDeque<>();
        List<String> order = new ArrayList<>();
        List<OrbitApplication.ProviderCatalogCardReadUpdate> updates = new ArrayList<>();
        OrbitApplication.ProviderCatalogCardReadBatch batch =
                new OrbitApplication.ProviderCatalogCardReadBatch(2, updates::add);
        OrbitApplication.ProviderCatalogCardDisplay partial =
                new OrbitApplication.ProviderCatalogCardDisplay(null, "Edit", null, null, false);

        batch.schedule(queue::addLast, 4, index -> {
            order.add("read" + index);
            if (index == 0) batch.complete("miss", null);
            if (index == 1) batch.partial("partial", partial);
            if (index == 2) throw new IllegalStateException("store unavailable");
            if (index == 3) batch.complete("last", null);
        });
        queue.addLast(() -> order.add("edit"));
        while (!queue.isEmpty()) queue.removeFirst().run();

        assertEquals(java.util.Arrays.asList("read0", "read1", "edit", "read2", "read3"), order);
        assertEquals(2, updates.size());
        assertEquals(java.util.Collections.singletonList("miss"), updates.get(0).completedKeys);
        assertSame(partial, updates.get(0).records.get("partial"));
        assertFalse(updates.get(0).complete);
        assertEquals(java.util.Collections.singletonList("last"), updates.get(1).completedKeys);
        assertTrue(updates.get(1).complete);
    }

    @Test
    public void rejectedContinuationLeavesUnreadCardsRetryable() {
        ArrayDeque<Runnable> queue = new ArrayDeque<>();
        Executor worker = task -> {
            if (!queue.isEmpty()) throw new RejectedExecutionException();
            queue.add(task);
        };
        List<OrbitApplication.ProviderCatalogCardReadUpdate> updates = new ArrayList<>();
        OrbitApplication.ProviderCatalogCardReadBatch batch =
                new OrbitApplication.ProviderCatalogCardReadBatch(1, updates::add);
        batch.schedule(worker, 2, index -> batch.complete("read" + index, null));
        queue.getFirst().run();
        assertEquals(2, updates.size());
        assertEquals("read0", updates.get(0).completedKeys.get(0));
        assertTrue(updates.get(1).complete);
        assertTrue(updates.get(1).completedKeys.isEmpty());
        assertTrue(updates.get(1).records.isEmpty());
    }

    @Test
    public void cachedProviderFieldsSurviveUnavailableCatalogIdentity() {
        OrbitMetadataCacheDatabase.Display providerCache =
                new OrbitMetadataCacheDatabase.Display("Provider title", "Provider synopsis",
                        "2001", "https://provider.invalid/poster.jpg", true);

        OrbitApplication.ProviderCatalogCardDisplay display =
                OrbitApplication.providerCatalogDisplayWithCatalogFallback(providerCache,
                        "Corrected title", "Corrected synopsis", 0, false, null, "MOVIE");

        assertNotNull(display);
        assertSame(providerCache, display.providerCache);
        assertEquals("Corrected title", display.userTitle);
        assertEquals("Corrected synopsis", display.userSynopsis);
        assertNull(display.catalog);
        assertFalse(display.catalogMatchVerified);
    }

    @Test
    public void rejectedReadCompletesWithUnavailableSnapshot() {
        Executor rejectingWorker = command -> { throw new RejectedExecutionException(); };
        AtomicReference<OrbitApplication.MetadataDisplaySnapshot> delivered =
                new AtomicReference<>();
        Consumer<Runnable> runOnMain = Runnable::run;
        Consumer<OrbitApplication.MetadataDisplaySnapshot> receive = delivered::set;
        boolean accepted = OrbitApplication.submitSafeMetadataRead(rejectingWorker, runOnMain,
                () -> { throw new AssertionError("rejected work must not run"); }, receive);

        assertFalse(accepted);
        OrbitApplication.MetadataDisplaySnapshot snapshot = delivered.get();
        assertNotNull(snapshot);
        assertNull(snapshot.cache);
        assertNull(snapshot.userTitle);
        assertNull(snapshot.userSynopsis);
        assertNull(snapshot.tmdbLink);
        assertFalse(snapshot.tmdbDecisionReadSucceeded);
    }

    @Test
    public void acceptedReadIsSubmittedWithoutSyntheticFailure() {
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicReference<OrbitApplication.MetadataDisplaySnapshot> delivered =
                new AtomicReference<>();
        Executor worker = queued::set;
        Consumer<Runnable> runOnMain = Runnable::run;
        Consumer<OrbitApplication.MetadataDisplaySnapshot> receive = delivered::set;
        boolean accepted = OrbitApplication.submitSafeMetadataRead(worker, runOnMain,
                (Runnable) () -> { }, receive);

        assertTrue(accepted);
        assertNotNull(queued.get());
        assertNull(delivered.get());
    }

    @Test
    public void addingCatalogRecordPreservesExistingCardProjection() {
        OrbitMetadataCacheDatabase.Display providerCache =
                new OrbitMetadataCacheDatabase.Display("Provider", "Provider synopsis",
                        "1999", "https://provider.invalid/poster.jpg", true);
        OrbitMetadataCacheDatabase.Display newerProviderCache =
                new OrbitMetadataCacheDatabase.Display("New cache", "New synopsis",
                        "2000", "https://provider.invalid/new-poster.jpg", true);
        OrbitApplication.ProviderCatalogCardDisplay existing =
                new OrbitApplication.ProviderCatalogCardDisplay(providerCache,
                        "Corrected title", "Corrected synopsis", null, false);
        OrbitApplication.MetadataDisplaySnapshot snapshot =
                new OrbitApplication.MetadataDisplaySnapshot(newerProviderCache,
                        null, null, null, true);
        TitleCatalogRecord catalog = new TitleCatalogRecord(603, "MOVIE", "The Matrix",
                "Catalog synopsis", "1999", "https://image.tmdb.org/t/p/original/matrix.jpg", "");

        OrbitApplication.ProviderCatalogCardDisplay merged =
                OrbitApplication.withProviderCatalogCard(existing, snapshot, catalog);

        assertSame(newerProviderCache, merged.providerCache);
        assertEquals("Corrected title", merged.userTitle);
        assertEquals("Corrected synopsis", merged.userSynopsis);
        assertSame(catalog, merged.catalog);
        assertTrue(merged.catalogMatchVerified);
    }

    @Test
    public void catalogRecordUsesFreshSnapshotWhenCardProjectionIsNotCached() {
        OrbitMetadataCacheDatabase.Display providerCache =
                new OrbitMetadataCacheDatabase.Display("Provider", "Provider synopsis",
                        "1999", "https://provider.invalid/poster.jpg", true);
        OrbitApplication.MetadataDisplaySnapshot snapshot =
                new OrbitApplication.MetadataDisplaySnapshot(providerCache,
                        "Corrected title", "Corrected synopsis", null, true);
        TitleCatalogRecord catalog = new TitleCatalogRecord(603, "MOVIE", "The Matrix",
                "Catalog synopsis", "1999", "https://image.tmdb.org/t/p/original/matrix.jpg", "");

        OrbitApplication.ProviderCatalogCardDisplay merged =
                OrbitApplication.withProviderCatalogCard(null, snapshot, catalog);

        assertSame(providerCache, merged.providerCache);
        assertEquals("Corrected title", merged.userTitle);
        assertEquals("Corrected synopsis", merged.userSynopsis);
        assertSame(catalog, merged.catalog);
    }

    @Test
    public void freshSnapshotReplacesStaleCachedCorrections() {
        OrbitApplication.ProviderCatalogCardDisplay existing =
                new OrbitApplication.ProviderCatalogCardDisplay(null,
                        "Old correction", "Old synopsis", null, false);
        OrbitApplication.MetadataDisplaySnapshot snapshot =
                new OrbitApplication.MetadataDisplaySnapshot(null,
                        "Current correction", "Current synopsis", null, true);
        TitleCatalogRecord catalog = new TitleCatalogRecord(603, "MOVIE", "The Matrix",
                "Catalog synopsis", "1999", "https://image.tmdb.org/t/p/original/matrix.jpg", "");

        OrbitApplication.ProviderCatalogCardDisplay merged =
                OrbitApplication.withProviderCatalogCard(existing, snapshot, catalog);

        assertEquals("Current correction", merged.userTitle);
        assertEquals("Current synopsis", merged.userSynopsis);
    }
}
