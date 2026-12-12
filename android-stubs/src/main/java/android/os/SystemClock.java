package android.os;

import java.util.concurrent.TimeUnit;

/** Monotonic JVM clock. Sleep/suspend distinctions are platform-dependent. */
@android.annotation.Implemented
public final class SystemClock {
    private static final long START = System.nanoTime();
    private SystemClock() {}
    public static long uptimeMillis() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - START); }
    public static long elapsedRealtime() { return uptimeMillis(); }
    public static long elapsedRealtimeNanos() { return System.nanoTime() - START; }
    public static void sleep(long millis) {
        if (millis <= 0) return;
        boolean interrupted = false;
        long end = uptimeMillis() + millis;
        try {
            long remaining;
            while ((remaining = end - uptimeMillis()) > 0) {
                try { Thread.sleep(remaining); }
                catch (InterruptedException e) { interrupted = true; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
}
