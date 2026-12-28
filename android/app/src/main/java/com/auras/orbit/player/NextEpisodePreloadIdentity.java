package com.auras.orbit.player;

/** Exact in-process next-episode preload identity; no durable cache of hook-bearing links. */
final class NextEpisodePreloadIdentity {
    static final long COMPLETED_TTL_MS = 60_000L;
    private final Object provider;
    private final String profile, title, episode, payload;
    NextEpisodePreloadIdentity(Object provider, String profile, String title, String episode, String payload) {
        this.provider = java.util.Objects.requireNonNull(provider);
        this.profile = java.util.Objects.requireNonNull(profile);
        this.title = java.util.Objects.requireNonNull(title);
        this.episode = java.util.Objects.requireNonNull(episode);
        this.payload = java.util.Objects.requireNonNull(payload);
    }

    boolean matches(Object candidate, String profile, String title, String episode, String payload,
            long completedAt, long now) {
        return provider == candidate && this.profile.equals(profile) && this.title.equals(title)
                && this.episode.equals(episode) && this.payload.equals(payload)
                && (completedAt == 0L || (now >= completedAt && now - completedAt < COMPLETED_TTL_MS));
    }
}
