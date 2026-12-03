package com.auras.orbit.player;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Builds short, consistent subtitle names from provider and player track metadata. */
public final class SubtitleDisplayNameFormatter {
    private static final Pattern LANGUAGE_TAG = Pattern.compile(
            "(?i)^[a-z]{2,3}(?:[-_][a-z0-9]{2,8})*$");
    private static final Pattern VARIANT = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:forced|sdh|cc|closed[ _-]?captions?|hearing[ _-]?impaired)(?![a-z0-9])");
    private static final Pattern SUBTITLE_EXTENSION = Pattern.compile(
            "(?i)\\.(?:srt|vtt|ass|ssa|ttml|xml)$");
    private static final Pattern URL = Pattern.compile("(?i)(?:[a-z][a-z0-9+.-]*://|magnet:)");
    private static final Map<String, String> LANGUAGE_NAME_ALIASES = languageNameAliases();

    private SubtitleDisplayNameFormatter() { }

    public static String format(String language, String label, boolean forced,
            boolean captions, int fallbackOrdinal) {
        String cleanLanguage = clean(language);
        String cleanLabel = clean(label);
        boolean isForced = forced || hasVariant("forced", cleanLanguage, cleanLabel);
        boolean isSdh = hasVariant("sdh|hearing[ _-]?impaired", cleanLanguage, cleanLabel);
        boolean isCaption = captions || hasVariant("cc|closed[ _-]?captions?", cleanLanguage, cleanLabel);

        String base = languageName(cleanLanguage);
        if (base.isEmpty()) base = languageName(cleanLabel);
        if (base.isEmpty()) base = "Subtitle " + Math.max(1, fallbackOrdinal);

        StringBuilder result = new StringBuilder(base);
        if (isForced) result.append(" · Forced");
        if (isCaption) result.append(" · CC");
        if (isSdh) result.append(" · SDH");
        return result.toString();
    }

    /** Adds ordinals only when two or more otherwise identical entries would look the same. */
    public static List<String> disambiguate(List<String> labels) {
        if (labels == null || labels.isEmpty()) return Collections.emptyList();
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (int i = 0; i < labels.size(); i++) {
            String label = clean(labels.get(i));
            if (label.isEmpty()) label = "Subtitle " + (i + 1);
            String key = label.toLowerCase(Locale.ROOT);
            totals.put(key, totals.getOrDefault(key, 0) + 1);
        }
        Map<String, Integer> seen = new LinkedHashMap<>();
        ArrayList<String> result = new ArrayList<>(labels.size());
        for (int i = 0; i < labels.size(); i++) {
            String label = clean(labels.get(i));
            if (label.isEmpty()) label = "Subtitle " + (i + 1);
            String key = label.toLowerCase(Locale.ROOT);
            int total = totals.getOrDefault(key, 0);
            if (total > 1) {
                int ordinal = seen.getOrDefault(key, 0) + 1;
                seen.put(key, ordinal);
                label += " · " + ordinal;
            }
            result.add(label);
        }
        return Collections.unmodifiableList(result);
    }

    private static String languageName(String value) {
        String withoutVariant = VARIANT.matcher(value).replaceAll(" ");
        withoutVariant = SUBTITLE_EXTENSION.matcher(withoutVariant).replaceFirst("");
        withoutVariant = trimSeparators(withoutVariant);
        if (withoutVariant.isEmpty() || URL.matcher(withoutVariant).find()) return "";
        String tag = withoutVariant.replace('_', '-');
        if (LANGUAGE_TAG.matcher(tag).matches()) {
            Locale locale = Locale.forLanguageTag(tag);
            String language = locale.getLanguage();
            if (!language.isEmpty() && !"und".equalsIgnoreCase(language)) {
                String display = locale.getDisplayName(Locale.ENGLISH).trim();
                if (!display.isEmpty() && !display.equalsIgnoreCase(tag)) return display;
            }
            return "";
        }
        return LANGUAGE_NAME_ALIASES.getOrDefault(aliasKey(withoutVariant), "");
    }

    private static Map<String, String> languageNameAliases() {
        Locale[] available = Locale.getAvailableLocales();
        LinkedHashMap<String, Locale> languageLocales = new LinkedHashMap<>();
        for (Locale locale : available) {
            String language = locale.getLanguage();
            if (language != null && !language.isEmpty() && !"und".equalsIgnoreCase(language)) {
                languageLocales.putIfAbsent(language, locale);
            }
        }
        LinkedHashMap<String, String> aliases = new LinkedHashMap<>();
        for (Locale locale : languageLocales.values()) {
            String english = locale.getDisplayLanguage(Locale.ENGLISH).trim();
            if (english.isEmpty() || "undetermined".equalsIgnoreCase(english)) continue;
            addLanguageAlias(aliases, english, english);
            addLanguageAlias(aliases, locale.getDisplayLanguage(locale), english);
            addLanguageAlias(aliases, locale.getDisplayLanguage(Locale.getDefault()), english);
        }
        for (Locale locale : available) {
            if (locale.getLanguage().isEmpty() || locale.getCountry().isEmpty()) continue;
            String englishName = locale.getDisplayName(Locale.ENGLISH).trim();
            if (englishName.isEmpty()) continue;
            addLanguageAlias(aliases, englishName, englishName);
            addLanguageAlias(aliases, locale.getDisplayName(locale), englishName);
            addLanguageAlias(aliases, locale.getDisplayName(Locale.getDefault()), englishName);
        }
        return Collections.unmodifiableMap(aliases);
    }

    private static void addLanguageAlias(Map<String, String> aliases, String name, String englishName) {
        if (name == null || name.trim().isEmpty() || englishName == null || englishName.trim().isEmpty()) return;
        aliases.putIfAbsent(aliasKey(name), englishName.trim());
    }

    private static String aliasKey(String value) {
        return Normalizer.normalize(value.trim(), Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    private static boolean hasVariant(String variantPattern, String... values) {
        Pattern pattern = Pattern.compile("(?i)(?<![a-z0-9])(?:" + variantPattern
                + ")(?![a-z0-9])");
        for (String value : values) if (pattern.matcher(value).find()) return true;
        return false;
    }

    private static String clean(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String normalized = value.replace('\u200e', ' ').replace('\u200f', ' ')
                .replace('\u202a', ' ').replace('\u202b', ' ').replace('\u202c', ' ')
                .replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        return normalized.length() > 200 ? normalized.substring(0, 200).trim() : normalized;
    }

    private static String trimSeparators(String value) {
        String trimmed = value.replaceAll("\\[\\s*\\]|\\(\\s*\\)|\\{\\s*\\}", " ").trim();
        boolean unwrapped;
        do {
            unwrapped = false;
            if ((trimmed.startsWith("[") && trimmed.endsWith("]"))
                    || (trimmed.startsWith("(") && trimmed.endsWith(")"))
                    || (trimmed.startsWith("{") && trimmed.endsWith("}"))) {
                trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
                unwrapped = true;
            }
        } while (unwrapped && !trimmed.isEmpty());
        return trimmed.replaceAll("^[\\s._:|·•\\-–—]+", "")
                .replaceAll("[\\s._:|·•\\-–—]+$", "").trim();
    }

}
