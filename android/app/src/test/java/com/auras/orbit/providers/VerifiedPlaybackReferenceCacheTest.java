package com.auras.orbit.providers;

import com.auras.orbit.metadata.TitleCatalogRecord;
import java.util.Collections;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class VerifiedPlaybackReferenceCacheTest {
    private static PlaybackTargetIdentity identity() {
        MediaItem item = new MediaItem("origin-id", "Synthetic Film", MediaKind.MOVIE,
                "details:origin", "", "2026", "", "origin-secret", Collections.emptyList(),
                0, "", "", "", Collections.emptyMap(), "", Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), null, Collections.emptyList(),
                null, "tt1234567", "");
        return PlaybackTargetIdentity.fromDetails("origin", item, null)
                .verifyRecord(new TitleCatalogRecord(42, "MOVIE", "Synthetic Film", "",
                        "2026", "", ""));
    }

    private static class Provider implements MediaProvider {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean current = true;
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor("alternative", "Fixture", false, false, false, true, false);
        }
        @Override public String profileScopeId() { return "profile"; }
        @Override public boolean isRegistrationCurrent() { return current; }
        @Override public String canonicalPlaybackPayload(PlaybackTargetIdentity identity) throws Exception {
            calls.incrementAndGet();
            entered.countDown();
            release.await();
            return "owned";
        }
    }

    private static void awaitWaiting(Thread thread) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline)
            Thread.sleep(1);
        assertEquals(Thread.State.WAITING, thread.getState());
    }

    @Test public void interruptingOneWaiterDoesNotCancelSharedDiscovery() throws Exception {
        VerifiedPlaybackReferenceCache cache = new VerifiedPlaybackReferenceCache();
        Provider provider = new Provider();
        PlaybackTargetIdentity identity = identity();
        FutureTask<ResolvedProviderTarget> first = new FutureTask<>(() -> cache.resolve(provider, "profile", identity));
        FutureTask<ResolvedProviderTarget> second = new FutureTask<>(() -> cache.resolve(provider, "profile", identity));
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        try {
            assertTrue(provider.entered.await(5, TimeUnit.SECONDS));
            b.start();
            awaitWaiting(b);
            a.interrupt();
            try { first.get(5, TimeUnit.SECONDS); fail("interrupted waiter"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof InterruptedException); }
            provider.release.countDown();
            ResolvedProviderTarget result = second.get(5, TimeUnit.SECONDS);
            assertEquals("owned", result.payloadFor(provider));
            assertSame(result, cache.resolve(provider, "profile", identity));
            assertEquals(1, provider.calls.get());
        } finally {
            provider.release.countDown();
            a.interrupt();
            b.interrupt();
            cache.clear();
        }
    }

    @Test public void clearCancelsPendingAndAllowsNewGeneration() throws Exception {
        VerifiedPlaybackReferenceCache cache = new VerifiedPlaybackReferenceCache();
        Provider provider = new Provider();
        PlaybackTargetIdentity identity = identity();
        FutureTask<ResolvedProviderTarget> pending = new FutureTask<>(() -> cache.resolve(provider, "profile", identity));
        Thread thread = new Thread(pending);
        thread.start();
        try {
            assertTrue(provider.entered.await(5, TimeUnit.SECONDS));
            cache.clear();
            try { pending.get(5, TimeUnit.SECONDS); fail("invalidated discovery"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof CancellationException); }
            provider.release.countDown();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            ResolvedProviderTarget resolved=null;
            while(resolved==null&&System.nanoTime()<deadline){
                try {resolved=cache.resolve(provider,"profile",identity);}
                catch(CancellationException retiring){Thread.sleep(5L);}
            }
            assertNotNull(resolved);
            assertEquals("owned",resolved.payloadFor(provider));
            assertEquals(2, provider.calls.get());
        } finally {
            provider.release.countDown();
            thread.interrupt();
            cache.clear();
        }
    }

    @Test public void cancelledWaiterDoesNotHideRunningPluginFromQuiescence() throws Exception {
        ProviderOperationCoordinator coordinator = new ProviderOperationCoordinator(2, false, false, () -> 0L);
        java.lang.reflect.Field field = ProviderOperationCoordinator.class.getDeclaredField("verifiedReferences");
        field.setAccessible(true);
        VerifiedPlaybackReferenceCache cache = (VerifiedPlaybackReferenceCache) field.get(coordinator);
        Provider provider = new Provider() {
            @Override public String owningPluginId() { return "plugin"; }
            @Override public String canonicalPlaybackPayload(PlaybackTargetIdentity identity) {
                calls.incrementAndGet();
                entered.countDown();
                boolean interrupted = false;
                while (true) {
                    try { release.await(); break; }
                    catch (InterruptedException ignored) { interrupted = true; }
                }
                if (interrupted) Thread.currentThread().interrupt();
                return "owned";
            }
        };
        FutureTask<ResolvedProviderTarget> pending = new FutureTask<>(
                () -> cache.resolve(provider, "profile", identity()));
        Thread waiter = new Thread(pending);
        waiter.start();
        try {
            assertTrue(provider.entered.await(5, TimeUnit.SECONDS));
            coordinator.pausePluginProviderCallsAndCancel("plugin");
            waiter.interrupt();
            try { pending.get(5, TimeUnit.SECONDS); fail("waiter interrupted"); }
            catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof InterruptedException
                        || expected.getCause() instanceof java.util.concurrent.CancellationException);
            }
            assertFalse(coordinator.awaitPluginProviderCallsQuiesced("plugin", 50));
            try { cache.resolve(provider,"profile",identity());fail("Retiring reference was duplicated"); }
            catch(CancellationException expected) { }
            assertEquals(1,provider.calls.get());
            provider.release.countDown();
            assertTrue(coordinator.awaitPluginProviderCallsQuiesced("plugin", 5000));
        } finally {
            provider.release.countDown();
            waiter.interrupt();
            coordinator.close();
        }
    }}
