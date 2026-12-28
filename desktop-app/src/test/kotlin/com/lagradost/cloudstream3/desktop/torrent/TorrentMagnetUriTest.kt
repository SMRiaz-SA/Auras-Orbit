package com.lagradost.cloudstream3.desktop.torrent

import okhttp3.Dns
import org.junit.jupiter.api.Test
import java.net.URLDecoder
import java.net.UnknownHostException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TorrentMagnetUriTest {
    private val hash = "B127082DEC04240FB9D617C23BFA3DF47E2DC0C7"

    @Test
    fun preservesAllTrackersFromTheUserMagnetWithoutResolvingThem() {
        val magnet = "magnet:?xt=urn:btih:$hash&dn=Home+Alone+%281990%29+%5B720p%5D+%5BYTS.GG%5D" +
            "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce" +
            "&tr=udp%3A%2F%2Ftracker.torrent.eu.org%3A451%2Fannounce" +
            "&tr=udp%3A%2F%2Ftracker.dler.org%3A6969%2Fannounce" +
            "&tr=udp%3A%2F%2Fopen.stealth.si%3A80%2Fannounce" +
            "&tr=https%3A%2F%2Ftracker.moeblog.cn%3A443%2Fannounce" +
            "&dk=6cDZk3BZFFELyAlTl59gX4GqahIhtOZx33WFNcKT2Aoq-I-V" +
            "&tr=https%3A%2F%2Ftracker.zhuqiy.com%3A443%2Fannounce"
        val resolver = Dns { host -> throw UnknownHostException("Tracker sanitation must not resolve $host") }

        val sanitized = TorrentMagnetUri.sanitize(magnet, resolver)

        assertEquals(
            listOf(
                "udp://tracker.opentrackr.org:1337/announce",
                "udp://tracker.torrent.eu.org:451/announce",
                "udp://tracker.dler.org:6969/announce",
                "udp://open.stealth.si:80/announce",
                "https://tracker.moeblog.cn:443/announce",
                "https://tracker.zhuqiy.com:443/announce",
            ),
            sanitized.substringAfter('?').split('&').mapNotNull { part ->
                if (part.substringBefore('=') != "tr") {
                    null
                } else {
                    URLDecoder.decode(part.substringAfter('='), Charsets.UTF_8)
                }
            },
        )
        assertTrue(sanitized.contains("xt=urn:btih:$hash"))
        assertTrue(sanitized.contains("Home+Alone"))
    }

    @Test
    fun preservesBackendSupportedSchemesAndDropsMalformedOrUnsupportedTrackerUrls() {
        val magnet = "magnet:?xt=urn:btih:$hash" +
            "&tr=udp4%3A%2F%2Fmixed.test%3A7000%2Fannounce%3Fx%3D1" +
            "&tr=udp6%3A%2F%2F%5B2001%3Adb8%3A%3A1%5D%3A7001%2Fannounce" +
            "&tr=http%3A%2F%2Ftracker.test%3A80%2Fannounce" +
            "&tr=ftp%3A%2F%2Ftracker.test%2Fannounce" +
            "&tr=http%3A%2F%2Fuser%40tracker.test%2Fannounce" +
            "&tr=https%3A%2F%2Ftracker.test%3A99999%2Fannounce" +
            "&tr=https%3A%2F%2Ftracker.test%3A%2Fannounce%23fragment"

        val sanitized = TorrentMagnetUri.sanitize(magnet)
        val trackers = sanitized.substringAfter('?').split('&').mapNotNull { part ->
            if (part.substringBefore('=') != "tr") {
                null
            } else {
                URLDecoder.decode(part.substringAfter('='), Charsets.UTF_8)
            }
        }

        assertEquals(
            listOf(
                "udp4://mixed.test:7000/announce?x=1",
                "udp6://[2001:db8::1]:7001/announce",
                "http://tracker.test:80/announce",
            ),
            trackers,
        )
    }

    @Test
    fun dropsUnsupportedMagnetFetchExtensionsAndKeepsOnlyLiteralSafePeerHints() {
        val sanitized = TorrentMagnetUri.sanitize(
            "magnet:?xt=urn:btih:$hash&ws=https%3A%2F%2Fseed.test%2Ffile" +
                "&as=https%3A%2F%2Fseed.test%2Fsource&xs=https%3A%2F%2Fseed.test%2Fsource" +
                "&mt=https%3A%2F%2Fseed.test%2Fmetadata&x.pe=127.0.0.1%3A6881&x.pe=8.8.4.4%3A6882",
        )

        assertFalse(sanitized.contains("ws="))
        assertFalse(sanitized.contains("as="))
        assertFalse(sanitized.contains("xs="))
        assertFalse(sanitized.contains("mt="))
        assertFalse(sanitized.contains("127.0.0.1"))
        assertTrue(sanitized.contains("x.pe=8.8.4.4%3A6882"))
    }

    @Test
    fun infoHashPreservesSyntacticallyValidProviderTrackersWithoutAddingDefaults() {
        val magnet = TorrentMagnetUri.fromInfoHash(
            hash,
            listOf("tracker:https://private.test:443/announce?pass=secret", "udp://mixed.test:6969/announce"),
            Dns { host -> throw UnknownHostException("Tracker generation must not resolve $host") },
        )

        assertTrue(magnet.contains("https%3A%2F%2Fprivate.test%3A443%2Fannounce%3Fpass%3Dsecret"))
        assertTrue(magnet.contains("udp%3A%2F%2Fmixed.test%3A6969%2Fannounce"))
        assertEquals(2, Regex("&tr=").findAll(magnet).count())
    }

    @Test
    fun hashOnlyInfoHashDoesNotAddTrackersBeforeMetainfoIsKnown() {
        val magnet = TorrentMagnetUri.fromInfoHash(hash)

        assertEquals("magnet:?xt=urn:btih:$hash", magnet)
    }
}
