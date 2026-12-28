package com.auras.orbit.metadata

import com.lagradost.cloudstream3.metaproviders.createOrbitTmdbClient
import com.uwetrottmann.tmdb2.Tmdb
import com.uwetrottmann.tmdb2.entities.AppendToResponse
import com.uwetrottmann.tmdb2.entities.BasePerson
import com.uwetrottmann.tmdb2.entities.Media
import com.uwetrottmann.tmdb2.entities.Person
import com.uwetrottmann.tmdb2.entities.PersonResultsPage
import com.uwetrottmann.tmdb2.entities.PersonCastCredit
import com.uwetrottmann.tmdb2.entities.PersonCrewCredit
import com.uwetrottmann.tmdb2.enumerations.AppendToResponseItem
import com.uwetrottmann.tmdb2.enumerations.MediaType
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale

/** TMDB person lookup and combined credits, independent of provider metadata or streams. */
class TmdbActorMetadataRepository @JvmOverloads constructor(
    private val tmdb: Tmdb = createOrbitTmdbClient(),
) : ActorMetadataRepository {
    private val creditFlight = com.auras.orbit.providers.DetailsRequestSingleFlight<List<CreditCandidate>>()
    private val personFlight = com.auras.orbit.providers.DetailsRequestSingleFlight<ActorMetadata>()
    private val creditCache = ActorTimedCache<String, List<CreditCandidate>>(16, 2L * 1024 * 1024) { values ->
        values.sumOf { 128L + 2L * it.name.length + it.roles.sumOf { role -> 48L + 2L * role.length } }
    }
    private val personCache = ActorTimedCache<Int, ActorMetadata>(16, 4L * 1024 * 1024) { person ->
        512L + 2L * (person.name.length + person.profilePath.length + person.biography.length +
            person.birthday.length + person.deathday.length + person.placeOfBirth.length) +
            person.credits.sumOf { 128L + 2L * (it.title.length + it.year.length + it.mediaType.length +
                it.role.length + it.posterPath.length) }
    }

    override fun load(actorName: String, contextTitle: String): ActorMetadata? =
        load(actorName, contextTitle, "", null)

    override fun load(actorName: String, contextTitle: String, role: String,
                      catalog: TitleCatalogRecord?): ActorMetadata? {
        val query = actorName.trim()
        if (query.length > 512 || normalize(query).isEmpty()) return null

        if (catalog != null) {
            val key = "${catalog.kind}:${catalog.catalogId}"
            val credits = creditCache.get(key) ?: creditFlight.execute(this, LANGUAGE, key, {
                creditCache.get(key) ?: loadTitleCredits(catalog).also { creditCache.put(key, it) }
            })
            val matches = credits.filter { normalize(it.name) == normalize(query) }
            val creditedId = selectCreditPerson(matches, role)
            if (creditedId != null) return loadPerson(creditedId)
            if (matches.isNotEmpty()) throw ActorLookupFailure("Multiple cast members match this actor.")
        }

        val results = collectTmdbPersonSearchResults { page ->
            val response = tmdb.searchService().person(query, page, LANGUAGE, REGION, false).execute()
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                throw IOException("TMDB person search failed (${response.code()})")
            }
            response.body()
        } ?: throw ActorLookupFailure("TMDB returned an incomplete person search. Try again.")
        val match = selectPerson(results, query, contextTitle)
            ?: if (results.any { normalize(it.name.orEmpty()) == normalize(query) }) {
                throw ActorLookupFailure("Multiple people match this cast name.")
            } else return null
        val personId = match.id ?: return null
        val person = loadPerson(personId)
        if (catalog != null && person.credits.none {
                it.catalogId == catalog.catalogId &&
                    it.mediaType == (if (catalog.kind == "MOVIE") "Movie" else "TV")
            }) throw ActorLookupFailure("The actor could not be verified against this title.")
        return person
    }

    private fun loadPerson(personId: Int): ActorMetadata =
        personCache.get(personId) ?: personFlight.execute(this, LANGUAGE, personId.toString(), {
            personCache.get(personId) ?: fetchPerson(personId).also { personCache.put(personId, it) }
        })

    private fun fetchPerson(personId: Int): ActorMetadata {
        val summaryResponse = tmdb.personService().summary(
            personId,
            LANGUAGE,
            AppendToResponse(AppendToResponseItem.COMBINED_CREDITS),
        ).execute()
        if (!summaryResponse.isSuccessful) {
            summaryResponse.errorBody()?.close()
            throw IOException("TMDB person details failed (${summaryResponse.code()})")
        }
        val person = summaryResponse.body()
            ?: throw IOException("TMDB returned an empty person response")

        if (person.id != personId) throw IOException("TMDB returned a different person ID")
        val verifiedName = person.name?.trim()?.takeIf { it.isNotEmpty() && it.length <= 512 }
            ?: throw IOException("TMDB person name is missing or invalid")
        return ActorMetadata(
            personId,
            verifiedName,
            person.profile_path.orEmpty(),
            person.biography.orEmpty(),
            formatDate(person.birthday),
            formatDate(person.deathday),
            person.place_of_birth.orEmpty(),
            combinedCredits(person),
        )
    }

    private fun loadTitleCredits(catalog: TitleCatalogRecord): List<CreditCandidate> {
        return if (catalog.kind == "MOVIE") {
            val response = tmdb.moviesService().credits(catalog.catalogId).execute()
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                throw IOException("TMDB movie credits failed (${response.code()})")
            }
            val body = response.body() ?: throw IOException("TMDB credits missing")
            if (body.id != catalog.catalogId) throw IOException("TMDB credits identity mismatch")
            val cast = body.cast ?: throw IOException("TMDB cast missing")
            if (cast.size > 2000) throw IOException("TMDB credits exceed supported bounds")
            cast.map { entry ->
                val id = entry?.id ?: throw IOException("TMDB cast identity missing")
                val name = entry.name.orEmpty()
                if (id <= 0 || name.isBlank() || name.length > 512)
                    throw IOException("TMDB cast identity invalid")
                CreditCandidate(id, name, listOf(entry.character.orEmpty().take(512)))
            }
        } else {
            val response = tmdb.tvService().aggregateCredits(catalog.catalogId, LANGUAGE).execute()
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                throw IOException("TMDB series credits failed (${response.code()})")
            }
            val body = response.body() ?: throw IOException("TMDB credits missing")
            if (body.id != catalog.catalogId) throw IOException("TMDB credits identity mismatch")
            val cast = body.cast ?: throw IOException("TMDB cast missing")
            if (cast.size > 2000) throw IOException("TMDB credits exceed supported bounds")
            cast.map { entry ->
                val id = entry?.id ?: throw IOException("TMDB cast identity missing")
                val name = entry.name.orEmpty()
                if (id <= 0 || name.isBlank() || name.length > 512)
                    throw IOException("TMDB cast identity invalid")
                val roles = entry.roles.orEmpty()
                if (roles.size > 128) throw IOException("TMDB roles exceed supported bounds")
                CreditCandidate(id, name, roles.mapNotNull { it?.character?.take(512) })
            }
        }
    }

    private fun selectPerson(results: List<BasePerson>, actorName: String, contextTitle: String): BasePerson? {
        val expectedName = normalize(actorName)
        if (expectedName.isEmpty()) return null
        val expectedTitle = normalize(contextTitle)
        val matches = results.filter {
            (it.id ?: 0) > 0 && normalize(it.name.orEmpty()) == expectedName
        }
        // Result ranking is not evidence that two people with the same name are interchangeable.
        val contextual = matches.filter { knownForContext(it, expectedTitle) }
        return contextual.ifEmpty { matches }.distinctBy { it.id }.singleOrNull()
    }

    private fun knownForContext(person: BasePerson, contextTitle: String): Boolean {
        if (contextTitle.isEmpty()) return false
        return person.known_for.orEmpty().any { media ->
            val names = listOf(media?.movie?.title, media?.tvShow?.name)
            names.any { normalize(it.orEmpty()) == contextTitle }
        }
    }

    private fun combinedCredits(person: Person): List<ActorMetadata.Credit> {
        val credits = person.combined_credits ?: throw IOException("TMDB filmography response is incomplete")
        val castCredits = credits.cast ?: throw IOException("TMDB cast filmography missing")
        val crewCredits = credits.crew ?: throw IOException("TMDB crew filmography missing")
        if (castCredits.size.toLong() + crewCredits.size.toLong() >
            ActorMetadata.MAX_CREDITS) throw IOException("TMDB filmography exceeds supported bounds")
        val unique = LinkedHashMap<String, MutableCredit>()

        castCredits.forEach { cast ->
            val work = work(cast?.media) ?: return@forEach
            val role = cast?.character?.trim().orEmpty().takeIf { it.isNotEmpty() }
                ?.let { "Cast · $it" }.orEmpty()
            addCredit(unique, cast?.id, work, role)
        }
        crewCredits.forEach { crew ->
            val work = work(crew?.media) ?: return@forEach
            val details = listOfNotNull(
                crew?.department?.trim()?.takeIf { it.isNotEmpty() },
                crew?.job?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            val role = if (details.isEmpty()) "Crew" else "Crew · $details"
            addCredit(unique, crew?.id, work, role)
        }

        return unique.values
            .sortedWith(compareByDescending<MutableCredit> { it.year.toIntOrNull() ?: 0 }
                .thenBy { it.title.lowercase(Locale.ROOT) })
            .map { credit ->
                ActorMetadata.Credit(
                    credit.catalogId,
                    credit.title,
                    credit.year,
                    credit.mediaType,
                    credit.roles.joinToString("; "),
                    credit.posterPath,
                )
            }
    }

    private fun addCredit(
        destination: MutableMap<String, MutableCredit>,
        id: Int?,
        work: Work,
        role: String,
    ) {
        val key = if (id != null && id > 0) "${work.mediaType}:$id"
            else "${work.mediaType}:${normalize(work.title)}:${work.year}"
        val existing = destination[key]
        if (existing != null) {
            if (role.isNotEmpty()) existing.roles.add(role)
            return
        }
        val roles = LinkedHashSet<String>()
        if (role.isNotEmpty()) roles.add(role)
        destination[key] = MutableCredit(
            id?.takeIf { it > 0 } ?: 0, work.title, work.year, work.mediaType, work.posterPath, roles,
        )
    }

    private fun work(media: Media?): Work? {
        if (media == null) return null
        val movie = media.movie
        val series = media.tvShow
        return when {
            media.media_type == MediaType.MOVIE || movie != null -> {
                val title = movie?.title?.trim().orEmpty()
                if (title.isEmpty()) null else Work(
                    title, year(movie?.release_date), "Movie", movie?.poster_path.orEmpty(),
                )
            }
            media.media_type == MediaType.TV || series != null -> {
                val title = series?.name?.trim().orEmpty()
                if (title.isEmpty()) null else Work(
                    title, year(series?.first_air_date), "TV", series?.poster_path.orEmpty(),
                )
            }
            else -> null
        }
    }

    private fun year(date: Date?): String = date?.let { SimpleDateFormat("yyyy", Locale.US).format(it) }.orEmpty()

    private fun formatDate(date: Date?): String =
        date?.let { SimpleDateFormat("d MMMM yyyy", Locale.US).format(it) }.orEmpty()

    private fun normalize(value: String): String = value
        .lowercase(Locale.ROOT)
        .filter(Char::isLetterOrDigit)

    private data class Work(
        val title: String,
        val year: String,
        val mediaType: String,
        val posterPath: String,
    )

    private data class MutableCredit(
        val catalogId: Int,
        val title: String,
        val year: String,
        val mediaType: String,
        val posterPath: String,
        val roles: LinkedHashSet<String>,
    )

    private companion object {
        const val LANGUAGE = "en-US"
        const val REGION = "US"
    }
}

/** An incomplete or changing search cannot establish a unique person. */
internal fun collectTmdbPersonSearchResults(fetch: (Int) -> PersonResultsPage?): List<BasePerson>? {
    val first = fetch(1) ?: return null
    val pages = first.total_pages ?: return null
    if (first.page != 1 || pages !in 0..3) return null
    val firstResults = first.results ?: return null
    if (pages == 0) return if (firstResults.isEmpty() && first.total_results == 0) emptyList() else null
    val results = ArrayList<BasePerson>()
    val ids = HashSet<Int>()
    val totalResults = first.total_results ?: return null
    if (totalResults !in 0..60) return null
    fun add(page: PersonResultsPage, number: Int): Boolean {
        if (page.page != number || page.total_pages != pages || page.total_results != totalResults) return false
        val entries = page.results ?: return false
        if (entries.size > 20 || entries.isEmpty() && pages > 1) return false
        for (candidate in entries) {
            val entry = candidate ?: return false
            val id = entry.id ?: return false
            if (id <= 0 || !ids.add(id)) return false
            results.add(entry)
        }
        return true
    }
    if (!add(first, 1)) return null
    for (number in 2..pages) {
        if (!add(fetch(number) ?: return null, number)) return null
    }
    if (totalResults != results.size) return null
    return results
}

class ActorLookupFailure(message: String) : IOException(message)

internal data class CreditCandidate(val id: Int, val name: String, val roles: List<String>)

/** The caller supplies only name matches from a single, exact title. */
internal fun selectCreditPerson(candidates: List<CreditCandidate>, role: String): Int? {
    fun key(value: String) = value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
    val valid = candidates.filter { it.id > 0 }
    val wanted = key(role)
    val roleMatches = if (wanted.isEmpty()) emptyList() else valid.filter { candidate ->
        candidate.roles.any { key(it) == wanted }
    }
    return roleMatches.ifEmpty { valid }.map { it.id }.distinct().singleOrNull()
}

/** Small disposable memory cache; never stores provider URLs, credentials or negative matches. */
internal class ActorTimedCache<K, V>(
    private val maxEntries: Int,
    private val maxBytes: Long,
    private val weight: (V) -> Long,
) {
    private data class Entry<V>(val value: V, val bytes: Long, val created: Long)
    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    private var bytes = 0L

    @Synchronized fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (System.nanoTime() - entry.created >= 900_000_000_000L) {
            entries.remove(key)
            bytes -= entry.bytes
            return null
        }
        return entry.value
    }

    @Synchronized fun put(key: K, value: V) {
        val size = weight(value)
        if (size <= 0 || size > maxBytes) return
        entries.remove(key)?.let { bytes -= it.bytes }
        entries[key] = Entry(value, size, System.nanoTime())
        bytes += size
        while (entries.size > maxEntries || bytes > maxBytes) {
            val iterator = entries.entries.iterator()
            bytes -= iterator.next().value.bytes
            iterator.remove()
        }
    }
}
