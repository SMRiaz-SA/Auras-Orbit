package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import androidx.media3.common.Player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Measures the actual torrent HTTP read timeout independently of the player watchdog. */
@RunWith(AndroidJUnit4.class)
public final class PrivateTorrentHttpReadTimeoutQualificationTest {
    @Test public void stalledPrivatePeerReadTimesOut() throws Exception {
        Assume.assumeTrue("private stall fixture required", "true".equals(
                InstrumentationRegistry.getArguments().getString("orbitPrivateTorrentStall")));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        byte[] payload = new byte[65536];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i % 251);
        MessageDigest hash = MessageDigest.getInstance("SHA-1");
        ByteArrayOutputStream pieces = new ByteArrayOutputStream();
        for (int i = 0; i < payload.length; i += 16384) {
            hash.update(payload, i, 16384);
            pieces.write(hash.digest());
        }
        String tracker = "http://10.0.2.2:18764/announce";
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(("d8:announce" + tracker.length() + ":" + tracker
                + "4:infod6:lengthi65536e4:name11:fixture.mp412:piece lengthi16384e6:pieces80:")
                .getBytes(StandardCharsets.US_ASCII));
        meta.write(pieces.toByteArray());
        meta.write("7:privatei1eee".getBytes(StandardCharsets.US_ASCII));
        File staged = File.createTempFile("orbit-private-native-", ".torrent",
                TorrentLibraryStore.stagedDirectory(context));
        CountDownLatch ready = new CountDownLatch(1);
        AtomicReference<OrbitTorrentEngine.Session> session = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        OrbitPlayerActivity activity = null;
        try {
            Files.write(staged.toPath(), meta.toByteArray());
            OrbitTorrentEngine.playSourceAfterConsent(context, staged.toURI().toString(),
                    decision -> decision.onDecision(true), new OrbitTorrentEngine.PlaybackCallback() {
                        public void onReady(OrbitTorrentEngine.Session value) { session.set(value); ready.countDown(); }
                        public void onDenied() { onError("consent denied"); }
                        public void onError(String message) { error.set(message); ready.countDown(); }
                    });
            assertTrue("private session ready", ready.await(90, TimeUnit.SECONDS));
            assertNull(error.get(), error.get());
            OrbitTorrentEngine.Session stream = session.get();
            assertNotNull(stream);
            assertTrue(OrbitTorrentEngine.isTrustedStreamRequest(stream.streamUri, stream.requestHeaders));
            Class<?> factoryClass = Class.forName(OrbitPlayerActivity.class.getName()
                    + "$OriginBoundHttpDataSourceFactory");
            java.lang.reflect.Constructor<?> constructor = factoryClass.getDeclaredConstructor(
                    String.class, java.util.Map.class, okhttp3.Interceptor.class);
            constructor.setAccessible(true);
            androidx.media3.datasource.HttpDataSource.Factory factory =
                    (androidx.media3.datasource.HttpDataSource.Factory) constructor.newInstance(
                            stream.streamUri, stream.requestHeaders, null);
            androidx.media3.datasource.HttpDataSource data = factory.createDataSource();
            long started = SystemClock.elapsedRealtime();
            Throwable failure = null;
            try {
                data.open(new androidx.media3.datasource.DataSpec.Builder()
                        .setUri(stream.streamUri).build());
                data.read(new byte[8192], 0, 8192);
                fail("Stalled peer unexpectedly returned data");
            } catch (androidx.media3.datasource.HttpDataSource.HttpDataSourceException expected) {
                failure = expected;
            } finally {
                data.close();
            }
            long elapsed = SystemClock.elapsedRealtime() - started;
            boolean socketTimeout = false;
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof java.net.SocketTimeoutException) socketTimeout = true;
            }
            assertTrue("Expected socket read timeout: " + failure, socketTimeout);
            assertTrue("Read timeout fired prematurely: " + elapsed, elapsed >= 110_000L);
            assertTrue("Read timeout exceeded budget: " + elapsed, elapsed < 155_000L);
            System.out.println("PRIVATE_HTTP_READ_TIMEOUT elapsedMs=" + elapsed + " error=" + failure);
        } finally {
            if (session.get() != null) OrbitTorrentEngine.release(context, session.get());
            staged.delete();
        }
    }
}
