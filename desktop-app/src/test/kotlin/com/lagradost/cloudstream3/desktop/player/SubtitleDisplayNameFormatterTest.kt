package com.lagradost.cloudstream3.desktop.player

import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleDisplayNameFormatterTest {
    @Test
    fun `uses readable language without repeating a language code title`() {
        assertEquals(
            "English",
            cleanTrackDisplayName(
                type = "sub",
                id = 1,
                rawTitle = "eng",
                rawLang = "en",
            ),
        )
    }

    @Test
    fun `shows forced and hearing impaired variants as concise suffixes`() {
        assertEquals(
            "English · Forced · CC",
            cleanTrackDisplayName(
                type = "sub",
                id = 1,
                rawTitle = "English (CC)",
                rawLang = "en",
                isForced = true,
            ),
        )
    }

    @Test
    fun `keeps closed captions distinct from SDH`() {
        assertEquals(
            "English · CC",
            SubtitleDisplayNameFormatter.format(language = "en", title = "English Closed Captions"),
        )
        assertEquals(
            "English · SDH",
            SubtitleDisplayNameFormatter.format(language = "en", title = "English Hearing Impaired"),
        )
    }

    @Test
    fun `shows both closed captions and SDH when both are declared`() {
        assertEquals(
            "English · CC · SDH",
            SubtitleDisplayNameFormatter.format(
                language = "en",
                title = "English Closed Captions SDH",
            ),
        )
    }

    @Test
    fun `omits default external and codec implementation details`() {
        assertEquals(
            "English",
            cleanTrackDisplayName(
                type = "sub",
                id = 1,
                rawTitle = "English",
                rawLang = "eng",
                codec = "hdmv_pgs_subtitle",
                isDefault = true,
                isExternal = true,
            ),
        )
    }

    @Test
    fun `uses subtitle ordinal when language metadata is unavailable`() {
        assertEquals(
            "Subtitle 7",
            cleanTrackDisplayName(
                type = "sub",
                id = 7,
                rawTitle = null,
                rawLang = null,
            ),
        )
    }

    @Test
    fun `adds ordinals only to duplicate visible labels`() {
        assertEquals(
            listOf("English · 1", "English · 2", "English · Forced"),
            SubtitleDisplayNameFormatter.disambiguate(
                listOf("English", "English", "English · Forced"),
            ),
        )
    }

    @Test
    fun `keeps regional language tags readable`() {
        assertEquals(
            "Portuguese (Brazil)",
            SubtitleDisplayNameFormatter.format(language = "pt-BR"),
        )
    }

    @Test
    fun `does not mistake Hindi code for a hearing impaired marker or display URLs`() {
        assertEquals("Hindi", SubtitleDisplayNameFormatter.format(language = "hi"))
        assertEquals(
            "Subtitle 3",
            SubtitleDisplayNameFormatter.format(
                language = null,
                title = "cdn.example.rocks/forced.srt",
                fallbackOrdinal = 3,
            ),
        )
    }

    @Test
    fun `recognizes a language-only subtitle filename without exposing arbitrary filenames`() {
        assertEquals(
            "French",
            cleanTrackDisplayName(type = "sub", id = 4, rawTitle = "French.srt", rawLang = null),
        )
        assertEquals(
            "Subtitle 4",
            cleanTrackDisplayName(type = "sub", id = 4, rawTitle = "MovieRip123.srt", rawLang = null),
        )
    }
}
