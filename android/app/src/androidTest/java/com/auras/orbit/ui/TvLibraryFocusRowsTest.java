package com.auras.orbit.ui;

import android.view.View;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class TvLibraryFocusRowsTest {
    @Test public void verticalNavigationTracksColumnsAndHandlesShortRows() throws Exception {
        Method link = OrbitShellActivity.class.getDeclaredMethod("linkTelevisionLibraryFocusRows",
                List.class, int.class, List.class, int.class);
        link.setAccessible(true);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                ArrayList<View> statuses = new ArrayList<>();
                ArrayList<View> collections = new ArrayList<>();
                for (int i = 0; i < 6; i++) statuses.add(new View(
                        InstrumentationRegistry.getInstrumentation().getTargetContext()));
                for (int i = 0; i < 4; i++) collections.add(new View(
                        InstrumentationRegistry.getInstrumentation().getTargetContext()));
                link.invoke(null, statuses, 6, collections, 4);
                assertEquals(collections.get(0).getId(), statuses.get(0).getNextFocusDownId());
                assertEquals(collections.get(3).getId(), statuses.get(5).getNextFocusDownId());
                assertEquals(statuses.get(5).getId(), collections.get(3).getNextFocusUpId());
                link.invoke(null, statuses, 6, collections.subList(0, 1), 4);
                for (View status : statuses) {
                    assertEquals(collections.get(0).getId(), status.getNextFocusDownId());
                }
                statuses.get(5).getOnFocusChangeListener().onFocusChange(statuses.get(5), true);
                assertEquals(statuses.get(5).getId(), collections.get(0).getNextFocusUpId());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }
}
