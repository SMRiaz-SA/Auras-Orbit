package com.auras.orbit.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TorrentPlaybackPreferencesInstrumentationTest {
    @Test public void permissionIsAppWideAndDisabledByDefaultAfterReset() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

        assertTrue(TorrentPlaybackPreferences.setEnabled(context, false));
        assertFalse(TorrentPlaybackPreferences.isEnabled(context));
        assertTrue(TorrentPlaybackPreferences.setEnabled(context, true));
        assertTrue(TorrentPlaybackPreferences.isEnabled(context.getApplicationContext()));
        assertTrue(TorrentPlaybackPreferences.setEnabled(context, false));
        assertFalse(TorrentPlaybackPreferences.isEnabled(context));
    }
}
