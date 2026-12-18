package com.auras.orbit.providers;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Iterator;
import java.util.Objects;

/** Process-local playback-only cache. Never retain action payloads or spent hook sessions. */
public final class PlaybackLinkCache {
    static final long TTL_MS = 20L * 60 * 1000;
    static final int MAX_ENTRIES = 8;
    static final long MAX_BYTES = 16L * 1024 * 1024;
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long bytes;
    private static final class Key {
        final MediaProvider provider;
        final String profile, payload;
        Key(MediaProvider provider, String profile, String payload) {
            this.provider = provider; this.profile = profile; this.payload = payload;
        }
        @Override public int hashCode() {
            return 31 * System.identityHashCode(provider) + Objects.hash(profile, payload);
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key)o;
            return provider == k.provider && profile.equals(k.profile) && payload.equals(k.payload);
        }
    }
    private static final class Entry {
        final ProviderLinkResult value;
        final boolean complete;
        final long expires, bytes;
        Entry(ProviderLinkResult value, boolean complete, long expires, long bytes) {
            this.value = value; this.complete = complete; this.expires = expires; this.bytes = bytes;
        }
    }
    private static boolean current(MediaProvider provider, String profile, String payload) {
        if (provider == null || profile == null || profile.isEmpty() || payload == null
                || payload.isEmpty() || payload.length() > 65536) return false;
        try {
            return profile.equals(provider.profileScopeId()) && provider.isRegistrationCurrent();
        } catch (RuntimeException stale) { return false; }
    }
    public synchronized ProviderLinkResult get(MediaProvider provider, String profile,
            String payload, long now, boolean completeOnly) {
        prune(now);
        if (!current(provider, profile, payload)) return null;
        Entry entry = entries.get(new Key(provider, profile, payload));
        return entry == null || (completeOnly && !entry.complete) ? null : entry.value;
    }
    public synchronized void put(MediaProvider provider, String profile, String payload,
            ProviderLinkResult result, boolean complete, long now) {
        prune(now);
        if (!current(provider, profile, payload) || result == null || result.links.isEmpty()) return;
        // Hook seeds may depend on one extraction's lifecycle. Resolve them fresh instead.
        long weight = 4096L + chars(profile, payload, result.diagnostic);
        boolean signed = false;
        for (ProviderLinkCandidate link : result.links) {
            if (link == null || link.cs3PlaybackHooks != null) return;
            weight += 512L + chars(link.id, link.name, link.source, link.uri, link.referer,
                    link.type, link.mimeType, link.extractorData, link.unavailableReason)
                    + headers(link.headers);
            signed |= link.uri.contains("?") || !link.headers.isEmpty() || !link.referer.isEmpty();
            for (ProviderLinkCandidate.AudioTrackCandidate track : link.audioTracks) {
                weight += 256L + chars(track.id, track.uri) + headers(track.headers);
                signed |= track.uri.contains("?") || !track.headers.isEmpty();
            }
            if (weight > MAX_BYTES) return;
        }
        for (ProviderSubtitleCandidate sub : result.subtitles) {
            if (sub == null) return;
            weight += 256L + chars(sub.id, sub.language, sub.uri, sub.mimeType, sub.ownerLinkId) + headers(sub.headers);
            signed |= sub.uri.contains("?") || !sub.headers.isEmpty();
            if (weight > MAX_BYTES) return;
        }
        if (weight > MAX_BYTES) return;
        Key key = new Key(provider, profile, payload);
        Entry prior = entries.get(key);
        boolean actuallyComplete = complete && result.resolved;
        if (prior != null && prior.complete && !actuallyComplete) return;
        remove(key);
        // Token-bearing sources have a shorter conservative lifetime.
        long ttl = signed ? 60_000L : TTL_MS;
        ProviderLinkResult frozen = new ProviderLinkResult(actuallyComplete,
                result.links, result.subtitles, result.diagnostic, null, result.rejectedSubtitleCount);
        entries.put(key, new Entry(frozen, actuallyComplete, now + ttl, weight));
        bytes += weight;
        while (entries.size() > MAX_ENTRIES || bytes > MAX_BYTES) {
            remove(entries.keySet().iterator().next());
        }
    }
    public synchronized void invalidate(MediaProvider provider, String profile, String payload) {
        if (profile != null && payload != null) remove(new Key(provider, profile, payload));
    }
    public synchronized void clear() { entries.clear(); bytes = 0; }
    private void remove(Key key) {
        Entry old = entries.remove(key);
        if (old != null) bytes -= old.bytes;
    }
    private void prune(long now) {
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, Entry> e = it.next();
            Key k = e.getKey();
            if (now >= e.getValue().expires || !current(k.provider, k.profile, k.payload)) {
                bytes -= e.getValue().bytes; it.remove();
            }
        }
    }
    private static long chars(String... strings) {
        long n = 0;
        for (String s : strings) if (s != null) n += 2L * s.length() + 64;
        return n;
    }
    private static long headers(Map<String, String> headers) {
        long n = 64;
        for (Map.Entry<String, String> h : headers.entrySet()) n += 128 + chars(h.getKey(), h.getValue());
        return n;
    }
}
