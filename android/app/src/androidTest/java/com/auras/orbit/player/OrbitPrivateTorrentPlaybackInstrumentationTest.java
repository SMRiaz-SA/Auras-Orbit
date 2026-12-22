package com.auras.orbit.player;

import static org.junit.Assert.*;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Opt-in test for the private emulator-to-host fixture. No public tracker is used. */
@RunWith(AndroidJUnit4.class)
public final class OrbitPrivateTorrentPlaybackInstrumentationTest {
    @Test public void privateFixtureStreamsExpectedBytes() throws Exception {
        Assume.assumeTrue("private fixture must be explicitly enabled", "true".equals(
                InstrumentationRegistry.getArguments().getString("orbitPrivateTorrentFixture")));
        String nonce = InstrumentationRegistry.getArguments().getString("orbitPrivateTorrentNonce", "");
        assertTrue("invalid fixture identity", nonce.isEmpty() || nonce.matches("[a-z0-9]{1,32}"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        byte[] expected = new byte[65536];
        for (int i = 0; i < expected.length; i++) expected[i] = (byte) (i % 251);
        ByteArrayOutputStream pieces = new ByteArrayOutputStream();
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        for (int i = 0; i < expected.length; i += 16384) {
            sha1.update(expected, i, 16384);
            pieces.write(sha1.digest());
        }
        String tracker = "http://10.0.2.2:18764/announce";
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(("d8:announce" + tracker.length() + ":" + tracker
                + "4:infod6:lengthi65536e4:name11:fixture.mp4"
                + (nonce.isEmpty() ? "" : "5:nonce" + nonce.length() + ":" + nonce)
                + "12:piece lengthi16384e6:pieces80:")
                .getBytes(StandardCharsets.US_ASCII));
        meta.write(pieces.toByteArray());
        meta.write("7:privatei1eee".getBytes(StandardCharsets.US_ASCII));
        CountDownLatch done = new CountDownLatch(1);
        class CallbackState {
            OrbitTorrentEngine.Session session;
            String error;
            boolean closed;
        }
        CallbackState state = new CallbackState();
        File staged = null;
        try {
            staged = File.createTempFile("orbit-private-fixture-", ".torrent",
                    TorrentLibraryStore.stagedDirectory(context));
            Files.write(staged.toPath(), meta.toByteArray());
            OrbitTorrentEngine.playSourceAfterConsent(context, staged.toURI().toString(),
                    decision -> decision.onDecision(true), new OrbitTorrentEngine.PlaybackCallback() {
                        public void onReady(OrbitTorrentEngine.Session value) {
                            boolean release;
                            synchronized (state) {
                                release = state.closed;
                                if (!release) state.session = value;
                                done.countDown();
                            }
                            if (release) OrbitTorrentEngine.release(context, value);
                        }
                        public void onDenied() {
                            synchronized (state) { state.error = "consent denied"; done.countDown(); }
                        }
                        public void onError(String message) {
                            synchronized (state) { state.error = message; done.countDown(); }
                        }
                    });
            assertTrue("playback callback timed out", done.await(90, TimeUnit.SECONDS));
            OrbitTorrentEngine.Session active;
            synchronized (state) {
                assertNull(state.error);
                active = state.session;
            }
            assertNotNull(active);
            assertTrue(OrbitTorrentEngine.isTrustedStreamRequest(active.streamUri, active.requestHeaders));
            HttpURLConnection connection = (HttpURLConnection) new URL(active.streamUri).openConnection(Proxy.NO_PROXY);
            try {
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(60000);
                for (java.util.Map.Entry<String, String> h : active.requestHeaders.entrySet()) {
                    connection.setRequestProperty(h.getKey(), h.getValue());
                }
                assertEquals(200, connection.getResponseCode());
                ByteArrayOutputStream actual = new ByteArrayOutputStream();
                try (InputStream in = connection.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        assertTrue("unexpected excess bytes", actual.size() + n <= expected.length);
                        actual.write(buffer, 0, n);
                    }
                }
                assertArrayEquals(expected, actual.toByteArray());
            } finally { connection.disconnect(); }
        } finally {
            OrbitTorrentEngine.Session active;
            synchronized (state) {
                state.closed = true;
                active = state.session;
                state.session = null;
            }
            try {
                if (active != null) OrbitTorrentEngine.release(context, active);
            } finally {
                if (staged != null) staged.delete();
            }
        }
    }
}
