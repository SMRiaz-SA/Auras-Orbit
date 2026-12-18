package com.auras.orbit.player;

import android.content.Context;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class TvLinkDiscoveryProviderTableInstrumentationTest {
    private static PlaybackDiscoveryPresentation fixture(int size, int links) throws Exception {
        List<PlaybackDiscoveryPresentation.Row> rows = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            int count = i == 0 ? 1 : i == 5 ? links : 0;
            rows.add(new PlaybackDiscoveryPresentation.Row(
                    i == 0 ? "AllMovieLand (CS3)" : i == 5 ? "StreamPlay (CS3)" : "Provider " + i,
                    i == 0 ? "Complete" : i == 5 ? "Resolving" : "No matching title",
                    "matched", count, count, i == 0));
        }
        Constructor<PlaybackDiscoveryPresentation> ctor = PlaybackDiscoveryPresentation.class
                .getDeclaredConstructor(List.class, int.class, int.class, int.class, int.class);
        ctor.setAccessible(true);
        return ctor.newInstance(rows, 1 + links, 1, 1, size - 2);
    }
    private static void measure(TvLinkDiscoveryView view) {
        DisplayMetrics m = view.getResources().getDisplayMetrics();
        int w = Math.max(m.widthPixels, m.heightPixels), h = Math.min(m.widthPixels, m.heightPixels);
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, w, h);
    }
    @Test public void alignedColumnsReuseRowsAndScroll() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Assume.assumeTrue(context.getPackageManager().hasSystemFeature("android.software.leanback"));
        PlaybackDiscoveryPresentation a = fixture(9, 49), b = fixture(24, 50);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            TvLinkDiscoveryView view = new TvLinkDiscoveryView(context,
                    new PlaybackRequest.MediaMetadata("fixture", "provider", "Fixture", "MOVIE", "2019", "", ""),
                    new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                    "Fixture provider", "Finding links", true, () -> {}, () -> {});
            LinearLayout table = view.findViewWithTag("player_discovery_provider_table");
            assertEquals(View.GONE, table.getVisibility());
            view.updateProviders(a);
            measure(view);
            LinearLayout rows = view.findViewWithTag("player_discovery_provider_rows");
            LinearLayout header = (LinearLayout) table.getChildAt(0);
            assertEquals(9, rows.getChildCount());
            for (int i = 0; i < 9; i++) {
                LinearLayout row = (LinearLayout) rows.getChildAt(i);
                for (int col = 0; col < 3; col++) {
                    assertTrue(row.getChildAt(col).getWidth() > 0);
                    assertEquals(header.getChildAt(col).getLeft(), row.getChildAt(col).getLeft());
                    assertEquals(header.getChildAt(col).getRight(), row.getChildAt(col).getRight());
                }
            }
            LinearLayout first = (LinearLayout) rows.getChildAt(0);
            assertEquals("Complete (cached)", ((TextView) first.getChildAt(1)).getText().toString());
            LinearLayout active = (LinearLayout) rows.getChildAt(5);
            view.updateProviders(b);
            measure(view);
            assertSame(active, rows.getChildAt(5));
            assertEquals("50", ((TextView) active.getChildAt(2)).getText().toString());
            assertEquals(24, rows.getChildCount());
            assertTrue(((ScrollView) table.getParent().getParent()).canScrollVertically(1));
            assertEquals(view.primary.getWidth(), view.back.getWidth());
            Rect bounds = new Rect(0, 0, view.back.getWidth(), view.back.getHeight());
            view.offsetDescendantRectToMyCoords(view.back, bounds);
            assertTrue(new Rect(0, 0, view.getWidth(), view.getHeight()).contains(bounds));
        });
    }
}
