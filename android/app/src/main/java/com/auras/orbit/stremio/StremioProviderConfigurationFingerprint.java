package com.auras.orbit.stremio;

import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDescriptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Stable comparison for the behavior-affecting parts of a refreshed Stremio provider set.
 * The digest is kept in memory only; raw add-on configuration is never logged or persisted.
 */
public final class StremioProviderConfigurationFingerprint {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    public static final String EMPTY_FINGERPRINT = create(
            Collections.<MediaProvider>emptyList(),
            Collections.<String, StremioModels.Manifest>emptyMap());

    private StremioProviderConfigurationFingerprint() { }

    public static String create(List<? extends MediaProvider> providers,
                                Map<String, StremioModels.Manifest> manifests) {
        MessageDigest digest = newDigest();
        List<ProviderDescriptor> orderedProviders = new ArrayList<>();
        if (providers != null) {
            for (MediaProvider provider : providers) {
                if (provider != null && provider.descriptor() != null) {
                    orderedProviders.add(provider.descriptor());
                }
            }
        }
        Collections.sort(orderedProviders, (first, second) -> first.id.compareTo(second.id));
        appendInt(digest, orderedProviders.size());
        for (ProviderDescriptor descriptor : orderedProviders) {
            appendString(digest, descriptor.id);
            appendBoolean(digest, descriptor.homeFeed);
            appendBoolean(digest, descriptor.titleSearch);
            appendBoolean(digest, descriptor.quickSearch);
            appendBoolean(digest, descriptor.details);
            appendBoolean(digest, descriptor.playback);
            appendBoolean(digest, descriptor.links);
            appendBoolean(digest, descriptor.downloads);
        }

        List<String> installationIds = new ArrayList<>();
        if (manifests != null) {
            for (String installationId : manifests.keySet()) {
                if (installationId != null) installationIds.add(installationId);
            }
        }
        Collections.sort(installationIds);
        appendInt(digest, installationIds.size());
        for (String installationId : installationIds) {
            appendString(digest, installationId);
            appendManifest(digest, manifests.get(installationId));
        }
        return toHex(digest.digest());
    }

    private static void appendManifest(MessageDigest digest, StremioModels.Manifest manifest) {
        appendBoolean(digest, manifest != null);
        if (manifest == null) return;
        appendString(digest, manifest.id);
        appendStrings(digest, manifest.types);
        appendStrings(digest, manifest.idPrefixes);

        appendInt(digest, manifest.resources == null ? -1 : manifest.resources.size());
        if (manifest.resources != null) {
            for (StremioModels.ResourceCapability resource : manifest.resources) {
                appendBoolean(digest, resource != null);
                if (resource == null) continue;
                appendString(digest, resource.name);
                appendStrings(digest, resource.types);
                appendStrings(digest, resource.idPrefixes);
                appendString(digest, resource.disposition == null
                        ? null : resource.disposition.name());
                appendBoolean(digest, resource.inheritsManifestFilters);
            }
        }

        appendInt(digest, manifest.catalogs == null ? -1 : manifest.catalogs.size());
        if (manifest.catalogs != null) {
            for (StremioModels.CatalogDefinition catalog : manifest.catalogs) {
                appendBoolean(digest, catalog != null);
                if (catalog == null) continue;
                appendString(digest, catalog.type);
                appendString(digest, catalog.id);
                appendInt(digest, catalog.extra == null ? -1 : catalog.extra.size());
                if (catalog.extra == null) continue;
                for (StremioModels.ExtraOption option : catalog.extra) {
                    appendBoolean(digest, option != null);
                    if (option == null) continue;
                    appendString(digest, option.name);
                    appendBoolean(digest, option.required);
                    appendBoolean(digest, option.optionsLimit != null);
                    if (option.optionsLimit != null) appendInt(digest, option.optionsLimit);
                    appendStrings(digest, option.options);
                }
            }
        }
    }

    private static void appendStrings(MessageDigest digest, List<String> values) {
        appendInt(digest, values == null ? -1 : values.size());
        if (values == null) return;
        for (String value : values) appendString(digest, value);
    }

    private static void appendString(MessageDigest digest, String value) {
        if (value == null) {
            appendInt(digest, -1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        appendInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static void appendBoolean(MessageDigest digest, boolean value) {
        digest.update((byte) (value ? 1 : 0));
    }

    private static void appendInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String toHex(byte[] value) {
        char[] encoded = new char[value.length * 2];
        for (int index = 0; index < value.length; index++) {
            int unsigned = value[index] & 0xff;
            encoded[index * 2] = HEX[unsigned >>> 4];
            encoded[index * 2 + 1] = HEX[unsigned & 0x0f];
        }
        return new String(encoded);
    }
}
