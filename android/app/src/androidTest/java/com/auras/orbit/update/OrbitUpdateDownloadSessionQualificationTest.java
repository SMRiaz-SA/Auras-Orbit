package com.auras.orbit.update;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Exercises actual uncommitted installer sessions with a controlled transport. */
@RunWith(AndroidJUnit4.class)
public final class OrbitUpdateDownloadSessionQualificationTest {
    @Test public void failedDownloadsAbandonRealSessions() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue("disposable package required", "com.auras.orbit.meta".equals(target.getPackageName())
                || "com.auras.orbit.metabench".equals(target.getPackageName()));
        long installed = target.getPackageManager().getPackageInfo(target.getPackageName(), 0).getLongVersionCode();
        String name = "orbit_update_transport_" + UUID.randomUUID();
        SharedPreferences prefs = target.getSharedPreferences(name, Context.MODE_PRIVATE);
        Context fixture = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String key, int mode) {
                if (!"orbit_app_update".equals(key)) throw new AssertionError("Unexpected preferences");
                return prefs;
            }
        };
        byte[] data = {1, 2, 3, 4};
        StringBuilder encoded = new StringBuilder("sha256:");
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data))
            encoded.append(String.format(Locale.ROOT, "%02x", b & 255));
        OrbitAppUpdater.Digest digest = OrbitAppUpdater.Digest.parse(encoded.toString());
        try {
            for (int mode = 0; mode < 3; mode++) {
                assertTrue(OrbitUpdateState.begin(fixture, installed + 1, "fixture"));
                final int fault = mode;
                AtomicBoolean disconnected = new AtomicBoolean();
                HttpURLConnection connection = new HttpURLConnection(new URL("https://github.com/")) {
                    @Override public int getResponseCode() { return 200; }
                    @Override public String getHeaderField(String key) {
                        return "Content-Length".equalsIgnoreCase(key) ? "4" : null;
                    }
                    @Override public InputStream getInputStream() {
                        if (fault == 0) return new InputStream() {
                            boolean first = true;
                            @Override public int read() throws IOException { throw new IOException("interrupted"); }
                            @Override public int read(byte[] b, int off, int len) throws IOException {
                                if (!first) throw new IOException("interrupted");
                                first = false; b[off] = 1; return 1;
                            }
                        };
                        if (fault == 1) return new ByteArrayInputStream(new byte[] {1, 2});
                        return new ByteArrayInputStream(new byte[] {4, 3, 2, 1});
                    }
                    @Override public void disconnect() { disconnected.set(true); }
                    @Override public boolean usingProxy() { return false; }
                    @Override public void connect() { }
                };
                Exception failure = null;
                try {
                    OrbitAppUpdater.Update update = new OrbitAppUpdater.Update("fixture", "fixture", installed + 1,
                            "", "fixture.apk", "https://github.com/", encoded.toString(), 4, "");
                    OrbitAppUpdater.installFromConnection(fixture, update, digest, connection, null);
                    fail("Invalid download must not commit");
                } catch (Exception expected) {
                    if (fault == 2) assertTrue(expected instanceof java.security.DigestException);
                    else assertTrue(expected instanceof IOException);
                    failure = expected;
                } finally {
                    OrbitUpdateState.workerFinished(fixture, failure);
                }
                int session = prefs.getInt("session", -1);
                assertTrue("connection closed", disconnected.get());
                assertTrue("real session created", session >= 0);
                long deadline = SystemClock.elapsedRealtime() + 5000;
                while (target.getPackageManager().getPackageInstaller().getSessionInfo(session) != null
                        && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25);
                assertNull("failed session abandoned",
                        target.getPackageManager().getPackageInstaller().getSessionInfo(session));
                assertEquals("failed", prefs.getString("phase", ""));
                assertEquals(installed, target.getPackageManager().getPackageInfo(
                        target.getPackageName(), 0).getLongVersionCode());
            }
        } finally {
            OrbitUpdateState.workerFinished(fixture, new IOException("fixture cleanup"));
            target.deleteSharedPreferences(name);
        }
    }
}
