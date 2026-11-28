package com.auras.orbit.providers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Projects provider-declared link fields into the same structured labels for pre-play and
 * in-player source lists. It never guesses a server name from a free-form link label.
 */
public final class ProviderLinkLabelFormatter {
    public static final int MAX_DISPLAY_CHARS = 160;
    private static final int MAX_RELIABLE_QUALITY = 100_000;
    private static final String FALLBACK_LINK_NAME = "Provider link";

    private ProviderLinkLabelFormatter() { }

    /**
     * Builds display parts from fields with known meanings. Normal Unicode text is retained;
     * unsafe controls are replaced with spaces and values are trimmed and bounded for UI use.
     * Repeated visible values are omitted from later parts without changing provider metadata.
     */
    public static DisplayParts format(String linkName, String source, int providerQuality,
            String format, String providerAttribution) {
        String safeName = displayText(linkName);
        String safeSource = displayText(source);
        String safeFormat = displayText(format);
        String safeProvider = displayText(providerAttribution);

        String primary = safeName.isEmpty() ? FALLBACK_LINK_NAME : safeName;
        String distinctSource = distinctFrom(safeSource, primary);
        String quality = providerQuality > 0 && providerQuality <= MAX_RELIABLE_QUALITY
                ? Integer.toString(providerQuality) + "p" : "";
        quality = distinctFrom(quality, primary, distinctSource);
        String distinctFormat = distinctFrom(safeFormat, primary, distinctSource, quality);
        String distinctProvider = distinctFrom(safeProvider, primary, distinctSource,
                quality, distinctFormat);

        return new DisplayParts(primary, distinctSource, quality, distinctFormat, distinctProvider);
    }

    /** Convenience adapter for provider callbacks before their fields enter playback state. */
    public static DisplayParts format(ProviderLinkCandidate candidate, String providerAttribution,
            String displayFormat) {
        if (candidate == null) {
            return format("", "", 0, displayFormat, providerAttribution);
        }
        return format(candidate.name, candidate.source, candidate.quality, displayFormat,
                providerAttribution);
    }

    /** Immutable label parts. The fields stay separate so callers can apply the same layout. */
    public static final class DisplayParts {
        /** Main user-visible link name, with a generic fallback when the provider omitted it. */
        public final String mainLabel;
        /** Explicit provider-declared source value; no server/mirror interpretation is applied. */
        public final String source;
        /** Explicit numeric provider-declared quality in p-format, or empty when unavailable. */
        public final String quality;
        /** Explicit format/media-type value supplied by the caller, or empty when unavailable. */
        public final String format;
        /** Provider/add-on name only when it differs from the visible link details. */
        public final String providerAttribution;

        private DisplayParts(String mainLabel, String source, String quality, String format,
                String providerAttribution) {
            this.mainLabel = mainLabel;
            this.source = source;
            this.quality = quality;
            this.format = format;
            this.providerAttribution = providerAttribution;
        }

        /** Optional secondary fields in the approved display order. */
        public List<String> secondaryDetails() {
            ArrayList<String> details = new ArrayList<>(4);
            addIfPresent(details, source);
            addIfPresent(details, quality);
            addIfPresent(details, format);
            addIfPresent(details, providerAttribution);
            return details.isEmpty() ? Collections.emptyList()
                    : Collections.unmodifiableList(details);
        }

        /** Human-readable secondary row with each provider-declared field identified. */
        public String secondaryLabel() {
            ArrayList<String> details = new ArrayList<>(4);
            if (!source.isEmpty()) details.add("Source: " + source);
            if (!quality.isEmpty()) details.add("Advertised quality: " + quality);
            if (!format.isEmpty()) details.add("Format: " + format);
            if (!providerAttribution.isEmpty()) details.add("Provider: " + providerAttribution);
            return details.isEmpty() ? "" : join(details);
        }

        public boolean hasSecondaryDetails() {
            return !source.isEmpty() || !quality.isEmpty() || !format.isEmpty()
                    || !providerAttribution.isEmpty();
        }

        private static void addIfPresent(List<String> output, String value) {
            if (value != null && !value.isEmpty()) output.add(value);
        }

        private static String join(List<String> values) {
            StringBuilder joined = new StringBuilder();
            for (String value : values) {
                if (joined.length() > 0) joined.append(" · ");
                joined.append(value);
            }
            return joined.toString();
        }
    }

    private static String displayText(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder output = new StringBuilder(Math.min(value.length(), MAX_DISPLAY_CHARS));
        boolean pendingSpace = false;
        for (int index = 0; index < value.length() && output.length() < MAX_DISPLAY_CHARS; index++) {
            char character = value.charAt(index);
            if (Character.isISOControl(character) || Character.isWhitespace(character)) {
                pendingSpace = output.length() > 0;
                continue;
            }
            if (pendingSpace && output.length() < MAX_DISPLAY_CHARS) output.append(' ');
            pendingSpace = false;
            output.append(character);
        }
        String display = output.toString().trim();
        String lowerDisplay = display.toLowerCase(Locale.ROOT);
        return display.isEmpty() || lowerDisplay.contains("://")
                || lowerDisplay.contains("magnet:") ? "" : display;
    }

    private static boolean sameText(String first, String second) {
        return first != null && second != null && !first.isEmpty() && !second.isEmpty()
                && first.toLowerCase(Locale.ROOT).equals(second.toLowerCase(Locale.ROOT));
    }

    private static String distinctFrom(String value, String... earlierParts) {
        if (value == null || value.isEmpty()) return "";
        for (String earlier : earlierParts) {
            if (sameText(value, earlier)) return "";
        }
        return value;
    }
}
