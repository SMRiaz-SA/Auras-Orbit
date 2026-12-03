package com.auras.orbit.metadata;

/** Ephemeral, typed YouTube trailer metadata returned for one exact TMDB title ID. */
public final class TmdbTrailerVideo {
    public final String key;
    public final String name;
    public final String languageCode;
    public final String countryCode;

    public TmdbTrailerVideo(String key, String name, String languageCode, String countryCode) {
        this.key = required(key, 11);
        if (!this.key.matches("[A-Za-z0-9_-]{11}")) {
            throw new IllegalArgumentException("Invalid YouTube video key.");
        }
        this.name = bounded(name, 240);
        this.languageCode = bounded(languageCode, 16);
        this.countryCode = bounded(countryCode, 8);
    }

    public String youtubeUrl() {
        return "https://www.youtube.com/watch?v=" + key;
    }

    private static String required(String value, int maximum) {
        String cleaned = value == null ? "" : value.trim();
        if (cleaned.isEmpty() || cleaned.length() > maximum) {
            throw new IllegalArgumentException("Invalid trailer metadata.");
        }
        return cleaned;
    }

    private static String bounded(String value, int maximum) {
        String cleaned = value == null ? "" : value.trim();
        if (cleaned.length() > maximum || containsIsoControl(cleaned)) {
            return "";
        }
        return cleaned;
    }

    private static boolean containsIsoControl(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) return true;
        }
        return false;
    }
}
