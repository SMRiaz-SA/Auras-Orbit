package com.auras.orbit.providers;

import java.util.Collections;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PlaybackExtractionFlightsTest {
    private static final MediaProvider OWNER=new MediaProvider() {
        @Override public ProviderDescriptor descriptor(){
            return new ProviderDescriptor("fixture","Fixture",false,false,false,true,false);
        }
        @Override public String profileScopeId(){return "profile";}
        @Override public boolean isRegistrationCurrent(){return true;}
    };
    private static ProviderLinkResult links(String id){
        return new ProviderLinkResult(true,Collections.singletonList(new ProviderLinkCandidate(
                id,id,"Fixture","https://example.invalid/"+id+".mp4","",720,"VIDEO","",
                Collections.emptyMap())),Collections.emptyList(),"");
    }
    private static ThreadPoolExecutor pool(){
        return new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8));
    }

    @Test public void exactSubscribersShareOneCallAndCancelIndependently() throws Exception {
        PlaybackExtractionFlights flights=new PlaybackExtractionFlights(pool());
        ExecutorService waiters=Executors.newFixedThreadPool(2);
        CountDownLatch observed=new CountDownLatch(2), release=new CountDownLatch(1);
        AtomicInteger calls=new AtomicInteger();
        ProviderLinkResult result=links("one");
        PlaybackExtractionFlights.Operation operation=progress->{
            calls.incrementAndGet();
            progress.onProgress(result);
            release.await();
            return result;
        };
        try {
            Future<ProviderLinkResult> first=waiters.submit(()->flights.execute(
                    OWNER,"profile","exact",false,operation,value->observed.countDown()));
            Future<ProviderLinkResult> second=waiters.submit(()->flights.execute(
                    OWNER,"profile","exact",false,operation,value->observed.countDown()));
            assertTrue(observed.await(3,TimeUnit.SECONDS));
            assertEquals(1,calls.get());
            first.cancel(true);
            release.countDown();
            assertSame(result,second.get(3,TimeUnit.SECONDS));
            assertEquals(1,calls.get());
        } finally { release.countDown();flights.close();waiters.shutdownNow(); }
    }

    @Test public void cancelledNonCooperativeCallCannotBeDuplicated() throws Exception {
        PlaybackExtractionFlights flights=new PlaybackExtractionFlights(pool());
        ExecutorService waiter=Executors.newSingleThreadExecutor();
        CountDownLatch entered=new CountDownLatch(1), interrupted=new CountDownLatch(1),
                release=new CountDownLatch(1);
        AtomicInteger calls=new AtomicInteger();
        PlaybackExtractionFlights.Operation operation=progress->{
            calls.incrementAndGet();entered.countDown();
            for (;;) {
                try { release.await();break; }
                catch(InterruptedException cancelled){interrupted.countDown();}
            }
            return links("late");
        };
        try {
            Future<ProviderLinkResult> first=waiter.submit(()->flights.execute(
                    OWNER,"profile","exact",false,operation,null));
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            first.cancel(true);
            assertTrue(interrupted.await(3,TimeUnit.SECONDS));
            try {
                flights.execute(OWNER,"profile","exact",false,operation,null);
                fail("Retiring provider must not be duplicated");
            } catch(CancellationException expected){ }
            assertEquals(1,calls.get());
        } finally {release.countDown();flights.close();waiter.shutdownNow();}
    }

    @Test public void coordinatorSharesOnlyOptedInProgressiveRequests() throws Exception {
        ProviderOperationCoordinator coordinator=new ProviderOperationCoordinator(2,false,false,()->0L);
        CountDownLatch observed=new CountDownLatch(2), release=new CountDownLatch(1),
                completed=new CountDownLatch(2);
        AtomicInteger calls=new AtomicInteger();
        MediaProvider provider=new MediaProvider(){
            @Override public ProviderDescriptor descriptor(){return OWNER.descriptor();}
            @Override public String profileScopeId(){return "profile";}
            @Override public boolean isRegistrationCurrent(){return true;}
            @Override public boolean supportsSharedLinkExtraction(){return true;}
            @Override public ProviderLinkResult resolveLinks(String payload,boolean casting,
                    LinkProgressListener progress) throws Exception {
                calls.incrementAndGet();
                progress.onProgress(links("shared"));
                release.await();
                return links("shared");
            }
        };
        java.util.function.Supplier<ProviderBatch.Listener<ProviderLinkResult>> listener=()->{
            java.util.concurrent.atomic.AtomicBoolean saw=new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicBoolean done=new java.util.concurrent.atomic.AtomicBoolean();
            return outcomes->{
                ProviderOutcome<ProviderLinkResult> row=outcomes.get(0);
                if(row.status==ProviderOutcome.Status.LOADING&&row.value!=null&&saw.compareAndSet(false,true))
                    observed.countDown();
                if(row.isTerminal()&&done.compareAndSet(false,true))completed.countDown();
            };
        };
        ProviderBatch<ProviderLinkResult> first=null, second=null;
        try {
            first=coordinator.loadLinksProgressively(provider,"exact",false,5000,listener.get());
            second=coordinator.loadLinksProgressively(provider,"exact",false,5000,listener.get());
            assertTrue(observed.await(3,TimeUnit.SECONDS));
            assertEquals(1,calls.get());
            release.countDown();
            assertTrue(completed.await(3,TimeUnit.SECONDS));
            assertEquals(ProviderOutcome.Status.SUCCESS,first.snapshot().get(0).status);
            assertEquals(ProviderOutcome.Status.SUCCESS,second.snapshot().get(0).status);
        } finally {
            release.countDown();
            if(first!=null)first.close();
            if(second!=null)second.close();
            coordinator.close();
        }
    }

    @Test public void profileCancellationRevokesCompletedResultUntilSubscriberReturns() throws Exception {
        CountDownLatch runnerExited=new CountDownLatch(1), subscriberEntered=new CountDownLatch(1),
                releaseSubscriber=new CountDownLatch(1);
        ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(8)){
            @Override protected void afterExecute(Runnable task,Throwable failure){
                runnerExited.countDown();
            }
        };
        PlaybackExtractionFlights flights=new PlaybackExtractionFlights(executor);
        ExecutorService waiter=Executors.newSingleThreadExecutor();
        try {
            Future<ProviderLinkResult> pending=waiter.submit(()->flights.execute(
                    OWNER,"profile","exact",false,progress->{
                        ProviderLinkResult result=links("old");
                        progress.onProgress(result);
                        assertTrue(subscriberEntered.await(3,TimeUnit.SECONDS));
                        return result;
                    },value->{
                        subscriberEntered.countDown();
                        try { assertTrue(releaseSubscriber.await(3,TimeUnit.SECONDS)); }
                        catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
                    }));
            assertTrue(runnerExited.await(3,TimeUnit.SECONDS));
            flights.cancelProfile("profile");
            releaseSubscriber.countDown();
            try { pending.get(3,TimeUnit.SECONDS);fail("Revoked completed extraction returned"); }
            catch(ExecutionException expected){assertTrue(expected.getCause() instanceof CancellationException);}
        } finally { releaseSubscriber.countDown();flights.close();waiter.shutdownNow(); }
    }

    @Test public void tenThousandSubscribersSurviveContentionCancellationAndRevocation() throws Exception {
        final int rounds = 1000, width = 10;
        PlaybackExtractionFlights flights = new PlaybackExtractionFlights(pool());
        ExecutorService waiters = Executors.newFixedThreadPool(width);
        AtomicInteger calls = new AtomicInteger();
        int successes = 0, cancellations = 0;
        long begin = System.nanoTime();
        try {
            for (int round = 0; round < rounds; round++) {
                final String payload = "stress-" + round;
                final boolean revoke = round % 4 == 0;
                final java.util.concurrent.atomic.AtomicBoolean current =
                        new java.util.concurrent.atomic.AtomicBoolean(true);
                MediaProvider owner = new MediaProvider() {
                    @Override public ProviderDescriptor descriptor() { return OWNER.descriptor(); }
                    @Override public String profileScopeId() { return "profile"; }
                    @Override public boolean isRegistrationCurrent() { return current.get(); }
                };
                CountDownLatch observed = new CountDownLatch(width);
                CountDownLatch release = new CountDownLatch(1);
                CountDownLatch cancelledWaiters = new CountDownLatch(2);
                ProviderLinkResult result = links(payload);
                PlaybackExtractionFlights.Operation operation = progress -> {
                    calls.incrementAndGet();
                    progress.onProgress(result);
                    release.await();
                    return result;
                };
                java.util.List<Future<ProviderLinkResult>> futures = new java.util.ArrayList<>();
                try {
                    for (int n = 0; n < width; n++) {
                        final int index = n;
                        futures.add(waiters.submit(() -> {
                            try {
                                return flights.execute(owner, "profile", payload, false,
                                        operation, partial -> {
                                            assertSame(result, partial);
                                            observed.countDown();
                                        });
                            } finally {
                                if (index < 2) cancelledWaiters.countDown();
                            }
                        }));
                    }
                    assertTrue("all subscribers admitted, round " + round,
                            observed.await(5, TimeUnit.SECONDS));
                    assertEquals("one real extraction per round", round + 1, calls.get());
                    if (revoke) {
                        // Exercise explicit profile cancellation and external registration revocation.
                        if (round % 100 == 0) current.set(false);
                        else flights.cancelProfile("profile");
                    } else {
                        assertTrue(futures.get(0).cancel(true));
                        assertTrue(futures.get(1).cancel(true));
                        assertTrue("interrupted subscribers actually exit",
                                cancelledWaiters.await(5, TimeUnit.SECONDS));
                        release.countDown();
                    }
                    for (int n = 0; n < width; n++) {
                        try {
                            ProviderLinkResult actual = futures.get(n).get(5, TimeUnit.SECONDS);
                            assertFalse("revoked or cancelled result escaped", revoke || n < 2);
                            assertSame(result, actual);
                            successes++;
                        } catch (CancellationException cancelled) {
                            assertTrue(revoke || n < 2);
                            cancellations++;
                        } catch (ExecutionException failed) {
                            assertTrue("expected cancellation, not provider failure: " + failed,
                                    (revoke || n < 2) && failed.getCause() instanceof CancellationException);
                            cancellations++;
                        }
                    }
                } finally {
                    release.countDown();
                    for (Future<?> future : futures) if (!future.isDone()) future.cancel(true);
                }
            }
            assertEquals(1000, calls.get());
            assertEquals(6000, successes);
            assertEquals(4000, cancellations);
            System.out.println("EXTRACTION_STRESS rounds=" + rounds + " subscribers=" + (rounds * width)
                    + " calls=" + calls.get() + " success=" + successes + " cancelled=" + cancellations
                    + " elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin));
        } finally {
            flights.close();
            waiters.shutdownNow();
            assertTrue(waiters.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void castingModeNeverSharesNonCastingExtraction() throws Exception {
        PlaybackExtractionFlights flights=new PlaybackExtractionFlights(pool());
        ExecutorService waiters=Executors.newFixedThreadPool(2);
        CountDownLatch entered=new CountDownLatch(2),release=new CountDownLatch(1);
        try {
            Future<ProviderLinkResult> first=waiters.submit(()->flights.execute(
                    OWNER,"profile","same",false,p->{entered.countDown();release.await();return links("local");},null));
            Future<ProviderLinkResult> second=waiters.submit(()->flights.execute(
                    OWNER,"profile","same",true,p->{entered.countDown();release.await();return links("cast");},null));
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            release.countDown();
            assertEquals("local",first.get(3,TimeUnit.SECONDS).links.get(0).id);
            assertEquals("cast",second.get(3,TimeUnit.SECONDS).links.get(0).id);
        } finally {release.countDown();flights.close();waiters.shutdownNow();}
    }
}
