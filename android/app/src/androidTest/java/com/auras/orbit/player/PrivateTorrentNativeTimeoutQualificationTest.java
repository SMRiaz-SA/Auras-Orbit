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

/** Requires the local private seeder in stall mode. Exercises the real native player timeout. */
@RunWith(AndroidJUnit4.class)
public final class PrivateTorrentNativeTimeoutQualificationTest {
    @Test public void stalledPrivatePeerReachesNativeTimeout() throws Exception {
        Assume.assumeTrue("private stall fixture required", "true".equals(
                InstrumentationRegistry.getArguments().getString("orbitPrivateTorrentStall")));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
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
            PlaybackRequest.Source source = new PlaybackRequest.Source("private-stall", "Private fixture",
                    stream.streamUri, "video/mp4", stream.requestHeaders, Collections.emptyList());
            PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                    "private-stall", "private-fixture", "Private fixture", "MOVIE", "", "", "");
            PlaybackRequest request = new PlaybackRequest("private-fixture-profile", "", media,
                    new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                    Collections.singletonList(source), source.id, Collections.emptyList(),
                    Collections.emptyList(), 0L);
            Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                    OrbitPlayerActivity.class.getName(), null, false);
            long started = SystemClock.elapsedRealtime();
            try {
                context.startActivity(request.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                Activity opened = instrumentation.waitForMonitorWithTimeout(monitor, 30_000L);
                assertTrue(opened instanceof OrbitPlayerActivity);
                activity = (OrbitPlayerActivity) opened;
            } finally { instrumentation.removeMonitor(monitor); }
            OrbitPlayerActivity playerActivity = activity;
            CountDownLatch failed = new CountDownLatch(1);
            AtomicReference<String> failure = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                try {
                    java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField("player");
                    field.setAccessible(true);
                    Player player = (Player) field.get(playerActivity);
                    assertNotNull(player);
                    player.addListener(new Player.Listener() {
                        @Override public void onPlayerError(androidx.media3.common.PlaybackException e) {
                            failure.set(e.toString() + " cause=" + e.getCause());
                            failed.countDown();
                        }
                    });
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            assertTrue("native timeout within 180 seconds", failed.await(180, TimeUnit.SECONDS));
            long elapsed = SystemClock.elapsedRealtime() - started;
            assertTrue("timeout did not occur prematurely: " + elapsed, elapsed >= 110_000L);
            System.out.println("PRIVATE_NATIVE_TIMEOUT elapsedMs=" + elapsed + " error=" + failure.get());
        } finally {
            if (activity != null) {
                OrbitPlayerActivity opened = activity;
                instrumentation.runOnMainSync(opened::finish);
            }
            if (session.get() != null) OrbitTorrentEngine.release(context, session.get());
            staged.delete();
        }
    }
}
