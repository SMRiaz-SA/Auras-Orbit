package com.auras.orbit.performance;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.Configuration;
import android.content.ComponentCallbacks2;

/** Process-wide initial resource budget. Phone behavior remains unchanged. */
public final class TvPerformancePolicy {
    public enum Tier { PHONE, LOW, STANDARD, HIGH }
    public final Tier tier;
    public final int posterCacheKb;
    public final int jellyfinCacheKb;
    public final int artworkWorkers;
    public final int providerWorkers;
    public final int railCacheViews;
    public final int rowCacheViews;

    private TvPerformancePolicy(Tier tier, int posterMb, int jellyfinMb,
            int artworkWorkers, int providerWorkers, int railCacheViews, int rowCacheViews) {
        this.tier = tier;
        this.posterCacheKb = posterMb * 1024;
        this.jellyfinCacheKb = jellyfinMb * 1024;
        this.artworkWorkers = artworkWorkers;
        this.providerWorkers = providerWorkers;
        this.railCacheViews = railCacheViews;
        this.rowCacheViews = rowCacheViews;
    }

    public static TvPerformancePolicy detect(Context context) {
        boolean television = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
                || context.getPackageManager().hasSystemFeature("android.software.leanback");
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager == null) return forDevice(television, true, 96, 0);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(memory);
        return forDevice(television, manager.isLowRamDevice(), manager.getMemoryClass(),
                memory.totalMem / (1024L * 1024L));
    }

    public static TvPerformancePolicy forDevice(boolean television, boolean lowRam,
            int heapMb, long physicalMb) {
        if (!television) return new TvPerformancePolicy(Tier.PHONE,
                Math.max(8, Math.min(24, heapMb / 8)), 12, 3, 4, 2, 3);
        if (lowRam || heapMb <= 96 || (physicalMb > 0 && physicalMb <= 1536)) {
            return new TvPerformancePolicy(Tier.LOW, 8, 4, 2, 2, 1, 2);
        }
        if (heapMb >= 256 && physicalMb >= 3584) {
            return new TvPerformancePolicy(Tier.HIGH, 24, 12, 3, 4, 2, 3);
        }
        return new TvPerformancePolicy(Tier.STANDARD, 18, 6, 3, 3, 2, 3);
    }

    public boolean isTelevision() { return tier != Tier.PHONE; }

    /** API 23 legacy pressure signals and current background/UI-hidden signals. */
    public int trimPercent(int level) {
        if (!isTelevision()) return 100;
        if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) return 25;
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                || level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return 50;
        return 100;
    }

    public int trimmedKb(int normalKb, int percent) {
        return Math.max(1024, normalKb * Math.max(25, Math.min(100, percent)) / 100);
    }
}
