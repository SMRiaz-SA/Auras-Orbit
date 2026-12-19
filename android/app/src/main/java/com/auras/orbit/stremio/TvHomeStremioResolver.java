package com.auras.orbit.stremio;

import android.content.Context;
import android.os.SystemClock;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDescriptor;
import com.auras.orbit.tvhome.TvHomeIntegration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Background-only manifest lookup for the launcher, using the same scoped IDs as Home. */
public final class TvHomeStremioResolver {
    private static final long SUCCESS_TTL = 300_000L, FAILURE_TTL = 60_000L;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "orbit-tv-stremio"); t.setDaemon(true); return t;
    });
    private static final LinkedHashMap<String, Entry> CACHE = new LinkedHashMap<>();
    private static final Set<String> LOADING = new HashSet<>();
    private static final class Entry {
        final MediaProvider provider;
        final long until;
        Entry(MediaProvider provider, long until) { this.provider=provider; this.until=until; }
    }
    private TvHomeStremioResolver() {}

    static String scopedId(String profile, String installationId) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(
                    (profile+"\nstremio-"+installationId).getBytes(StandardCharsets.UTF_8));
            StringBuilder out=new StringBuilder("stremio-");
            for(int i=0;i<16;i++) out.append(String.format(Locale.ROOT,"%02x",bytes[i]&255));
            return out.toString();
        } catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static boolean active(Context c,String profile) {
        if(!(c instanceof OrbitApplication)) return false;
        OrbitApplication app=(OrbitApplication)c;
        return !app.isArchiveRecoveryBlocked()
                && Objects.equals(profile,app.getLocalProfileStore().getActiveProfileId())
                && TvHomeIntegration.enabled(c,profile,true);
    }

    /** Returns a cached provider or null. onReady runs on the worker after a new lookup. */
    public static MediaProvider resolve(Context context,String profile,String id,Runnable onReady) {
        if(context==null||profile==null||id==null||!id.matches("stremio-[0-9a-f]{32}")) return null;
        Context c=context.getApplicationContext();
        if(!active(c,profile)) return null;
        String key=profile.length()+":"+profile+id;
        synchronized(CACHE) {
            Entry entry=CACHE.get(key);
            if(entry!=null&&SystemClock.elapsedRealtime()<entry.until) return entry.provider;
            if(!LOADING.add(key)) return null;
            WORKER.execute(()->{
                MediaProvider result=null;
                try {
                    StremioAddonService service=new StremioAddonService(c);
                    StremioAddonRegistry registry=new StremioAddonRegistry(c);
                    for(StremioAddonRegistry.InstalledAddon addon:service.getInstalledAddons()) {
                        if(!active(c,profile))break;
                        if(!id.equals(scopedId(profile,addon.installationId))) continue;
                        StremioModels.Manifest manifest=service.refresh(addon);
                        if(active(c,profile)) result=new Scoped(c,profile,registry,
                                new StremioMediaProvider(service,addon,manifest),addon.installationId,
                                addon.installedAtMillis,id);
                        break;
                    }
                } catch(Exception ignored) { /* Never expose manifest URLs or credentials. */ }
                synchronized(CACHE) {
                    CACHE.put(key,new Entry(result,SystemClock.elapsedRealtime()
                            +(result==null?FAILURE_TTL:SUCCESS_TTL)));
                    while(CACHE.size()>64) CACHE.remove(CACHE.keySet().iterator().next());
                    LOADING.remove(key);
                }
                if(onReady!=null) onReady.run();
            });
            return null;
        }
    }

    /** Only the detail operation is exposed to the launcher. */
    private static final class Scoped implements MediaProvider {
        private final Context context;
        private final String profile,installation,id;
        private final long installedAt;
        private final StremioAddonRegistry registry;
        private final StremioMediaProvider delegate;
        private final ProviderDescriptor descriptor;
        Scoped(Context c,String p,StremioAddonRegistry registry,StremioMediaProvider delegate,
                String installation,long installedAt,String id) {
            this.context=c;this.profile=p;this.registry=registry;this.delegate=delegate;
            this.installation=installation;this.installedAt=installedAt;this.id=id;
            ProviderDescriptor d=delegate.descriptor();
            descriptor=new ProviderDescriptor(id,d.name,d.homeFeed,d.titleSearch,d.quickSearch,
                    d.details,d.playback,d.links,false);
        }
        @Override public ProviderDescriptor descriptor(){return descriptor;}
        @Override public String profileScopeId(){return profile;}
        @Override public boolean isRegistrationCurrent(){
            if(!active(context,profile)) return false;
            try {
                StremioAddonRegistry.InstalledAddon addon=registry.findInstalled(installation);
                return addon!=null&&addon.installedAtMillis==installedAt
                        &&id.equals(scopedId(profile,addon.installationId));
            } catch(Exception unavailable){return false;}
        }
        @Override public MediaItem loadDetails(String detail) throws Exception {
            if(!isRegistrationCurrent()) throw new java.util.concurrent.CancellationException();
            MediaItem result=delegate.loadDetails(detail);
            if(!isRegistrationCurrent()) throw new java.util.concurrent.CancellationException();
            return result;
        }
    }
}
