package com.auras.orbit.performance;

/** Small, bounded frame-feedback signal. Never blocks required content. */
public final class MetaFrameBudget {
    private int history;
    private int count;
    private volatile boolean pressure;
    private volatile long lastSample = -1L;

    public synchronized void record(boolean missed, long nowMs) {
        if (lastSample < 0 || nowMs - lastSample > 1000 || nowMs < lastSample) {
            history=0; count=0; pressure=false;
        }
        history = ((history << 1) | (missed ? 1 : 0)) & 255;
        count = Math.min(8, count + 1);
        if (count >= 4 && Integer.bitCount(history) >= 4) pressure=true;
        else if (count >= 6 && (history & 63) == 0) pressure=false;
        lastSample=nowMs;
    }

    public boolean hasRecentSamples(long nowMs) {
        long last=lastSample;
        return last >= 0 && nowMs >= last && nowMs-last <= 1000;
    }

    public boolean underPressure(long nowMs) { return pressure && hasRecentSamples(nowMs); }

    public synchronized void reset() { history=0; count=0; pressure=false; lastSample=-1L; }
}
