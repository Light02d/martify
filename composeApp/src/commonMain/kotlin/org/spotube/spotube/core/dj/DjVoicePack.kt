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

import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.use
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.core.paths.Paths

/** One file of a downloadable voice: where it comes from and how big it is. */
data class DjVoiceFile(val name: String, val url: String, val sizeBytes: Long)

/** A neural voice the DJ can install and run on the device (a Kokoro model plus one of its speakers). */
data class DjVoicePack(
    /** Stored in `UserSettings.djVoiceId` when this voice is chosen. */
    val voiceId: String,
    val directory: String,
    val speakerId: Int,
    val files: List<DjVoiceFile>,
    val modelFile: String,
    val voicesFile: String,
    val tokensFile: String,
    val lexiconFile: String,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
}

/** Speaks with an installed [DjVoicePack]. Only some platforms can; the rest keep their system voices. */
interface DjNeuralVoiceEngine {
    val isSupported: Boolean

    /** Synthesizes and plays [text], suspending until it has been spoken. Cancelling stops it. */
    suspend fun speak(text: String, pack: DjVoicePack, modelDir: String, speed: Float)

    fun stop()
}

/** For platforms without a neural voice engine yet (Android and desktop for now). */
object UnsupportedNeuralVoiceEngine : DjNeuralVoiceEngine {
    override val isSupported: Boolean = false
    override suspend fun speak(text: String, pack: DjVoicePack, modelDir: String, speed: Float) = Unit
    override fun stop() = Unit
}

sealed interface DjVoicePackState {
    /** This platform can't run neural voices yet. */
    data object Unsupported : DjVoicePackState
    data object NotInstalled : DjVoicePackState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : DjVoicePackState {
        val progress: Float get() = if (totalBytes <= 0) 0f else (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
    }
    data object Installed : DjVoicePackState
    data class Failed(val reason: String?) : DjVoicePackState
}

/**
 * Downloads, checks and removes a [DjVoicePack] under the app's data folder. Files stream straight
 * to disk as `<name>.part` and are renamed once complete; the pack only counts as installed when a
 * marker is written after every file, so an interrupted download never looks finished.
 */
class DjVoicePackManager(
    paths: Paths,
    private val httpClientFactory: HttpClientFactory,
    private val engine: DjNeuralVoiceEngine,
    val pack: DjVoicePack,
) : KoinComponent {
    private val logger by injectLogger<DjVoicePackManager>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fs = FileSystem.SYSTEM

    val modelDir: String = "${paths.getApplicationDataDirPath()}/dj_voices/${pack.directory}"
    private val dir: Path = modelDir.toPath()
    private val marker: Path = dir / INSTALLED_MARKER

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<DjVoicePackState> = _state.asStateFlow()

    private var job: Job? = null

    val isInstalled: Boolean get() = _state.value is DjVoicePackState.Installed

    private fun initialState(): DjVoicePackState = when {
        !engine.isSupported -> DjVoicePackState.Unsupported
        runCatching { fs.exists(marker) }.getOrDefault(false) -> DjVoicePackState.Installed
        else -> DjVoicePackState.NotInstalled
    }

    fun install() {
        if (!engine.isSupported || job?.isActive == true || isInstalled) return
        job = scope.launch {
            try {
                fs.createDirectories(dir)
                var done = pack.files.sumOf { file -> if (fs.exists(dir / file.name)) file.sizeBytes else 0L }
                _state.value = DjVoicePackState.Downloading(done, pack.totalBytes)
                for (file in pack.files) {
                    val target = dir / file.name
                    if (fs.exists(target)) continue
                    val part = dir / "${file.name}.part"
                    fs.delete(part, mustExist = false)
                    httpClientFactory.default.prepareGet(file.url).execute { response ->
                        check(response.status.isSuccess()) { "HTTP ${response.status.value} for ${file.name}" }
                        val source = response.bodyAsChannel()
                        val buffer = ByteArray(256 * 1024)
                        fs.sink(part).buffer().use { sink ->
                            while (true) {
                                val read = source.readAvailable(buffer, 0, buffer.size)
                                if (read < 0) break
                                if (read == 0) continue
                                sink.write(buffer, 0, read)
                                done += read
                                _state.value = DjVoicePackState.Downloading(done, pack.totalBytes)
                            }
                        }
                    }
                    fs.atomicMove(part, target)
                }
                fs.write(marker) { writeUtf8(pack.voiceId) }
                _state.value = DjVoicePackState.Installed
                logger.i { "DJ voice ${pack.voiceId} installed in $modelDir" }
            } catch (e: CancellationException) {
                _state.value = DjVoicePackState.NotInstalled
                throw e
            } catch (e: Exception) {
                logger.e(e) { "DJ voice ${pack.voiceId} download failed" }
                _state.value = DjVoicePackState.Failed(e.message)
            }
        }
    }

    /** Stops a running download. Finished files are kept, so trying again resumes from the next file. */
    fun cancel() {
        job?.cancel()
        job = null
    }

    fun remove() {
        cancel()
        engine.stop()
        scope.launch {
            runCatching { fs.deleteRecursively(dir) }.onFailure { logger.w(it) { "Couldn't delete $modelDir" } }
            _state.value = if (engine.isSupported) DjVoicePackState.NotInstalled else DjVoicePackState.Unsupported
        }
    }

    private companion object {
        const val INSTALLED_MARKER = "installed.ok"
    }
}
