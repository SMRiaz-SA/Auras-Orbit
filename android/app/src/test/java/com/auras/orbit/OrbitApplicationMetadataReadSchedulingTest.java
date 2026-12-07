package com.auras.orbit;

import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;

import org.junit.Test;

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
