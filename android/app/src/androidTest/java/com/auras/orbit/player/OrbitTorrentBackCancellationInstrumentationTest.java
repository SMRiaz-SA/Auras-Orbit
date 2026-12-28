package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.media3.common.Player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import org.junit.runner.RunWith;

/** Verifies Back cleanup from the actual Viewpoint magnet player flow on disposable user 13. */
@RunWith(AndroidJUnit4.class)
public final class OrbitTorrentBackCancellationInstrumentationTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:508749B5B6794FB5C38FF7DE55EA903B359709D9"
            + "&dn=Viewpoint+%282026%29+%5B720p%5D+%5BYTS.GG%5D"
            + "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.dler.org%3A6969%2Fannounce"
            + "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce"
            + "&tr=https%3A%2F%2Ftracker.moeblog.cn%3A443%2Fannounce"
            + "&dk=x4AQT0wRfajRvFg4turj9Ey17wdPQFDaFEC9cKgeL1tPwuk0"
            + "&tr=https%3A%2F%2Ftracker.zhuqiy.com%3A443%2Fannounce";
    private static final String INFO_HASH = "508749b5b6794fb5c38ff7de55ea903b359709d9";
    private static final long CHECKPOINT_TIMEOUT_MS = 30_000L;
    private static final long ACTIVITY_CLEANUP_TIMEOUT_MS = 20_000L;
    private static final long ENGINE_CLEANUP_TIMEOUT_MS = 75_000L;
    private static final long MAX_CHECKPOINT_TO_BACK_MS = 2_000L;

    @Test public void backCancelsObservedTorrentPhaseAndLeavesNoOwnedResources() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        int userId = android.os.Process.myUserHandle().hashCode();
        assertEquals("this test is restricted to disposable Android user 13", 13, userId);
        assertEquals("explicit disposable Android user ID 13 is required", "13",
                InstrumentationRegistry.getArguments().getString("disposableUserId", ""));

        Context target = instrumentation.getTargetContext();
        boolean priorConsent = TorrentPlaybackPreferences.isEnabled(target);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicBoolean observerReady = new AtomicBoolean();
        AtomicBoolean observerStarted = new AtomicBoolean();
        AtomicReference<String> playbackError = new AtomicReference<>();
        AtomicReference<OrbitPlayerActivity.StopReason> stopReason = new AtomicReference<>();
        String observerKey = null;
        Instrumentation.ActivityMonitor monitor = null;
        OrbitPlayerActivity activity = null;
        boolean stopObserved = false;
        EngineState baselineEngineState = null;
        Checkpoint checkpoint = null;
        try {
            assertTrue("could not enable torrent playback for disposable user 13",
                    TorrentPlaybackPreferences.setEnabled(target, true));
            observerKey = OrbitPlayerActivity.registerPlaybackObserver(
                    new OrbitPlayerActivity.PlaybackObserver() {
                        @Override public void onPlaybackReady(
                                OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                            observerReady.set(true);
                        }

                        @Override public void onPlaybackStarted(
                                OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                            observerStarted.set(true);
                        }

                        @Override public void onPlaybackProgress(
                                OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                            if (snapshot.isPlaying) {
                                observerStarted.set(true);
                            }
                        }

                        @Override public void onPlaybackError(
                                OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                            playbackError.compareAndSet(null, "Orbit reported a source error at "
                                    + snapshot.positionMs + " ms");
                        }

                        @Override public void onPlaybackStopped(
                                OrbitPlayerActivity.PlaybackSnapshot snapshot,
                                OrbitPlayerActivity.StopReason reason) {
                            stopReason.set(reason);
                            stopped.countDown();
                        }
                    });
            baselineEngineState = awaitEngineIdle(INFO_HASH, activeSessionCount(INFO_HASH),
                    10_000L, 750L);
            assertNotNull("torrent engine was already changing the Viewpoint hash before the test",
                    baselineEngineState);
            monitor = instrumentation.addMonitor(OrbitPlayerActivity.class.getName(), null, false);

            PlaybackRequest.Source source = new PlaybackRequest.Source("viewpoint-magnet",
                    "720p", MAGNET, "", Collections.emptyMap(), Collections.emptyList());
            PlaybackRequest request = new PlaybackRequest("OrbitCancellationQualification",
                    observerKey,
                    new PlaybackRequest.MediaMetadata("torrent-btih-" + INFO_HASH, "torrent",
                            "Viewpoint", "MOVIE", "2026", "", ""),
                    new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                    Collections.singletonList(source), source.id, Collections.emptyList(),
                    Collections.emptyList());
            Intent intent = OrbitPlayerActivity.createPlaybackIntent(target, request)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            target.startActivity(intent);

            Activity opened = instrumentation.waitForMonitorWithTimeout(monitor, 15_000L);
            assertTrue("OrbitPlayerActivity did not launch", opened instanceof OrbitPlayerActivity);
            activity = (OrbitPlayerActivity) opened;
            checkpoint = awaitCancellationCheckpoint(instrumentation, activity, observerReady,
                    observerStarted, playbackError);
            assertNotNull("no current torrent cancellation checkpoint was observable: "
                    + describeCheckpoint(checkpoint), checkpoint);
            assertTrue("Back checkpoint was not a positive, active cancellation point: "
                    + describeCheckpoint(checkpoint), checkpoint.isPositiveActive());
            ActivitySnapshot beforeBack = snapshot(instrumentation, activity);
            assertTrue("cancellation checkpoint ended before Back was sent: "
                    + describeSnapshot(beforeBack), isPositiveActive(beforeBack,
                            playbackError.get()));
            assertTrue("player had naturally ended before Back was sent: "
                    + describeSnapshot(beforeBack), beforeBack.playerState != Player.STATE_ENDED);
            System.out.println("ORBIT_TORRENT_BACK_CANCEL checkpoint=" + checkpoint.phase
                    + " observerReady=" + checkpoint.observerReady
                    + " observerStarted=" + checkpoint.observerStarted
                    + " playerState=" + checkpoint.playerStateName
                    + " playerIsPlaying=" + checkpoint.playerIsPlaying
                    + " mediaItemPresent=" + checkpoint.mediaItemPresent
                    + " activeFetch=" + (checkpoint.fetch != null)
                    + " activeSession=" + (checkpoint.session != null)
                    + " engineOperationActive=" + checkpoint.engineOperationActive
                    + " sourceAttemptStartedElapsedMs=" + checkpoint.sourceAttemptStartedMs
                    + " error=" + checkpoint.playbackError);

            long checkpointToBackMs = SystemClock.elapsedRealtime()
                    - checkpoint.observedAtElapsedMs;
            assertTrue("cancellation was not issued promptly after observing the active checkpoint: "
                    + describeCheckpoint(checkpoint) + " ageMs=" + checkpointToBackMs,
                    checkpointToBackMs <= MAX_CHECKPOINT_TO_BACK_MS);
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            System.out.println("ORBIT_TORRENT_BACK_CANCEL backSent=true checkpointToBackMs="
                    + checkpointToBackMs);
            stopObserved = stopped.await(20, TimeUnit.SECONDS);
            assertTrue("Back did not produce a playback stop callback; "
                    + describeCheckpoint(checkpoint), stopObserved);
            assertEquals("Back must be recorded as USER_EXIT", OrbitPlayerActivity.StopReason.USER_EXIT,
                    stopReason.get());

            ActivitySnapshot cleaned = awaitActivityCleanup(instrumentation, activity,
                    ACTIVITY_CLEANUP_TIMEOUT_MS);
            assertNotNull("Orbit activity retained a player or torrent resource after Back: "
                    + describeSnapshot(cleaned), cleaned);
            assertTrue("finishPlayback did not record its stop lifecycle", cleaned.stopNotified);
            assertTrue("player instance remains after Activity destruction", cleaned.destroyed
                    && cleaned.player == null);
            assertNull("metainfo cancellation handle remains after Activity destruction",
                    cleaned.fetch);
            assertNull("torrent session handle remains after Activity destruction", cleaned.session);

            if (checkpoint.fetch != null) {
                assertTrue("Back did not cancel the observed metainfo fetch",
                        checkpoint.fetch.isCancelled());
            }
            if (checkpoint.session != null) {
                assertTrue("Activity did not record cleanup for its observed torrent session",
                        cleaned.sessionCleanupAttempted);
                assertTrue("Activity did not release its observed torrent session",
                        cleaned.sessionReleased);
                assertTrue("released session still authorizes a live stream",
                        !OrbitTorrentEngine.isTrustedStreamRequest(checkpoint.session.streamUri,
                                checkpoint.session.requestHeaders));
            }

            EngineState finalEngineState = awaitEngineIdle(INFO_HASH,
                    baselineEngineState.activeSessionCount, ENGINE_CLEANUP_TIMEOUT_MS, 1_000L);
            assertNotNull("torrent engine still had a live Viewpoint session or operation after Back",
                    finalEngineState);
            assertTrue("torrent engine operation remained active after Back cleanup",
                    !finalEngineState.operationActive);
            assertEquals("Back left an extra active torrent session for the Viewpoint hash",
                    baselineEngineState.activeSessionCount, finalEngineState.activeSessionCount);
            assertTrue("Back cleanup was not recorded",
                    cleaned.stopNotified && (checkpoint.fetch != null
                            ? checkpoint.fetch.isCancelled()
                            : checkpoint.session == null || cleaned.sessionCleanupAttempted));
        } finally {
            if (activity != null) {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    try {
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                    } catch (RuntimeException ignored) {
                        OrbitPlayerActivity active = activity;
                        instrumentation.runOnMainSync(active::finish);
                    }
                }
                stopped.await(10, TimeUnit.SECONDS);
                if (!activity.isDestroyed() && !activity.isFinishing()) {
                    OrbitPlayerActivity active = activity;
                    instrumentation.runOnMainSync(active::finish);
                }
                long destroyDeadline = SystemClock.elapsedRealtime() + 10_000L;
                while (!activity.isDestroyed() && SystemClock.elapsedRealtime() < destroyDeadline) {
                    SystemClock.sleep(50L);
                }
            }
            if (monitor != null) instrumentation.removeMonitor(monitor);
            if (observerKey != null) OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
            TorrentPlaybackPreferences.setEnabled(target, priorConsent);
        }
    }

    private static Checkpoint awaitCancellationCheckpoint(Instrumentation instrumentation,
            OrbitPlayerActivity activity, AtomicBoolean observerReady,
            AtomicBoolean observerStarted, AtomicReference<String> playbackError) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + CHECKPOINT_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            ActivitySnapshot snapshot = snapshot(instrumentation, activity);
            if (snapshot.fetch != null) {
                return new Checkpoint("REMOTE_METAINFO_FETCH_ACTIVE", snapshot, observerReady.get(),
                        observerStarted.get(), playbackError.get());
            }
            if (snapshot.sourceFailed || playbackError.get() != null) {
                return new Checkpoint("SOURCE_FAILED_BEFORE_BACK", snapshot, observerReady.get(),
                        observerStarted.get(), playbackError.get());
            }
            if (snapshot.session != null) {
                String phase = snapshot.playerIsPlaying || observerStarted.get()
                        ? "TORRENT_SESSION_PLAYING" : snapshot.mediaItemPresent
                                ? "TORRENT_SESSION_MEDIA_PREPARED"
                                : "TORRENT_SESSION_READY_PREPLAYBACK";
                return new Checkpoint(phase, snapshot, observerReady.get(), observerStarted.get(),
                        playbackError.get());
            }
            if (snapshot.sourceIsMagnet && snapshot.sourceAttemptStartedMs > 0L
                    && snapshot.engineOperationActive) {
                return new Checkpoint("TORRENT_ENGINE_OPERATION_ACTIVE", snapshot,
                        observerReady.get(), observerStarted.get(), playbackError.get());
            }
            SystemClock.sleep(50L);
        }
        return null;
    }

    private static ActivitySnapshot snapshot(Instrumentation instrumentation,
            OrbitPlayerActivity activity) throws Exception {
        AtomicReference<ActivitySnapshot> result = new AtomicReference<>();
        EngineState engineState = engineState(INFO_HASH);
        instrumentation.runOnMainSync(() -> {
            Object sourceObject = field(activity, "currentSource");
            PlaybackRequest.Source source = sourceObject instanceof PlaybackRequest.Source
                    ? (PlaybackRequest.Source) sourceObject : null;
            Object fetchObject = field(activity, "activeProviderTorrentFetch");
            TorrentMetainfoFetcher.Cancellation fetch =
                    fetchObject instanceof TorrentMetainfoFetcher.Cancellation
                            ? (TorrentMetainfoFetcher.Cancellation) fetchObject : null;
            Object sessionObject = field(activity, "activeProviderTorrentSession");
            OrbitTorrentEngine.Session session = sessionObject instanceof OrbitTorrentEngine.Session
                    ? (OrbitTorrentEngine.Session) sessionObject : null;
            Player player = (Player) field(activity, "player");
            long sourceAttemptStartedMs = (Long) field(activity, "sourceAttemptStartedMs");
            boolean sourceFailed = (Boolean) field(activity, "lastSourceFailed");
            boolean stopNotified = (Boolean) field(activity, "activityStopNotified");
            boolean sessionCleanupAttempted = (Boolean) field(activity,
                    "torrentSessionCleanupAttempted");
            boolean sessionReleased = (Boolean) field(activity, "torrentSessionReleased");
            boolean isPlaying = player != null && player.isPlaying();
            int playbackState = player == null ? Player.STATE_IDLE : player.getPlaybackState();
            boolean mediaItemPresent = player != null && player.getCurrentMediaItem() != null;
            String sourceUri = source == null ? "" : source.uri;
            result.set(new ActivitySnapshot(activity.isDestroyed(), stopNotified, player, fetch,
                    session, source != null && sourceUri.regionMatches(true, 0, "magnet:", 0, 7),
                    sourceAttemptStartedMs, sourceFailed, isPlaying, playbackState,
                    mediaItemPresent, sessionCleanupAttempted, sessionReleased,
                    engineState.operationActive));
        });
        return result.get();
    }

    private static ActivitySnapshot awaitActivityCleanup(Instrumentation instrumentation,
            OrbitPlayerActivity activity, long timeoutMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        ActivitySnapshot last = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            last = snapshot(instrumentation, activity);
            if (last.destroyed && last.player == null && last.fetch == null && last.session == null) {
                return last;
            }
            SystemClock.sleep(50L);
        }
        return last;
    }

    private static int activeSessionCount(String infoHash) throws Exception {
        return engineState(infoHash).activeSessionCount;
    }

    private static EngineState engineState(String infoHash) throws Exception {
        Field lockField = OrbitTorrentEngine.class.getDeclaredField("SESSION_LOCK");
        Field sessionsField = OrbitTorrentEngine.class.getDeclaredField("ACTIVE_SESSIONS");
        Field operationsField = OrbitTorrentEngine.class.getDeclaredField("TORRENT_OPERATION_GATES");
        lockField.setAccessible(true);
        sessionsField.setAccessible(true);
        operationsField.setAccessible(true);
        Object lock = lockField.get(null);
        @SuppressWarnings("unchecked") Map<String, Integer> sessions =
                (Map<String, Integer>) sessionsField.get(null);
        @SuppressWarnings("unchecked") Map<String, Object> operations =
                (Map<String, Object>) operationsField.get(null);
        synchronized (lock) {
            Integer count = sessions.get(infoHash);
            return new EngineState(count == null ? 0 : count, operations.containsKey(infoHash));
        }
    }

    private static EngineState awaitEngineIdle(String infoHash, int expectedSessionCount,
            long timeoutMs, long requiredQuietMs) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        long quietSince = -1L;
        EngineState state = engineState(infoHash);
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!state.operationActive && state.activeSessionCount == expectedSessionCount) {
                if (quietSince < 0L) quietSince = SystemClock.elapsedRealtime();
                if (SystemClock.elapsedRealtime() - quietSince >= requiredQuietMs) return state;
            } else {
                quietSince = -1L;
            }
            SystemClock.sleep(50L);
            state = engineState(infoHash);
        }
        return null;
    }

    private static String describeCheckpoint(Checkpoint checkpoint) {
        if (checkpoint == null) return "checkpoint=<none>";
        return "checkpoint=" + checkpoint.phase + " sourceIsMagnet=" + checkpoint.sourceIsMagnet
                + " sourceAttemptStartedElapsedMs=" + checkpoint.sourceAttemptStartedMs
                + " playerState=" + checkpoint.playerStateName + " playerIsPlaying="
                + checkpoint.playerIsPlaying + " mediaItemPresent=" + checkpoint.mediaItemPresent
                + " fetch=" + (checkpoint.fetch != null) + " session="
                + (checkpoint.session != null) + " engineOperationActive="
                + checkpoint.engineOperationActive + " sourceFailed=" + checkpoint.sourceFailed
                + " playbackError=" + checkpoint.playbackError;
    }

    private static boolean isPositiveActive(ActivitySnapshot snapshot, String playbackError) {
        return snapshot != null && !snapshot.destroyed && !snapshot.stopNotified
                && !snapshot.sourceFailed && playbackError == null
                && snapshot.playerState != Player.STATE_ENDED
                && (snapshot.fetch != null || snapshot.session != null
                        || snapshot.engineOperationActive);
    }

    private static String describeSnapshot(ActivitySnapshot snapshot) {
        if (snapshot == null) return "activity=<unavailable>";
        return "destroyed=" + snapshot.destroyed + " stopNotified=" + snapshot.stopNotified
                + " player=" + (snapshot.player != null) + " fetch=" + (snapshot.fetch != null)
                + " session=" + (snapshot.session != null) + " cleanupAttempted="
                + snapshot.sessionCleanupAttempted + " sessionReleased=" + snapshot.sessionReleased;
    }

    private static String playbackStateName(int state) {
        switch (state) {
            case Player.STATE_IDLE: return "IDLE";
            case Player.STATE_BUFFERING: return "BUFFERING";
            case Player.STATE_READY: return "READY";
            case Player.STATE_ENDED: return "ENDED";
            default: return "UNKNOWN(" + state + ")";
        }
    }

    private static Object field(Object object, String name) {
        try {
            Field field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Unable to read player lifecycle field " + name, error);
        }
    }

    private static class ActivitySnapshot {
        final boolean destroyed;
        final boolean stopNotified;
        final Player player;
        final TorrentMetainfoFetcher.Cancellation fetch;
        final OrbitTorrentEngine.Session session;
        final boolean sourceIsMagnet;
        final long sourceAttemptStartedMs;
        final boolean sourceFailed;
        final boolean playerIsPlaying;
        final int playerState;
        final boolean mediaItemPresent;
        final boolean sessionCleanupAttempted;
        final boolean sessionReleased;
        final boolean engineOperationActive;

        ActivitySnapshot(boolean destroyed, boolean stopNotified, Player player,
                TorrentMetainfoFetcher.Cancellation fetch, OrbitTorrentEngine.Session session,
                boolean sourceIsMagnet, long sourceAttemptStartedMs, boolean sourceFailed,
                boolean playerIsPlaying, int playerState, boolean mediaItemPresent,
                boolean sessionCleanupAttempted, boolean sessionReleased,
                boolean engineOperationActive) {
            this.destroyed = destroyed;
            this.stopNotified = stopNotified;
            this.player = player;
            this.fetch = fetch;
            this.session = session;
            this.sourceIsMagnet = sourceIsMagnet;
            this.sourceAttemptStartedMs = sourceAttemptStartedMs;
            this.sourceFailed = sourceFailed;
            this.playerIsPlaying = playerIsPlaying;
            this.playerState = playerState;
            this.mediaItemPresent = mediaItemPresent;
            this.sessionCleanupAttempted = sessionCleanupAttempted;
            this.sessionReleased = sessionReleased;
            this.engineOperationActive = engineOperationActive;
        }
    }

    private static final class Checkpoint extends ActivitySnapshot {
        final String phase;
        final boolean observerReady;
        final boolean observerStarted;
        final String playbackError;
        final String playerStateName;
        final long observedAtElapsedMs;

        Checkpoint(String phase, ActivitySnapshot snapshot, boolean observerReady,
                boolean observerStarted, String playbackError) {
            super(snapshot.destroyed, snapshot.stopNotified, snapshot.player, snapshot.fetch,
                    snapshot.session, snapshot.sourceIsMagnet, snapshot.sourceAttemptStartedMs,
                    snapshot.sourceFailed, snapshot.playerIsPlaying, snapshot.playerState,
                    snapshot.mediaItemPresent, snapshot.sessionCleanupAttempted,
                    snapshot.sessionReleased, snapshot.engineOperationActive);
            this.phase = phase;
            this.observerReady = observerReady;
            this.observerStarted = observerStarted;
            this.playbackError = playbackError;
            this.playerStateName = OrbitTorrentBackCancellationInstrumentationTest
                    .playbackStateName(snapshot.playerState);
            this.observedAtElapsedMs = SystemClock.elapsedRealtime();
        }

        boolean isPositiveActive() {
            return OrbitTorrentBackCancellationInstrumentationTest.isPositiveActive(this,
                    playbackError);
        }
    }

    private static final class EngineState {
        final int activeSessionCount;
        final boolean operationActive;

        EngineState(int activeSessionCount, boolean operationActive) {
            this.activeSessionCount = activeSessionCount;
            this.operationActive = operationActive;
        }
    }
}
