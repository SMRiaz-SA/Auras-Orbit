package com.auras.orbit.performance;

import android.content.ComponentCallbacks2;
import org.junit.Test;
import static org.junit.Assert.*;

public class TvPerformancePolicyTest {
    @Test public void lowRamFlagOverridesPhysicalMemory() {
        TvPerformancePolicy p = TvPerformancePolicy.forDevice(true,true,512,8192);
        assertEquals(TvPerformancePolicy.Tier.LOW,p.tier);
        assertEquals(12 * 1024,p.posterCacheKb+p.jellyfinCacheKb);
        assertEquals(2,p.providerWorkers);
        assertEquals(2,p.artworkWorkers);
    }
    @Test public void smallHeapAndMemorySelectLowTier() {
        assertEquals(TvPerformancePolicy.Tier.LOW,
                TvPerformancePolicy.forDevice(true,false,96,4096).tier);
        assertEquals(TvPerformancePolicy.Tier.LOW,
                TvPerformancePolicy.forDevice(true,false,256,1500).tier);
    }
    @Test public void standardAndHighHaveCoordinatedCacheBudgets() {
        TvPerformancePolicy standard=TvPerformancePolicy.forDevice(true,false,192,2048);
        TvPerformancePolicy high=TvPerformancePolicy.forDevice(true,false,256,4096);
        assertEquals(TvPerformancePolicy.Tier.STANDARD,standard.tier);
        assertEquals(24*1024,standard.posterCacheKb+standard.jellyfinCacheKb);
        assertEquals(3,standard.providerWorkers);
        assertEquals(TvPerformancePolicy.Tier.HIGH,high.tier);
        assertEquals(36*1024,high.posterCacheKb+high.jellyfinCacheKb);
    }
    @Test public void trimIsBoundedAndPhoneRetainsExistingPolicy() {
        TvPerformancePolicy tv=TvPerformancePolicy.forDevice(true,false,192,2048);
        assertEquals(50,tv.trimPercent(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN));
        assertEquals(25,tv.trimPercent(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL));
        assertEquals(25,tv.trimPercent(ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
        assertEquals(1024,tv.trimmedKb(4096,25));
        TvPerformancePolicy phone=TvPerformancePolicy.forDevice(false,true,192,1024);
        assertEquals(TvPerformancePolicy.Tier.PHONE,phone.tier);
        assertEquals(4,phone.providerWorkers);
        assertEquals(100,phone.trimPercent(ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
    }
}
