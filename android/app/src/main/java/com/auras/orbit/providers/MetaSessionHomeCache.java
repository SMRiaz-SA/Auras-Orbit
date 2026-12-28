package com.auras.orbit.providers;

import java.util.LinkedHashMap;
import java.util.Map;

/** Short-lived CS3 Home previews for an activity recreated in the same live registration.
 * Never serializes provider URLs, headers, opaque tokens, or a plugin instance to disk.
 * Access is under the provider-call admission boundary; invalidation fences old writes.
 */
final class MetaSessionHomeCache {
    static final long TTL_MS = 30_000L;
    private static final int MAX_ENTRIES = 4;
    private static final int MAX_ITEMS = 128;
    private static final long MAX_CHARS = 128 * 1024;
    private final Map<Object, Entry> entries = new LinkedHashMap<>(8, .75f, true);
    private long generation;

    private static final class Entry {
        final HomePage page;
        final long time;
        Entry(HomePage page, long time) { this.page = page; this.time = time; }
    }

    synchronized long generation() { return generation; }

    synchronized HomePage read(Object registrationKey, long now) {
        if (registrationKey == null) return null;
        entries.entrySet().removeIf(e -> now < e.getValue().time
                || now - e.getValue().time >= TTL_MS);
        Entry entry = entries.get(registrationKey);
        return entry == null ? null : entry.page;
    }

    synchronized void write(Object registrationKey, HomePage page, long now, long expectedGeneration) {
        if (registrationKey == null || generation != expectedGeneration || !eligible(page)) return;
        entries.put(registrationKey, new Entry(page, now));
        while (entries.size() > MAX_ENTRIES) entries.remove(entries.keySet().iterator().next());
    }

    synchronized void clear() { generation++; entries.clear(); }

    private static boolean eligible(HomePage page) {
        if (page == null || page.retryAvailable || !page.continuationError.isEmpty()
                || page.sections.isEmpty() || page.sections.size() > 16) return false;
        int count = 0;
        long chars = page.nextProviderCursor.length();
        for (HomeSection section : page.sections) {
            if (section == null || section.items == null) return false;
            chars += (long)section.id.length() + section.title.length() + section.nextCursor.length();
            for (MediaItem item : section.items) {
                if (item == null || ++count > MAX_ITEMS || !item.episodes.isEmpty()
                        || !item.relatedTitles.isEmpty() || !item.cast.isEmpty()
                        || !item.posterHeaders.isEmpty() || !item.seasonNames.isEmpty()
                        || item.nextAiring != null) return false;
                chars += size(item.stableId, item.title, item.detailUrl, item.posterUrl,
                        item.year, item.overview, item.providerData, item.contentRating,
                        item.backgroundPosterUrl, item.logoUrl, item.score, item.imdbId, item.malId);
                if (item.tags.size() > 128) return false;
                for (String tag : item.tags) chars += size(tag);
                if (chars > MAX_CHARS) return false;
            }
        }
        return count > 0 && chars <= MAX_CHARS;
    }

    private static long size(String... values) {
        long result = 0L;
        for (String value : values) if (value != null) result += value.length();
        return result;
    }
}
