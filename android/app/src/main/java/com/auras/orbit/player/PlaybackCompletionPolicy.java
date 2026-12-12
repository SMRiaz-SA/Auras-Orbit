package com.auras.orbit.player;

/** CloudStream's 90% continuation rule, with guarded duration/credits handling. */
public final class PlaybackCompletionPolicy {
    private PlaybackCompletionPolicy() {}

    public static boolean reachesThreshold(long positionMs, long durationMs) {
        // A short preview/unknown duration is not reliable percentage evidence.
        if (durationMs < 30_000L || positionMs <= 0L) return false;
        // ceil(0.9 * duration), without overflow or floating point rounding.
        return positionMs >= durationMs - durationMs / 10L;
    }

    public static boolean reachesEndCredits(long positionMs, long durationMs,
            long startMs, long endMs) {
        return durationMs >= 30_000L && startMs >= durationMs - durationMs / 5L
                && endMs > startMs && endMs <= durationMs
                && endMs >= durationMs - durationMs / 20L
                && positionMs >= startMs;
    }
}
