package com.auras.orbit.providers;

import org.junit.Test;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class MetaPredictiveEngineTest {
    @Test public void deadlinePredictionUsesTailAndRemainsBounded() {
        MetaLookaheadPolicy p = new MetaLookaheadPolicy();
        for(int n=0;n<12;n++) p.recordPage(200);
        int fast=p.predictiveDistance();
        p.recordPage(5500); p.recordPage(5500);
        assertTrue(p.predictiveDistance()>fast);
        assertTrue(p.predictiveDistance()<=24);
    }

    @Test public void reservationDoesNotBlockForegroundOrLeakOnCancellation() throws Exception {
        MetaProviderQueue q=new MetaProviderQueue(8,1);
        var first=new MetaProviderQueue.Task<Void>(2,()->null);
        var second=new MetaProviderQueue.Task<Void>(2,()->null);
        var foreground=new MetaProviderQueue.Task<Void>(0,()->null);
        assertTrue(q.offer(first)); assertTrue(q.offer(second));
        assertSame(first,q.take());
        assertNull(q.poll(10,TimeUnit.MILLISECONDS));
        assertTrue(q.offer(foreground));
        assertSame(foreground,q.take());
        first.cancel(true); q.completed(first);
        assertSame(second,q.take()); q.completed(second);
    }

    @Test public void aQueuedSpeculativeTaskCanBePromotedAtTheEdge() throws Exception {
        MetaProviderQueue q=new MetaProviderQueue(8,1);
        var first=new MetaProviderQueue.Task<Void>(2,()->null);
        var edge=new MetaProviderQueue.Task<Void>(2,()->null);
        q.offer(first); q.offer(edge);
        assertSame(first,q.take());
        assertNull(q.poll());
        assertTrue(q.promote(edge));
        assertSame(edge,q.take());
        assertFalse(q.promote(first));
        q.completed(first); q.completed(edge);
    }

    @Test public void realWorkerPoolPreservesForegroundCapacity() throws Exception {
        MetaProviderQueue q=new MetaProviderQueue(8,1);
        ThreadPoolExecutor pool=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,q) {
            @Override protected void afterExecute(Runnable r,Throwable t) {q.completed(r);}
        };
        pool.prestartAllCoreThreads();
        CountDownLatch start=new CountDownLatch(1), release=new CountDownLatch(1);
        try {
            var first=new MetaProviderQueue.Task<Void>(2,()->{start.countDown(); release.await(); return null;});
            var second=new MetaProviderQueue.Task<Void>(3,()->{release.await();return null;});
            pool.execute(first); pool.execute(second);
            assertTrue(start.await(2,TimeUnit.SECONDS));
            var user=new MetaProviderQueue.Task<Integer>(0,()->42);
            pool.execute(user);
            assertEquals(Integer.valueOf(42),user.get(2,TimeUnit.SECONDS));
            assertFalse(second.isDone());
            release.countDown();
            first.get(2,TimeUnit.SECONDS); second.get(2,TimeUnit.SECONDS);
        } finally {release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(2,TimeUnit.SECONDS));}
    }
}
