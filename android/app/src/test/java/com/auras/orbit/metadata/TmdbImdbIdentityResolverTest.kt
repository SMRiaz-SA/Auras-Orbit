package com.auras.orbit.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbImdbIdentityResolverTest {
    @Test
    fun rejectsMalformedIdsAndUnsupportedKindsBeforeCallingSource() {
        val source = FakeSource { _, _ -> success(movie(603)) }
        val resolver = TmdbImdbIdentityResolver(source)

        assertIllegalArgument { resolver.resolve("603", MOVIE) }
        assertIllegalArgument { resolver.resolve("tt123456", MOVIE) }
        assertIllegalArgument { resolver.resolve("tt01234567", "movie") }
        assertTrue(source.requests.isEmpty())
    }

    @Test
    fun acceptsOneExactMovieResult() {
        val source = FakeSource { _, _ -> success(movie(603)) }

        val id = TmdbImdbIdentityResolver(source).resolve("tt0133093", MOVIE)

        assertEquals(603, id)
        assertEquals(listOf("tt0133093"), source.requests.map { it.imdbId })
    }

    @Test
    fun acceptsOneExactSeriesResult() {
        val source = FakeSource { _, _ -> success(series(1399)) }

        val id = TmdbImdbIdentityResolver(source).resolve("tt0944947", SERIES)

        assertEquals(1399, id)
    }

    @Test
    fun resolvesUniqueExpectedKindDespiteOtherKindsAndRejectsMissingAmbiguousExpectedKind() {
        val mixedKinds = FakeSource { _, _ -> success(movie(603), series(1399)) }
        assertEquals(603, TmdbImdbIdentityResolver(mixedKinds).resolve("tt0133093", MOVIE))
        assertEquals(1399, TmdbImdbIdentityResolver(mixedKinds).resolve("tt0133093", SERIES))

        val cases = listOf(
            emptyList(),
            listOf(series(1399)),
            listOf(movie(603), movie(604), series(1399)),
        )

        cases.forEach { candidates ->
            val source = FakeSource { _, _ -> success(*candidates.toTypedArray()) }
            assertNull(TmdbImdbIdentityResolver(source).resolve("tt0133093", MOVIE))
        }
    }

    @Test
    fun filmographyComparisonDistinguishesConflictFromMissingEvidence() {
        fun compare(vararg candidates: TmdbExternalIdCandidate): Boolean? =
            TmdbImdbIdentityResolver(FakeSource { _, _ -> success(*candidates) })
                .compare("tt0133093", MOVIE, 603)

        assertEquals(true, compare(movie(603)))
        assertEquals(false, compare(movie(604)))
        assertEquals(false, compare(series(603)))
        assertNull(compare(movie(0)))
        assertNull(compare())
        assertEquals(true, compare(movie(603), series(603)))
    }

    @Test
    fun rejectsNonPositiveResultIdsAndNonSuccessfulResponses() {
        val invalidId = FakeSource { _, _ -> success(movie(0)) }
        val failedResponse = FakeSource { _, _ -> TmdbExternalIdResponse(503) }

        assertNull(TmdbImdbIdentityResolver(invalidId).resolve("tt0133093", MOVIE))
        val failure = captureFailure {
            TmdbImdbIdentityResolver(failedResponse).resolve("tt0133093", MOVIE)
        }
        assertTrue("expected HTTP status failure, got $failure",
            failure is TmdbImdbIdentityFailure.HttpStatus)
        assertEquals(503, (failure as TmdbImdbIdentityFailure.HttpStatus).statusCode)
    }

    @Test
    fun rateLimitFailureRetainsRetryAfter() {
        val source = FakeSource { _, _ ->
            TmdbExternalIdResponse(429, retryAfterHeader = "45")
        }

        val failure = captureFailure {
            TmdbImdbIdentityResolver(source).resolve("tt0133093", MOVIE)
        }

        assertTrue("expected rate-limit failure, got $failure",
            failure is TmdbImdbIdentityFailure.RateLimited)
        assertEquals(45L, (failure as TmdbImdbIdentityFailure.RateLimited).retryAfterSeconds)
    }

    private fun movie(id: Int) = TmdbExternalIdCandidate(id, MOVIE)
    private fun series(id: Int) = TmdbExternalIdCandidate(id, SERIES)
    private fun success(vararg values: TmdbExternalIdCandidate) =
        TmdbExternalIdResponse(200, values.toList())

    private fun assertIllegalArgument(action: () -> Unit) {
        val failure = try {
            action()
            null
        } catch (error: Throwable) {
            error
        }
        assertTrue("expected IllegalArgumentException, got $failure",
            failure is IllegalArgumentException)
    }

    private fun captureFailure(action: () -> Unit): Throwable {
        try {
            action()
        } catch (failure: Throwable) {
            return failure
        }
        throw AssertionError("Expected operation to fail")
    }

    private class FakeSource(
        private val response: (String, TmdbLookupCancellation?) -> TmdbExternalIdResponse,
    ) : TmdbImdbIdentitySource {
        val requests = mutableListOf<Request>()

        override fun find(
            imdbId: String,
            cancellation: TmdbLookupCancellation?,
        ): TmdbExternalIdResponse {
            requests += Request(imdbId)
            return response(imdbId, cancellation)
        }
    }

    private data class Request(val imdbId: String)

    private companion object {
        const val MOVIE = "MOVIE"
        const val SERIES = "SERIES"
    }
}
