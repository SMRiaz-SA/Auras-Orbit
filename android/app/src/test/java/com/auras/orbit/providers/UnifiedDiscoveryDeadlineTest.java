package com.auras.orbit.providers;

import org.junit.Test;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public final class UnifiedDiscoveryDeadlineTest {
    private static MediaProvider provider(String id){
        return new MediaProvider(){
            public ProviderDescriptor descriptor(){return new ProviderDescriptor(id,id,false,false,true,true,false);}
        };
    }
    @Test public void cancellingBeforeInitialAdmissionCannotResurrectProvider() throws Exception {
        ExecutorService workers=Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        MediaProvider first=provider("first"), second=provider("second");
        AtomicBoolean cancelled=new AtomicBoolean(), secondEntered=new AtomicBoolean();
        CountDownLatch terminal=new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<ProviderBatch<String>> holder=
                new java.util.concurrent.atomic.AtomicReference<>();
        ProviderBatch<String> batch=new ProviderBatch<>(Arrays.asList(first,second),workers,timer,500L,
                (MediaProvider p)->{if(p==second)secondEntered.set(true);return "result";},
                outcomes->{
                    if(cancelled.compareAndSet(false,true))holder.get().cancel("second");
                    if(outcomes.stream().allMatch(ProviderOutcome::isTerminal))terminal.countDown();
                },null);
        holder.set(batch);
        try{
            batch.begin();
            assertTrue(terminal.await(3,TimeUnit.SECONDS));
            assertEquals(ProviderOutcome.Status.CANCELLED,batch.snapshot().get(1).status);
            assertEquals(0,batch.snapshot().get(1).attempt);
            assertFalse(secondEntered.get());
        }finally{batch.close();workers.shutdownNow();timer.shutdownNow();}
    }

    @Test public void queuedProviderExpiresWithoutEnteringExecution() throws Exception{
        ExecutorService workers=Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        CountDownLatch blocker=new CountDownLatch(1),terminal=new CountDownLatch(1);
        workers.submit(()->{try{blocker.await();}catch(InterruptedException ignored){}});
        AtomicBoolean entered=new AtomicBoolean();
        ProviderBatch<String> batch=new ProviderBatch<>(Collections.singletonList(provider("queued")),
                workers,timer,500L,(MediaProvider p)->{entered.set(true);return "unexpected";},
                outcomes->{if(outcomes.get(0).isTerminal())terminal.countDown();},null);
        try{
            batch.withDiscoveryDeadlines(100L,2000L).begin();
            assertTrue(terminal.await(3,TimeUnit.SECONDS));
            assertFalse(entered.get());
            assertEquals(ProviderOutcome.Status.TIMEOUT,batch.snapshot().get(0).status);
            assertTrue(batch.snapshot().get(0).message.contains("queue"));
        }finally{batch.close();blocker.countDown();workers.shutdownNow();timer.shutdownNow();}
    }
    @Test public void sessionTimeoutRetainsProgressAndRejectsLateCallbacks() throws Exception{
        ExecutorService workers=Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        CountDownLatch partial=new CountDownLatch(1),late=new CountDownLatch(1),terminal=new CountDownLatch(1);
        ProviderBatch<String> batch=new ProviderBatch<>(Collections.singletonList(provider("running")),
                workers,timer,500L,(MediaProvider p,ProviderBatch.ProgressListener<String> progress)->{
                    progress.onProgress("safe");partial.countDown();
                    try{new CountDownLatch(1).await();}catch(InterruptedException ignored){}
                    progress.onProgress("late");late.countDown();return "late";
                },outcomes->{if(outcomes.get(0).isTerminal())terminal.countDown();},null);
        try{
            batch.withDiscoveryDeadlines(2000L,300L).begin();
            assertTrue(partial.await(2,TimeUnit.SECONDS));
            assertTrue(terminal.await(3,TimeUnit.SECONDS));
            assertTrue(late.await(2,TimeUnit.SECONDS));
            assertEquals(ProviderOutcome.Status.TIMEOUT,batch.snapshot().get(0).status);
            assertEquals("safe",batch.snapshot().get(0).value);
            assertTrue(batch.snapshot().get(0).message.contains("session"));
        }finally{batch.close();workers.shutdownNow();timer.shutdownNow();}
    }
    @Test public void blockedPreparationDoesNotOccupyExtractionWorker() throws Exception{
        ExecutorService extraction=Executors.newSingleThreadExecutor();
        ExecutorService preparation=Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),
                directDone=new CountDownLatch(1),allDone=new CountDownLatch(1);
        MediaProvider alternative=provider("alternative"),direct=provider("direct");
        ProviderBatch<String> batch=new ProviderBatch<>(Arrays.asList(alternative,direct),extraction,timer,500L,
                (MediaProvider p,ProviderBatch.ProgressListener<String> progress)->{
                    assertSame(direct,p);directDone.countDown();return "original";
                },outcomes->{if(outcomes.stream().allMatch(ProviderOutcome::isTerminal))allDone.countDown();},null);
        try{
            batch.withDiscoveryDeadlines(3000L,5000L).withPreparation(preparation,p->p==alternative,p->{
                entered.countDown();release.await();return (owner,progress)->"alternative";
            }).begin();
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            assertTrue(directDone.await(2,TimeUnit.SECONDS));
            release.countDown();
            assertTrue(allDone.await(3,TimeUnit.SECONDS));
            assertEquals("alternative",batch.snapshot().get(0).value);
            assertEquals("original",batch.snapshot().get(1).value);
        }finally{batch.close();release.countDown();extraction.shutdownNow();preparation.shutdownNow();timer.shutdownNow();}
    }

    @Test public void closingDuringPreparationPreventsLateExtraction() throws Exception{
        ExecutorService extraction=Executors.newSingleThreadExecutor();
        ExecutorService preparation=Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        CountDownLatch entered=new CountDownLatch(1),finished=new CountDownLatch(1);
        AtomicBoolean extracted=new AtomicBoolean();
        ProviderBatch<String> batch=new ProviderBatch<>(Collections.singletonList(provider("alternative")),
                extraction,timer,500L,(MediaProvider p,ProviderBatch.ProgressListener<String> progress)->"direct",null,null);
        try{
            batch.withDiscoveryDeadlines(3000L,5000L).withPreparation(preparation,p->true,p->{
                entered.countDown();
                try{new CountDownLatch(1).await();}catch(InterruptedException ignored){}
                finished.countDown();
                return (owner,progress)->{extracted.set(true);return "late";};
            }).begin();
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            batch.close();
            assertTrue(finished.await(2,TimeUnit.SECONDS));
            preparation.shutdown();assertTrue(preparation.awaitTermination(2,TimeUnit.SECONDS));
            extraction.shutdown();assertTrue(extraction.awaitTermination(2,TimeUnit.SECONDS));
            assertFalse(extracted.get());
            assertEquals(ProviderOutcome.Status.CANCELLED,batch.snapshot().get(0).status);
        }finally{batch.close();extraction.shutdownNow();preparation.shutdownNow();timer.shutdownNow();}
    }

    @Test public void preparationReturningWithInterruptFlagBecomesTerminal() throws Exception {
        ExecutorService extraction = Executors.newSingleThreadExecutor();
        ExecutorService preparation = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean extracted = new AtomicBoolean();
        ProviderBatch<String> batch = new ProviderBatch<>(Collections.singletonList(provider("alternative")),
                extraction, timer, 500L, (MediaProvider p, ProviderBatch.ProgressListener<String> progress) -> "direct",
                outcomes -> { if (outcomes.get(0).isTerminal()) done.countDown(); }, null);
        try {
            batch.withDiscoveryDeadlines(3000L, 5000L).withPreparation(preparation, p -> true, p -> {
                Thread.currentThread().interrupt();
                return (owner, progress) -> { extracted.set(true); return "unexpected"; };
            }).begin();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(ProviderOutcome.Status.CANCELLED, batch.snapshot().get(0).status);
            assertFalse(extracted.get());
        } finally {
            batch.close(); extraction.shutdownNow(); preparation.shutdownNow(); timer.shutdownNow();
        }
    }

    @Test public void interruptedPreparationIsCancelledNotProviderFailure() throws Exception {
        ExecutorService extraction = Executors.newSingleThreadExecutor();
        ExecutorService preparation = Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean extracted = new AtomicBoolean();
        ProviderBatch<String> batch = new ProviderBatch<>(Collections.singletonList(provider("alternative")),
                extraction, timer, 500L, (MediaProvider p, ProviderBatch.ProgressListener<String> progress) -> {
                    extracted.set(true); return "unexpected";
                }, outcomes -> { if (outcomes.get(0).isTerminal()) done.countDown(); }, null);
        try {
            batch.withDiscoveryDeadlines(3000L, 5000L).withPreparation(preparation, p -> true, p -> {
                throw new InterruptedException("fixture");
            }).begin();
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(ProviderOutcome.Status.CANCELLED, batch.snapshot().get(0).status);
            assertFalse(extracted.get());
        } finally {
            batch.close(); extraction.shutdownNow(); preparation.shutdownNow(); timer.shutdownNow();
        }
    }

    @Test public void preparationTimeoutCannotEnterExtraction() throws Exception{
        ExecutorService extraction=Executors.newSingleThreadExecutor();
        ExecutorService preparation=Executors.newSingleThreadExecutor();
        ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
        CountDownLatch entered=new CountDownLatch(1),done=new CountDownLatch(1);
        AtomicBoolean extracted=new AtomicBoolean();
        ProviderBatch<String> batch=new ProviderBatch<>(Collections.singletonList(provider("alternative")),
                extraction,timer,500L,(MediaProvider p,ProviderBatch.ProgressListener<String> progress)->"direct",
                outcomes->{if(outcomes.get(0).isTerminal())done.countDown();},null);
        try{
            batch.withDiscoveryDeadlines(2000L,500L).withPreparation(preparation,p->true,p->{
                entered.countDown();
                try{new CountDownLatch(1).await();}catch(InterruptedException ignored){}
                return (owner,progress)->{extracted.set(true);return "late";};
            }).begin();
            assertTrue(entered.await(2,TimeUnit.SECONDS));assertTrue(done.await(3,TimeUnit.SECONDS));
            preparation.shutdown();assertTrue(preparation.awaitTermination(2,TimeUnit.SECONDS));
            assertFalse(extracted.get());assertEquals(ProviderOutcome.Status.TIMEOUT,batch.snapshot().get(0).status);
        }finally{batch.close();extraction.shutdownNow();preparation.shutdownNow();timer.shutdownNow();}
    }

}
