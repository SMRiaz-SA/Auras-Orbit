package com.auras.orbit.ui;

import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDetailsKindCompatibility;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Small, process-memory cache for the subset of provider details needed by Home's featured hero.
 * Full MediaItem detail results can contain large episode graphs and be declined by the general
 * details cache; this cache deliberately retains only bounded display metadata and artwork inputs.
 */
final class HomeFeaturedMetadataCache {
    static final long MAX_AGE_MS = 10L * 60_000L;
    private static final int MAX_ENTRIES = 18;
    private static final int MAX_OVERVIEW_CHARS = 8_192;
    private static final long MAX_ENTRY_CHARS = 32_768L;
    private static final long MAX_TOTAL_CHARS = 196_608L;

    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(24, .75f, true);
    private long totalChars;

    synchronized MediaItem get(MediaProvider provider, String profileId, MediaItem seed,
                               long nowMs) {
        Key key = Key.of(provider, profileId, seed);
        if (key == null) return null;
        Entry entry = entries.get(key);
        if (entry == null) return null;
        if (nowMs < entry.writtenAtMs || nowMs - entry.writtenAtMs >= MAX_AGE_MS) {
            remove(key);
            return null;
        }
        return entry.metadata;
    }

    synchronized boolean put(MediaProvider provider, String profileId, MediaItem seed,
                             MediaItem details, long nowMs) {
        Key key = Key.of(provider, profileId, seed);
        if (key == null || details == null
                || !details.stableId.equals(seed.stableId)
                || !details.detailUrl.equals(seed.detailUrl)
                || !ProviderDetailsKindCompatibility.isCompatible(seed.kind, details.kind)) {
            return false;
        }

        MediaItem compact = compactDetails(details);
        long chars = estimateChars(compact);
        if (chars <= 0L || chars > MAX_ENTRY_CHARS) return false;
        remove(key);
        entries.put(key, new Entry(compact, nowMs, chars));
        totalChars += chars;
        trim();
        return true;
    }

    private static MediaItem compactDetails(MediaItem details) {
        String overview = details.overview;
        if (overview.length() > MAX_OVERVIEW_CHARS) {
            overview = overview.substring(0, MAX_OVERVIEW_CHARS);
        }
        // The constructor re-applies MediaItem's bounded URL/header validation. No provider
        // payload, tags, cast, related titles, seasons, trailers, or episodes are retained.
        return new MediaItem(details.stableId, details.title, details.kind, details.detailUrl,
                details.posterUrl, details.year, overview, "", Collections.emptyList(),
                details.durationMinutes, details.contentRating, details.backgroundPosterUrl,
                details.logoUrl, details.posterHeaders, details.score, Collections.emptyList());
    }

    private static long estimateChars(MediaItem item) {
        long total = 512L + length(item.stableId) + length(item.title) + length(item.detailUrl)
                + length(item.posterUrl) + length(item.year) + length(item.overview)
                + length(item.backgroundPosterUrl) + length(item.logoUrl)
                + length(item.contentRating) + length(item.score);
        for (Map.Entry<String, String> header : item.posterHeaders.entrySet()) {
            total += length(header.getKey()) + length(header.getValue()) + 48L;
            if (total > MAX_ENTRY_CHARS) return total;
        }
        return total;
    }

    private static int length(String value) { return value == null ? 0 : value.length(); }

    private void remove(Key key) {
        Entry previous = entries.remove(key);
        if (previous != null) totalChars -= previous.chars;
    }

    private void trim() {
        java.util.Iterator<Map.Entry<Key, Entry>> iterator = entries.entrySet().iterator();
        while ((entries.size() > MAX_ENTRIES || totalChars > MAX_TOTAL_CHARS)
                && iterator.hasNext()) {
            Entry removed = iterator.next().getValue();
            totalChars -= removed.chars;
            iterator.remove();
        }
    }

    private static final class Entry {
        final MediaItem metadata;
        final long writtenAtMs;
        final long chars;

        Entry(MediaItem metadata, long writtenAtMs, long chars) {
            this.metadata = metadata;
            this.writtenAtMs = writtenAtMs;
            this.chars = chars;
        }
    }

    private static final class Key {
        final String profileId;
        final String providerId;
        final String pluginId;
        final String providerProfileId;
        final String stableId;
        final String detailUrl;

        private Key(String profileId, String providerId, String pluginId,
                    String providerProfileId, String stableId, String detailUrl) {
            this.profileId = profileId;
            this.providerId = providerId;
            this.pluginId = pluginId;
            this.providerProfileId = providerProfileId;
            this.stableId = stableId;
            this.detailUrl = detailUrl;
        }

        static Key of(MediaProvider provider, String profileId, MediaItem seed) {
            if (provider == null || provider.descriptor() == null || seed == null
                    || profileId == null || profileId.isEmpty()
                    || seed.stableId.isEmpty() || seed.detailUrl.isEmpty()
                    || seed.detailUrl.length() > 8_192) return null;
            return new Key(profileId, safe(provider.descriptor().id),
                    safe(provider.owningPluginId()), safe(provider.profileScopeId()),
                    seed.stableId, seed.detailUrl);
        }

        private static String safe(String value) { return value == null ? "" : value; }

        @Override public int hashCode() {
            int hash = profileId.hashCode();
            hash = 31 * hash + providerId.hashCode();
            hash = 31 * hash + pluginId.hashCode();
            hash = 31 * hash + providerProfileId.hashCode();
            hash = 31 * hash + stableId.hashCode();
            return 31 * hash + detailUrl.hashCode();
        }

        @Override public boolean equals(Object value) {
            if (!(value instanceof Key)) return false;
            Key other = (Key) value;
            return profileId.equals(other.profileId) && providerId.equals(other.providerId)
                    && pluginId.equals(other.pluginId)
                    && providerProfileId.equals(other.providerProfileId)
                    && stableId.equals(other.stableId) && detailUrl.equals(other.detailUrl);
        }
    }
}
