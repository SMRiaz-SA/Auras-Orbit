package com.lagradost.cloudstream3.desktop.player

import java.util.Locale

/** Produces concise, language-first labels for subtitle tracks in every desktop player menu. */
internal object SubtitleDisplayNameFormatter {
    private val forcedVariantRegex = Regex("(?i)\\bforced\\b")
    private val ccVariantRegex = Regex("(?i)\\b(?:cc|closed[\\s-]+captions?)\\b")
    private val sdhVariantRegex = Regex("(?i)\\b(?:sdh|hearing[\\s-]+impaired|hard[\\s-]+of[\\s-]+hearing)\\b")
    private val anySubtitleVariantRegex = Regex(
        "(?i)\\b(?:forced|cc|closed[\\s-]+captions?|sdh|hearing[\\s-]+impaired|hard[\\s-]+of[\\s-]+hearing)\\b",
    )
    private val subtitleUrlRegex = Regex("(?i)(?:https?://|www\\.)\\S+|\\b(?:[a-z0-9-]+\\.)+[a-z]{2,}(?:/\\S*)?")
    private val subtitleFileExtensionRegex = Regex("(?i)\\.(?:srt|vtt|ass|ssa|ttml|xml)$")
    private val knownLanguageNames = Locale.getAvailableLocales()
        .map { it.getDisplayLanguage(Locale.ENGLISH).trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() && it != "undetermined" }
        .toSet() + ISO_639_LANG_MAP.values.map { it.lowercase(Locale.ROOT) }

    fun format(
        language: String?,
        title: String? = null,
        isForced: Boolean = false,
        isSdh: Boolean = false,
        fallbackOrdinal: Int = 1,
    ): String {
        val metadataText = subtitleUrlRegex.replace("${language.orEmpty()} ${title.orEmpty()}", " ")
        val variants = mutableSetOf<String>()
        if (forcedVariantRegex.containsMatchIn(metadataText)) variants += "Forced"
        if (ccVariantRegex.containsMatchIn(metadataText)) variants += "CC"
        if (sdhVariantRegex.containsMatchIn(metadataText)) variants += "SDH"
        if (isForced) variants += "Forced"
        if (isSdh) variants += "SDH"

        val baseLanguage = resolveLanguage(language)
            ?: resolveLanguage(title)
            ?: "Subtitle ${fallbackOrdinal.coerceAtLeast(1)}"

        return buildList {
            add(baseLanguage)
            if ("Forced" in variants) add("Forced")
            if ("CC" in variants) add("CC")
            if ("SDH" in variants) add("SDH")
        }.joinToString(" · ")
    }

    /** Adds stable ordinals only when two options would otherwise have the same visible name. */
    fun disambiguate(labels: List<String>): List<String> {
        val counts = labels.groupingBy { it.trim().lowercase(Locale.ROOT) }.eachCount()
        val seen = mutableMapOf<String, Int>()
        return labels.map { label ->
            val key = label.trim().lowercase(Locale.ROOT)
            if ((counts[key] ?: 0) < 2) {
                label
            } else {
                val ordinal = (seen[key] ?: 0) + 1
                seen[key] = ordinal
                "$label · $ordinal"
            }
        }
    }

    private fun resolveLanguage(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val cleaned = cleanLanguageCandidate(value).replace('_', '-').trim()
        if (cleaned.isEmpty()) return null
        val normalized = cleaned.lowercase(Locale.ROOT)
        if (normalized in setOf("und", "zxx", "unknown", "undetermined", "auto")) return null
        ISO_639_LANG_MAP[normalized]?.let { return it }

        val locale = Locale.forLanguageTag(cleaned)
        val displayLanguage = locale.getDisplayLanguage(Locale.ENGLISH).trim()
        if (displayLanguage.isNotEmpty() &&
            !displayLanguage.equals(normalized, ignoreCase = true) &&
            !displayLanguage.equals("Undetermined", ignoreCase = true)
        ) {
            val region = locale.getDisplayCountry(Locale.ENGLISH).trim()
            return if (region.isNotEmpty()) "$displayLanguage ($region)" else displayLanguage
        }

        // Provider labels can be language names rather than codes. For track titles, accept only
        // names known to the runtime so filenames and source names do not become language labels.
        if (normalized !in knownLanguageNames) return null
        return cleaned.split(Regex("\\s+")).joinToString(" ") { word ->
            word.replaceFirstChar { char -> if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString() }
        }
    }

    private fun cleanLanguageCandidate(value: String): String {
        return value.replace(subtitleFileExtensionRegex, "")
            .replace(subtitleUrlRegex, " ")
            .replace(anySubtitleVariantRegex, " ")
            .replace(Regex("(?i)\\b(?:pgs|vobsub|default|external)\\b"), " ")
            .replace(Regex("[\\[\\](){}]"), " ")
            .replace(Regex("[\\s·,|_:/–—]+"), " ")
            .trim { it.isWhitespace() || it == '-' }
    }
}
