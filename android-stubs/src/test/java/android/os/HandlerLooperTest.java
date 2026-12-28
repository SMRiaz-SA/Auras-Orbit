package android.os;

import org.junit.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

public class HandlerLooperTest {
    @Test public void mainQueueHasActualOwnerAndFifo() throws Exception {
        Handler h = new Handler(Looper.getMainLooper());
        BlockingQueue<Integer> seen = new LinkedBlockingQueue<>();
        AtomicBoolean owner = new AtomicBoolean();
        h.post(() -> { owner.set(Looper.myLooper() == h.getLooper() &&
                Thread.currentThread() == h.getLooper().getThread()); seen.add(1); });
        h.post(() -> seen.add(2));
        assertEquals(Integer.valueOf(1), seen.poll(5, TimeUnit.SECONDS));
        assertEquals(Integer.valueOf(2), seen.poll(5, TimeUnit.SECONDS));
        assertTrue(owner.get());
    }
    @Test public void removesAllDuplicateRunnablesAndOnlyMatchingTokens() throws Exception {
        Handler h = new Handler(Looper.getMainLooper());
        AtomicInteger calls = new AtomicInteger();
        Runnable task = calls::incrementAndGet;
        Object a = new Object(), b = new Object();
        h.postDelayed(task, a, 150); h.postDelayed(task, a, 200); h.postDelayed(task, b, 250);
        assertTrue(h.hasCallbacks(task));
        h.removeCallbacksAndMessages(a);
        CountDownLatch done = new CountDownLatch(1);
        h.postDelayed(done::countDown, 350);
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
        assertFalse(h.hasCallbacks(task));
        h.postDelayed(task, 100); h.postDelayed(task, 150); h.removeCallbacks(task);
        CountDownLatch drained = new CountDownLatch(1);
        h.postDelayed(drained::countDown, 250);
        assertTrue(drained.await(5, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
    }
    @Test public void preparedLooperExecutesOnCallerAndRejectsAfterQuit() throws Exception {
        BlockingQueue<Handler> handler = new ArrayBlockingQueue<>(1);
        AtomicBoolean correct = new AtomicBoolean();
        Thread t = new Thread(() -> {
            Looper.prepare();
            handler.add(new Handler());
            Looper.loop();
        });
        t.setDaemon(true);
        t.start();
        Handler h = handler.poll(5, TimeUnit.SECONDS);
        assertNotNull(h);
        h.post(() -> { correct.set(Looper.myLooper() == h.getLooper() &&
                Thread.currentThread() == t); h.getLooper().quitSafely(); });
        t.join(5000);
        assertFalse(t.isAlive());
        assertTrue(correct.get());
        assertFalse(h.post(() -> {}));
    }
    @Test public void messageCallbackAndUptimeScheduling() throws Exception {
        BlockingQueue<Integer> values = new LinkedBlockingQueue<>();
        Handler h = new Handler(Looper.getMainLooper(), m -> { values.add(m.what); return true; });
        Message msg = Message.obtain(); msg.what = 42;
        h.sendMessage(msg);
        assertEquals(Integer.valueOf(42), values.poll(5, TimeUnit.SECONDS));
        long start = SystemClock.uptimeMillis();
        h.postAtTime(() -> values.add((int)(SystemClock.uptimeMillis()-start)), start+100);
        assertTrue(values.poll(5, TimeUnit.SECONDS) >= 90);
    }
}
