package com.auras.orbit.player;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public final class SubtitleDisplayNameFormatterTest {
    @Test
    public void usesReadableLanguageAndOmitsRepeatedLanguageLabel() {
        assertEquals("English", SubtitleDisplayNameFormatter.format(
                "en", "English", false, false, 1));
    }

    @Test
    public void rendersLanguageRegionAsReadableLanguageName() {
        assertEquals("Portuguese (Brazil)", SubtitleDisplayNameFormatter.format(
                "pt-BR", "Portuguese", false, false, 1));
    }

    @Test
    public void keepsKnownSubtitleVariantsWithoutRepeatingLanguage() {
        assertEquals("English · SDH", SubtitleDisplayNameFormatter.format(
                "en", "English [SDH]", false, false, 1));
        assertEquals("English · Forced", SubtitleDisplayNameFormatter.format(
                "en", "English", true, false, 1));
    }

    @Test
    public void numbersOnlyIndistinguishableSubtitleNames() {
        assertEquals(Arrays.asList("English · 1", "English · 2", "English · SDH"),
                SubtitleDisplayNameFormatter.disambiguate(
                        Arrays.asList("English", "English", "English · SDH")));
    }

    @Test
    public void suppliesSimpleFallbackWhenNoLanguageOrLabelExists() {
        assertEquals("Subtitle 3", SubtitleDisplayNameFormatter.format(
                "", "", false, false, 3));
        assertEquals(Collections.singletonList("Subtitle 1"),
                SubtitleDisplayNameFormatter.disambiguate(Collections.singletonList("")));
    }

    @Test
    public void cleansKnownSubtitleExtensionsFromLocalFileNames() {
        assertEquals("French", SubtitleDisplayNameFormatter.format(
                "", "French.srt", false, false, 1));
        assertEquals("English · SDH", SubtitleDisplayNameFormatter.format(
                "", "English - SDH.vtt", false, false, 1));
        assertEquals("Subtitle 4", SubtitleDisplayNameFormatter.format(
                "", "Night.Mountain.Movie.srt", false, false, 4));
    }

    @Test
    public void recognizesNativeLanguageAndRegionNamesFromLocalFiles() {
        assertEquals("French", SubtitleDisplayNameFormatter.format(
                "", "Français.srt", false, false, 1));
        assertEquals("German", SubtitleDisplayNameFormatter.format(
                "", "Deutsch.srt", false, false, 2));
        assertEquals("French", SubtitleDisplayNameFormatter.format(
                "", "Fran\u0063\u0327ais.srt", false, false, 2));
        assertEquals("French (Canada)", SubtitleDisplayNameFormatter.format(
                "", "French (Canada).srt", false, false, 3));
    }

    @Test
    public void preservesBothClosedCaptionAndHearingImpairedVariants() {
        assertEquals("English · CC · SDH", SubtitleDisplayNameFormatter.format(
                "en", "English CC SDH", false, false, 1));
    }
}
