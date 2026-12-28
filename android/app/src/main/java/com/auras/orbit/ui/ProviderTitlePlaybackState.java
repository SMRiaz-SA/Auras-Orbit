package com.auras.orbit.ui;

import com.auras.orbit.library.LocalLibraryStore;
import com.auras.orbit.providers.MediaItem;
import com.auras.orbit.providers.MediaKind;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Resolves the saved playback state to the action and episode shown on a provider title page. */
final class ProviderTitlePlaybackState {
    private static final int NEXT_EPISODE_PERCENTAGE = 90;

    static final class Progress {
        final String titleStableId;
        final String episodeId;
        final int season;
        final int episodeNumber;
        final long positionMs;
        final long durationMs;
        final String watchStatus;

        Progress(String titleStableId, String episodeId, int season, int episodeNumber,
                long positionMs, long durationMs, String watchStatus) {
            this.titleStableId = titleStableId == null ? "" : titleStableId;
            this.episodeId = episodeId == null ? "" : episodeId;
            this.season = season;
            this.episodeNumber = episodeNumber;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.watchStatus = watchStatus;
        }

        static Progress fromSavedTitle(LocalLibraryStore.SavedTitle title) {
            if (title == null) return null;
            return new Progress(title.stableId, title.resumeEpisodeId,
                    title.resumeSeason, title.resumeEpisodeNumber, title.progressMs,
                    title.durationMs, title.watchStatus);
        }
    }

    static final class Selection {
        final MediaItem.EpisodeItem episode;
        final boolean resume;
        final String buttonLabel;

        Selection(MediaItem.EpisodeItem episode, boolean resume, String buttonLabel) {
            this.episode = episode;
            this.resume = resume;
            this.buttonLabel = buttonLabel;
        }
    }

    static Selection resolve(MediaItem item, Progress progress, Set<String> watchedEpisodeIds) {
        if (item == null) return new Selection(null, false, "Play");
        Set<String> watched = watchedEpisodeIds == null
                ? Collections.emptySet() : watchedEpisodeIds;
        if (item.kind == MediaKind.MOVIE) {
            boolean resume = isResumeTarget(item, progress, null, watched);
            return new Selection(null, resume, resume ? "Resume" : "Play");
        }
        if (item.kind != MediaKind.SERIES) return new Selection(null, false, "Play");

        MediaItem.EpisodeItem savedEpisode = findSavedEpisode(item.episodes, progress);
        if (savedEpisode != null && hasSeriesPlaybackReference(item, progress)) {
            boolean watchedEpisode = watched.contains(savedEpisode.stableId);
            if (isAtCompletionThreshold(progress) || watchedEpisode) {
                MediaItem.EpisodeItem next = findNextPlayableEpisode(
                        item.episodes, savedEpisode, watched);
                if (next != null) return new Selection(next, false, "Play");
            } else if (isResumeTarget(item, progress, savedEpisode, watched)) {
                return new Selection(savedEpisode, true, "Resume");
            } else if (!savedEpisode.providerData.isEmpty()) {
                return new Selection(savedEpisode, false, "Play");
            }
        }
        MediaItem.EpisodeItem firstUnwatched = firstUnwatchedPlayable(item.episodes, watched);
        return new Selection(firstUnwatched != null ? firstUnwatched
                : firstPlayable(item.episodes), false, "Play");
    }

    static boolean isAvailableUnwatchedTarget(MediaItem item,
            MediaItem.EpisodeItem episode, Set<String> watchedEpisodeIds) {
        return item != null && item.kind == MediaKind.SERIES
                && episode != null && item.episodes.contains(episode)
                && isAvailableUnwatched(episode, watchedEpisodeIds);
    }

    /** Keeps a user-selected target unless watched-state changes made it unplayable. */
    static MediaItem.EpisodeItem resolveWatchedEpisodeTarget(MediaItem item,
            MediaItem.EpisodeItem current, Set<String> watchedEpisodeIds) {
        if (item == null || item.kind != MediaKind.SERIES || item.episodes.isEmpty()) return null;
        Set<String> watched = watchedEpisodeIds == null
                ? Collections.emptySet() : watchedEpisodeIds;
        boolean hasCurrent = current != null && item.episodes.contains(current);
        if (isAvailableUnwatchedTarget(item, current, watched)) return current;

        MediaItem.EpisodeItem next = !hasCurrent ? null
                : findNextPlayableEpisode(item.episodes, current, watched);
        if (next != null) return next;
        next = firstUnwatchedPlayable(item.episodes, watched);
        return next != null ? next : firstPlayable(item.episodes);
    }

    static long startPositionMs(MediaItem item, Progress progress,
            MediaItem.EpisodeItem episode, boolean startOver, Set<String> watchedEpisodeIds) {
        if (startOver || !isResumeTarget(item, progress, episode, watchedEpisodeIds)) return 0L;
        return Math.max(0L, progress.positionMs);
    }

    static boolean isResumeTarget(MediaItem item, Progress progress,
            MediaItem.EpisodeItem episode, Set<String> watchedEpisodeIds) {
        if (!hasResumableOffsetForTitle(item, progress)) return false;
        if (item.kind == MediaKind.MOVIE) {
            return episode == null && (progress.durationMs <= 0L
                    || progress.positionMs < progress.durationMs);
        }
        if (item.kind != MediaKind.SERIES || episode == null
                || episode.providerData.isEmpty()
                || (watchedEpisodeIds != null && watchedEpisodeIds.contains(episode.stableId))
                || (progress.durationMs > 0L && progress.positionMs >= progress.durationMs)
                || isAtCompletionThreshold(progress)) return false;
        return matchesSavedEpisode(item.episodes, episode, progress);
    }

    private static boolean hasPlaybackRowForTitle(MediaItem item, Progress progress) {
        return item != null && progress != null
                && item.stableId.equals(progress.titleStableId);
    }

    private static boolean hasResumableOffsetForTitle(MediaItem item, Progress progress) {
        return hasPlaybackRowForTitle(item, progress)
                && progress.positionMs > 0L
                && !LocalLibraryStore.STATUS_COMPLETED.equalsIgnoreCase(progress.watchStatus);
    }

    static boolean hasSeriesPlaybackReference(MediaItem item, Progress progress) {
        return hasPlaybackRowForTitle(item, progress)
                && !LocalLibraryStore.STATUS_COMPLETED.equalsIgnoreCase(progress.watchStatus)
                && (progress.positionMs > 0L || !progress.episodeId.isEmpty()
                        || progress.season >= 0 && progress.episodeNumber >= 0);
    }

    private static boolean isAtCompletionThreshold(Progress progress) {
        return progress != null && progress.durationMs > 0L
                && progress.positionMs >= progress.durationMs
                        - progress.durationMs * (100L - NEXT_EPISODE_PERCENTAGE) / 100L;
    }

    private static MediaItem.EpisodeItem findSavedEpisode(
            List<MediaItem.EpisodeItem> episodes, Progress progress) {
        if (episodes == null || progress == null) return null;
        if (!progress.episodeId.isEmpty()) {
            for (MediaItem.EpisodeItem episode : episodes) {
                if (episode != null && episode.stableId.equals(progress.episodeId)) {
                    return episode;
                }
            }
        }
        if (progress.season < 0 || progress.episodeNumber < 0) return null;
        MediaItem.EpisodeItem coordinateFallback = null;
        for (MediaItem.EpisodeItem episode : episodes) {
            if (episode == null || episode.season != progress.season
                    || episode.number != progress.episodeNumber) continue;
            if (coordinateFallback != null) return null;
            coordinateFallback = episode;
        }
        return coordinateFallback;
    }

    private static boolean matchesSavedEpisode(List<MediaItem.EpisodeItem> episodes,
            MediaItem.EpisodeItem episode, Progress progress) {
        if (episode == null || progress == null) return false;
        MediaItem.EpisodeItem resolved = findSavedEpisode(episodes, progress);
        return resolved != null && resolved.stableId.equals(episode.stableId);
    }

    private static MediaItem.EpisodeItem firstPlayable(List<MediaItem.EpisodeItem> episodes) {
        if (episodes == null) return null;
        for (MediaItem.EpisodeItem episode : episodes) {
            if (episode != null && !episode.providerData.isEmpty()) return episode;
        }
        return null;
    }

    private static MediaItem.EpisodeItem firstUnwatchedPlayable(
            List<MediaItem.EpisodeItem> episodes, Set<String> watchedEpisodeIds) {
        if (episodes == null) return null;
        for (MediaItem.EpisodeItem episode : episodes) {
            if (isAvailableUnwatched(episode, watchedEpisodeIds)) return episode;
        }
        return null;
    }

    private static MediaItem.EpisodeItem findNextPlayableEpisode(
            List<MediaItem.EpisodeItem> episodes, MediaItem.EpisodeItem current,
            Set<String> watchedEpisodeIds) {
        if (episodes == null || current == null) return null;
        Comparator<MediaItem.EpisodeItem> order = Comparator
                .comparingInt((MediaItem.EpisodeItem episode) -> sortSeason(episode.season))
                .thenComparingInt(episode -> sortEpisode(episode.number));
        boolean hasCoordinates = current.season >= 0 && current.number >= 0;
        MediaItem.EpisodeItem sameVariant = null;
        MediaItem.EpisodeItem anyVariant = null;
        String currentVariant = current.variant == null ? "" : current.variant;
        for (MediaItem.EpisodeItem candidate : episodes) {
            if (!isAvailableUnwatched(candidate, watchedEpisodeIds)
                    || candidate.stableId.equals(current.stableId)) continue;
            boolean followsCurrent;
            if (hasCoordinates && candidate.season >= 0 && candidate.number >= 0) {
                followsCurrent = order.compare(candidate, current) > 0;
            } else {
                followsCurrent = indexOf(episodes, candidate) > indexOf(episodes, current);
            }
            if (!followsCurrent) continue;
            if (anyVariant == null
                    || compareEpisodeOrder(episodes, candidate, anyVariant) < 0) {
                anyVariant = candidate;
            }
            String candidateVariant = candidate.variant == null ? "" : candidate.variant;
            if (currentVariant.equals(candidateVariant)
                    && (sameVariant == null
                    || compareEpisodeOrder(episodes, candidate, sameVariant) < 0)) {
                sameVariant = candidate;
            }
        }
        return sameVariant != null ? sameVariant : anyVariant;
    }

    private static boolean isAvailableUnwatched(MediaItem.EpisodeItem episode,
            Set<String> watchedEpisodeIds) {
        return episode != null && !episode.providerData.isEmpty()
                && (watchedEpisodeIds == null || !watchedEpisodeIds.contains(episode.stableId));
    }

    private static int sortSeason(int season) {
        return season < 0 ? Integer.MAX_VALUE : season;
    }

    private static int sortEpisode(int episode) {
        return episode < 0 ? Integer.MAX_VALUE : episode;
    }

    private static int indexOf(List<MediaItem.EpisodeItem> episodes,
            MediaItem.EpisodeItem target) {
        if (episodes == null || target == null) return -1;
        for (int index = 0; index < episodes.size(); index++) {
            MediaItem.EpisodeItem episode = episodes.get(index);
            if (episode == target || episode != null && episode.stableId.equals(target.stableId)) {
                return index;
            }
        }
        return -1;
    }

    private static int compareEpisodeOrder(List<MediaItem.EpisodeItem> episodes,
            MediaItem.EpisodeItem left, MediaItem.EpisodeItem right) {
        if (left.season >= 0 && left.number >= 0 && right.season >= 0 && right.number >= 0) {
            int season = Integer.compare(left.season, right.season);
            if (season != 0) return season;
            int episode = Integer.compare(left.number, right.number);
            if (episode != 0) return episode;
        }
        int leftIndex = indexOf(episodes, left);
        int rightIndex = indexOf(episodes, right);
        return Integer.compare(leftIndex, rightIndex);
    }
}
