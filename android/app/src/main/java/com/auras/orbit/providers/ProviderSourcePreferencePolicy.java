package com.auras.orbit.providers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Stable ordering policy for applying a saved manual source/quality preference. */
public final class ProviderSourcePreferencePolicy {
    private ProviderSourcePreferencePolicy() { }

    /**
     * Orders indexes without removing or rewriting candidates. Exact source+quality matches rank
     * first, then source matches, then quality matches; all other links retain baseOrder.
     */
    public static List<Integer> orderIndexes(List<ProviderLinkCandidate> candidates,
            List<Integer> baseOrder, ProviderSourcePreferenceStore.Preference preference) {
        return orderIndexes(candidates, baseOrder,
                preference == null ? null : preference.source,
                preference == null ? 0 : preference.quality);
    }

    /** Same ordering policy for callers that hold the provider-declared pair directly. */
    public static List<Integer> orderIndexes(List<ProviderLinkCandidate> candidates,
            List<Integer> baseOrder, String preferredSource, int preferredQuality) {
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        ArrayList<Integer> order = normalizedOrder(candidates.size(), baseOrder);
        if (preferredSource == null || preferredSource.isEmpty() || preferredQuality <= 0) {
            return Collections.unmodifiableList(order);
        }

        ArrayList<Integer> rankByIndex = new ArrayList<>(Collections.nCopies(candidates.size(), 3));
        for (int index = 0; index < candidates.size(); index++) {
            ProviderLinkCandidate candidate = candidates.get(index);
            if (candidate == null) continue;
            boolean sameSource = preferredSource.equals(candidate.source);
            boolean sameQuality = preferredQuality == candidate.quality;
            int rank = sameSource && sameQuality ? 0 : sameSource ? 1 : sameQuality ? 2 : 3;
            rankByIndex.set(index, rank);
        }
        int[] baseRank = new int[candidates.size()];
        for (int rank = 0; rank < order.size(); rank++) baseRank[order.get(rank)] = rank;
        Collections.sort(order, (left, right) -> {
            int byPreference = Integer.compare(rankByIndex.get(left), rankByIndex.get(right));
            if (byPreference != 0) return byPreference;
            return Integer.compare(baseRank[left], baseRank[right]);
        });
        return Collections.unmodifiableList(order);
    }

    private static ArrayList<Integer> normalizedOrder(int count, List<Integer> baseOrder) {
        ArrayList<Integer> result = new ArrayList<>(count);
        Set<Integer> seen = new HashSet<>();
        if (baseOrder != null) {
            for (Integer index : baseOrder) {
                if (index != null && index >= 0 && index < count && seen.add(index)) result.add(index);
            }
        }
        for (int index = 0; index < count; index++) if (seen.add(index)) result.add(index);
        return result;
    }
}
