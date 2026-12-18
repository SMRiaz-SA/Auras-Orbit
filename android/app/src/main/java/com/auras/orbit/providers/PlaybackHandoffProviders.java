package com.auras.orbit.providers;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Preserve the details owner in a fresh registry snapshot only while both registrations remain current. */
public final class PlaybackHandoffProviders {
    private PlaybackHandoffProviders() {}
    public static List<MediaProvider> snapshot(String profile, MediaProvider original, List<MediaProvider> current) {
        if (!valid(profile, original) || current == null) throw new IllegalStateException("Playback owner unavailable");
        List<MediaProvider> result = new ArrayList<>();
        boolean found = false;
        for (MediaProvider candidate : current) {
            if (!valid(profile, candidate)) continue;
            boolean sameId = original.descriptor().id.equals(candidate.descriptor().id);
            if (sameId) {
                if (found || (candidate != original && (original.owningPluginId() == null
                        || !Objects.equals(original.owningPluginId(), candidate.owningPluginId()))))
                    throw new IllegalStateException("Playback owner registration mismatch");
                found = true;
                result.add(original);
            } else result.add(candidate);
        }
        if (!found || !valid(profile, original)) throw new IllegalStateException("Playback owner expired");
        return result;
    }
    private static boolean valid(String profile, MediaProvider provider) {
        return profile != null && provider != null && provider.descriptor() != null
                && profile.equals(provider.profileScopeId()) && provider.isRegistrationCurrent();
    }
}
