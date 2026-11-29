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

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The DJ's neural voice on iOS, implemented in Swift (`iosApp/iosApp/KokoroVoice.swift`) with
 * sherpa-onnx, the same way the music player is (`NativePlayerEngine`). Swift registers it in
 * [NativeNeuralVoiceRegistry] at launch, before Koin starts.
 */
interface NativeNeuralVoice {
    /**
     * Synthesizes [text] with the Kokoro model at the given paths, speaker [speakerId] and [speed]
     * (1.0 = normal), plays it, and calls [listener] once when it finished, was stopped or failed.
     */
    fun speak(
        text: String,
        modelPath: String,
        voicesPath: String,
        tokensPath: String,
        lexiconPath: String,
        speakerId: Int,
        speed: Float,
        listener: NativeNeuralVoiceListener,
    )

    fun stop()
}

interface NativeNeuralVoiceListener {
    /** [error] is null on success; a stop also reports success. */
    fun onFinished(error: String?)
}

object NativeNeuralVoiceRegistry {
    var voice: NativeNeuralVoice? = null
}

class IosNeuralVoiceEngine : DjNeuralVoiceEngine {
    override val isSupported: Boolean get() = NativeNeuralVoiceRegistry.voice != null

    override suspend fun speak(text: String, pack: DjVoicePack, modelDir: String, speed: Float) {
        val voice = NativeNeuralVoiceRegistry.voice ?: return
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { voice.stop() }
            voice.speak(
                text = text,
                modelPath = "$modelDir/${pack.modelFile}",
                voicesPath = "$modelDir/${pack.voicesFile}",
                tokensPath = "$modelDir/${pack.tokensFile}",
                lexiconPath = "$modelDir/${pack.lexiconFile}",
                speakerId = pack.speakerId,
                speed = speed,
                listener = object : NativeNeuralVoiceListener {
                    override fun onFinished(error: String?) {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                },
            )
        }
    }

    override fun stop() {
        NativeNeuralVoiceRegistry.voice?.stop()
    }
}
