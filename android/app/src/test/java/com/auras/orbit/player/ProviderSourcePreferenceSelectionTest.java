package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;

import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.providers.ProviderLinkCandidate;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ProviderSourcePreferenceSelectionTest {
    @Test
    public void latePreferredLinkBecomesDefaultUnlessUserPickedAnotherSource() {
        ProviderLinkCandidate vidlink = link("vidlink", "Vidlink", 1080, "vidlink.mp4");
        ProviderLinkCandidate driftly = link("driftly", "Driftly", 2160, "driftly.m3u8");
        ProviderLinkResult early = new ProviderLinkResult(false,
                Collections.singletonList(vidlink), Collections.emptyList(), "");
        Set<String> earlySourceIds = Collections.singleton("provider-source-0");
        assertEquals("provider-source-0", ProviderSourcePreferenceSelection.selectDefaultSourceId(
                early, earlySourceIds, "Driftly", 2160, "provider-source-0", false));

        ProviderLinkResult complete = new ProviderLinkResult(true,
                Arrays.asList(vidlink, driftly), Collections.emptyList(), "");
        Set<String> completeSourceIds = new HashSet<>(
                Arrays.asList("provider-source-0", "provider-source-1"));
        assertEquals("provider-source-1", ProviderSourcePreferenceSelection.selectDefaultSourceId(
                complete, completeSourceIds, "Driftly", 2160, "provider-source-0", false));
        assertEquals("an explicit source choice remains selected", "provider-source-0",
                ProviderSourcePreferenceSelection.selectDefaultSourceId(complete,
                        completeSourceIds, "Driftly", 2160, "provider-source-0", true));
    }

    @Test
    public void queuedProgressiveSnapshotSelectsLatePreferenceWithoutOverridingManualOrFallback() {
        ProviderLinkCandidate vidlink = link("vidlink", "Vidlink", 1080, "vidlink.mp4");
        ProviderLinkCandidate driftly = link("driftly", "Driftly", 2160, "driftly.m3u8");
        ProviderLinkResult provisional = new ProviderLinkResult(false,
                Collections.singletonList(vidlink), Collections.emptyList(), "");
        Set<String> provisionalIds = Collections.singleton("provider-source-0");
        String provisionalDefault = ProviderSourcePreferenceSelection.selectDefaultSourceId(
                provisional, provisionalIds, "Driftly", 2160, "provider-source-0", false);

        ProviderLinkResult laterSnapshot = new ProviderLinkResult(true,
                Arrays.asList(vidlink, driftly), Collections.emptyList(), "");
        Set<String> retainedIds = new HashSet<>(
                Arrays.asList("provider-source-0", "provider-source-1"));
        assertEquals("provider-source-1",
                ProviderSourcePreferenceSelection.selectProgressiveDefaultSourceId(
                        laterSnapshot, retainedIds, "Driftly", 2160, provisionalDefault,
                        provisionalDefault, false));
        assertEquals("provider-source-0",
                ProviderSourcePreferenceSelection.selectProgressiveDefaultSourceId(
                        laterSnapshot, retainedIds, "Driftly", 2160, provisionalDefault,
                        provisionalDefault, true));
        assertEquals("provider-source-0",
                ProviderSourcePreferenceSelection.selectProgressiveDefaultSourceId(
                        laterSnapshot, retainedIds, "Driftly", 2160, provisionalDefault,
                        "provider-source-2", false));
    }

    private static ProviderLinkCandidate link(String id, String source, int quality, String file) {
        return new ProviderLinkCandidate(id, source, source,
                "https://media.example/" + file, "", quality, "VIDEO", "",
                Collections.emptyMap());
    }
}
