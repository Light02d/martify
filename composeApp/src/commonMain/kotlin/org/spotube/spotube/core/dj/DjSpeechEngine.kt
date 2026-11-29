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

import androidx.compose.runtime.Composable

/** How natural a voice sounds. Compact system voices are STANDARD and sound robotic. */
enum class DjVoiceQuality { STANDARD, ENHANCED, PREMIUM }

/** A text-to-speech voice the platform offers. */
data class DjVoice(
    val id: String,
    val name: String,
    val language: String?,
    val quality: DjVoiceQuality = DjVoiceQuality.STANDARD,
)

/**
 * The DJ's voice: the platform's own text-to-speech (Android TextToSpeech, iOS
 * AVSpeechSynthesizer, SAPI / `say` / speech-dispatcher on desktop). It runs on-device, so the
 * DJ talks without sending anything anywhere.
 */
interface DjSpeechEngine {
    /** False when this device has no usable speech engine; the DJ then shows its lines as text only. */
    suspend fun isAvailable(): Boolean

    suspend fun voices(): List<DjVoice>

    /**
     * Speaks [text] and suspends until it has finished (or failed). [voiceId] blank means the
     * default voice; [rate] is 1.0 for normal pace. Cancelling the caller stops the speech.
     */
    suspend fun speak(text: String, voiceId: String, rate: Float)

    fun stop()
}

/**
 * Speech-to-text for voice requests. Returns a function that starts listening and later calls
 * [onResult] with what was heard, or null where this platform can't take voice requests (the
 * DJ screen then offers typed requests only).
 */
@Composable
expect fun rememberDjVoiceInput(onResult: (String) -> Unit): (() -> Unit)?
