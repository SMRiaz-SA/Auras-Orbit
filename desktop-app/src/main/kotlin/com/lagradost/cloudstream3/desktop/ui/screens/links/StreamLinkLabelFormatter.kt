package com.lagradost.cloudstream3.desktop.ui.screens.links

import com.lagradost.cloudstream3.desktop.player.QualityDataHelper
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities

/** Formats the compact source label used by both the links list and player source overlay. */
internal object StreamLinkLabelFormatter {
    private val qualityTokenRegex = Regex(
        "(?i)(?<![a-z0-9])(?:2160p|1440p|1080p|720p|480p|360p|240p|144p|2160|1440|1080|720|480|360|240|144|4k|2k|uhd|qhd|fhd|hd|sd)(?![a-z0-9])",
    )
    private val formatTokenRegex = Regex(
        "(?i)(?<![a-z0-9])(?:m3u8|hls|mpd|dash|mp4|mkv|webm|avi|mov|m4v|mpeg|torrent|magnet)(?![a-z0-9])",
    )
    private val urlRegex = Regex("(?i)(?:https?://|magnet:|www\\.)\\S+")
    private val bareDomainUrlRegex = Regex(
        """(?i)(?<![a-z0-9@])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,}(?::[0-9]+)?(?![a-z0-9-])(?:[/?#][^\s\[\](){}<>]*)?""",
    )
    private val sizeTokenRegex = Regex("(?i)([0-9.]+)\\s*(MB|GB|KB)")
    private val emptyBracketsRegex = Regex("\\[\\s*\\]|\\(\\s*\\)|\\{\\s*\\}")
    private val whitespaceRegex = Regex("\\s+")
    private val sizeValueRegex = Regex("(?i)^([0-9.]+)\\s*(MB|GB|KB)$")

    fun format(link: ExtractorLink, isP2pEnabled: Boolean? = null): String {
        val quality = knownQuality(link)
        val format = format(link)
        val rawSize = extractCleanSize(link.name)
        val size = rawSize?.let(::normalizeSize)
        val name = cleanName(link.name, quality, format, rawSize)
            .ifBlank { "Provider link" }
        val formatLabel = format?.let {
            if (isTorrent(link) && isP2pEnabled == false) "$it · P2P OFF" else it
        }

        return buildList {
            quality?.let { add("[${QualityDataHelper.formatQuality(it)}]") }
            add(name)
            formatLabel?.let { add("- $it") }
        }.joinToString(" ")
            .let { base -> if (size == null) base else "$base ($size)" }
    }

    fun isAdaptive(link: ExtractorLink): Boolean =
        link.isM3u8 || link.isDash ||
            link.name.contains("HLS", ignoreCase = true) ||
            link.name.contains("DASH", ignoreCase = true) ||
            link.url.contains(".m3u8") || link.url.contains(".mpd")

    fun isTorrent(link: ExtractorLink): Boolean =
        link.type == ExtractorLinkType.TORRENT ||
            link.type == ExtractorLinkType.MAGNET ||
            link.url.startsWith("magnet:", ignoreCase = true)

    private fun knownQuality(link: ExtractorLink): Int? {
        val quality = QualityDataHelper.extractEffectiveQuality(link)
        return quality.takeIf { it > 0 && it != Qualities.Unknown.value }
    }

    private fun format(link: ExtractorLink): String? {
        if (isTorrent(link)) return "TORRENT"

        when (link.type) {
            ExtractorLinkType.M3U8 -> return "HLS"
            ExtractorLinkType.DASH -> return "DASH"
            ExtractorLinkType.TORRENT,
            ExtractorLinkType.MAGNET,
            -> return "TORRENT"
            else -> Unit
        }

        val urlPath = link.url.substringBefore('?').substringBefore('#')
        val extension = urlPath.substringAfterLast('/', missingDelimiterValue = urlPath)
            .substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
        val urlFormat = when (extension) {
            "m3u8" -> "HLS"
            "mpd" -> "DASH"
            "mp4" -> "MP4"
            "mkv" -> "MKV"
            "webm" -> "WEBM"
            "avi" -> "AVI"
            "mov" -> "MOV"
            "m4v" -> "M4V"
            "mpeg", "mpg" -> "MPEG"
            else -> null
        }
        if (urlFormat != null) return urlFormat

        return formatTokenRegex.find(link.name)?.value?.let(::canonicalFormat)
    }

    private fun cleanName(rawName: String, quality: Int?, format: String?, size: String?): String {
        var cleaned = rawName
            .replace(urlRegex, " ")
            .replace(bareDomainUrlRegex, " ")
            .replace(Regex("[\\p{Cc}]+"), " ")

        if (quality != null) {
            cleaned = qualityTokenRegex.replace(cleaned) { match ->
                if (qualityForToken(match.value) == quality) " " else match.value
            }
        }
        if (format != null) {
            cleaned = formatTokenRegex.replace(cleaned) { match ->
                if (canonicalFormat(match.value) == format) " " else match.value
            }
        }
        if (size != null) {
            cleaned = sizeTokenRegex.replace(cleaned) { match ->
                if (sameSizeToken(match.value, size)) " " else match.value
            }
        }

        cleaned = cleaned.replace(Regex("\\s+[-–—|:]\\s*/"), " /")

        var previous: String
        do {
            previous = cleaned
            cleaned = cleaned.replace(emptyBracketsRegex, " ")
        } while (cleaned != previous)

        return cleaned
            .replace(whitespaceRegex, " ")
            .trim()
            .trim(' ', '-', '–', '—', '|', ':', ',', ';', '.')
    }

    private fun normalizeSize(size: String): String {
        val match = sizeValueRegex.matchEntire(size.trim()) ?: return size.trim()
        return "${match.groupValues[1]} ${match.groupValues[2].uppercase()}"
    }

    private fun sameSizeToken(first: String, second: String): Boolean {
        val firstParts = sizeTokenRegex.matchEntire(first.trim()) ?: return false
        val secondParts = sizeTokenRegex.matchEntire(second.trim()) ?: return false
        if (!firstParts.groupValues[2].equals(secondParts.groupValues[2], ignoreCase = true)) return false

        val firstNumber = firstParts.groupValues[1].toBigDecimalOrNull()
        val secondNumber = secondParts.groupValues[1].toBigDecimalOrNull()
        return if (firstNumber != null && secondNumber != null) {
            firstNumber.compareTo(secondNumber) == 0
        } else {
            firstParts.groupValues[1].equals(secondParts.groupValues[1], ignoreCase = true)
        }
    }

    private fun qualityForToken(token: String): Int? = when (token.lowercase()) {
        "2160p", "2160", "4k", "uhd" -> Qualities.P2160.value
        "1440p", "1440", "2k", "qhd" -> Qualities.P1440.value
        "1080p", "1080", "fhd" -> Qualities.P1080.value
        "720p", "720", "hd" -> Qualities.P720.value
        "480p", "480", "sd" -> Qualities.P480.value
        "360p", "360" -> Qualities.P360.value
        "240p", "240" -> Qualities.P240.value
        "144p", "144" -> Qualities.P144.value
        else -> null
    }

    private fun canonicalFormat(token: String): String = when (token.lowercase()) {
        "m3u8", "hls" -> "HLS"
        "mpd", "dash" -> "DASH"
        "torrent", "magnet" -> "TORRENT"
        "webm" -> "WEBM"
        "mp4" -> "MP4"
        "mkv" -> "MKV"
        "avi" -> "AVI"
        "mov" -> "MOV"
        "m4v" -> "M4V"
        "mpeg" -> "MPEG"
        else -> token.uppercase()
    }
}
