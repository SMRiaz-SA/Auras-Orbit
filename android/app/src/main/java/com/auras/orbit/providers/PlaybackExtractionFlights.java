package com.auras.orbit.providers;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/** In-flight sharing only for adapters that produce immutable, hook-free snapshots. */
final class PlaybackExtractionFlights implements AutoCloseable {
    interface Operation {
        ProviderLinkResult run(MediaProvider.LinkProgressListener listener) throws Exception;
    }
    private static final int MAX_FLIGHTS = 32;
    // Explicit progress, completion and cancellation wake waiters immediately.
    // The fallback checks an externally invalidated registration even without a signal.
    private static final long REGISTRATION_RECHECK_MS = 100L;
    private final ThreadPoolExecutor executor;
    private final Map<Key, Flight> active = new HashMap<>();
    // Finished results remain revocable until every admitted subscriber has returned.
    private final java.util.Set<Flight> live = new java.util.HashSet<>();
    private boolean closed;
    private static final class Key {
        final MediaProvider owner;
        final String profile, payload;
        final boolean casting;
        Key(MediaProvider owner,String profile,String payload,boolean casting) {
            this.owner=owner;this.profile=profile;this.payload=payload;this.casting=casting;
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key k=(Key)other;
            return owner==k.owner&&casting==k.casting&&profile.equals(k.profile)&&payload.equals(k.payload);
        }
        @Override public int hashCode() {
            return 31*System.identityHashCode(owner)+Objects.hash(profile,payload,casting);
        }
    }
    private final class Flight {
        final Key key;
        final FutureTask<ProviderLinkResult> task;
        ProviderLinkResult latest;
        long sequence;
        int subscribers;
        boolean retiring;
        boolean runnerFinished;
        final Runnable runner;
        Flight(Key key,Operation operation) {
            this.key=key;
            task=new FutureTask<>(()->{
                UnifiedPlaybackDiscovery.requireCurrent(key.owner,key.profile);
                ProviderLinkResult value=operation.run(partial->publish(this,partial));
                UnifiedPlaybackDiscovery.requireCurrent(key.owner,key.profile);
                return shareable(value);
            }) {
                @Override protected void done() {
                    synchronized (PlaybackExtractionFlights.this) {
                        PlaybackExtractionFlights.this.notifyAll();
                    }
                }
            };
            // A cancelled FutureTask may finish logically before provider code actually exits.
            // Retain its reservation until the actual runner returns.
            runner=()->{
                try { task.run(); }
                finally { synchronized(PlaybackExtractionFlights.this) {
                    runnerFinished=true;
                    active.remove(key,this);
                    if(subscribers==0)live.remove(this);
                } }
            };
        }
    }
    PlaybackExtractionFlights(ThreadPoolExecutor executor) { this.executor=Objects.requireNonNull(executor); }

    ProviderLinkResult execute(MediaProvider owner,String profile,String payload,boolean casting,
            Operation operation,MediaProvider.LinkProgressListener listener) throws Exception {
        UnifiedPlaybackDiscovery.requireCurrent(owner,profile);
        Key key=new Key(owner,profile,payload,casting);
        Flight flight;
        synchronized(this) {
            if(closed)throw new CancellationException("Playback extraction closed");
            flight=active.get(key);
            if(flight!=null&&flight.retiring)throw new CancellationException("Prior extraction retiring");
            if(flight==null) {
                if(live.size()>=MAX_FLIGHTS)throw new RejectedExecutionException("Playback extraction capacity reached");
                flight=new Flight(key,operation);
                active.put(key,flight);
                live.add(flight);
                try { executor.execute(flight.runner); }
                catch(RejectedExecutionException rejected) { active.remove(key,flight);live.remove(flight);throw rejected; }
            }
            flight.subscribers++;
        }
        long seen=0;
        try {
            while(true) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                UnifiedPlaybackDiscovery.requireCurrent(owner,profile);
                ProviderLinkResult partial=null;
                synchronized(this) {
                    if(flight.retiring||closed)throw new CancellationException("Playback extraction cancelled");
                    if(flight.sequence!=seen){seen=flight.sequence;partial=flight.latest;}
                    if(partial==null&&!flight.task.isDone()) {
                        wait(REGISTRATION_RECHECK_MS);
                        continue;
                    }
                }
                if(partial!=null&&listener!=null)listener.onProgress(partial);
                if(!flight.task.isDone())continue;
                try {
                    ProviderLinkResult result=flight.task.get();
                    UnifiedPlaybackDiscovery.requireCurrent(owner,profile);
                    synchronized(this) {
                        if(flight.retiring||closed)throw new CancellationException("Playback extraction cancelled");
                    }
                    return result;
                }catch(ExecutionException failed){
                    Throwable cause=failed.getCause();
                    if(cause instanceof Exception)throw (Exception)cause;
                    if(cause instanceof Error)throw (Error)cause;
                    throw new IllegalStateException(cause);
                }
            }
        }finally{
            synchronized(this){
                if(--flight.subscribers==0){
                    if(!flight.task.isDone())retire(flight);
                    if(flight.runnerFinished)live.remove(flight);
                }
            }
        }
    }
    private synchronized void publish(Flight flight,ProviderLinkResult value) {
        if(flight.retiring||closed||flight.task.isDone()||active.get(flight.key)!=flight)return;
        flight.latest=shareable(value);flight.sequence++;
        notifyAll();
    }
    private static ProviderLinkResult shareable(ProviderLinkResult value) {
        if(value==null||value.cs3Actions!=null)throw new IllegalStateException("Non-shareable playback result");
        for(ProviderLinkCandidate link:value.links)if(link==null||link.cs3PlaybackHooks!=null)
            throw new IllegalStateException("Non-shareable playback hook");
        return value;
    }
    private void retire(Flight flight) {
        flight.retiring=true;
        flight.latest=null;
        flight.task.cancel(true);
        notifyAll();
        if(executor.remove(flight.runner)){
            flight.runnerFinished=true;
            active.remove(flight.key,flight);
            if(flight.subscribers==0)live.remove(flight);
        }
    }
    synchronized void cancelProfile(String profile) {
        for(Flight flight:new java.util.ArrayList<>(live))
            if(flight.key.profile.equals(profile))retire(flight);
    }
    synchronized void cancelAll() {
        for(Flight flight:new java.util.ArrayList<>(live))retire(flight);
    }
    @Override public synchronized void close() {
        closed=true;
        cancelAll();
        executor.shutdownNow();
    }
}
