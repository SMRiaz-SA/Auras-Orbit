package com.auras.orbit.player;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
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

/** Checks that phone playback settings cycle in place instead of opening nested choice dialogs. */
@RunWith(AndroidJUnit4.class)
public final class PhonePlaybackSettingsInstrumentationTest {
    private static final long PLAYER_START_WAIT_MS = 60_000L;

    @Test public void playbackSpeedCyclesInsideSettingsWithoutNestedDialog() throws Exception {
        assumeFalse("phone playback settings are phone-only", isTelevision());
        Activity player = startPhonePlayer();
        try {
            Dialog settings = openSettings(player);
            Button speed = dialogButton(settings, "player_settings_speed");

            click(speed);
            assertTrue("Playback settings stays open after a speed cycle", settings.isShowing());
            assertEquals("1.25×", buttonText(speed));
            assertEquals(1.25f, playbackSpeed(player), 0.001f);
            assertNull("speed should cycle in place without a nested choice dialog",
                    findExact("Close"));
            click(speed);
            assertTrue("Playback settings stays open after a speed cycle", settings.isShowing());
            assertEquals("1.5×", buttonText(speed));
            assertEquals(1.5f, playbackSpeed(player), 0.001f);
            click(speed);
            assertTrue("Playback settings stays open after a speed cycle", settings.isShowing());
            assertEquals("0.75×", buttonText(speed));
            assertEquals(0.75f, playbackSpeed(player), 0.001f);
            click(speed);
            assertTrue("Playback settings stays open after a speed cycle", settings.isShowing());
            assertEquals("1×", buttonText(speed));
            assertEquals(1f, playbackSpeed(player), 0.001f);
        } finally {
            finish(player);
        }
    }

    @Test public void screenFitCyclesInsideSettingsWithoutNestedDialog() throws Exception {
        assumeFalse("phone playback settings are phone-only", isTelevision());
        Activity player = startPhonePlayer();
        try {
            Dialog settings = openSettings(player);
            Button fit = dialogButton(settings, "player_settings_fit");

            click(fit);
            assertTrue("Playback settings stays open after a fit cycle", settings.isShowing());
            assertEquals("Fill", buttonText(fit));
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, screenFitMode(player));
            assertNull("screen fit should cycle in place without a nested choice dialog",
                    findExact("Close"));
            click(fit);
            assertTrue("Playback settings stays open after a fit cycle", settings.isShowing());
            assertEquals("Zoom", buttonText(fit));
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, screenFitMode(player));
            click(fit);
            assertTrue("Playback settings stays open after a fit cycle", settings.isShowing());
            assertEquals("Fit", buttonText(fit));
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, screenFitMode(player));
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

    private Dialog openSettings(Activity player) {
        View settingsButton = activityView(player, "Player settings");
        assertNotNull("player settings control is visible", settingsButton);
        click(settingsButton);
        Dialog dialog = (Dialog) fieldValue(player, "settingsDialog");
        assertNotNull("playback settings sheet opens", dialog);
        assertTrue("playback settings sheet is showing", dialog.isShowing());
        return dialog;
    }

    private Button dialogButton(Dialog dialog, String tag) {
        final View[] found = new View[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            if (dialog.getWindow() != null) {
                found[0] = dialog.getWindow().getDecorView().findViewWithTag(tag);
            }
        });
        assertTrue("settings control is a Button: " + tag, found[0] instanceof Button);
        return (Button) found[0];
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
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Object value = fieldValue(activity, "settingsDialog");
            if (value instanceof Dialog) ((Dialog) value).dismiss();
            activity.finish();
        });
    }

    private boolean isTelevision() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getPackageManager().hasSystemFeature("android.software.leanback");
    }

    private AccessibilityNodeInfo findExact(String label) {
        AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().getRootInActiveWindow();
        AccessibilityNodeInfo found = findExact(root, label);
        if (found != null) return found;
        for (android.view.accessibility.AccessibilityWindowInfo window :
                InstrumentationRegistry.getInstrumentation().getUiAutomation().getWindows()) {
            found = findExact(window.getRoot(), label);
            if (found != null) return found;
        }
        return null;
    }

    private AccessibilityNodeInfo findExact(AccessibilityNodeInfo node, String label) {
        if (node == null) return null;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        if (node.isVisibleToUser()
                && ((text != null && label.contentEquals(text.toString().trim()))
                    || (description != null && label.contentEquals(description.toString().trim())))) {
            return node;
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findExact(node.getChild(index), label);
            if (found != null) return found;
        }
        return null;
    }
}
