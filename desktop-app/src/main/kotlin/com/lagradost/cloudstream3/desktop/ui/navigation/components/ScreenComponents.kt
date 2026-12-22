package com.lagradost.cloudstream3.desktop.ui.navigation.components

import com.arkivanov.decompose.ComponentContext
import com.arkivanov.essenty.instancekeeper.InstanceKeeper
import com.arkivanov.essenty.instancekeeper.getOrCreate
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.desktop.ui.navigation.Config
import com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.details.contract.DetailsUiEvent
import com.lagradost.cloudstream3.desktop.ui.screens.extensions.ExtensionsViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.home.DesktopHomeViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.library.LibraryViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.search.SearchViewModel
import com.lagradost.cloudstream3.desktop.ui.screens.settings.PluginSettingsViewModel

class HomeComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "HomeViewModel") { DesktopHomeViewModel() }
}

class SearchComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "SearchViewModel") { SearchViewModel() }
}

class ExploreComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "ExploreViewModel") { com.lagradost.cloudstream3.desktop.explore.viewmodel.ExploreViewModel() }
}

class ExploreCatalogsComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "ExploreViewModel") { com.lagradost.cloudstream3.desktop.explore.viewmodel.ExploreViewModel() }
}

class TorrentSearchComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "ExploreViewModel") { com.lagradost.cloudstream3.desktop.explore.viewmodel.ExploreViewModel() }
}

class GenreBrowseComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "GenreBrowseViewModel") {
        com.lagradost.cloudstream3.desktop.genre.GenreBrowseViewModel()
    }
}

class ProviderBrowseComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "ProviderBrowseViewModel") {
        com.lagradost.cloudstream3.desktop.providerbrowse.ProviderBrowseViewModel()
    }
}

class HistoryComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "HistoryViewModel") {
        com.lagradost.cloudstream3.desktop.ui.screens.history.HistoryViewModel()
    }
}

class ExtensionsComponent(
    componentContext: ComponentContext,
    val initialTab: Int,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "ExtensionsViewModel") { ExtensionsViewModel() }
}

class LibraryComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "LibraryViewModel") { LibraryViewModel() }
}

class DownloadsComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "DownloadsViewModel") { com.lagradost.cloudstream3.desktop.ui.screens.downloads.DownloadsViewModel() }
}

class SettingsComponent(
    componentContext: ComponentContext,
    rootInstanceKeeper: InstanceKeeper = componentContext.instanceKeeper,
) : ComponentContext by componentContext {
    val viewModel = rootInstanceKeeper.getOrCreate(key = "SettingsViewModel") { PluginSettingsViewModel() }
}

class CategoryGridComponent(
    componentContext: ComponentContext,
    val providerName: String,
    val title: String,
) : ComponentContext by componentContext

class DetailsComponent(
    componentContext: ComponentContext,
    val config: Config.Details,
) : ComponentContext by componentContext {
    val api: MainAPI? = com.lagradost.cloudstream3.desktop.ui.screens.player.ProviderOwnership.resolve(
        null,
        config.providerName,
        config.sourcePluginId,
        APIHolder.allProviders,
    )

    val viewModel = instanceKeeper.getOrCreate(key = "Details_${config.providerName}_${config.sourcePluginId}_${config.url}") {
        if (api != null) {
            DetailsViewModel(
                provider = api,
                url = config.url,
                preloadedName = config.preloadedName,
                preloadedPoster = config.preloadedPoster,
                preloadedBg = config.preloadedBg,
                initialSeason = config.targetSeason,
                targetEpisodeId = config.targetEpisodeId,
                targetEpisode = config.targetEpisode,
                playNextEpisode = config.playNextEpisode,
            )
        } else {
            // Dummy or throw, but UI handles api == null
            DetailsViewModel(
                provider = object : MainAPI() {
                    override var name = "NONE"
                },
                url = config.url,
                initialSeason = config.targetSeason,
                targetEpisodeId = config.targetEpisodeId,
                targetEpisode = config.targetEpisode,
                playNextEpisode = config.playNextEpisode,
            )
        }
    }.apply {
        if (config.targetSeason != null) {
            onEvent(DetailsUiEvent.OnSelectSeason(config.targetSeason))
        }
    }
}

class PersonComponent(
    componentContext: ComponentContext,
    val config: Config.Person,
) : ComponentContext by componentContext {
    val viewModel = instanceKeeper.getOrCreate(key = "Person_${config.name}_${config.tmdbId}") {
        com.lagradost.cloudstream3.desktop.ui.screens.person.PersonViewModel().apply {
            loadPerson(config.name, config.tmdbId)
        }
    }
}

class StudioComponent(
    componentContext: ComponentContext,
    val config: Config.Studio,
) : ComponentContext by componentContext {
    val viewModel = instanceKeeper.getOrCreate(key = "Studio_${config.name}_${config.companyId}") {
        com.lagradost.cloudstream3.desktop.ui.screens.studio.StudioViewModel().apply {
            loadStudio(config.name, config.companyId)
        }
    }
}

class FullCastComponent(
    componentContext: ComponentContext,
    val config: Config.FullCast,
) : ComponentContext by componentContext {
    val viewModel = instanceKeeper.getOrCreate(key = "FullCast_${config.mediaTitle}_${config.tmdbId}") {
        com.lagradost.cloudstream3.desktop.ui.screens.details.FullCastViewModel(config)
    }
}
