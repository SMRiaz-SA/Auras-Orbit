package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Exercises the production title Back control with a scrollable content pane. */
@RunWith(AndroidJUnit4.class)
public final class TvPaneNavigationInstrumentationTest {
    @Test public void titleHeaderAndScrollableContentStayInTheirPane() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        assertEquals("Use the isolated debug application", "com.auras.orbit.meta",
                instrumentation.getTargetContext().getPackageName());
        OrbitShellActivity activity = (OrbitShellActivity) instrumentation.startActivitySync(
                new Intent(instrumentation.getTargetContext(), OrbitShellActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<ScrollView> scrollRef = new AtomicReference<>();
        try {
            Method addBack = OrbitShellActivity.class.getDeclaredMethod(
                    "addTelevisionTitleBack", LinearLayout.class, String.class);
            addBack.setAccessible(true);
            java.lang.reflect.Field controllerField =
                    OrbitShellActivity.class.getDeclaredField("tvDirectionalFocus");
            controllerField.setAccessible(true);
            TvDirectionalFocusController controller =
                    (TvDirectionalFocusController) controllerField.get(activity);
            instrumentation.runOnMainSync(() -> {
                try {
                    LinearLayout root = new LinearLayout(activity);
                    LinearLayout sidebar = new LinearLayout(activity);
                    sidebar.setOrientation(LinearLayout.VERTICAL);
                    Button nav = button(activity, "sidebar");
                    nav.setSelected(true);
                    sidebar.addView(nav);
                    sidebar.addView(button(activity, "other_sidebar_item"));
                    root.addView(sidebar, new LinearLayout.LayoutParams(dp(activity, 100), -1));
                    LinearLayout content = new LinearLayout(activity);
                    content.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout header = new LinearLayout(activity);
                    addBack.invoke(activity, header, "provider_details_back");
                    header.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
                    header.addView(button(activity, "header_sources"),
                            new LinearLayout.LayoutParams(dp(activity, 130), -1));
                    content.addView(header, new LinearLayout.LayoutParams(-1, dp(activity, 36)));
                    ScrollView scroll = new ScrollView(activity);
                    LinearLayout rows = new LinearLayout(activity);
                    rows.setOrientation(LinearLayout.VERTICAL);
                    for (int i = 0; i < 12; i++) {
                        LinearLayout row = new LinearLayout(activity);
                        row.addView(button(activity, "left_" + i),
                                new LinearLayout.LayoutParams(dp(activity, 130), dp(activity, 90)));
                        row.addView(button(activity, "right_" + i),
                                new LinearLayout.LayoutParams(dp(activity, 130), dp(activity, 90)));
                        rows.addView(row);
                    }
                    EditText editor = new EditText(activity);
                    editor.setSingleLine(true);
                    editor.setShowSoftInputOnFocus(false);
                    editor.setTag("search_input");
                    rows.addView(editor, new LinearLayout.LayoutParams(-1, dp(activity, 90)));
                    rows.addView(button(activity, "after_input"),
                            new LinearLayout.LayoutParams(dp(activity, 130), dp(activity, 90)));
                    scroll.addView(rows);
                    content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
                    root.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
                    activity.setContentView(root);
                    controller.mount(root, sidebar, content, scroll);
                    scrollRef.set(scroll);
                } catch (Throwable error) {
                    failure.set(error);
                }
            });
            if (failure.get() != null) throw new AssertionError("Cannot mount navigation fixture", failure.get());
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                View back = activity.getWindow().getDecorView().findViewWithTag("provider_details_back");
                assertNotNull(back);
                assertTrue(back.requestFocus());
            });
            awaitFocus(instrumentation, activity, "provider_details_back");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "left_0");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_RIGHT, "right_0");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "right_1");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_UP, "right_0");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_LEFT, "left_0");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_UP, "provider_details_back");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_RIGHT, "header_sources");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "right_0");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_UP, "header_sources");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_LEFT, "provider_details_back");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "left_0");
            for (int i = 1; i < 12; i++) {
                press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "left_" + i);
            }
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_LEFT, "sidebar");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_RIGHT, "left_11");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "search_input");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "after_input");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_UP, "search_input");
            instrumentation.runOnMainSync(() -> {
                EditText editor = (EditText) activity.getCurrentFocus();
                editor.setText("abc");
                editor.setSelection(1);
            });
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_RIGHT, "search_input");
            instrumentation.runOnMainSync(() ->
                    assertEquals("Right moves the caret inside text", 2,
                            ((EditText) activity.getCurrentFocus()).getSelectionEnd()));
            instrumentation.runOnMainSync(() ->
                    assertTrue("Content must scroll to reveal offscreen controls",
                            scrollRef.get().getScrollY() > 0));
            instrumentation.runOnMainSync(() -> {
                View first = activity.getWindow().getDecorView().findViewWithTag("left_0");
                assertNotNull(first);
                assertTrue(first.requestFocus());
            });
            awaitFocus(instrumentation, activity, "left_0");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_UP, "provider_details_back");
            press(instrumentation, activity, KeyEvent.KEYCODE_DPAD_DOWN, "left_0");
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    private static Button button(OrbitShellActivity activity, String tag) {
        Button button = new Button(activity);
        button.setText(tag);
        button.setTag(tag);
        return button;
    }

    private static int dp(OrbitShellActivity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static void press(Instrumentation instrumentation, OrbitShellActivity activity,
            int key, String expected) {
        instrumentation.sendKeyDownUpSync(key);
        awaitFocus(instrumentation, activity, expected);
    }

    private static void awaitFocus(Instrumentation instrumentation, OrbitShellActivity activity,
            String expected) {
        AtomicReference<String> actual = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + 3000;
        do {
            instrumentation.runOnMainSync(() -> {
                View focus = activity.getCurrentFocus();
                actual.set(focus == null ? null : String.valueOf(focus.getTag()));
            });
            if (expected.equals(actual.get())) return;
            SystemClock.sleep(30);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals("Remote focus destination", expected, actual.get());
    }
}
