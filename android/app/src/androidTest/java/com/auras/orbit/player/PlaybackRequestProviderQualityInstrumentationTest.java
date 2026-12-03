package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Intent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.auras.orbit.providers.ProviderLinkCandidate;
import com.auras.orbit.providers.ProviderLinkLabelFormatter;
import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.providers.ProviderSubtitleCandidate;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Focused coverage for provider-link quality ordering in deferred Orbit playback. */
@RunWith(AndroidJUnit4.class)
public final class PlaybackRequestProviderQualityInstrumentationTest {
    @Test
    public void highestQualityWinsAndUnknownProviderTypeIsRetained() {
        String lowUri = "https://media.example/360.mp4";
        String firstEqualUri = "https://media.example/720-first.mp4";
        String secondEqualUri = "https://media.example/720-second.mp4";
        String highUsableUri = "https://media.example/1080.mp4";
        String unsupportedUri = "https://media.example/2160.unsupported";
        ProviderLinkResult result = new ProviderLinkResult(true, Arrays.asList(
                link("low", 360, lowUri, "VIDEO"),
                link("equal-first", 720, firstEqualUri, "VIDEO"),
                link("equal-second", 720, secondEqualUri, "VIDEO"),
                link("high-usable", 1080, highUsableUri, "VIDEO"),
                link("unsupported-high", 2160, unsupportedUri, "OTHER")),
                Collections.emptyList(), "");

        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile-id",
                new PlaybackRequest.MediaMetadata("series-id", "provider-id", "Series",
                        "Series", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("episode-id", "Pilot", 1, 1),
                result, "Provider", 0L);

        assertEquals("the highest provider candidate becomes the default", "provider-source-4",
                request.defaultSourceId);
        assertEquals("unknown provider types remain available for a player attempt", 5,
                request.sources.size());
        assertEquals("supported sources sort by quality while equal-quality links stay stable",
                Arrays.asList(unsupportedUri, highUsableUri, firstEqualUri, secondEqualUri, lowUri),
                sourceUris(request.sources));
        assertEquals("stable source IDs continue to identify their original callback entries",
                Arrays.asList("provider-source-4", "provider-source-3", "provider-source-1",
                        "provider-source-2", "provider-source-0"), sourceIds(request.sources));
    }

    @Test
    public void providerSourceMetadataUsesOneLineLabelAcrossCopies() {
        ProviderLinkResult result = new ProviderLinkResult(true, Collections.singletonList(
                new ProviderLinkCandidate("link-1", "The Movie", "FastHost",
                        "https://media.example/movie.mp4", "", 1080, "VIDEO", "",
                        Collections.emptyMap())), Collections.emptyList(), "");

        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile-id",
                new PlaybackRequest.MediaMetadata("movie-id", "provider-id", "The Movie",
                        "Movie", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                result, "StreamPlay", 0L);

        PlaybackRequest.Source source = request.sources.get(0);
        assertEquals("[1080p] The Movie - MP4", source.label);
        assertTrue(source.providerLinkMetadataAvailable);
        assertEquals("The Movie", source.providerLinkName);
        assertEquals("FastHost", source.providerLinkSource);
        assertEquals(1080, source.providerLinkQuality);
        assertEquals("MP4", source.providerLinkFormat);
        assertEquals("StreamPlay", source.providerAttribution);
        assertEquals("[1080p] The Movie - MP4", source.providerLinkDisplayParts().mainLabel);
        assertEquals("", source.providerLinkDisplayParts().secondaryLabel());

        PlaybackRequest copiedRequest = request.withObserverKey("observer-copy");
        PlaybackRequest.Source copiedSource = copiedRequest.sources.get(0);
        assertTrue("provider details survive the request's Source clone",
                copiedSource.providerLinkMetadataAvailable);
        assertEquals("FastHost", copiedSource.providerLinkSource);
        assertEquals(1080, copiedSource.providerLinkQuality);
        assertEquals("[1080p] The Movie - MP4",
                copiedSource.providerLinkDisplayParts().mainLabel);
        assertEquals("", copiedSource.providerLinkDisplayParts().secondaryLabel());
    }

    @Test
    public void mediaDetailLocatorRoundTripsWithLazyQueueUsingSharedMedia() throws Exception {
        String fixtureId = UUID.randomUUID().toString();
        String detailUrl = "https://playback-request-fixture.invalid/title/" + fixtureId
                + "?source=details#series";
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata(
                "media-" + fixtureId, "provider-" + fixtureId, "Fixture Series", "Series",
                "2026", "Fixture summary", "", "", "", "", 0, detailUrl,
                "", "", "", Collections.emptyMap(), "");
        PlaybackRequest.EpisodeMetadata currentEpisode = new PlaybackRequest.EpisodeMetadata(
                "episode-" + fixtureId + "-03", "Current Episode", 1, 3);
        PlaybackRequest.EpisodeMetadata queuedEpisode = new PlaybackRequest.EpisodeMetadata(
                "episode-" + fixtureId + "-04", "Next Episode", 1, 4);
        PlaybackRequest.QueueItem lazyNextEpisode = new PlaybackRequest.QueueItem(
                "queue-" + fixtureId, media.providerId, "opaque-episode-data-" + fixtureId,
                media, queuedEpisode, Collections.emptyList());
        PlaybackRequest.Source source = new PlaybackRequest.Source("source-" + fixtureId,
                "Fixture source", "https://playback-request-fixture.invalid/video/" + fixtureId
                + ".mp4", "video/mp4", Collections.emptyMap(), Collections.emptyList());
        PlaybackRequest request = new PlaybackRequest("profile-" + fixtureId, media,
                currentEpisode, Collections.singletonList(source), source.id,
                Collections.emptyList(), Collections.singletonList(lazyNextEpisode), 17_000L);

        String encoded = encodeRequest(request);
        JSONObject root = new JSONObject(encoded);
        assertEquals("the root media metadata serializes its provider locator", detailUrl,
                root.getJSONObject("media").getString("detailUrl"));
        JSONArray encodedQueue = root.getJSONArray("queue");
        assertEquals(1, encodedQueue.length());
        JSONObject encodedNextEpisode = encodedQueue.getJSONObject(0);
        assertTrue("the lazy episode references the shared media metadata", encodedNextEpisode
                .getBoolean("sharedMedia"));
        assertFalse("the shared lazy episode does not duplicate full media metadata",
                encodedNextEpisode.has("media"));
        assertTrue("the queued descriptor remains lazy", encodedNextEpisode
                .getJSONArray("sources").length() == 0);

        PlaybackRequest decoded = decodeRequest(encoded);
        assertEquals("the current playback media retains its provider locator", detailUrl,
                decoded.media.detailUrl);
        assertEquals("lazy queued episodes retain the shared media locator", detailUrl,
                decoded.queue.get(0).media.detailUrl);
        assertSame("the decoded queued item points at the exact shared MediaMetadata instance",
                decoded.media, decoded.queue.get(0).media);
        assertTrue("the decoded next episode remains lazy", decoded.queue.get(0).isLazy());
        assertEquals("the queued episode payload survives the shared-media round trip",
                "opaque-episode-data-" + fixtureId, decoded.queue.get(0).providerData);
        assertEquals(17_000L, decoded.initialPositionMs);
    }

    @Test
    public void providerSeriesArtworkFallbackRoundTripsOnlyWithEpisodeHandoff() throws Exception {
        String fallbackUrl = "https://art.example/series-background.jpg?size=wide";
        PlaybackRequest.MediaMetadata media = new PlaybackRequest.MediaMetadata("series",
                "provider", "Series", "Series", "", "", "", "", "", "", 0,
                "", "", "", "", Collections.emptyMap(), "", Collections.emptyMap(),
                fallbackUrl);
        PlaybackRequest.EpisodeMetadata episode = new PlaybackRequest.EpisodeMetadata(
                "episode-4", "Episode Four", 1, 4);
        PlaybackRequest.Source source = new PlaybackRequest.Source("source", "Source",
                "https://media.example/episode-4.mp4", "video/mp4", Collections.emptyMap(),
                Collections.emptyList());
        PlaybackRequest request = new PlaybackRequest("profile", media, episode,
                Collections.singletonList(source), source.id, Collections.emptyList(),
                Collections.emptyList(), 0L);

        PlaybackRequest restored = decodeRequest(encodeRequest(request));

        assertEquals("the title-page series fallback reaches the player handoff",
                fallbackUrl, restored.media.providerFallbackArtworkUrl);
        assertFalse("cleartext artwork URLs with query tokens must be rejected",
                PlaybackRequest.isSafeProviderArtworkFallbackUrl(
                        "http://art.example/series-background.jpg?token=secret"));
    }

    @Test
    public void providerUrlAndMagnetValuesStayStoredButAreRedactedFromLabels() {
        String urlLinkName = "https://labels.example/private-link";
        String magnetLinkName = "magnet:?xt=urn:btih:label-name";
        String urlSource = "https://sources.example/private-source";
        String magnetSource = "magnet:?xt=urn:btih:source-name";
        ProviderLinkResult result = new ProviderLinkResult(true, Arrays.asList(
                new ProviderLinkCandidate("url-name", urlLinkName, "FastHost",
                        "https://media.example/url-name.mp4", "", 1080, "VIDEO", "",
                        Collections.emptyMap()),
                new ProviderLinkCandidate("magnet-source", "The Movie", magnetSource,
                        "https://media.example/magnet-source.mp4", "", 720, "VIDEO", "",
                        Collections.emptyMap()),
                new ProviderLinkCandidate("magnet-name", magnetLinkName, "FastHost",
                        "https://media.example/magnet-name.mp4", "", 480, "VIDEO", "",
                        Collections.emptyMap()),
                new ProviderLinkCandidate("url-source", "The Movie", urlSource,
                        "https://media.example/url-source.mp4", "", 360, "VIDEO", "",
                        Collections.emptyMap())), Collections.emptyList(), "");

        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile-id",
                new PlaybackRequest.MediaMetadata("movie-id", "provider-id", "The Movie",
                        "Movie", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1), result, "Provider", 0L);

        boolean sawUrlLinkName = false;
        boolean sawMagnetLinkName = false;
        boolean sawUrlSource = false;
        boolean sawMagnetSource = false;
        for (PlaybackRequest.Source source : request.sources) {
            ProviderLinkLabelFormatter.DisplayParts parts = source.providerLinkDisplayParts();
            assertFalse(parts.mainLabel.contains("://"));
            assertFalse(parts.mainLabel.toLowerCase(java.util.Locale.ROOT).contains("magnet:"));
            assertEquals("provider rows have no secondary label", "", parts.secondaryLabel());

            if (urlLinkName.equals(source.providerLinkName)) {
                sawUrlLinkName = true;
                assertEquals("[1080p] Provider link - MP4", parts.mainLabel);
            }
            if (magnetLinkName.equals(source.providerLinkName)) {
                sawMagnetLinkName = true;
                assertEquals("[480p] Provider link - MP4", parts.mainLabel);
            }
            if (urlSource.equals(source.providerLinkSource)) {
                sawUrlSource = true;
                assertEquals("", parts.source);
            }
            if (magnetSource.equals(source.providerLinkSource)) {
                sawMagnetSource = true;
                assertEquals("", parts.source);
            }
        }
        assertTrue("the original URL link name remains in structured metadata", sawUrlLinkName);
        assertTrue("the original magnet link name remains in structured metadata", sawMagnetLinkName);
        assertTrue("the original URL source remains in structured metadata", sawUrlSource);
        assertTrue("the original magnet source remains in structured metadata", sawMagnetSource);
    }

    @Test
    public void providerSourceAdmissionRetainsEveryCandidateBeyond4096InQualityOrder() {
        List<ProviderLinkCandidate> candidates = providerLinks(4_200);
        List<ProviderSubtitleCandidate> subtitles = longProviderSubtitles(30);
        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile-id",
                new PlaybackRequest.MediaMetadata("series-id", "provider-id", "Series",
                        "Series", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("episode-id", "Pilot", 1, 1),
                new ProviderLinkResult(true, candidates, subtitles, ""),
                "Provider", 0L);

        assertEquals("all provider candidates remain selectable", 4_200, request.sources.size());
        List<String> expectedUris = new ArrayList<>();
        for (int i = 4_199; i >= 0; i--) expectedUris.add(providerUri(i));
        assertEquals("quality ordering remains descending after admission", expectedUris,
                sourceUris(request.sources));

        Intent handoff = request.intent(
                InstrumentationRegistry.getInstrumentation().getTargetContext());
        assertNotNull(handoff.getExtras());
        assertTrue("the handoff carries only the in-process request key",
                handoff.getExtras().keySet().size() == 1
                        && handoff.hasExtra(PlaybackRequest.EXTRA_REQUEST_KEY));
        PlaybackRequest consumed = PlaybackRequest.fromIntent(handoff);
        assertNotNull("a multi-source request survives key-only handoff", consumed);
        assertEquals(4_200, consumed.sources.size());
    }

    @Test
    public void playbackRequestRetainsMoreThan4096Sources() {
        List<PlaybackRequest.Source> sources = new ArrayList<>();
        for (int i = 0; i < 4_097; i++) {
            sources.add(new PlaybackRequest.Source("source-" + i, "Source",
                    "https://media.example/video.mp4", "video/mp4",
                    Collections.emptyMap(), Collections.emptyList()));
        }
        PlaybackRequest request = new PlaybackRequest("profile-id",
                new PlaybackRequest.MediaMetadata("movie-id", "provider-id", "Movie",
                        "Movie", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1), sources,
                "source-0", Collections.emptyList(), Collections.emptyList());
        assertEquals(4_097, request.sources.size());
    }

    @Test
    public void playbackIntentRejectsExcessiveAggregateSourceMetadata() {
        char[] valueCharacters = new char[8192];
        Arrays.fill(valueCharacters, 'x');
        String headerValue = new String(valueCharacters);
        java.util.Map<String, String> headers = Collections.singletonMap("X-Large", headerValue);
        List<PlaybackRequest.Source> sources = new ArrayList<>();
        for (int i = 0; i < 4_096; i++) {
            sources.add(new PlaybackRequest.Source("source-" + i, "Source",
                    "https://media.example/video.mp4", "video/mp4", headers,
                    Collections.emptyList()));
        }
        PlaybackRequest request = new PlaybackRequest("profile-id",
                new PlaybackRequest.MediaMetadata("movie-id", "provider-id", "Movie",
                        "Movie", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1), sources,
                "source-0", Collections.emptyList(), Collections.emptyList());

        try {
            request.intent(InstrumentationRegistry.getInstrumentation().getTargetContext());
            fail("an excessive aggregate source metadata payload must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("source metadata"));
        }
    }

    @Test
    public void progressiveProviderMergeRetainsCandidatesPastIndexFifty() {
        List<ProviderLinkCandidate> candidates = providerLinks(80);
        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile-id",
                new PlaybackRequest.MediaMetadata("series-id", "provider-id", "Series",
                        "Series", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("episode-id", "Pilot", 1, 1),
                new ProviderLinkResult(false, new ArrayList<>(candidates.subList(0, 40)),
                        Collections.emptyList(), ""), "Provider", 0L);

        request.mergeProviderLinkResult(new ProviderLinkResult(false, candidates,
                Collections.emptyList(), ""), "Provider", null);

        assertEquals("a later full snapshot can append candidates beyond the old cap", 80,
                request.sources.size());
        assertEquals("the highest-quality appended candidate sorts first", providerUri(79),
                request.sources.get(0).uri);
        assertEquals("the lowest-quality candidate is retained", providerUri(0),
                request.sources.get(79).uri);
    }

    @Test
    public void progressiveMergeKeepsCompleteUnionBeyondFormer4096Ceiling() {
        List<PlaybackRequest.Source> initialSources = new ArrayList<>();
        for (int i = 0; i < 4_100; i++) {
            String id = i == 0 ? "provider-source-0" : "legacy-source-" + i;
            initialSources.add(new PlaybackRequest.Source(id, i == 0 ? "Original" : "Legacy",
                    "https://media.example/old-" + i + ".mp4", "video/mp4",
                    Collections.emptyMap(), Collections.emptyList()));
        }
        PlaybackRequest request = new PlaybackRequest("profile-id",
                new PlaybackRequest.MediaMetadata("series-id", "provider-id", "Series",
                        "Series", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("episode-id", "Pilot", 1, 1),
                initialSources, "provider-source-0", Collections.emptyList(),
                Collections.emptyList());
        PlaybackRequest.Source overlappingSource = request.sources.get(0);
        ProviderLinkResult oversizedUnionSnapshot = new ProviderLinkResult(false,
                providerLinks(4_200), Collections.singletonList(
                        new ProviderSubtitleCandidate("late-caption", "English",
                                "https://captions.example/late.vtt", Collections.emptyMap())), "");

        request.mergeProviderLinkResult(oversizedUnionSnapshot, "Provider", null);

        assertEquals(8_299, request.sources.size());
        assertTrue("the final provider candidate is retained", containsSource(request.sources,
                "provider-source-4199"));
        assertSame("an overlapping source keeps its published identity", overlappingSource,
                findSource(request.sources, "provider-source-0"));
        assertEquals("provider subtitles merge after the full union is accepted", "English",
                findSource(request.sources, "provider-source-0").subtitles.get(0).language);
    }

    @Test
    public void declaredMediaTypeAndHeadersWorkWithoutMatchingUrlSuffix() {
        java.util.Map<String, String> headers = Collections.singletonMap("User-Agent", "Orbit test client");
        List<ProviderLinkCandidate> candidates = Arrays.asList(
                new ProviderLinkCandidate("hls", "M3U8", "Provider",
                        "https://media.example/watch?token=hls", "", 1080, "M3U8", "", headers),
                new ProviderLinkCandidate("dash", "MPD", "Provider",
                        "https://media.example/manifest?token=dash", "", 720, "DASH", "", headers),
                new ProviderLinkCandidate("video", "Video", "Provider",
                        "https://media.example/file?token=video", "", 480, "VIDEO", "", headers));

        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile-id",
                new PlaybackRequest.MediaMetadata("movie-id", "provider-id", "Movie",
                        "Movie", "", "", ""),
                new PlaybackRequest.EpisodeMetadata("", "", -1, -1),
                new ProviderLinkResult(true, candidates, Collections.emptyList(), ""),
                "Provider", 0L);

        assertEquals(3, request.sources.size());
        assertEquals("application/x-mpegurl", request.sources.get(0).mimeType);
        assertEquals("application/dash+xml", request.sources.get(1).mimeType);
        assertEquals("video/mp4", request.sources.get(2).mimeType);
        assertEquals("HLS", request.sources.get(0).providerLinkFormat);
        assertEquals("DASH", request.sources.get(1).providerLinkFormat);
        assertEquals("", request.sources.get(2).providerLinkFormat);
        assertEquals("[1080p] Provider link - HLS", request.sources.get(0).label);
        assertEquals("[720p] Provider link - DASH", request.sources.get(1).label);
        assertEquals("[480p] Video", request.sources.get(2).label);
        assertTrue("provider source labels have no secondary metadata line",
                request.sources.stream().allMatch(source ->
                        source.providerLinkDisplayParts().secondaryLabel().isEmpty()));
        assertEquals("Orbit test client", request.sources.get(0).headers.get("User-Agent"));
        assertTrue(request.sources.get(0).uri.contains("?token=hls"));
    }

    private static ProviderLinkCandidate link(String id, int quality, String uri, String type) {
        return new ProviderLinkCandidate(id, "", "", uri, "", quality, type, "",
                Collections.emptyMap());
    }

    private static String encodeRequest(PlaybackRequest request) throws Exception {
        Method method = PlaybackRequest.class.getDeclaredMethod("toJson");
        method.setAccessible(true);
        return (String) method.invoke(request);
    }

    private static PlaybackRequest decodeRequest(String json) throws Exception {
        Method method = PlaybackRequest.class.getDeclaredMethod("fromJson", String.class);
        method.setAccessible(true);
        return (PlaybackRequest) method.invoke(null, json);
    }

    private static List<ProviderLinkCandidate> providerLinks(int count) {
        List<ProviderLinkCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            candidates.add(link("candidate-" + i, i, providerUri(i), "VIDEO"));
        }
        return candidates;
    }

    private static String providerUri(int index) {
        return "https://media.example/video-" + index + ".mp4";
    }

    private static List<ProviderSubtitleCandidate> longProviderSubtitles(int count) {
        List<ProviderSubtitleCandidate> subtitles = new ArrayList<>();
        String suffix = ".vtt";
        for (int index = 0; index < count; index++) {
            String prefix = "https://captions.example/caption-" + index + "-";
            StringBuilder uri = new StringBuilder(prefix);
            while (uri.length() < 4096 - suffix.length()) uri.append('x');
            uri.append(suffix);
            subtitles.add(new ProviderSubtitleCandidate("caption-" + index, "English",
                    uri.toString(), Collections.emptyMap()));
        }
        return subtitles;
    }

    private static List<String> sourceUris(List<PlaybackRequest.Source> sources) {
        java.util.ArrayList<String> result = new java.util.ArrayList<>();
        for (PlaybackRequest.Source source : sources) result.add(source.uri);
        return result;
    }

    private static List<String> sourceIds(List<PlaybackRequest.Source> sources) {
        java.util.ArrayList<String> result = new java.util.ArrayList<>();
        for (PlaybackRequest.Source source : sources) result.add(source.id);
        return result;
    }

    private static boolean containsSource(List<PlaybackRequest.Source> sources, String id) {
        return findSource(sources, id) != null;
    }

    private static PlaybackRequest.Source findSource(List<PlaybackRequest.Source> sources, String id) {
        for (PlaybackRequest.Source source : sources) if (id.equals(source.id)) return source;
        return null;
    }
}
