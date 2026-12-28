package com.auras.orbit.providers;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Collections;

public final class ProviderLinkLabelFormatterTest {
    @Test
    public void unknownQualitySentinelIsNotDisplayedAsResolution() {
        ProviderLinkCandidate candidate = new ProviderLinkCandidate("unknown-quality",
                "The Movie", "FastHost", "https://media.example/movie.mp4", "", 400,
                "VIDEO", "", Collections.emptyMap());

        ProviderLinkLabelFormatter.DisplayParts display = ProviderLinkLabelFormatter.format(
                candidate, "StreamPlay");

        assertEquals("The Movie - MP4", display.mainLabel);
        assertEquals("", display.quality);
    }
}
