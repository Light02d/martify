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

import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.db.Database
import org.spotube.spotube.core.db.DatabaseKeys
import org.spotube.spotube.core.di.injectLogger
import kotlin.time.Clock

/** What the DJ remembers about one streaming track. Everything stays on this device. */
@Serializable
data class DjTrackStats(
    val track: MetadataTrack,
    val plays: Int = 0,
    val skips: Int = 0,
    val firstPlayedAtMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L
) {
    /** Positive for tracks the listener keeps finishing, negative for ones they keep skipping. */
    val affinity: Double get() = plays - skips * 1.5
}

@Serializable
data class DjHistory(val tracks: List<DjTrackStats> = emptyList()) {
    fun byId(): Map<String, DjTrackStats> = tracks.associateBy { it.track.id }
}

/**
 * Records which streaming tracks are finished and which are skipped, so the DJ can build lineups
 * from real taste ("your favourites", "a throwback you haven't heard in months") and steer away
 * from what gets skipped. Counting mirrors [org.spotube.spotube.core.scrobble.ScrobbleManager]:
 * only time spent actually playing counts, and forward seeks never credit unheard audio.
 */
class DjHistoryRepository(
    private val database: Database,
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : KoinComponent {
    private val logger by injectLogger<DjHistoryRepository>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val writeLock = Mutex()

    val history: StateFlow<DjHistory> = database.djHistoryDataStore.data.map { prefs ->
        prefs[DatabaseKeys.DJ_HISTORY_KEY]?.let {
            runCatching { json.decodeFromString<DjHistory>(it) }.getOrElse { e ->
                logger.w(e) { "DJ history unreadable, starting fresh" }
                DjHistory()
            }
        } ?: DjHistory()
    }.stateIn(scope, SharingStarted.Eagerly, DjHistory())

    private var activeTrack: MetadataTrack? = null
    private var listenedMs = 0L
    private var lastPositionMs: Long? = null

    init {
        scope.launch {
            combine(
                audioPlayerQueue.currentQueueEntryFlow,
                audioPlayer.playerStateFlow,
                audioPlayer.positionFlow
            ) { entry, state, position -> Triple(entry, state, position.inWholeMilliseconds) }
                .collect { (entry, state, positionMs) -> onSnapshot(entry, state, positionMs) }
        }
    }

    private fun onSnapshot(entry: QueueEntry?, state: PlayerState, positionMs: Long) {
        val track = (entry as? QueueEntry.StreamingTrack)?.track
        if (track?.id != activeTrack?.id) {
            activeTrack?.let { finished -> settle(finished, listenedMs) }
            activeTrack = track
            listenedMs = 0L
            lastPositionMs = positionMs
            return
        }
        val previous = lastPositionMs
        lastPositionMs = positionMs
        if (state != PlayerState.PLAYING || previous == null) return
        val delta = positionMs - previous
        if (delta in 1..MAX_COUNTED_DELTA_MS) listenedMs += delta
    }

    /** A track counts as played after half of it (or four minutes); leaving it early is a skip. */
    private fun settle(track: MetadataTrack, listened: Long) {
        val playThreshold = minOf(track.durationMs / 2, 4 * 60_000L).coerceAtLeast(MIN_LISTEN_MS)
        val outcome = when {
            listened >= playThreshold -> Outcome.PLAYED
            listened in 1 until SKIP_WINDOW_MS -> Outcome.SKIPPED
            else -> return // Paused, scrubbed or barely started: no signal either way.
        }
        scope.launch { record(track, outcome) }
    }

    private suspend fun record(track: MetadataTrack, outcome: Outcome) {
        try {
            writeLock.withLock {
                val now = Clock.System.now().toEpochMilliseconds()
                val current = history.value.tracks.toMutableList()
                val index = current.indexOfFirst { it.track.id == track.id }
                val existing = current.getOrNull(index) ?: DjTrackStats(track = track.compact(), firstPlayedAtMs = now)
                val updated = when (outcome) {
                    Outcome.PLAYED -> existing.copy(track = track.compact(), plays = existing.plays + 1, lastPlayedAtMs = now)
                    Outcome.SKIPPED -> existing.copy(skips = existing.skips + 1)
                }
                if (index >= 0) current[index] = updated else current += updated
                // Keep the store small: drop the least-loved, longest-unheard entries first.
                val trimmed = if (current.size <= MAX_TRACKS) current else current
                    .sortedWith(compareByDescending<DjTrackStats> { it.affinity }.thenByDescending { it.lastPlayedAtMs })
                    .take(MAX_TRACKS)
                database.djHistoryDataStore.edit { prefs ->
                    prefs[DatabaseKeys.DJ_HISTORY_KEY] = json.encodeToString(DjHistory(trimmed))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "Couldn't save DJ history for \"${track.title}\"" }
        }
    }

    suspend fun clear() {
        writeLock.withLock {
            database.djHistoryDataStore.edit { it.remove(DatabaseKeys.DJ_HISTORY_KEY) }
        }
    }

    suspend fun snapshot(): DjHistory = history.first()

    /** Only the largest artwork is worth keeping; plugins often send four sizes per track. */
    private fun MetadataTrack.compact(): MetadataTrack = copy(
        thumbnails = thumbnails?.maxByOrNull { it.width * it.height }?.let(::listOf),
        album = album?.let { a -> a.copy(thumbnails = a.thumbnails.maxByOrNull { it.width * it.height }?.let(::listOf) ?: emptyList()) }
    )

    private enum class Outcome { PLAYED, SKIPPED }

    private companion object {
        const val MAX_TRACKS = 400
        const val MAX_COUNTED_DELTA_MS = 2_000L
        const val MIN_LISTEN_MS = 30_000L
        const val SKIP_WINDOW_MS = 30_000L
    }
}
