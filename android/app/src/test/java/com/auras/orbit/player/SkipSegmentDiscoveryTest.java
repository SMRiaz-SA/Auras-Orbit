package com.auras.orbit.player;

import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class SkipSegmentDiscoveryTest {
    @Test public void introDbFieldsMapToOpeningRecapAndCreditsSegments() throws Exception {
        JSONObject response = new JSONObject()
                .put("intro", introDbSegment(15_000L, 95_000L))
                .put("recap", introDbSegment(95_000L, 150_000L))
                .put("outro", introDbSegment(2_300_000L, 2_420_000L));
        List<PlaybackRequest.SkipSegment> parsed = new ArrayList<>();

        appendIntroDbField(response, "intro", "intro", "Skip intro", parsed);
        appendIntroDbField(response, "recap", "recap", "Skip recap", parsed);
        appendIntroDbField(response, "outro", "credits", "Skip credits", parsed);

        assertEquals(3, parsed.size());
        assertSegment(parsed.get(0), "introdb:intro", "intro", "Skip intro", 15_000L, 95_000L);
        assertSegment(parsed.get(1), "introdb:recap", "recap", "Skip recap", 95_000L, 150_000L);
        assertSegment(parsed.get(2), "introdb:outro", "credits", "Skip credits",
                2_300_000L, 2_420_000L);
    }

    @Test public void introDbParserRejectsLowConfidenceMalformedAndTooShortIntervals() throws Exception {
        JSONObject response = new JSONObject()
                .put("intro", introDbSegment(1_000L, 10_000L))
                .put("recap", new JSONObject().put("start_ms", 12_000L).put("end_ms", 20_000L)
                        .put("confidence", 0.49d).put("submission_count", 2))
                .put("outro", new JSONObject().put("start_ms", 30_000L).put("end_ms", 30_999L)
                        .put("confidence", 0.9d).put("submission_count", 1));
        List<PlaybackRequest.SkipSegment> parsed = new ArrayList<>();

        appendIntroDbField(response, "intro", "intro", "Skip intro", parsed);
        appendIntroDbField(response, "recap", "recap", "Skip recap", parsed);
        appendIntroDbField(response, "outro", "credits", "Skip credits", parsed);

        assertEquals(1, parsed.size());
        assertEquals("introdb:intro", parsed.get(0).id);
    }

    @Test public void providerAndDiscoveredSegmentsMergeInTimeOrderAndKeepProviderIdentity() {
        PlaybackRequest.SkipSegment providerRecap = new PlaybackRequest.SkipSegment(
                "provider:recap", "recap", "Skip recap", 80_000L, 130_000L);
        PlaybackRequest.SkipSegment providerCredits = new PlaybackRequest.SkipSegment(
                "provider:credits", "credits", "Skip credits", 2_200_000L, 2_300_000L);
        PlaybackRequest.SkipSegment duplicateDiscovered = new PlaybackRequest.SkipSegment(
                "provider:recap", "intro", "Skip opening", 10_000L, 70_000L);
        PlaybackRequest.SkipSegment discoveredIntro = new PlaybackRequest.SkipSegment(
                "aniskip:op:0", "intro", "Skip opening", 15_000L, 90_000L);
        PlaybackRequest.SkipSegment outsideDuration = new PlaybackRequest.SkipSegment(
                "aniskip:ed:1", "credits", "Skip ending", 2_450_000L, 2_550_000L);

        List<PlaybackRequest.SkipSegment> merged = merge(
                Arrays.asList(providerRecap, providerCredits),
                Arrays.asList(duplicateDiscovered, discoveredIntro, outsideDuration),
                2_500_000L);

        assertEquals(3, merged.size());
        assertSegment(merged.get(0), "aniskip:op:0", "intro", "Skip opening", 15_000L, 90_000L);
        assertSegment(merged.get(1), "provider:recap", "recap", "Skip recap", 80_000L, 130_000L);
        assertSegment(merged.get(2), "provider:credits", "credits", "Skip credits",
                2_200_000L, 2_300_000L);
    }

    @Test public void aniSkipQueryRequiresKnownMALIdentityEpisodeAndDuration() throws Exception {
        Class<?> queryType = Class.forName(
                "com.auras.orbit.player.SkipSegmentDiscovery$AniSkipQuery");
        Method create = queryType.getDeclaredMethod("create", int.class, int.class, long.class);
        create.setAccessible(true);

        Object valid = invoke(create, null, 1_234, 5, 2_460_000L);
        assertNotNull(valid);
        assertEquals(1_234, intField(valid, "malId"));
        assertEquals(5, intField(valid, "episodeNumber"));
        assertEquals(2_460_000L, longField(valid, "durationMs"));
        assertTrue(stringField(valid, "url").contains("/1234/5?types=op&types=ed"));
        assertNull(invoke(create, null, 0, 5, 2_460_000L));
        assertNull(invoke(create, null, 1_234, 0, 2_460_000L));
        assertNull(invoke(create, null, 1_234, 5, 0L));
    }

    @Test public void aniSkipMapsOpeningAndEndingAndRejectsOtherOrMismatchedResults()
            throws Exception {
        long durationMs = 2_460_000L;
        JSONObject response = new JSONObject().put("found", true).put("results",
                new JSONArray()
                        .put(aniSkipResult("ed", 2_460d, 2_200.0d, 2_340.0d))
                        .put(aniSkipResult("op", 2_460d, 85.5d, 140.25d))
                        .put(aniSkipResult("recap", 2_460d, 20.0d, 50.0d))
                        .put(aniSkipResult("op", 2_463d, 60.0d, 100.0d)));

        List<PlaybackRequest.SkipSegment> parsed =
                SkipSegmentDiscovery.parseAniSkipResponse(response.toString(), durationMs);

        assertEquals(2, parsed.size());
        assertSegment(parsed.get(0), "aniskip:op:1", "intro", "Skip opening",
                85_500L, 140_250L);
        assertSegment(parsed.get(1), "aniskip:ed:0", "credits", "Skip ending",
                2_200_000L, 2_340_000L);
    }

    @Test public void aniSkipRejectsOutOfRangeAndTooShortIntervals() throws Exception {
        JSONObject response = new JSONObject().put("found", true).put("results",
                new JSONArray()
                        .put(aniSkipResult("op", 2_460d, -1.0d, 30.0d))
                        .put(aniSkipResult("ed", 2_460d, 30.0d, 30.5d))
                        .put(aniSkipResult("op", 2_460d, 2_450.0d, 2_461.0d)));

        List<PlaybackRequest.SkipSegment> parsed =
                SkipSegmentDiscovery.parseAniSkipResponse(response.toString(), 2_460_000L);

        assertTrue(parsed.isEmpty());
    }

    @Test public void aniSkipFalseOrUnavailableResponseReturnsNoSegments() throws Exception {
        assertEquals(Collections.emptyList(), SkipSegmentDiscovery.parseAniSkipResponse(
                new JSONObject().put("found", false).put("results", new JSONArray()).toString(),
                2_460_000L));
        assertNull(SkipSegmentDiscovery.parseAniSkipResponse(
                new JSONObject().put("found", true).toString(), 2_460_000L));
        assertNull(SkipSegmentDiscovery.parseAniSkipResponse("{}", 0L));
    }

    @Test public void unsupportedIMDbIdentityReturnsEmptyWithoutNetworkLookup() {
        AtomicReference<List<PlaybackRequest.SkipSegment>> result = new AtomicReference<>();

        Future<?> task = SkipSegmentDiscovery.fetch("not-an-imdb-id", "series", 1, 2,
                Runnable::run, result::set);

        assertNotNull(task);
        assertTrue(task.isDone());
        assertEquals(Collections.emptyList(), result.get());
    }

    private static JSONObject introDbSegment(long startMs, long endMs) throws Exception {
        return new JSONObject().put("start_ms", startMs).put("end_ms", endMs)
                .put("confidence", 0.9d).put("submission_count", 3);
    }

    private static JSONObject aniSkipResult(String type, double episodeLengthSeconds,
            double startSeconds, double endSeconds) throws Exception {
        return new JSONObject().put("skipType", type)
                .put("episodeLength", episodeLengthSeconds)
                .put("interval", new JSONObject().put("startTime", startSeconds)
                        .put("endTime", endSeconds));
    }

    @SuppressWarnings("unchecked")
    private static void appendIntroDbField(JSONObject response, String field, String kind,
            String label, List<PlaybackRequest.SkipSegment> output) throws Exception {
        Method append = SkipSegmentDiscovery.class.getDeclaredMethod("appendSegment",
                JSONObject.class, String.class, String.class, String.class, List.class);
        append.setAccessible(true);
        invoke(append, null, response, field, kind, label, output);
    }

    private static List<PlaybackRequest.SkipSegment> merge(
            List<PlaybackRequest.SkipSegment> provider,
            List<PlaybackRequest.SkipSegment> discovered, long durationMs) {
        return SkipSegmentMerger.merge(provider, discovered, durationMs);
    }

    private static Object invoke(Method method, Object receiver, Object... arguments) {
        try {
            return method.invoke(receiver, arguments);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("could not invoke " + method.getName(), cause(failure));
        }
    }

    private static Throwable cause(ReflectiveOperationException failure) {
        return failure instanceof InvocationTargetException
                ? ((InvocationTargetException) failure).getCause() : failure;
    }

    private static void assertSegment(PlaybackRequest.SkipSegment segment, String id, String kind,
            String label, long startMs, long endMs) {
        assertEquals(id, segment.id);
        assertEquals(kind, segment.kind);
        assertEquals(label, segment.label);
        assertEquals(startMs, segment.startMs);
        assertEquals(endMs, segment.endMs);
    }

    private static int intField(Object instance, String name) throws Exception {
        return ((Number) field(instance, name).get(instance)).intValue();
    }

    private static long longField(Object instance, String name) throws Exception {
        return ((Number) field(instance, name).get(instance)).longValue();
    }

    private static String stringField(Object instance, String name) throws Exception {
        return (String) field(instance, name).get(instance);
    }

    private static Field field(Object instance, String name) throws Exception {
        Field field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
