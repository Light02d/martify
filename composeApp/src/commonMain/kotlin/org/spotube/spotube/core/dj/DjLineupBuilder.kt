/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.core.dj

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.artist.MetadataArtist
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.zipline.PluginServiceScope
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.plugin.PluginManager
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.dj_title_afternoon
import spotube.composeapp.generated.resources.dj_title_because
import spotube.composeapp.generated.resources.dj_title_decade
import spotube.composeapp.generated.resources.dj_title_evening
import spotube.composeapp.generated.resources.dj_title_fresh
import spotube.composeapp.generated.resources.dj_title_genre
import spotube.composeapp.generated.resources.dj_title_heavy
import spotube.composeapp.generated.resources.dj_title_late_night
import spotube.composeapp.generated.resources.dj_title_library
import spotube.composeapp.generated.resources.dj_title_more_like
import spotube.composeapp.generated.resources.dj_title_morning
import spotube.composeapp.generated.resources.dj_title_new_releases
import spotube.composeapp.generated.resources.dj_title_night_out
import spotube.composeapp.generated.resources.dj_title_spotlight
import spotube.composeapp.generated.resources.dj_title_throwback
import spotube.composeapp.generated.resources.dj_title_top_hits
import spotube.composeapp.generated.resources.dj_title_warmup
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Picks the music. Every set is a handful of tracks with one reason behind it, so the DJ always has
 * something true to say about what's next. Sources, in order of trust: the on-device
 * [DjHistoryRepository], the listener's saved tracks, then the metadata plugin (recommendations,
 * related artists, new albums, search). Every plugin call may fail or be unsupported; a failure
 * only means "no tracks from that source" and the builder moves on.
 */
class DjLineupBuilder(
    private val pluginManager: PluginManager,
    private val historyRepository: DjHistoryRepository,
    private val blacklistRepository: BlacklistRepository,
) : KoinComponent {
    private val logger by injectLogger<DjLineupBuilder>()
    private var nextSetId = 1L

    /** Track ids already used this session, so the DJ never repeats itself within a session. */
    private val played = LinkedHashSet<String>()

    /** Artists the listener skipped quickly this session; left out until the session ends. */
    private val avoidedArtists = LinkedHashSet<String>()

    /** The last few set kinds, so the rotation keeps moving. */
    private val recentKinds = ArrayDeque<DjSetKind>()

    /** New releases are a few plugin calls per artist; work them out once per session. */
    private var newReleaseCache: List<MetadataTrack>? = null

    fun resetSession() {
        played.clear()
        avoidedArtists.clear()
        recentKinds.clear()
        newReleaseCache = null
    }

    fun avoidArtists(ids: Collection<String>) {
        avoidedArtists += ids
    }

    /** The opening set: a few favourites mixed with fresh finds seeded by them. */
    suspend fun warmUp(): DjSet? {
        val favorites = favorites(limit = 3)
        val fresh = recommendations(seeds = favorites.ifEmpty { librarySample(5) }, limit = SET_SIZE)
        val tracks = interleave(favorites, fresh).ifEmpty { librarySample(SET_SIZE) }
        return assembleSet(DjSetKind.WARM_UP, getString(Res.string.dj_title_warmup), tracks)
    }

    /**
     * The next set, chosen by weighted chance among the kinds that weren't played in the last two
     * sets. [avoid] lets "switch it up" skip the kind that's playing now.
     */
    suspend fun next(previous: DjSetKind?, avoid: DjSetKind? = null): DjSet? {
        val blocked = recentKinds.takeLast(2).toSet() + listOfNotNull(previous, avoid)
        val order = weightedOrder(KIND_WEIGHTS.filterKeys { it !in blocked })
        for (kind in order) {
            val set = runCatching { build(kind) }
                .onFailure { if (it is CancellationException) throw it else logger.w(it) { "DJ couldn't build $kind" } }
                .getOrNull()
            if (set != null) return set
        }
        // Nothing personal to go on yet (new install, no saved tracks): fall back to what's popular.
        return assembleSet(DjSetKind.FRESH_FINDS, getString(Res.string.dj_title_top_hits), search("top hits", SET_SIZE * 2))
            ?: warmUp()
    }

    private suspend fun build(kind: DjSetKind): DjSet? = when (kind) {
        DjSetKind.HEAVY_ROTATION -> assembleSet(kind, getString(Res.string.dj_title_heavy), favorites(SET_SIZE))
        DjSetKind.THROWBACK -> assembleSet(kind, getString(Res.string.dj_title_throwback), throwbacks(SET_SIZE))
        DjSetKind.FRESH_FINDS -> assembleSet(
            kind, getString(Res.string.dj_title_fresh),
            recommendations(seeds = favorites(5).ifEmpty { librarySample(5) }, limit = SET_SIZE * 2).filterNot { it.id in knownTrackIds() }
        )
        DjSetKind.ARTIST_SPOTLIGHT -> artistSpotlight()
        DjSetKind.FROM_YOUR_LIBRARY -> assembleSet(kind, getString(Res.string.dj_title_library), librarySample(SET_SIZE))
        DjSetKind.NEW_RELEASES -> assembleSet(kind, getString(Res.string.dj_title_new_releases), newReleases().shuffled(Random))
        DjSetKind.BECAUSE_YOU_LIKE -> becauseYouLike()
        DjSetKind.GENRE_DIVE -> genreDive()
        DjSetKind.DECADE_REWIND -> decadeRewind()
        DjSetKind.TIME_OF_DAY -> timeOfDay()
        DjSetKind.WARM_UP, DjSetKind.REQUEST -> null
    }

    /** A set that follows a listener's request. Returns null when nothing matched. */
    suspend fun forRequest(request: DjRequest, currentTrack: MetadataTrack?): DjSet? {
        if (request.reset) return next(previous = null)
        if (request.moreLikeCurrent) {
            val seed = currentTrack ?: return next(previous = null)
            val sameArtist = historyRepository.snapshot().tracks
                .filter { stats -> stats.track.artists.any { a -> seed.artists.any { it.id == a.id } } }
                .map { it.track }
            val pool = recommendations(seeds = listOf(seed) + sameArtist.take(2), limit = SET_SIZE * 2)
            return assembleSet(DjSetKind.REQUEST, getString(Res.string.dj_title_more_like, seed.title), pool, subject = seed.title, request = request)
        }
        val history = historyRepository.snapshot().tracks

        val fromHistory = history.filter { stats -> request.matches(stats.track) }
            .sortedByDescending { it.affinity }
            .map { it.track }

        val searched = request.searchQueries.flatMap { search(it, 10) }
            .filter { track -> request.yearFrom == null || request.matchesYear(track) || request.artist != null }

        val pool: List<MetadataTrack> = when (request.familiarity) {
            DjFamiliarity.FAVORITES -> fromHistory.ifEmpty { favorites(SET_SIZE) } + searched
            DjFamiliarity.THROWBACK -> (if (request.searchQueries.isEmpty()) throwbacks(SET_SIZE) else emptyList()) + fromHistory + searched
            DjFamiliarity.DISCOVER -> {
                val seeds = (searched.take(3) + favorites(2)).ifEmpty { librarySample(5) }
                recommendations(seeds, SET_SIZE * 2).filter { it.id !in knownTrackIds() }
            }
            DjFamiliarity.ANY -> interleave(fromHistory.take(2), searched)
        }

        // Pad a thin result with recommendations seeded by what we found, staying on theme.
        val padded = if (pool.distinctBy { it.id }.size >= SET_SIZE) pool
        else pool + recommendations(seeds = pool.take(5), limit = SET_SIZE)

        return assembleSet(DjSetKind.REQUEST, request.label, padded, subject = request.label, request = request)
    }

    /** The artist the listener has played most in the last week, for the DJ's opening line. */
    suspend fun topArtistThisWeek(): String? {
        val since = Clock.System.now().toEpochMilliseconds() - WEEK_MS
        return historyRepository.snapshot().tracks
            .filter { it.lastPlayedAtMs >= since && it.plays > 0 }
            .mapNotNull { stats -> stats.track.artists.firstOrNull()?.let { it.name to stats.plays } }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.sum() }
            .filterValues { it >= 3 }
            .maxByOrNull { it.value }
            ?.key
    }

    // region Set kinds

    private suspend fun artistSpotlight(): DjSet? {
        val artist = weightedPick(topArtists(5)) ?: return null
        val top = withPlugin { metadataArtistAPI.getArtistTop10Tracks(artist.id) }.orEmpty()
        return assembleSet(
            DjSetKind.ARTIST_SPOTLIGHT, getString(Res.string.dj_title_spotlight, artist.name), top.shuffled(Random),
            subject = artist.name, allowRepeatArtist = true,
        )
    }

    /** Related artists of a favourite, skipping anyone already in the listener's history. */
    private suspend fun becauseYouLike(): DjSet? {
        val seed = weightedPick(topArtists(6)) ?: return null
        val known = historyRepository.snapshot().tracks.flatMap { s -> s.track.artists.map { it.id } }.toSet()
        val related = withPlugin { metadataArtistAPI.relatedArtists(seed.id, PaginationStrategy.Offset(0, 15)).items }.orEmpty()
            .filter { it.id !in known && it.id !in avoidedArtists }
            .shuffled(Random)
            .take(4)
        val tracks = if (related.isNotEmpty()) {
            related.flatMap { a -> withPlugin { metadataArtistAPI.getArtistTop10Tracks(a.id) }.orEmpty().take(2) }
        } else {
            // No related-artist support in this plugin: recommendations seeded by the artist, new artists only.
            val seeds = historyRepository.snapshot().tracks.filter { s -> s.track.artists.any { it.id == seed.id } }.map { it.track }
            recommendations(seeds.take(5), SET_SIZE * 2).filter { t -> t.artists.none { it.id in known } }
        }
        return assembleSet(DjSetKind.BECAUSE_YOU_LIKE, getString(Res.string.dj_title_because, seed.name), tracks, subject = seed.name)
    }

    /** Albums and singles from the last [NEW_RELEASE_WINDOW_DAYS] days by the listener's top artists. */
    private suspend fun newReleases(): List<MetadataTrack> {
        newReleaseCache?.let { cached -> return cached.filterNot { it.id in played } }
        val tracks = mutableListOf<MetadataTrack>()
        for (artist in topArtists(6).map { it.first }) {
            val albums = withPlugin { metadataArtistAPI.getArtistAlbums(artist.id, PaginationStrategy.Offset(0, 20)).items }.orEmpty()
            val recent = albums
                .filter { (daysSinceRelease(it.releaseDate) ?: Long.MAX_VALUE) in 0..NEW_RELEASE_WINDOW_DAYS }
                .sortedBy { daysSinceRelease(it.releaseDate) }
                .take(2)
            for (album in recent) {
                val albumTracks = withPlugin { metadataAlbumAPI.getAlbumTracks(album.id, PaginationStrategy.Offset(0, 4)).items }.orEmpty()
                // Album track listings often leave out the album itself; the DJ needs it for the release date.
                tracks += albumTracks.take(2).map { if (it.album == null) it.copy(album = album) else it }
            }
        }
        newReleaseCache = tracks
        return tracks
    }

    /** One genre the listener loves (from album genres in their history), explored further. */
    private suspend fun genreDive(): DjSet? {
        val history = historyRepository.snapshot().tracks.filter { it.affinity > 0 }
        val genres = history
            .flatMap { stats -> stats.track.album?.genres.orEmpty().map { it.lowercase().trim() to stats.affinity } }
            .filter { it.first.isNotBlank() }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.sum() }
        val genre = weightedPick(genres.entries.map { it.key to it.value }.sortedByDescending { it.second }.take(5)) ?: return null
        val inGenre = history.filter { s -> s.track.album?.genres.orEmpty().any { it.equals(genre, ignoreCase = true) } }.map { it.track }
        val pool = interleave(search(genre, 12), recommendations(inGenre.take(5), SET_SIZE)).filterNot { it.id in knownTrackIds() }
        return assembleSet(DjSetKind.GENRE_DIVE, getString(Res.string.dj_title_genre, genre), pool, subject = genre)
    }

    /** The past decade most of the listener's loved tracks come from. */
    private suspend fun decadeRewind(): DjSet? {
        val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        val currentDecade = now.year / 10 * 10
        val byDecade = historyRepository.snapshot().tracks
            .filter { it.affinity > 0 }
            .mapNotNull { stats -> releaseYear(stats.track)?.let { it / 10 * 10 to stats } }
            .filter { it.first < currentDecade }
            .groupBy({ it.first }, { it.second })
            .filterValues { it.size >= 2 }
        val decade = weightedPick(byDecade.map { (d, list) -> d to list.sumOf { it.affinity } }) ?: return null
        val label = "${decade}s"
        val loved = byDecade[decade].orEmpty().sortedByDescending { it.affinity }.map { it.track }.take(3)
        val request = DjRequest(raw = label, yearFrom = decade, yearTo = decade + 9)
        val searched = search("$label hits", 15).filter { request.matchesYear(it) }
        return assembleSet(
            DjSetKind.DECADE_REWIND, getString(Res.string.dj_title_decade, label), interleave(loved, searched), subject = label,
        )
    }

    /** Music for the hour: easy mornings, an afternoon lift, wind-downs, late nights, weekend nights out. */
    private suspend fun timeOfDay(): DjSet? {
        val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        val hour = now.hour
        val weekendNight = (now.dayOfWeek == DayOfWeek.FRIDAY || now.dayOfWeek == DayOfWeek.SATURDAY) && hour in 20..23 ||
            (now.dayOfWeek == DayOfWeek.SATURDAY || now.dayOfWeek == DayOfWeek.SUNDAY) && hour in 0..2
        val (title, queries) = when {
            weekendNight -> getString(Res.string.dj_title_night_out) to listOf("party hits", "dance")
            hour in 5..10 -> getString(Res.string.dj_title_morning) to listOf("morning acoustic", "chill morning")
            hour in 11..16 -> getString(Res.string.dj_title_afternoon) to listOf("feel good", "upbeat")
            hour in 17..21 -> getString(Res.string.dj_title_evening) to listOf("evening chill", "chill vibes")
            else -> getString(Res.string.dj_title_late_night) to listOf("late night", "chill night")
        }
        // Lean the mood toward the listener's own taste when we know a genre they love.
        val genre = historyRepository.snapshot().tracks
            .flatMap { s -> s.track.album?.genres.orEmpty() }
            .groupingBy { it.lowercase() }.eachCount()
            .maxByOrNull { it.value }?.key
        val searches = (listOfNotNull(genre?.let { "${queries.first()} $it" }) + queries).take(2)
        val pool = interleave(search(searches[0], 12), searches.getOrNull(1)?.let { search(it, 12) }.orEmpty())
        return assembleSet(DjSetKind.TIME_OF_DAY, title, pool, subject = title)
    }

    // endregion

    // region Sources

    private suspend fun favorites(limit: Int): List<MetadataTrack> =
        historyRepository.snapshot().tracks
            .filter { it.plays >= 2 && it.affinity > 0 }
            .sortedByDescending { it.affinity + Random.nextDouble(0.0, 1.5) }
            .map { it.track }
            .filterNot { it.id in played }
            .take(limit)

    /** Loved tracks (played 3+ times) last heard more than [THROWBACK_AGE_MS] ago. */
    private suspend fun throwbacks(limit: Int): List<MetadataTrack> {
        val now = Clock.System.now().toEpochMilliseconds()
        return historyRepository.snapshot().tracks
            .filter { it.plays >= 3 && it.affinity > 0 && now - it.lastPlayedAtMs > THROWBACK_AGE_MS }
            .sortedBy { it.lastPlayedAtMs }
            .map { it.track }
            .filterNot { it.id in played }
            .take(limit)
    }

    private suspend fun librarySample(limit: Int): List<MetadataTrack> {
        val saved = withPlugin {
            metadataTrackAPI.savedTracks(PaginationStrategy.Offset(0, 50)).items
        }.orEmpty()
        return saved.filterNot { it.id in played }.shuffled(Random).take(limit)
    }

    private suspend fun recommendations(seeds: List<MetadataTrack>, limit: Int): List<MetadataTrack> {
        val seedIds = seeds.map { it.id }.distinct().take(5)
        if (seedIds.isEmpty()) return emptyList()
        return withPlugin { metadataTrackAPI.recommendationsBasedOnTracks(seedIds, limit) }.orEmpty()
    }

    private suspend fun search(query: String, limit: Int): List<MetadataTrack> =
        withPlugin {
            metadataSearchAPI.searchTracks(query, PaginationStrategy.Offset(0, limit)).items.map { it.data }
        }.orEmpty()

    /** Artists ranked by summed affinity across the history (only ones the listener likes). */
    private suspend fun topArtists(limit: Int): List<Pair<MetadataArtist.Basic, Double>> =
        historyRepository.snapshot().tracks
            .filter { it.affinity > 0 }
            .flatMap { stats -> stats.track.artists.map { it to stats.affinity } }
            .filter { it.first.id !in avoidedArtists }
            .groupBy({ it.first.id }, { it })
            .map { (_, entries) -> entries.first().first to entries.sumOf { it.second } }
            .sortedByDescending { it.second }
            .take(limit)

    private suspend fun knownTrackIds(): Set<String> = historyRepository.snapshot().tracks.map { it.track.id }.toSet()

    // endregion

    private suspend fun assembleSet(
        kind: DjSetKind,
        title: String,
        candidates: List<MetadataTrack>,
        subject: String? = null,
        request: DjRequest? = null,
        allowRepeatArtist: Boolean = false,
    ): DjSet? {
        val blockedTracks = blacklistRepository.blacklistedTracks.first().map { it.id }.toSet()
        val blockedArtists = blacklistRepository.blacklistedArtists.first().map { it.id }.toSet() + avoidedArtists
        val skippedALot = historyRepository.snapshot().tracks
            .filter { it.skips >= 2 && it.affinity < 0 }.map { it.track.id }.toSet()

        val size = Random.nextInt(SET_SIZE - 1, SET_SIZE + 2)
        val tracks = candidates
            .distinctBy { it.id }
            .filterNot { it.id in played || it.id in blockedTracks || it.id in skippedALot }
            .filterNot { track -> track.artists.any { it.id in blockedArtists } }
            .let { if (allowRepeatArtist) it else spreadArtists(it) }
            .take(size)
        if (tracks.size < MIN_SET_SIZE) return null

        played += tracks.map { it.id }
        recentKinds.addLast(kind)
        while (recentKinds.size > 4) recentKinds.removeFirst()
        return DjSet(
            id = nextSetId++,
            kind = kind,
            title = title,
            tracks = tracks,
            subject = subject,
            request = request,
        )
    }

    /** Avoids two tracks by the same artist back to back, like a person would. */
    private fun spreadArtists(tracks: List<MetadataTrack>): List<MetadataTrack> {
        val remaining = tracks.toMutableList()
        val result = mutableListOf<MetadataTrack>()
        while (remaining.isNotEmpty()) {
            val lastArtist = result.lastOrNull()?.artists?.firstOrNull()?.id
            val pick = remaining.firstOrNull { it.artists.firstOrNull()?.id != lastArtist } ?: remaining.first()
            remaining.remove(pick)
            result += pick
        }
        return result
    }

    private fun <T> interleave(a: List<T>, b: List<T>): List<T> = buildList {
        val max = maxOf(a.size, b.size)
        for (i in 0 until max) {
            b.getOrNull(i)?.let(::add)
            a.getOrNull(i)?.let(::add)
        }
    }

    /**
     * Runs [block] against the selected metadata plugin. Plugins differ in what they support
     * (not every one has recommendations or saved tracks), so a failure just means "no tracks
     * from this source" and the builder moves on to the next one.
     */
    private suspend fun <T> withPlugin(block: suspend PluginServiceScope.() -> T): T? {
        val plugin = pluginManager.selectedMetadataPlugin.value ?: return null
        return try {
            pluginManager.withScope { plugin.use(block) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "DJ source unavailable from ${plugin.pluginId}" }
            null
        }
    }

    companion object {
        private const val SET_SIZE = 6
        private const val MIN_SET_SIZE = 2
        private const val THROWBACK_AGE_MS = 60L * 24 * 60 * 60 * 1000 // About two months.
        private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
        private const val NEW_RELEASE_WINDOW_DAYS = 60L

        /** How often each kind comes up; discovery-heavy kinds are a bit more likely. */
        private val KIND_WEIGHTS = mapOf(
            DjSetKind.HEAVY_ROTATION to 3.0,
            DjSetKind.FRESH_FINDS to 3.0,
            DjSetKind.BECAUSE_YOU_LIKE to 3.0,
            DjSetKind.NEW_RELEASES to 2.5,
            DjSetKind.THROWBACK to 2.0,
            DjSetKind.ARTIST_SPOTLIGHT to 2.0,
            DjSetKind.TIME_OF_DAY to 2.0,
            DjSetKind.GENRE_DIVE to 1.5,
            DjSetKind.DECADE_REWIND to 1.5,
            DjSetKind.FROM_YOUR_LIBRARY to 1.0,
        )
    }
}

/** Orders [weights]' keys randomly, heavier ones more likely first (Efraimidis–Spirakis). */
internal fun <K> weightedOrder(weights: Map<K, Double>, random: Random = Random): List<K> =
    weights.filterValues { it > 0 }
        .map { (key, weight) -> key to random.nextDouble().pow(1.0 / weight) }
        .sortedByDescending { it.second }
        .map { it.first }

/** Picks one key at random in proportion to its (positive) weight; null when there is nothing to pick. */
internal fun <K> weightedPick(entries: List<Pair<K, Double>>, random: Random = Random): K? =
    weightedOrder(entries.toMap(), random).firstOrNull()

/** Days since a `YYYY-MM-DD` release date, or null when the date is missing or only a year/month. */
internal fun daysSinceRelease(releaseDate: String?): Long? {
    val date = releaseDate?.takeIf { it.length >= 10 }?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() } ?: return null
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    return today.toEpochDays().toLong() - date.toEpochDays().toLong()
}

internal fun releaseYear(track: MetadataTrack): Int? = track.album?.releaseDate?.take(4)?.toIntOrNull()

/** Whether [track] fits the era a request asked for, judged by its album's release date. */
internal fun DjRequest.matchesYear(track: MetadataTrack): Boolean {
    val from = yearFrom ?: return true
    val to = yearTo ?: from
    val year = releaseYear(track) ?: return false
    return year in from..to
}

/** Whether a track from history fits a request, using what we know offline: artist, era, genre. */
internal fun DjRequest.matches(track: MetadataTrack): Boolean {
    val artistOk = artist?.let { wanted -> track.artists.any { it.name.equals(wanted, ignoreCase = true) } } ?: true
    val genreOk = genre?.let { wanted -> track.album?.genres?.any { it.contains(wanted, ignoreCase = true) } == true } ?: true
    val anyConstraint = artist != null || genre != null || yearFrom != null
    return anyConstraint && artistOk && genreOk && matchesYear(track)
}
