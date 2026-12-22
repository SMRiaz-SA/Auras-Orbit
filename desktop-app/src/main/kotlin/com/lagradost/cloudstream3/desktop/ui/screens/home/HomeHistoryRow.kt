package com.lagradost.cloudstream3.desktop.ui.screens.home

import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.desktop.ui.badges.CardMetadataConfig
import com.lagradost.cloudstream3.desktop.ui.components.CategoryRowWithHeader
import com.lagradost.cloudstream3.desktop.ui.components.CloudstreamAlertDialog
import com.lagradost.cloudstream3.desktop.ui.components.DesktopUi
import com.lagradost.cloudstream3.desktop.ui.components.WatchHistoryCard
import com.lagradost.cloudstream3.desktop.ui.components.WatchHistoryCardDetailed
import com.lagradost.cloudstream3.desktop.ui.components.WatchHistoryCardWide
import com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig
import com.lagradost.common.storage.WatchHistory

@Composable
fun HomeHistoryRow(
    historyList: List<WatchHistory>,
    providers: List<MainAPI>,
    onClearHistory: () -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onViewAllClick: () -> Unit,
    onItemClick: (MainAPI, WatchHistory) -> Unit,
    onPlayClick: ((MainAPI, WatchHistory) -> Unit)? = null,
    onPrimaryItemClick: ((MainAPI, WatchHistory) -> Unit)? = null,
) {
    var retainedHistory by remember { mutableStateOf(historyList) }
    LaunchedEffect(historyList) {
        if (historyList.isNotEmpty()) {
            retainedHistory = historyList
        }
    }

    val showContinueWatching by com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.showContinueWatching.collectAsState()

    androidx.compose.animation.AnimatedVisibility(
        visible = showContinueWatching && historyList.isNotEmpty(),
        enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
    ) {
        var showClearConfirmDialog by remember { mutableStateOf(false) }

        CloudstreamAlertDialog(
            show = showClearConfirmDialog,
            onDismissRequest = { showClearConfirmDialog = false },
            title = { Text("Clear Watch History?") },
            text = { Text("This will permanently remove all your watch history. You won't be able to resume anything from here.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearHistory()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Clear All") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmDialog = false }) { Text("Cancel") }
            },
        )

        val continueWatchingStyle by com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.continueWatchingStyle.collectAsState()
        val posterWidthDp by com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.posterWidthDp.collectAsState()
        val homeVerticalSpacingDp by com.lagradost.cloudstream3.desktop.ui.theme.AppearanceConfig.homeVerticalSpacingDp.collectAsState()
        val safeArea = com.lagradost.cloudstream3.desktop.ui.LocalSafeArea.current
        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
        val paddingStart = safeArea.calculateStartPadding(layoutDirection)
        val paddingEnd = safeArea.calculateEndPadding(layoutDirection)

        androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isCompact = maxWidth < 600.dp
            val currentList = if (historyList.isNotEmpty()) historyList else retainedHistory

            val providerBadgeDisplayMode by AppearanceConfig.providerBadgeDisplayMode.collectAsState()
            val autoCleanTitles by CardMetadataConfig.autoCleanTitles.collectAsState()
            val isCleanMode by AppearanceConfig.cleanModeEnabled.collectAsState()

            val providerMap = remember(currentList, providers) {
                currentList.associate { history ->
                    history.parentId to if (com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.isNetworkStreamHistory(history)) {
                        null
                    } else {
                        com.lagradost.cloudstream3.desktop.ui.screens.player.ProviderOwnership.resolve(
                            null,
                            history.apiName,
                            history.sourcePluginId,
                            providers,
                        )
                    }
                }
            }

            CategoryRowWithHeader(
                title = "Continue Watching",
                itemCount = currentList.size,
                isHomeNavigationRow = true,
                onViewAll = onViewAllClick,
                rowContentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = paddingStart,
                    end = paddingEnd,
                    top = if (isCompact) 4.dp else (4.dp + (homeVerticalSpacingDp * 0.25f).dp),
                    bottom = if (isCompact) 4.dp else (4.dp + (homeVerticalSpacingDp * 0.25f).dp),
                ),
                headerPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = paddingStart,
                    end = paddingEnd,
                    top = (4.dp + (homeVerticalSpacingDp * 0.35f).dp),
                    bottom = 4.dp,
                ),
                trailingHeaderExtra = if (!isCompact) {
                    {
                        TextButton(onClick = { showClearConfirmDialog = true }) {
                            Text("Clear History", color = DesktopUi.TextMuted)
                        }
                    }
                } else {
                    null
                },
            ) {
                items(currentList.size, key = { index -> currentList[index].parentId }) { index ->
                    val history = currentList[index]
                    val provider = providerMap[history.parentId]
                    val onPrimaryCardClick: () -> Unit = {
                        if (provider != null) {
                            (onPrimaryItemClick ?: onItemClick).invoke(provider, history)
                        } else {
                            com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                        }
                    }

                    when (continueWatchingStyle) {
                        com.lagradost.cloudstream3.desktop.ui.theme.ContinueWatchingStyle.PREMIUM -> {
                            val cardWidth = if (isCompact) 280.dp else (posterWidthDp * 2.4f).coerceAtLeast(360f).dp
                            val cardHeight = if (isCompact) 130.dp else (posterWidthDp * 1.5f).dp
                            WatchHistoryCardWide(
                                modifier = Modifier.animateItem().width(cardWidth).height(cardHeight),
                                history = history,
                                provider = provider,
                                providerBadgeDisplayMode = providerBadgeDisplayMode,
                                autoCleanTitles = autoCleanTitles,
                                isCleanMode = isCleanMode,
                                onRemove = { onRemoveHistoryItem(history.parentId) },
                                onClick = {
                                    if (provider != null) {
                                        onItemClick(provider, history)
                                    } else {
                                        com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                                    }
                                },
                                onPrimaryClick = onPrimaryCardClick,
                                onPlayClick = {
                                    if (provider != null) {
                                        if (onPlayClick != null) {
                                            onPlayClick(provider, history)
                                        } else {
                                            onItemClick(provider, history)
                                        }
                                    } else {
                                        com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                                    }
                                },
                                keyboardRowIndex = index,
                            )
                        }
                        com.lagradost.cloudstream3.desktop.ui.theme.ContinueWatchingStyle.DETAILED -> {
                            val cardWidth = if (isCompact) 280.dp else (posterWidthDp * 2.5f).coerceAtLeast(420f).dp
                            val cardHeight = if (isCompact) 130.dp else 145.dp
                            WatchHistoryCardDetailed(
                                modifier = Modifier.animateItem().width(cardWidth).height(cardHeight),
                                history = history,
                                provider = provider,
                                autoCleanTitles = autoCleanTitles,
                                isCleanMode = isCleanMode,
                                onRemove = { onRemoveHistoryItem(history.parentId) },
                                onClick = {
                                    if (provider != null) {
                                        onItemClick(provider, history)
                                    } else {
                                        com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                                    }
                                },
                                onPrimaryClick = onPrimaryCardClick,
                                onPlayClick = {
                                    if (provider != null) {
                                        if (onPlayClick != null) {
                                            onPlayClick(provider, history)
                                        } else {
                                            onItemClick(provider, history)
                                        }
                                    } else {
                                        com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                                    }
                                },
                                keyboardRowIndex = index,
                            )
                        }
                        com.lagradost.cloudstream3.desktop.ui.theme.ContinueWatchingStyle.THUMBNAIL -> {
                            val cardWidth = if (isCompact) 230.dp else 380.dp
                            val cardHeight = cardWidth * 9f / 16f
                            WatchHistoryCard(
                                modifier = Modifier.animateItem().width(cardWidth).height(cardHeight),
                                history = history,
                                provider = provider,
                                providerBadgeDisplayMode = providerBadgeDisplayMode,
                                autoCleanTitles = autoCleanTitles,
                                isCleanMode = isCleanMode,
                                onRemove = { onRemoveHistoryItem(history.parentId) },
                                onClick = {
                                    if (provider != null) {
                                        onItemClick(provider, history)
                                    } else {
                                        com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                                    }
                                },
                                onPrimaryClick = onPrimaryCardClick,
                                onPlayClick = {
                                    if (provider != null) {
                                        if (onPlayClick != null) {
                                            onPlayClick(provider, history)
                                        } else {
                                            onItemClick(provider, history)
                                        }
                                    } else {
                                        com.lagradost.cloudstream3.desktop.ui.GlobalMediaLauncher.playNetworkStreamHistory(history)
                                    }
                                },
                                keyboardRowIndex = index,
                            )
                        }
                    }
                }
            }
        }
    }
}
