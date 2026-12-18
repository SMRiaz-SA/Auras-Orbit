package com.lagradost.cloudstream3.desktop.metadata

import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.desktop.ui.screens.details.DetailsOwnerKey
import com.lagradost.cloudstream3.desktop.ui.screens.person.FilmographyIdentityResult
import com.lagradost.cloudstream3.desktop.ui.screens.person.FilmographyIdentityVerifier
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class FilmographyIdentityVerifierTest {
    @Test fun automaticTitleMetadataRejectsRemakesAndIncompleteResults() {
        val type = com.lagradost.cloudstream3.TvType.Movie
        fun find(raw: String) = com.lagradost.cloudstream3.desktop.ui.screens.details.TmdbMatchResolver
            .findUniqueMatch(ObjectMapper().readTree(raw), type, false, 2020, "Fixture")
        assertEquals(42, find("""{"page":1,"total_pages":1,"total_results":2,"results":[{"id":42,"title":"Fixture","release_date":"2020-01-01"},{"id":43,"title":"Fixture","release_date":"2019-01-01","popularity":999}]}""")?.get("id")?.asInt())
        assertEquals(null, find("""{"page":1,"total_pages":2,"total_results":2,"results":[{"id":42,"title":"Fixture","release_date":"2020-01-01"}]}"""))
        assertEquals(null, find("""{"page":1,"total_pages":1,"total_results":2,"results":[{"id":42,"title":"Fixture","release_date":"2020-01-01"},{"id":43,"title":"Fixture","release_date":"2020-02-01"}]}"""))
    }

    private val mapper = ObjectMapper()
    private fun compare(movies: String, series: String, expected: Int = 42, movie: Boolean = true) =
        FilmographyIdentityVerifier.compare(mapper.readTree("""{"movie_results":$movies,"tv_results":$series}"""), expected, movie)

    @Test fun onlyOneExactTypedResultVerifies() {
        assertEquals(FilmographyIdentityResult.VERIFIED, compare("""[{"id":42}]""", "[]"))
        assertEquals(FilmographyIdentityResult.CONFLICT, compare("""[{"id":43}]""", "[]"))
        assertEquals(FilmographyIdentityResult.CONFLICT, compare("[]", """[{"id":42}]"""))
        assertEquals(FilmographyIdentityResult.VERIFIED, compare("[]", """[{"id":42}]""", movie = false))
        assertEquals(FilmographyIdentityResult.UNVERIFIED, compare("""[{"id":42},{"id":43}]""", "[]"))
        assertEquals(FilmographyIdentityResult.UNVERIFIED, compare("""[{"id":"42"}]""", "[]"))
        assertEquals(FilmographyIdentityResult.UNVERIFIED, compare("[]", "[]"))
    }

    @Test fun detailsKeysBindExactProviderObjectAndProfile() {
        val first = object : MainAPI() {}
        val replacement = object : MainAPI() {}
        assertEquals(DetailsOwnerKey(first, "p1", "url"), DetailsOwnerKey(first, "p1", "url"))
        assertNotEquals(DetailsOwnerKey(first, "p1", "url"), DetailsOwnerKey(replacement, "p1", "url"))
        assertNotEquals(DetailsOwnerKey(first, "p1", "url"), DetailsOwnerKey(first, "p2", "url"))
        assertNotEquals(DetailsOwnerKey(first, "p1", "url"), DetailsOwnerKey(first, "p1", "other"))
    }
}
