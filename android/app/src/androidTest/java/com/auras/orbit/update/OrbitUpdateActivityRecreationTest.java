package com.auras.orbit.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.ui.OrbitShellActivity;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Manual OS interaction fixture. Restricted to the disposable debug application. */
@RunWith(AndroidJUnit4.class)
public final class OrbitUpdateActivityRecreationTest {
    @Test public void exerciseRealInstaller() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.meta", context.getPackageName());
        String digest = InstrumentationRegistry.getArguments().getString("digest");
        long size = Long.parseLong(InstrumentationRegistry.getArguments().getString("size", "0"));
        boolean interrupt = "interrupt".equals(InstrumentationRegistry.getArguments().getString("mode"));
        boolean slow = "slow".equals(InstrumentationRegistry.getArguments().getString("mode"));
        assertNotNull(digest);
        assertTrue(size > 0);
        Intent intent = new Intent(context, OrbitShellActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
        // The shell attaches its normal foreground update listener on resume.
        // The installed disposable target may already be .35. Keep the fixture's
        // pending target above it so reconciliation cannot finish before commit.
        long targetVersion = context.getPackageManager().getPackageInfo(
                context.getPackageName(), 0).getLongVersionCode() + 1;
        assertTrue(OrbitUpdateState.begin(context, targetVersion, "fixture"));
        OrbitAppUpdater.Update update = new OrbitAppUpdater.Update("1.0.0.35", "v1.0.0.35",
                targetVersion, "", "fixture.apk", "", digest, size, "local-fixture");
        java.util.concurrent.atomic.AtomicBoolean recreated = new java.util.concurrent.atomic.AtomicBoolean();
        android.app.Application.ActivityLifecycleCallbacks callbacks = new android.app.Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, android.os.Bundle b) {
                if (a != activity && a.getClass() == activity.getClass()) {
                    recreated.set(true);
                    Log.i("OrbitRecreationFixture", "replacement activity created");
                }
            }
            public void onActivityStarted(Activity a) {}
            public void onActivityResumed(Activity a) {}
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a, android.os.Bundle b) {}
            public void onActivityDestroyed(Activity a) {}
        };
        android.app.Application app = (android.app.Application) context.getApplicationContext();
        app.registerActivityLifecycleCallbacks(callbacks);
        Thread worker = new Thread(() -> {
            Exception failure = null;
            try {
                HttpURLConnection connection = new HttpURLConnection(new URL("https://github.com/fixture")) {
                    @Override public void connect() {}
                    @Override public void disconnect() {}
                    @Override public boolean usingProxy() { return false; }
                    @Override public int getResponseCode() { return 200; }
                    @Override public String getHeaderField(String name) {
                        return "Content-Length".equalsIgnoreCase(name) ? Long.toString(size) : null;
                    }
                    @Override public InputStream getInputStream() throws IOException {
                        ParcelFileDescriptor fd = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                                .executeShellCommand("cat /data/local/tmp/orbit-updater-target.apk");
                        InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(fd);
                        if (interrupt) return new FilterInputStream(stream) {
                            private long received;
                            @Override public int read(byte[] b, int off, int len) throws IOException {
                                if (received >= 1048576) throw new IOException("Fixture transport interrupted");
                                int n = super.read(b, off, len);
                                if (n > 0) received += n;
                                return n;
                            }
                        };
                        if (!slow) return stream;
                        return new FilterInputStream(stream) {
                            @Override public int read(byte[] b, int off, int len) throws IOException {
                                SystemClock.sleep(60);
                                return super.read(b, off, Math.min(len, 4096));
                            }
                        };
                    }
                };
                OrbitAppUpdater.installFromConnection(context, update, OrbitAppUpdater.Digest.parse(digest),
                        connection, (n, total) -> OrbitUpdateState.progress(context, (int)(100*n/total)));
            } catch (Exception e) { failure = e; Log.e("OrbitUpdaterFixture", "worker failed", e); }
            finally { OrbitUpdateState.workerFinished(context, failure); }
        }, "orbit-updater-fixture");
        worker.start();
        SharedPreferences prefs = context.getSharedPreferences("orbit_app_update", Context.MODE_PRIVATE);
        boolean requested = false;
        long end = SystemClock.elapsedRealtime() + 180000;
        while (SystemClock.elapsedRealtime() < end) {
            String phase = prefs.getString("phase", "");
            if (!requested && ("committing".equals(phase) || "confirmation".equals(phase))) {
                requested = true;
                InstrumentationRegistry.getInstrumentation().runOnMainSync(activity::recreate);
                Log.i("OrbitRecreationFixture", "recreation requested during " + phase);
            }
            if ("failed".equals(phase) || "success".equals(phase)) {
                long deadline = SystemClock.elapsedRealtime() + 10000;
                while (!recreated.get() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
                app.unregisterActivityLifecycleCallbacks(callbacks);
                assertTrue("activity recreation requested during installer commit", requested);
                assertTrue("replacement activity created", recreated.get());
                Log.i("OrbitUpdaterFixture", "terminal=" + phase);

                return;
            }
            SystemClock.sleep(5);
        }
        fail("Installer did not reach terminal state within 180 seconds");
    }
}



