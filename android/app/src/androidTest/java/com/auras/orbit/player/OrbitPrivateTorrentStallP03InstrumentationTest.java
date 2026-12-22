package com.auras.orbit.player;

import static org.junit.Assert.*;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.*;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Run only with the host seeder in stall mode. Cancels an outstanding stream read. */
@RunWith(AndroidJUnit4.class)
public final class OrbitPrivateTorrentStallP03InstrumentationTest {
    @Test public void stalledPeerReadCanBeCancelled() throws Exception {
        Assume.assumeTrue("stall fixture must be explicitly enabled", "true".equals(
                InstrumentationRegistry.getArguments().getString("orbitPrivateTorrentStall")));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        byte[] data = new byte[65536];
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 251);
        MessageDigest hash = MessageDigest.getInstance("SHA-1");
        ByteArrayOutputStream pieces = new ByteArrayOutputStream();
        for (int i = 0; i < data.length; i += 16384) {
            hash.update(data, i, 16384);
            pieces.write(hash.digest());
        }
        String tracker = "http://10.0.2.2:18764/announce";
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(("d8:announce" + tracker.length() + ":" + tracker
                + "4:infod6:lengthi65536e4:name11:fixture.mp412:piece lengthi16384e6:pieces80:")
                .getBytes(StandardCharsets.US_ASCII));
        meta.write(pieces.toByteArray());
        meta.write("7:privatei1eee".getBytes(StandardCharsets.US_ASCII));
        File staged = File.createTempFile("orbit-private-stall-", ".torrent",
                TorrentLibraryStore.stagedDirectory(context));
        CountDownLatch ready = new CountDownLatch(1);
        class State {
            OrbitTorrentEngine.Session session;
            String error;
            boolean closed;
        }
        State state = new State();
        ExecutorService reader = Executors.newSingleThreadExecutor();
        HttpURLConnection connection = null;
        try {
            Files.write(staged.toPath(), meta.toByteArray());
            OrbitTorrentEngine.playSourceAfterConsent(context, staged.toURI().toString(),
                    decision -> decision.onDecision(true), new OrbitTorrentEngine.PlaybackCallback() {
                        public void onReady(OrbitTorrentEngine.Session session) {
                            synchronized (state) {
                                if (state.closed) OrbitTorrentEngine.release(context, session);
                                else state.session = session;
                                ready.countDown();
                            }
                        }
                        public void onDenied() { onError("consent denied"); }
                        public void onError(String message) {
                            synchronized (state) { state.error = message; ready.countDown(); }
                        }
                    });
            assertTrue("session timed out", ready.await(90, TimeUnit.SECONDS));
            OrbitTorrentEngine.Session session;
            synchronized (state) {
                assertNull(state.error);
                session = state.session;
            }
            assertNotNull(session);
            assertTrue(OrbitTorrentEngine.isTrustedStreamRequest(session.streamUri, session.requestHeaders));
            connection = (HttpURLConnection) new URL(session.streamUri).openConnection(Proxy.NO_PROXY);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(15000);
            for (java.util.Map.Entry<String, String> header : session.requestHeaders.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            HttpURLConnection active = connection;
            Future<Integer> firstByte = reader.submit(() -> {
                try (java.io.InputStream stream = active.getInputStream()) { return stream.read(); }
            });
            try {
                firstByte.get(5, TimeUnit.SECONDS);
                fail("stalled fixture unexpectedly returned data");
            } catch (TimeoutException expected) {
                // The peer is withholding payload.
            }
            connection.disconnect();
            OrbitTorrentEngine.release(context, session);
            synchronized (state) { state.session = null; }
            try {
                firstByte.get(20, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                // Disconnect may interrupt the read with an I/O exception.
            }
        } finally {
            if (connection != null) connection.disconnect();
            synchronized (state) {
                state.closed = true;
                if (state.session != null) OrbitTorrentEngine.release(context, state.session);
            }
            reader.shutdownNow();
            staged.delete();
        }
    }
}
