package com.auras.orbit.player;

import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Regression coverage for provider magnets carrying extra metadata fields. */
@RunWith(AndroidJUnit4.class)
public final class OrbitTorrentMagnetCompatibilityInstrumentationTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:508749B5B6794FB5C38FF7DE55EA903B359709D9"
            + "&dn=Viewpoint+%282026%29+%5B720p%5D+%5BYTS.GG%5D"
            + "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce"
            + "&tr=udp%3A%2F%2Ftracker.dler.org%3A6969%2Fannounce"
            + "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce"
            + "&tr=https%3A%2F%2Ftracker.moeblog.cn%3A443%2Fannounce"
            + "&dk=x4AQT0wRfajRvFg4turj9Ey17wdPQFDaFEC9cKgeL1tPwuk0"
            + "&tr=https%3A%2F%2Ftracker.zhuqiy.com%3A443%2Fannounce";

    @Test public void acceptsBtihMagnetWithUnrelatedMetadata() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue("valid BTIH magnet with an extra metadata field was rejected",
                OrbitTorrentEngine.isValidSource(context, MAGNET));
    }
}
