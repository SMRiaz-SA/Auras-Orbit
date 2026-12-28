package com.auras.orbit.providers;

import java.util.Objects;

/** Ephemeral owner-bound playback reference; never persisted or forwarded to another adapter. */
public final class ResolvedProviderTarget {
    public final MediaProvider provider;
    public final String profileId;
    private final String payload;
    // Bounded partial discovery may be used for this request, but not as reusable reference proof.
    final boolean reusableReference;

    public ResolvedProviderTarget(MediaProvider provider, String profileId, String payload) {
        this(provider, profileId, payload, true);
    }

    ResolvedProviderTarget(MediaProvider provider, String profileId, String payload, boolean reusableReference) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.reusableReference = reusableReference;
        if (profileId == null || profileId.isEmpty() || !profileId.equals(provider.profileScopeId())
                || provider.descriptor() == null || !provider.descriptor().playback
                || !provider.descriptor().links || payload == null || payload.trim().isEmpty()
                || payload.length() > MediaItem.MAX_EPISODE_DATA_CHARS)
            throw new IllegalArgumentException("Current provider-local playback identity required");
        this.profileId = profileId;
        this.payload = payload;
    }

    /** Whether this reference can authorize reuse beyond the current discovery. */
    public boolean permitsCacheReuse() { return reusableReference; }

    public boolean isCurrent() {
        try {
            return profileId.equals(provider.profileScopeId()) && provider.isRegistrationCurrent()
                    && provider.descriptor() != null && provider.descriptor().playback && provider.descriptor().links;
        } catch (RuntimeException stale) { return false; }
    }

    /** Reference accessible only to the exact adapter instance that produced it. */
    public String payloadFor(MediaProvider owner) {
        if (owner != provider || !isCurrent()) throw new IllegalStateException("Playback owner expired");
        return payload;
    }
}
