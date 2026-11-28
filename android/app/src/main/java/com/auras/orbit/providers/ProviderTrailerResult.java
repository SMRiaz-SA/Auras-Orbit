package com.auras.orbit.providers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Ephemeral result of a viewer-requested provider trailer resolution. */
public final class ProviderTrailerResult {
    public static final int MAX_LINKS = 16;
    public static final long MAX_RETAINED_METADATA_CHARS = 1024L * 1024L;

    /** False means the caller should report a generic unavailable state. */
    public final boolean available;
    /** Extracted trailer links only; never persisted or associated with title watch progress. */
    public final List<ProviderLinkCandidate> links;

    private ProviderTrailerResult(boolean available, List<ProviderLinkCandidate> links) {
        this.available = available;
        this.links = immutableLinks(links);
        if (available && this.links.isEmpty()) {
            throw new IllegalArgumentException("An available trailer must have a playable link.");
        }
    }

    public static ProviderTrailerResult unavailable() {
        return new ProviderTrailerResult(false, Collections.emptyList());
    }

    public static ProviderTrailerResult available(List<ProviderLinkCandidate> links) {
        if (links == null || links.isEmpty()) return unavailable();
        return new ProviderTrailerResult(true, links);
    }

    private static List<ProviderLinkCandidate> immutableLinks(List<ProviderLinkCandidate> values) {
        if (values == null || values.isEmpty()) return Collections.emptyList();
        int count = values.size();
        if (count < 0 || count > MAX_LINKS) {
            throw new IllegalArgumentException("Trailer link count exceeds Orbit's result limit.");
        }
        ArrayList<ProviderLinkCandidate> result = new ArrayList<>(count);
        long retainedChars = 0L;
        for (int index = 0; index < count; index++) {
            ProviderLinkCandidate value = values.get(index);
            if (value == null || value.uri.isEmpty()) {
                throw new IllegalArgumentException("A trailer result contains an unusable link.");
            }
            retainedChars += value.id.length() + value.name.length() + value.source.length()
                    + value.uri.length() + value.referer.length() + value.type.length()
                    + value.extractorData.length() + value.mimeType.length()
                    + value.unavailableReason.length();
            for (Map.Entry<String, String> header : value.headers.entrySet()) {
                retainedChars += header.getKey().length() + header.getValue().length();
            }
            for (ProviderLinkCandidate.AudioTrackCandidate track : value.audioTracks) {
                retainedChars += track.id.length() + track.uri.length();
                for (Map.Entry<String, String> header : track.headers.entrySet()) {
                    retainedChars += header.getKey().length() + header.getValue().length();
                }
            }
            if (retainedChars > MAX_RETAINED_METADATA_CHARS) {
                throw new IllegalArgumentException("Trailer metadata exceeds Orbit's result limit.");
            }
            result.add(value);
        }
        return Collections.unmodifiableList(result);
    }
}
