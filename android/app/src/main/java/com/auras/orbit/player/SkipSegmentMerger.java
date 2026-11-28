package com.auras.orbit.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Pure merge and duration validation for provider and discovered skip intervals. */
final class SkipSegmentMerger {
    private SkipSegmentMerger() { }

    static List<PlaybackRequest.SkipSegment> merge(
            List<PlaybackRequest.SkipSegment> providerSegments,
            List<PlaybackRequest.SkipSegment> discoveredSegments, long durationMs) {
        LinkedHashMap<String, PlaybackRequest.SkipSegment> byId = new LinkedHashMap<>();
        if (providerSegments != null) {
            for (PlaybackRequest.SkipSegment segment : providerSegments) {
                if (isValidTiming(segment, durationMs)) byId.put(segment.id, segment);
            }
        }
        if (durationMs > 0L && discoveredSegments != null) {
            for (PlaybackRequest.SkipSegment segment : discoveredSegments) {
                if (isValidTiming(segment, durationMs)) byId.putIfAbsent(segment.id, segment);
            }
        }
        ArrayList<PlaybackRequest.SkipSegment> result = new ArrayList<>(byId.values());
        Collections.sort(result, (left, right) -> Long.compare(left.startMs, right.startMs));
        return result.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(result);
    }

    static boolean isValidTiming(PlaybackRequest.SkipSegment segment, long durationMs) {
        return segment != null && segment.startMs >= 0L && segment.endMs > segment.startMs
                && (durationMs <= 0L || (segment.startMs < durationMs
                        && segment.endMs <= durationMs));
    }
}
