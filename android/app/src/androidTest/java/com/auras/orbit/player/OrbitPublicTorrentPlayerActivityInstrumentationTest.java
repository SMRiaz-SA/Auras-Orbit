package com.auras.orbit.player;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;
import androidx.media3.common.Player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;

/** End-to-end TV player qualification for the supplied public BTIH magnet. */
@RunWith(AndroidJUnit4.class)
public final class OrbitPublicTorrentPlayerActivityInstrumentationTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:508749B5B6794FB5C38FF7DE55EA903B359709D9"
            + "&dn=Viewpoint+%282026%29+%5B720p%5D+%5BYTS.GG%5D"
            + "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.dler.org%3A6969%2Fannounce"
            + "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce"
            + "&tr=https%3A%2F%2Ftracker.moeblog.cn%3A443%2Fannounce"
            + "&dk=x4AQT0wRfajRvFg4turj9Ey17wdPQFDaFEC9cKgeL1tPwuk0"
            + "&tr=https%3A%2F%2Ftracker.zhuqiy.com%3A443%2Fannounce";

    @Test public void suppliedMagnetReachesReadyPlayingStateInOrbitPlayer() throws Exception {
        int userId = android.os.Process.myUserHandle().hashCode();
        assertTrue("live torrent qualification must run in a disposable Android user", userId != 0);
        assertEquals("explicit disposable Android user ID required", String.valueOf(userId),
                InstrumentationRegistry.getArguments().getString("disposableUserId", ""));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean priorConsent = TorrentPlaybackPreferences.isEnabled(context);
        assertTrue("could not authorize disposable P2P test", TorrentPlaybackPreferences.setEnabled(context, true));
        CountDownLatch renderedFirstFrame = new CountDownLatch(1);
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch progress = new CountDownLatch(1);
        CountDownLatch seekProgress = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicBoolean captureSeekProgress = new AtomicBoolean();
        AtomicReference<OrbitPlayerActivity.StopReason> stopReason = new AtomicReference<>();
        AtomicReference<OrbitPlayerActivity.PlaybackSnapshot> playing = new AtomicReference<>();
        AtomicReference<OrbitPlayerActivity.PlaybackSnapshot> latestProgress = new AtomicReference<>();
        AtomicReference<OrbitPlayerActivity.PlaybackSnapshot> afterSeek = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(new OrbitPlayerActivity.PlaybackObserver() {
            public void onPlaybackReady(OrbitPlayerActivity.PlaybackSnapshot snapshot) { ready.countDown(); }
            public void onPlaybackStarted(OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                playing.set(snapshot);
                started.countDown();
            }
            public void onPlaybackProgress(OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                if (snapshot.isPlaying) {
                    playing.set(snapshot);
                    latestProgress.set(snapshot);
                    started.countDown();
                    progress.countDown();
                }
                if (captureSeekProgress.get()) {
                    afterSeek.set(snapshot);
                    seekProgress.countDown();
                }
            }
            public void onPlaybackError(OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                failure.set("player reported playback error for " + snapshot.title);
                ready.countDown();
                started.countDown();
            }
            public void onPlaybackStopped(OrbitPlayerActivity.PlaybackSnapshot snapshot,
                    OrbitPlayerActivity.StopReason reason) {
                stopReason.set(reason);
                stopped.countDown();
            }
        });
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        OrbitPlayerActivity activity = null;
        boolean launched = false;
        boolean stopObserved = false;
        try {
            PlaybackRequest.Source source = new PlaybackRequest.Source("supplied-magnet", "720p",
                    MAGNET, "", Collections.emptyMap(), Collections.emptyList());
            PlaybackRequest request = new PlaybackRequest("OrbitQA", observerKey,
                    new PlaybackRequest.MediaMetadata("508749b5b6794fb5c38ff7de55ea903b359709d9",
                            "torrent", "Viewpoint", "MOVIE", "2026", "", ""),
                    PlaybackRequest.EpisodeMetadata.EMPTY, Collections.singletonList(source),
                    source.id, Collections.emptyList(), Collections.emptyList());
            Intent intent = OrbitPlayerActivity.createPlaybackIntent(context, request)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            launched = true;
            Activity opened = instrumentation.waitForMonitorWithTimeout(monitor, 15_000L);
            assertTrue("player activity did not launch", opened instanceof OrbitPlayerActivity);
            activity = (OrbitPlayerActivity) opened;
            OrbitPlayerActivity activeActivity = activity;
            instrumentation.runOnMainSync(() -> {
                Player activePlayer = (Player) field(activeActivity, "player");
                assertNotNull("player instance was not created", activePlayer);
                activePlayer.addListener(new Player.Listener() {
                    @Override public void onRenderedFirstFrame() {
                        renderedFirstFrame.countDown();
                    }
                });
            });
            assertTrue("player did not report ready", ready.await(180, TimeUnit.SECONDS));
            assertTrue("Media3 did not render a decoded first frame",
                    renderedFirstFrame.await(60, TimeUnit.SECONDS));
            assertNull("player failed", failure.get());
            assertTrue("player did not begin playback", started.await(60, TimeUnit.SECONDS));
            OrbitPlayerActivity.PlaybackSnapshot snapshot = playing.get();
            assertNotNull(snapshot);
            assertEquals("Viewpoint", snapshot.title);
            assertTrue("player duration was not reported", snapshot.durationMs > 0);
            assertTrue("player did not report active playback", snapshot.isPlaying);
            assertTrue("player did not publish an active progress snapshot",
                    progress.await(10, TimeUnit.SECONDS));

            OrbitPlayerActivity.PlaybackSnapshot beforeSeek = latestProgress.get();
            assertNotNull("active progress snapshot was missing", beforeSeek);
            long requestedPositionMs = beforeSeek.positionMs + 10_000L;
            captureSeekProgress.set(true);
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
            assertTrue("player did not report progress after the 10 second fast-forward key",
                    seekProgress.await(3, TimeUnit.SECONDS));

            OrbitPlayerActivity.PlaybackSnapshot seekSnapshot = afterSeek.get();
            assertNotNull("post-seek progress snapshot was missing", seekSnapshot);
            long observedPositionMs = seekSnapshot.positionMs;
            long deltaMs = observedPositionMs - requestedPositionMs;
            System.out.println("VIEWPOINT_SEEK requestedMs=" + requestedPositionMs
                    + " observedMs=" + observedPositionMs + " deltaMs=" + deltaMs);
            assertTrue("10 second fast-forward seek was outside the 5 second tolerance: requestedMs="
                            + requestedPositionMs + " observedMs=" + observedPositionMs
                            + " deltaMs=" + deltaMs,
                    Math.abs(deltaMs) <= 5_000L);
        } finally {
            if (launched) {
                try { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); }
                catch (RuntimeException ignored) { }
                stopObserved = stopped.await(10, TimeUnit.SECONDS);
            }
            instrumentation.removeMonitor(monitor);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
            TorrentPlaybackPreferences.setEnabled(context, priorConsent);
        }
        assertTrue("player did not report its return to the shell", stopObserved);
        assertEquals("back must stop playback as a user exit", OrbitPlayerActivity.StopReason.USER_EXIT,
                stopReason.get());
    }

    private static Object field(Object object, String name) {
        try {
            java.lang.reflect.Field field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (Exception failure) {
            throw new AssertionError(name, failure);
        }
    }
}
