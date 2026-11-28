package com.auras.orbit.providers;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Remembers a manually selected, provider-declared source and quality per profile/provider.
 * Stream URLs, generated row indexes, and inferred mirror names are never persisted.
 */
public final class ProviderSourcePreferenceStore {
    private static final String FILE_PREFIX = "orbit_provider_source_preferences_v1_";
    private static final String ENTRIES_KEY = "manual_source_preferences";
    private static final Object LOCK = new Object();
    private static final int MAX_PROFILE_ID_CHARS = 128;
    private static final int MAX_PROVIDER_ID_CHARS = 512;
    private static final int MAX_SOURCE_CHARS = 512;
    private static final int MAX_PROVIDER_QUALITY = 100_000;
    private static final int MAX_ENTRIES = 128;
    private static final int MAX_ENCODED_CHARS = 256 * 1024;

    private final Context appContext;

    public ProviderSourcePreferenceStore(Context context) {
        if (context == null) throw new IllegalArgumentException("context is required");
        appContext = context.getApplicationContext();
    }

    /**
     * Records a manual choice only when its provider identity, declared source, and quality are
     * reliable. Returns false when the candidate is unsuitable or persistence fails.
     */
    public boolean rememberManualSelection(String profileId, String providerId,
                                           ProviderLinkCandidate candidate) {
        return rememberManualSelection(profileId, providerId,
                candidate == null ? null : candidate.source,
                candidate == null ? 0 : candidate.quality);
    }

    /** Records the same provider-declared pair when playback no longer holds its candidate. */
    public boolean rememberManualSelection(String profileId, String providerId,
                                           String declaredSource, int declaredQuality) {
        String normalizedProfileId = boundedIdentity(profileId, MAX_PROFILE_ID_CHARS);
        String normalizedProviderId = boundedIdentity(providerId, MAX_PROVIDER_ID_CHARS);
        String source = boundedSource(declaredSource);
        int quality = declaredQuality;
        if (normalizedProfileId == null || normalizedProviderId == null || source == null
                || quality <= 0 || quality > MAX_PROVIDER_QUALITY) return false;

        synchronized (LOCK) {
            SharedPreferences preferences = preferencesFor(normalizedProfileId);
            if (preferences == null) return false;
            ArrayList<Preference> entries = readEntries(preferences);
            for (int index = entries.size() - 1; index >= 0; index--) {
                if (normalizedProviderId.equals(entries.get(index).providerId)) {
                    entries.remove(index);
                }
            }
            entries.add(new Preference(normalizedProviderId, source, quality,
                    System.currentTimeMillis()));
            while (entries.size() > MAX_ENTRIES) entries.remove(0);
            return preferences.edit().putString(ENTRIES_KEY, encode(entries)).commit();
        }
    }

    /** Returns the profile's saved manual source/quality pair for this stable provider ID. */
    public Preference getPreference(String profileId, String providerId) {
        String normalizedProfileId = boundedIdentity(profileId, MAX_PROFILE_ID_CHARS);
        String normalizedProviderId = boundedIdentity(providerId, MAX_PROVIDER_ID_CHARS);
        if (normalizedProfileId == null || normalizedProviderId == null) return null;
        synchronized (LOCK) {
            SharedPreferences preferences = preferencesFor(normalizedProfileId);
            if (preferences == null) return null;
            for (Preference entry : readEntries(preferences)) {
                if (normalizedProviderId.equals(entry.providerId)) return entry;
            }
        }
        return null;
    }

    /**
     * Returns candidate indexes in preference order, with the supplied base order retained within
     * each rank. Pass ProviderLinkResult.orderedLinkIndexesByQuality() as baseOrder to keep its
     * existing quality/callback ordering for otherwise unmatched links.
     */
    public List<Integer> orderLinkIndexes(String profileId, String providerId,
                                          List<ProviderLinkCandidate> candidates,
                                          List<Integer> baseOrder) {
        Preference preference = getPreference(profileId, providerId);
        return ProviderSourcePreferencePolicy.orderIndexes(candidates, baseOrder, preference);
    }

    private SharedPreferences preferencesFor(String profileId) {
        return appContext.getSharedPreferences(FILE_PREFIX + profileSuffix(profileId),
                Context.MODE_PRIVATE);
    }

    private static ArrayList<Preference> readEntries(SharedPreferences preferences) {
        String encoded = preferences.getString(ENTRIES_KEY, "[]");
        if (encoded == null || encoded.length() > MAX_ENCODED_CHARS) return new ArrayList<>();
        ArrayList<Preference> entries = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(encoded);
            int count = Math.min(array.length(), MAX_ENTRIES);
            for (int index = 0; index < count; index++) {
                JSONObject value = array.optJSONObject(index);
                if (value == null) continue;
                String providerId = boundedIdentity(value.optString("providerId", ""),
                        MAX_PROVIDER_ID_CHARS);
                String source = boundedSource(value.optString("source", ""));
                int quality = value.optInt("quality", 0);
                long recordedAt = value.optLong("recordedAt", 0L);
                if (providerId == null || source == null || quality <= 0
                        || quality > MAX_PROVIDER_QUALITY || recordedAt <= 0L) continue;
                boolean replaced = false;
                for (int existing = 0; existing < entries.size(); existing++) {
                    if (providerId.equals(entries.get(existing).providerId)) {
                        if (recordedAt >= entries.get(existing).recordedAt) {
                            entries.set(existing, new Preference(providerId, source, quality, recordedAt));
                        }
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) entries.add(new Preference(providerId, source, quality, recordedAt));
            }
        } catch (JSONException ignored) {
            // Treat malformed local preference data as empty; no provider request data is involved.
        }
        return entries;
    }

    private static String encode(List<Preference> entries) {
        JSONArray array = new JSONArray();
        for (Preference entry : entries) {
            JSONObject value = new JSONObject();
            try {
                value.put("providerId", entry.providerId);
                value.put("source", entry.source);
                value.put("quality", entry.quality);
                value.put("recordedAt", entry.recordedAt);
                array.put(value);
            } catch (JSONException impossible) {
                throw new IllegalStateException("Could not encode a source preference.", impossible);
            }
        }
        String encoded = array.toString();
        if (encoded.length() > MAX_ENCODED_CHARS) {
            throw new IllegalStateException("Source preferences exceed their storage limit.");
        }
        return encoded;
    }

    private static String boundedIdentity(String value, int maximum) {
        if (value == null) return null;
        String normalized = value.trim();
        return normalized.isEmpty() || normalized.length() > maximum ? null : normalized;
    }

    private static String boundedSource(String value) {
        String normalized = boundedIdentity(value, MAX_SOURCE_CHARS);
        if (normalized == null || normalized.matches("(?i)^(?:[a-z][a-z0-9+.-]*://|www\\.).*")) {
            return null;
        }
        return normalized;
    }

    private static String profileSuffix(String profileId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(profileId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) hex.append(String.format("%02x", value & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required for profile preference isolation.");
        }
    }

    /** Immutable saved provider-declared preference; contains no stream URL. */
    public static final class Preference {
        public final String providerId;
        public final String source;
        public final int quality;
        public final long recordedAt;

        private Preference(String providerId, String source, int quality, long recordedAt) {
            this.providerId = providerId;
            this.source = source;
            this.quality = quality;
            this.recordedAt = recordedAt;
        }
    }
}
