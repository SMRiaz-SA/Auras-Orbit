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

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;
import org.junit.runner.RunWith;

/** Exercises the shipped Tamil WebM through Orbit's local-file player route. */
@RunWith(AndroidJUnit4.class)
public final class OrbitTamilLocalFilePlaybackQualificationTest {
    private static final String FIXTURE_ASSET = "WIKITONGUES-Sai-speaking-Tamil.webm";
    private static final String FIXTURE_SHA256 =
            "90f123e6953ada0b3f902bef9ad7d2218c4a28b7891f5cf11bb1d73864a59a28";
    private static final long PLAYER_LAUNCH_TIMEOUT_MS = 20_000L;
    private static final long PROGRESS_TIMEOUT_MS = 30_000L;
    private static final long MIN_PLAYBACK_OBSERVATION_MS = 5_000L;
    private static final long REQUIRED_TIMELINE_ADVANCE_MS = 1_500L;
    private static final double REQUIRED_REALTIME_PROGRESS_RATIO = 0.40d;
    private static final int REQUIRED_FORWARD_SAMPLES = 6;

    @Test public void tamilLocalFileRendersAndAdvancesWithAudioTrackSelected() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        int userId = android.os.Process.myUserHandle().hashCode();
        assertTrue("Tamil playback qualification must run in a disposable Android user", userId != 0);
        assertEquals("explicit disposable Android user ID required", String.valueOf(userId),
                InstrumentationRegistry.getArguments().getString("disposableUserId", ""));

        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch renderedFirstFrame = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicReference<String> playbackFailure = new AtomicReference<>();
        AtomicReference<OrbitPlayerActivity.StopReason> stopReason = new AtomicReference<>();
        List<String> playerEvents = Collections.synchronizedList(new ArrayList<>());
        String observerKey = OrbitPlayerActivity.registerPlaybackObserver(
                new OrbitPlayerActivity.PlaybackObserver() {
                    @Override public void onPlaybackReady(
                            OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                        ready.countDown();
                    }

                    @Override public void onPlaybackStarted(
                            OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                        started.countDown();
                    }

                    @Override public void onPlaybackProgress(
                            OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                        if (snapshot.isPlaying) started.countDown();
                    }

                    @Override public void onPlaybackError(
                            OrbitPlayerActivity.PlaybackSnapshot snapshot) {
                        playbackFailure.compareAndSet(null, "Orbit reported a source error at "
                                + snapshot.positionMs + " ms");
                        ready.countDown();
                        started.countDown();
                    }

                    @Override public void onPlaybackStopped(
                            OrbitPlayerActivity.PlaybackSnapshot snapshot,
                            OrbitPlayerActivity.StopReason reason) {
                        stopReason.set(reason);
                        stopped.countDown();
                    }
                });

        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        Activity launchedActivity = null;
        OrbitPlayerActivity activity = null;
        File localFixture = null;
        boolean stopObserved = false;
        try {
            localFixture = copyAndVerifyFixture(instrumentation.getContext(), target);
            PlaybackRequest.Source source = new PlaybackRequest.Source("tamil-local-file",
                    "WIKITONGUES — Sai speaking Tamil", localFixture.toURI().toString(),
                    "video/webm", Collections.emptyMap(), Collections.emptyList());
            PlaybackRequest request = new PlaybackRequest("TamilPlaybackQualification", observerKey,
                    new PlaybackRequest.MediaMetadata("wikitongues-sai-tamil", "local-file",
                            "WIKITONGUES — Sai speaking Tamil", "MOVIE", "", "", ""),
                    new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                    Collections.singletonList(source), source.id, Collections.emptyList(),
                    Collections.emptyList());

            target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Activity opened = instrumentation.waitForMonitorWithTimeout(monitor,
                    PLAYER_LAUNCH_TIMEOUT_MS);
            launchedActivity = opened;
            assertTrue("OrbitPlayerActivity did not launch; " + diagnostics(null, playerEvents,
                    playbackFailure.get(), null), opened instanceof OrbitPlayerActivity);
            activity = (OrbitPlayerActivity) opened;

            Player player = awaitPlayer(instrumentation, activity, playerEvents);
            assertNotNull("Media3 player was not created; " + diagnostics(activity, playerEvents,
                    playbackFailure.get(), null), player);
            Player observedPlayer = player;
            instrumentation.runOnMainSync(() -> observedPlayer.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    playerEvents.add("playbackState=" + playbackStateName(state));
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    playerEvents.add("isPlaying=" + isPlaying);
                }

                @Override public void onRenderedFirstFrame() {
                    playerEvents.add("renderedFirstFrame");
                    renderedFirstFrame.countDown();
                }

                @Override public void onPlayerError(PlaybackException error) {
                    String detail = "Media3 errorCode=" + error.errorCode + " "
                            + error.getErrorCodeName();
                    playbackFailure.compareAndSet(null, detail);
                    playerEvents.add(detail);
                }
            }));

            assertTrue("Media3 did not report ready; " + diagnostics(activity, playerEvents,
                    playbackFailure.get(), null), ready.await(60, TimeUnit.SECONDS));
            assertNull("Orbit reported playback failure; " + diagnostics(activity, playerEvents,
                    playbackFailure.get(), null), playbackFailure.get());
            assertTrue("Media3 did not render a decoded first frame; "
                    + diagnostics(activity, playerEvents, playbackFailure.get(), null),
                    renderedFirstFrame.await(60, TimeUnit.SECONDS));
            assertTrue("Orbit did not report active playback; " + diagnostics(activity, playerEvents,
                    playbackFailure.get(), null), started.await(30, TimeUnit.SECONDS));

            AudioSelection selectedAudio = awaitSelectedAudio(instrumentation, activity,
                    15_000L, playerEvents);
            assertNotNull("Media3 has no selected audio track; "
                    + diagnostics(activity, playerEvents, playbackFailure.get(), null), selectedAudio);

            ProgressObservation progress = awaitSustainedTimelineAdvance(instrumentation, activity,
                    playerEvents);
            assertTrue("Tamil local timeline did not show sustained advancement; "
                    + diagnostics(activity, playerEvents, playbackFailure.get(), progress),
                    progress.qualifies());
            System.out.println("ORBIT_TAMIL_LOCAL_FILE firstFrame=true audioSelected=true"
                    + " audioLanguage=" + selectedAudio.language
                    + " audioMime=" + selectedAudio.mimeType
                    + " playbackState=" + progress.lastSample.playbackStateName
                    + " elapsedMs=" + progress.elapsedMs
                    + " positionStartMs=" + progress.firstPositionMs
                    + " positionEndMs=" + progress.lastPositionMs
                    + " advancingSamples=" + progress.forwardSamples
                    + " playingSamples=" + progress.playingSamples
                    + " fixtureSha256=" + FIXTURE_SHA256);
        } finally {
            if (launchedActivity != null) {
                try {
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                } catch (RuntimeException ignored) {
                    // Force the window down below if the system back event could not be sent.
                }
                if (activity != null) stopObserved = stopped.await(10, TimeUnit.SECONDS);
                if (!launchedActivity.isFinishing()) {
                    Activity active = launchedActivity;
                    instrumentation.runOnMainSync(active::finish);
                }
            }
            instrumentation.removeMonitor(monitor);
            OrbitPlayerActivity.unregisterPlaybackObserver(observerKey);
            if (localFixture != null && localFixture.exists() && !localFixture.delete()) {
                localFixture.deleteOnExit();
            }
        }
        assertTrue("Orbit did not report player cleanup", stopObserved);
        assertEquals("local-file player must stop as a user exit",
                OrbitPlayerActivity.StopReason.USER_EXIT, stopReason.get());
    }

    private static File copyAndVerifyFixture(Context testContext, Context target) throws Exception {
        File destination = File.createTempFile("orbit-tamil-qualification-", ".webm",
                target.getCacheDir());
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try {
            try (InputStream input = testContext.getAssets().open(FIXTURE_ASSET);
                 FileOutputStream output = new FileOutputStream(destination)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                }
                output.getFD().sync();
            }
            String actualSha256 = hex(digest.digest());
            assertEquals("Tamil WebM asset bytes changed", FIXTURE_SHA256, actualSha256);
            return destination;
        } catch (Exception error) {
            deleteTemporaryFile(destination);
            throw error;
        } catch (AssertionError error) {
            deleteTemporaryFile(destination);
            throw error;
        }
    }

    private static void deleteTemporaryFile(File file) {
        if (file.exists() && !file.delete()) file.deleteOnExit();
    }

    private static Player awaitPlayer(Instrumentation instrumentation,
            OrbitPlayerActivity activity, List<String> events) {
        long deadline = SystemClock.elapsedRealtime() + PLAYER_LAUNCH_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            AtomicReference<Player> player = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> player.set((Player) field(activity, "player")));
            if (player.get() != null) return player.get();
            SystemClock.sleep(25L);
        }
        events.add("playerCreationTimedOut");
        return null;
    }

    private static AudioSelection awaitSelectedAudio(Instrumentation instrumentation,
            OrbitPlayerActivity activity, long timeoutMs, List<String> events) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            AtomicReference<AudioSelection> selection = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                Player player = (Player) field(activity, "player");
                if (player != null) selection.set(findSelectedAudio(player.getCurrentTracks()));
            });
            if (selection.get() != null) return selection.get();
            SystemClock.sleep(200L);
        }
        events.add("selectedAudioTrackTimedOut");
        return null;
    }

    private static AudioSelection findSelectedAudio(Tracks tracks) {
        int groupIndex = 0;
        for (Tracks.Group group : tracks.getGroups()) {
            if (group.getType() == C.TRACK_TYPE_AUDIO) {
                for (int trackIndex = 0; trackIndex < group.length; trackIndex++) {
                    if (group.isTrackSelected(trackIndex)) {
                        Format format = group.getTrackFormat(trackIndex);
                        return new AudioSelection(groupIndex, trackIndex,
                                format.language == null ? "" : format.language,
                                format.sampleMimeType == null ? "" : format.sampleMimeType,
                                format.label == null ? "" : format.label);
                    }
                }
            }
            groupIndex++;
        }
        return null;
    }

    private static ProgressObservation awaitSustainedTimelineAdvance(Instrumentation instrumentation,
            OrbitPlayerActivity activity, List<String> events) {
        long deadline = SystemClock.elapsedRealtime() + PROGRESS_TIMEOUT_MS;
        long firstPositionMs = -1L;
        long lastPositionMs = -1L;
        long previousPositionMs = -1L;
        long firstPlayingElapsedMs = -1L;
        long elapsedMs = 0L;
        int forwardSamples = 0;
        int playingSamples = 0;
        List<String> recentSamples = new ArrayList<>();
        PlayerSample lastSample = null;
        while (SystemClock.elapsedRealtime() < deadline) {
            lastSample = samplePlayer(instrumentation, activity);
            if (lastSample == null) break;
            if (lastSample.error != null) break;
            if (lastSample.isPlaying) {
                playingSamples++;
                if (firstPositionMs < 0L) {
                    firstPositionMs = lastSample.positionMs;
                    firstPlayingElapsedMs = SystemClock.elapsedRealtime();
                }
                if (previousPositionMs >= 0L && lastSample.positionMs > previousPositionMs) {
                    forwardSamples++;
                }
                previousPositionMs = lastSample.positionMs;
                lastPositionMs = Math.max(lastPositionMs, lastSample.positionMs);
            }
            if (firstPlayingElapsedMs >= 0L) {
                elapsedMs = SystemClock.elapsedRealtime() - firstPlayingElapsedMs;
            }
            recentSamples.add("elapsedMs=" + elapsedMs + " " + lastSample.toDiagnosticString());
            if (recentSamples.size() > 12) recentSamples.remove(0);
            long requiredAdvanceMs = Math.max(REQUIRED_TIMELINE_ADVANCE_MS,
                    (long) (elapsedMs * REQUIRED_REALTIME_PROGRESS_RATIO));
            if (lastSample.isPlaying && firstPositionMs >= 0L
                    && elapsedMs >= MIN_PLAYBACK_OBSERVATION_MS
                    && lastPositionMs - firstPositionMs >= requiredAdvanceMs
                    && forwardSamples >= REQUIRED_FORWARD_SAMPLES) {
                return new ProgressObservation(firstPositionMs, lastPositionMs, forwardSamples,
                        playingSamples, elapsedMs, lastSample, recentSamples);
            }
            SystemClock.sleep(250L);
        }
        events.add("timelineAdvanceTimedOut");
        return new ProgressObservation(firstPositionMs, lastPositionMs, forwardSamples,
                playingSamples, elapsedMs, lastSample, recentSamples);
    }

    private static PlayerSample samplePlayer(Instrumentation instrumentation,
            OrbitPlayerActivity activity) {
        AtomicReference<PlayerSample> sample = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            Player player = (Player) field(activity, "player");
            if (player == null) return;
            PlaybackException error = player.getPlayerError();
            sample.set(new PlayerSample(player.getPlaybackState(), player.getPlayWhenReady(),
                    player.isPlaying(), player.getCurrentPosition(), player.getBufferedPosition(),
                    player.getDuration(), error == null ? null : error.getErrorCodeName(),
                    describeTracks(player.getCurrentTracks())));
        });
        return sample.get();
    }

    private static String diagnostics(OrbitPlayerActivity activity, List<String> events,
            String observedFailure, ProgressObservation progress) {
        StringBuilder result = new StringBuilder("observedFailure=").append(observedFailure)
                .append(" playerEvents=").append(events);
        if (activity != null) {
            try {
                PlayerSample sample = samplePlayer(InstrumentationRegistry.getInstrumentation(),
                        activity);
                result.append(" currentPlayer=").append(sample == null
                        ? "<not-created>" : sample.toDiagnosticString());
            } catch (RuntimeException error) {
                result.append(" currentPlayerReadError=").append(error.getClass().getSimpleName());
            }
        }
        if (progress != null) result.append(" timelineSamples=").append(progress.recentSamples)
                .append(" forwardSamples=").append(progress.forwardSamples)
                .append(" playingSamples=").append(progress.playingSamples)
                .append(" elapsedMs=").append(progress.elapsedMs)
                .append(" requiredAdvanceMs=").append(progress.requiredAdvanceMs());
        return result.toString();
    }

    private static String describeTracks(Tracks tracks) {
        StringBuilder result = new StringBuilder("[");
        boolean separator = false;
        int groupIndex = 0;
        for (Tracks.Group group : tracks.getGroups()) {
            if (separator) result.append(';');
            separator = true;
            result.append("group").append(groupIndex++).append(" type=").append(group.getType());
            for (int index = 0; index < group.length; index++) {
                Format format = group.getTrackFormat(index);
                result.append(" track").append(index).append(" selected=")
                        .append(group.isTrackSelected(index)).append(" language=")
                        .append(format.language).append(" mime=").append(format.sampleMimeType)
                        .append(" label=").append(format.label);
            }
        }
        return result.append(']').toString();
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

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }

    private static Object field(Object object, String name) {
        try {
            java.lang.reflect.Field field = object.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Unable to read Orbit player field " + name, error);
        }
    }

    private static final class AudioSelection {
        final int groupIndex;
        final int trackIndex;
        final String language;
        final String mimeType;
        final String label;

        AudioSelection(int groupIndex, int trackIndex, String language, String mimeType,
                String label) {
            this.groupIndex = groupIndex;
            this.trackIndex = trackIndex;
            this.language = language;
            this.mimeType = mimeType;
            this.label = label;
        }
    }

    private static final class PlayerSample {
        final int playbackState;
        final String playbackStateName;
        final boolean playWhenReady;
        final boolean isPlaying;
        final long positionMs;
        final long bufferedPositionMs;
        final long durationMs;
        final String error;
        final String tracks;

        PlayerSample(int playbackState, boolean playWhenReady, boolean isPlaying, long positionMs,
                long bufferedPositionMs, long durationMs, String error, String tracks) {
            this.playbackState = playbackState;
            this.playbackStateName = playbackStateName(playbackState);
            this.playWhenReady = playWhenReady;
            this.isPlaying = isPlaying;
            this.positionMs = positionMs;
            this.bufferedPositionMs = bufferedPositionMs;
            this.durationMs = durationMs;
            this.error = error;
            this.tracks = tracks;
        }

        String toDiagnosticString() {
            return "state=" + playbackStateName + " playWhenReady=" + playWhenReady
                    + " isPlaying=" + isPlaying + " positionMs=" + positionMs
                    + " bufferedPositionMs=" + bufferedPositionMs + " durationMs=" + durationMs
                    + " error=" + error + " tracks=" + tracks;
        }
    }

    private static final class ProgressObservation {
        final long firstPositionMs;
        final long lastPositionMs;
        final int forwardSamples;
        final int playingSamples;
        final long elapsedMs;
        final PlayerSample lastSample;
        final List<String> recentSamples;

        ProgressObservation(long firstPositionMs, long lastPositionMs, int forwardSamples,
                int playingSamples, long elapsedMs, PlayerSample lastSample,
                List<String> recentSamples) {
            this.firstPositionMs = firstPositionMs;
            this.lastPositionMs = lastPositionMs;
            this.forwardSamples = forwardSamples;
            this.playingSamples = playingSamples;
            this.elapsedMs = elapsedMs;
            this.lastSample = lastSample;
            this.recentSamples = new ArrayList<>(recentSamples);
        }

        boolean qualifies() {
            return firstPositionMs >= 0L
                    && elapsedMs >= MIN_PLAYBACK_OBSERVATION_MS
                    && lastSample != null && lastSample.isPlaying
                    && lastPositionMs - firstPositionMs >= requiredAdvanceMs()
                    && forwardSamples >= REQUIRED_FORWARD_SAMPLES
                    && playingSamples >= REQUIRED_FORWARD_SAMPLES;
        }

        long requiredAdvanceMs() {
            return Math.max(REQUIRED_TIMELINE_ADVANCE_MS,
                    (long) (elapsedMs * REQUIRED_REALTIME_PROGRESS_RATIO));
        }
    }
}
