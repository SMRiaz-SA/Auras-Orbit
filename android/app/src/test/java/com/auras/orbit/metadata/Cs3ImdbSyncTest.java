package com.auras.orbit.metadata;

import com.lagradost.cloudstream3.LoadResponse;
import com.lagradost.cloudstream3.MainAPIKt;
import com.lagradost.cloudstream3.MovieLoadResponse;
import com.lagradost.cloudstream3.OrbitCs3SourceCompat;
import com.lagradost.cloudstream3.TvType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public final class Cs3ImdbSyncTest {
    @Test public void kotlinExtensionUsesConfiguredPrefixAndPreservesOtherIds() throws Exception {
        String original = LoadResponse.configuredSimklIdPrefix();
        try {
            LoadResponse.Companion.setSimklIdPrefix("configured-sync");
            LoadResponse response = new MovieLoadResponse("Title", "url", "api", TvType.Movie,
                    "data", null, null, null, null, null, null, new ArrayList<>(), null,
                    null, false, new LinkedHashMap<>(), null, null, null, null, "url");
            LoadResponse.Companion.addTMDbId(response, "603");
            OrbitCs3SourceCompat.addImdbId(response, "tt0133093");
            assertFalse(response.getSyncData().containsKey(""));
            String encoded = response.getSyncData().get("configured-sync");
            assertEquals("tt0133093", MainAPIKt.getMapper().readTree(encoded).get("Imdb").asText());
            assertEquals("603", MainAPIKt.getMapper().readTree(encoded).get("Tmdb").asText());
        } finally {
            LoadResponse.Companion.setSimklIdPrefix(original);
        }
    }
}
