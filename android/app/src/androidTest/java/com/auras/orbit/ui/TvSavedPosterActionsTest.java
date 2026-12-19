package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class TvSavedPosterActionsTest {
    private int focusableDescendants(View view) {
        if (!(view instanceof ViewGroup)) return 0;
        int count = 0;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.isFocusable()) count++;
            count += focusableDescendants(child);
        }
        return count;
    }

    @Test public void tvPosterUsesLongPressWithoutNestedFocusTarget() throws Exception {
        Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        assertEquals("com.auras.orbit.queuerender", inst.getTargetContext().getPackageName());
        OrbitShellActivity activity = (OrbitShellActivity) inst.startActivitySync(
                new Intent(inst.getTargetContext(), OrbitShellActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Method create = OrbitShellActivity.class.getDeclaredMethod(
                "savedTitlePosterCard", SavedTitle.class, boolean.class, String.class, Runnable.class);
        create.setAccessible(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        inst.runOnMainSync(() -> {
            try {
                SavedTitle title = new SavedTitle("fixture", "fixture", "Fixture", "MOVIE",
                        "https://example.invalid/title", "", "2026", "");
                View tv = (View) create.invoke(activity, title, true, "Remove from list", (Runnable) () -> {});
                assertEquals(0, focusableDescendants(tv));
                assertTrue(tv.isLongClickable());
                View phone = (View) create.invoke(activity, title, false, "Remove from list", (Runnable) () -> {});
                assertTrue(focusableDescendants(phone) > 0);
            } catch (Throwable t) { failure.set(t); }
        });
        activity.finish();
        if (failure.get() != null) throw new AssertionError(failure.get());
    }
}
