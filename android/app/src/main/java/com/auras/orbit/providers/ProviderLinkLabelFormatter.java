package com.auras.orbit.providers;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Projects provider-declared stream fields into the same concise pre-play and player label. */
public final class ProviderLinkLabelFormatter {
    public static final int MAX_DISPLAY_CHARS = 160;
    private static final int MAX_LABEL_CHARS = 200;
    private static final int MAX_RELIABLE_QUALITY = 100_000;
    private static final int UNKNOWN_PROVIDER_QUALITY =
            com.lagradost.cloudstream3.utils.Qualities.Unknown.getValue();
    private static final String FALLBACK_LINK_NAME = "Provider link";
    private static final Pattern QUALITY_IN_TEXT = Pattern.compile(
            "(?i)(?<![0-9a-z])(2160p|4k|uhd|1440p|2k|qhd|1080p|fhd|720p|hd|480p|sd|360p|1080|720)(?![0-9a-z])");
    private static final Pattern FORMAT_IN_NAME = Pattern.compile(
            "(?i)(?<![0-9a-z])(m3u8|hls|mpd|dash|mp4|mkv|webm|avi|mov|m4v|mpeg|mpg|torrent|magnet)(?![0-9a-z])");
    private static final Pattern BRACKETED_SIZE = Pattern.compile(
            "\\[\\s*([0-9]+(?:\\.[0-9]+)?\\s*(?:MB|GB|KB))\\s*\\]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SIZE_TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9])([0-9]+(?:\\.[0-9]+)?\\s*(?:MB|GB|KB))(?![A-Za-z])",
            Pattern.CASE_INSENSITIVE);

    private ProviderLinkLabelFormatter() { }

    /**
     * Formats safe metadata into one line. Quality, format, and a conservative size token are
     * removed from the visible name when they can be shown in their dedicated positions.
     */
    public static DisplayParts format(String linkName, String source, int providerQuality,
            String format, String providerAttribution) {
        return format(linkName, source, providerQuality, format, providerAttribution, "");
    }

    /** URI is inspected only for a resolution token and is never returned in display text. */
    public static DisplayParts format(String linkName, String source, int providerQuality,
            String format, String providerAttribution, String mediaUri) {
        String safeName = displayText(linkName);
        String safeSource = displayText(source);
        String safeProvider = displayText(providerAttribution);
        String visibleFormat = normalizeFormat(format);
        String quality = qualityLabel(providerQuality, linkName, mediaUri);
        String size = safeName.isEmpty() ? "" : extractCleanSize(safeName);

        String cleanedName = safeName;
        if (!size.isEmpty()) cleanedName = removeSizeTokens(cleanedName);
        if (!quality.isEmpty()) cleanedName = removeQualityToken(cleanedName, quality);
        if (!visibleFormat.isEmpty()) cleanedName = removeFormatToken(cleanedName, visibleFormat);
        cleanedName = displayText(cleanupName(cleanedName));
        if (cleanedName.isEmpty()) cleanedName = FALLBACK_LINK_NAME;

        String label = buildLabel(cleanedName, quality, visibleFormat, size);
        return new DisplayParts(label, safeSource, quality, visibleFormat, safeProvider, size);
    }

    /** Convenience adapter for provider callbacks before their fields enter playback state. */
    public static DisplayParts format(ProviderLinkCandidate candidate, String providerAttribution) {
        if (candidate == null) {
            return format("", "", 0, "", providerAttribution);
        }
        String resolvedFormat = displayFormat(candidate);
        return format(candidate.name, candidate.source, candidate.quality, resolvedFormat,
                providerAttribution, candidate.uri);
    }

    /** Retained adapter for callers compiled against the earlier formatter signature. */
    @Deprecated
    public static DisplayParts format(ProviderLinkCandidate candidate, String providerAttribution,
            String ignoredDisplayFormat) {
        return format(candidate, providerAttribution);
    }

    /**
     * Resolves only a trustworthy, recognizable format for display. The playback MIME mapper
     * may provide a generic video/mp4 fallback; this method deliberately never receives it.
     */
    public static String displayFormat(ProviderLinkCandidate candidate) {
        if (candidate == null) return "";
        String type = candidate.type == null ? "" : candidate.type.trim().toUpperCase(Locale.ROOT);
        if ("M3U8".equals(type)) return "HLS";
        if ("DASH".equals(type)) return "DASH";
        if ("TORRENT".equals(type) || "MAGNET".equals(type)) return "TORRENT";

        String explicitMime = normalizeFormat(candidate.mimeType);
        if (!explicitMime.isEmpty()) return explicitMime;

        if (!"VIDEO".equals(type) && !"UNKNOWN".equals(type) && !type.isEmpty()) {
            String declaredFormat = normalizeFormat(type);
            if (!declaredFormat.isEmpty()) return declaredFormat;
        }
        String uriFormat = formatFromUri(candidate.uri);
        if (!uriFormat.isEmpty()) return uriFormat;
        return formatFromName(candidate.name);
    }

    /** Immutable label parts. Provider/source metadata remains available for non-display logic. */
    public static final class DisplayParts {
        /** Complete one-line user-visible label, in quality/name/format/size order. */
        public final String mainLabel;
        /** Explicit provider-declared source, retained for provider preference matching. */
        public final String source;
        /** Known resolution as p-format, or empty when no reliable resolution is available. */
        public final String quality;
        /** Human-readable stream format, or empty when unavailable. */
        public final String format;
        /** Provider/add-on name retained as metadata; it is not repeated in the row label. */
        public final String providerAttribution;
        /** Conservative size parsed from the link name, or empty when unavailable. */
        public final String size;

        private DisplayParts(String mainLabel, String source, String quality, String format,
                String providerAttribution, String size) {
            this.mainLabel = mainLabel;
            this.source = source;
            this.quality = quality;
            this.format = format;
            this.providerAttribution = providerAttribution;
            this.size = size;
        }

        /** Playback rows now use the complete one-line main label. */
        public List<String> secondaryDetails() {
            return Collections.emptyList();
        }

        /** Playback rows now use the complete one-line main label. */
        public String secondaryLabel() {
            return "";
        }

        public boolean hasSecondaryDetails() {
            return false;
        }
    }

    private static String normalizeFormat(String value) {
        String candidate = displayText(value).trim();
        if (candidate.isEmpty()) return "";
        String upper = candidate.toUpperCase(Locale.ROOT).replace('_', '-');
        String compact = upper.replaceAll("[\\s._/-]", "").replace("+", "");

        if (compact.contains("M3U8") || compact.contains("HLS") || compact.contains("MPEGURL")) {
            return "HLS";
        }
        if (compact.equals("DASH") || compact.equals("MPD") || compact.contains("DASHXML")) {
            return "DASH";
        }
        if (compact.equals("MP4") || compact.equals("VIDEOMP4")
                || compact.equals("APPLICATIONMP4")) return "MP4";
        if (compact.equals("M4V")) return "M4V";
        if (compact.equals("MKV") || compact.contains("MATROSKA")) return "MKV";
        if (compact.equals("WEBM") || compact.endsWith("VIDEOWEBM")) return "WEBM";
        if (compact.equals("MOV") || compact.contains("QUICKTIME")) return "MOV";
        if (compact.equals("AVI") || compact.contains("XMSVIDEO")) return "AVI";
        if (compact.equals("MPEGTS") || compact.equals("TS") || compact.contains("MP2T")) {
            return "MPEG-TS";
        }
        if (compact.equals("TORRENT") || compact.equals("MAGNET")
                || compact.contains("XTORRENT")) return "TORRENT";
        if (compact.equals("MPG") || compact.equals("MPEG") || compact.contains("VIDEOMPEG")) {
            return "MPEG";
        }
        if (compact.equals("FLV") || compact.contains("XFLV")) return "FLV";
        if (compact.equals("WMV") || compact.contains("XMSWMV")) return "WMV";
        if (compact.equals("OGG") || compact.equals("OGV") || compact.contains("OGG")) return "OGG";
        if (compact.equals("3GP") || compact.contains("3GPP2")) return "3GP";
        // Generic MIME types such as video/* or application/octet-stream are not useful formats.
        return "";
    }

    private static String qualityLabel(int providerQuality, String linkName, String mediaUri) {
        if (providerQuality > 0 && providerQuality <= MAX_RELIABLE_QUALITY
                && providerQuality != UNKNOWN_PROVIDER_QUALITY) {
            return providerQuality == 2160 ? "4K" : providerQuality + "p";
        }
        String name = linkName == null ? "" : linkName;
        String uri = mediaUri == null ? "" : mediaUri;
        Matcher matcher = QUALITY_IN_TEXT.matcher(name + " " + uri);
        if (!matcher.find()) return "";
        String token = matcher.group(1).toLowerCase(Locale.ROOT);
        int resolution;
        if (token.contains("2160") || "4k".equals(token) || "uhd".equals(token)) {
            resolution = 2160;
        } else if (token.contains("1440") || "2k".equals(token) || "qhd".equals(token)) {
            resolution = 1440;
        } else if (token.contains("1080") || "fhd".equals(token)) {
            resolution = 1080;
        } else if (token.contains("720") || "hd".equals(token)) {
            resolution = 720;
        } else if (token.contains("480") || "sd".equals(token)) {
            resolution = 480;
        } else if (token.contains("360")) {
            resolution = 360;
        } else {
            return "";
        }
        return resolution == 2160 ? "4K" : resolution + "p";
    }

    private static String extractCleanSize(String value) {
        Matcher matcher = BRACKETED_SIZE.matcher(value);
        if (!matcher.find()) {
            matcher = SIZE_TOKEN.matcher(value);
            if (!matcher.find()) return "";
        }
        String size = matcher.group(1).replaceAll("\\s+", " ").trim();
        if (size.length() > 24) return "";
        return size.replaceAll("(?i)\\s*(KB|MB|GB)$", " $1").toUpperCase(Locale.ROOT);
    }

    private static String removeSizeTokens(String value) {
        String withoutBrackets = BRACKETED_SIZE.matcher(value).replaceAll(" ");
        return SIZE_TOKEN.matcher(withoutBrackets).replaceAll(" ");
    }

    private static String removeQualityToken(String value, String quality) {
        if ("4K".equalsIgnoreCase(quality)) {
            Pattern fourK = Pattern.compile("(?i)(?<![0-9a-z])(?:2160p?|4k|uhd)(?![0-9a-z])");
            return fourK.matcher(value).replaceAll(" ");
        }
        if (quality == null || !quality.endsWith("p")) return value;
        String numeric = quality.substring(0, quality.length() - 1);
        Pattern token = Pattern.compile("(?i)(?<![0-9])" + Pattern.quote(numeric)
                + "(?:\\s*p)?(?![0-9a-z])");
        return token.matcher(value).replaceAll(" ");
    }

    private static String removeFormatToken(String value, String format) {
        String aliases = formatTokenAliases(format);
        Pattern token = Pattern.compile("(?i)(?<![A-Za-z0-9])(?:" + aliases + ")"
                + "(?![A-Za-z0-9])");
        return token.matcher(value).replaceAll(" ");
    }

    private static String formatTokenAliases(String format) {
        switch (format.toUpperCase(Locale.ROOT)) {
            case "HLS": return "m3u8|hls";
            case "DASH": return "mpd|dash";
            case "TORRENT": return "torrent|magnet";
            case "MPEG": return "mpeg|mpg";
            default: return Pattern.quote(format);
        }
    }

    private static String formatFromUri(String mediaUri) {
        if (mediaUri == null || mediaUri.trim().isEmpty()) return "";
        String value = mediaUri.trim();
        if (value.regionMatches(true, 0, "magnet:", 0, "magnet:".length())) {
            return "TORRENT";
        }
        int query = value.indexOf('?');
        if (query >= 0) value = value.substring(0, query);
        int fragment = value.indexOf('#');
        if (fragment >= 0) value = value.substring(0, fragment);
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        String fileName = value.substring(slash + 1);
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        switch (fileName.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "m3u8": return "HLS";
            case "mpd": return "DASH";
            case "mp4": return "MP4";
            case "mkv": return "MKV";
            case "webm": return "WEBM";
            case "avi": return "AVI";
            case "mov": return "MOV";
            case "m4v": return "M4V";
            case "mpeg":
            case "mpg": return "MPEG";
            default: return "";
        }
    }

    private static String formatFromName(String name) {
        if (name == null || name.isEmpty()) return "";
        Matcher matcher = FORMAT_IN_NAME.matcher(name);
        while (matcher.find()) {
            String format = normalizeFormat(matcher.group(1));
            if (!format.isEmpty()) return format;
        }
        return "";
    }

    private static String cleanupName(String value) {
        String cleaned = value == null ? "" : value;
        cleaned = cleaned.replaceAll("\\[\\s*\\]|\\(\\s*\\)", " ")
                .replaceAll("\\s+", " ").trim();
        cleaned = cleaned.replaceAll("^[\\s\\-–—·|,:;.]+", "")
                .replaceAll("[\\s\\-–—·|,:;.]+$", "").trim();
        return cleaned.replaceAll("\\s+", " ");
    }

    private static String buildLabel(String name, String quality, String format, String size) {
        String qualityPrefix = quality.isEmpty() ? "" : "[" + quality + "] ";
        String formatSuffix = format.isEmpty() ? "" : " - " + format;
        String sizeSuffix = size.isEmpty() ? "" : " (" + size + ")";
        int availableNameChars = Math.max(1, MAX_LABEL_CHARS
                - qualityPrefix.length() - formatSuffix.length() - sizeSuffix.length());
        String boundedName = name.length() <= availableNameChars ? name
                : name.substring(0, Math.max(0, availableNameChars - 1)).trim() + "…";
        return qualityPrefix + boundedName + formatSuffix + sizeSuffix;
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
                || lowerDisplay.contains("magnet:") || lowerDisplay.startsWith("www.")
                || looksLikeBareUrl(lowerDisplay) ? "" : display;
    }

    private static boolean looksLikeBareUrl(String value) {
        return value.matches("^[a-z0-9.-]+\\.[a-z]{2,}(?::[0-9]{1,5})?(?:[/#?].*)?$");
    }
}
