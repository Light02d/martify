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
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CompletableDeferred
import platform.AVFAudio.AVSpeechBoundary
import platform.AVFAudio.AVSpeechSynthesisVoice
import platform.AVFAudio.AVSpeechSynthesizer
import platform.AVFAudio.AVSpeechSynthesizerDelegateProtocol
import platform.AVFAudio.AVSpeechUtterance
import platform.AVFAudio.AVSpeechUtteranceDefaultSpeechRate
import platform.AVFAudio.AVSpeechUtteranceMaximumSpeechRate
import platform.AVFAudio.AVSpeechUtteranceMinimumSpeechRate
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class)
class IosDjSpeechEngine : DjSpeechEngine {
    private val synthesizer = AVSpeechSynthesizer()
    private var pending: CompletableDeferred<Unit>? = null

    // Held strongly: AVSpeechSynthesizer keeps only a weak reference to its delegate.
    private val delegate = object : NSObject(), AVSpeechSynthesizerDelegateProtocol {
        @ObjCSignatureOverride
        override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didFinishSpeechUtterance: AVSpeechUtterance) {
            pending?.complete(Unit)
        }

        @ObjCSignatureOverride
        override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didCancelSpeechUtterance: AVSpeechUtterance) {
            pending?.complete(Unit)
        }
    }

    init {
        synthesizer.delegate = delegate
    }

    override suspend fun isAvailable(): Boolean = true

    override suspend fun voices(): List<DjVoice> = AVSpeechSynthesisVoice.speechVoices()
        .filterIsInstance<AVSpeechSynthesisVoice>()
        .map { DjVoice(id = it.identifier, name = it.name, language = it.language) }
        .sortedBy { it.name }

    override suspend fun speak(text: String, voiceId: String, rate: Float) {
        if (text.isBlank()) return
        val utterance = AVSpeechUtterance(string = text)
        if (voiceId.isNotBlank()) AVSpeechSynthesisVoice.voiceWithIdentifier(voiceId)?.let { utterance.voice = it }
        utterance.rate = (AVSpeechUtteranceDefaultSpeechRate * rate)
            .coerceIn(AVSpeechUtteranceMinimumSpeechRate, AVSpeechUtteranceMaximumSpeechRate)
        val done = CompletableDeferred<Unit>()
        pending?.complete(Unit)
        pending = done
        synthesizer.speakUtterance(utterance)
        try {
            done.await()
        } finally {
            if (!done.isCompleted) stop()
        }
    }

    override fun stop() {
        synthesizer.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
        pending?.complete(Unit)
    }
}

/** iOS speech recognition needs extra Info.plist permissions; typed requests work meanwhile. */
@Composable
actual fun rememberDjVoiceInput(onResult: (String) -> Unit): (() -> Unit)? = null
