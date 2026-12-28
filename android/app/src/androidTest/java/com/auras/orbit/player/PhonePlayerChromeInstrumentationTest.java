package com.auras.orbit.player;

import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class PhonePlayerChromeInstrumentationTest {
    @Test public void headerKeepsFullTouchTargetsAndAdaptsToNarrowWidths() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            PhonePlayerChrome.Header header = new PhonePlayerChrome.Header(context);
            LinearLayout identity = new LinearLayout(context);
            TextView title = new TextView(context);
            title.setText("A long film title");
            identity.addView(title, new LinearLayout.LayoutParams(-2, dp(context, 48)));
            header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
            HorizontalScrollView scroll = new HorizontalScrollView(context);
            LinearLayout tools = new LinearLayout(context);
            for (int i = 0; i < 7; i++) {
                Button action = new Button(context);
                action.setText("Tool " + i);
                tools.addView(action, new LinearLayout.LayoutParams(dp(context, 80), dp(context, 48)));
            }
            scroll.addView(tools, new HorizontalScrollView.LayoutParams(-2, -1));
            header.addView(scroll, new LinearLayout.LayoutParams(-1, dp(context, 48)));
            for (int width : new int[]{920, 640, 480, 360, 920}) {
                int pixels = dp(context, width);
                header.measure(View.MeasureSpec.makeMeasureSpec(pixels, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dp(context, 140), View.MeasureSpec.AT_MOST));
                header.layout(0, 0, pixels, header.getMeasuredHeight());
                assertEquals(width >= 788 ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL,
                        header.getOrientation());
                assertTrue(identity.getMeasuredWidth() > 0);
                assertTrue(scroll.getRight() <= pixels);
                for (int i = 0; i < tools.getChildCount(); i++) {
                    assertTrue(tools.getChildAt(i).getWidth() >= dp(context,48));
                    assertTrue(tools.getChildAt(i).getHeight() >= dp(context,48));
                }
                if (width < 560) assertTrue("the narrow tool strip is scrollable",
                        tools.getWidth() > scroll.getWidth());
            }
        });
    }
    @Test public void rectangularActionBackgroundContainsDynamicLabelsAndKeepsPadding() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
            Button button=new Button(context);
            button.setLayoutParams(new LinearLayout.LayoutParams(-2,dp(context,48)));
            button.setAllCaps(false);
            button.setTextSize(12);
            button.setTextColor(android.graphics.Color.WHITE);
            button.setMinimumWidth(dp(context,48));
            PhonePlayerChrome.styleAction(button,false,10);
            PhonePlayerChrome.actionIcon(button,"sources",android.graphics.Color.WHITE);
            for(String text : new String[]{"Sources · 1","Sources · 77","Sources · 123","Sources · 1234"}) {
                button.setText(text);
                button.measure(View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED),
                        View.MeasureSpec.makeMeasureSpec(dp(context,48),View.MeasureSpec.EXACTLY));
                button.layout(0,0,button.getMeasuredWidth(),button.getMeasuredHeight());
                int w=button.getWidth(),h=button.getHeight();
                assertEquals(dp(context,10),button.getPaddingLeft());
                assertEquals(dp(context,10),button.getPaddingRight());
                assertTrue(button.getPaint().measureText(text)<=w-button.getCompoundPaddingLeft()
                        -button.getCompoundPaddingRight()+1);
                android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(w,h,
                        android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas=new android.graphics.Canvas(bitmap);
                button.getBackground().setBounds(0,0,w,h);
                button.getBackground().draw(canvas);
                int top=dp(context,7);
                assertEquals("top touch inset stays transparent",0,
                        android.graphics.Color.alpha(bitmap.getPixel(0,top-1)));
                int color=bitmap.getPixel(0,top);
                assertTrue("square upper left has visible fill",android.graphics.Color.alpha(color)>0);
                assertEquals("square upper right reaches full measured width",color,bitmap.getPixel(w-1,top));
                assertEquals("square lower left is filled",color,bitmap.getPixel(0,h-top-1));
                bitmap.recycle();
            }
        });
    }

    private static int dp(Context context, int value) { return PhonePlayerChrome.dp(context,value); }
}
