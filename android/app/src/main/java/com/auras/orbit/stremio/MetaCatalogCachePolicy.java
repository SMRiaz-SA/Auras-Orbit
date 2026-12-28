package com.auras.orbit.stremio;

import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Only explicitly public, fresh catalog previews are eligible for persistence. */
final class MetaCatalogCachePolicy {
    static final long MAX_TTL_MS = 300_000L;
    private MetaCatalogCachePolicy() {}

    static boolean publicManifest(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && "/manifest.json".equalsIgnoreCase(uri.getRawPath());
        } catch (RuntimeException invalid) { return false; }
    }

    static long httpExpiry(List<String> control, String age, String date, String vary,
                           String setCookie, long sent, long received) {
        if (control == null || vary != null || setCookie != null
                || received <= 0 || sent <= 0 || received < sent) return 0L;
        boolean publiclyCacheable = false;
        long maxAgeSeconds = -1;
        try {
            for (String header : control) for (String raw : header.split(",")) {
                String directive = raw.trim().toLowerCase(Locale.ROOT);
                if (directive.equals("public")) publiclyCacheable = true;
                else if (directive.startsWith("max-age=")) {
                    if (maxAgeSeconds >= 0) return 0L;
                    String seconds = directive.substring(8).trim();
                    if (!seconds.matches("[0-9]{1,9}")) return 0L;
                    maxAgeSeconds = Long.parseLong(seconds);
                } else if (directive.startsWith("no-cache") || directive.startsWith("no-store")
                        || directive.startsWith("private") || directive.startsWith("must-revalidate")
                        || directive.startsWith("proxy-revalidate")) return 0L;
            }
            if (!publiclyCacheable || maxAgeSeconds <= 0) return 0L;
            long ageMs = 0;
            if (age != null) {
                if (!age.matches("[0-9]{1,9}")) return 0L;
                ageMs = Long.parseLong(age) * 1000L;
            }
            long apparentAge = date == null ? 0L : Math.max(0L, received -
                    ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME)
                            .toInstant().toEpochMilli());
            long correctedAge = Math.max(apparentAge, ageMs + received - sent);
            long remaining = Math.min(MAX_TTL_MS, maxAgeSeconds * 1000L - correctedAge);
            return remaining > 0 ? received + remaining : 0L;
        } catch (RuntimeException invalid) { return 0L; }
    }

    static long combineExpiry(long httpExpiry, Integer bodySeconds, long now) {
        if (httpExpiry <= now || bodySeconds == null || bodySeconds <= 0) return 0L;
        return Math.min(httpExpiry, now + Math.min(MAX_TTL_MS, 1000L * bodySeconds));
    }

    static boolean safePreview(StremioModels.MetaPreview item) {
        return item != null && item.id != null && item.id.matches("tt[0-9]{7,10}")
                && ("movie".equals(item.type) || "series".equals(item.type))
                && item.name != null && !item.name.trim().isEmpty() && item.name.length() <= 512
                && safeArt(item.poster) && safeArt(item.background) && safeArt(item.logo)
                && bounded(item.description, 8192) && bounded(item.releaseInfo, 256)
                && bounded(item.imdbRating, 64) && item.genres != null && item.genres.size() <= 128
                && item.genres.stream().allMatch(genre -> genre != null && genre.length() <= 128);
    }

    private static boolean safeArt(String url) {
        return url == null || url.isEmpty()
                || url.matches("https://image\\.tmdb\\.org/t/p/(original|[wh][0-9]{1,5})/[A-Za-z0-9_-]{1,180}\\.[A-Za-z0-9]{2,5}")
                || url.matches("https://images\\.metahub\\.space/(poster|background|logo)/(small|medium|large|original)/tt[0-9]{7,10}/img");
    }

    private static boolean bounded(String value, int max) {
        return value == null || value.length() <= max;
    }
}
