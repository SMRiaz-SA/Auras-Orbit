package com.auras.orbit.player;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

/** Checks that phone playback adjustments stay directly available in the player controls. */
@RunWith(AndroidJUnit4.class)
public final class PhonePlaybackSettingsInstrumentationTest {
    private static final long PLAYER_START_WAIT_MS = 60_000L;

    @Test public void playbackSpeedCyclesInlineWithoutSettingsButton() throws Exception {
        assumeFalse("phone playback settings are phone-only", isTelevision());
        Activity player = startPhonePlayer();
        try {
            Button speed = playerButton(player, "player_phone_speed");
            assertEquals("1×", buttonText(speed));
            click(speed);
            assertEquals("1.25×", buttonText(speed));
            assertEquals(1.25f, playbackSpeed(player), 0.001f);
            click(speed);
            assertEquals("1.5×", buttonText(speed));
            assertEquals(1.5f, playbackSpeed(player), 0.001f);
            click(speed);
            assertEquals("0.75×", buttonText(speed));
            assertEquals(0.75f, playbackSpeed(player), 0.001f);
            click(speed);
            assertEquals("1×", buttonText(speed));
            assertEquals(1f, playbackSpeed(player), 0.001f);
            assertNull("phone has no playback settings dialog", fieldValue(player,
                    "televisionSubtitleDelayDialog"));
            assertNull("phone has no Settings button", activityView(player, "Player settings"));
        } finally {
            finish(player);
        }
    }

    @Test public void screenFitCyclesInlineWithoutSettingsDialog() throws Exception {
        assumeFalse("phone playback settings are phone-only", isTelevision());
        Activity player = startPhonePlayer();
        try {
            Button fit = playerButton(player, "player_phone_screen_fit");
            assertEquals("", buttonText(fit));
            assertTrue(contentDescription(fit).contains("Screen fit is Fit."));
            click(fit);
            assertEquals("", buttonText(fit));
            assertTrue(contentDescription(fit).contains("Screen fit is Fill."));
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, screenFitMode(player));
            click(fit);
            assertEquals("", buttonText(fit));
            assertTrue(contentDescription(fit).contains("Screen fit is Zoom."));
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, screenFitMode(player));
            click(fit);
            assertEquals("", buttonText(fit));
            assertTrue(contentDescription(fit).contains("Screen fit is Fit."));
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, screenFitMode(player));
        } finally {
            finish(player);
        }
    }

    @Test public void subtitleDelayAdjustsInlineInQuarterSecondSteps() throws Exception {
        assumeFalse("phone playback settings are phone-only", isTelevision());
        Activity player = startPhonePlayer();
        try {
            Button increase = playerButton(player, "player_phone_subtitle_delay_increase");
            Button decrease = playerButton(player, "player_phone_subtitle_delay_decrease");
            TextView value = playerText(player, "player_phone_subtitle_delay_value");

            assertEquals("0.00s", text(value));
            assertEquals("Subtitle delay, at video timing", contentDescription(value));
            click(increase);
            assertEquals("+0.25s", text(value));
            assertEquals("Subtitle delay, +0.25 seconds", contentDescription(value));
            click(decrease);
            assertEquals("0.00s", text(value));
            assertEquals("Subtitle delay, at video timing", contentDescription(value));
        } finally {
            finish(player);
        }
    }

    @Test public void phonePlayerShowsAurasOrbitMarkAndNoSettingsAction() throws Exception {
        assumeFalse("phone playback settings are phone-only", isTelevision());
        Activity player = startPhonePlayer();
        try {
            View mark = activityView(player, "Auras Orbit");
            assertTrue("phone player shows the Auras Orbit brand mark", mark instanceof ImageView);
            final boolean[] hasDrawable = {false};
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    hasDrawable[0] = ((ImageView) mark).getDrawable() != null);
            assertTrue("Auras Orbit brand mark has its app image", hasDrawable[0]);
            assertNull("phone player exposes no Settings action",
                    activityView(player, "Player settings"));
            assertNotNull("speed control is visible", playerButton(player, "player_phone_speed"));
            assertNotNull("screen fit control is visible",
                    playerButton(player, "player_phone_screen_fit"));
            assertNotNull("subtitle timing controls are visible",
                    playerButton(player, "player_phone_subtitle_delay_increase"));
        } finally {
            finish(player);
        }
    }

    private Activity startPhonePlayer() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        PlaybackRequest.Source source = new PlaybackRequest.Source("phone-settings-fixture",
                "Settings fixture", "http://127.0.0.1:9/settings-fixture.mp4", "video/mp4",
                Collections.emptyMap(), Collections.emptyList());
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                "phone-settings-fixture", "fixture", "Phone Settings Fixture", "Movie",
                "2026", "Instrumentation fixture.", "");
        PlaybackRequest request = new PlaybackRequest("phone-settings-profile", "",
                media, new PlaybackRequest.EpisodeMetadata("phone-settings-fixture", "", -1, -1),
                Collections.singletonList(source), source.id, Collections.emptyList(),
                Collections.emptyList(), 0L);
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                OrbitPlayerActivity.class.getName(), null, false);
        try {
            target.startActivity(request.intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Activity player = instrumentation.waitForMonitorWithTimeout(monitor,
                    PLAYER_START_WAIT_MS);
            assertNotNull("the phone playback fixture launches Orbit Player", player);
            instrumentation.waitForIdleSync();
            return player;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private Button playerButton(Activity activity, String tag) {
        View found = activityViewByTag(activity, tag);
        assertTrue("phone player control is a Button: " + tag, found instanceof Button);
        return (Button) found;
    }

    private TextView playerText(Activity activity, String tag) {
        View found = activityViewByTag(activity, tag);
        assertTrue("phone player value is a TextView: " + tag, found instanceof TextView);
        return (TextView) found;
    }

    private View activityViewByTag(Activity activity, String tag) {
        final View[] found = new View[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                found[0] = findViewWithTag(activity.getWindow().getDecorView(), tag));
        return found[0];
    }

    private View findViewWithTag(View view, String tag) {
        if (view == null) return null;
        if (tag.equals(view.getTag())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                View found = findViewWithTag(group.getChildAt(index), tag);
                if (found != null) return found;
            }
        }
        return null;
    }

    private View activityView(Activity activity, String label) {
        final View[] found = new View[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                found[0] = findViewWithLabel(activity.getWindow().getDecorView(), label));
        return found[0];
    }

    private View findViewWithLabel(View view, String label) {
        if (view == null) return null;
        CharSequence text = view instanceof TextView ? ((TextView) view).getText() : null;
        CharSequence description = view.getContentDescription();
        if ((text != null && label.contentEquals(text.toString().trim()))
                || (description != null && label.contentEquals(description.toString().trim()))) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                View found = findViewWithLabel(group.getChildAt(index), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private Object fieldValue(Activity activity, String fieldName) {
        try {
            java.lang.reflect.Field field = OrbitPlayerActivity.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(activity);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("player exposes its live " + fieldName + " field", error);
        }
    }

    private void click(View view) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            assertTrue("playback control activates", view.performClick());
        });
        SystemClock.sleep(100L);
    }

    private String buttonText(Button button) {
        final String[] text = new String[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                text[0] = button.getText().toString());
        return text[0];
    }

    private String text(TextView view) {
        final String[] text = new String[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                text[0] = view.getText().toString());
        return text[0];
    }

    private String contentDescription(View view) {
        final String[] description = new String[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                description[0] = view.getContentDescription().toString());
        return description[0];
    }

    private float playbackSpeed(Activity activity) {
        Object value = fieldValue(activity, "player");
        assertTrue("the playback engine is initialized", value instanceof ExoPlayer);
        final float[] speed = new float[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                speed[0] = ((ExoPlayer) value).getPlaybackParameters().speed);
        return speed[0];
    }

    private int screenFitMode(Activity activity) {
        Object value = fieldValue(activity, "playerView");
        assertTrue("the playback view is initialized", value instanceof PlayerView);
        final int[] mode = new int[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                mode[0] = ((PlayerView) value).getResizeMode());
        return mode[0];
    }

    private void finish(Activity activity) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> activity.finish());
    }

    private boolean isTelevision() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getPackageManager().hasSystemFeature("android.software.leanback");
    }

}
