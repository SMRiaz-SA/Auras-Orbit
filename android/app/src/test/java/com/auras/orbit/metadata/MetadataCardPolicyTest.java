package com.auras.orbit.metadata;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class MetadataCardPolicyTest {
    @Test public void hybridKeepsProviderPosterAndUsesCatalogOnlyAsFallback() {
        MetadataFieldPolicy.Fact provider = new MetadataFieldPolicy.Fact(
                "https://provider.invalid/poster.jpg", MetadataFieldPolicy.Origin.PROVIDER, true);
        MetadataFieldPolicy.Fact catalog = new MetadataFieldPolicy.Fact(
                "https://image.tmdb.org/t/p/original/poster.jpg",
                MetadataFieldPolicy.Origin.CATALOG, true);

        MetadataFieldPolicy.Fact selected = MetadataFieldPolicy.choose(
                MetadataFieldPolicy.Field.POSTER, MetadataFieldPolicy.Mode.INTELLIGENT_HYBRID,
                true, false, provider, catalog, null, null);
        assertEquals(provider.value, selected.value);
        selected = MetadataFieldPolicy.choose(MetadataFieldPolicy.Field.POSTER,
                MetadataFieldPolicy.Mode.INTELLIGENT_HYBRID, true, false, null, catalog,
                null, null);
        assertEquals(catalog.value, selected.value);
    }

    @Test public void posterAndTitleNeverUseAnUnverifiedCatalogMatch() {
        MetadataFieldPolicy.Fact catalog = new MetadataFieldPolicy.Fact(
                "https://image.tmdb.org/t/p/original/poster.jpg",
                MetadataFieldPolicy.Origin.CATALOG, true);
        assertNull(MetadataFieldPolicy.choose(MetadataFieldPolicy.Field.POSTER,
                MetadataFieldPolicy.Mode.CATALOG_FIRST, false, false,
                null, catalog, null, null));
        assertNull(MetadataFieldPolicy.choose(MetadataFieldPolicy.Field.TITLE,
                MetadataFieldPolicy.Mode.CATALOG_FIRST, false, false,
                null, new MetadataFieldPolicy.Fact("Catalog title",
                        MetadataFieldPolicy.Origin.CATALOG, true), null, null));
    }

    @Test public void catalogFirstModeUsesVerifiedCatalogPosterByDesign() {
        MetadataFieldPolicy.Fact provider = new MetadataFieldPolicy.Fact(
                "https://provider.invalid/poster.jpg", MetadataFieldPolicy.Origin.PROVIDER, true);
        MetadataFieldPolicy.Fact catalog = new MetadataFieldPolicy.Fact(
                "https://image.tmdb.org/t/p/original/poster.jpg",
                MetadataFieldPolicy.Origin.CATALOG, true);

        MetadataFieldPolicy.Fact selected = MetadataFieldPolicy.choose(
                MetadataFieldPolicy.Field.POSTER, MetadataFieldPolicy.Mode.CATALOG_FIRST,
                true, false, provider, catalog, null, null);

        assertEquals(catalog.value, selected.value);
    }
}
