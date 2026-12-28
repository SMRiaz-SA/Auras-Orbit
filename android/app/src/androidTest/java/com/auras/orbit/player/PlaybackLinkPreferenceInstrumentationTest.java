package com.auras.orbit.player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.auras.orbit.providers.ProviderLinkCandidate;
import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.providers.ProviderSubtitleCandidate;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class PlaybackLinkPreferenceInstrumentationTest {
    private static ProviderLinkCandidate candidate(String id, String uri, String server,
            int quality, Map<String,String> headers) {
        return new ProviderLinkCandidate(id, id, server, uri, "", quality, "VIDEO", "", headers);
    }
    @Test public void deduplicationPreservesDifferentHeadersAndSourcePreference() {
        String uri = "https://fixture.invalid/video.mp4";
        ProviderLinkCandidate low = candidate("low",uri,"A",360,Collections.emptyMap());
        ProviderLinkCandidate high = candidate("high",uri,"A",1080,Collections.emptyMap());
        ProviderLinkCandidate protectedLink = candidate("protected",uri,"B",720,Collections.singletonMap("X-Mirror","B"));
        ProviderSubtitleCandidate s1 = new ProviderSubtitleCandidate("one","en","https://fixture.invalid/en.vtt",Collections.emptyMap());
        ProviderSubtitleCandidate s2 = new ProviderSubtitleCandidate("two","en","https://fixture.invalid/en.vtt",Collections.emptyMap());
        PlaybackRequest request = PlaybackRequest.fromProviderLinkResult("profile",
                new PlaybackRequest.MediaMetadata("title","fixture","Title","Movie","2026","",""),
                null,new ProviderLinkResult(true, Arrays.asList(low,high,protectedLink),Arrays.asList(s1,s2),""),
                "Fixture",0L);
        assertEquals(2,request.sources.size());
        assertEquals(1080,request.getDefaultSource().providerLinkQuality);
        assertEquals(1,request.getDefaultSource().subtitles.size());
        List<PlaybackRequest.Source> preferred = SourcePreferences.order(request.sources,720,"");
        assertEquals(720,preferred.get(0).providerLinkQuality);
        assertEquals("B",SourcePreferences.order(request.sources,0,"B").get(0).providerLinkSource);
    }
}
