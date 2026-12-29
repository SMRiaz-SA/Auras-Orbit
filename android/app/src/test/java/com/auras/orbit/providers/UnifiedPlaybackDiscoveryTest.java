package com.auras.orbit.providers;

import com.auras.orbit.metadata.TitleCatalogRecord;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class UnifiedPlaybackDiscoveryTest {
    private static final String SYNOPSIS = "A detailed synthetic description of this particular work, including the central story and its distinguishing narrative evidence.";
    private static MediaItem item(String id, String title, String year, MediaKind kind,
            String imdb, String overview, String payload, MediaItem.EpisodeItem... episodes) {
        return new MediaItem(id, title, kind, "details:" + id, "", year, overview, payload,
                Collections.emptyList(), 0, "", "", "", Collections.emptyMap(), "",
                Collections.emptyList(), Collections.emptyList(), Arrays.asList(episodes),
                null, Collections.emptyList(), null, imdb, "");
    }
    private static MediaItem movie(String id, String imdb, String synopsis, String payload) {
        return item(id, "Synthetic Film", "2026", MediaKind.MOVIE, imdb, synopsis, payload);
    }
    private static PlaybackTargetIdentity verifiedMovie() {
        return PlaybackTargetIdentity.fromDetails("origin",
                movie("origin-id", "tt1234567", SYNOPSIS, "origin-secret"), null)
                .verifyRecord(new TitleCatalogRecord(42, "MOVIE", "Synthetic Film", SYNOPSIS,
                        "2026", "", ""));
    }
    @Test public void issuerOriginalTitleAllowsVerifiedLocalizedIdentity() throws Exception {
        PlaybackTargetIdentity target = PlaybackTargetIdentity.fromDetails("origin",
                item("origin", "Original Film", "2026", MediaKind.MOVIE,
                        "tt1234567", SYNOPSIS, "origin"), null)
                .verifyRecord(new TitleCatalogRecord(42, "MOVIE", "Localized Film", "",
                        "2026", "", "", "Original Film"));
        assertEquals("tt1234567", target.verifiedImdbId);
        assertEquals(Arrays.asList("Original Film", "Localized Film"), target.searchTitles());
        FakeProvider other = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage("Localized Film".equals(request.query)
                        ? Collections.singletonList(details) : Collections.emptyList(), 0);
            }
        };
        other.details = item("other", "Localized Film", "2026", MediaKind.MOVIE,
                "tt1234567", "different description", "local");
        assertEquals("local", UnifiedPlaybackDiscovery.resolveAlternative(other, "profile", target).payloadFor(other));
        assertFalse(target.matchesDetails(item("wrong", "Localized Film", "2026", MediaKind.MOVIE,
                "tt7654321", SYNOPSIS, "wrong")));
        assertTrue(target.matchesDetails(item("same-id", "Unverified Title", "2018", MediaKind.MOVIE,
                "tt1234567", "different description", "same-id-payload")));
    }

    @Test public void boundedPaginationCanPreserveStrongIdentityButNeverWeakIdentity() throws Exception {
        FakeProvider other = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Collections.singletonList(details), request.page + 1);
            }
        };
        other.details = movie("other", "tt1234567", "different", "strong");
        assertEquals("strong", UnifiedPlaybackDiscovery.resolveAlternative(other, "profile",
                verifiedMovie()).payloadFor(other));
        other.details = movie("other", "", SYNOPSIS, "weak");
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(other, "profile", verifiedMovie()));
    }

    @Test public void unknownConversionLossDoesNotPretendSearchIsComplete() throws Exception {
        FakeProvider other = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Collections.singletonList(details), 0, 1);
            }
        };
        other.details = movie("other", "tt1234567", SYNOPSIS, "strong");
        try {
            UnifiedPlaybackDiscovery.resolveAlternativeWithDiagnostics(other, "profile", verifiedMovie());
            fail("Unknown record must not be silently discarded");
        } catch (UnifiedPlaybackDiscovery.NoVerifiedMatch expected) {
            assertEquals("Search conversion incomplete", expected.reason);
        }
    }

    @Test public void nullSearchRecordCannotEstablishCompleteness() throws Exception {
        FakeProvider provider = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Arrays.asList(details, null), 0);
            }
        };
        provider.details = movie("other", "tt1234567", SYNOPSIS, "strong");
        try {
            UnifiedPlaybackDiscovery.resolveAlternativeWithDiagnostics(provider, "profile", verifiedMovie());
            fail("Unclassified null search hit must not count as complete");
        } catch (UnifiedPlaybackDiscovery.NoVerifiedMatch expected) {
            assertEquals("Search conversion incomplete", expected.reason);
        }
        assertNull(provider.loaded);
    }

    @Test public void incompleteSeriesSearchCannotExcludeUnseenEpisodeAmbiguity() throws Exception {
        MediaItem.EpisodeItem original = episode("original", 1, 1, "The Arrival", "", "origin");
        PlaybackTargetIdentity target = PlaybackTargetIdentity.fromDetails("origin",
                item("origin", "Synthetic Series", "2026", MediaKind.SERIES,
                        "tt1234567", SYNOPSIS, "", original), original)
                .verifyRecord(new TitleCatalogRecord(42, "SERIES", "Synthetic Series", SYNOPSIS,
                        "2026", "", ""));
        FakeProvider provider = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Collections.singletonList(details), request.page + 1);
            }
        };
        provider.details = item("other", "Synthetic Series", "2026", MediaKind.SERIES,
                "tt1234567", SYNOPSIS, "", episode("local", 1, 1, "The Arrival", "", "local"));
        assertEquals("local", target.matchingPayload(provider.details));
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(provider, "profile", target));
        assertNull(provider.loaded);
    }

    @Test public void incompleteMovieReferenceIsNotReusedAcrossRequests() throws Exception {
        VerifiedPlaybackReferenceCache cache = new VerifiedPlaybackReferenceCache();
        java.util.concurrent.atomic.AtomicBoolean complete = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger searches = new java.util.concurrent.atomic.AtomicInteger();
        FakeProvider provider = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                searches.incrementAndGet();
                return new ProviderSearchPage(Collections.singletonList(details),
                        complete.get() ? 0 : request.page + 1);
            }
        };
        provider.details = movie("other", "tt1234567", SYNOPSIS, "partial");
        PlaybackTargetIdentity target = verifiedMovie();
        try {
            ResolvedProviderTarget first = cache.resolve(provider, "profile", target);
            assertEquals("partial", first.payloadFor(provider));
            assertFalse(first.reusableReference);
            assertEquals(4, searches.get());
            provider.details = movie("other", "tt1234567", SYNOPSIS, "complete");
            complete.set(true);
            ResolvedProviderTarget second = cache.resolve(provider, "profile", target);
            assertEquals("complete", second.payloadFor(provider));
            assertTrue(second.reusableReference);
            assertEquals(5, searches.get());
            assertSame(second, cache.resolve(provider, "profile", target));
            assertEquals(5, searches.get());
        } finally {
            cache.clear();
        }
    }

    @Test public void claimsRemainUnverifiedWithoutIssuerRecord() {
        PlaybackTargetIdentity target = PlaybackTargetIdentity.fromDetails("origin",
                movie("origin-id", "tt1234567", "", "origin-secret"), null);
        assertEquals("", target.verifiedImdbId);
        assertFalse(target.matchesDetails(movie("other", "tt1234567", "", "other-payload")));
        PlaybackTargetIdentity resolved = target.verifyRecord(new TitleCatalogRecord(42, "MOVIE",
                "Different Film", "", "2018", "", ""));
        assertEquals("tt1234567", resolved.verifiedImdbId);
        assertEquals("tt1234567", verifiedMovie().verifiedImdbId);
    }
    @Test public void sameVerifiedIdOverridesTitleAndYearButNotKindOrConflictingId() {
        PlaybackTargetIdentity target = verifiedMovie();
        assertFalse(target.matchesDetails(movie("other", "tt7654321", SYNOPSIS, "other")));
        assertTrue(target.matchesDetails(item("other", "Unrelated Provider Label", "2001",
                MediaKind.MOVIE, "tt1234567", "different synopsis", "other")));
        assertFalse(target.matchesDetails(item("other", "Synthetic Film", "2026",
                MediaKind.SERIES, "tt1234567", SYNOPSIS, "other")));
    }
    @Test public void alternativeSearchCanLocateSameVerifiedIdUnderDifferentTitleAndYear() throws Exception {
        FakeProvider other = new FakeProvider("alternative");
        other.details = item("other", "Provider Local Label", "2018", MediaKind.MOVIE,
                "tt1234567", "different synopsis", "own-source-payload");

        ResolvedProviderTarget resolved = UnifiedPlaybackDiscovery.resolveAlternative(
                other, "profile", verifiedMovie());

        assertNotNull(resolved);
        assertEquals("own-source-payload", resolved.payloadFor(other));
        assertEquals("details:other", other.loaded);
    }
    @Test public void titleYearWithoutIdRequiresSubstantialCorroboration() {
        PlaybackTargetIdentity target = verifiedMovie();
        assertFalse(target.matchesDetails(movie("other", "", "different", "other")));
        assertTrue(target.matchesDetails(movie("other", "", SYNOPSIS, "other")));
    }
    @Test public void rejectionLabelsExplainEvidenceWithoutChangingMatching() {
        PlaybackTargetIdentity target = verifiedMovie();
        MediaItem noYear = item("other", "Synthetic Film", "", MediaKind.MOVIE,
                "", SYNOPSIS, "other");
        assertEquals("Missing release year", target.rejectionReason(Collections.singletonList(noYear)));
        assertEquals("IMDb identity mismatch", target.rejectionReason(Collections.singletonList(
                movie("other", "tt7654321", SYNOPSIS, "other"))));
        assertEquals("Insufficient identity evidence", target.rejectionReason(Collections.singletonList(
                movie("other", "", "different", "other"))));
        assertEquals("Ambiguous identity", target.rejectionReason(Arrays.asList(
                movie("a", "tt1234567", SYNOPSIS, "a"), movie("b", "tt1234567", SYNOPSIS, "b"))));
    }
    @Test public void ambiguousDetailsAreNotResolved() {
        PlaybackTargetIdentity target = verifiedMovie();
        assertNull(target.uniqueMatch(Arrays.asList(movie("a", "", SYNOPSIS, "one"),
                movie("b", "", SYNOPSIS, "two"))));
    }
    @Test public void resolvesOnlyExactEpisodeAndVariant() {
        MediaItem.EpisodeItem episode = episode("e", 2, 3, "The Arrival", "Sub", "original");
        MediaItem parent = item("origin", "Synthetic Series", "2026", MediaKind.SERIES,
                "", SYNOPSIS, "", episode);
        PlaybackTargetIdentity target = PlaybackTargetIdentity.fromDetails("origin", parent, episode);
        MediaItem other = item("other", "Synthetic Series", "2026", MediaKind.SERIES,
                "", SYNOPSIS, "", episode("wrong1", 1, 3, "The Arrival", "Sub", "wrong"),
                episode("wrong2", 2, 3, "The Arrival", "Dub", "wrong"),
                episode("correct", 2, 3, "The Arrival", "Sub", "correct"));
        assertEquals("correct", target.matchingPayload(other));
        MediaItem ambiguous = item("other", "Synthetic Series", "2026", MediaKind.SERIES,
                "", SYNOPSIS, "", episode("correct", 2, 3, "The Arrival", "Sub", "one"),
                episode("duplicate", 2, 3, "The Arrival", "Sub", "two"));
        assertEquals("", target.matchingPayload(ambiguous));
    }
    @Test public void noGenericOrApproximateEpisodeMapping() {
        MediaItem.EpisodeItem episode = episode("e", 1, 3, "Episode 3", "", "original");
        PlaybackTargetIdentity target = PlaybackTargetIdentity.fromDetails("origin",
                item("origin", "Synthetic Series", "2026", MediaKind.SERIES, "", SYNOPSIS, "", episode),
                episode);
        MediaItem other = item("other", "Synthetic Series", "2026", MediaKind.SERIES, "",
                SYNOPSIS, "", episode("generic", 1, 3, "Episode 3", "", "other"),
                episode("approx", 1, 4, "Episode 3", "", "wrong"));
        assertEquals("", target.matchingPayload(other));
    }
    @Test public void alternativeSearchUsesOwnDetailsAndDoesNotReceiveOriginalPayload() throws Exception {
        FakeProvider provider = new FakeProvider("alternative");
        provider.details = movie("other", "", SYNOPSIS, "own-secret");
        ResolvedProviderTarget target = UnifiedPlaybackDiscovery.resolveAlternative(provider, "profile", verifiedMovie());
        assertNotNull(target);
        assertEquals("Synthetic Film", provider.query);
        assertEquals("details:other", provider.loaded);
        assertEquals("own-secret", target.payloadFor(provider));
        try { target.payloadFor(new FakeProvider("alternative")); fail("wrong instance"); }
        catch (IllegalStateException expected) { }
        provider.current = false;
        try { target.payloadFor(provider); fail("expired owner"); }
        catch (IllegalStateException expected) { }
    }
    @Test public void rejectsStaleProviderBeforeSearch() throws Exception {
        FakeProvider provider = new FakeProvider("alternative");
        provider.current = false;
        try {
            UnifiedPlaybackDiscovery.resolveAlternative(provider, "profile", verifiedMovie());
            fail("stale registration");
        } catch (java.util.concurrent.CancellationException expected) { }
        assertNull(provider.query);
    }
    @Test public void laterPageAmbiguityAndIncompleteSearchAreRejected() throws Exception {
        FakeProvider ambiguous = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Collections.singletonList(movie("p"+request.page,
                        "tt1234567", SYNOPSIS, "own")), request.page == 1 ? 2 : 0);
            }
            @Override public MediaItem loadDetails(String id) {
                return movie(id, "tt1234567", SYNOPSIS, "own"+id);
            }
        };
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(ambiguous, "profile", verifiedMovie()));
        FakeProvider limited = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Collections.singletonList(movie("p"+request.page,
                        "tt1234567", SYNOPSIS, "own")), request.page + 1);
            }
        };
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(limited, "profile", verifiedMovie()));
    }
    @Test public void diagnosticDistinguishesIncompleteSearch() throws Exception {
        FakeProvider provider = new FakeProvider("alternative") {
            @Override public ProviderSearchPage searchPage(SearchRequest request) {
                return new ProviderSearchPage(Collections.emptyList(), request.page + 1);
            }
        };
        try {
            UnifiedPlaybackDiscovery.resolveAlternativeWithDiagnostics(provider, "profile", verifiedMovie());
            fail("Incomplete search must be rejected");
        } catch (UnifiedPlaybackDiscovery.NoVerifiedMatch expected) {
            assertEquals("Incomplete search", expected.reason);
        }
    }

    @Test public void originalProviderIsNotSearchedAsAlternative() throws Exception {
        FakeProvider provider = new FakeProvider("origin");
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(provider, "profile", verifiedMovie()));
        assertNull(provider.query);
    }
    @Test public void streamOnlyProviderCanResolveVerifiedMovieWithoutSearch() throws Exception {
        FakeProvider provider = new FakeProvider("stream-only") {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("stream-only", "Fixture", false, false,
                        false, true, false);
            }
            @Override public String canonicalPlaybackPayload(PlaybackTargetIdentity identity) {
                return identity.verifiedImdbId.isEmpty() ? "" : "own:" + identity.verifiedImdbId;
            }
        };
        ResolvedProviderTarget resolved = UnifiedPlaybackDiscovery.resolveAlternative(provider, "profile", verifiedMovie());
        assertNotNull(resolved);
        assertEquals("own:tt1234567", resolved.payloadFor(provider));
        assertNull(provider.query);
    }
    @Test public void ownerBoundSourcesKeepIdenticalUrlsAndIsolateHeadersAndSubtitles() {
        FakeProvider one = new FakeProvider("one");
        FakeProvider two = new FakeProvider("two");
        ProviderLinkCandidate first = new ProviderLinkCandidate("same", "One", "One",
                "https://example.invalid/video.mp4", "", 720, "VIDEO", "",
                Collections.singletonMap("Authorization", "one"));
        ProviderLinkCandidate second = new ProviderLinkCandidate("same", "Two", "Two",
                "https://example.invalid/video.mp4", "", 720, "VIDEO", "",
                Collections.singletonMap("Authorization", "two"));
        ProviderLinkResult r1 = new ProviderLinkResult(true, Collections.singletonList(first),
                Collections.singletonList(new ProviderSubtitleCandidate("one", "en", "https://example.invalid/one.vtt",
                        Collections.emptyMap(), "text/vtt")), "");
        ProviderLinkResult r2 = new ProviderLinkResult(true, Collections.singletonList(second),
                Collections.singletonList(new ProviderSubtitleCandidate("two", "en", "https://example.invalid/two.vtt",
                        Collections.emptyMap(), "text/vtt")), "");
        List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> outcomes = Arrays.asList(
                new ProviderOutcome<>(one.descriptor(), 0, 1, ProviderOutcome.Status.SUCCESS,
                        new UnifiedPlaybackDiscovery.OwnedResult(new ResolvedProviderTarget(one, "profile", "one-secret"), r1), ""),
                new ProviderOutcome<>(two.descriptor(), 1, 1, ProviderOutcome.Status.TIMEOUT,
                        new UnifiedPlaybackDiscovery.OwnedResult(new ResolvedProviderTarget(two, "profile", "two-secret"), r2), ""));
        List<com.auras.orbit.player.PlaybackRequest.Source> sources =
                com.auras.orbit.player.PlaybackRequest.ownedSources(outcomes);
        assertEquals(2, sources.size());
        assertNotEquals(sources.get(0).id, sources.get(1).id);
        assertEquals("one", sources.get(0).headers.get("Authorization"));
        assertEquals("two", sources.get(1).headers.get("Authorization"));
        assertEquals("https://example.invalid/one.vtt", sources.get(0).subtitles.get(0).uri);
        assertEquals("https://example.invalid/two.vtt", sources.get(1).subtitles.get(0).uri);
        assertEquals("one-secret", sources.get(0).playbackOwner.payloadFor(one));
        assertEquals("two-secret", sources.get(1).playbackOwner.payloadFor(two));
        one.current = false;
        assertEquals(1, com.auras.orbit.player.PlaybackRequest.ownedSources(outcomes).size());
    }

    @Test public void linkSpecificSubtitlesCannotCrossStreamsWithSameUrl() {
        FakeProvider provider = new FakeProvider("one");
        ProviderLinkCandidate first = new ProviderLinkCandidate("a", "First", "One",
                "https://example.invalid/video.mp4", "", 720, "VIDEO", "", Collections.emptyMap());
        ProviderLinkCandidate second = new ProviderLinkCandidate("b", "Second", "One",
                "https://example.invalid/video.mp4", "", 720, "VIDEO", "", Collections.emptyMap());
        ProviderLinkResult result = new ProviderLinkResult(true, Arrays.asList(first, second),
                Arrays.asList(new ProviderSubtitleCandidate("a-sub", "en", "https://example.invalid/a.vtt",
                        Collections.emptyMap(), "text/vtt", "a"),
                        new ProviderSubtitleCandidate("b-sub", "en", "https://example.invalid/b.vtt",
                        Collections.emptyMap(), "text/vtt", "b")), "");
        List<com.auras.orbit.player.PlaybackRequest.Source> sources =
                com.auras.orbit.player.PlaybackRequest.ownedSources(Collections.singletonList(
                        new ProviderOutcome<>(provider.descriptor(), 0, 1, ProviderOutcome.Status.SUCCESS,
                                new UnifiedPlaybackDiscovery.OwnedResult(new ResolvedProviderTarget(provider, "profile", "own"), result), "")));
        assertEquals(2, sources.size());
        assertEquals("https://example.invalid/a.vtt", sources.get(0).subtitles.get(0).uri);
        assertEquals("https://example.invalid/b.vtt", sources.get(1).subtitles.get(0).uri);
    }

    @Test public void nativeFailureFallsBackToProviderLocalSearch() throws Exception {
        FakeProvider provider = new FakeProvider("alternative") {
            @Override public MediaItem loadDetailsByExternalIdentity(PlaybackTargetIdentity target)
                    throws java.io.IOException { throw new java.io.IOException("fixture"); }
        };
        provider.details = movie("other", "", SYNOPSIS, "own");
        ResolvedProviderTarget target = UnifiedPlaybackDiscovery.resolveAlternative(provider, "profile", verifiedMovie());
        assertNotNull(target);
        assertEquals("own", target.payloadFor(provider));
    }

    @Test public void verifiedCanonicalEpisodeRequiresMeaningfulIssuerEvidence(){
        MediaItem.EpisodeItem ep=episode("e",2,3,"The Arrival","","original");
        PlaybackTargetIdentity target=PlaybackTargetIdentity.fromDetails("origin",
                item("origin","Synthetic Series","2026",MediaKind.SERIES,"tt1234567",SYNOPSIS,"",ep),ep)
                .verifyRecord(new TitleCatalogRecord(42,"SERIES","Synthetic Series",SYNOPSIS,"2026","",""));
        assertFalse(target.verifiedCanonicalEpisode);
        assertFalse(target.verifyEpisodeEvidence("Different Episode",0).verifiedCanonicalEpisode);
        PlaybackTargetIdentity coordinates=target.verifyEpisodeEvidence("The Arrival",0);
        assertTrue(coordinates.verifiedCanonicalEpisode);
        assertEquals("",coordinates.canonicalStremioVideoId);
        MediaItem.EpisodeItem canonical=new MediaItem.EpisodeItem("meta-episode","The Arrival",2,3,
                "","",0,"",0L,"","","tt1234567:2:3");
        MediaItem details=item("canonical","Synthetic Series","2026",MediaKind.SERIES,
                "tt1234567",SYNOPSIS,"",canonical);
        assertEquals("tt1234567:2:3",coordinates.withCanonicalDetails(details).canonicalStremioVideoId);
        MediaItem.EpisodeItem wrong=new MediaItem.EpisodeItem("meta-episode","The Arrival",2,3,
                "","",0,"",0L,"","","tt1234567:2:4");
        assertEquals("",coordinates.withCanonicalDetails(item("bad","Synthetic Series","2026",
                MediaKind.SERIES,"tt1234567",SYNOPSIS,"",wrong)).canonicalStremioVideoId);
    }

    @Test public void streamOnlySeriesRequiresBothIssuerAndExactCanonicalNamespace() throws Exception {
        MediaItem.EpisodeItem ep=episode("e",2,3,"The Arrival","","origin-private");
        PlaybackTargetIdentity title=PlaybackTargetIdentity.fromDetails("origin",
                item("origin","Synthetic Series","2026",MediaKind.SERIES,"tt1234567",SYNOPSIS,"",ep),ep)
                .verifyRecord(new TitleCatalogRecord(42,"SERIES","Synthetic Series",SYNOPSIS,"2026","",""));
        PlaybackTargetIdentity coordinates=title.verifyEpisodeEvidence("The Arrival",0);
        FakeProvider streamOnly=new FakeProvider("stream-only") {
            @Override public ProviderDescriptor descriptor() {
                return new ProviderDescriptor("stream-only","Fixture",false,false,false,true,false);
            }
            @Override public String canonicalPlaybackPayload(PlaybackTargetIdentity target) {
                return target.verifiedCanonicalEpisode&&!target.canonicalStremioVideoId.isEmpty()
                        ?"own:"+target.canonicalStremioVideoId:"";
            }
        };
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(streamOnly,"profile",title));
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(streamOnly,"profile",coordinates));
        MediaItem.EpisodeItem canonical=new MediaItem.EpisodeItem("canonical","The Arrival",2,3,
                "","",0,"",0L,"","","tt1234567:2:3");
        MediaItem unverified=item("unverified","Synthetic Series","2026",MediaKind.SERIES,
                "",SYNOPSIS,"",canonical);
        assertEquals("",coordinates.withCanonicalDetails(unverified).canonicalStremioVideoId);
        MediaItem verified=item("verified","Synthetic Series","2026",MediaKind.SERIES,
                "tt1234567",SYNOPSIS,"",canonical);
        ResolvedProviderTarget result=UnifiedPlaybackDiscovery.resolveAlternative(streamOnly,
                "profile",coordinates.withCanonicalDetails(verified));
        assertNotNull(result);
        assertEquals("own:tt1234567:2:3",result.payloadFor(streamOnly));
        assertNull(streamOnly.query);
        assertNull(streamOnly.loaded);
    }

    @Test public void duplicateOriginalCoordinatesCannotSupplyCanonicalNamespace() {
        MediaItem.EpisodeItem canonical=new MediaItem.EpisodeItem("canonical","The Arrival",2,3,
                "","",0,"",0L,"","","tt1234567:2:3");
        MediaItem ambiguous=item("origin","Synthetic Series","2026",MediaKind.SERIES,
                "tt1234567",SYNOPSIS,"",canonical,episode("other",2,3,"Alternate","Dub","other"));
        PlaybackTargetIdentity target=PlaybackTargetIdentity.fromDetails("origin",ambiguous,canonical);
        assertEquals("",target.canonicalStremioVideoId);
    }

    @Test public void verifiedReferenceCacheRequiresExactOwnerAndClearsOnTransition() throws Exception {
        VerifiedPlaybackReferenceCache cache=new VerifiedPlaybackReferenceCache();
        FakeProvider provider=new FakeProvider("alternative");
        provider.details=movie("other","",SYNOPSIS,"first");
        ResolvedProviderTarget first=cache.resolve(provider,"profile",verifiedMovie());
        provider.details=movie("other","",SYNOPSIS,"second");
        assertSame(first,cache.resolve(provider,"profile",verifiedMovie()));
        FakeProvider other=new FakeProvider("alternative");
        other.details=movie("other","",SYNOPSIS,"different");
        assertEquals("different",cache.resolve(other,"profile",verifiedMovie()).payloadFor(other));
        cache.clear();
        assertEquals("second",cache.resolve(provider,"profile",verifiedMovie()).payloadFor(provider));
    }

    @Test public void conflictingDuplicateCoordinatesAndPlaceholderEpisodeTitlesFailClosed(){
        MediaItem.EpisodeItem ep=episode("e",1,2,"The Arrival","","own");
        PlaybackTargetIdentity target=PlaybackTargetIdentity.fromDetails("origin",
                item("origin","Synthetic Series","2026",MediaKind.SERIES,"",SYNOPSIS,"",ep),ep);
        assertEquals("",target.matchingPayload(item("other","Synthetic Series","2026",MediaKind.SERIES,
                "",SYNOPSIS,"",episode("a",1,2,"The Arrival","","one"),
                episode("b",1,2,"Different Episode","","two"))));
        MediaItem.EpisodeItem generic=episode("generic",1,2,"Episode","","own");
        PlaybackTargetIdentity placeholder=PlaybackTargetIdentity.fromDetails("origin",
                item("origin","Synthetic Series","2026",MediaKind.SERIES,"",SYNOPSIS,"",generic),generic);
        assertEquals("",placeholder.matchingPayload(item("other","Synthetic Series","2026",
                MediaKind.SERIES,"",SYNOPSIS,"",episode("other",1,2,"Episode","","bad"))));
    }

    @Test public void invalidationDuringReferenceResolutionCancelsEvenReturningProvider() throws Exception {
        VerifiedPlaybackReferenceCache cache=new VerifiedPlaybackReferenceCache();
        FakeProvider owner=new FakeProvider("alternative"){
            @Override public MediaItem loadDetails(String id){cache.clear();return super.loadDetails(id);}
        };
        owner.details=movie("other","",SYNOPSIS,"late");
        try{cache.resolve(owner,"profile",verifiedMovie());fail("Invalidated result was admitted");}
        catch(java.util.concurrent.CancellationException expected){}
    }

    @Test public void seriesReleaseSpanUsesOnlyVerifiedPremiereYear(){
        assertEquals("2020",PlaybackTargetIdentity.premiereYear("2020–2024",MediaKind.SERIES));
        assertEquals("2020",PlaybackTargetIdentity.premiereYear("2020 - ",MediaKind.SERIES));
        assertEquals("",PlaybackTargetIdentity.premiereYear("2024–2020",MediaKind.SERIES));
        assertEquals("",PlaybackTargetIdentity.premiereYear("2020-01-01",MediaKind.SERIES));
        assertEquals("",PlaybackTargetIdentity.premiereYear("2020–2024",MediaKind.MOVIE));
        MediaItem.EpisodeItem ep=episode("e",1,2,"The Arrival","","own");
        PlaybackTargetIdentity target=PlaybackTargetIdentity.fromDetails("origin",
                item("origin","Synthetic Series","2020–2024",MediaKind.SERIES,
                        "",SYNOPSIS,"",ep),ep);
        assertEquals("alternative",target.matchingPayload(item("other","Synthetic Series","2020",
                MediaKind.SERIES,"",SYNOPSIS,"",episode("b",1,2,"The Arrival","","alternative"))));
    }

    @Test public void partialOrUnlocatableSearchCannotProveUniqueIdentity() throws Exception{
        FakeProvider provider=new FakeProvider("alternative"){
            @Override public List<MediaItem> search(SearchRequest request){
                return Arrays.asList(details,new MediaItem("stremio-partial-search-fixture","Partial results",
                        MediaKind.MOVIE,"","","",""));
            }
        };
        provider.details=movie("other","",SYNOPSIS,"other");
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(provider,"profile",verifiedMovie()));
        assertNull(provider.loaded);
        FakeProvider unknown=new FakeProvider("alternative"){
            @Override public List<MediaItem> search(SearchRequest request){
                return Arrays.asList(details,new MediaItem("unlocatable","Synthetic Film",
                        MediaKind.MOVIE,"","","2026",SYNOPSIS));
            }
        };
        unknown.details=provider.details;
        assertNull(UnifiedPlaybackDiscovery.resolveAlternative(unknown,"profile",verifiedMovie()));
    }

    @Test public void unavailableCanonicalMethodDoesNotSuppressIndependentSearch() throws Exception{
        FakeProvider owner=new FakeProvider("alternative"){
            @Override public String canonicalPlaybackPayload(PlaybackTargetIdentity target){
                throw new UnsupportedOperationException("fixture");
            }
        };
        owner.details=movie("other","",SYNOPSIS,"local");
        assertEquals("local",UnifiedPlaybackDiscovery.resolveAlternative(owner,"profile",verifiedMovie()).payloadFor(owner));
    }

    @Test public void cachedOriginalDoesNotSuppressOtherProviderAndFailureIsIndependent() throws Exception{
        ProviderOperationCoordinator coordinator=new ProviderOperationCoordinator(3,false,false,()->0L);
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger originalCalls=new java.util.concurrent.atomic.AtomicInteger();
        FakeProvider original=new FakeProvider("origin"){
            @Override public ProviderLinkResult resolveLinks(String payload,boolean casting){
                originalCalls.incrementAndGet();return testLinks("unexpected");
            }
        };
        FakeProvider alternative=new FakeProvider("alternative"){
            @Override public ProviderLinkResult resolveLinks(String payload,boolean casting){
                assertEquals("other-payload",payload);return testLinks("other");
            }
        };
        FakeProvider failure=new FakeProvider("failure"){
            @Override public MediaItem loadDetails(String id){throw new IllegalStateException("fixture");}
        };
        alternative.details=movie("alt","",SYNOPSIS,"other-payload");
        failure.details=movie("fail","",SYNOPSIS,"fail");
        coordinator.playbackLinkCache().put(original,"profile","origin-secret",testLinks("cached"),true,0L);
        ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> batch=null;
        try{
            batch=coordinator.discoverPlaybackLinks(Arrays.asList(original,alternative,failure),
                    new ResolvedProviderTarget(original,"profile","origin-secret"),"profile",verifiedMovie(),500L,
                    outcomes->{if(outcomes.size()==3&&outcomes.stream().allMatch(ProviderOutcome::isTerminal))done.countDown();});
            assertTrue(done.await(5,java.util.concurrent.TimeUnit.SECONDS));
            List<ProviderOutcome<UnifiedPlaybackDiscovery.OwnedResult>> rows=batch.snapshot();
            assertEquals(ProviderOutcome.Status.SUCCESS,rows.get(0).status);
            assertTrue(rows.get(0).value.fromCache);
            assertEquals(0,originalCalls.get());
            assertEquals(ProviderOutcome.Status.SUCCESS,rows.get(1).status);
            assertEquals("other-payload",rows.get(1).value.target.payloadFor(alternative));
            assertEquals(ProviderOutcome.Status.FAILURE,rows.get(2).status);
        }finally{if(batch!=null)batch.close();coordinator.close();}
    }

    @Test public void metadataOnlyOriginCanPlayThroughAlternative() throws Exception{
        ProviderOperationCoordinator coordinator=new ProviderOperationCoordinator(2,false,false,()->0L);
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        FakeProvider original=new FakeProvider("origin"){
            @Override public ProviderDescriptor descriptor(){
                return new ProviderDescriptor("origin","Metadata only",false,true,true,false,false);
            }
        };
        FakeProvider alternative=new FakeProvider("alternative"){
            @Override public ProviderLinkResult resolveLinks(String payload,boolean casting){
                assertEquals("own-alt",payload);return testLinks("alt");
            }
        };
        alternative.details=movie("alt","",SYNOPSIS,"own-alt");
        ProviderBatch<UnifiedPlaybackDiscovery.OwnedResult> batch=null;
        try{
            batch=coordinator.discoverPlaybackLinks(Arrays.asList(original,alternative),null,
                    "profile",verifiedMovie(),500L,
                    outcomes->{if(outcomes.size()==1&&outcomes.get(0).isTerminal())done.countDown();});
            assertTrue(done.await(5,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(ProviderOutcome.Status.SUCCESS,batch.snapshot().get(0).status);
            assertSame(alternative,batch.snapshot().get(0).value.target.provider);
        }finally{if(batch!=null)batch.close();coordinator.close();}
    }

    private static ProviderLinkResult testLinks(String id){
        return new ProviderLinkResult(true,Collections.singletonList(new ProviderLinkCandidate(
                id,id,"Fixture","https://example.invalid/"+id+".mp4","",720,"VIDEO","",
                Collections.emptyMap())),Collections.emptyList(),"");
    }

    private static MediaItem.EpisodeItem episode(String id, int season, int number, String title,
            String variant, String payload) {
        return new MediaItem.EpisodeItem(id, title, season, number, "", "", 0, "", 0L, variant, payload);
    }
    private static class FakeProvider implements MediaProvider {
        final String id;
        boolean current = true;
        MediaItem details;
        String query, loaded;
        FakeProvider(String id) { this.id = id; }
        @Override public ProviderDescriptor descriptor() {
            return new ProviderDescriptor(id, id, false, true, true, true, false);
        }
        @Override public String profileScopeId() { return "profile"; }
        @Override public boolean isRegistrationCurrent() { return current; }
        @Override public List<MediaItem> search(SearchRequest request) {
            query = request.query;
            return Collections.singletonList(details);
        }
        @Override public ProviderSearchPage searchPage(SearchRequest request) {
            return new ProviderSearchPage(search(request), 0);
        }
        @Override public MediaItem loadDetails(String id) {
            loaded = id;
            return details;
        }
    }
}
