package com.auras.orbit.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** Keep navigation hit targets independent of their visible feedback. */
final class PlayerNavigationStyle {
    static final int VISUAL_DP = 32;
    static final int PHONE_TARGET_DP = 48;
    static final int ICON_DP = 20;
    static final float TV_FOCUS_SCALE = 1.13f;
    static final int TV_FOCUS_COLOR = 0xFF343B40;

    private PlayerNavigationStyle() {}

    static int dp(Context context, int size) {
        return Math.round(size * context.getResources().getDisplayMetrics().density);
    }

    static LinearLayout.LayoutParams layout(Context context, boolean television, int left, int right) {
        int size = dp(context, television ? VISUAL_DP : PHONE_TARGET_DP);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
        params.leftMargin = dp(context, left);
        params.rightMargin = dp(context, right);
        return params;
    }

    static FrameLayout create(Context context, boolean television, String description,
            View.OnClickListener action) {
        FrameLayout control = new FrameLayout(context);
        control.setContentDescription(description);
        control.setClickable(true);
        control.setFocusable(true);
        control.setOnClickListener(action);
        if (television) {
            control.setBackground(oval(Color.TRANSPARENT));
            control.setForeground(ripple());
            control.setOnFocusChangeListener((view, focused) -> {
                view.setBackground(oval(focused ? TV_FOCUS_COLOR : Color.TRANSPARENT));
                view.setScaleX(focused ? TV_FOCUS_SCALE : 1f);
                view.setScaleY(focused ? TV_FOCUS_SCALE : 1f);
            });
        } else {
            int extra = dp(context, PHONE_TARGET_DP) - dp(context, VISUAL_DP);
            int start = extra / 2;
            int end = extra - start;
            control.setBackground(new InsetDrawable(ripple(), start, start, end, end));
            // The insets affect only the visible feedback, not the hit area or glyph.
            control.setPadding(0, 0, 0, 0);
        }
        return control;
    }

    private static RippleDrawable ripple() {
        return new RippleDrawable(ColorStateList.valueOf(0x80FFFFFF), null, oval(Color.WHITE));
    }

    private static GradientDrawable oval(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        return shape;
    }
}
