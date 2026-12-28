package com.auras.orbit.providers;

import com.auras.orbit.metadata.TitleCatalogRecord;
import com.auras.orbit.metadata.TmdbTitleMetadataRepository;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PlaybackIdentityVerificationCacheTest {
    private static PlaybackTargetIdentity identity() {
        MediaItem item = new MediaItem("origin", "Synthetic Film", MediaKind.MOVIE,
                "details:origin", "", "2026", "", "", java.util.Collections.emptyList(),
                0, "", "", "", java.util.Collections.emptyMap(), "", java.util.Collections.emptyList(),
                java.util.Collections.emptyList(), java.util.Collections.emptyList(), null,
                java.util.Collections.emptyList(), null, "tt1234567", "");
        return PlaybackTargetIdentity.fromDetails("origin", item, null);
    }

    @Test public void reusesOnlyExactProfileEvidenceUntilExpiryOrClear() throws Exception {
        AtomicLong time = new AtomicLong();
        AtomicInteger calls = new AtomicInteger();
        PlaybackIdentityVerificationCache cache = new PlaybackIdentityVerificationCache(time::get,
                (identity, repository) -> {
                    calls.incrementAndGet();
                    return identity.verifyRecord(new TitleCatalogRecord(42, "MOVIE", "Synthetic Film",
                            "", "2026", "", ""));
                });
        TmdbTitleMetadataRepository repository = new TmdbTitleMetadataRepository();
        PlaybackTargetIdentity first = cache.verify("profile", identity(), repository);
        assertEquals("tt1234567", first.verifiedImdbId);
        assertSame(first, cache.verify("profile", identity(), repository));
        assertEquals(1, calls.get());
        cache.verify("other-profile", identity(), repository);
        assertEquals(2, calls.get());
        time.set(60_000_000_000L);
        cache.verify("profile", identity(), repository);
        assertEquals(3, calls.get());
        cache.clear();
        cache.verify("profile", identity(), repository);
        assertEquals(4, calls.get());
    }

    @Test public void unverifiedResultsAreNotCached() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        PlaybackIdentityVerificationCache cache = new PlaybackIdentityVerificationCache(() -> 0L,
                (identity, repository) -> { calls.incrementAndGet(); return identity; });
        TmdbTitleMetadataRepository repository = new TmdbTitleMetadataRepository();
        cache.verify("profile", identity(), repository);
        cache.verify("profile", identity(), repository);
        assertEquals(2, calls.get());
    }
}
