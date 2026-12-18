package com.auras.orbit.player;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class DiscoveryUpdateCoalescerTest {
    @Test public void latestSnapshotWinsAndOnlyOneDeliveryIsQueued(){
        List<Runnable> queue=new ArrayList<>();
        List<Integer> received=new ArrayList<>();
        DiscoveryUpdateCoalescer<Integer> coalescer=new DiscoveryUpdateCoalescer<>(queue::add,received::add);
        for(int i=0;i<100;i++)coalescer.accept(i);
        assertEquals(1,queue.size());
        queue.remove(0).run();
        assertEquals(Collections.singletonList(99),received);
        coalescer.accept(100);queue.remove(0).run();
        assertEquals(Arrays.asList(99,100),received);
    }
    @Test public void rejectedScheduleDoesNotWedgeLaterUpdates(){
        List<Runnable> queue=new ArrayList<>();
        List<Integer> received=new ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean reject=new java.util.concurrent.atomic.AtomicBoolean(true);
        DiscoveryUpdateCoalescer<Integer> coalescer=new DiscoveryUpdateCoalescer<>(
                task->!reject.getAndSet(false)&&queue.add(task),received::add);
        coalescer.accept(1);
        assertTrue(queue.isEmpty());
        coalescer.accept(2);
        assertEquals(1,queue.size());
        queue.remove(0).run();
        assertEquals(Collections.singletonList(2),received);
    }
    @Test public void updateWhileDeliveringIsNotLost(){
        List<Runnable> queue=new ArrayList<>();
        List<Integer> received=new ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<DiscoveryUpdateCoalescer<Integer>> ref=new java.util.concurrent.atomic.AtomicReference<>();
        ref.set(new DiscoveryUpdateCoalescer<>(queue::add,value->{received.add(value);if(value==1)ref.get().accept(2);}));
        ref.get().accept(1);queue.remove(0).run();queue.remove(0).run();
        assertEquals(Arrays.asList(1,2),received);
    }
}
