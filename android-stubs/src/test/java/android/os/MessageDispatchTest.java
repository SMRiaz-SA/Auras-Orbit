package android.os;

import org.junit.Test;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class MessageDispatchTest {
    @Test public void handlerThreadQueueIdleAndAsyncDispatch()throws Exception{
        HandlerThread thread=new HandlerThread("fixture-handler");
        assertNull(thread.getLooper());assertFalse(thread.quit());
        thread.start();
        Looper looper=thread.getLooper();
        assertNotNull(looper);assertSame(thread,looper.getThread());
        BlockingQueue<String> events=new LinkedBlockingQueue<>();
        CountDownLatch unblock=new CountDownLatch(1);
        Handler handler=Handler.createAsync(looper,m->{
            assertTrue(m.isAsynchronous());assertSame(looper.getQueue(),Looper.myQueue());
            events.add("message:"+m.what);return true;
        });
        try{
            assertTrue(handler.post(()->{events.add("started");try{unblock.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}}));
            assertEquals("started",events.poll(5,TimeUnit.SECONDS));
            java.util.concurrent.atomic.AtomicInteger idleCount=new java.util.concurrent.atomic.AtomicInteger();
            looper.getQueue().addIdleHandler(()->{
                assertSame(thread,Thread.currentThread());
                events.add("idle:"+idleCount.incrementAndGet());return idleCount.get()<2;
            });
            Message original=Message.obtain();original.what=7;original.setAsynchronous(true);original.getData().putString("k","v");
            Message copy=Message.obtain();copy.copyFrom(original);
            assertTrue(copy.isAsynchronous());assertEquals("v",copy.getData().getString("k"));
            assertTrue(handler.sendMessage(copy));
            unblock.countDown();
            assertEquals("message:7",events.poll(5,TimeUnit.SECONDS));
            assertEquals("idle:1",events.poll(5,TimeUnit.SECONDS));
            assertTrue(looper.getQueue().isIdle());
            assertTrue(handler.sendEmptyMessage(8));
            assertEquals("message:8",events.poll(5,TimeUnit.SECONDS));
            assertEquals("idle:2",events.poll(5,TimeUnit.SECONDS));
            assertTrue(handler.sendEmptyMessage(9));
            assertEquals("message:9",events.poll(5,TimeUnit.SECONDS));
            assertNull(events.poll(200,TimeUnit.MILLISECONDS));
        }finally{unblock.countDown();thread.quitSafely();thread.join(5000);}
        assertFalse(thread.isAlive());assertFalse(handler.sendEmptyMessage(10));
    }

    @Test public void orderingCancellationAndCallbackPrecedence() throws Exception {
        BlockingQueue<Integer> seen = new LinkedBlockingQueue<>();
        CountDownLatch prepared = new CountDownLatch(1), begin = new CountDownLatch(1);
        Handler[] handlers = new Handler[2];
        Thread thread = new Thread(() -> {
            Looper.prepare();
            handlers[0] = new Handler(Looper.myLooper(), m -> { seen.add(m.what); return true; });
            handlers[1] = new Handler(Looper.myLooper(), m -> { seen.add(100 + m.what); return true; });
            prepared.countDown();
            try { begin.await(); } catch (InterruptedException e) { return; }
            Looper.loop();
        });
        thread.setDaemon(true);
        thread.start();
        assertTrue(prepared.await(5, TimeUnit.SECONDS));
        Handler h = handlers[0], other = handlers[1];
        try {
            Object a = new Object(), b = new Object();
            long at = SystemClock.uptimeMillis() + 50;
            h.sendMessageAtTime(h.obtainMessage(8, a), at);
            h.sendMessageAtTime(h.obtainMessage(8, b), at);
            other.sendMessageAtTime(other.obtainMessage(8, a), at);
            h.removeMessages(8, a);
            assertFalse(h.hasMessages(8, a));
            assertTrue(h.hasMessages(8, b));
            assertTrue(other.hasMessages(8, a));
            h.postAtFrontOfQueue(() -> seen.add(1));
            h.postAtFrontOfQueue(() -> seen.add(2));
            Message m = h.obtainMessage(9, 3, 4, a);
            assertSame(h, m.getTarget());
            m.getData().putString("key", "value");
            Message copy = Message.obtain(m);
            assertEquals("value", copy.getData().getString("key"));
            copy.getData().putString("key", "different");
            assertEquals("value", m.getData().getString("key"));
            h.sendMessageAtTime(m, at);
            try { h.sendMessage(m); fail("duplicate enqueue"); } catch (IllegalStateException expected) {}
            begin.countDown();
            for (int expected : new int[]{2,1,8,108,9})
                assertEquals(Integer.valueOf(expected), seen.poll(5, TimeUnit.SECONDS));
        } finally {
            begin.countDown();
            h.getLooper().quit();
            thread.join(5000);
        }
        assertFalse(thread.isAlive());
        assertFalse(h.sendEmptyMessage(10));
    }
}
