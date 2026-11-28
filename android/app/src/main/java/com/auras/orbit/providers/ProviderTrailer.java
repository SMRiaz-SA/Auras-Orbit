package com.auras.orbit.providers;

import java.util.Map;

/** Ephemeral provider-supplied trailer request metadata; never library or playback-history data. */
public final class ProviderTrailer {
    public static final int MAX_EXTRACTOR_URL_CHARS = 4096;
    public static final int MAX_REFERER_CHARS = 4096;
    public static final int MAX_HEADER_CHARS = 16 * 1024;

    /** CS3 TrailerData.extractorUrl. It is metadata only until the viewer explicitly taps. */
    public final String extractorUrl;
    /** Optional CS3 TrailerData.referer. */
    public final String referrer;
    /** Whether CS3 should treat extractorUrl as a direct video URL. */
    public final boolean rawLink;
    /** Bounded, immutable request headers supplied with the trailer. */
    public final Map<String, String> headers;

    public ProviderTrailer(String extractorUrl, String referrer, boolean rawLink,
                           Map<String, String> headers) {
        this.extractorUrl = required(extractorUrl, "trailer extractor URL", MAX_EXTRACTOR_URL_CHARS);
        this.referrer = optional(referrer, MAX_REFERER_CHARS);
        this.rawLink = rawLink;
        this.headers = ProviderHeaderBudget.immutableSnapshot(headers);
        int headerChars = 0;
        for (Map.Entry<String, String> entry : this.headers.entrySet()) {
            headerChars += entry.getKey().length() + entry.getValue().length();
            if (headerChars > MAX_HEADER_CHARS) {
                throw new IllegalArgumentException("Trailer request headers exceed Orbit's metadata limit.");
            }
        }
    }

    /** Approximate retained character count used by the CS3 adapter's aggregate response budget. */
    public int retainedCharacterCount() {
        int count = extractorUrl.length() + referrer.length();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            count += entry.getKey().length() + entry.getValue().length();
        }
        return count;
    }

    private static String required(String value, String field, int maximum) {
        if (value == null) throw new IllegalArgumentException(field + " is required.");
        String result = value.trim();
        if (result.isEmpty() || result.length() > maximum) {
            throw new IllegalArgumentException("Invalid " + field + ".");
        }
        return result;
    }

    private static String optional(String value, int maximum) {
        if (value == null) return "";
        String result = value.trim();
        if (result.length() > maximum) throw new IllegalArgumentException("Trailer referrer is too long.");
        return result;
    }
}
