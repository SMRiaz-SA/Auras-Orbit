package com.lagradost.cloudstream3.desktop.ui.screens.links

import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class StreamLinkLabelFormatterTest {
    @Test
    fun `formats compact universal playback label and removes provider hostnames`() = runBlocking {
        val link = newExtractorLink(
            source = "VidLink",
            name = "[1080p] VidLink - HLS (2.4 GB)",
            url = "https://cdn.example.rocks/path/playlist.m3u8",
        )

        assertEquals("[1080p] VidLink - HLS (2.4 GB)", StreamLinkLabelFormatter.format(link))
    }

    @Test
    fun `removes bare domains with newer suffixes from provider names`() = runBlocking {
        val link = newExtractorLink(
            source = "VidLink",
            name = "VidLink cdn.example.rocks/path/playlist.m3u8",
            url = "https://cdn.example.rocks/path/playlist.m3u8",
        )

        assertEquals("VidLink - HLS", StreamLinkLabelFormatter.format(link))
    }

    @Test
    fun `removes separator left behind when provider quality is removed`() = runBlocking {
        val link = newExtractorLink(
            source = "FrameX",
            name = "FrameX [Giant (English) - 1080p / Auto] - HLS",
            url = "https://cdn.example.test/path/playlist.m3u8",
        )

        assertEquals("[1080p] FrameX [Giant (English) / Auto] - HLS", StreamLinkLabelFormatter.format(link))
    }
}
