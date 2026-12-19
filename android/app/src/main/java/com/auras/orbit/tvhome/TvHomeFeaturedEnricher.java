package com.auras.orbit.tvhome;

import android.content.Context;
import android.os.SystemClock;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.providers.*;
import com.auras.orbit.stremio.TvHomeStremioResolver;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Enrich the selected launcher catalogue independently of the Home activity. */
public final class TvHomeFeaturedEnricher {
    private TvHomeFeaturedEnricher() {}
    private static final ScheduledExecutorService serial=Executors.newSingleThreadScheduledExecutor(r->{
        Thread t=new Thread(r,"orbit-tv-featured");t.setDaemon(true);return t;
    });
    private static final class State {
        int attempts;
        long after;
        boolean running;
    }
    private static final LinkedHashMap<String,State> states=new LinkedHashMap<>();
    private static String key(String profile,String provider,MediaItem seed) {
        return profile.length()+":"+profile+provider.length()+":"+provider
                +seed.stableId.length()+":"+seed.stableId+seed.detailUrl;
    }
    public static void enrich(Context context,String profile,List<TvHomeIntegration.Featured> cards) {
        if(profile==null||cards==null)return;
        Context c=context.getApplicationContext();
        List<TvHomeIntegration.Featured> copy=new ArrayList<>(cards.subList(0,Math.min(8,cards.size())));
        serial.execute(()->pump(c,profile,copy));
    }
    private static MediaProvider provider(OrbitApplication app,String profile,String id) {
        if(!id.matches("stremio-[0-9a-f]{32}")) {
            for(MediaProvider p:app.getMediaProvidersForProfile(profile))
                if(p.descriptor()!=null&&id.equals(p.descriptor().id)&&p.isRegistrationCurrent())return p;
            return null;
        }
        return TvHomeStremioResolver.resolve(app,profile,id,()->{
            if(TvHomeIntegration.enabled(app,profile,true))TvHomeIntegration.schedule(app);
        });
    }
    private static void pump(Context c,String profile,List<TvHomeIntegration.Featured> cards) {
        if(!(c instanceof OrbitApplication))return;
        OrbitApplication app=(OrbitApplication)c;
        int running=0;
        for(State s:states.values())if(s.running)running++;
        for(TvHomeIntegration.Featured card:cards) {
            if(running>=2)return;
            if(card==null||card.item==null||card.provider==null)continue;
            MediaItem seed=card.item;
            if(!TvHomeIntegration.needsFeaturedEnrichment(c,profile,card.provider,seed))continue;
            String k=key(profile,card.provider,seed);
            State state=states.computeIfAbsent(k,ignored->new State());
            long now=SystemClock.elapsedRealtime();
            if(state.running||now<state.after)continue;
            if(state.attempts>=3){state.attempts=0;state.after=0;}
            MediaProvider p;
            try {p=provider(app,profile,card.provider);}catch(RuntimeException unavailable){p=null;}
            state.attempts++;
            if(p==null||!p.descriptor().details||app.getProviderOperationCoordinator()==null) {
                retry(c,profile,card,state,false);
                continue;
            }
            state.running=true;running++;
            final MediaProvider owner=p;
            AtomicReference<ProviderBatch<MediaItem>> handle=new AtomicReference<>();
            try {
                ProviderBatch<MediaItem> batch=app.getProviderOperationCoordinator().loadBackgroundDetails(
                        owner,seed.detailUrl,30000,outcomes->{
                    if(outcomes==null||outcomes.isEmpty()||!outcomes.get(0).isTerminal())return;
                    ProviderOutcome<MediaItem> result=outcomes.get(0);
                    serial.execute(()->{
                        ProviderBatch<MediaItem> completed=handle.get();
                        if(completed!=null)completed.close();
                        if(!state.running)return;
                        state.running=false;
                        boolean current=owner.isRegistrationCurrent()
                                && profile.equals(owner.profileScopeId())
                                && TvHomeIntegration.needsFeaturedEnrichment(c,profile,card.provider,seed);
                        MediaItem item=result.value;
                        boolean valid=current&&result.status==ProviderOutcome.Status.SUCCESS&&item!=null
                                &&seed.stableId.equals(item.stableId)
                                &&ProviderDetailsKindCompatibility.isCompatible(seed.kind,item.kind)
                                &&seed.detailUrl.equals(item.detailUrl);
                        if(valid&&(!item.backgroundPosterUrl.isEmpty()||!item.logoUrl.isEmpty())) {
                            TvHomeIntegration.applyEnrichedFeatured(c,profile,card.provider,seed,item);
                            if(TvHomeIntegration.needsFeaturedEnrichment(c,profile,card.provider,seed))
                                retry(c,profile,card,state,true);
                        } else if(current)retry(c,profile,card,state,valid);
                        pump(c,profile,cards);
                    });
                });
                handle.set(batch);
            }catch(RuntimeException failure) {
                state.running=false;running--;
                retry(c,profile,card,state,false);
            }
        }
        if(states.size()>256) {
            Iterator<Map.Entry<String,State>> it=states.entrySet().iterator();
            while(states.size()>256&&it.hasNext())if(!it.next().getValue().running)it.remove();
        }
    }
    private static void retry(Context c,String profile,TvHomeIntegration.Featured card,State state,
            boolean unavailable) {
        // A successful response may omit artwork still missing from the card.
        // Transient failures get three attempts, followed by a longer cooldown.
        long delay=unavailable?3_600_000L:state.attempts>=3?900_000L:state.attempts*15_000L;
        if(unavailable)state.attempts=3;
        state.after=SystemClock.elapsedRealtime()+delay;
        serial.schedule(()->pump(c,profile,Collections.singletonList(card)),delay,TimeUnit.MILLISECONDS);
    }
}
