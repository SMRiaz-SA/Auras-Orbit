package com.auras.orbit.metadata

import com.lagradost.cloudstream3.metaproviders.TmdbRequestBudget
import com.uwetrottmann.tmdb2.entities.BaseMovie
import com.uwetrottmann.tmdb2.entities.BasePerson
import com.uwetrottmann.tmdb2.entities.Media
import com.uwetrottmann.tmdb2.entities.PersonResultsPage
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbLookupPolicyTest {
    @Test fun personSearchCollectsAllBoundedConsistentPages() {
        fun page(number: Int, count: Int, vararg ids: Int) = PersonResultsPage().apply {
            this.page = number
            total_pages = count
            total_results = if (count > 1) count else ids.size
            results = ids.map { value -> BasePerson().apply { id = value } }
        }
        val calls = mutableListOf<Int>()
        val found = collectTmdbPersonSearchResults { number ->
            calls.add(number)
            page(number, 3, number)
        }
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf(1, 2, 3), found?.map { it.id })
        calls.clear()
        assertEquals(1, collectTmdbPersonSearchResults { number ->
            calls.add(number)
            page(number, 1, 1)
        }?.size)
        assertEquals(listOf(1), calls)
        assertEquals(emptyList<BasePerson>(), collectTmdbPersonSearchResults {
            page(it, 0).apply { total_results = 0 }
        })
        assertNull(collectTmdbPersonSearchResults { page(it, 0).apply { total_results = 1 } })
        assertNull(collectTmdbPersonSearchResults { page(it, 4, it) })
        assertNull(collectTmdbPersonSearchResults { page(it, 1, *(1..21).toList().toIntArray()) })
        assertNull(collectTmdbPersonSearchResults { page(it, 1, 0) })
        assertNull(collectTmdbPersonSearchResults { page(it, 1, 1).apply { total_results = null } })
        assertNull(collectTmdbPersonSearchResults { page(it, 1, 1).apply { total_results = 2 } })
        assertNull(collectTmdbPersonSearchResults { page(it, 1, 1).apply { total_results = 61 } })
        assertNull(collectTmdbPersonSearchResults { page(it, 2, 1) })
        assertNull(collectTmdbPersonSearchResults { page(it, if (it == 1) 2 else 3, it) })
        assertNull(collectTmdbPersonSearchResults { page(it, 1, it).apply { total_pages = null } })
        assertNull(collectTmdbPersonSearchResults { page(2, 1, 1) })
        assertNull(collectTmdbPersonSearchResults { if (it == 1) page(it, 2, 1) else null })
    }

    @Test fun exactTitleCreditsResolveHomonymsWithoutRanking() {
        val actor = CreditCandidate(1, "Tom Holland", listOf("Peter Parker / Spider-Man"))
        val other = CreditCandidate(2, "Tom Holland", listOf("Other"))
        assertEquals(1, selectCreditPerson(listOf(other, actor), "Peter Parker / Spider-Man"))
        assertNull(selectCreditPerson(listOf(other, actor), ""))
        assertNull(selectCreditPerson(listOf(other, actor), "Unknown"))
        assertEquals(1, selectCreditPerson(listOf(actor, actor), ""))
        assertNull(selectCreditPerson(emptyList(), ""))
    }

    @Test fun actorCacheEvictsByEntriesAndBytes() {
        val cache = ActorTimedCache<Int, String>(2, 5L) { it.length.toLong() }
        cache.put(1, "ab")
        cache.put(2, "cd")
        assertEquals("ab", cache.get(1))
        cache.put(3, "ef")
        assertNull(cache.get(2))
        assertEquals("ab", cache.get(1))
        cache.put(4, "123456")
        assertNull(cache.get(4))
        cache.put(5, "12345")
        assertNull(cache.get(1))
        assertEquals("12345", cache.get(5))
    }

    @Test fun rollingBudgetReplenishesOnlyExpiredRequests() {
        var seconds = 0L
        val budget = TmdbRequestBudget { TimeUnit.SECONDS.toNanos(seconds) }
        assertTrue(budget.tryAcquire())
        seconds = 15
        repeat(255) { assertTrue(budget.tryAcquire()) }
        seconds = 59
        assertFalse(budget.tryAcquire())
        seconds = 60
        assertTrue(budget.tryAcquire())
        assertFalse(budget.tryAcquire())
        seconds = 75
        repeat(255) { assertTrue(budget.tryAcquire()) }
        assertFalse(budget.tryAcquire())
    }

    @Test fun rateLimitCooldownIsBoundedAndCannotBeShortenedByAnotherResponse() {
        var seconds = 0L
        val budget = TmdbRequestBudget { TimeUnit.SECONDS.toNanos(seconds) }
        budget.rateLimited("600")
        budget.rateLimited("2")
        seconds = 599
        assertFalse(budget.tryAcquire())
        seconds = 600
        assertTrue(budget.tryAcquire())
        budget.rateLimited("invalid")
        seconds = 659
        assertFalse(budget.tryAcquire())
        seconds = 660
        assertTrue(budget.tryAcquire())
    }

    @Test fun retryAfterHttpDateUsesWallClockAndMonotonicCooldown() {
        var seconds = 0L
        val budget = TmdbRequestBudget(wallClockMillis = { 0L }) {
            TimeUnit.SECONDS.toNanos(seconds)
        }
        budget.rateLimited("Thu, 01 Jan 1970 00:10:00 GMT")
        seconds = 599
        assertFalse(budget.tryAcquire())
        seconds = 600
        assertTrue(budget.tryAcquire())
    }

    @Test fun onlyUniqueExactNameOrUniqueContextCanIdentifyAnActor() {
        val repository = TmdbActorMetadataRepository()
        val method = repository.javaClass.getDeclaredMethod(
            "selectPerson", List::class.java, String::class.java, String::class.java,
        ).apply { isAccessible = true }
        fun person(id: Int, title: String) = BasePerson().apply {
            this.id = id
            name = "Alex Morgan"
            known_for = listOf(Media().apply { movie = BaseMovie().apply { this.title = title } })
        }
        val first = person(1, "Film")
        val second = person(2, "Other")
        fun select(vararg candidates: BasePerson) =
            method.invoke(repository, candidates.toList(), "Alex Morgan", "Film")
        assertSame(first, select(second, first))
        assertSame(second, select(second))
        assertNull(select(first, person(3, "Film")))
        assertNull(select(second, person(4, "Unrelated")))
        assertNull(select(person(0, "Film")))
    }
}
