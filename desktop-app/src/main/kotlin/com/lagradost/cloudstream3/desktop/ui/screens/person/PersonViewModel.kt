package com.lagradost.cloudstream3.desktop.ui.screens.person

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.desktop.explore.models.ProviderMatch
import com.lagradost.cloudstream3.desktop.profile.ProfileManager
import com.lagradost.cloudstream3.desktop.ui.badges.CardTitleSanitizer
import com.lagradost.cloudstream3.desktop.ui.base.BaseMviViewModel
import com.lagradost.cloudstream3.desktop.ui.base.UiEffect
import com.lagradost.cloudstream3.desktop.ui.base.UiEvent
import com.lagradost.cloudstream3.desktop.ui.base.UiState
import com.lagradost.cloudstream3.desktop.ui.components.AppToastManager
import com.lagradost.cloudstream3.desktop.ui.screens.details.TmdbEnrichmentService
import com.lagradost.cloudstream3.desktop.ui.screens.home.isRealProvider
import com.lagradost.cloudstream3.desktop.ui.screens.person.model.FilmographyCategory
import com.lagradost.cloudstream3.desktop.ui.screens.person.model.PersonDetail
import com.lagradost.cloudstream3.desktop.ui.screens.person.model.PersonMediaCredit
import com.lagradost.cloudstream3.desktop.ui.screens.person.model.TmdbPersonCandidate
import com.lagradost.common.logging.AppLogger
import com.lagradost.runtime.executor.SafePluginInvoker
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.CopyOnWriteArrayList

@androidx.compose.runtime.Immutable
data class PersonUiState(
    val isLoading: Boolean = true,
    val personDetail: PersonDetail? = null,
    val personCandidates: List<TmdbPersonCandidate> = emptyList(),
    val selectedCategory: FilmographyCategory = FilmographyCategory.ALL,
    val selectedCreditForMatch: PersonMediaCredit? = null,
    val providerMatches: List<ProviderMatch> = emptyList(),
    val isSearchingProviders: Boolean = false,
    val isVerifyingProvider: Boolean = false,
    val unverifiedSelection: PersonUiEffect.NavigateToDetails? = null,
    val error: String? = null,
) : UiState

sealed interface PersonUiEvent : UiEvent {
    data class Load(val name: String, val tmdbId: Int? = null) : PersonUiEvent
    data class SelectCategory(val category: FilmographyCategory) : PersonUiEvent
    data class SelectCreditForMatch(val credit: PersonMediaCredit) : PersonUiEvent
    data class VerifyProvider(val providerName: String, val url: String) : PersonUiEvent
    data object ConfirmUnverifiedProvider : PersonUiEvent
    data object DismissUnverifiedProvider : PersonUiEvent
    data object CloseProviderPicker : PersonUiEvent
    data object Retry : PersonUiEvent
}

sealed interface PersonUiEffect : UiEffect {
    data class NavigateToDetails(
        val providerName: String,
        val url: String,
        val title: String,
        val poster: String?,
    ) : PersonUiEffect
}

class PersonViewModel : BaseMviViewModel<PersonUiState, PersonUiEvent, PersonUiEffect>(PersonUiState()) {

    private val searchSemaphore = Semaphore(8)
    private var currentName: String = ""
    private var currentTmdbId: Int? = null
    private var personLoadJob: Job? = null
    private var personLoadGeneration = 0L
    private var providerSearchJob: Job? = null
    private var providerVerificationJob: Job? = null
    private var verificationOwner: MainAPI? = null
    private var verificationProfile: String? = null
    private var pendingVerifiedDetails: LoadResponse? = null
    private val providerSearchGeneration = java.util.concurrent.atomic.AtomicLong()

    override fun handleEvent(event: PersonUiEvent) {
        when (event) {
            is PersonUiEvent.Load -> loadPerson(event.name, event.tmdbId)
            is PersonUiEvent.SelectCategory -> selectCategory(event.category)
            is PersonUiEvent.SelectCreditForMatch -> selectCreditForMatch(event.credit)
            is PersonUiEvent.VerifyProvider -> verifyProvider(event.providerName, event.url)
            PersonUiEvent.ConfirmUnverifiedProvider -> confirmUnverifiedProvider()
            PersonUiEvent.DismissUnverifiedProvider -> {
                pendingVerifiedDetails = null
                updateState { copy(unverifiedSelection = null) }
            }
            is PersonUiEvent.CloseProviderPicker -> closeProviderPicker()
            is PersonUiEvent.Retry -> loadPerson(currentName, currentTmdbId)
        }
    }

    fun loadPerson(name: String, tmdbId: Int? = null) {
        if (name.isBlank() && (tmdbId == null || tmdbId <= 0)) return
        personLoadJob?.cancel()
        closeProviderPicker()
        currentName = name
        currentTmdbId = tmdbId
        val generation = ++personLoadGeneration

        personLoadJob = viewModelScope.launch {
            updateState {
                copy(
                    isLoading = true,
                    personDetail = null,
                    personCandidates = emptyList(),
                    error = null,
                )
            }
            try {
                if (tmdbId == null || tmdbId <= 0) {
                    val candidates = TmdbEnrichmentService.searchPeople(name)
                    if (generation != personLoadGeneration) return@launch
                    updateState {
                        copy(
                            isLoading = false,
                            personCandidates = candidates,
                            error = if (candidates.isEmpty()) "No people found for \"$name\"" else null,
                        )
                    }
                } else {
                    val detail = TmdbEnrichmentService.fetchPersonDetail(name, tmdbId)
                    if (generation != personLoadGeneration) return@launch
                    if (detail != null) {
                        updateState {
                            copy(isLoading = false, personDetail = detail, personCandidates = emptyList(), error = null)
                        }
                    } else {
                        updateState {
                            copy(isLoading = false, personDetail = null, error = "No details found for $name")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != personLoadGeneration) return@launch
                AppLogger.e("PersonViewModel", "Failed to load person details", e)
                updateState {
                    copy(
                        isLoading = false,
                        error = e.message ?: "Failed to load person details",
                    )
                }
            }
        }
    }

    private fun selectCategory(category: FilmographyCategory) {
        updateState { copy(selectedCategory = category) }
    }

    private fun selectCreditForMatch(credit: PersonMediaCredit) {
        closeProviderPicker()
        val generation = providerSearchGeneration.incrementAndGet()
        updateState {
            copy(
                selectedCreditForMatch = credit,
                providerMatches = emptyList(),
                isSearchingProviders = true,
            )
        }

        fun publish(matches: List<ProviderMatch>? = null, loading: Boolean? = null) {
            updateState {
                if (generation != providerSearchGeneration.get()) {
                    this
                } else {
                    copy(
                        providerMatches = matches ?: providerMatches,
                        isSearchingProviders = loading ?: isSearchingProviders,
                    )
                }
            }
        }
        providerSearchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val activeApis: List<MainAPI> = APIHolder.apis
                val activeProviders = activeApis.filter { it.isRealProvider() }

                if (activeProviders.isEmpty()) {
                    publish(loading = false)
                    return@launch
                }

                val searchTitle = credit.title.trim()
                val aggregatedMatches = CopyOnWriteArrayList<ProviderMatch>()

                val jobs = activeProviders.map { provider ->
                    launch {
                        searchSemaphore.withPermit {
                            try {
                                val res = SafePluginInvoker.invokeOrNull(
                                    tag = "Person:Search:${provider.name}",
                                    timeoutMs = SafePluginInvoker.TIMEOUT_SEARCH_MS,
                                ) {
                                    provider.search(searchTitle, 1)
                                }

                                val searchItems = res?.items
                                if (!searchItems.isNullOrEmpty()) {
                                    for (searchRes in searchItems.take(100)) {
                                        ensureActive()
                                        if (generation != providerSearchGeneration.get()) return@withPermit
                                        if (FilmographyMatchPolicy.matches(credit, searchRes)) {
                                            val meta = CardTitleSanitizer.sanitize(searchRes.name)
                                            aggregatedMatches.add(
                                                ProviderMatch(
                                                    providerName = provider.name,
                                                    searchResponse = searchRes,
                                                    displayTitle = meta.displayTitle,
                                                    qualityText = meta.qualityText,
                                                    hasSub = meta.hasSub,
                                                    hasDub = meta.hasDub,
                                                ),
                                            )
                                        }
                                    }
                                    publish(aggregatedMatches.distinctBy { it.providerName to it.searchResponse.url }.take(200))
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Ignored per provider failure
                            }
                        }
                    }
                }

                jobs.joinAll()
                publish(aggregatedMatches.distinctBy { it.providerName to it.searchResponse.url }.take(200), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w("PersonViewModel", "Provider resolution failed (${e.javaClass.simpleName})")
                publish(loading = false)
            }
        }
    }

    private fun verifyProvider(providerName: String, url: String) {
        val snapshot = uiState.value
        if (snapshot.isVerifyingProvider || snapshot.unverifiedSelection != null) return
        val credit = snapshot.selectedCreditForMatch ?: return
        val selected = snapshot.providerMatches.filter {
            it.providerName == providerName && it.searchResponse.url == url
        }.singleOrNull() ?: return
        val owner = APIHolder.apis.filter { it.name == providerName && it.isRealProvider() }.singleOrNull()
            ?: return AppToastManager.showError("The provider changed. Search again.")
        val profile = ProfileManager.activeProfileId.toString()
        providerSearchJob?.cancel()
        val generation = providerSearchGeneration.incrementAndGet()
        verificationOwner = owner
        verificationProfile = profile
        updateState { copy(isVerifyingProvider = true, isSearchingProviders = false, unverifiedSelection = null) }

        fun current() = generation == providerSearchGeneration.get() &&
            uiState.value.selectedCreditForMatch === credit &&
            ProfileManager.activeProfileId.toString() == profile &&
            APIHolder.apis.any { it === owner }

        providerVerificationJob = viewModelScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    SafePluginInvoker.invokeOrNull(
                        tag = "Person:VerifyListing",
                        timeoutMs = SafePluginInvoker.TIMEOUT_LOAD_MS,
                    ) { owner.load(url) }
                }
                if (!current()) return@launch
                if (loaded == null || loaded.apiName != owner.name ||
                    !FilmographyMatchPolicy.matchesLoaded(credit, loaded)
                ) {
                    AppToastManager.showError("The provider listing could not be confirmed.")
                    return@launch
                }
                val result = FilmographyIdentityVerifier.verify(
                    loaded.syncData["imdb"],
                    credit.tmdbId,
                    credit.mediaType in setOf(TvType.Movie, TvType.AnimeMovie),
                )
                if (!current()) return@launch
                val navigation = PersonUiEffect.NavigateToDetails(
                    owner.name,
                    url,
                    selected.displayTitle,
                    selected.searchResponse.posterUrl,
                )
                when (result) {
                    FilmographyIdentityResult.CONFLICT ->
                        AppToastManager.showError("This provider listing identifies a different title.")
                    FilmographyIdentityResult.VERIFIED -> {
                        com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsRepository.prepareOwnedDetails(owner, url, loaded)
                        com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsCache.put(owner, url, loaded, profile)
                        closeProviderPicker()
                        sendEffect(navigation)
                    }
                    FilmographyIdentityResult.UNVERIFIED -> {
                        pendingVerifiedDetails = loaded
                        updateState { copy(unverifiedSelection = navigation) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) AppToastManager.showError("The title identity check failed.")
            } finally {
                if (generation == providerSearchGeneration.get()) {
                    updateState { copy(isVerifyingProvider = false) }
                }
            }
        }
    }

    private fun confirmUnverifiedProvider() {
        val selection = uiState.value.unverifiedSelection ?: return
        val owner = verificationOwner
        if (owner == null || !APIHolder.apis.any { it === owner } ||
            verificationProfile != ProfileManager.activeProfileId.toString()
        ) {
            closeProviderPicker()
            AppToastManager.showError("The provider or profile changed. Search again.")
            return
        }
        val details = pendingVerifiedDetails ?: return
        try {
            com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsRepository.prepareOwnedDetails(owner, selection.url, details)
            com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsCache.put(owner, selection.url, details, verificationProfile!!)
        } catch (_: Exception) {
            closeProviderPicker()
            AppToastManager.showError("The selected listing is no longer available.")
            return
        }
        closeProviderPicker()
        sendEffect(selection)
    }

    private fun closeProviderPicker() {
        providerSearchGeneration.incrementAndGet()
        providerSearchJob?.cancel()
        providerVerificationJob?.cancel()
        providerVerificationJob = null
        verificationOwner = null
        verificationProfile = null
        pendingVerifiedDetails = null
        updateState {
            copy(
                selectedCreditForMatch = null,
                providerMatches = emptyList(),
                isSearchingProviders = false,
                isVerifyingProvider = false,
                unverifiedSelection = null,
            )
        }
    }
}

/** Search hits are candidates only, never proof of an external catalogue identity. */
internal object FilmographyMatchPolicy {
    fun matches(credit: PersonMediaCredit, result: SearchResponse): Boolean {
        val expectedMovie = credit.mediaType == TvType.Movie || credit.mediaType == TvType.AnimeMovie
        val compatible = if (expectedMovie) {
            result.type in setOf(TvType.Movie, TvType.AnimeMovie)
        } else {
            result.type in setOf(TvType.TvSeries, TvType.Anime, TvType.Cartoon, TvType.AsianDrama)
        }
        if (!compatible || result.url.isBlank()) return false
        val expected = normalize(credit.title)
        if (expected.isEmpty()) return false
        val actual = normalize(result.name)
        val expectedYear = credit.releaseYear?.toIntOrNull()
        val declaredYear = when (result) {
            is MovieSearchResponse -> result.year
            is TvSeriesSearchResponse -> result.year
            is AnimeSearchResponse -> result.year
            else -> null
        }
        if (expectedYear != null && declaredYear != null && expectedYear != declaredYear) return false
        // Do not use fuzzy containment, token overlap, or the provider-local result ID as a TMDB ID.
        if (expected == actual) return true
        return expectedYear != null && actual == expected + expectedYear
    }

    fun matchesLoaded(credit: PersonMediaCredit, loaded: LoadResponse): Boolean {
        val movie = credit.mediaType in setOf(TvType.Movie, TvType.AnimeMovie)
        val compatible = if (movie) {
            loaded.type in setOf(TvType.Movie, TvType.AnimeMovie)
        } else {
            loaded.type in setOf(TvType.TvSeries, TvType.Anime, TvType.Cartoon, TvType.AsianDrama)
        }
        if (!compatible) return false
        val expected = normalize(credit.title)
        val actual = normalize(loaded.name)
        val year = credit.releaseYear?.toIntOrNull()
        val actualYear = loaded.year
        if (year != null && actualYear != null && year != actualYear) return false
        return expected.isNotEmpty() && (actual == expected || (year != null && actual == expected + year))
    }

    private fun normalize(value: String): String =
        java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT).filter(Char::isLetterOrDigit)
}
