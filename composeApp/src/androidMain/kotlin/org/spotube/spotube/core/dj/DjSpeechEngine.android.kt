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

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import org.jetbrains.compose.resources.stringResource
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.dj_voice_prompt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.UUID

class AndroidDjSpeechEngine(private val context: Context) : DjSpeechEngine {
    private val initLock = Mutex()
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = mutableMapOf<String, CompletableDeferred<Unit>>()

    private suspend fun engine(): TextToSpeech? = initLock.withLock {
        tts?.let { return@withLock if (ready) it else null }
        val init = CompletableDeferred<Boolean>()
        val created = TextToSpeech(context.applicationContext) { status -> init.complete(status == TextToSpeech.SUCCESS) }
        tts = created
        ready = init.await()
        if (!ready) return@withLock null
        created.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = finish(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finish(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finish(utteranceId)
        })
        created
    }

    private fun finish(id: String?) {
        synchronized(pending) { pending.remove(id) }?.complete(Unit)
    }

    override suspend fun isAvailable(): Boolean = engine() != null

    override suspend fun voices(): List<DjVoice> = engine()?.let { installedVoices(it) }.orEmpty()
        .map { DjVoice(id = it.name, name = it.name, language = it.locale.toLanguageTag(), quality = it.djQuality()) }
        .sortedWith(compareByDescending<DjVoice> { it.quality }.thenBy { it.language }.thenBy { it.name })

    /** Voices that work offline and are actually downloaded. */
    private fun installedVoices(engine: TextToSpeech): List<Voice> = engine.voices.orEmpty()
        .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }

    /**
     * The most natural installed voice for the device's language. The engine's default voice is
     * often a low-quality one even when better voices are installed.
     */
    private fun bestVoice(engine: TextToSpeech): Voice? {
        val locale = Locale.getDefault()
        val sameLanguage = installedVoices(engine).filter { it.locale.language == locale.language }
        return sameLanguage.maxWithOrNull(
            compareBy<Voice> { it.quality }.thenBy { it.locale.country == locale.country }.thenBy { it.latency * -1 }
        )
    }

    private fun Voice.djQuality(): DjVoiceQuality = when {
        quality >= Voice.QUALITY_VERY_HIGH -> DjVoiceQuality.PREMIUM
        quality >= Voice.QUALITY_HIGH -> DjVoiceQuality.ENHANCED
        else -> DjVoiceQuality.STANDARD
    }

    override suspend fun speak(text: String, voiceId: String, rate: Float) {
        val engine = engine() ?: return
        val chosen = voiceId.takeIf { it.isNotBlank() }?.let { id -> engine.voices?.firstOrNull { it.name == id } }
        (chosen ?: bestVoice(engine))?.let { engine.voice = it }
        engine.setSpeechRate(rate.coerceIn(0.5f, 2f))
        val id = UUID.randomUUID().toString()
        val done = CompletableDeferred<Unit>()
        synchronized(pending) { pending[id] = done }
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id) != TextToSpeech.SUCCESS) {
            finish(id)
            return
        }
        try {
            done.await()
        } finally {
            if (!done.isCompleted) engine.stop()
        }
    }

    override fun stop() {
        tts?.stop()
    }
}

@Composable
actual fun rememberDjVoiceInput(onResult: (String) -> Unit): (() -> Unit)? {
    val callback = rememberUpdatedState(onResult)
    val prompt = stringResource(Res.string.dj_voice_prompt)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { callback.value(it) }
    }
    return remember(launcher, prompt) {
        {
            // The system recognizer asks for the microphone itself, so the app needs no permission.
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            try {
                launcher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                // No speech recognizer installed; typed requests still work.
            }
        }
    }
}
