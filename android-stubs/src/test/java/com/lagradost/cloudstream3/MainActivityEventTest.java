package com.lagradost.cloudstream3;

import com.lagradost.cloudstream3.utils.Event;
import org.junit.Test;
import static org.junit.Assert.*;

public class MainActivityEventTest {
    @Test public void companionExposesBookmarkEventWithPluginDescriptor() throws Exception {
        assertEquals(Event.class, MainActivity.Companion.getClass()
                .getMethod("getBookmarksUpdatedEvent").getReturnType());
        assertNotNull(MainActivity.Companion.getBookmarksUpdatedEvent());
        assertSame(MainActivity.Companion.getBookmarksUpdatedEvent(), MainActivity.Companion.getBookmarksUpdatedEvent());
        assertEquals(Event.class, MainActivity.Companion.getClass()
                .getMethod("getReloadLibraryEvent").getReturnType());
        assertNotNull(MainActivity.Companion.getReloadLibraryEvent());
    }
}
