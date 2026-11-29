// Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU Affero General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU Affero General Public License for more details.
//
// You should have received a copy of the GNU Affero General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

import AVFoundation
import ComposeApp
import Foundation
import SherpaOnnx

/// Registers the Kokoro voice with the Kotlin DJ. Call before the first `ComposeView` is created.
func registerNeuralVoice() {
    NativeNeuralVoiceRegistry.shared.voice = KokoroVoice()
}

/// The DJ's neural voice (Kokoro through sherpa-onnx). See `NativeNeuralVoice.kt` for the contract.
///
/// Synthesis runs on a private queue; playback uses its own `AVAudioEngine`, so the music player and
/// the lock-screen session are untouched. Every request reports back to its listener exactly once.
final class KokoroVoice: NSObject, NativeNeuralVoice {
    private let synthQueue = DispatchQueue(label: "org.spotube.dj.kokoro", qos: .userInitiated)
    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private var connectedSampleRate: Double = 0

    // Touched only on synthQueue.
    private var tts: SherpaOnnxOfflineTtsWrapper?
    private var loadedModelPath: String?

    // Bumped by every new request and by stop(), so stale work is dropped.
    private let lock = NSLock()
    private var generation = 0

    override init() {
        super.init()
        engine.attach(player)
    }

    func speak(
        text: String,
        modelPath: String,
        voicesPath: String,
        tokensPath: String,
        lexiconPath: String,
        speakerId: Int32,
        speed: Float,
        listener: NativeNeuralVoiceListener
    ) {
        let done = OnceListener(listener)
        let token = nextGeneration()
        synthQueue.async {
            guard self.isCurrent(token) else { return done.finish(nil) }
            guard let tts = self.loadTts(modelPath: modelPath, voicesPath: voicesPath, tokensPath: tokensPath, lexiconPath: lexiconPath) else {
                return done.finish("Kokoro model not found at \(modelPath)")
            }
            let audio = tts.generate(text: text, sid: Int(speakerId), speed: speed)
            guard self.isCurrent(token), audio.n > 0 else { return done.finish(nil) }
            let samples = audio.samples
            let sampleRate = Double(audio.sampleRate)
            DispatchQueue.main.async {
                guard self.isCurrent(token) else { return done.finish(nil) }
                self.play(samples: samples, sampleRate: sampleRate, done: done)
            }
        }
    }

    func stop() {
        _ = nextGeneration()
        DispatchQueue.main.async {
            // Stopping fires the completion of anything scheduled, which finishes its listener.
            self.player.stop()
        }
    }

    // MARK: Private

    private func loadTts(modelPath: String, voicesPath: String, tokensPath: String, lexiconPath: String) -> SherpaOnnxOfflineTtsWrapper? {
        if let tts, loadedModelPath == modelPath { return tts }
        let files = [modelPath, voicesPath, tokensPath, lexiconPath]
        guard files.allSatisfy({ FileManager.default.fileExists(atPath: $0) }) else { return nil }
        let kokoro = sherpaOnnxOfflineTtsKokoroModelConfig(
            model: modelPath,
            voices: voicesPath,
            tokens: tokensPath,
            lexicon: lexiconPath
        )
        let modelConfig = sherpaOnnxOfflineTtsModelConfig(kokoro: kokoro, numThreads: 2, debug: 0)
        var config = sherpaOnnxOfflineTtsConfig(model: modelConfig)
        let wrapper = SherpaOnnxOfflineTtsWrapper(config: &config)
        tts = wrapper
        loadedModelPath = modelPath
        return wrapper
    }

    /// Main queue only.
    private func play(samples: [Float], sampleRate: Double, done: OnceListener) {
        guard let format = AVAudioFormat(standardFormatWithSampleRate: sampleRate, channels: 1),
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count)),
              let channel = buffer.floatChannelData?[0] else {
            return done.finish("Couldn't create an audio buffer")
        }
        buffer.frameLength = AVAudioFrameCount(samples.count)
        samples.withUnsafeBufferPointer { source in
            channel.update(from: source.baseAddress!, count: samples.count)
        }

        if connectedSampleRate != sampleRate {
            engine.disconnectNodeOutput(player)
            engine.connect(player, to: engine.mainMixerNode, format: format)
            connectedSampleRate = sampleRate
        }
        if !engine.isRunning {
            do {
                try engine.start()
            } catch {
                return done.finish("Audio engine failed to start: \(error.localizedDescription)")
            }
        }
        player.scheduleBuffer(buffer, at: nil, options: [], completionCallbackType: .dataPlayedBack) { _ in
            done.finish(nil)
        }
        player.play()
    }

    private func nextGeneration() -> Int {
        lock.lock()
        defer { lock.unlock() }
        generation += 1
        return generation
    }

    private func isCurrent(_ token: Int) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return generation == token
    }
}

/// Calls the Kotlin listener at most once, whichever path (done, stopped, failed) gets there first.
private final class OnceListener {
    private let listener: NativeNeuralVoiceListener
    private let lock = NSLock()
    private var finished = false

    init(_ listener: NativeNeuralVoiceListener) {
        self.listener = listener
    }

    func finish(_ error: String?) {
        lock.lock()
        let first = !finished
        finished = true
        lock.unlock()
        if first { listener.onFinished(error: error) }
    }
}
