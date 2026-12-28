package com.auras.orbit.providers;
import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;
public final class PlaybackLinkCacheTest {
    private static final class Provider implements MediaProvider {
        boolean current = true;
        final String profile;
        Provider(String profile) { this.profile = profile; }
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor("fixture", "Fixture", false, false, false, true, false);
        }
        @Override public String profileScopeId() { return profile; }
        @Override public boolean isRegistrationCurrent() { return current; }
    }
    private static ProviderLinkResult result(String uri) {
        return new ProviderLinkResult(true, Collections.singletonList(
                new ProviderLinkCandidate("one", "Fixture", "Fixture", uri, "", 1080,
                        "VIDEO", "", Collections.emptyMap())), Collections.emptyList(), "");
    }
    @Test public void completedCacheIsScopedAndExpires() {
        PlaybackLinkCache cache = new PlaybackLinkCache();
        Provider p = new Provider("a");
        cache.put(p, "a", "episode", result("https://fixture.invalid/a.mp4"), true, 0);
        assertNotNull(cache.get(p, "a", "episode", 1, true));
        assertNull(cache.get(p, "b", "episode", 1, true));
        assertNull(cache.get(new Provider("a"), "a", "episode", 1, true));
        assertNull(cache.get(p, "a", "other", 1, true));
        assertNull(cache.get(p, "a", "episode", PlaybackLinkCache.TTL_MS, true));
    }
    @Test public void partialIsNotACompletedCacheAndRegistrationRevokesIt() {
        PlaybackLinkCache cache = new PlaybackLinkCache();
        Provider p = new Provider("a");
        cache.put(p, "a", "episode", result("https://fixture.invalid/a.mp4"), false, 0);
        assertNull(cache.get(p, "a", "episode", 1, true));
        assertNotNull(cache.get(p, "a", "episode", 1, false));
        p.current = false;
        assertNull(cache.get(p, "a", "episode", 2, false));
    }
    @Test public void unresolvedResultCannotReplaceCompleteEntryEvenWithSuccessHint() {
        PlaybackLinkCache cache = new PlaybackLinkCache();
        Provider p = new Provider("a");
        ProviderLinkResult complete = result("https://fixture.invalid/complete.mp4");
        ProviderLinkResult incomplete = new ProviderLinkResult(false,
                result("https://fixture.invalid/partial.mp4").links, Collections.emptyList(), "");
        cache.put(p, "a", "episode", complete, true, 0);
        cache.put(p, "a", "episode", incomplete, true, 1);
        assertEquals("https://fixture.invalid/complete.mp4",
                cache.get(p, "a", "episode", 2, true).links.get(0).uri);
    }
    @Test public void refererDependentLinkUsesConservativeLifetime() {
        PlaybackLinkCache cache = new PlaybackLinkCache();
        Provider p = new Provider("a");
        ProviderLinkCandidate link = new ProviderLinkCandidate("one", "Fixture", "Fixture",
                "https://fixture.invalid/video.mp4", "https://fixture.invalid/page",
                1080, "VIDEO", "", Collections.emptyMap());
        cache.put(p, "a", "episode", new ProviderLinkResult(true,
                Collections.singletonList(link), Collections.emptyList(), ""), true, 0);
        assertNotNull(cache.get(p, "a", "episode", 59999, true));
        assertNull(cache.get(p, "a", "episode", 60000, true));
    }
    @Test public void boundedLruAndSignedUrlLifetime() {
        PlaybackLinkCache cache = new PlaybackLinkCache();
        Provider p = new Provider("a");
        for (int i=0; i<9; i++) cache.put(p, "a", "e"+i,
                result("https://fixture.invalid/a.mp4"), true, i);
        assertNull(cache.get(p, "a", "e0", 10, true));
        assertNotNull(cache.get(p, "a", "e8", 10, true));
        cache.put(p, "a", "signed", result("https://fixture.invalid/a.mp4?token=x"), true, 10);
        assertNull(cache.get(p, "a", "signed", 60010, true));
        cache.clear();
        assertNull(cache.get(p, "a", "e8", 60010, true));
    }
}
