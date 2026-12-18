package com.auras.orbit.providers;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;

/** Independent provider-local resolution; called within an existing coordinator worker. */
public final class UnifiedPlaybackDiscovery {
    private UnifiedPlaybackDiscovery() {}
    static final int MAX_DETAILS_PER_PROVIDER = 12;
    static final int MAX_SEARCH_HITS = 256;
    static final class NoVerifiedMatch extends UnsupportedOperationException {
        final String reason;
        NoVerifiedMatch() { this("No verified match"); }
        NoVerifiedMatch(String reason) { this.reason = reason; }
    }

    private static ResolvedProviderTarget rejected(boolean explain, String reason) {
        if (explain) throw new NoVerifiedMatch(reason);
        return null;
    }
    static final class NoPlayableLinks extends UnsupportedOperationException {}

    /** Attributed result keeps the provider's credentials and hooks inside its own execution scope. */
    public static final class OwnedResult {
        public final ResolvedProviderTarget target;
        public final ProviderLinkResult result;
        public final boolean fromCache;
        public OwnedResult(ResolvedProviderTarget target, ProviderLinkResult result) {
            this(target, result, false);
        }
        public OwnedResult(ResolvedProviderTarget target, ProviderLinkResult result, boolean fromCache) {
            if (target == null || result == null) throw new IllegalArgumentException("Owned result required");
            this.target = target;
            this.result = result;
            this.fromCache = fromCache;
        }
    }

    /** Reattribute an already-running, exact-owner preload without re-extraction. */
    public static ProviderOutcome<OwnedResult> ownPreloadedOutcome(
            ResolvedProviderTarget target, ProviderOutcome<ProviderLinkResult> outcome) {
        if (target == null || outcome == null || !target.isCurrent()
                || !target.provider.descriptor().id.equals(outcome.provider.id)) return null;
        return new ProviderOutcome<>(outcome.provider, -1, outcome.attempt, outcome.status,
                outcome.value == null ? null : new OwnedResult(target, outcome.value), outcome.message);
    }

    public static ResolvedProviderTarget resolveAlternative(MediaProvider provider, String profile,
            PlaybackTargetIdentity identity) throws Exception {
        return resolveAlternative(provider, profile, identity, false);
    }

    static ResolvedProviderTarget resolveAlternativeWithDiagnostics(MediaProvider provider, String profile,
            PlaybackTargetIdentity identity) throws Exception {
        return resolveAlternative(provider, profile, identity, true);
    }

    private static ResolvedProviderTarget resolveAlternative(MediaProvider provider, String profile,
            PlaybackTargetIdentity identity, boolean explain) throws Exception {
        if (identity == null || provider == null || provider.descriptor() == null
                || !provider.descriptor().links || !provider.descriptor().playback
                || provider.descriptor().id.equals(identity.originalProviderId)) return null;
        requireCurrent(provider, profile);

        if (!identity.verifiedImdbId.isEmpty()) {
            String canonical;
            long canonicalStarted=System.nanoTime();
            try { canonical=provider.canonicalPlaybackPayload(identity); }
            catch(java.io.IOException|UnsupportedOperationException unavailable){canonical="";}
            finally{DiscoveryTiming.record(-1,0,"canonical-lookup",System.nanoTime()-canonicalStarted);}
            requireCurrent(provider, profile);
            if (canonical != null && !canonical.trim().isEmpty())
                return new ResolvedProviderTarget(provider, profile, canonical);
            if (provider.descriptor().details) {
                MediaItem nativeDetails;
                long nativeStarted=System.nanoTime();
                try { nativeDetails = provider.loadDetailsByExternalIdentity(identity); }
                catch (java.io.IOException | UnsupportedOperationException unavailable) { nativeDetails = null; }
                finally{DiscoveryTiming.record(-1,0,"native-lookup",System.nanoTime()-nativeStarted);}
                requireCurrent(provider, profile);
                String payload = identity.matchingPayload(nativeDetails);
                if (!payload.isEmpty()) return new ResolvedProviderTarget(provider, profile, payload);
            }
        }

        if (!provider.descriptor().titleSearch || !provider.descriptor().details) return rejected(explain, "Search or details unavailable");
        Set<String> references = new LinkedHashSet<>();
        int totalHits = 0;
        List<String> queries = identity.searchTitles();
        int[] nextPages = new int[queries.size()];
        java.util.Arrays.fill(nextPages, 1);
        String incomplete = null;
        for (int count = 0; count < 4; count++) {
            int queryIndex = -1;
            for (int offset = 0; offset < nextPages.length; offset++) {
                int index = (count + offset) % nextPages.length;
                if (nextPages[index] > 0) { queryIndex = index; break; }
            }
            if (queryIndex < 0) break;
            int page = nextPages[queryIndex];
            requireCurrent(provider, profile);
            long searchStarted=System.nanoTime();
            ProviderSearchPage result;
            try{result=provider.searchPage(new SearchRequest(queries.get(queryIndex),
                    identity.kind == MediaKind.MOVIE ? SearchType.MOVIES : SearchType.SERIES,page));}
            finally{DiscoveryTiming.record(-1,0,"catalogue-page",System.nanoTime()-searchStarted);}
            requireCurrent(provider, profile);
            if (result == null || result.items == null) return rejected(explain, "Incomplete search");
            if (result.droppedRecords > 0) incomplete = "Search conversion incomplete";
            if (result.droppedRecords > MAX_SEARCH_HITS || result.items.size() > MAX_SEARCH_HITS)
                return rejected(explain, "Search limit reached");
            totalHits += result.items.size() + result.droppedRecords;
            if (totalHits > MAX_SEARCH_HITS) return rejected(explain, "Search limit reached");
            for (MediaItem hit : result.items) {
                if (hit == null) {
                    incomplete = "Search conversion incomplete";
                    continue;
                }
                if (com.auras.orbit.stremio.StremioMediaProvider.isPartialSearchResult(hit)) return rejected(explain, "Incomplete search");
                if (hit.kind != identity.kind || !identity.plausibleSearchHit(hit)) continue;
                if (hit.detailUrl.isEmpty()) return rejected(explain, "Missing details reference");
                references.add(hit.detailUrl);
                if (references.size() > MAX_DETAILS_PER_PROVIDER) return rejected(explain, "Too many matching titles");
            }
            if (result.nextPage == 0) nextPages[queryIndex] = 0;
            else if (result.nextPage == page + 1) nextPages[queryIndex] = result.nextPage;
            else return rejected(explain, "Incomplete search");
        }
        // Unclassified conversion losses still block uniqueness; no candidate is silently ignored.
        if (incomplete != null) return rejected(explain, incomplete);
        for (int next : nextPages) if (next > 0) incomplete = "Incomplete search";
        // A verified series ID alone cannot rule out unseen episode/edition ambiguity.
        if (incomplete != null && (references.isEmpty() || identity.kind != MediaKind.MOVIE
                || identity.verifiedImdbId.isEmpty()))
            return rejected(explain, incomplete);
        List<MediaItem> details = new ArrayList<>();
        for (String reference : references) {
            requireCurrent(provider, profile);
            long detailsStarted=System.nanoTime();
            MediaItem loaded;
            try{loaded=provider.loadDetails(reference);}
            finally{DiscoveryTiming.record(-1,0,"matching-details",System.nanoTime()-detailsStarted);}
            requireCurrent(provider, profile);
            // An unavailable plausible candidate prevents a safe uniqueness determination.
            if (loaded == null) return rejected(explain, "Details unavailable");
            details.add(loaded);
        }
        MediaItem chosen = identity.uniqueMatch(details);
        if (incomplete != null && !identity.strongMatch(chosen)) return rejected(explain, incomplete);
        if (chosen == null) return rejected(explain, identity.rejectionReason(details));
        if (incomplete != null) DiscoveryTiming.record(-1,0,"verified-match-incomplete-coverage",0L);
        String payload = identity.matchingPayload(chosen);
        return payload.isEmpty() ? rejected(explain, "Episode or playback reference unavailable")
                : new ResolvedProviderTarget(provider, profile, payload, incomplete == null);
    }

    static void requireCurrent(MediaProvider provider, String profile) {
        if (Thread.currentThread().isInterrupted() || profile == null
                || !profile.equals(provider.profileScopeId()) || !provider.isRegistrationCurrent())
            throw new CancellationException("Playback provider registration expired");
    }
}
