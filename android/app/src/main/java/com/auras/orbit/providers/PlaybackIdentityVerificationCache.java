package com.auras.orbit.providers;

import com.auras.orbit.metadata.TmdbTitleMetadataRepository;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Short-lived issuer evidence only. Provider payloads and credentials are never cached here. */
final class PlaybackIdentityVerificationCache {
    private static final long TTL_NANOS = 60_000_000_000L;
    private static final int MAX_ENTRIES = 16;
    interface Verifier {
        PlaybackTargetIdentity verify(PlaybackTargetIdentity identity,
                TmdbTitleMetadataRepository repository) throws IOException;
    }

    private static final class Key {
        final String profile;
        final List<Object> evidence;
        final TmdbTitleMetadataRepository repository;
        Key(String profile, PlaybackTargetIdentity identity, TmdbTitleMetadataRepository repository) {
            this.profile = profile;
            this.evidence = identity.referenceKey();
            this.repository = repository;
        }
        @Override public int hashCode() {
            return 31 * Objects.hash(profile, evidence) + System.identityHashCode(repository);
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return repository == key.repository && profile.equals(key.profile) && evidence.equals(key.evidence);
        }
    }
    private static final class Entry {
        final PlaybackTargetIdentity identity;
        final long created;
        Entry(PlaybackTargetIdentity identity, long created) { this.identity = identity; this.created = created; }
    }
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final LongSupplier clock;
    private final Verifier verifier;
    private long generation;

    PlaybackIdentityVerificationCache() { this(System::nanoTime, PlaybackTargetIdentity::verifyImdb); }
    PlaybackIdentityVerificationCache(LongSupplier clock, Verifier verifier) {
        this.clock = Objects.requireNonNull(clock);
        this.verifier = Objects.requireNonNull(verifier);
    }

    PlaybackTargetIdentity verify(String profile, PlaybackTargetIdentity identity,
            TmdbTitleMetadataRepository repository) throws IOException {
        if (profile == null || identity == null || repository == null || identity.claimedImdbId.isEmpty())
            return identity;
        Key key = new Key(profile, identity, repository);
        long epoch;
        synchronized (this) {
            Entry entry = entries.get(key);
            if (entry != null && clock.getAsLong() - entry.created < TTL_NANOS) return entry.identity;
            entries.remove(key);
            epoch = generation;
        }
        // Never hold the cache lock during network work. A clear prevents late publication.
        PlaybackTargetIdentity result = verifier.verify(identity, repository);
        boolean complete = result != null && !result.verifiedImdbId.isEmpty()
                && (result.kind != MediaKind.SERIES || result.verifiedCanonicalEpisode);
        synchronized (this) {
            if (complete && epoch == generation && !Thread.currentThread().isInterrupted()) {
                entries.put(key, new Entry(result, clock.getAsLong()));
                while (entries.size() > MAX_ENTRIES) entries.remove(entries.keySet().iterator().next());
            }
        }
        return result;
    }

    synchronized void clear() { generation++; entries.clear(); }
}
