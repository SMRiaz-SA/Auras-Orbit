package com.auras.orbit.providers;

/** Monotonic, credential-free local discovery timing. No provider-controlled strings. */
public final class DiscoveryTiming {
    private DiscoveryTiming(){}
    public static void record(int ordinal,int attempt,String stage,long nanos){
        try{android.util.Log.d("OrbitDiscoveryTiming","provider="+ordinal+" attempt="+attempt+
                " stage="+stage+" ms="+java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(Math.max(0L,nanos)));}
        catch(RuntimeException unavailable){/* JVM tests or unavailable logger */}
    }
}
