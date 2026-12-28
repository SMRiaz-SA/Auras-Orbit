package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.auras.orbit.providers.ProviderLinkCandidate;
import com.auras.orbit.providers.ProviderLinkResult;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;

@RunWith(AndroidJUnit4.class)
public final class ProviderTorrentLinkInstrumentationTest {
    private static final String BTIH = "0123456789abcdef0123456789abcdef01234567";

    @Test public void magnetCandidateIsKeptAsProviderSourceForPlayerConsentFlow() {
        String magnet = "magnet:?xt=urn:btih:" + BTIH;
        ProviderLinkCandidate candidate = candidate("MAGNET", magnet,
                Collections.emptyMap());

        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile",
                new PlaybackRequest.MediaMetadata("movie", "provider", "Movie", "MOVIE",
                        "2024", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                new ProviderLinkResult(true, Collections.singletonList(candidate),
                        Collections.emptyList(), ""), "Provider", 0L);

        assertEquals(1, request.sources.size());
        assertEquals(magnet, request.sources.get(0).uri);
        assertTrue(OrbitTorrentEngine.isValidMagnetSource(request.sources.get(0).uri));
    }

    @Test public void torrentTypedMagnetUsesSameValidatedRoute() {
        String magnet = "magnet:?xt=urn:btih:" + BTIH + "&index=2";
        ProviderLinkCandidate candidate = candidate("TORRENT", magnet,
                Collections.emptyMap());

        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile",
                new PlaybackRequest.MediaMetadata("movie", "provider", "Movie", "MOVIE",
                        "2024", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                new ProviderLinkResult(true, Collections.singletonList(candidate),
                        Collections.emptyList(), ""), "Provider", 0L);

        assertEquals(magnet, request.sources.get(0).uri);
    }

    @Test public void httpsTorrentMetainfoRetainsTypedRouteAndProviderHeaders() {
        ProviderLinkCandidate candidate = candidate("TORRENT",
                "https://provider.example/title.torrent",
                Collections.singletonMap("Authorization", "provider-secret"));
        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile",
                new PlaybackRequest.MediaMetadata("movie", "provider", "Movie", "MOVIE",
                        "2024", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                new ProviderLinkResult(true, Collections.singletonList(candidate),
                        Collections.emptyList(), ""), "Provider", 0L);

        assertEquals(1, request.sources.size());
        assertEquals("https://provider.example/title.torrent", request.sources.get(0).uri);
        assertEquals("application/x-bittorrent", request.sources.get(0).mimeType);
        assertEquals("provider-secret", request.sources.get(0).headers.get("Authorization"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void magnetCandidateCannotCarryProviderHttpCredentials() {
        ProviderLinkCandidate candidate = candidate("MAGNET", "magnet:?xt=urn:btih:" + BTIH,
                Collections.singletonMap("Authorization", "provider-secret"));
        PlaybackRequest.fromProviderLinkResult("profile",
                new PlaybackRequest.MediaMetadata("movie", "provider", "Movie", "MOVIE",
                        "2024", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                new ProviderLinkResult(true, Collections.singletonList(candidate),
                        Collections.emptyList(), ""), "Provider", 0L);
    }

    @Test(expected = IllegalArgumentException.class)
    public void malformedMagnetIsRejectedBeforePlayback() {
        ProviderLinkCandidate candidate = candidate("MAGNET", "magnet:?xt=urn:btih:local-host",
                Collections.emptyMap());
        PlaybackRequest.fromProviderLinkResult("profile",
                new PlaybackRequest.MediaMetadata("movie", "provider", "Movie", "MOVIE",
                        "2024", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                new ProviderLinkResult(true, Collections.singletonList(candidate),
                        Collections.emptyList(), ""), "Provider", 0L);
    }

    private static ProviderLinkCandidate candidate(String type, String uri,
            java.util.Map<String, String> headers) {
        return new ProviderLinkCandidate("candidate", "Torrent", "Provider", uri, "",
                1080, type, "", headers, Collections.emptyList(), null, "", "");
    }
}
