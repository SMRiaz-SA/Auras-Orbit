package com.auras.orbit.update;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.net.*;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Run only on a disposable AVD with a host-managed data reservation. */
@RunWith(AndroidJUnit4.class)
public final class OrbitUpdateStorageExhaustionTest {
    @Test public void insufficientStorageDoesNotCommit() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.meta", target.getPackageName());
        assertEquals("true", InstrumentationRegistry.getArguments().getString("storageReservation"));
        long available = target.getFilesDir().getUsableSpace();
        assertTrue("reservation must leave less than 128 MiB", available < 128L * 1024 * 1024);
        String name = "orbit_storage_fixture_" + UUID.randomUUID();
        SharedPreferences prefs = target.getSharedPreferences(name, Context.MODE_PRIVATE);
        Context fixture = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String key, int mode) {
                if (!"orbit_app_update".equals(key)) throw new AssertionError(key);
                return prefs;
            }
        };
        long size = 256L * 1024 * 1024;
        HttpURLConnection connection = new HttpURLConnection(new URL("https://github.com/fixture")) {
            @Override public int getResponseCode() { return 200; }
            @Override public String getHeaderField(String key) {
                return "Content-Length".equalsIgnoreCase(key) ? Long.toString(size) : null;
            }
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    long count;
                    @Override public int read() throws IOException {
                        if (count++ >= 1024 * 1024) throw new IOException("Fixture safety limit reached");
                        return 0;
                    }
                    @Override public int read(byte[] b, int off, int len) throws IOException {
                        if (count >= 1024 * 1024) throw new IOException("Fixture safety limit reached");
                        int n = (int)Math.min(len, 1024 * 1024 - count);
                        java.util.Arrays.fill(b, off, off + n, (byte)0);
                        count += n;
                        return n;
                    }
                };
            }
            @Override public void disconnect() { }
            @Override public boolean usingProxy() { return false; }
            @Override public void connect() { }
        };
        String digest = "sha256:" + new String(new char[64]).replace('\0', '0');
        OrbitAppUpdater.Update update = new OrbitAppUpdater.Update("fixture", "fixture", 100000035L,
                "", "fixture.apk", "", digest, size, "");
        Exception failure = null;
        try {
            assertTrue(OrbitUpdateState.begin(fixture, 100000035L, "fixture"));
            try {
                OrbitAppUpdater.installFromConnection(fixture, update, OrbitAppUpdater.Digest.parse(digest),
                        connection, null);
                fail("Insufficient storage must prevent commit");
            } catch (Exception expected) { failure = expected; }
            String description = android.util.Log.getStackTraceString(failure).toLowerCase(java.util.Locale.ROOT);
            assertTrue("Expected a storage failure, got " + description,
                    description.contains("not enough space") || description.contains("no space") || description.contains("enospc")
                            || description.contains("allocate") || description.contains("insufficient storage"));
            OrbitUpdateState.workerFinished(fixture, failure);
            assertEquals("failed", prefs.getString("phase", ""));
            int session = prefs.getInt("session", -1);
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (session >= 0 && target.getPackageManager().getPackageInstaller().getSessionInfo(session) != null
                    && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
            if (session >= 0) assertNull(target.getPackageManager().getPackageInstaller().getSessionInfo(session));
        } finally {
            OrbitUpdateState.workerFinished(fixture, new IOException("fixture cleanup"));
            OrbitUpdateState.reconcile(fixture);
            target.deleteSharedPreferences(name);
        }
    }
}

