package com.auras.orbit.ui;

import com.auras.orbit.OrbitApplication;
import com.auras.orbit.metadata.MetadataDisplayProjection;
import com.auras.orbit.metadata.MetadataFieldPolicy;
import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.metadata.store.OrbitMetadataCacheDatabase;
import com.auras.orbit.metadata.store.OrbitMetadataUserDecisions;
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
    public void sameStableIdKeepsEachLegacyUrlForMigrationAndDisplay() {
        MediaItem first = new MediaItem("same", "Title", MediaKind.MOVIE,
                "https://provider.example/old", "", "", "");
        MediaItem second = new MediaItem("same", "Title", MediaKind.MOVIE,
                "https://provider.example/new", "", "", "");
        OrbitShellActivity.ProviderCatalogCardRequestBatch batch =
                new OrbitShellActivity.ProviderCatalogCardRequestBatch("profile", ShellRoute.HOME);
        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", first));
        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", second));
        batch.add(new OrbitApplication.ProviderCatalogCardSeed("provider", first));
        assertEquals(2, batch.drain().size());
        assertEquals(OrbitApplication.providerCatalogDisplayKey("profile", "provider", first.stableId),
                OrbitApplication.providerCatalogDisplayKey("profile", "provider", second.stableId));
        assertFalse(OrbitApplication.providerCatalogReadKey("profile", "provider", first.stableId,
                first.detailUrl).equals(OrbitApplication.providerCatalogReadKey("profile", "provider",
                second.stableId, second.detailUrl)));
    }

    @Test
    public void reconciliationRequiresTheSameResolvedDecisionAndKeepsUrlArtwork() {
        TitleCatalogRecord artwork = new TitleCatalogRecord(10, "MOVIE", "First", "", "", "", "");
        TitleCatalogRecord otherArtwork = new TitleCatalogRecord(20, "MOVIE", "Second", "", "", "", "");
        OrbitApplication.ProviderCatalogCardDisplay previous = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "Old title", "Old synopsis", artwork, true, "legacy-a");
        OrbitApplication.ProviderCatalogCardDisplay conflicting = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "Other title", "Other synopsis", otherArtwork, true, "legacy-b");
        assertEquals(previous, OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(previous, conflicting));
        OrbitApplication.ProviderCatalogCardDisplay matching = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "Updated title", null, otherArtwork, true, "legacy-a");
        OrbitApplication.ProviderCatalogCardDisplay reconciled =
                OrbitShellActivity.ProviderCatalogCardRequestBatch.reconcileProviderCardDecision(previous, matching);
        assertEquals("Updated title", reconciled.userTitle);
        assertEquals(null, reconciled.userSynopsis);
        assertEquals(artwork, reconciled.catalog);
        assertTrue(reconciled.catalogMatchVerified);
        assertEquals(previous, OrbitShellActivity.ProviderCatalogCardRequestBatch.reconcileProviderCardDecision(previous,
                new OrbitApplication.ProviderCatalogCardDisplay(null, "Unknown", null, null, false)));
    }

    @Test
    public void manualDecisionSupersedesOnlyMatchingIdentityAndKind() {
        TitleCatalogRecord automatic = new TitleCatalogRecord(10, "MOVIE", "Automatic", "", "", "", "");
        TitleCatalogRecord linked = new TitleCatalogRecord(20, "MOVIE", "Linked", "", "", "", "");
        OrbitApplication.ProviderCatalogCardDisplay original = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "Original", null, automatic, true, "decision", "MOVIE", null);
        OrbitApplication.ProviderCatalogCardDisplay automaticOther = new OrbitApplication.ProviderCatalogCardDisplay(
                null, null, null, linked, true, "decision", "MOVIE", null);
        OrbitApplication.ProviderCatalogCardDisplay noManual = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(original, automaticOther);
        assertEquals(automatic, noManual.catalog);
        OrbitMetadataUserDecisions.TmdbLink rejection =
                new OrbitMetadataUserDecisions.TmdbLink(10, "MOVIE", true, 1);
        OrbitApplication.ProviderCatalogCardDisplay rejected = new OrbitApplication.ProviderCatalogCardDisplay(
                null, null, null, null, false, "decision", "MOVIE", rejection);
        OrbitApplication.ProviderCatalogCardDisplay cleared = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(original, rejected);
        assertEquals(null, cleared.catalog);
        assertFalse(cleared.catalogMatchVerified);
        OrbitMetadataUserDecisions.TmdbLink link =
                new OrbitMetadataUserDecisions.TmdbLink(20, "MOVIE", false, 2);
        OrbitApplication.ProviderCatalogCardDisplay manual = new OrbitApplication.ProviderCatalogCardDisplay(
                null, null, null, linked, true, "decision", "MOVIE", link);
        assertEquals(linked, OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(original, manual).catalog);
        OrbitApplication.ProviderCatalogCardDisplay otherKind = new OrbitApplication.ProviderCatalogCardDisplay(
                null, null, null, null, false, "decision", "SERIES", rejection);
        assertEquals(automatic, OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(original, otherKind).catalog);
    }

    @Test
    public void partialReadPublishesChangedTextWithoutDroppingPriorCatalog() {
        TitleCatalogRecord catalog = new TitleCatalogRecord(10, "MOVIE", "Catalog", "", "", "", "");
        OrbitApplication.ProviderCatalogCardDisplay previous = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "Old title", "Old synopsis", catalog, true, "decision", "MOVIE",
                new OrbitMetadataUserDecisions.TmdbLink(10, "MOVIE", false, 1));
        OrbitApplication.ProviderCatalogCardDisplay partial = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "New title", null, null, false, "decision", "MOVIE",
                new OrbitMetadataUserDecisions.TmdbLink(10, "MOVIE", false, 1));
        OrbitApplication.ProviderCatalogCardDisplay reconciled = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(previous, partial);
        assertTrue(OrbitShellActivity.ProviderCatalogCardRequestBatch.hasPartialDecisionChange(previous, reconciled));
        assertEquals("New title", reconciled.userTitle);
        assertEquals(null, reconciled.userSynopsis);
        assertEquals(catalog, reconciled.catalog);
        assertTrue(reconciled.catalogMatchVerified);
        assertFalse(OrbitShellActivity.ProviderCatalogCardRequestBatch.hasPartialDecisionChange(reconciled,
                OrbitShellActivity.ProviderCatalogCardRequestBatch.reconcileProviderCardDecision(reconciled, partial)));
    }

    @Test
    public void sameUrlPartialReadAdoptsNewlyResolvedDecision() {
        OrbitMetadataCacheDatabase.Display cache =
                new OrbitMetadataCacheDatabase.Display("Provider", "", "", "", true);
        TitleCatalogRecord catalog = new TitleCatalogRecord(10, "MOVIE", "Catalog", "", "", "", "");
        OrbitMetadataUserDecisions.TmdbLink oldLink =
                new OrbitMetadataUserDecisions.TmdbLink(10, "MOVIE", false, 1);
        OrbitApplication.ProviderCatalogCardDisplay unknown = new OrbitApplication.ProviderCatalogCardDisplay(
                cache, "Old", null, catalog, true, null, "MOVIE", oldLink);
        OrbitApplication.ProviderCatalogCardDisplay known = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "New", "Synopsis", null, false, "resolved", "MOVIE", null);
        OrbitApplication.ProviderCatalogCardDisplay adopted = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardPartial(unknown, known);
        assertEquals("resolved", adopted.resolvedDecisionKey);
        assertEquals("New", adopted.userTitle);
        assertEquals("Synopsis", adopted.userSynopsis);
        assertEquals(cache, adopted.providerCache);
        assertEquals(null, adopted.catalog);
        assertEquals(null, adopted.manualTmdbLink);
        assertFalse(adopted.catalogMatchVerified);
        assertTrue(OrbitShellActivity.ProviderCatalogCardRequestBatch.hasPartialDecisionChange(unknown, adopted));
        assertEquals(unknown, OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardDecision(unknown, known));
        OrbitMetadataUserDecisions.TmdbLink rejection =
                new OrbitMetadataUserDecisions.TmdbLink(10, "MOVIE", true, 1);
        OrbitApplication.ProviderCatalogCardDisplay rejected = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "New", "Synopsis", null, false, "resolved", "MOVIE", rejection);
        OrbitApplication.ProviderCatalogCardDisplay corrected = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardPartial(unknown, rejected);
        assertEquals(cache, corrected.providerCache);
        assertEquals(rejection, corrected.manualTmdbLink);
        assertEquals(null, corrected.catalog);
        assertFalse(corrected.catalogMatchVerified);
        TitleCatalogRecord replacement = new TitleCatalogRecord(20, "MOVIE", "New catalog", "", "", "", "");
        OrbitApplication.ProviderCatalogCardDisplay linked = new OrbitApplication.ProviderCatalogCardDisplay(
                null, "New", "Synopsis", replacement, true, "resolved", "MOVIE",
                new OrbitMetadataUserDecisions.TmdbLink(20, "MOVIE", false, 2));
        OrbitApplication.ProviderCatalogCardDisplay refreshed = OrbitShellActivity.ProviderCatalogCardRequestBatch
                .reconcileProviderCardPartial(unknown, linked);
        assertEquals(cache, refreshed.providerCache);
        assertEquals(replacement, refreshed.catalog);
        assertTrue(refreshed.catalogMatchVerified);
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

    @Test
    public void manualCatalogLinkMustStillMatchTheLoadedKindAndIdentity() {
        MediaItem movie = item("same");
        MediaItem series = new MediaItem("same", "Title", MediaKind.SERIES, "", "", "", "");
        assertTrue(OrbitShellActivity.ProviderDisplayPolicy.matchesProviderCatalogKind(movie, null));
        assertTrue(OrbitShellActivity.ProviderDisplayPolicy.matchesProviderCatalogKind(movie, item("same")));
        assertFalse(OrbitShellActivity.ProviderDisplayPolicy.matchesProviderCatalogKind(movie, series));
        assertFalse(OrbitShellActivity.ProviderDisplayPolicy.matchesProviderCatalogKind(series, movie));
        assertFalse(OrbitShellActivity.ProviderDisplayPolicy.matchesProviderCatalogKind(movie, item("another")));
    }

    @Test
    public void providerLogoCannotHideAnEditedOrCatalogFirstTitle() {
        assertTrue(OrbitShellActivity.ProviderDisplayPolicy.canShowProviderLogo(
                MetadataDisplayProjection.choose(null, "Original", null, false, null)));
        assertFalse(OrbitShellActivity.ProviderDisplayPolicy.canShowProviderLogo(
                MetadataDisplayProjection.choose("Edit", "Original", null, false, null)));
        assertFalse(OrbitShellActivity.ProviderDisplayPolicy.canShowProviderLogo(MetadataDisplayProjection.choose(
                null, "Original", null, false, null, "Catalog", MetadataFieldPolicy.Field.TITLE,
                MetadataFieldPolicy.Mode.CATALOG_FIRST, true)));
    }

    private static MediaItem item(String stableId) {
        return new MediaItem(stableId, stableId, MediaKind.MOVIE, "", "", "", "");
    }
}
