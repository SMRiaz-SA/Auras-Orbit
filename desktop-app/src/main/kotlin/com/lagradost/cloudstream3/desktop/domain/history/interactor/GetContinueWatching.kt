package com.lagradost.cloudstream3.desktop.domain.history.interactor

import com.lagradost.cloudstream3.desktop.domain.history.repository.WatchHistoryRepository
import com.lagradost.common.storage.DesktopDataStore
import com.lagradost.common.storage.EpisodeWatchMark
import com.lagradost.common.storage.WatchHistory
import com.lagradost.player.impl.PlayerLinkHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

class GetContinueWatching(
    private val repository: WatchHistoryRepository,
) {
    fun subscribe(): Flow<List<WatchHistory>> {
        return combine(repository.subscribeAll(), DesktopDataStore.episodeTrackingUpdates) { allHistory, _ ->
            filterContinueWatching(allHistory, DesktopDataStore.getEpisodeWatchMarks())
        }.flowOn(Dispatchers.IO)
    }

    suspend fun await(): List<WatchHistory> = withContext(Dispatchers.IO) {
        val historyList = repository.subscribeAll().first()
        filterContinueWatching(historyList, DesktopDataStore.getEpisodeWatchMarks())
    }

    companion object {
        fun filterContinueWatching(
            allHistory: List<WatchHistory>,
            watchedEpisodes: List<EpisodeWatchMark> = emptyList(),
        ): List<WatchHistory> {
            val valid = allHistory.filter {
                it.apiName != "Offline" && !it.parentId.startsWith("offline") && it.parentId != "local"
            }
            val grouped = valid.groupBy { it.parentId }
            val providerCounts = com.lagradost.cloudstream3.APIHolder.allProviders.groupingBy { it.name }.eachCount()
            return grouped.mapNotNull { (_, histories) ->
                val first = histories.first()
                val scoped = com.lagradost.common.storage.EpisodeMarkOwner.name(first.apiName, first.sourcePluginId)
                val uniqueProvider = providerCounts[first.apiName] == 1
                val showMarks = watchedEpisodes.filter {
                    val legacy = it.providerName == first.apiName && uniqueProvider
                    ((first.sourcePluginId != null && it.providerName == scoped) || legacy) && it.showUrl == first.showUrl
                }
                val hasAnyCompleted = showMarks.isNotEmpty() || histories.any {
                    it.duration > 0L && PlayerLinkHandler.isCompleted(it.position, it.duration)
                }
                val hasRealProgress = histories.any { it.position > 0L }

                // Discard shows that have no completed episodes and no active playback progress
                if (!hasAnyCompleted && !hasRealProgress) {
                    return@mapNotNull null
                }

                val inProgressOrQueued = histories.filter {
                    val isCompleted = it.duration > 0L && PlayerLinkHandler.isCompleted(it.position, it.duration)
                    val isMarkedWatched = showMarks.any { mark ->
                        it.episodeId == mark.episodeId ||
                            (it.season == mark.seasonNumber && it.episode == mark.episodeNumber)
                    }
                    !isCompleted && !isMarkedWatched && (it.position > 0L || hasAnyCompleted)
                }.maxByOrNull { it.updateTime }

                if (inProgressOrQueued != null) {
                    inProgressOrQueued
                } else {
                    val latestCompleted = histories.filter {
                        it.duration > 0L && PlayerLinkHandler.isCompleted(it.position, it.duration)
                    }.maxByOrNull { it.updateTime }
                    if (latestCompleted != null && (latestCompleted.episode != null || latestCompleted.season != null)) {
                        latestCompleted.copy(
                            episode = (latestCompleted.episode ?: 0) + 1,
                            position = 0L,
                            duration = 0L,
                            screenshotUrl = null,
                            episodeThumbnailUrl = null,
                        )
                    } else {
                        null
                    }
                }
            }.sortedByDescending { it.updateTime }
        }
    }
}
