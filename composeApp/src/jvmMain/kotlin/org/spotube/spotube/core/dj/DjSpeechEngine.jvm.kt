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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Desktop speech through the OS's own synthesizer, run as a child process. Text always goes in
 * on stdin, never on the command line, so nothing in a track title can become a command.
 * - Windows: System.Speech (SAPI) via PowerShell.
 * - macOS: `say`.
 * - Linux: `spd-say` (speech-dispatcher), else `espeak-ng` / `espeak`.
 */
class JvmDjSpeechEngine : DjSpeechEngine {
    private val os = System.getProperty("os.name").orEmpty().lowercase()
    private val isWindows = "win" in os
    private val isMac = "mac" in os || "darwin" in os

    @Volatile
    private var current: Process? = null
    private var cachedVoices: List<DjVoice>? = null

    private val linuxTool: String? by lazy {
        listOf("spd-say", "espeak-ng", "espeak").firstOrNull { onPath(it) }
    }

    override suspend fun isAvailable(): Boolean = when {
        isWindows -> onPath("powershell.exe") || onPath("powershell")
        isMac -> onPath("say")
        else -> linuxTool != null
    }

    override suspend fun voices(): List<DjVoice> {
        cachedVoices?.let { return it }
        val voices = runCatching {
            when {
                isWindows -> run(
                    powershell("Add-Type -AssemblyName System.Speech; (New-Object System.Speech.Synthesis.SpeechSynthesizer).GetInstalledVoices() | Where-Object { `$_.Enabled } | ForEach-Object { `$_.VoiceInfo.Name + '|' + `$_.VoiceInfo.Culture.Name }"),
                    stdin = null
                ).lines().mapNotNull { line ->
                    val name = line.substringBefore('|').trim()
                    name.takeIf { it.isNotBlank() }?.let { DjVoice(it, it, line.substringAfter('|', "").trim().ifBlank { null }) }
                }

                // "Alex                en_US    # Most people recognize me by my voice."
                isMac -> run(listOf("say", "-v", "?"), stdin = null).lines().mapNotNull { line ->
                    val match = Regex("""^(.+?)\s{2,}([a-z]{2}[_-][A-Za-z0-9]+)\s+#""").find(line) ?: return@mapNotNull null
                    val name = match.groupValues[1].trim()
                    DjVoice(name, name, match.groupValues[2].replace('_', '-'))
                }

                linuxTool == "spd-say" -> run(listOf("spd-say", "-L"), stdin = null).lines().drop(1).mapNotNull { line ->
                    val parts = line.trim().split(Regex("""\s+"""))
                    parts.firstOrNull()?.takeIf { it.isNotBlank() }?.let { DjVoice(it, it, parts.getOrNull(1)) }
                }

                linuxTool != null -> run(listOf(linuxTool!!, "--voices"), stdin = null).lines().drop(1).mapNotNull { line ->
                    val parts = line.trim().split(Regex("""\s+"""))
                    val lang = parts.getOrNull(1) ?: return@mapNotNull null
                    DjVoice(lang, parts.getOrNull(3) ?: lang, lang)
                }

                else -> emptyList()
            }
        }.getOrDefault(emptyList()).distinctBy { it.id }
        cachedVoices = voices
        return voices
    }

    override suspend fun speak(text: String, voiceId: String, rate: Float) {
        if (text.isBlank()) return
        val r = rate.coerceIn(0.5f, 2f)
        val command: List<String> = when {
            // SAPI rate is -10..10 with 0 as normal; roughly 2.5 steps per doubling of speed.
            isWindows -> powershell(
                "[Console]::InputEncoding = [Text.Encoding]::UTF8; " +
                    "Add-Type -AssemblyName System.Speech; `$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; " +
                    "`$v = [Console]::In.ReadLine(); if (`$v) { try { `$s.SelectVoice(`$v) } catch {} }; " +
                    "`$s.Rate = ${((r - 1f) * 5f).roundToInt().coerceIn(-10, 10)}; `$s.Speak([Console]::In.ReadToEnd())"
            )
            isMac -> buildList {
                addAll(listOf("say", "-r", (175 * r).roundToInt().toString()))
                if (voiceId.isNotBlank()) addAll(listOf("-v", voiceId))
                addAll(listOf("-f", "-"))
            }
            linuxTool == "spd-say" -> buildList {
                // -w waits until spoken; -e reads stdin; rate is -100..100.
                addAll(listOf("spd-say", "-w", "-e", "-r", ((r - 1f) * 100f).roundToInt().coerceIn(-100, 100).toString()))
                if (voiceId.isNotBlank()) addAll(listOf("-y", voiceId))
            }
            linuxTool != null -> buildList {
                addAll(listOf(linuxTool!!, "--stdin", "-s", (175 * r).roundToInt().toString()))
                if (voiceId.isNotBlank()) addAll(listOf("-v", voiceId))
            }
            else -> return
        }
        // Windows reads the voice name from the first stdin line, then the text.
        val input = if (isWindows) "${voiceId.replace('\n', ' ')}\n$text" else text
        runCatching { run(command, stdin = input, track = true) }
    }

    override fun stop() {
        current?.destroy()
        current = null
    }

    private fun powershell(script: String) = listOf(
        if (onPath("powershell.exe")) "powershell.exe" else "powershell",
        "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script
    )

    private suspend fun run(command: List<String>, stdin: String?, track: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            if (track) current = process
            try {
                process.outputStream.use { out -> stdin?.let { out.write(it.toByteArray(Charsets.UTF_8)) } }
                runInterruptible {
                    val output = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
                    process.waitFor(2, TimeUnit.MINUTES)
                    output
                }
            } finally {
                // Cancelled (DJ stopped or skipped) or done: never leave a voice talking.
                if (process.isAlive) process.destroy()
                if (track && current === process) current = null
            }
        }

    private fun onPath(executable: String): Boolean =
        System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
            dir.isNotBlank() && File(dir, executable).canExecute()
        }
}

@Composable
actual fun rememberDjVoiceInput(onResult: (String) -> Unit): (() -> Unit)? = null
