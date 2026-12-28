package com.auras.orbit.player;

import com.auras.orbit.library.LocalLibraryStore.SavedTitle;
import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;
import com.auras.orbit.providers.MediaProvider;
import com.auras.orbit.providers.ProviderDetailsMemoryCache;
import com.auras.orbit.providers.AttributedSearchHit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** In-process resume identity. No link URLs or provider payloads are persisted. */
public final class ContinueResumeTarget {
    private static final Pattern SOURCE_FINGERPRINT = Pattern.compile("pl1-[0-9a-f]{64}");
    final SavedTitle saved;
    final MediaKind kind;
    final ProviderDetailsMemoryCache cache;
    final MediaItem seed;

    public static boolean eligible(SavedTitle saved) {
        if (saved == null || saved.stableId.isEmpty() || saved.sourceId.isEmpty()
                || LocalLibraryStore.CONTINUATION_CAUGHT_UP.equals(saved.continuationState)
                || LocalLibraryStore.STATUS_COMPLETED.equalsIgnoreCase(saved.watchStatus)
                || PlaybackCompletionPolicy.reachesThreshold(saved.progressMs, saved.durationMs)) return false;
        if ("MOVIE".equalsIgnoreCase(saved.mediaType)) return saved.resumeEpisodeId.isEmpty();
        return "SERIES".equalsIgnoreCase(saved.mediaType) && !saved.resumeEpisodeId.isEmpty();
    }

    ContinueResumeTarget(SavedTitle saved, ProviderDetailsMemoryCache cache) {
        if (!eligible(saved)) throw new IllegalArgumentException("Resume identity is incomplete");
        this.saved = saved;
        this.cache = cache;
        this.kind = "SERIES".equalsIgnoreCase(saved.mediaType) ? MediaKind.SERIES : MediaKind.MOVIE;
        this.seed = new MediaItem(saved.stableId, saved.title, kind, saved.detailUrl,
                saved.posterUrl, saved.year, saved.synopsis);
    }

    boolean matches(SavedTitle current) {
        return current != null && eligible(current)
                && saved.stableId.equals(current.stableId) && saved.sourceId.equals(current.sourceId)
                && saved.mediaType.equalsIgnoreCase(current.mediaType)
                && saved.updatedAt == current.updatedAt && saved.progressMs == current.progressMs
                && saved.durationMs == current.durationMs && saved.resumeSeason == current.resumeSeason
                && saved.resumeEpisodeNumber == current.resumeEpisodeNumber
                && saved.resumeEpisodeId.equals(current.resumeEpisodeId)
                && saved.resumeSourceFingerprint.equals(current.resumeSourceFingerprint)
                && saved.continuationState.equals(current.continuationState)
                && Objects.equals(saved.detailUrl, current.detailUrl);
    }

    /** Return a single same-owner source matching the saved metadata fingerprint, or null. */
    static PlaybackRequest.Source uniquePinnedSource(List<PlaybackRequest.Source> sources,
            String providerId, String fingerprint) {
        if (sources == null || providerId == null || providerId.trim().isEmpty() || fingerprint == null
                || !SOURCE_FINGERPRINT.matcher(fingerprint).matches()) return null;
        PlaybackRequest.Source found = null;
        for (PlaybackRequest.Source source : sources) {
            if (source == null || !belongsToProvider(source, providerId)
                    || !fingerprint.equals(source.stableProviderLinkFingerprint())) continue;
            if (found != null) return null;
            found = source;
        }
        return found;
    }

    /** Resume failover may only retry the same uniquely pinned provider link. */
    static boolean isAllowedAutomaticPinnedSource(PlaybackRequest.Source source,
            String providerId, String fingerprint) {
        return source != null && SOURCE_FINGERPRINT.matcher(
                fingerprint == null ? "" : fingerprint).matches()
                && belongsToProvider(source, providerId)
                && fingerprint.equals(source.stableProviderLinkFingerprint());
    }

    static boolean isUniquePinnedSource(List<PlaybackRequest.Source> sources,
            PlaybackRequest.Source source, String providerId, String fingerprint) {
        return source != null && uniquePinnedSource(sources, providerId, fingerprint) == source;
    }

    /** Resolve the exact owner registration; direct-provider candidates use the request owner. */
    static String providerIdForSource(PlaybackRequest.Source source, String directProviderId) {
        if (source == null) return "";
        if (source.playbackOwner == null) {
            return directProviderId == null ? "" : directProviderId.trim();
        }
        try {
            MediaProvider owner = source.playbackOwner.provider;
            com.auras.orbit.providers.ProviderDescriptor descriptor =
                    owner == null ? null : owner.descriptor();
            return descriptor == null ? "" : descriptor.id;
        } catch (RuntimeException staleOwner) {
            return "";
        }
    }

    /** Return null instead of storing another provider's link under the saved title owner. */
    static String fingerprintForProgressSource(PlaybackRequest.Source source,
            String persistedProviderId) {
        if (source == null || persistedProviderId == null || persistedProviderId.trim().isEmpty())
            return null;
        String sourceProviderId = providerIdForSource(source, persistedProviderId);
        return persistedProviderId.equals(sourceProviderId)
                ? source.stableProviderLinkFingerprint() : null;
    }

    private static boolean belongsToProvider(PlaybackRequest.Source source, String providerId) {
        // Unowned sources only occur in a direct single-provider request. Unified discovery
        // attaches the exact owner registration to every candidate in its merged list.
        if (source.playbackOwner == null) return true;
        try {
            return source.playbackOwner.provider != null
                    && source.playbackOwner.provider.descriptor() != null
                    && providerId.equals(source.playbackOwner.provider.descriptor().id);
        } catch (RuntimeException staleOwner) {
            return false;
        }
    }

    boolean matchesDetails(MediaItem details) {
        return details != null && details.kind == kind && saved.stableId.equals(details.stableId);
    }

    MediaItem exactSearchMatch(List<AttributedSearchHit> hits) {
        MediaItem found = null;
        if (hits == null) return null;
        for (AttributedSearchHit hit : hits) {
            if (hit == null || hit.provider == null || !saved.sourceId.equals(hit.provider.id)
                    || !matchesDetails(hit.item)) continue;
            if (found != null) return null;
            found = hit.item;
        }
        return found;
    }

    static boolean usableLocator(String locator) {
        if (locator == null || locator.trim().isEmpty() || locator.length() > 8192) return false;
        for (int i = 0; i < locator.length(); i++) {
            if (Character.isISOControl(locator.charAt(i))) return false;
        }
        return true;
    }

    /** Exact episode ID and any saved coordinates must agree; duplicate IDs fail closed. */
    MediaItem.EpisodeItem episode(MediaItem details) {
        if (!matchesDetails(details) || kind != MediaKind.SERIES) return null;
        return exactEpisode(details, saved.resumeEpisodeId, saved.resumeSeason, saved.resumeEpisodeNumber);
    }

    static MediaItem.EpisodeItem exactEpisode(MediaItem details, String id, int season, int number) {
        if (details == null || id == null || id.isEmpty()) return null;
        MediaItem.EpisodeItem found = null;
        for (MediaItem.EpisodeItem ep : details.episodes) {
            if (!id.equals(ep.stableId)) continue;
            if (found != null || (season >= 0 && ep.season != season)
                    || (number >= 0 && ep.number != number)) return null;
            found = ep;
        }
        return found;
    }

    private String artwork() {
        return PlaybackRequest.isSafeLibraryArtworkReference(saved.resumeArtworkRef)
                ? saved.resumeArtworkRef : "";
    }

    private static String poster(String value) {
        return PlaybackRequest.isSafeLibraryArtworkReference(value)
                || PlaybackRequest.isSafeProviderEpisodeArtworkUrl(value) ? value : "";
    }

    PlaybackRequest.MediaMetadata media(MediaItem details) {
        String title = details == null ? saved.title : details.title;
        String year = details == null ? saved.year : details.year;
        String overview = details == null ? saved.synopsis : details.overview;
        String poster = poster(saved.posterUrl);
        // Prefer the saved same-profile local reference; provider artwork remains optional.
        if (details != null && !poster(details.posterUrl).isEmpty()) poster = poster(details.posterUrl);
        int malId = 0;
        if (details != null && !details.malId.isEmpty()) {
            try { malId = Integer.parseInt(details.malId); } catch (NumberFormatException ignored) { }
        }
        String locator = details == null ? saved.detailUrl : details.detailUrl;
        return new PlaybackRequest.MediaMetadata(saved.stableId, saved.sourceId, title,
                kind == MediaKind.SERIES ? "Series" : "Movie", year, overview, poster,
                saved.creator, artwork(), details == null ? "" : details.imdbId, malId,
                locator, "", details == null ? saved.score : details.score,
                details == null ? "" : details.logoUrl,
                details == null ? Collections.emptyMap() : details.posterHeaders,
                details == null ? "" : details.posterUrl,
                details == null ? Collections.emptyMap() : details.posterHeaders,
                details != null && PlaybackRequest.isSafeProviderArtworkFallbackUrl(details.posterUrl)
                        ? details.posterUrl : "");
    }

    PlaybackRequest.EpisodeMetadata previewEpisode() {
        if (kind != MediaKind.SERIES) return PlaybackRequest.EpisodeMetadata.EMPTY;
        return new PlaybackRequest.EpisodeMetadata(saved.resumeEpisodeId, saved.resumeEpisodeTitle,
                saved.resumeSeason, saved.resumeEpisodeNumber, artwork());
    }

    PlaybackRequest.EpisodeMetadata metadata(MediaItem.EpisodeItem ep) {
        return new PlaybackRequest.EpisodeMetadata(ep.stableId, ep.title, ep.season, ep.number,
                ep.stableId.equals(saved.resumeEpisodeId) ? artwork() : "", "", ep.score,
                ep.overview, "", PlaybackRequest.isSafeProviderEpisodeArtworkUrl(ep.posterUrl)
                        ? ep.posterUrl : "");
    }

    /** Build bounded navigation descriptors only after the player is visible. */
    Navigation navigation(MediaItem details, MediaItem.EpisodeItem selected,
            PlaybackRequest.MediaMetadata media, boolean alternatives) {
        if (selected == null || !matchesDetails(details) || !details.episodes.contains(selected)
                || exactEpisode(details, selected.stableId, selected.season, selected.number) != selected)
            return new Navigation();
        ArrayList<MediaItem.EpisodeItem> ordered = new ArrayList<>();
        for (MediaItem.EpisodeItem ep : details.episodes) {
            if (Objects.equals(ep.variant, selected.variant)) ordered.add(ep);
        }
        ordered.sort(Comparator.<MediaItem.EpisodeItem>comparingInt(
                ep -> ep.season < 0 ? Integer.MAX_VALUE : ep.season)
                .thenComparingInt(ep -> ep.number < 0 ? Integer.MAX_VALUE : ep.number));
        Navigation result = new Navigation();
        // Validate the complete variant before publishing any next-episode action.
        // A duplicate appearing after an appended queue entry must invalidate both.
        HashSet<String> allIds = new HashSet<>();
        for (MediaItem.EpisodeItem ep : ordered) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            if (ep.stableId.isEmpty() || !allIds.add(ep.stableId)) return result;
        }
        HashSet<String> ids = new HashSet<>();
        boolean catalogueAllowed = ordered.size() <= PlaybackRequest.MAX_EPISODE_CATALOGUE_ITEMS;
        boolean after = false;
        boolean queueAllowed = true;
        long queueBytes = 0;
        long catalogueBytes = 0;
        for (MediaItem.EpisodeItem ep : ordered) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            if (ep.stableId.isEmpty() || !ids.add(ep.stableId)) {
                catalogueAllowed = false;
                continue;
            }
            boolean selectedHere = ep == selected;
            boolean queueHere = after;
            if (selectedHere) after = true;
            try {
                PlaybackRequest.EpisodeMetadata meta = metadata(ep);
                boolean alternativeOnly = ep.providerData.trim().isEmpty() && alternatives;
                if (catalogueAllowed) {
                    PlaybackRequest.EpisodeCatalogueItem item =
                            new PlaybackRequest.EpisodeCatalogueItem(meta, ep.providerData, alternativeOnly);
                    int bytes = item.serializedSizeBytes();
                    if (bytes > PlaybackRequest.MAX_EPISODE_CATALOGUE_SERIALIZED_BYTES - catalogueBytes) {
                        catalogueAllowed = false;
                        result.catalogue.clear();
                    } else {
                        catalogueBytes += bytes;
                        result.catalogue.add(item);
                    }
                }
                if (queueHere && !selectedHere && queueAllowed
                        && !alternativeOnly && ep.providerData.trim().isEmpty()) {
                    // Stop at a missing immediate successor rather than jump past it.
                    queueAllowed = false;
                }
                if (queueHere && !selectedHere && queueAllowed
                        && result.queue.size() < PlaybackRequest.MAX_QUEUE_ITEMS) {
                    PlaybackRequest.QueueItem item = new PlaybackRequest.QueueItem(
                            "resume-episode-" + java.util.UUID.randomUUID(), saved.sourceId,
                            ep.providerData, media, meta, Collections.emptyList(), alternativeOnly);
                    int bytes = item.serializedSizeBytes(media);
                    if (bytes <= PlaybackRequest.MAX_QUEUE_SERIALIZED_BYTES - queueBytes) {
                        queueBytes += bytes;
                        result.queue.add(item);
                    } else {
                        queueAllowed = false;
                    }
                }
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException malformed) {
                // Never skip a malformed intended successor and autoplay a later episode.
                return new Navigation();
            }
        }
        if (!catalogueAllowed) result.catalogue.clear();
        return result;
    }

    static final class Navigation {
        final List<PlaybackRequest.QueueItem> queue = new ArrayList<>();
        final List<PlaybackRequest.EpisodeCatalogueItem> catalogue = new ArrayList<>();
    }
}
