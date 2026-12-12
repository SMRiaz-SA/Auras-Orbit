package android.webkit;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class CookieManagerCallbackTest {
    @Test public void callbacksReturnToCallerLooperAndSyncReadsObserveQueuedWrites() throws Exception {
        CookieManager manager = CookieManager.getInstance();
        var previousSet = CookieManager.getSetCookieHandler();
        var previousGet = CookieManager.getGetCookieHandler();
        var previousRemove = CookieManager.getRemoveSessionCookiesHandler();
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        BlockingQueue<Boolean> seen = new LinkedBlockingQueue<>();
        BlockingQueue<Boolean> owner = new LinkedBlockingQueue<>();
        java.util.concurrent.atomic.AtomicReference<String> value = new java.util.concurrent.atomic.AtomicReference<>();
        Handler caller = new Handler(Looper.getMainLooper());
        try {
            CookieManager.setSetCookieHandler((url, data) -> {
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("deadline"); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                value.set(data); calls.incrementAndGet(); return true;
            });
            CookieManager.setGetCookieHandler(url -> value.get());
            CookieManager.setRemoveSessionCookiesHandler(() -> { value.set(null); return true; });
            CountDownLatch returned = new CountDownLatch(1);
            caller.post(() -> {
                manager.setCookie("https://fixture.invalid/", "key=value", result -> {
                    owner.add(Looper.myLooper() == caller.getLooper()); seen.add(result);
                });
                returned.countDown();
            });
            assertTrue("Async API blocked caller", returned.await(2, TimeUnit.SECONDS));
            assertNull(seen.poll(100, TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals(Boolean.TRUE, seen.poll(5, TimeUnit.SECONDS));
            assertEquals(Boolean.TRUE, owner.poll(5, TimeUnit.SECONDS));
            assertEquals("key=value", manager.getCookie("https://fixture.invalid/"));
            assertEquals(1, calls.get());
            caller.post(() -> manager.removeSessionCookies(result -> {
                owner.add(Looper.myLooper() == caller.getLooper()); seen.add(result);
            }));
            assertEquals(Boolean.TRUE, seen.poll(5, TimeUnit.SECONDS));
            assertEquals(Boolean.TRUE, owner.poll(5, TimeUnit.SECONDS));
            manager.flush();
            assertNull(manager.getCookie("https://fixture.invalid/"));
            assertNull(seen.poll(100, TimeUnit.MILLISECONDS));
        } finally {
            release.countDown();
            manager.flush();
            CookieManager.setSetCookieHandler(previousSet);
            CookieManager.setGetCookieHandler(previousGet);
            CookieManager.setRemoveSessionCookiesHandler(previousRemove);
        }
    }
}
