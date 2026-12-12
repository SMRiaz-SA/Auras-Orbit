package com.auras.orbit.stremio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDescriptor;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public final class StremioProviderConfigurationFingerprintTest {
    @Test public void unchangedConfigurationIgnoresOrderAndDisplayOnlyNames() {
        List<MediaProvider> firstProviders = Arrays.asList(
                provider("provider-b", "First display name", false),
                provider("provider-a", "Second display name", true));
        List<MediaProvider> reorderedProviders = Arrays.asList(
                provider("provider-a", "Changed display name", true),
                provider("provider-b", "Another display name", false));

        Map<String, StremioModels.Manifest> firstManifests = new LinkedHashMap<>();
        firstManifests.put("install-b", manifest("manifest-b", "catalog-b", "popular"));
        firstManifests.put("install-a", manifest("manifest-a", "catalog-a", "recent"));
        Map<String, StremioModels.Manifest> reorderedManifests = new LinkedHashMap<>();
        reorderedManifests.put("install-a", manifest("manifest-a", "catalog-a", "recent"));
        reorderedManifests.put("install-b", manifest("manifest-b", "catalog-b", "popular"));

        assertEquals(
                StremioProviderConfigurationFingerprint.create(firstProviders, firstManifests),
                StremioProviderConfigurationFingerprint.create(reorderedProviders, reorderedManifests));
    }

    @Test public void emptyProviderConfigurationHasStableInitialFingerprint() {
        assertEquals(StremioProviderConfigurationFingerprint.EMPTY_FINGERPRINT,
                StremioProviderConfigurationFingerprint.create(
                        Collections.<MediaProvider>emptyList(),
                        Collections.<String, StremioModels.Manifest>emptyMap()));
    }

    @Test public void providerCapabilityAndManifestCatalogChangesAlterFingerprint() {
        String baseline = fingerprint(true, "catalog-a", "popular");

        assertFalse(baseline.equals(fingerprint(false, "catalog-a", "popular")));
        assertFalse(baseline.equals(fingerprint(true, "catalog-b", "popular")));
        assertFalse(baseline.equals(fingerprint(true, "catalog-a", "recent")));
    }

    private static String fingerprint(boolean homeFeed, String catalogId, String optionValue) {
        return StremioProviderConfigurationFingerprint.create(
                Collections.singletonList(provider("provider-a", "Display name", homeFeed)),
                Collections.singletonMap("install-a", manifest("manifest-a", catalogId, optionValue)));
    }

    private static MediaProvider provider(String id, String name, boolean homeFeed) {
        ProviderDescriptor descriptor = new ProviderDescriptor(
                id, name, homeFeed, true, true, true, true, true, false);
        return new MediaProvider() {
            @Override public ProviderDescriptor descriptor() { return descriptor; }
        };
    }

    private static StremioModels.Manifest manifest(String id, String catalogId, String optionValue) {
        StremioModels.ResourceCapability catalogCapability =
                new StremioModels.ResourceCapability("catalog", Collections.singletonList("movie"),
                        Collections.<String>emptyList(), StremioModels.CapabilityDisposition.SUPPORTED,
                        false);
        StremioModels.ExtraOption extraOption = new StremioModels.ExtraOption(
                "skip", false, Collections.singletonList(optionValue), null);
        StremioModels.CatalogDefinition catalog = new StremioModels.CatalogDefinition(
                "movie", catalogId, "Display catalog name", Collections.singletonList(extraOption));
        return new StremioModels.Manifest(id, "Display manifest name", "Description", "1",
                Collections.singletonList("movie"), Collections.<String>emptyList(),
                Collections.singletonList(catalogCapability), Collections.singletonList(catalog));
    }
}
