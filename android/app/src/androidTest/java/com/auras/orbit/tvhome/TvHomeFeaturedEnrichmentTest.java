package com.auras.orbit.tvhome;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.auras.orbit.OrbitApplication;
import com.auras.orbit.profile.LocalProfileStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class TvHomeFeaturedEnrichmentTest {
    @Test public void coldOpaqueLogoIsRefreshedWithExistingBackdrop() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.queuerender",c.getPackageName());
        org.junit.Assume.assumeTrue(TvHomeIntegration.supported(c));
        LocalProfileStore profiles=((OrbitApplication)c.getApplicationContext()).getLocalProfileStore();
        LocalProfileStore.Profile previous=profiles.getActiveProfile();
        LocalProfileStore.Profile fixture=profiles.createProfile("Cold logo qualification");
        profiles.selectProfile(fixture.id);
        String url="https://example.invalid/detail";
        String backdrop="https://image.tmdb.org/t/p/w1280/fixture.jpg";
        String logo="https://example.invalid/private-logo.png?token=fixture";
        String ref=com.auras.orbit.artwork.ArtworkRepository.sourceReference(fixture.id,"fixture-provider",logo);
        MediaItem seed=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","");
        MediaItem details=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","","",
                Collections.emptyList(),0,"","",logo,Collections.emptyMap());
        try {
            TvHomeIntegration.setEnabled(c,fixture.id,true,true);
            assertTrue(TvHomeArtwork.needsReferenceRefresh(c,fixture.id,"fixture-provider",ref));
            TvHomeIntegration.captureFeatured(c,fixture.id,Collections.singletonList(
                    new TvHomeIntegration.Featured("fixture-provider",seed,backdrop,"",ref)));
            assertTrue(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
            TvHomeIntegration.applyEnrichedFeatured(c,fixture.id,"fixture-provider",seed,details);
            assertFalse(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
        } finally {
            TvHomeIntegration.setEnabled(c,fixture.id,true,false);
            if(previous!=null)profiles.selectProfile(previous.id);
            TvHomeIntegration.schedule(c);
        }
    }
    @Test public void opaqueArtworkCanBeReacquiredWithoutExposingItsUrl() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String profile="art-fixture-"+java.util.UUID.randomUUID();
        String url="https://example.invalid/private-backdrop.jpg?token=fixture";
        String ref=com.auras.orbit.artwork.ArtworkRepository.sourceReference(profile,"fixture",url);
        assertFalse(ref.isEmpty());
        assertFalse(ref.contains("token"));
        assertTrue(TvHomeArtwork.needsReferenceRefresh(c,profile,"fixture",ref));
        assertFalse(TvHomeArtwork.needsReferenceRefresh(c,"other","fixture",ref));
        assertEquals(ref,TvHomeArtwork.captureReference(c,profile,"fixture",url,
                com.auras.orbit.artwork.ArtworkRepository.Role.BACKDROP,Collections.emptyMap(),url));
        assertFalse(TvHomeArtwork.needsReferenceRefresh(c,profile,"fixture",ref));
    }
    @Test public void validatedBackdropSurvivesLightweightRefresh() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.queuerender",c.getPackageName());
        org.junit.Assume.assumeTrue(TvHomeIntegration.supported(c));
        LocalProfileStore profiles=((OrbitApplication)c.getApplicationContext()).getLocalProfileStore();
        LocalProfileStore.Profile previous=profiles.getActiveProfile();
        LocalProfileStore.Profile fixture=profiles.createProfile("TV artwork qualification");
        profiles.selectProfile(fixture.id);
        String url="https://example.invalid/detail";
        MediaItem seed=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","");
        MediaItem details=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","","",
                Collections.emptyList(),0,"","https://image.tmdb.org/t/p/w1280/fixture.jpg","https://image.tmdb.org/t/p/w500/logo.png",
                Collections.emptyMap());
        try {
            TvHomeIntegration.setEnabled(c,fixture.id,true,true);
            TvHomeIntegration.captureFeatured(c,fixture.id,Collections.singletonList(
                    new TvHomeIntegration.Featured("fixture-provider",seed)));
            assertTrue(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
            MediaItem wrong=new MediaItem("other","Other",MediaKind.MOVIE,url,"","","");
            TvHomeIntegration.applyEnrichedFeatured(c,fixture.id,"fixture-provider",seed,wrong);
            assertTrue(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
            TvHomeIntegration.applyEnrichedFeatured(c,fixture.id,"fixture-provider",seed,details);
            assertFalse(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
            TvHomeIntegration.captureFeatured(c,fixture.id,Collections.singletonList(
                    new TvHomeIntegration.Featured("fixture-provider",seed)));
            assertFalse(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
        } finally {
            TvHomeIntegration.setEnabled(c,fixture.id,true,false);
            if(previous!=null)profiles.selectProfile(previous.id);
            TvHomeIntegration.schedule(c);
        }
    }
    @Test public void missingLogoIsEnrichedWhenBackdropAlreadyExists() {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.auras.orbit.queuerender",c.getPackageName());
        org.junit.Assume.assumeTrue(TvHomeIntegration.supported(c));
        LocalProfileStore profiles=((OrbitApplication)c.getApplicationContext()).getLocalProfileStore();
        LocalProfileStore.Profile previous=profiles.getActiveProfile();
        LocalProfileStore.Profile fixture=profiles.createProfile("TV logo qualification");
        profiles.selectProfile(fixture.id);
        String url="https://example.invalid/detail";
        String backdrop="https://image.tmdb.org/t/p/w1280/fixture.jpg";
        String logo="https://image.tmdb.org/t/p/w500/logo.png";
        MediaItem seed=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","");
        MediaItem backdropOnly=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","","",
                Collections.emptyList(),0,"",backdrop,"",Collections.emptyMap());
        MediaItem logoOnly=new MediaItem("fixture","Fixture",MediaKind.MOVIE,url,"","","","",
                Collections.emptyList(),0,"","",logo,Collections.emptyMap());
        try {
            TvHomeIntegration.setEnabled(c,fixture.id,true,true);
            TvHomeIntegration.captureFeatured(c,fixture.id,Collections.singletonList(
                    new TvHomeIntegration.Featured("fixture-provider",seed)));
            TvHomeIntegration.applyEnrichedFeatured(c,fixture.id,"fixture-provider",seed,backdropOnly);
            assertTrue(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
            TvHomeIntegration.applyEnrichedFeatured(c,fixture.id,"fixture-provider",seed,logoOnly);
            assertFalse(TvHomeIntegration.needsFeaturedEnrichment(c,fixture.id,"fixture-provider",seed));
        } finally {
            TvHomeIntegration.setEnabled(c,fixture.id,true,false);
            if(previous!=null)profiles.selectProfile(previous.id);
            TvHomeIntegration.schedule(c);
        }
    }
}
