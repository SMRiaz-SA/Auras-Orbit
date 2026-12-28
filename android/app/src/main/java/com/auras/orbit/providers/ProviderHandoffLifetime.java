package com.auras.orbit.providers;

import java.util.concurrent.atomic.AtomicLong;

/** Tracks explicit navigation while Android may reclaim the background Details activity. */
public final class ProviderHandoffLifetime {
    private static final AtomicLong EPOCH = new AtomicLong();

    private ProviderHandoffLifetime() {}

    public static long begin() { return EPOCH.incrementAndGet(); }
    public static boolean isCurrent(long epoch) { return epoch == EPOCH.get(); }
    public static void invalidate() { EPOCH.incrementAndGet(); }
    public static void invalidate(long epoch) { EPOCH.compareAndSet(epoch, epoch + 1); }
}
