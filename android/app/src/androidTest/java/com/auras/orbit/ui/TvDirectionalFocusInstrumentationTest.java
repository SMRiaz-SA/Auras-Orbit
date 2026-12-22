package com.auras.orbit.ui;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class TvDirectionalFocusInstrumentationTest {
    @Test public void nestedRailHeadingIsReachableAndReturnsToTheSameCard() throws Exception {
        verifyNestedRailDirection(false);
    }

    @Test public void rtlRailAndSidebarNavigateInBothDirections() throws Exception {
        verifyNestedRailDirection(true);
    }

    private void verifyNestedRailDirection(boolean rtl) throws Exception {
        Instrumentation i = InstrumentationRegistry.getInstrumentation();
        assertTrue("isolated TV test application required",
                java.util.Arrays.asList("com.auras.orbit.meta", "com.auras.orbit.queuerender")
                        .contains(i.getTargetContext().getPackageName()));
        OrbitShellActivity activity = (OrbitShellActivity) i.startActivitySync(
                new Intent(i.getTargetContext(), OrbitShellActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            Field field = OrbitShellActivity.class.getDeclaredField("tvDirectionalFocus");
            field.setAccessible(true);
            TvDirectionalFocusController controller = (TvDirectionalFocusController) field.get(activity);
            i.runOnMainSync(() -> {
                LinearLayout root = new LinearLayout(activity);
                root.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
                LinearLayout sidebar = new LinearLayout(activity);
                Button nav = new Button(activity);
                nav.setTag("nav");
                nav.setSelected(true);
                sidebar.addView(nav);
                root.addView(sidebar, new LinearLayout.LayoutParams(150, -1));
                LinearLayout content = new LinearLayout(activity);
                content.setOrientation(LinearLayout.VERTICAL);
                RecyclerView outer = new RecyclerView(activity);
                outer.setLayoutManager(new LinearLayoutManager(activity));
                outer.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    @Override public int getItemCount() { return 1; }
                    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                        LinearLayout row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.VERTICAL);
                        row.setLayoutParams(new RecyclerView.LayoutParams(-1, 400));
                        Button heading = new Button(activity);
                        heading.setTag("view_all");
                        row.addView(heading, new LinearLayout.LayoutParams(200, 80));
                        RecyclerView rail = new RecyclerView(activity);
                        rail.setLayoutManager(new LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false));
                        rail.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                            @Override public int getItemCount() { return 4; }
                            @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup p, int t) {
                                Button card = new Button(activity);
                                card.setLayoutParams(new RecyclerView.LayoutParams(200, 160));
                                return new RecyclerView.ViewHolder(card) {};
                            }
                            @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                                holder.itemView.setTag("card_" + position);
                            }
                        });
                        row.addView(rail, new LinearLayout.LayoutParams(-1, 220));
                        return new RecyclerView.ViewHolder(row) {};
                    }
                    @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {}
                });
                content.addView(outer, new LinearLayout.LayoutParams(-1, -1));
                root.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
                activity.setContentView(root);
                controller.mount(root, sidebar, content, outer);
            });
            i.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            i.waitForIdleSync();
            i.runOnMainSync(() -> {
                View card = activity.getWindow().getDecorView().findViewWithTag("card_1");
                assertNotNull(card);
                assertTrue(card.requestFocus());
            });
            awaitFocus(i, activity, "card_1");
            press(i, activity, KeyEvent.KEYCODE_DPAD_UP, "view_all");
            press(i, activity, KeyEvent.KEYCODE_DPAD_DOWN, "card_1");
            int start = rtl ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
            int end = rtl ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
            press(i, activity, start, "card_0");
            press(i, activity, start, "nav");
            press(i, activity, end, "card_0");
            press(i, activity, end, "card_1");
        } finally {
            i.runOnMainSync(activity::finish);
        }
    }

    @Test public void remoteVerticalAnchorSurvivesShortAndVirtualizedRows() throws Exception {
        Instrumentation i = InstrumentationRegistry.getInstrumentation();
        assertTrue("isolated debug or queue-render application required",
                java.util.Arrays.asList("com.auras.orbit.meta", "com.auras.orbit.queuerender")
                        .contains(i.getTargetContext().getPackageName()));
        OrbitShellActivity activity = (OrbitShellActivity)i.startActivitySync(
                new Intent(i.getTargetContext(),OrbitShellActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            Field controllerField = OrbitShellActivity.class.getDeclaredField("tvDirectionalFocus");
            controllerField.setAccessible(true);
            TvDirectionalFocusController controller = (TvDirectionalFocusController)controllerField.get(activity);
            Field tv = OrbitShellActivity.class.getDeclaredField("isTelevision");
            tv.setAccessible(true);
            assertTrue("existing TV emulator required",tv.getBoolean(activity));
            i.runOnMainSync(() -> {
                LinearLayout root = new LinearLayout(activity);
                root.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout sidebar = new LinearLayout(activity);
                sidebar.setOrientation(LinearLayout.VERTICAL);
                Button nav = new Button(activity); nav.setText("Home"); nav.setTag("nav_HOME");
                sidebar.addView(nav);
                root.addView(sidebar,new LinearLayout.LayoutParams(150,-1));
                LinearLayout content = new LinearLayout(activity);
                content.setOrientation(LinearLayout.VERTICAL);
                RecyclerView viewport = new RecyclerView(activity);
                viewport.setLayoutManager(new LinearLayoutManager(activity,RecyclerView.VERTICAL,false));
                viewport.setItemAnimator(null);
                viewport.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    { setHasStableIds(true); }
                    @Override public long getItemId(int p) { return p+1L; }
                    @Override public int getItemCount() { return 5; }
                    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent,int type) {
                        LinearLayout row = new LinearLayout(activity);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setLayoutParams(new RecyclerView.LayoutParams(-1,320));
                        return new RecyclerView.ViewHolder(row){};
                    }
                    @Override public void onBindViewHolder(RecyclerView.ViewHolder holder,int position) {
                        LinearLayout row = (LinearLayout)holder.itemView;
                        row.removeAllViews();
                        int n = position == 1 ? 1 : 4;
                        for(int col=0;col<n;col++){
                            Button button = new Button(activity);
                            button.setText(position+":"+col);
                            button.setTag("cell_"+position+"_"+col);
                            row.addView(button,new LinearLayout.LayoutParams(240,180));
                        }
                    }
                });
                content.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
                root.addView(content,new LinearLayout.LayoutParams(0,-1,1));
                activity.setContentView(root);
                controller.mount(root,sidebar,content,viewport);
            });
            i.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            i.waitForIdleSync();
            i.runOnMainSync(() -> {
                View v = activity.getWindow().getDecorView().findViewWithTag("cell_0_2");
                assertNotNull(v); assertTrue(v.requestFocus());
            });
            awaitFocus(i,activity,"cell_0_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_DOWN,"cell_1_0");
            press(i,activity,KeyEvent.KEYCODE_DPAD_DOWN,"cell_2_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_DOWN,"cell_3_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_DOWN,"cell_4_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_UP,"cell_3_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_UP,"cell_2_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_UP,"cell_1_0");
            press(i,activity,KeyEvent.KEYCODE_DPAD_UP,"cell_0_2");
            press(i,activity,KeyEvent.KEYCODE_DPAD_RIGHT,"cell_0_3");
            press(i,activity,KeyEvent.KEYCODE_DPAD_RIGHT,"cell_0_3");
            press(i,activity,KeyEvent.KEYCODE_DPAD_DOWN,"cell_1_0");
            press(i,activity,KeyEvent.KEYCODE_DPAD_DOWN,"cell_2_3");
        } finally {
            i.runOnMainSync(activity::finish);
        }
    }

    private static void press(Instrumentation i,OrbitShellActivity activity,int key,String tag) {
        i.sendKeyDownUpSync(key);
        awaitFocus(i,activity,tag);
    }

    private static void awaitFocus(Instrumentation i,OrbitShellActivity a,String expected) {
        AtomicReference<String> actual = new AtomicReference<>("");
        long until = SystemClock.elapsedRealtime()+3000;
        do {
            i.runOnMainSync(() -> {
                View focus = a.getCurrentFocus();
                actual.set(focus == null ? "NONE" : String.valueOf(focus.getTag()));
            });
            if(expected.equals(actual.get())) return;
            SystemClock.sleep(25);
        } while(SystemClock.elapsedRealtime()<until);
        assertEquals("remote focus destination",expected,actual.get());
    }
}
