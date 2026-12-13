package com.auras.orbit.stremio;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class MetaCatalogCachePolicyTest {
    @Test public void requiresExplicitPublicFreshnessAndRespectsAge() {
        long received = 1_000_000L;
        assertEquals(received + 24_900L, MetaCatalogCachePolicy.httpExpiry(
                List.of("public, max-age=30"), "5", null, null, null, received-100, received));
        assertEquals(0, MetaCatalogCachePolicy.httpExpiry(List.of("max-age=30"), null, null,
                null, null, received-100, received));
        assertEquals(0, MetaCatalogCachePolicy.httpExpiry(List.of("public,max-age=30,no-store"), null,
                null,null,null,received-100,received));
        assertEquals(0, MetaCatalogCachePolicy.httpExpiry(List.of("public,max-age=30"), null,
                null,"Authorization",null,received-100,received));
        assertEquals(0, MetaCatalogCachePolicy.httpExpiry(List.of("public,max-age=30"), null,
                null,null,"cookie",received-100,received));
        assertEquals(0, MetaCatalogCachePolicy.combineExpiry(received+1000,null,received));
    }
    @Test public void configuredOrCredentialedManifestIsNeverEligible() {
        assertTrue(MetaCatalogCachePolicy.publicManifest("https://example.invalid/manifest.json"));
        assertFalse(MetaCatalogCachePolicy.publicManifest("https://example.invalid/token/manifest.json"));
        assertFalse(MetaCatalogCachePolicy.publicManifest("https://example.invalid/manifest.json?secret=x"));
        assertFalse(MetaCatalogCachePolicy.publicManifest("http://example.invalid/manifest.json"));
    }
    @Test public void rejectsOpaqueIdsAndUntrustedArtwork() {
        assertTrue(MetaCatalogCachePolicy.safePreview(new StremioModels.MetaPreview(
                "tt1234567","movie","Film","https://image.tmdb.org/t/p/w342/test.jpg",
                null,null,null,"2020",null,List.of())));
        assertFalse(MetaCatalogCachePolicy.safePreview(new StremioModels.MetaPreview(
                "opaque-secret","movie","Film",null,null,null,null,null,null,List.of())));
        assertFalse(MetaCatalogCachePolicy.safePreview(new StremioModels.MetaPreview(
                "tt1234567","movie","Film","https://example.invalid/signed?token=x",
                null,null,null,null,null,List.of())));
    }
    @Test public void cacheKeyIsProfileAndConfigurationScoped() {
        String first = MetaCatalogSnapshots.key("one","addon","config","1","movie","cat",Map.of("skip","0"));
        assertNotEquals(first, MetaCatalogSnapshots.key("two","addon","config","1","movie","cat",Map.of("skip","0")));
        assertNotEquals(first, MetaCatalogSnapshots.key("one","addon","new-config","1","movie","cat",Map.of("skip","0")));
        assertNotEquals(first, MetaCatalogSnapshots.key("one","addon","config","1","movie","cat",Map.of("skip","100")));
        assertTrue(first.matches("[a-f0-9]{64}"));
    }
}
