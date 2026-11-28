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
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.common.PaginationStrategy
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.zipline.PluginServiceScope
import org.spotube.spotube.modules.blacklist.BlacklistRepository
import org.spotube.spotube.modules.plugin.PluginManager
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Picks the music. Every set is a handful of tracks with one reason behind it (favourites,
 * throwbacks, fresh finds, an artist spotlight, a request), so the DJ always has something true
 * to say about what's next. Sources, in order of trust: the on-device [DjHistoryRepository],
 * the listener's saved tracks, then the metadata plugin's recommendations and search.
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

    fun resetSession() {
        played.clear()
    }

    fun markPlayed(ids: Collection<String>) {
        played += ids
    }

    /** The opening set: a few favourites mixed with fresh finds seeded by them. */
    suspend fun warmUp(): DjSet? {
        val favorites = favorites(limit = 3)
        val fresh = recommendations(seeds = favorites.ifEmpty { librarySample(5) }, limit = SET_SIZE)
        val tracks = interleave(favorites, fresh).ifEmpty { librarySample(SET_SIZE) }
        return assembleSet(DjSetKind.WARM_UP, "Warming up", tracks)
    }

    /**
     * The next set after [previous], rotating through the kinds so the session keeps moving.
     * [avoid] lets "switch it up" skip the kind that's playing now.
     */
    suspend fun next(previous: DjSetKind?, avoid: DjSetKind? = null): DjSet? {
        val rotation = ROTATION.filter { it != avoid && it != previous }.shuffled(Random)
        for (kind in rotation) {
            val set = when (kind) {
                DjSetKind.HEAVY_ROTATION -> assembleSet(kind, "Heavy rotation", favorites(SET_SIZE))
                DjSetKind.THROWBACK -> assembleSet(kind, "Throwbacks", throwbacks(SET_SIZE))
                DjSetKind.FRESH_FINDS -> assembleSet(
                    kind, "Fresh finds",
                    recommendations(seeds = favorites(5).ifEmpty { librarySample(5) }, limit = SET_SIZE)
                )
                DjSetKind.ARTIST_SPOTLIGHT -> artistSpotlight()
                DjSetKind.FROM_YOUR_LIBRARY -> assembleSet(kind, "From your library", librarySample(SET_SIZE))
                else -> null
            }
            if (set != null) return set
        }
        // Nothing personal to go on yet (new install, no saved tracks): fall back to whatever's popular.
        return assembleSet(DjSetKind.FRESH_FINDS, "Fresh finds", search("top hits", SET_SIZE))
            ?: warmUp()
    }

    /** A set that follows a listener's request. Returns null when nothing matched. */
    suspend fun forRequest(request: DjRequest): DjSet? {
        if (request.reset) return next(previous = null)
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
                val known = history.map { it.track.id }.toSet()
                recommendations(seeds, SET_SIZE * 2).filter { it.id !in known }
            }
            DjFamiliarity.ANY -> interleave(fromHistory.take(2), searched)
        }

        // Pad a thin result with recommendations seeded by what we found, staying on theme.
        val padded = if (pool.distinctBy { it.id }.size >= SET_SIZE) pool
        else pool + recommendations(seeds = pool.take(5), limit = SET_SIZE)

        return assembleSet(DjSetKind.REQUEST, request.label, padded, request = request)
    }

    private suspend fun artistSpotlight(): DjSet? {
        val history = historyRepository.snapshot().tracks.filter { it.affinity > 0 }
        val topArtist = history
            .flatMap { stats -> stats.track.artists.map { it to stats.affinity } }
            .groupBy({ it.first.id }, { it })
            .maxByOrNull { (_, entries) -> entries.sumOf { it.second } + Random.nextDouble(0.0, 2.0) }
            ?.value?.firstOrNull()?.first
            ?: return null
        val top = withPlugin { metadataArtistAPI.getArtistTop10Tracks(topArtist.id) }.orEmpty()
        if (top.isEmpty()) return null
        return assembleSet(DjSetKind.ARTIST_SPOTLIGHT, "Spotlight: ${topArtist.name}", top.shuffled(Random), spotlightArtist = topArtist.name)
    }

    private suspend fun favorites(limit: Int): List<MetadataTrack> =
        historyRepository.snapshot().tracks
            .filter { it.plays >= 2 && it.affinity > 0 }
            .sortedByDescending { it.affinity + Random.nextDouble(0.0, 1.5) }
            .map { it.track }
            .take(limit * 2)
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

    private suspend fun assembleSet(
        kind: DjSetKind,
        title: String,
        candidates: List<MetadataTrack>,
        spotlightArtist: String? = null,
        request: DjRequest? = null,
    ): DjSet? {
        val blockedTracks = blacklistRepository.blacklistedTracks.first().map { it.id }.toSet()
        val blockedArtists = blacklistRepository.blacklistedArtists.first().map { it.id }.toSet()
        val skippedALot = historyRepository.snapshot().tracks
            .filter { it.skips >= 2 && it.affinity < 0 }.map { it.track.id }.toSet()

        val tracks = candidates
            .distinctBy { it.id }
            .filterNot { it.id in played || it.id in blockedTracks || it.id in skippedALot }
            .filterNot { track -> track.artists.any { it.id in blockedArtists } }
            .let(::spreadArtists)
            .take(SET_SIZE)
        if (tracks.size < MIN_SET_SIZE) return null

        played += tracks.map { it.id }
        return DjSet(
            id = nextSetId++,
            kind = kind,
            title = title,
            tracks = tracks,
            spotlightArtist = spotlightArtist,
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

    private companion object {
        const val SET_SIZE = 6
        const val MIN_SET_SIZE = 2
        const val THROWBACK_AGE_MS = 60L * 24 * 60 * 60 * 1000 // About two months.

        val ROTATION = listOf(
            DjSetKind.HEAVY_ROTATION,
            DjSetKind.FRESH_FINDS,
            DjSetKind.THROWBACK,
            DjSetKind.ARTIST_SPOTLIGHT,
            DjSetKind.FROM_YOUR_LIBRARY,
            DjSetKind.FRESH_FINDS,
        )
    }
}

/** Whether [track] fits the era a request asked for, judged by its album's release date. */
internal fun DjRequest.matchesYear(track: MetadataTrack): Boolean {
    val from = yearFrom ?: return true
    val to = yearTo ?: from
    val year = track.album?.releaseDate?.take(4)?.toIntOrNull() ?: return false
    return year in from..to
}

/** Whether a track from history fits a request, using what we know offline: artist, era, genre. */
internal fun DjRequest.matches(track: MetadataTrack): Boolean {
    val artistOk = artist?.let { wanted -> track.artists.any { it.name.equals(wanted, ignoreCase = true) } } ?: true
    val genreOk = genre?.let { wanted -> track.album?.genres?.any { it.contains(wanted, ignoreCase = true) } == true } ?: true
    val anyConstraint = artist != null || genre != null || yearFrom != null
    return anyConstraint && artistOk && genreOk && matchesYear(track)
}
