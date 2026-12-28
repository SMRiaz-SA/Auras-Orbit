package com.auras.orbit.player;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class PlayerNavigationStyleInstrumentationTest {
    @Test public void phoneTargetsDoNotOverlapAndAllRipplesAre32Dp() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> check(false, 3));
    }

    @Test public void televisionTargetsAndFocusOverlaysMatchForAllFourActions() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> check(true, 4));
    }

    private Bitmap render(View view) {
        Bitmap image = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(image));
        return image;
    }

    private void check(boolean tv, int count) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        int target = PlayerNavigationStyle.dp(context, tv ? 32 : 48);
        int visual = PlayerNavigationStyle.dp(context, 32);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        AtomicInteger activated = new AtomicInteger(-1);
        FrameLayout[] controls = new FrameLayout[count];
        for (int i = 0; i < count; i++) {
            final int index = i;
            controls[i] = PlayerNavigationStyle.create(context, tv, "Action " + i,
                    v -> activated.set(index));
            row.addView(controls[i], PlayerNavigationStyle.layout(context, tv, i == 0 ? 5 : 0, 6));
        }
        row.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());
        for (int i = 0; i < count; i++) {
            FrameLayout control = controls[i];
            assertEquals(target, control.getWidth());
            assertEquals(target, control.getHeight());
            assertTrue(control.isClickable());
            assertTrue(control.isFocusable());
            if (i > 0) assertTrue(controls[i-1].getRight() <= control.getLeft());
            render(control).recycle();
            if (tv) {
                control.setFocusableInTouchMode(true);
                assertTrue(control.requestFocus());
                assertEquals(1.13f, control.getScaleX(), .001f);
                assertEquals(1.13f, control.getScaleY(), .001f);
                Bitmap focused = render(control);
                assertEquals(PlayerNavigationStyle.TV_FOCUS_COLOR,
                        focused.getPixel(target / 2, target / 2));
                assertEquals(Color.TRANSPARENT, focused.getPixel(0, 0));
                focused.recycle();
                GradientDrawable background = (GradientDrawable) control.getBackground();
                assertEquals(PlayerNavigationStyle.TV_FOCUS_COLOR, background.getColor().getDefaultColor());
                assertEquals(visual, background.getBounds().width());
                assertEquals(visual, background.getBounds().height());
                assertTrue(control.performClick());
                assertEquals(i, activated.get());
                control.clearFocus();
            } else {
                assertTrue(control.getBackground() instanceof InsetDrawable);
                InsetDrawable inset = (InsetDrawable) control.getBackground();
                assertTrue(inset.getDrawable() instanceof RippleDrawable);
                Rect bounds = inset.getDrawable().getBounds();
                assertEquals(visual, bounds.width());
                assertEquals(visual, bounds.height());
                assertEquals(target / 2f, bounds.exactCenterX(), .5f);
                assertEquals(target / 2f, bounds.exactCenterY(), .5f);
                assertEquals(1f, control.getScaleX(), .001f);
                // A touch outside the 32dp visual ripple but inside the 48dp target.
                long time = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 1, target / 2f, 0);
                MotionEvent up = MotionEvent.obtain(time, time + 30, MotionEvent.ACTION_UP, 1, target / 2f, 0);
                try {
                    assertTrue(control.dispatchTouchEvent(down));
                    assertTrue("edge touch presses the entire accessible target", control.isPressed());
                    assertTrue(control.dispatchTouchEvent(up));
                } finally {
                    down.recycle(); up.recycle();
                }
                // A detached fixture may queue the click until attachment; independently
                // verify the same production callback and accessible action.
                assertTrue(control.performClick());
                assertEquals(i, activated.get());
            }
        }
        System.out.println("PLAYER_NAV_STYLE tv=" + tv + " controls=" + count
                + " targetPx=" + target + " visualPx=" + visual);
    }
}
