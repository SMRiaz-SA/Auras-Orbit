package com.lagradost.cloudstream3.desktop.torrent

import okhttp3.Dns
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder

object TorrentMagnetUri {
    fun fromInfoHash(infoHash: String, sources: List<String> = emptyList()): String {
        return fromInfoHash(infoHash, sources, Dns.SYSTEM)
    }

    @Suppress("UNUSED_PARAMETER")
    internal fun fromInfoHash(infoHash: String, sources: List<String>, resolver: Dns): String {
        // Hash-only magnets have no metainfo yet to identify private torrents. Keep only
        // supplied tracker tiers so a public fallback cannot leak a private info hash.
        val trackers = sources.mapNotNull(::trackerUrl).distinct()
        return buildString {
            append("magnet:?xt=urn:btih:")
            append(infoHash.trim())
            trackers.forEach { tracker ->
                append("&tr=")
                append(URLEncoder.encode(tracker, "UTF-8"))
            }
        }
    }

    /** Keep backend-supported tracker URLs and literal peer hints; drop unsupported fetch extensions. */
    @Suppress("UNUSED_PARAMETER")
    internal fun sanitize(
        raw: String,
        resolver: Dns = Dns.SYSTEM,
        addressAllowed: (InetAddress) -> Boolean = TorrentDestinationPolicy::isSafeAddress,
    ): String {
        require(raw.length in 1..8192 && raw.startsWith("magnet:?", ignoreCase = true)) {
            "Invalid torrent magnet"
        }
        require(!raw.contains('#')) { "Invalid torrent magnet" }
        val rawQuery = raw.substringAfter('?', missingDelimiterValue = "")
        val output = rawQuery.split('&').mapNotNull { part ->
            if (part.isEmpty()) return@mapNotNull null
            val rawKey = part.substringBefore('=')
            val rawValue = part.substringAfter('=', missingDelimiterValue = "")
            val key = runCatching { java.net.URLDecoder.decode(rawKey, Charsets.UTF_8) }.getOrNull()
                ?.lowercase()
                ?: return@mapNotNull null
            val value = runCatching { java.net.URLDecoder.decode(rawValue, Charsets.UTF_8) }.getOrNull()
                ?: return@mapNotNull null
            val sanitizedValue = when (key) {
                "xt", "dn", "xl", "kt", "so" -> value.takeIf(String::isNotBlank)
                "tr" -> TorrentDestinationPolicy.normalizeTrackerUrl(value, TRACKER_SCHEMES)
                "ws", "as", "xs", "mt" -> null
                "x.pe" -> safePeerAddress(value, addressAllowed)
                else -> null // Keep unknown extensions from introducing unreviewed fetch paths.
            } ?: return@mapNotNull null
            if (key == "xt" && value.matches(Regex("[A-Za-z0-9:._-]+"))) {
                "xt=$value"
            } else {
                "${encode(key)}=${encode(sanitizedValue)}"
            }
        }
        require(output.any { it.substringBefore('=').equals("xt", ignoreCase = true) }) {
            "Torrent magnet has no info hash"
        }
        return "magnet:?${output.joinToString("&")}"
    }

    private fun safePeerAddress(raw: String, addressAllowed: (InetAddress) -> Boolean): String? {
        return try {
            val peer = URI("http://$raw")
            val host = peer.host
            val literal = host?.let { TorrentDestinationPolicy.publicIpv4Literal(it, addressAllowed) }
            if (literal != null && peer.userInfo == null && peer.path.isNullOrEmpty() && peer.query == null &&
                peer.fragment == null && peer.port in 1..65535
            ) {
                "$literal:${peer.port}"
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun trackerUrl(source: String): String? {
        val tracker = source.trim().replace(Regex("^tracker:", RegexOption.IGNORE_CASE), "")
            .takeIf { it.isNotBlank() } ?: return null
        return TorrentDestinationPolicy.normalizeTrackerUrl(tracker, TRACKER_SCHEMES)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

    private val TRACKER_SCHEMES = setOf("udp", "udp4", "udp6", "http", "https")
}
