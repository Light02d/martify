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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.core.component.KoinComponent
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.audioplayer.AudioPlayerInterface
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.PlayerState
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.modules.plugin.PluginProvider
import org.spotube.spotube.modules.settings.DjCommentaryLevel
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.settings.UserSettingsSource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.dj_error_no_plugin
import spotube.composeapp.generated.resources.dj_error_nothing
import spotube.composeapp.generated.resources.dj_notice_no_switch
import spotube.composeapp.generated.resources.dj_notice_request_miss
import kotlin.random.Random
import kotlin.time.Clock

/**
 * The DJ session: a personal, never-ending radio show built from the listener's own taste.
 *
 * - Plays in sets (favourites, throwbacks, fresh finds, new releases, related artists, genre and
 *   decade dives, time-of-day moods...), each with a spoken intro, and queues the next set before
 *   the current one runs out, writing its intro ahead of time.
 * - Teases the next set over the last song of the current one.
 * - Notices quick skips: two in a row and it switches sets; an artist skipped twice is left out
 *   for the rest of the session.
 * - "Switch it up" jumps straight to a different kind of set; typed or spoken requests steer it,
 *   including "more like this" for the song that's playing.
 * - Talks over the start of tracks with the music lowered, at the chosen commentary level.
 * - Steps aside as soon as the listener plays something else, leaving their music alone.
 *
 * Queue entries it adds are tagged [DJ_TAG] in [QueueEntry.addedBy], which is how it tells its
 * own tracks from anything the listener queued.
 */
class DjService(
    private val audioPlayer: AudioPlayerInterface,
    private val audioPlayerQueue: AudioPlayerQueue,
    private val pluginProvider: PluginProvider,
    private val settingsSource: UserSettingsSource,
    private val lineupBuilder: DjLineupBuilder,
    private val historyRepository: DjHistoryRepository,
    private val commentary: DjCommentary,
    private val llmClient: DjLlmClient,
    private val speechEngine: DjSpeechEngine,
    private val neuralVoice: DjNeuralVoiceEngine,
    private val voicePack: DjVoicePackManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : KoinComponent {
    private val logger by injectLogger<DjService>()

    private val _state = MutableStateFlow<DjSessionState>(DjSessionState.Idle)
    val state: StateFlow<DjSessionState> = _state.asStateFlow()

    /** Lock around every change to the session's sets, so a request can't race "switch it up". */
    private val sessionLock = Mutex()
    private var sets: List<DjSet> = emptyList()
    private val announcedSetIds = mutableSetOf<Long>()

    /** Set intros written ahead of time (while the previous song plays), by set id. */
    private val preparedIntros = mutableMapOf<Long, String>()
    private var tracksSinceLastTalk = 0
    private var watchJob: Job? = null
    private var positionJob: Job? = null
    private var speechJob: Job? = null
    private var preparingNext = false

    /** Set once a DJ track is current after a load; until then, the old queue's track may still show. */
    @kotlin.concurrent.Volatile private var sawDjTrack = false

    // Skip detection: how far the current track got, and the recent run of quick skips.
    @kotlin.concurrent.Volatile private var maxPositionMs = 0L
    private var previousTrack: MetadataTrack? = null
    private var quickSkipStreak = 0
    private val artistSkipStrikes = mutableMapOf<String, Int>()

    private val settings: UserSettings get() = settingsSource.userSettings.value
    val isLive: Boolean get() = _state.value is DjSessionState.Live

    fun start() {
        if (_state.value is DjSessionState.Starting) return
        scope.launch {
            val first = sessionLock.withLock {
                if (pluginProvider.selectedMetadataPlugin.value == null) {
                    _state.value = DjSessionState.Failed(getString(Res.string.dj_error_no_plugin))
                    return@launch
                }
                _state.value = DjSessionState.Starting()
                stopSpeech()
                resetSessionState()

                val opening = runCatching { lineupBuilder.warmUp() ?: lineupBuilder.next(previous = null) }
                    .onFailure { if (it is CancellationException) throw it else logger.e(it) { "DJ couldn't build a first set" } }
                    .getOrNull()
                if (opening == null) {
                    _state.value = DjSessionState.Failed(getString(Res.string.dj_error_nothing))
                    return@launch
                }
                sets = listOf(opening)
                announcedSetIds += opening.id
                audioPlayerQueue.setEndlessPlaybackSuppressed(true)
                sawDjTrack = false
                audioPlayerQueue.load(opening.toEntries(), autoPlay = false, startPosition = 0, collectionEntry = null)
                _state.value = DjSessionState.Live(currentSet = opening)
                watchPlayback()
                opening
            }
            // Say hello before the music starts, like a host opening the show.
            if (settings.djCommentary != DjCommentaryLevel.OFF) {
                val topArtist = runCatching { lineupBuilder.topArtistThisWeek() }.getOrNull()
                say(DjMoment.Hello(first, topArtist), duck = false)
            }
            audioPlayer.play()
        }
    }

    /** Ends the session. The music keeps playing; endless playback takes over again. */
    fun stop() {
        if (_state.value is DjSessionState.Idle) return
        val wasLive = isLive
        endSession()
        if (wasLive && settings.djCommentary != DjCommentaryLevel.OFF) {
            speechJob = scope.launch { speakLine(commentary.lineFor(DjMoment.Goodbye, settings), duck = true, addToTranscript = false) }
        }
    }

    fun dismissError() {
        if (_state.value is DjSessionState.Failed) _state.value = DjSessionState.Idle
    }

    fun clearNotice() {
        _state.update { s -> (s as? DjSessionState.Live)?.copy(notice = null) ?: s }
    }

    /** Jumps to a new set of a different kind, right now. Starts the DJ if it's off. */
    fun switchItUp() {
        val live = _state.value as? DjSessionState.Live ?: return start()
        scope.launch {
            setBusy(true)
            val set = runCatching { lineupBuilder.next(previous = live.currentSet.kind, avoid = live.currentSet.kind) }.getOrNull()
            if (set == null) {
                setBusy(false, notice = getString(Res.string.dj_notice_no_switch))
                return@launch
            }
            playNow(set) { first -> DjMoment.SetIntro(set, first, stats(first)) }
        }
    }

    /** Takes a typed or spoken request and builds a set for it. Starts the DJ if it's off. */
    fun request(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return switchItUp()
        scope.launch {
            // Read before starting: a fresh session replaces the queue, and "more like this" means the song playing now.
            val playingNow = currentTrack()
            if (!isLive) {
                start()
                withTimeoutOrNull(30_000) {
                    state.first { it is DjSessionState.Live || it is DjSessionState.Failed }
                }
                if (!isLive) return@launch
            }
            setBusy(true)
            val year = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).year
            val parsed = DjRequestParser.parse(trimmed, year)
            // "More like this" is unambiguous; only free-form requests go to the optional LLM.
            val request = if (!parsed.moreLikeCurrent && llmClient.isConfigured(settings)) {
                llmClient.interpretRequest(settings, trimmed, year) ?: parsed
            } else parsed
            logger.i { "DJ request \"$trimmed\" -> ${request.label}" }

            val set = runCatching { lineupBuilder.forRequest(request, playingNow) }
                .onFailure { if (it is CancellationException) throw it else logger.e(it) { "DJ request failed" } }
                .getOrNull()
            if (set == null) {
                setBusy(false, notice = getString(Res.string.dj_notice_request_miss, trimmed))
                if (settings.djCommentary != DjCommentaryLevel.OFF) say(DjMoment.RequestMiss(request), duck = true)
                return@launch
            }
            playNow(set) { first -> DjMoment.RequestAck(set, first, stats(first)) }
        }
    }

    private suspend fun playNow(set: DjSet, moment: (MetadataTrack) -> DjMoment) {
        sessionLock.withLock {
            sets = (sets + set).takeLast(MAX_REMEMBERED_SETS)
            announcedSetIds += set.id
            tracksSinceLastTalk = 0
            sawDjTrack = false
            audioPlayerQueue.load(set.toEntries(), autoPlay = true, startPosition = 0, collectionEntry = null)
            _state.update { s ->
                (s as? DjSessionState.Live)?.copy(currentSet = set, upcomingSet = null, busy = false, notice = null) ?: s
            }
        }
        if (settings.djCommentary != DjCommentaryLevel.OFF) say(moment(set.tracks.first()), duck = true)
    }

    /** Follows playback: reacts to skips, announces sets, drops in between tracks and keeps the queue topped up. */
    private fun watchPlayback() {
        watchJob?.cancel()
        positionJob?.cancel()
        positionJob = scope.launch {
            audioPlayer.positionFlow.collect { position ->
                val ms = position.inWholeMilliseconds
                if (ms > maxPositionMs) maxPositionMs = ms
            }
        }
        watchJob = scope.launch {
            var lastTrackId: String? = null
            audioPlayerQueue.currentQueueEntryFlow.collect { entry ->
                if (!isLive || entry == null) return@collect
                val track = (entry as? QueueEntry.StreamingTrack)?.track
                if (track == null || entry.addedBy != DJ_TAG) {
                    if (!sawDjTrack) return@collect
                    // The listener chose something else: the DJ bows out quietly.
                    logger.i { "DJ: playback left the DJ's lineup, ending session" }
                    endSession()
                    return@collect
                }
                val firstAfterLoad = !sawDjTrack
                sawDjTrack = true
                if (track.id == lastTrackId) return@collect
                lastTrackId = track.id
                onTrackStarted(track, firstAfterLoad)
            }
        }
    }

    private suspend fun onTrackStarted(track: MetadataTrack, firstAfterLoad: Boolean) {
        val listenedMs = maxPositionMs
        maxPositionMs = 0L
        val skipped = previousTrack
        previousTrack = track

        // A quick skip only counts when the listener moved on themselves, not when the DJ reloaded.
        if (!firstAfterLoad && skipped != null && listenedMs in 1 until QUICK_SKIP_MS && skipped.durationMs > QUICK_SKIP_MS * 2) {
            if (onQuickSkip(skipped)) return
        } else if (!firstAfterLoad) {
            quickSkipStreak = 0
        }

        val set = sets.lastOrNull { s -> s.tracks.any { it.id == track.id } } ?: return
        _state.update { s -> (s as? DjSessionState.Live)?.copy(currentSet = set, upcomingSet = s.upcomingSet?.takeIf { it.id != set.id }) ?: s }

        val isSetStart = set.tracks.first().id == track.id
        val isSetEnd = set.tracks.last().id == track.id
        val upcoming = (_state.value as? DjSessionState.Live)?.upcomingSet
        val level = settings.djCommentary
        when {
            isSetStart && set.id !in announcedSetIds -> {
                announcedSetIds += set.id
                tracksSinceLastTalk = 0
                if (level != DjCommentaryLevel.OFF) {
                    val prepared = preparedIntros.remove(set.id)
                    if (prepared != null) sayLine(prepared, duck = true) else say(DjMoment.SetIntro(set, track, stats(track)), duck = true)
                }
            }
            // Full commentary teases what's next over a set's last song...
            level == DjCommentaryLevel.FULL && isSetEnd && !isSetStart && upcoming != null && Random.nextFloat() < 0.7f -> {
                tracksSinceLastTalk = 0
                say(DjMoment.Tease(upcoming), duck = true)
            }
            // ...and drops in now and then, never on consecutive tracks.
            level == DjCommentaryLevel.FULL && !isSetStart && tracksSinceLastTalk >= 2 && Random.nextFloat() < 0.4f -> {
                tracksSinceLastTalk = 0
                say(DjMoment.Segue(set, track, stats(track)), duck = true)
            }
            else -> tracksSinceLastTalk++
        }
        topUpQueue()
    }

    /**
     * Counts a quick skip of [skipped]. Two in a row switch the set; an artist skipped twice is left
     * out for the rest of the session. Returns true when the DJ switched sets.
     */
    private suspend fun onQuickSkip(skipped: MetadataTrack): Boolean {
        quickSkipStreak++
        val struckOut = skipped.artists.map { it.id }.filter { id ->
            val strikes = (artistSkipStrikes[id] ?: 0) + 1
            artistSkipStrikes[id] = strikes
            strikes >= 2
        }
        if (struckOut.isNotEmpty()) lineupBuilder.avoidArtists(struckOut)
        if (quickSkipStreak < 2) return false

        quickSkipStreak = 0
        val currentKind = (_state.value as? DjSessionState.Live)?.currentSet?.kind
        val set = runCatching { lineupBuilder.next(previous = currentKind, avoid = currentKind) }.getOrNull() ?: return false
        logger.i { "DJ: two quick skips, switching to ${set.kind}" }
        playNow(set) { first -> DjMoment.SkipReaction(set, first, stats(first)) }
        return true
    }

    /** Queues the next set while two tracks are still left, so the music never stops. */
    private suspend fun topUpQueue() {
        if (preparingNext) return
        val queue = audioPlayerQueue.queueFlow.value
        val current = audioPlayerQueue.currentQueueEntryFlow.value ?: return
        val index = queue.indexOf(current)
        if (index < 0 || queue.size - index - 1 > 2) return
        preparingNext = true
        try {
            val previous = sets.lastOrNull()?.kind
            val next = lineupBuilder.next(previous = previous) ?: return
            sessionLock.withLock {
                if (!isLive) return
                sets = (sets + next).takeLast(MAX_REMEMBERED_SETS)
                audioPlayerQueue.addAllToQueue(next.toEntries())
                _state.update { s -> (s as? DjSessionState.Live)?.copy(upcomingSet = next) ?: s }
            }
            // Write the intro now, while this song plays, so the DJ talks the moment the set starts.
            if (settings.djCommentary != DjCommentaryLevel.OFF) {
                val first = next.tracks.first()
                runCatching { commentary.lineFor(DjMoment.SetIntro(next, first, stats(first)), settings) }
                    .getOrNull()?.let { preparedIntros[next.id] = it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.e(e) { "DJ couldn't queue the next set" }
        } finally {
            preparingNext = false
        }
    }

    private fun resetSessionState() {
        lineupBuilder.resetSession()
        announcedSetIds.clear()
        preparedIntros.clear()
        artistSkipStrikes.clear()
        tracksSinceLastTalk = 0
        quickSkipStreak = 0
        previousTrack = null
        maxPositionMs = 0L
    }

    private fun endSession() {
        watchJob?.cancel()
        watchJob = null
        positionJob?.cancel()
        positionJob = null
        stopSpeech()
        audioPlayerQueue.setEndlessPlaybackSuppressed(false)
        sets = emptyList()
        preparedIntros.clear()
        _state.value = DjSessionState.Idle
    }

    private suspend fun say(moment: DjMoment, duck: Boolean) {
        val line = runCatching { commentary.lineFor(moment, settings) }
            .onFailure { if (it is CancellationException) throw it else logger.w(it) { "DJ couldn't write a line" } }
            .getOrNull() ?: return
        sayLine(line, duck)
    }

    private suspend fun sayLine(line: String, duck: Boolean) {
        stopSpeech()
        val job = scope.launch { speakLine(line, duck, addToTranscript = true) }
        speechJob = job
        job.join()
    }

    private suspend fun speakLine(line: String, duck: Boolean, addToTranscript: Boolean) {
        if (addToTranscript) {
            _state.update { s ->
                (s as? DjSessionState.Live)?.copy(
                    speaking = true,
                    lines = (s.lines + DjLine(line, Clock.System.now().toEpochMilliseconds())).takeLast(MAX_LINES)
                ) ?: s
            }
        }
        // The installed neural voice (Michael) when it's the chosen one, otherwise the system voice.
        val neural = settings.djVoiceId == voicePack.pack.voiceId && voicePack.isInstalled && neuralVoice.isSupported
        if (!neural && !speechEngine.isAvailable()) {
            _state.update { s -> (s as? DjSessionState.Live)?.copy(speaking = false) ?: s }
            return
        }
        val shouldDuck = duck && settings.djDuckMusic && audioPlayer.playerStateFlow.value == PlayerState.PLAYING
        val volume = audioPlayer.volumeFlow.value
        try {
            if (shouldDuck) audioPlayer.setVolume(volume * DUCKED_VOLUME)
            if (neural) {
                neuralVoice.speak(line, voicePack.pack, voicePack.modelDir, settings.djSpeechRate)
            } else {
                // A neural voice id is meaningless to the system engine; it then uses its best voice.
                val systemVoiceId = settings.djVoiceId.takeUnless { it == voicePack.pack.voiceId }.orEmpty()
                speechEngine.speak(line, systemVoiceId, settings.djSpeechRate)
            }
        } catch (e: CancellationException) {
            speechEngine.stop()
            neuralVoice.stop()
            throw e
        } catch (e: Exception) {
            logger.w(e) { "DJ speech failed" }
        } finally {
            withContext(NonCancellable) {
                if (shouldDuck) audioPlayer.setVolume(volume)
                _state.update { s -> (s as? DjSessionState.Live)?.copy(speaking = false) ?: s }
            }
        }
    }

    private fun stopSpeech() {
        speechJob?.cancel()
        speechJob = null
        speechEngine.stop()
        neuralVoice.stop()
    }

    /** Speaks [line] once with the current voice settings, for the "Preview" button in DJ settings. */
    fun preview(line: String) {
        stopSpeech()
        speechJob = scope.launch { speakLine(line, duck = true, addToTranscript = false) }
    }

    private fun setBusy(busy: Boolean, notice: String? = null) {
        _state.update { s -> (s as? DjSessionState.Live)?.copy(busy = busy, notice = notice) ?: s }
    }

    private fun currentTrack(): MetadataTrack? =
        (audioPlayerQueue.currentQueueEntryFlow.value as? QueueEntry.StreamingTrack)?.track

    private fun stats(track: MetadataTrack): DjTrackStats? =
        historyRepository.history.value.tracks.firstOrNull { it.track.id == track.id }

    private fun DjSet.toEntries() = tracks.map { QueueEntry.StreamingTrack(track = it, url = "", addedBy = DJ_TAG) }

    companion object {
        /** [QueueEntry.addedBy] value on every track the DJ queues. */
        const val DJ_TAG = "spotube-dj"
        private const val DUCKED_VOLUME = 0.3f
        private const val MAX_LINES = 30
        private const val MAX_REMEMBERED_SETS = 8

        /** Leaving a track before this counts as a skip ("not for me"), as long as the track is longer. */
        private const val QUICK_SKIP_MS = 25_000L
    }
}
