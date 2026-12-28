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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Exercises Orbit's actual live-source error listener and bounded same-source retry path. */
@RunWith(AndroidJUnit4.class)
public final class LiveHlsInterruptionQualificationTest {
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


    @Test public void repeatedMidPlaybackLiveInterruptionsRestoreSameSource() throws Exception {
        for (int cycle = 0; cycle < 2; cycle++) {
            fixture.gateLateSegments = true;
            fixture.gatedRequests.set(0);
            playerActivity = startLivePlayer();
            await("live playback starts", () -> observer.startedCount.get() > 0
                    && currentPositionMs(playerActivity) > 250L, 30_000L);
            await("late segment requested while playing", () -> fixture.gatedRequests.get() > 0, 30_000L);
            int successes = fixture.successfulLiveManifests.get();
            fixture.failAllSegments(true);
            AtomicReference<Boolean> restored = new AtomicReference<>(false);
            await("mid-playback interruption reaches Orbit retry", () -> {
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    if (retryAttempts(playerActivity) < 1
                            || objectField(playerActivity, "liveRetryTask") == null) return;
                    assertEquals("retry retains source", "live-hls-fixture", currentSourceId(playerActivity));
                    fixture.gateLateSegments = false;
                    fixture.failAllSegments(false);
                    restored.set(true);
                });
                return restored.get();
            }, 60_000L);
            await("restored live manifest is fetched",
                    () -> fixture.successfulLiveManifests.get() > successes, 60_000L);
            await("restored source becomes ready", () -> playerState(playerActivity) == Player.STATE_READY,
                    30_000L);
            await("restored playback advances", () -> currentPositionMs(playerActivity) > 250L, 30_000L);
            assertEquals("restoration retains source", "live-hls-fixture", currentSourceId(playerActivity));
            assertFalse("restoration is healthy", booleanField(playerActivity, "lastSourceFailed"));
            finishPlayer(playerActivity);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
            observerKey = null;
            playerActivity = null;
        }
        System.out.println("LIVE_INTERRUPTION_REPEAT_PASS playlists=" + fixture.playlistRequests());
    }

    @Test public void repeatedInterruptionsInOnePlayerSessionAndExhaustion() throws Exception {
        fixture.rollingLive = true;
        playerActivity = startLivePlayer();
        await("live playback starts", () -> observer.startedCount.get() > 0
                && currentPositionMs(playerActivity) > 250L, 30_000L);
        for (int interruption = 0; interruption < 3; interruption++) {
            int manifests = fixture.successfulLiveManifests.get();
            fixture.failLiveManifest = true;
            await("live interruption schedules retry", () -> {
                AtomicReference<Boolean> pending = new AtomicReference<>(false);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                        pending.set(objectField(playerActivity, "liveRetryTask") != null));
                return pending.get();
            }, 60_000L);
            assertEquals("retry retains source", "live-hls-fixture", currentSourceId(playerActivity));
            fixture.failLiveManifest = false;
            await("restored manifest", () -> fixture.successfulLiveManifests.get() > manifests, 60_000L);
            await("restored player ready", () -> playerState(playerActivity) == Player.STATE_READY, 30_000L);
            long position = currentPositionMs(playerActivity);
            await("restored playback advances", () -> currentPositionMs(playerActivity) > position + 250L, 30_000L);
            assertFalse("restored source healthy", booleanField(playerActivity, "lastSourceFailed"));
        }
        fixture.failLiveManifest = true;
        await("persistent failure exhausts retries", () -> booleanField(playerActivity, "lastSourceFailed"), 120_000L);
        assertEquals("no alternate selected", "live-hls-fixture", currentSourceId(playerActivity));
        int requests = fixture.totalRequests();
        SystemClock.sleep(RETRY_SETTLE_MS + 3_000L);
        assertEquals("no stale requests after exhaustion", requests, fixture.totalRequests());
        System.out.println("LIVE_SAME_SESSION_RESTORE_AND_EXHAUSTION_PASS requests=" + requests);
    }

    @Test public void finishingDuringMidPlaybackLiveRetryCancelsPendingAction() throws Exception {
        playerActivity = startLivePlayer();
        await("live playback starts", () -> observer.startedCount.get() > 0
                && currentPositionMs(playerActivity) > 250L, 30_000L);
        fixture.failLiveManifest = true;
        await("pending live retry", () -> retryAttempts(playerActivity) > 0
                && objectField(playerActivity, "liveRetryTask") != null, 60_000L);
        finishPlayer(playerActivity);
        await("player destroyed", () -> playerActivity.isDestroyed(), 10_000L);
        int requests = fixture.totalRequests();
        SystemClock.sleep(RETRY_SETTLE_MS + 3_000L);
        assertEquals("no retry after exit", requests, fixture.totalRequests());
        System.out.println("LIVE_INTERRUPTION_EXIT_PASS requests=" + requests);
    }

    @Test public void manualSourceSwitchCancelsPendingLiveRetry() throws Exception {
        playerActivity = startPlayer(true, true);
        await("live playback starts", () -> observer.startedCount.get() > 0
                && currentPositionMs(playerActivity) > 250L, 30_000L);
        fixture.failLiveManifest = true;
        AtomicReference<Boolean> switched = new AtomicReference<>(false);
        await("manual switch while retry is pending", () -> {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                if (objectField(playerActivity, "liveRetryTask") == null) return;
                PlaybackRequest request = (PlaybackRequest) objectField(playerActivity, "request");
                PlaybackRequest.Source alternate = request.sources.get(1);
                try {
                    java.lang.reflect.Method prepare = OrbitPlayerActivity.class.getDeclaredMethod(
                            "prepareManualSourceSelection", PlaybackRequest.Source.class);
                    java.lang.reflect.Method load = OrbitPlayerActivity.class.getDeclaredMethod(
                            "loadSource", PlaybackRequest.Source.class, long.class, boolean.class);
                    prepare.setAccessible(true);
                    load.setAccessible(true);
                    fixture.failLiveManifest = false;
                    prepare.invoke(playerActivity, alternate);
                    load.invoke(playerActivity, alternate, 0L, true);
                    switched.set(true);
                } catch (ReflectiveOperationException error) {
                    throw new AssertionError("manual source selection", error);
                }
            });
            return switched.get();
        }, 60_000L);
        await("alternate source ready", () -> playerState(playerActivity) == Player.STATE_READY,
                30_000L);
        assertEquals("alternate remains selected", "alternate-live-fixture", currentSourceId(playerActivity));
        long sequence = (Long) objectField(playerActivity, "sourceAttemptSequence");
        SystemClock.sleep(RETRY_SETTLE_MS + 3_000L);
        assertEquals("old retry does not reload any source", sequence,
                ((Long) objectField(playerActivity, "sourceAttemptSequence")).longValue());
        assertEquals("alternate remains selected after retry deadline",
                "alternate-live-fixture", currentSourceId(playerActivity));
        System.out.println("LIVE_INTERRUPTION_SWITCH_PASS");
    }

    @Test public void pausedPlaybackCanSwitchAndExitWithoutStaleRequests() throws Exception {
        playerActivity = startPlayer(true, true);
        await("live playback advances", () -> currentPositionMs(playerActivity) > 250L, 30_000L);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Player player = (Player) objectField(playerActivity, "player");
            player.pause();
            assertTrue(!player.getPlayWhenReady());
        });
        SystemClock.sleep(1_000L);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            PlaybackRequest request = (PlaybackRequest) objectField(playerActivity, "request");
            PlaybackRequest.Source alternate = request.sources.get(1);
            try {
                java.lang.reflect.Method prepare = OrbitPlayerActivity.class.getDeclaredMethod(
                        "prepareManualSourceSelection", PlaybackRequest.Source.class);
                java.lang.reflect.Method load = OrbitPlayerActivity.class.getDeclaredMethod(
                        "loadSource", PlaybackRequest.Source.class, long.class, boolean.class);
                prepare.setAccessible(true);
                load.setAccessible(true);
                prepare.invoke(playerActivity, alternate);
                load.invoke(playerActivity, alternate, 0L, true);
            } catch (ReflectiveOperationException error) {
                throw new AssertionError("switch from pause", error);
            }
        });
        await("alternate becomes ready", () -> playerState(playerActivity) == Player.STATE_READY, 30_000L);
        assertEquals("alternate-live-fixture", currentSourceId(playerActivity));
        finishPlayer(playerActivity);
        await("player destroyed", () -> playerActivity.isDestroyed(), 10_000L);
        int requests = fixture.totalRequests();
        SystemClock.sleep(RETRY_SETTLE_MS + 3_000L);
        assertEquals("no requests after exit", requests, fixture.totalRequests());
        System.out.println("LIVE_PAUSE_SWITCH_EXIT_PASS");
    }

    private static int playerState(OrbitPlayerActivity activity) {
        AtomicInteger state = new AtomicInteger(-1);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Object value = objectField(activity, "player");
            if (value instanceof Player) state.set(((Player) value).getPlaybackState());
        });
        return state.get();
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
        if (stalled && live) {
            PlaybackRequest.Source alternate = new PlaybackRequest.Source("alternate-live-fixture",
                    "Alternate synthetic HLS", fixture.playlistUri(), "application/x-mpegurl",
                    Collections.emptyMap(), Collections.emptyList());
            sources = java.util.Arrays.asList(source, alternate);
        } else if (stalled) {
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
                + "#EXT-X-START:TIME-OFFSET=0.0,PRECISE=YES\n"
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
        private final CopyOnWriteArrayList<Thread> clientThreads = new CopyOnWriteArrayList<>();
        private final Thread acceptThread;
        private volatile boolean failSegments;
        private volatile boolean failLiveManifest;
        private volatile boolean rollingLive;
        private final long rollingStartMs = SystemClock.elapsedRealtime();
        private volatile boolean gateLateSegments;
        private final AtomicInteger gatedRequests = new AtomicInteger();
        private final AtomicInteger successfulLiveManifests = new AtomicInteger();
        private volatile boolean closed;
        private volatile int vodManifestStatus = 200;
        private volatile long vodManifestDelayMs;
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

        private byte[] rollingPlaylist() {
            int count = (int) Math.min(5000L, 24L + (SystemClock.elapsedRealtime() - rollingStartMs) / 250L);
            StringBuilder playlist = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:6\n"
                    + "#EXT-X-PLAYLIST-TYPE:EVENT\n#EXT-X-TARGETDURATION:1\n"
                    + "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-MAP:URI=\"init.mp4\"\n");
            for (int index = 0; index < count; index++) {
                if (index > 0 && index % mediaSegments.length == 0) {
                    playlist.append("#EXT-X-DISCONTINUITY\n");
                }
                playlist.append(index % 2 == 0 ? "#EXTINF:0.266666,\n" : "#EXTINF:0.233334,\n");
                playlist.append("segment-").append(index + 1).append(".m4s\n");
            }
            return playlist.toString().getBytes(StandardCharsets.UTF_8);
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    Socket socket = serverSocket.accept();
                    Thread thread = new Thread(() -> serve(socket), "orbit-live-hls-client");
                    thread.setDaemon(true);
                    clientThreads.add(thread);
                    thread.start();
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
                    if (failLiveManifest) {
                        writeResponse(client.getOutputStream(), 503, "text/plain", new byte[0]);
                    } else {
                        successfulLiveManifests.incrementAndGet();
                        writeResponse(client.getOutputStream(), 200,
                                "application/vnd.apple.mpegurl", rollingLive ? rollingPlaylist() : PLAYLIST);
                    }
                    return;
                }
                if ("/init.mp4".equals(path)) {
                    initializationRequests.incrementAndGet();
                    writeResponse(client.getOutputStream(), 200, "video/mp4",
                            initializationSegment);
                    return;
                }
                int segmentIndex = segmentIndex(path);
                if (rollingLive && segmentIndex < 0 && path.startsWith("/segment-") && path.endsWith(".m4s")) {
                    try {
                        int number = Integer.parseInt(path.substring(9, path.length() - 4));
                        if (number > 0 && number <= 5000) segmentIndex = (number - 1) % mediaSegments.length;
                    } catch (NumberFormatException ignored) { }
                }
                if (segmentIndex >= 0) {
                    segmentRequests.incrementAndGet();
                    if (gateLateSegments && segmentIndex >= 8 && !failSegments) {
                        gatedRequests.incrementAndGet();
                        long deadline = SystemClock.elapsedRealtime() + 60_000L;
                        while (!closed && !failSegments && SystemClock.elapsedRealtime() < deadline) {
                            SystemClock.sleep(20L);
                        }
                        if (closed) return;
                        if (!failSegments) {
                            writeResponse(client.getOutputStream(), 503, "text/plain", new byte[0]);
                            return;
                        }
                    }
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
            closed = true;
            serverSocket.close();
            for (Thread thread : clientThreads) {
                if (thread.isAlive()) thread.interrupt();
            }
            try {
                acceptThread.join(TimeUnit.SECONDS.toMillis(2));
                for (Thread thread : clientThreads) thread.join(TimeUnit.SECONDS.toMillis(1));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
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
