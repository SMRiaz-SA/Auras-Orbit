package com.auras.orbit.stremio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.auras.orbit.player.OrbitTorrentEngine;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;

@RunWith(AndroidJUnit4.class)
public final class StremioTorrentMappingInstrumentationTest {
    private static final String BTIH = "0123456789abcdef0123456789abcdef01234567";

    @Test public void infoHashAndFileIndexBecomeValidatedMagnetWithoutStartingEngine() {
        StremioModels.Stream stream = new StremioModels.Stream("Torrent", "1080p", "",
                null, null, null, BTIH, 3, Collections.emptyList(), null,
                Collections.emptyList(), "", false);

        String magnet = StremioPlaybackMapper.toTorrentMagnet(stream);

        assertEquals("magnet:?xt=urn:btih:" + BTIH + "&index=3", magnet);
        assertTrue(OrbitTorrentEngine.isValidMagnetSource(magnet));
    }

    @Test public void malformedHashDoesNotCreateTorrentCandidate() {
        StremioModels.Stream stream = new StremioModels.Stream("Torrent", "", "",
                null, null, null, "local-host", 0, Collections.emptyList(), null,
                Collections.emptyList(), "", false);

        assertNull(StremioPlaybackMapper.toTorrentMagnet(stream));
    }

    @Test public void directMagnetUrlIsKeptAsValidatedInput() {
        String magnet = "magnet:?xt=urn:btih:" + BTIH;
        StremioModels.Stream stream = new StremioModels.Stream("Torrent", "", "",
                magnet, null, null, null, null, Collections.emptyList(), null,
                Collections.emptyList(), "", false);

        assertEquals(magnet, StremioPlaybackMapper.toTorrentMagnet(stream));
    }
}
