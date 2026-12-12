package com.auras.orbit.providers;

/** Experimental bounded lookahead. UI-thread owned; no network or global state. */
public final class MetaLookaheadPolicy {
    private double pageMs = 1500;
    private double cardsPerSecond = 4;
    private int position = -1;
    private long sampleMs = -1;

    public void recordPage(long elapsedMs) {
        double sample = Math.max(100, Math.min(6000, elapsedMs));
        pageMs = .7 * pageMs + .3 * sample;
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

    public int distance() {
        return Math.max(7, Math.min(24, (int) Math.ceil(pageMs * cardsPerSecond / 1000) + 2));
    }
}
