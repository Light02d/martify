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

package org.spotube.spotube.modules.dj

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.spotube.spotube.core.audioplayer.AudioPlayerQueue
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.dj.DjHistoryRepository
import org.spotube.spotube.core.dj.DjService
import org.spotube.spotube.core.dj.DjSessionState
import org.spotube.spotube.core.dj.DjSpeechEngine
import org.spotube.spotube.core.dj.DjVoice
import org.spotube.spotube.modules.settings.DjCommentaryLevel
import org.spotube.spotube.modules.settings.DjPersona
import org.spotube.spotube.modules.settings.SettingsRepository
import org.spotube.spotube.modules.settings.UserSettings

data class DjUiState(
    val session: DjSessionState = DjSessionState.Idle,
    val settings: UserSettings = UserSettings(),
    val nowPlaying: QueueEntry.StreamingTrack? = null,
    val historyTrackCount: Int = 0,
)

class DjViewModel(
    private val djService: DjService,
    private val settingsRepository: SettingsRepository,
    private val speechEngine: DjSpeechEngine,
    private val historyRepository: DjHistoryRepository,
    audioPlayerQueue: AudioPlayerQueue,
) : ViewModel() {

    val requestInput = TextFieldState()

    val uiState: StateFlow<DjUiState> = combine(
        djService.state,
        settingsRepository.userSettings,
        audioPlayerQueue.currentQueueEntryFlow,
        historyRepository.history,
    ) { session, settings, entry, history ->
        DjUiState(
            session = session,
            settings = settings,
            nowPlaying = (entry as? QueueEntry.StreamingTrack)?.takeIf { it.addedBy == DjService.DJ_TAG },
            historyTrackCount = history.tracks.count { it.plays > 0 },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DjUiState())

    private val _voices = MutableStateFlow<List<DjVoice>>(emptyList())
    val voices = _voices.asStateFlow()
    private val _speechAvailable = MutableStateFlow(true)
    val speechAvailable = _speechAvailable.asStateFlow()

    init {
        viewModelScope.launch {
            _speechAvailable.value = runCatching { speechEngine.isAvailable() }.getOrDefault(false)
            _voices.value = runCatching { speechEngine.voices() }.getOrDefault(emptyList())
        }
    }

    fun start() = djService.start()
    fun stop() = djService.stop()
    fun switchItUp() = djService.switchItUp()
    fun dismissError() = djService.dismissError()
    fun clearNotice() = djService.clearNotice()

    fun sendRequest() {
        val text = requestInput.text.toString()
        if (text.isBlank()) return
        requestInput.clearText()
        djService.request(text)
    }

    fun sendVoiceRequest(text: String) = djService.request(text)

    fun setCommentary(level: DjCommentaryLevel) = update { copy(djCommentary = level) }
    fun setPersona(persona: DjPersona) = update { copy(djPersona = persona) }
    fun setVoice(id: String) = update { copy(djVoiceId = id) }
    fun setSpeechRate(rate: Float) = update { copy(djSpeechRate = (rate * 10).toInt() / 10f) }
    fun setDuckMusic(enabled: Boolean) = update { copy(djDuckMusic = enabled) }
    fun setLlm(endpoint: String, apiKey: String, model: String) = update {
        copy(djLlmEndpoint = endpoint.trim(), djLlmApiKey = apiKey.trim(), djLlmModel = model.trim())
    }

    fun clearHistory() {
        viewModelScope.launch { historyRepository.clear() }
    }

    private fun update(change: UserSettings.() -> UserSettings) {
        viewModelScope.launch {
            settingsRepository.updateSettings(settingsRepository.getCurrentSettings().change())
        }
    }
}
