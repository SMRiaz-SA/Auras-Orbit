package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.widget.TextView;

import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** A failed first link must not leave the TV's provider caption behind. */
@RunWith(AndroidJUnit4.class)
public final class TvActiveProviderCaptionInstrumentationTest {
    @Test public void automaticFallbackUpdatesTheTvProviderBelowPlay() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        assumeTrue("TV controls are required", target.getPackageManager()
                .hasSystemFeature("android.software.leanback"));
        File video = File.createTempFile("orbit-caption-", ".mp4", target.getCacheDir());
        File missing = new File(target.getCacheDir(), UUID.randomUUID() + ".mp4");
        Activity player = null;
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        try {
            try (InputStream input = instrumentation.getContext().getAssets().open("jellyfin-fixture.mp4");
                    FileOutputStream output = new FileOutputStream(video)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            PlaybackRequest.Source first = source("first", missing, "First Provider");
            PlaybackRequest.Source second = source("second", video, "Second Provider");
            PlaybackRequest request = new PlaybackRequest("caption-fixture", "",
                    new PlaybackRequest.MediaMetadata("caption-fixture", "fixture", "Caption fixture",
                            "Movie", "2026", "", ""),
                    new PlaybackRequest.EpisodeMetadata("caption-fixture", "", -1, -1),
                    Arrays.asList(first, second), first.id, Collections.emptyList(),
                    Collections.emptyList(), 0L);
            target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            player = instrumentation.waitForMonitorWithTimeout(monitor, 60_000L);
            assertNotNull("player opens", player);
            final Activity activity = player;
            final boolean[] ready = {false};
            final String[] caption = {""};
            long deadline = SystemClock.elapsedRealtime() + 60_000L;
            while (SystemClock.elapsedRealtime() < deadline && !ready[0]) {
                instrumentation.runOnMainSync(() -> {
                    try {
                        PlaybackRequest.Source current = (PlaybackRequest.Source) field(activity, "currentSource");
                        ExoPlayer engine = (ExoPlayer) field(activity, "player");
                        TextView label = (TextView) field(activity, "bottomSourceView");
                        @SuppressWarnings("unchecked") Set<String> failures =
                                (Set<String>) field(activity, "failedSourceIds");
                        ready[0] = current != null && second.id.equals(current.id)
                                && failures.contains(first.id) && engine != null
                                && engine.getPlaybackState() == Player.STATE_READY && label != null;
                        if (label != null) caption[0] = label.getText().toString();
                    } catch (ReflectiveOperationException failure) {
                        throw new AssertionError(failure);
                    }
                });
                if (!ready[0]) SystemClock.sleep(100L);
            }
            assertTrue("the failed source automatically advances to a ready second source", ready[0]);
            assertEquals("Second Provider", caption[0]);
        } finally {
            instrumentation.removeMonitor(monitor);
            if (player != null && !player.isFinishing()) {
                Activity activity = player;
                instrumentation.runOnMainSync(activity::finish);
            }
            video.delete();
        }
    }

    private static PlaybackRequest.Source source(String id, File file, String provider) {
        PlaybackRequest.Source source = new PlaybackRequest.Source(id, "Link " + id,
                file.toURI().toString(), "video/mp4", Collections.emptyMap(), Collections.emptyList());
        source.setProviderLinkMetadata("Link " + id, "", 0, "MP4", provider);
        return source;
    }

    private static Object field(Activity activity, String name) throws ReflectiveOperationException {
        Field field = OrbitPlayerActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(activity);
    }
}
