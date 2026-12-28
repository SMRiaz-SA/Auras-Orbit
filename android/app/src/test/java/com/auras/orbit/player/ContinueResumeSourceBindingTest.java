package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDescriptor;
import com.auras.orbit.providers.ResolvedProviderTarget;
import org.junit.Test;

public final class ContinueResumeSourceBindingTest {
    @Test public void fingerprintIsStableAcrossUrlRefreshAndMetadataSpacing() {
        PlaybackRequest.Source first = source("first", "https://cdn-a.example/one.m3u8",
                "Sintel 1080p", "StreamPlay", 1080, "HLS");
        PlaybackRequest.Source refreshed = source("refreshed", "https://cdn-b.example/two.m3u8",
                "  SINTEL   1080P ", "streamplay", 1080, "hls");

        assertEquals(first.stableProviderLinkFingerprint(),
                refreshed.stableProviderLinkFingerprint());
        assertTrue(first.stableProviderLinkFingerprint().matches("pl1-[0-9a-f]{64}"));
        assertFalse(first.stableProviderLinkFingerprint().contains("cdn-a"));
    }

    @Test public void missingOrAmbiguousFingerprintRequiresExplicitSelection() {
        PlaybackRequest.Source first = source("first", "https://cdn.example/one.m3u8",
                "Sintel 1080p", "StreamPlay", 1080, "HLS");
        PlaybackRequest.Source duplicate = source("duplicate", "https://cdn.example/two.m3u8",
                "Sintel 1080p", "StreamPlay", 1080, "HLS");

        assertNull(ContinueResumeTarget.uniquePinnedSource(
                Arrays.asList(first, duplicate), "fixture-provider", first.stableProviderLinkFingerprint()));
        assertNull(ContinueResumeTarget.uniquePinnedSource(
                Collections.singletonList(first), "fixture-provider", ""));
        assertNull(ContinueResumeTarget.uniquePinnedSource(
                Collections.singletonList(first), "fixture-provider", "pl1-" + repeat('0', 64)));
    }

    @Test public void unrelatedPlayableSameProviderAlternateCannotBecomeAutomaticResumeSource() {
        PlaybackRequest.Source pinned = source("pinned", "https://cdn.example/sintel.m3u8",
                "Sintel 1080p", "StreamPlay", 1080, "HLS");
        PlaybackRequest.Source unrelatedPlayable = source("alternate",
                "https://cdn.example/aagmaal.mp4", "Aagmaal.Pink", "StreamPlay", 720, "MP4");
        String fingerprint = pinned.stableProviderLinkFingerprint();

        assertNotNull(ContinueResumeTarget.uniquePinnedSource(
                Arrays.asList(unrelatedPlayable, pinned), "fixture-provider", fingerprint));
        assertSame(pinned, ContinueResumeTarget.uniquePinnedSource(
                Arrays.asList(unrelatedPlayable, pinned), "fixture-provider", fingerprint));
        assertTrue(ContinueResumeTarget.isAllowedAutomaticPinnedSource(
                pinned, "fixture-provider", fingerprint));
        assertFalse(ContinueResumeTarget.isAllowedAutomaticPinnedSource(
                unrelatedPlayable, "fixture-provider", fingerprint));
        assertFalse(ContinueResumeTarget.isUniquePinnedSource(
                Arrays.asList(unrelatedPlayable, pinned), unrelatedPlayable,
                "fixture-provider", fingerprint));
    }

    @Test public void sameFingerprintFromAnotherOwnedProviderCannotMatchResumeOwner() {
        PlaybackRequest.Source savedOwnerSource = source("saved", "https://one.example/video.m3u8",
                "Same label", "Same source", 1080, "HLS");
        savedOwnerSource.playbackOwner = ownedTarget("saved-provider");
        PlaybackRequest.Source otherProviderCollision = source("other", "https://two.example/video.m3u8",
                "Same label", "Same source", 1080, "HLS");
        otherProviderCollision.playbackOwner = ownedTarget("other-provider");
        String fingerprint = savedOwnerSource.stableProviderLinkFingerprint();

        assertEquals(fingerprint, otherProviderCollision.stableProviderLinkFingerprint());
        assertNull(ContinueResumeTarget.uniquePinnedSource(Collections.singletonList(
                otherProviderCollision), "saved-provider", fingerprint));
        assertSame(savedOwnerSource, ContinueResumeTarget.uniquePinnedSource(
                Arrays.asList(otherProviderCollision, savedOwnerSource), "saved-provider", fingerprint));
        assertFalse(ContinueResumeTarget.isUniquePinnedSource(
                Arrays.asList(otherProviderCollision, savedOwnerSource), otherProviderCollision,
                "saved-provider", fingerprint));
    }

    @Test public void manualOtherOwnerChoicePinsRuntimeRefreshButNotSavedOwnerProgress() {
        PlaybackRequest.Source initiallySavedProvider = source("saved", "https://p.example/one.m3u8",
                "Same label", "Same source", 1080, "HLS");
        initiallySavedProvider.playbackOwner = ownedTarget("provider-p");
        PlaybackRequest.Source manuallyChosenProvider = source("chosen", "https://q.example/one.m3u8",
                "Same label", "Same source", 1080, "HLS");
        manuallyChosenProvider.playbackOwner = ownedTarget("provider-q");

        String persistedProviderId = ContinueResumeTarget.providerIdForSource(
                initiallySavedProvider, "provider-p");
        String persistedFingerprint = initiallySavedProvider.stableProviderLinkFingerprint();
        String nextProviderId = ContinueResumeTarget.providerIdForSource(
                manuallyChosenProvider, persistedProviderId);
        String nextFingerprint = manuallyChosenProvider.stableProviderLinkFingerprint();
        PlaybackRequest.Source refreshedP = source("p-refresh", "https://p.example/two.m3u8",
                "Same label", "Same source", 1080, "HLS");
        refreshedP.playbackOwner = ownedTarget("provider-p");
        PlaybackRequest.Source refreshedQ = source("q-refresh", "https://q.example/two.m3u8",
                "Same label", "Same source", 1080, "HLS");
        refreshedQ.playbackOwner = ownedTarget("provider-q");

        assertEquals("provider-q", nextProviderId);
        assertEquals(refreshedP.stableProviderLinkFingerprint(), nextFingerprint);
        assertNull(ContinueResumeTarget.fingerprintForProgressSource(
                manuallyChosenProvider, persistedProviderId));
        assertEquals("provider-p", persistedProviderId);
        assertEquals(initiallySavedProvider.stableProviderLinkFingerprint(), persistedFingerprint);
        assertSame(refreshedQ, ContinueResumeTarget.uniquePinnedSource(
                Arrays.asList(refreshedP, refreshedQ), nextProviderId, nextFingerprint));
        assertFalse(ContinueResumeTarget.isUniquePinnedSource(
                Arrays.asList(refreshedP, refreshedQ), refreshedP, nextProviderId, nextFingerprint));
    }

    private static PlaybackRequest.Source source(String id, String uri, String name,
            String source, int quality, String format) {
        PlaybackRequest.Source candidate = new PlaybackRequest.Source(id, name, uri, "",
                Collections.emptyMap(), Collections.emptyList());
        candidate.setProviderLinkMetadata(name, source, quality, format, "Fixture Provider");
        return candidate;
    }

    private static ResolvedProviderTarget ownedTarget(String providerId) {
        MediaProvider provider = new MediaProvider() {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor(providerId, providerId, false, false,
                        false, true, true, true, false);
            }
            @Override public String profileScopeId() { return "resume-source-test-profile"; }
            @Override public boolean isRegistrationCurrent() { return true; }
        };
        return new ResolvedProviderTarget(provider, "resume-source-test-profile", "in-process-fixture");
    }

    private static String repeat(char value, int count) {
        char[] values = new char[count];
        Arrays.fill(values, value);
        return new String(values);
    }
}
