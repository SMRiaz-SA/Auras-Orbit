package com.auras.orbit.artwork;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.auras.orbit.player.PlaybackRequest;

import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Candidate roles and request credentials stay explicit across artwork surfaces. */
public final class ArtworkRepositoryTest {
    @Test
    public void episodeStillAndTitlePosterKeepSeparateRoles() {
        ArtworkRepository.Candidate poster = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture", "https://cdn.example/show.jpg",
                "https://cdn.example/details", Collections.emptyMap());
        ArtworkRepository.Candidate episodeStill = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.EPISODE_STILL, "fixture", "https://cdn.example/show.jpg",
                "https://cdn.example/details", Collections.emptyMap());

        assertEquals(ArtworkRepository.Role.POSTER, poster.role());
        assertEquals(ArtworkRepository.Role.EPISODE_STILL, episodeStill.role());
    }

    @Test
    public void providerHeadersAreSentOnlyToTheirHttpsOrigin() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer fixture-secret");
        ArtworkRepository.Candidate candidate = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture", "https://cdn.example/poster.jpg",
                "https://cdn.example/title", headers);

        assertEquals("Bearer fixture-secret",
                candidate.headersFor("https://cdn.example/redirected-poster.jpg")
                        .get("Authorization"));
        assertTrue(candidate.headersFor("https://images.example/poster.jpg").isEmpty());
        assertTrue(candidate.headersFor("http://cdn.example/poster.jpg").isEmpty());
        ArtworkRepository.Candidate userInfoOrigin = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture", "https://cdn.example/poster.jpg",
                "https://account:password@cdn.example/title", headers);
        assertTrue(userInfoOrigin.headersFor(userInfoOrigin.url()).isEmpty());
    }

    @Test
    public void providerCredentialsAreNeverSentToTmdbHosts() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer fixture-secret");
        headers.put("Cookie", "session=fixture-secret");
        ArtworkRepository.Candidate imageHost = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture",
                "https://image.tmdb.org/t/p/w500/poster.jpg",
                "https://image.tmdb.org/title", headers);
        ArtworkRepository.Candidate movieDbSubdomain = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture",
                "https://assets.themoviedb.org/poster.jpg",
                "https://assets.themoviedb.org/title", headers);
        ArtworkRepository.Candidate trailingDotImageHost = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture",
                "https://image.tmdb.org./t/p/w500/poster.jpg",
                "https://image.tmdb.org./title", headers);

        assertTrue(imageHost.headersFor(imageHost.url()).isEmpty());
        assertTrue(movieDbSubdomain.headersFor(movieDbSubdomain.url()).isEmpty());
        assertTrue(trailingDotImageHost.headersFor(trailingDotImageHost.url()).isEmpty());
    }

    @Test
    public void episodeArtworkUsesItsDeclaredProviderOriginAndRejectsSeriesOrigin() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer fixture-secret");
        String episodeUrl = "https://episode-cdn.example/s01e04.jpg";
        PlaybackRequest.EpisodeMetadata episode = new PlaybackRequest.EpisodeMetadata(
                "s01e04", "Episode 4", 1, 4, "", "", "", "", "", episodeUrl);
        ArtworkRepository.Candidate episodeOrigin = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.EPISODE_STILL, "fixture", episode.providerArtworkUrl,
                episode.providerArtworkHeaderOrigin, headers);
        ArtworkRepository.Candidate seriesOrigin = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.EPISODE_STILL, "fixture", episode.providerArtworkUrl,
                "https://series-cdn.example/poster.jpg", headers);

        assertEquals(episodeUrl, episode.providerArtworkHeaderOrigin);
        assertEquals("Bearer fixture-secret",
                episodeOrigin.headersFor(episode.providerArtworkUrl).get("Authorization"));
        assertTrue(seriesOrigin.headersFor(episode.providerArtworkUrl).isEmpty());
    }

    @Test
    public void catalogArtworkNeverReceivesProviderHeaders() {
        ArtworkRepository.Candidate candidate = ArtworkRepository.Candidate.tmdb(
                ArtworkRepository.Role.EPISODE_STILL, "fixture",
                "https://image.tmdb.org/t/p/original/still.jpg");

        assertTrue(candidate.headersFor(candidate.url()).isEmpty());
        assertFalse(candidate.isProviderSource());
    }

    @Test
    public void retainedReferenceIsProfileScopedAndDoesNotContainTheArtworkUrl() {
        String tokenizedUrl = "https://cdn.example/poster.jpg?token=fixture-secret";
        ArtworkRepository.Candidate candidate = ArtworkRepository.Candidate.provider(
                ArtworkRepository.Role.POSTER, "fixture", tokenizedUrl, tokenizedUrl,
                Collections.emptyMap());

        String firstProfile = ArtworkRepository.libraryReference("profile-a", candidate);
        String secondProfile = ArtworkRepository.libraryReference("profile-b", candidate);

        assertTrue(ArtworkRepository.isLibraryReference(firstProfile));
        assertNotEquals(firstProfile, secondProfile);
        assertFalse(firstProfile.contains("cdn.example"));
        assertFalse(firstProfile.contains("fixture-secret"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void catalogCandidateRejectsAnUntrustedImageHost() {
        ArtworkRepository.Candidate.tmdb(ArtworkRepository.Role.EPISODE_STILL, "fixture",
                "https://untrusted.example/t/p/original/still.jpg");
    }
}
