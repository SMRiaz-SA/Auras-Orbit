package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.widget.TextView;

import androidx.media3.common.Player;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.StuckPlayerException;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Exercises Orbit's actual live-source error listener and bounded same-source retry path. */
@RunWith(AndroidJUnit4.class)
public final class LiveHlsRecoveryRuntimeInstrumentationTest {
    private static final long ACTIVITY_WAIT_MS = 30_000L;
    private static final long RECOVERY_WAIT_MS = 40_000L;
    private static final long RETRY_SETTLE_MS = 1_800L;

    private Context target;
    private Context testContext;
    private LiveHlsFixtureServer fixture;
    private TestPlaybackObserver observer;
    private String observerKey;
    private OrbitPlayerActivity playerActivity;

    @Before public void startFixture() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        target = instrumentation.getTargetContext();
        testContext = instrumentation.getContext();
        fixture = new LiveHlsFixtureServer(testContext);
    }

    @After public void stopFixture() throws Exception {
        try {
            finishPlayer(playerActivity);
        } finally {
            try {
                if (observerKey != null) OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
            } finally {
                if (fixture != null) fixture.close();
            }
        }
    }

    @Test public void briefLiveHlsInterruptionRetriesSameSourceAfterTransportRestores()
            throws Exception {
        fixture.failAllSegments(true);
        playerActivity = startLivePlayer();

        await("HLS manifest request", () -> fixture.playlistRequests() > 0, RECOVERY_WAIT_MS);
        await("transient HLS segment request", () -> fixture.segmentRequests() > 0,
                RECOVERY_WAIT_MS);
        // The retry counter and runnable are main-thread owned. Observe the pending
        // task and restore the fixture in one main-loop transaction, not separate
        // reflection reads racing the one-second retry timer.
        AtomicInteger manifestsAtRestore = new AtomicInteger(-1);
        await("Orbit schedules a bounded live retry before transport restoration", () -> {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (retryAttempts(playerActivity) != 1
                        || objectField(playerActivity, "liveRetryTask") == null) return;
                assertEquals("the retry targets the same live media item", "live-fixture-item",
                        stringField(playerActivity, "liveRecoveryItemKey").split("\n", 2)[0]);
                assertEquals("the retry keeps the originally selected source", "live-hls-fixture",
                        currentSourceId(playerActivity));
                manifestsAtRestore.set(fixture.playlistRequests());
                fixture.failAllSegments(false);
            });
            return manifestsAtRestore.get() >= 0;
        }, RECOVERY_WAIT_MS);

        int manifestsBeforeRetry = manifestsAtRestore.get();

        await("same-source playlist reload after restoration",
                () -> fixture.playlistRequests() > manifestsBeforeRetry, RECOVERY_WAIT_MS);
        await("the restored HLS segment is fetched successfully",
                () -> fixture.successfulSegments() > 0, RECOVERY_WAIT_MS);
        assertEquals("the active source remains unchanged after retry", "live-hls-fixture",
                currentSourceId(playerActivity));

        await("playback starts after the same-source retry",
                () -> observer.startedCount.get() > 0, RECOVERY_WAIT_MS);
        assertFalse("the restored HLS source remains healthy after playback starts",
                booleanField(playerActivity, "lastSourceFailed"));
        long positionAtStart = currentPositionMs(playerActivity);
        await("accepted HLS media continues advancing after restore",
                () -> currentPositionMs(playerActivity) > positionAtStart + 250L, 5_000L);
        assertFalse("the restored HLS source remains healthy while media advances",
                booleanField(playerActivity, "lastSourceFailed"));

        System.out.println("LIVE_HLS_RECOVERY_RUNTIME result=transport-restore"
                + " retries=" + retryAttempts(playerActivity)
                + " playlists=" + fixture.playlistRequests()
                + " segments=" + fixture.segmentRequests()
                + " restoredSegments=" + fixture.successfulSegments()
                + " playbackStarted=" + observer.startedCount.get()
                + " finalPositionMs=" + currentPositionMs(playerActivity));
    }

    @Test public void sustainedLiveHlsInterruptionStopsAtTheConfiguredRetryLimit()
            throws Exception {
        fixture.failAllSegments(true);
        playerActivity = startLivePlayer();

        await("Orbit exhausts its bounded live recovery budget", () ->
                        retryAttempts(playerActivity) == LiveNetworkRecoveryPolicy.MAX_RETRIES
                                && booleanField(playerActivity, "lastSourceFailed"),
                RECOVERY_WAIT_MS + 20_000L);

        assertEquals("only the configured three retries are scheduled",
                LiveNetworkRecoveryPolicy.MAX_RETRIES, retryAttempts(playerActivity));
        assertEquals("exhaustion does not switch away from the only selected source",
                "live-hls-fixture", currentSourceId(playerActivity));
        assertTrue("the player reports the exhausted source", statusText(playerActivity)
                .contains("No playable links available"));
        assertTrue("exhaustion is reported to playback observers", observer.errorCount.get() > 0);

        int requestsAtExhaustion = fixture.totalRequests();
        SystemClock.sleep(RETRY_SETTLE_MS);
        assertEquals("no extra retry begins after the bounded budget is exhausted",
                requestsAtExhaustion, fixture.totalRequests());

        System.out.println("LIVE_HLS_RECOVERY_RUNTIME result=sustained-exhaustion"
                + " retries=" + retryAttempts(playerActivity)
                + " totalRequests=" + fixture.totalRequests()
                + " failedSegments=" + fixture.failedSegments()
                + " finalStatus=source-exhausted");
    }

    @Test public void finishingPlayerCancelsItsPendingLiveRetry() throws Exception {
        fixture.failAllSegments(true);
        playerActivity = startLivePlayer();

        await("Orbit schedules a live retry before player exit",
                () -> retryAttempts(playerActivity) == 1
                        && objectField(playerActivity, "liveRetryTask") != null,
                RECOVERY_WAIT_MS);
        finishPlayer(playerActivity);
        playerActivity = null;

        int requestsAfterExit = fixture.totalRequests();
        SystemClock.sleep(RETRY_SETTLE_MS);
        assertEquals("finishing cancels the retry before it reopens the stream",
                requestsAfterExit, fixture.totalRequests());

        System.out.println("LIVE_HLS_RECOVERY_RUNTIME result=exit-cancels-retry"
                + " pendingRetryCancelled=true requestsAfterExit=" + requestsAfterExit);
    }

    @Test public void slowVodManifestRemainsPlayable() throws Exception {
        fixture.vodManifestDelayMs = 5_000L;
        long begin = SystemClock.elapsedRealtime();
        playerActivity = startPlayer(false);
        await("slow but progressing VOD starts", () -> observer.startedCount.get() > 0, 30_000L);
        assertEquals("slow source remains selected", "vod-hls-fixture", currentSourceId(playerActivity));
        assertEquals("slow manifest is not retried", 1, fixture.playlistRequests());
        assertEquals(0, observer.errorCount.get());
        System.out.println("VOD_SLOW_MANIFEST_PASS elapsed_ms=" + (SystemClock.elapsedRealtime() - begin));
    }

    @Test public void permanentVodManifestErrorsAreNotRetried() throws Exception {
        verifyVodManifestFailures(new int[]{401, 403, 404, 410}, 1);
    }

    @Test public void transientVodManifestErrorsHaveTwoRetries() throws Exception {
        verifyVodManifestFailures(new int[]{500, 502, 503, 504}, 3);
    }

    @Test public void finishingVodPlayerCancelsDelayedManifest() throws Exception {
        fixture.vodManifestGate = new CountDownLatch(1);
        playerActivity = startPlayer(false);
        await("delayed manifest request arrives", () -> fixture.playlistRequests() == 1, 10_000L);
        finishPlayer(playerActivity);
        await("player is destroyed", () -> playerActivity.isDestroyed(), 10_000L);
        fixture.vodManifestGate.countDown();
        SystemClock.sleep(6_000L);
        assertEquals("no repeated manifest requests after cancellation", 1, fixture.playlistRequests());
        assertEquals("cancelled source never requests video segments", 0, fixture.segmentRequests());
        assertEquals("cancelled source never starts playback", 0, observer.startedCount.get());
        System.out.println("VOD_DELAYED_MANIFEST_CANCEL_PASS");
    }

    @Test public void pausedReadySwitchAndFinishCancelsOldSource() throws Exception {
        playerActivity = startPlayer(false);
        await("initial playback starts", () -> observer.startedCount.get() > 0, 15_000L);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> ((Player) objectField(playerActivity, "player")).pause());
        await("paused source is ready", () -> {
            AtomicReference<Boolean> ready = new AtomicReference<>(false);
            instrumentation.runOnMainSync(() -> {
                Player player = (Player) objectField(playerActivity, "player");
                ready.set(player.getPlaybackState() == Player.STATE_READY && !player.getPlayWhenReady());
            });
            return ready.get();
        }, 5_000L);
        long position = currentPositionMs(playerActivity);
        SystemClock.sleep(1_000L);
        assertEquals("paused READY position is stable", position, currentPositionMs(playerActivity));
        PlaybackRequest.Source alternate = new PlaybackRequest.Source("stalled-hls-fixture",
                "Stalled synthetic HLS", fixture.stalledPlaylistUri(), "application/x-mpegurl",
                Collections.emptyMap(), Collections.emptyList());
        instrumentation.runOnMainSync(() -> {
            try {
                java.lang.reflect.Method prepare = OrbitPlayerActivity.class.getDeclaredMethod(
                        "prepareManualSourceSelection", PlaybackRequest.Source.class);
                java.lang.reflect.Method load = OrbitPlayerActivity.class.getDeclaredMethod(
                        "loadSource", PlaybackRequest.Source.class, long.class, boolean.class);
                prepare.setAccessible(true);
                load.setAccessible(true);
                prepare.invoke(playerActivity, alternate);
                load.invoke(playerActivity, alternate, position, true);
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        });
        await("alternate source selected", () -> "stalled-hls-fixture".equals(
                currentSourceId(playerActivity)), 5_000L);
        await("alternate source begins loading", () -> fixture.stalledSegmentRequests.get() > 0,
                10_000L);
        finishPlayer(playerActivity);
        await("player destroyed", () -> playerActivity.isDestroyed(), 10_000L);
        int requests = fixture.totalRequests();
        SystemClock.sleep(2_000L);
        assertEquals("no requests after finish", requests, fixture.totalRequests());
        assertEquals("no terminal error from cancelled source", 0, observer.errorCount.get());
        System.out.println("VOD_PAUSED_READY_SWITCH_CANCEL_PASS");
    }

    @Test public void pausedVodDoesNotTriggerStuckPlayingRecovery() throws Exception {
        playerActivity = startPlayer(false);
        await("playback started", () -> observer.startedCount.get() > 0, 15_000L);
        AtomicReference<Long> pausedPosition = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Player player = (Player) objectField(playerActivity, "player");
            player.pause();
        });
        AtomicInteger stableSamples = new AtomicInteger();
        await("paused playback position stabilizes", () -> {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                Player player = (Player) objectField(playerActivity, "player");
                long position = player.getCurrentPosition();
                Long previous = pausedPosition.getAndSet(position);
                if (!player.getPlayWhenReady() && player.getPlaybackState() == Player.STATE_READY
                        && previous != null && previous == position) {
                    stableSamples.incrementAndGet();
                } else {
                    stableSamples.set(0);
                }
            });
            return stableSamples.get() >= 3;
        }, 5_000L);
        SystemClock.sleep(PlaybackRecoveryPolicy.NATIVE_PLAYING_LIMIT_MS + 5_000L);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Player player = (Player) objectField(playerActivity, "player");
            long endPosition = player.getCurrentPosition();
            System.out.println("VOD_PAUSE_STALL_GUARD positionsMs=" + pausedPosition.get() + "," + endPosition
                    + " playWhenReady=" + player.getPlayWhenReady() + " state=" + player.getPlaybackState());
            assertFalse("explicit pause persists", player.getPlayWhenReady());
            assertEquals(Player.STATE_READY, player.getPlaybackState());
            assertEquals("paused source unchanged", "vod-hls-fixture", currentSourceId(playerActivity));
            assertTrue("paused position retained", Math.abs(endPosition - pausedPosition.get()) < 250L);
            assertEquals(0, observer.errorCount.get());
            assertFalse(booleanField(playerActivity, "lastSourceFailed"));
            player.play();
        });
        await("paused media resumes", () -> currentPositionMs(playerActivity) > pausedPosition.get() + 150L, 5_000L);
        System.out.println("VOD_PAUSE_STALL_GUARD_PASS");
    }

    @Test public void activeVodStallRecoversToHealthySource() throws Exception {
        fixture.healthyStallPrefixSegments = 8;
        playerActivity = startPlayer(false, true);
        await("initial playable prefix starts", () -> observer.startedCount.get() > 0
                && currentPositionMs(playerActivity) > 100L, 15_000L);
        await("later segment stalls", () -> fixture.stalledSegmentRequests.get() > 0, 10_000L);
        AtomicReference<StuckPlayerException> nativeError = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Player player = (Player) objectField(playerActivity, "player");
            player.addListener(new Player.Listener() {
                @Override public void onPlayerError(PlaybackException error) {
                    Throwable cause = error;
                    for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
                        if (cause instanceof StuckPlayerException) {
                            nativeError.set((StuckPlayerException) cause);
                            break;
                        }
                    }
                }
            });
        });
        await("active playback enters buffering", () -> {
            AtomicReference<Integer> state = new AtomicReference<>();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    state.set(((Player) objectField(playerActivity, "player")).getPlaybackState()));
            return state.get() == Player.STATE_BUFFERING;
        }, 10_000L);
        long buffering = SystemClock.elapsedRealtime();
        await("native active-stream stall error", () -> nativeError.get() != null,
                PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS + 20_000L);
        assertEquals(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS, nativeError.get().stuckType);
        // The observer reports Started once per queued item, not once per source.
        // Prove the fallback itself is playing through the actual native player.
        await("working fallback starts", () -> {
            AtomicReference<Boolean> playing = new AtomicReference<>(false);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                Player player = (Player) objectField(playerActivity, "player");
                playing.set("vod-hls-fixture".equals(currentSourceId(playerActivity))
                        && player.isPlaying() && player.getPlaybackState() == Player.STATE_READY);
            });
            return playing.get();
        }, 15_000L);
        assertEquals("one logical item start", 1, observer.startedCount.get());
        assertEquals("vod-hls-fixture", currentSourceId(playerActivity));
        assertEquals(1, fixture.stalledSegmentRequests.get());
        System.out.println("VOD_ACTIVE_STALL_PASS elapsedMs=" + (SystemClock.elapsedRealtime() - buffering));
    }

    @Test public void nativeStuckBufferingDetectorRecoversToHealthySource() throws Exception {
        long begin = SystemClock.elapsedRealtime();
        playerActivity = startPlayer(false, true);
        await("trickling segment request", () -> fixture.stalledSegmentRequests.get() > 0, 10_000L);
        AtomicReference<StuckPlayerException> nativeError = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Player player = (Player) objectField(playerActivity, "player");
            assertNotNull(player);
            assertEquals(Player.STATE_BUFFERING, player.getPlaybackState());
            player.addListener(new Player.Listener() {
                @Override public void onPlayerError(PlaybackException error) {
                    Throwable cause = error;
                    for (int depth = 0; cause != null && depth < 16; depth++, cause = cause.getCause()) {
                        if (cause instanceof StuckPlayerException) {
                            nativeError.set((StuckPlayerException) cause);
                            break;
                        }
                    }
                }
            });
        });
        await("native no-progress buffering error", () -> nativeError.get() != null,
                PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS + 20_000L);
        StuckPlayerException stuck = nativeError.get();
        assertEquals(StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS, stuck.stuckType);
        assertEquals(PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS, stuck.timeoutMs);
        long detectedMs = SystemClock.elapsedRealtime() - begin;
        await("healthy fallback begins playback", () -> observer.startedCount.get() > 0, 15_000L);
        AtomicReference<String> activeSource = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            activeSource.set(currentSourceId(playerActivity));
            assertTrue(((java.util.Set<?>) objectField(playerActivity, "failedSourceIds"))
                    .contains("stalled-hls-fixture"));
        });
        assertEquals("vod-hls-fixture", activeSource.get());
        assertEquals("no repeated attempts at the stalled segment", 1, fixture.stalledSegmentRequests.get());
        assertTrue("native timeout must not fire prematurely",
                detectedMs >= PlaybackRecoveryPolicy.NATIVE_BUFFERING_LIMIT_MS - 1000L);
        assertTrue(fixture.successfulSegments() > 0);
        System.out.println("VOD_NATIVE_STALL_PASS detectedMs=" + detectedMs
                + " totalMs=" + (SystemClock.elapsedRealtime() - begin)
                + " nativeTimeoutMs=" + stuck.timeoutMs + " type=" + stuck.stuckType);
    }

    private void verifyVodManifestFailures(int[] statuses, int expectedRequests) throws Exception {
        for (int index = 0; index < statuses.length; index++) {
            if (index > 0) {
                finishPlayer(playerActivity);
                await("prior player destroyed", () -> playerActivity.isDestroyed(), 10_000L);
                OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
                fixture.close();
                fixture = new LiveHlsFixtureServer(testContext);
            }
            int status = statuses[index];
            fixture.vodManifestStatus = status;
            long begin = SystemClock.elapsedRealtime();
            playerActivity = startPlayer(false);
            await("VOD terminal HTTP " + status, () -> observer.errorCount.get() > 0
                    && statusText(playerActivity).contains("No playable links available"), 30_000L);
            assertEquals("request budget for HTTP " + status, expectedRequests, fixture.playlistRequests());
            SystemClock.sleep(300L);
            assertEquals("no retry after terminal HTTP " + status, expectedRequests, fixture.playlistRequests());
            assertEquals(0, observer.startedCount.get());
            System.out.println("VOD_HTTP_POLICY_PASS status=" + status + " requests="
                    + fixture.playlistRequests() + " elapsed_ms=" + (SystemClock.elapsedRealtime() - begin));
        }
    }

    private OrbitPlayerActivity startLivePlayer() throws Exception {
        return startPlayer(true);
    }

    private OrbitPlayerActivity startPlayer(boolean live) throws Exception {
        return startPlayer(live, false);
    }

    private OrbitPlayerActivity startPlayer(boolean live, boolean stalled) throws Exception {
        observer = new TestPlaybackObserver();
        observerKey = OrbitPlayerActivity.registerPlaybackObserver(observer);
        PlaybackRequest.Source source = new PlaybackRequest.Source(live ? "live-hls-fixture" : "vod-hls-fixture",
                "Synthetic HLS", live ? fixture.playlistUri() : fixture.vodPlaylistUri(),
                "application/x-mpegurl", Collections.emptyMap(), Collections.emptyList());
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                live ? "live-fixture-item" : "vod-fixture-item", "runtime-fixture",
                "Synthetic fixture", live ? "LIVE" : "MOVIE",
                "", "Test-only HLS interruption source.", "");
        java.util.List<PlaybackRequest.Source> sources = Collections.singletonList(source);
        if (stalled) {
            PlaybackRequest.Source slow = new PlaybackRequest.Source("stalled-hls-fixture",
                    "Stalled synthetic HLS", fixture.stalledPlaylistUri(),
                    "application/x-mpegurl", Collections.emptyMap(), Collections.emptyList());
            sources = java.util.Arrays.asList(slow, source);
        }
        PlaybackRequest request = new PlaybackRequest("live-recovery-fixture-profile",
                observerKey, media, new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                sources, sources.get(0).id, Collections.emptyList(),
                Collections.emptyList(), 0L);

        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        try {
            target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Activity activity = instrumentation.waitForMonitorWithTimeout(monitor,
                    ACTIVITY_WAIT_MS);
            assertNotNull("the real Orbit player opens for the live HLS fixture", activity);
            assertTrue("the launched Activity is OrbitPlayerActivity",
                    activity instanceof OrbitPlayerActivity);
            return (OrbitPlayerActivity) activity;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private static void finishPlayer(OrbitPlayerActivity player) {
        if (player == null || player.isFinishing()) return;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            if (!player.isFinishing()) player.finish();
        });
    }

    private static int retryAttempts(OrbitPlayerActivity player) {
        return intField(player, "liveNetworkRetryAttempts");
    }

    private static String currentSourceId(OrbitPlayerActivity player) {
        Object source = objectField(player, "currentSource");
        return source instanceof PlaybackRequest.Source ? ((PlaybackRequest.Source) source).id : "";
    }

    private static long currentPositionMs(OrbitPlayerActivity activity) {
        AtomicReference<Long> position = new AtomicReference<>(-1L);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Object value = objectField(activity, "player");
            if (value instanceof Player) position.set(((Player) value).getCurrentPosition());
        });
        return position.get();
    }

    private static String statusText(OrbitPlayerActivity player) {
        AtomicReference<String> text = new AtomicReference<>("");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Object value = objectField(player, "statusView");
            if (value instanceof TextView) text.set(((TextView) value).getText().toString());
        });
        return text.get();
    }

    private static int intField(Object target, String name) {
        Object value = objectField(target, name);
        return value instanceof Integer ? (Integer) value : -1;
    }

    private static boolean booleanField(Object target, String name) {
        Object value = objectField(target, name);
        return value instanceof Boolean && (Boolean) value;
    }

    private static String stringField(Object target, String name) {
        Object value = objectField(target, name);
        return value instanceof String ? (String) value : "";
    }

    private static Object objectField(Object target, String name) {
        if (target == null) return null;
        try {
            java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Expected player fixture field " + name, error);
        }
    }

    private static void await(String description, Condition condition, long timeoutMs)
            throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            if (condition.isTrue()) return;
            SystemClock.sleep(50L);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Timed out waiting for " + description);
    }

    private interface Condition { boolean isTrue() throws Exception; }

    private static final class TestPlaybackObserver implements OrbitPlayerActivity.PlaybackObserver {
        final AtomicInteger readyCount = new AtomicInteger();
        final AtomicInteger startedCount = new AtomicInteger();
        final AtomicInteger errorCount = new AtomicInteger();

        @Override public void onPlaybackReady(OrbitPlayerActivity.PlaybackSnapshot snapshot) {
            readyCount.incrementAndGet();
        }
        @Override public void onPlaybackStarted(OrbitPlayerActivity.PlaybackSnapshot snapshot) {
            startedCount.incrementAndGet();
        }
        @Override public void onPlaybackProgress(OrbitPlayerActivity.PlaybackSnapshot snapshot) { }
        @Override public void onPlaybackError(OrbitPlayerActivity.PlaybackSnapshot snapshot) {
            errorCount.incrementAndGet();
        }
        @Override public void onPlaybackStopped(OrbitPlayerActivity.PlaybackSnapshot snapshot,
                OrbitPlayerActivity.StopReason reason) { }
    }

    /** Local EVENT playlist server backed by Media3's test-only CMAF/fMP4 HLS corpus. */
    private static final class LiveHlsFixtureServer implements Closeable {
        private static final byte[] PLAYLIST = ("#EXTM3U\n"
                + "#EXT-X-VERSION:6\n"
                + "#EXT-X-PLAYLIST-TYPE:EVENT\n"
                + "#EXT-X-TARGETDURATION:1\n"
                + "#EXT-X-MEDIA-SEQUENCE:0\n"
                + "#EXT-X-MAP:URI=\"init.mp4\"\n"
                + "#EXTINF:0.266666,\nsegment-1.m4s\n"
                + "#EXTINF:0.233334,\nsegment-2.m4s\n"
                + "#EXTINF:0.266666,\nsegment-3.m4s\n"
                + "#EXTINF:0.233334,\nsegment-4.m4s\n"
                + "#EXTINF:0.266666,\nsegment-5.m4s\n"
                + "#EXTINF:0.233334,\nsegment-6.m4s\n"
                + "#EXTINF:0.266666,\nsegment-7.m4s\n"
                + "#EXTINF:0.233334,\nsegment-8.m4s\n"
                + "#EXTINF:0.266666,\nsegment-9.m4s\n"
                + "#EXTINF:0.233334,\nsegment-10.m4s\n"
                + "#EXTINF:0.266666,\nsegment-11.m4s\n"
                + "#EXTINF:0.233334,\nsegment-12.m4s\n").getBytes(StandardCharsets.UTF_8);

        private final ServerSocket serverSocket;
        private final byte[] initializationSegment;
        private final byte[][] mediaSegments = new byte[12][];
        private final AtomicInteger playlistRequests = new AtomicInteger();
        private final AtomicInteger initializationRequests = new AtomicInteger();
        private final AtomicInteger segmentRequests = new AtomicInteger();
        private final AtomicInteger successfulSegments = new AtomicInteger();
        private final AtomicInteger failedSegments = new AtomicInteger();
        private final AtomicInteger stalledSegmentRequests = new AtomicInteger();
        private final Object clientLock = new Object();
        private final ConcurrentHashMap<Thread, Socket> clients = new ConcurrentHashMap<>();
        private final Thread acceptThread;
        private volatile boolean failSegments;
        private volatile boolean closed;
        private volatile int vodManifestStatus = 200;
        private volatile long vodManifestDelayMs;
        private volatile CountDownLatch vodManifestGate;
        private volatile int healthyStallPrefixSegments;

        LiveHlsFixtureServer(Context testContext) throws Exception {
            initializationSegment = readAsset(testContext, "video_init.mp4");
            if (initializationSegment.length == 0) {
                throw new IOException("CMAF initialization segment is empty.");
            }
            for (int index = 0; index < mediaSegments.length; index++) {
                mediaSegments[index] = readAsset(testContext, "video_" + (index + 1) + ".m4s");
                if (mediaSegments[index].length == 0) {
                    throw new IOException("CMAF media segment " + (index + 1) + " is empty.");
                }
            }
            serverSocket = new ServerSocket(0, 16,
                    InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            serverSocket.setReuseAddress(false);
            acceptThread = new Thread(this::acceptLoop, "orbit-live-hls-fixture");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        String playlistUri() { return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/live.m3u8"; }
        String vodPlaylistUri() { return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/vod.m3u8"; }
        String stalledPlaylistUri() { return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/stalled/vod.m3u8"; }
        int playlistRequests() { return playlistRequests.get(); }
        int segmentRequests() { return segmentRequests.get(); }
        int successfulSegments() { return successfulSegments.get(); }
        int failedSegments() { return failedSegments.get(); }
        int totalRequests() {
            return playlistRequests.get() + initializationRequests.get() + segmentRequests.get();
        }
        void failAllSegments(boolean fail) { failSegments = fail; }

        private void acceptLoop() {
            while (!closed) {
                try {
                    Socket socket = serverSocket.accept();
                    synchronized (clientLock) {
                        if (closed) {
                            socket.close();
                            return;
                        }
                        Thread thread = new Thread(() -> {
                            try {
                                serve(socket);
                            } finally {
                                clients.remove(Thread.currentThread());
                            }
                        }, "orbit-live-hls-client");
                        thread.setDaemon(true);
                        clients.put(thread, socket);
                        thread.start();
                    }
                } catch (SocketException closedSocket) {
                    if (!closed) System.out.println("LIVE_HLS_FIXTURE_ACCEPT_ERROR type=socket");
                    return;
                } catch (IOException failure) {
                    if (!closed) System.out.println("LIVE_HLS_FIXTURE_ACCEPT_ERROR type=io");
                }
            }
        }

        private void serve(Socket socket) {
            try (Socket client = socket) {
                client.setSoTimeout(8_000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                        client.getInputStream(), StandardCharsets.ISO_8859_1));
                String requestLine = reader.readLine();
                if (requestLine == null) return;
                String[] parts = requestLine.split(" ", 3);
                String path = parts.length > 1 ? parts[1] : "";
                String header;
                while ((header = reader.readLine()) != null && !header.isEmpty()) { }
                if (path.startsWith("/stalled/")) {
                    String relative = path.substring("/stalled".length());
                    if ("/vod.m3u8".equals(relative)) {
                        writeResponse(client.getOutputStream(), 200, "application/vnd.apple.mpegurl",
                                (new String(PLAYLIST, StandardCharsets.UTF_8) + "#EXT-X-ENDLIST\n")
                                        .getBytes(StandardCharsets.UTF_8));
                    } else if ("/init.mp4".equals(relative)) {
                        writeResponse(client.getOutputStream(), 200, "video/mp4", initializationSegment);
                    } else {
                        int index = segmentIndex(relative);
                        if (index < 0) {
                            writeResponse(client.getOutputStream(), 404, "text/plain", new byte[0]);
                        } else if (index < healthyStallPrefixSegments) {
                            writeResponse(client.getOutputStream(), 200, "video/iso.segment", mediaSegments[index]);
                        } else {
                            stalledSegmentRequests.incrementAndGet();
                            trickleSegment(client.getOutputStream(), mediaSegments[index]);
                        }
                    }
                    return;
                }
                if ("/vod.m3u8".equals(path)) {
                    playlistRequests.incrementAndGet();
                    CountDownLatch gate = vodManifestGate;
                    if (gate != null) {
                        try {
                            if (!gate.await(30, TimeUnit.SECONDS)) return;
                        } catch (InterruptedException cancelled) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    if (vodManifestDelayMs > 0) {
                        try { Thread.sleep(vodManifestDelayMs); }
                        catch (InterruptedException cancelled) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    if (closed) return;
                    int status = vodManifestStatus;
                    byte[] body = status == 200
                            ? (new String(PLAYLIST, StandardCharsets.UTF_8) + "#EXT-X-ENDLIST\n")
                                    .getBytes(StandardCharsets.UTF_8)
                            : new byte[0];
                    writeResponse(client.getOutputStream(), status, "application/vnd.apple.mpegurl", body);
                    return;
                }
                if ("/live.m3u8".equals(path)) {
                    playlistRequests.incrementAndGet();
                    writeResponse(client.getOutputStream(), 200,
                            "application/vnd.apple.mpegurl", PLAYLIST);
                    return;
                }
                if ("/init.mp4".equals(path)) {
                    initializationRequests.incrementAndGet();
                    writeResponse(client.getOutputStream(), 200, "video/mp4",
                            initializationSegment);
                    return;
                }
                int segmentIndex = segmentIndex(path);
                if (segmentIndex >= 0) {
                    segmentRequests.incrementAndGet();
                    if (failSegments) {
                        failedSegments.incrementAndGet();
                        writeResponse(client.getOutputStream(), 503, "text/plain",
                                new byte[0]);
                    } else {
                        successfulSegments.incrementAndGet();
                        writeResponse(client.getOutputStream(), 200, "video/iso.segment",
                                mediaSegments[segmentIndex]);
                    }
                    return;
                }
                writeResponse(client.getOutputStream(), 404, "text/plain", new byte[0]);
            } catch (SocketException closedSocket) {
                // Closing the fixture while a player load is in flight is an expected test teardown.
            } catch (IOException failure) {
                if (!closed) System.out.println("LIVE_HLS_FIXTURE_RESPONSE_ERROR type=io");
            }
        }

        // Keep the HTTP connection alive while delivering too little valid media to decode
        // any sample. The engine, rather than the socket read deadline, must end buffering.
        private void trickleSegment(OutputStream output, byte[] body) throws IOException {
            String headers = "HTTP/1.1 200 OK\r\nContent-Type: video/iso.segment\r\n"
                    + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
            output.write(headers.getBytes(StandardCharsets.ISO_8859_1));
            output.flush();
            for (int index = 0; !closed && index < body.length; index++) {
                output.write(body[index]);
                output.flush();
                try { Thread.sleep(1_500L); }
                catch (InterruptedException cancelled) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }

        private static void writeResponse(OutputStream output, int status, String contentType,
                byte[] body) throws IOException {
            String reason = status == 200 ? "OK" : "Fixture Error";
            String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            output.write(headers.getBytes(StandardCharsets.ISO_8859_1));
            if (body.length > 0) output.write(body);
            output.flush();
        }

        private static int segmentIndex(String path) {
            if (!path.startsWith("/segment-") || !path.endsWith(".m4s")) return -1;
            try {
                int number = Integer.parseInt(path.substring("/segment-".length(),
                        path.length() - ".m4s".length()));
                return number >= 1 && number <= 12 ? number - 1 : -1;
            } catch (NumberFormatException invalidIndex) {
                return -1;
            }
        }

        @Override public void close() throws IOException {
            synchronized (clientLock) {
                closed = true;
            }
            CountDownLatch gate = vodManifestGate;
            if (gate != null) gate.countDown();
            serverSocket.close();
            try {
                acceptThread.join(TimeUnit.SECONDS.toMillis(2));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            for (java.util.Map.Entry<Thread, Socket> client : clients.entrySet()) {
                try { client.getValue().close(); } catch (IOException ignored) { }
                client.getKey().interrupt();
            }
            long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(2);
            for (Thread thread : clients.keySet()) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) break;
                try { thread.join(remaining); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        private static byte[] readAsset(Context context, String name) throws IOException {
            try (InputStream input = context.getAssets().open("live-hls-cmaf/" + name)) {
                return readAll(input);
            }
        }

        private static byte[] readAll(InputStream input) throws IOException {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8_192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }
}
