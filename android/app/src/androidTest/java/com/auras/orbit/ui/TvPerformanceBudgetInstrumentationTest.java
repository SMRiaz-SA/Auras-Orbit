package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.ComponentCallbacks2;
import android.content.Intent;
import android.util.LruCache;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.performance.TvPerformancePolicy;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Method;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class TvPerformanceBudgetInstrumentationTest {
    private static void assertIsolatedTarget(String packageName) {
        assertTrue("isolated debug or queue-render application required",
                java.util.Arrays.asList("com.auras.orbit.meta", "com.auras.orbit.queuerender").contains(packageName));
    }
    @Test public void immutableProfileSnapshotTracksOtherStoresAndArchiveRollback() {
        android.content.Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertIsolatedTarget(context.getPackageName());
        com.auras.orbit.profile.LocalProfileStore first=new com.auras.orbit.profile.LocalProfileStore(context);
        com.auras.orbit.profile.LocalProfileStore second=new com.auras.orbit.profile.LocalProfileStore(context);
        String prior=first.getActiveProfileId();
        var original=first.getProfiles();
        assertSame(original,first.getProfiles());
        var added=second.createProfile("Disposable TV performance snapshot");
        assertNotNull(added);
        try {
            var updated=first.getProfiles();
            assertNotSame(original,updated);
            assertEquals(original.size()+1,updated.size());
            assertSame(updated,first.getProfiles());
            assertTrue(updated.stream().anyMatch(profile->profile.id.equals(added.id)));
        } finally {
            assertTrue(second.rollbackArchiveProfileMerge(java.util.Collections.singleton(added.id),prior));
        }
        assertEquals(original.size(),first.getProfiles().size());
        assertEquals(prior,first.getActiveProfileId());
        assertFalse(first.getProfiles().stream().anyMatch(profile->profile.id.equals(added.id)));
    }
    @Test public void actualTvCachesTrimAndRestoreWithoutChangingProfile() throws Exception {
        Instrumentation instrumentation=InstrumentationRegistry.getInstrumentation();
        assertIsolatedTarget(instrumentation.getTargetContext().getPackageName());
        OrbitShellActivity activity=(OrbitShellActivity)instrumentation.startActivitySync(
                new Intent(instrumentation.getTargetContext(),OrbitShellActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        OrbitApplication application=(OrbitApplication)activity.getApplication();
        TvPerformancePolicy p=application.getTvPerformancePolicy();
        assertTrue(p.isTelevision());
        var posters=OrbitShellActivity.class.getDeclaredField("POSTER_CACHE");
        posters.setAccessible(true);
        var jellyfin=OrbitShellActivity.class.getDeclaredField("JELLYFIN_POSTER_CACHE");
        jellyfin.setAccessible(true);
        LruCache<?,?> posterCache=(LruCache<?,?>)posters.get(null);
        LruCache<?,?> jellyfinCache=(LruCache<?,?>)jellyfin.get(null);
        Method restore=OrbitShellActivity.class.getDeclaredMethod("applyTvArtworkBudget",int.class);
        restore.setAccessible(true);
        try {
            instrumentation.runOnMainSync(()->{
                assertEquals(p.posterCacheKb,posterCache.maxSize());
                assertEquals(p.jellyfinCacheKb,jellyfinCache.maxSize());
                application.trimTvBrowsingArtworkForPlayback();
                application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
                assertEquals(p.trimmedKb(p.posterCacheKb,50),posterCache.maxSize());
                assertEquals(p.trimmedKb(p.jellyfinCacheKb,50),jellyfinCache.maxSize());
                application.onLowMemory();
                assertEquals(p.trimmedKb(p.posterCacheKb,25),posterCache.maxSize());
                application.trimTvBrowsingArtworkForPlayback();
                application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
                assertEquals("weaker trim cannot enlarge cache",p.trimmedKb(p.posterCacheKb,25),posterCache.maxSize());
                try { restore.invoke(null,100); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                assertEquals(p.posterCacheKb,posterCache.maxSize());
                assertEquals(p.jellyfinCacheKb,jellyfinCache.maxSize());
                android.util.Log.i("OrbitTvPerformanceBudget","tier="+p.tier+" posterKb="+p.posterCacheKb+
                        " jellyfinKb="+p.jellyfinCacheKb+" artworkWorkers="+p.artworkWorkers+
                        " providerWorkers="+p.providerWorkers);
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }
}
