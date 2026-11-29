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
import platform.AVFAudio.AVSpeechSynthesisVoiceQualityEnhanced
import platform.AVFAudio.AVSpeechSynthesisVoiceQualityPremium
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

    override suspend fun voices(): List<DjVoice> = naturalVoices()
        .map { DjVoice(id = it.identifier, name = it.name, language = it.language, quality = it.djQuality()) }
        .sortedWith(compareByDescending<DjVoice> { it.quality }.thenBy { it.language }.thenBy { it.name })

    /**
     * Every installed voice except the novelty (Bells, Bubbles...) and Eloquence ones, which are
     * the most robotic voices iOS ships.
     */
    private fun naturalVoices(): List<AVSpeechSynthesisVoice> = AVSpeechSynthesisVoice.speechVoices()
        .filterIsInstance<AVSpeechSynthesisVoice>()
        .filterNot { ".speech.synthesis.voice." in it.identifier || ".eloquence." in it.identifier }

    /**
     * The most natural installed voice for the device's language: Premium, then Enhanced, then
     * the compact default. The plain default AVSpeechUtterance voice is the robotic compact one.
     */
    private fun bestVoice(): AVSpeechSynthesisVoice? {
        val language = AVSpeechSynthesisVoice.currentLanguageCode()
        val base = language.substringBefore('-')
        val candidates = naturalVoices()
        return candidates.filter { it.language == language }.maxByOrNull { it.djQuality() }
            ?.takeIf { it.djQuality() > DjVoiceQuality.STANDARD }
            ?: candidates.filter { it.language.substringBefore('-') == base }.maxByOrNull { it.djQuality() }
    }

    private fun AVSpeechSynthesisVoice.djQuality(): DjVoiceQuality = when (quality) {
        AVSpeechSynthesisVoiceQualityPremium -> DjVoiceQuality.PREMIUM
        AVSpeechSynthesisVoiceQualityEnhanced -> DjVoiceQuality.ENHANCED
        else -> DjVoiceQuality.STANDARD
    }

    override suspend fun speak(text: String, voiceId: String, rate: Float) {
        if (text.isBlank()) return
        val utterance = AVSpeechUtterance(string = text)
        val chosen = voiceId.takeIf { it.isNotBlank() }?.let { AVSpeechSynthesisVoice.voiceWithIdentifier(it) }
        (chosen ?: bestVoice())?.let { utterance.voice = it }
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
