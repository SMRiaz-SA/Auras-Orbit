package com.auras.orbit.player;

import com.auras.orbit.providers.ProviderLinkResult;
import com.auras.orbit.providers.ProviderSourcePreferencePolicy;

import java.util.Set;

/** Selects the saved provider source/quality from links accumulated for one playback request. */
final class ProviderSourcePreferenceSelection {
    private ProviderSourcePreferenceSelection() { }

    /**
     * Returns the preferred link ID when this snapshot contains it and the request has retained
     * it. An explicit source choice in this session keeps the current default.
     */
    static String selectDefaultSourceId(ProviderLinkResult result, Set<String> availableSourceIds,
            String preferredSource, int preferredQuality, String currentDefaultSourceId,
            boolean manuallySelected) {
        if (result == null || availableSourceIds == null || manuallySelected
                || preferredSource == null || preferredSource.isEmpty() || preferredQuality <= 0) {
            return currentDefaultSourceId;
        }
        for (Integer index : ProviderSourcePreferencePolicy.orderIndexes(result.links,
                result.orderedLinkIndexesByQuality(), preferredSource, preferredQuality)) {
            if (index == null || index < 0 || index >= result.links.size()) continue;
            String sourceId = "provider-source-" + index;
            if (availableSourceIds.contains(sourceId)) return sourceId;
        }
        return currentDefaultSourceId;
    }

    /**
     * Applies a preference found after playback started only while the original default is still
     * active. This lets a late queued-episode link honor the saved choice without replacing a
     * fallback or a source the user already selected.
     */
    static String selectProgressiveDefaultSourceId(ProviderLinkResult result,
            Set<String> availableSourceIds, String preferredSource, int preferredQuality,
            String currentDefaultSourceId, String activeSourceId, boolean manuallySelected) {
        if (manuallySelected || currentDefaultSourceId == null
                || !currentDefaultSourceId.equals(activeSourceId)) return currentDefaultSourceId;
        return selectDefaultSourceId(result, availableSourceIds, preferredSource,
                preferredQuality, currentDefaultSourceId, false);
    }

}
