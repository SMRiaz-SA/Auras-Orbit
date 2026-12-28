package com.auras.orbit.providers;

/** Experimental bounded lookahead. UI-thread owned; no network or global state. */
public final class MetaLookaheadPolicy {
    private double pageMs = 1500;
    private double cardsPerSecond = 4;
    private final long[] latencySamples = new long[16];
    private int samples;
    private int sampleIndex;
    private int position = -1;
    private long sampleMs = -1;

    public void recordPage(long elapsedMs) {
        double sample = Math.max(100, Math.min(6000, elapsedMs));
        pageMs = .7 * pageMs + .3 * sample;
        latencySamples[sampleIndex++ % latencySamples.length] = (long) sample;
        samples = Math.min(samples + 1, latencySamples.length);
        if (sampleIndex == Integer.MAX_VALUE) sampleIndex = 0;
    }

    public void recordPosition(int next, long nowMs) {
        if (next < 0) return;
        long elapsed = nowMs - sampleMs;
        if (position >= 0 && next > position && elapsed >= 50 && elapsed <= 2000) {
            double rate = Math.max(1, Math.min(12, 1000.0 * (next - position) / elapsed));
            cardsPerSecond = .7 * cardsPerSecond + .3 * rate;
        }
        position = next;
        sampleMs = nowMs;
    }

    /** Upper-tail latency prediction, bounded even when the provider cannot keep up. */
    public int predictiveDistance() {
        double estimated = Math.max(1500, pageMs);
        if (samples >= 4) {
            long[] sorted = java.util.Arrays.copyOf(latencySamples, samples);
            java.util.Arrays.sort(sorted);
            estimated = Math.max(pageMs, sorted[(int)Math.ceil(samples * .90) - 1]);
        }
        return Math.max(7, Math.min(24,
                (int)Math.ceil((estimated + 300) * cardsPerSecond / 1000) + 2));
    }

    public int distance() {
        return Math.max(7, Math.min(24, (int) Math.ceil(pageMs * cardsPerSecond / 1000) + 2));
    }
}
