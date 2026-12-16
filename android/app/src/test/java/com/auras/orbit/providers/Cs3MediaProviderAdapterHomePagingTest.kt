package com.auras.orbit.providers

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Cs3MediaProviderAdapterHomePagingTest {
    @Test fun rotatingKnownCredentialsButNotAmbiguousSessionOrContentSelectorsShareIdentity() {
        fun identity(path: String): String {
            val api = HomeFixtureApi(listOf("catalog")) { _, _ ->
                HomePageResponse(listOf(shelf("Fixture", movie(path))), false)
            }
            return adapter(api).loadHomePage(HomeRequest(1, null, emptyList()))
                .sections.single().items.single().stableId
        }
        assertEquals(identity("title?id=42&token=first"), identity("title?id=42&token=second"))
        assertEquals(identity("title?id=42&nonce=first"), identity("title?id=42&nonce=second"))
        // A generic session may denote content (for example a live/event session).
        // Never erase it without a verified provider-specific contract.
        assertFalse(identity("title?id=42&session=first") == identity("title?id=42&session=second"))
        assertFalse(identity("title?id=42&session_id=first") == identity("title?id=42&session_id=second"))
        assertFalse(identity("title?id=42") == identity("title?id=43"))
        assertFalse(identity("title?id=42&episode=1") == identity("title?id=42&episode=2"))
    }

    @Test
    fun initialRequestSkipsEmptyPagesAndReturnsContentWithTheNextDescriptorCursor() {
        val api = HomeFixtureApi(
            listOf("empty", "empty-shelf", "first-content", "later-content"),
        ) { name, _ ->
            when (name) {
                "empty" -> HomePageResponse(emptyList(), false)
                "empty-shelf" -> HomePageResponse(listOf(shelf("Empty shelf")), false)
                "first-content" -> HomePageResponse(listOf(shelf("First", movie("first"))), true)
                else -> HomePageResponse(listOf(shelf("Later", movie("later"))), false)
            }
        }
        val provider = adapter(api)

        val firstPage = provider.loadHomePage(HomeRequest(1, null, emptyList()))

        assertEquals(listOf("empty", "empty-shelf", "first-content"), api.requestedPages)
        assertEquals(
            listOf("fixture-provider:home:1:0", "fixture-provider:home:2:0"),
            firstPage.sections.map { it.id },
        )
        assertEquals(listOf(0, 1), firstPage.sections.map { it.items.size })
        assertEquals("2", firstPage.sections.last().nextCursor)
        assertEquals(encodeCs3HomeCatalogCursor(3, sectionCount = 2), firstPage.nextProviderCursor)
        assertTrue(firstPage.hasMoreProviderSections)
        assertFalse(firstPage.retryAvailable)

        val nextPage = provider.loadHomePage(
            HomeRequest.forProviderContinuation(firstPage.nextProviderCursor, emptyList()),
        )

        assertEquals(listOf("empty", "empty-shelf", "first-content", "later-content"),
            api.requestedPages)
        assertEquals(listOf("fixture-provider:home:3:0"), nextPage.sections.map { it.id })
        assertEquals("", nextPage.nextProviderCursor)
        assertFalse(nextPage.hasMoreProviderSections)
    }

    @Test
    fun failedDescriptorReturnsRetryCursorThenAdvancesAfterSuccessfulRetry() {
        var shouldFail = true
        val api = HomeFixtureApi(listOf("empty", "retry", "later")) { name, _ ->
            when (name) {
                "empty" -> HomePageResponse(listOf(shelf("Empty before retry")), false)
                "retry" -> {
                    if (shouldFail) {
                        shouldFail = false
                        throw IllegalStateException("fixture request failure")
                    }
                    HomePageResponse(listOf(shelf(name, movie(name))), false)
                }
                else -> HomePageResponse(listOf(shelf(name, movie(name))), false)
            }
        }
        val provider = adapter(api)

        val failedPage = provider.loadHomePage(HomeRequest(1, null, emptyList()))

        assertEquals(listOf("fixture-provider:home:0:0"), failedPage.sections.map { it.id })
        assertEquals(encodeCs3HomeCatalogCursor(1, retry = true, sectionCount = 1),
            failedPage.nextProviderCursor)
        assertEquals("Some Home catalogs could not be loaded.", failedPage.continuationError)
        assertFalse(failedPage.hasMoreProviderSections)
        assertTrue(failedPage.retryAvailable)

        val retriedPage = provider.loadHomePage(
            HomeRequest.forProviderContinuation(failedPage.nextProviderCursor, emptyList()),
        )

        assertEquals(listOf("fixture-provider:home:1:0"), retriedPage.sections.map { it.id })
        assertEquals(encodeCs3HomeCatalogCursor(2, sectionCount = 2), retriedPage.nextProviderCursor)
        assertTrue(retriedPage.hasMoreProviderSections)
        assertFalse(retriedPage.retryAvailable)
    }

    @Test
    fun sectionItemCursorRemainsIndependentFromProviderCatalogCursor() {
        val api = HomeFixtureApi(listOf("section")) { _, page ->
            HomePageResponse(listOf(shelf("Shelf", movie("page-$page"))), true)
        }

        val result = adapter(api).loadHomePage(
            HomeRequest.forSection("fixture-provider:home:0:0", 2, "2", emptyList()),
        )

        assertEquals(listOf(2), api.requestedPageNumbers)
        assertEquals("3", result.sections.single().nextCursor)
        assertEquals("", result.nextProviderCursor)
    }

    @Test
    fun catalogCursorRequiresCanonicalInRangeProgression() {
        assertEquals(Cs3HomeCatalogCursor(2, false, 3),
            parseCs3HomeCatalogCursor(encodeCs3HomeCatalogCursor(2, sectionCount = 3), 4))
        assertEquals(Cs3HomeCatalogCursor(2, true, 3),
            parseCs3HomeCatalogCursor(
                encodeCs3HomeCatalogCursor(2, retry = true, sectionCount = 3), 4))

        listOf(
            "",
            "2",
            "cs3-home-v0:next:2",
            "cs3-home-v1:next:02",
            "cs3-home-v1:next:-1",
            "cs3-home-v1:next:4:0",
            "cs3-home-v1:next:2:2049",
            "cs3-home-v1:next:2:03",
            "cs3-home-v1:retry:999999999999999999999:0",
        ).forEach { invalid -> assertInvalidCursor(invalid, 4) }
    }

    @Test
    fun cumulativeSectionLimitStopsOverflowAcrossContinuationResponses() {
        val api = HomeFixtureApi(
            listOf("empty", "first-content", "accepted-at-limit", "overflow"),
        ) { name, _ ->
            when (name) {
                "empty" -> HomePageResponse(
                    (0 until ProviderResultBudget.MAX_HOME_SECTIONS - 2)
                        .map { index -> shelf("Empty $index") },
                    false,
                )
                "first-content" -> HomePageResponse(
                    listOf(shelf("First content", movie("first-content"))), false,
                )
                "accepted-at-limit" -> HomePageResponse(
                    listOf(shelf("Accepted before limit")), false,
                )
                else -> HomePageResponse(listOf(shelf("Overflow", movie("overflow"))), false)
            }
        }
        val provider = adapter(api)

        val initialPage = provider.loadHomePage(HomeRequest(1, null, emptyList()))

        assertEquals(ProviderResultBudget.MAX_HOME_SECTIONS - 1, initialPage.sections.size)
        assertEquals(encodeCs3HomeCatalogCursor(2,
            sectionCount = ProviderResultBudget.MAX_HOME_SECTIONS - 1), initialPage.nextProviderCursor)
        assertTrue(initialPage.hasMoreProviderSections)

        val overflowPage = provider.loadHomePage(
            HomeRequest.forProviderContinuation(initialPage.nextProviderCursor, emptyList()),
        )

        assertEquals(listOf("fixture-provider:home:2:0"), overflowPage.sections.map { it.id })
        assertEquals("", overflowPage.nextProviderCursor)
        assertEquals(
            "Home catalog reached the maximum section limit. Remaining catalogs were not loaded.",
            overflowPage.continuationError,
        )
        assertFalse(overflowPage.hasMoreProviderSections)
        assertFalse(overflowPage.retryAvailable)
    }

    @Test
    fun singleOversizedIncrementalResponseReturnsTerminalLimitError() {
        val api = HomeFixtureApi(listOf("oversized")) { _, _ ->
            HomePageResponse(
                (0..ProviderResultBudget.MAX_HOME_SECTIONS)
                    .map { index -> shelf("Shelf $index") },
                false,
            )
        }
        val provider = adapter(api)

        val page = provider.loadHomePage(HomeRequest(1, null, emptyList()))

        assertTrue(page.sections.isEmpty())
        assertEquals("", page.nextProviderCursor)
        assertEquals(
            "Home catalog reached the maximum section limit. Remaining catalogs were not loaded.",
            page.continuationError,
        )
        assertFalse(page.hasMoreProviderSections)
        assertFalse(page.retryAvailable)

        val legacyFailure = try {
            provider.loadHome(HomeRequest(1, null, emptyList()))
            null
        } catch (error: IllegalStateException) {
            error
        }
        assertTrue("legacy aggregate requests retain their existing hard failure", legacyFailure != null)
    }

    @Test
    fun legacyAggregateOverflowAcrossDescriptorsRemainsHardFailure() {
        val api = HomeFixtureApi(listOf("full", "overflow")) { name, _ ->
            val shelves = if (name == "full") {
                (0 until ProviderResultBudget.MAX_HOME_SECTIONS)
                    .map { index -> shelf("Full $index") }
            } else {
                listOf(shelf("Overflow"))
            }
            HomePageResponse(shelves, false)
        }

        val failure = try {
            adapter(api).loadHome(HomeRequest(1, null, emptyList()))
            null
        } catch (error: IllegalStateException) {
            error
        }

        assertTrue("legacy aggregate overflow must fail without a partial list",
            failure?.message?.contains("no partial catalogue returned") == true)
    }

    private fun assertInvalidCursor(cursor: String, pageCount: Int) {
        val error = try {
            parseCs3HomeCatalogCursor(cursor, pageCount)
            null
        } catch (failure: IllegalArgumentException) {
            failure
        }
        assertTrue("cursor should be rejected: $cursor", error != null)
    }

    private fun adapter(api: HomeFixtureApi): Cs3MediaProviderAdapter {
        val key = Cs3ProviderMetadata.Key(
            profileId = "fixture-profile",
            pluginId = "fixture-plugin",
            profileGeneration = 1L,
            pluginGeneration = 1L,
            registrationIndex = 0,
            api = api,
        )
        return Cs3MediaProviderAdapter(
            pluginId = "fixture-plugin",
            profileId = "fixture-profile",
            registrationIndex = 0,
            providerId = "fixture-provider",
            fallbackName = "Fixture",
            api = api,
            metadataKey = key,
            suppliedMetadata = Cs3ProviderMetadata.Snapshot(
                key = key,
                name = "Fixture",
                hasMainPage = true,
                hasQuickSearch = false,
                supportedTypes = setOf(TvType.Movie),
            ),
            pluginArchiveSha256 = "0".repeat(64),
            stillCurrent = { true },
        )
    }

    private fun shelf(name: String, vararg items: SearchResponse): HomePageList =
        HomePageList(name, items.toList(), false)

    private fun movie(id: String): SearchResponse = MovieSearchResponse(
        id,
        "https://fixture.invalid/$id",
        "Fixture",
        TvType.Movie,
        null,
        null,
        null,
        null,
        null,
        null,
    )

    private class HomeFixtureApi(
        private val descriptorNames: List<String>,
        private val response: (String, Int) -> HomePageResponse,
    ) : MainAPI() {
        val requestedPages = mutableListOf<String>()
        val requestedPageNumbers = mutableListOf<Int>()

        override fun getName(): String = "Fixture"
        override fun getMainUrl(): String = "https://fixture.invalid"
        override fun getMainPage(): List<*> = descriptorNames.map { MainPageData(it, it, false) }

        override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
            requestedPages.add(request.name)
            requestedPageNumbers.add(page)
            return response(request.name, page)
        }
    }
}
