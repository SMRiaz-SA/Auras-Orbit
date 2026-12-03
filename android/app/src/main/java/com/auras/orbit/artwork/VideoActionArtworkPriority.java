package com.auras.orbit.artwork;

import java.util.List;

/** Pure ordering rules for retained Continue Watching artwork written by video actions. */
public final class VideoActionArtworkPriority {
    private VideoActionArtworkPriority() { }

    public static boolean hasCandidates(boolean hasSafeTmdbCandidate,
            List<String> providerArtworkUrls) {
        return hasSafeTmdbCandidate
                || (providerArtworkUrls != null && !providerArtworkUrls.isEmpty());
    }

    public static boolean shouldResolve(String currentReference, String tmdbReference,
            boolean hasProviderEpisodeCandidate, String providerEpisodeReference) {
        if (!isBlank(currentReference) && !isBlank(tmdbReference)
                && tmdbReference.equals(currentReference)) return false;
        return isBlank(currentReference)
                || (!isBlank(tmdbReference) && !tmdbReference.equals(currentReference))
                || (hasProviderEpisodeCandidate && isBlank(providerEpisodeReference));
    }

    /**
     * Keeps a current reference only when it is the TMDB still, an equal-or-higher-priority
     * provider candidate, or an unrelated retained episode image that the provider did not
     * replace with one of the current candidates.
     */
    public static boolean shouldKeepCurrent(String currentReference, String tmdbReference,
            String titlePosterReference, List<String> orderedProviderReferences,
            int candidateIndex) {
        if (isBlank(currentReference)) return false;
        if (!isBlank(tmdbReference) && tmdbReference.equals(currentReference)) return true;
        int currentRank = indexOf(orderedProviderReferences, currentReference);
        if (currentRank >= 0) return currentRank <= candidateIndex;
        return isBlank(titlePosterReference) || !titlePosterReference.equals(currentReference);
    }

    private static int indexOf(List<String> references, String reference) {
        if (references == null || isBlank(reference)) return -1;
        for (int index = 0; index < references.size(); index++) {
            if (reference.equals(references.get(index))) return index;
        }
        return -1;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
