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

/**
 * Kokoro v1.0 (hexgrad/Kokoro-82M, Apache-2.0), int8, as packaged for sherpa-onnx by its authors.
 * Sizes are the exact byte counts the files have upstream (checked 2026-11-29), used for progress.
 */
object KokoroVoices {
    private const val REPO = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/main"

    /** "am_michael" in kokoro-multi-lang-v1_0's speaker list. */
    private const val MICHAEL_SPEAKER_ID = 16

    val MICHAEL = DjVoicePack(
        voiceId = "kokoro:am_michael",
        directory = "kokoro-int8-v1_0",
        speakerId = MICHAEL_SPEAKER_ID,
        files = listOf(
            DjVoiceFile("model.int8.onnx", "$REPO/model.int8.onnx", 114_202_993L),
            DjVoiceFile("voices.bin", "$REPO/voices.bin", 28_200_960L),
            DjVoiceFile("tokens.txt", "$REPO/tokens.txt", 687L),
            DjVoiceFile("lexicon-us-en.txt", "$REPO/lexicon-us-en.txt", 5_956_885L),
        ),
        modelFile = "model.int8.onnx",
        voicesFile = "voices.bin",
        tokensFile = "tokens.txt",
        lexiconFile = "lexicon-us-en.txt",
    )
}
