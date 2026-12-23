import AVFoundation
import FetchShared
import MediaToolbox

/// Night mode and the volume boost (`AudioBoost`) in Apple's player, as the Android TV's: an audio tap on each audio track of the
/// item that runs the Android TV's compressor and limiter (shared `AudioDynamics`, its numbers
/// read from `NightModeDynamics`). Apple's player takes a tap only on a file it reads itself (MP4,
/// MOV): an HLS stream has no tracks to tap, so with either on it opens in mpv instead
/// (`PlayerView.engine(for:)`). The tap is attached only while one of them is on, so with both off
/// the sound reaches the TV as Apple's player sends it.
enum NightModeAudio {
    /// Whether Night mode is on (Settings › Playback, or the player's menu), this Apple TV's own.
    static var isOn: Bool { UserDefaults.standard.bool(forKey: MPVAudioOutput.nightModeKey) }

    static func setOn(_ on: Bool) { UserDefaults.standard.set(on, forKey: MPVAudioOutput.nightModeKey) }

    /// Whether the sound is changed at all: Night mode, or a boost.
    static var isProcessing: Bool { isOn || AudioBoost.db > 0 }

    /// Whether Apple's player can take Night mode or a boost for [link]: not for an HLS stream.
    static func supports(_ link: String) -> Bool { !link.lowercased().contains(".m3u8") }

    /// Puts Night mode and the boost, as set now, on [item]'s audio, or takes the tap off when both
    /// are off. Nothing happens when the item has no audio tracks to tap (an HLS stream).
    @MainActor
    static func apply(to item: AVPlayerItem) async {
        let nightMode = isOn
        let boostDb = AudioBoost.db
        guard isProcessing else {
            item.audioMix = nil
            return
        }
        guard let tracks = try? await item.asset.loadTracks(withMediaType: .audio), !tracks.isEmpty else { return }
        let parameters: [AVMutableAudioMixInputParameters] = tracks.compactMap { track in
            guard let tap = makeTap(nightMode: nightMode, boostDb: boostDb) else { return nil }
            let input = AVMutableAudioMixInputParameters(track: track)
            input.audioTapProcessor = tap
            return input
        }
        // Changed while the tracks loaded: the later change stands.
        guard !parameters.isEmpty, isOn == nightMode, AudioBoost.db == boostDb else { return }
        let mix = AVMutableAudioMix()
        mix.inputParameters = parameters
        item.audioMix = mix
    }

    private static func makeTap(nightMode: Bool, boostDb: Int) -> MTAudioProcessingTap? {
        let processor = NightModeProcessor(nightMode: nightMode, boostDb: boostDb)
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: UnsafeMutableRawPointer(Unmanaged.passRetained(processor).toOpaque()),
            init: { _, clientInfo, storageOut in
                storageOut.pointee = clientInfo
            },
            finalize: { tap in
                Unmanaged<NightModeProcessor>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release()
            },
            prepare: { tap, _, format in
                Unmanaged<NightModeProcessor>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                    .prepare(format.pointee)
            },
            unprepare: nil,
            process: { tap, frames, _, buffers, framesOut, flagsOut in
                guard MTAudioProcessingTapGetSourceAudio(tap, frames, buffers, flagsOut, nil, framesOut) == noErr else { return }
                // A seek or a new stream: the loudness measured before it no longer applies.
                let startOfStream = UInt32(truncatingIfNeeded: flagsOut.pointee)
                    & UInt32(truncatingIfNeeded: kMTAudioProcessingTapFlag_StartOfStream) != 0
                Unmanaged<NightModeProcessor>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                    .process(UnsafeMutableAudioBufferListPointer(buffers), frames: Int(framesOut.pointee), startOfStream: startOfStream)
            }
        )
        var tap: MTAudioProcessingTap?
        let status = MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PostEffects, &tap)
        guard status == noErr, let tap else {
            Unmanaged.passUnretained(processor).release()
            return nil
        }
        return tap
    }
}

/// The Android TV's `AudioDynamics.frameGain`, ported to run on the audio thread: the volume
/// boost, with Night mode an RMS compressor with a soft knee and 6 dB of makeup, then a zero-latency
/// peak limiter under -0.5 dBFS. Every channel of a frame gets the same gain. Only 32-bit float
/// audio is touched; anything else passes as it is.
final class NightModeProcessor {
    private let nightMode: Bool
    private let boost: Float
    private var supported = false
    private var interleaved = false
    private var channels = 0

    // The shared numbers, copied in prepare (Kotlin isn't called on the audio thread).
    private var rmsCoeff: Float = 0
    private var attackCoeff: Float = 0
    private var releaseCoeff: Float = 0
    private var limiterReleaseCoeff: Float = 0
    private var limiterHoldFrames = 0
    private let thresholdDb: Float
    private let ratio: Float
    private let kneeDb: Float
    private let makeupDb: Float
    private let ceiling: Float
    private let kneeStart: Float
    private let floor: Float

    private var meanSquare: Float = 0
    private var gainReductionDb: Float = 0
    private var envelope: Float = 0
    private var holdRemaining = 0

    init(nightMode: Bool, boostDb: Int) {
        let values = NightModeDynamics.shared
        self.nightMode = nightMode
        boost = values.boostGain(db: Int32(boostDb))
        thresholdDb = values.thresholdDb
        ratio = values.ratio
        kneeDb = values.kneeDb
        makeupDb = values.makeupDb
        ceiling = values.limiterCeiling
        kneeStart = values.limiterKneeStart
        floor = values.meanSquareFloor
    }

    func prepare(_ format: AudioStreamBasicDescription) {
        let isFloat = format.mFormatFlags & kAudioFormatFlagIsFloat != 0
        supported = format.mFormatID == kAudioFormatLinearPCM && isFloat && format.mBitsPerChannel == 32
        interleaved = format.mFormatFlags & kAudioFormatFlagIsNonInterleaved == 0
        channels = Int(format.mChannelsPerFrame)
        let coefficients = NightModeDynamics.shared.coefficients(sampleRate: Int32(format.mSampleRate.rounded()))
        rmsCoeff = coefficients.rms
        attackCoeff = coefficients.attack
        releaseCoeff = coefficients.releaseCoeff
        limiterReleaseCoeff = coefficients.limiterRelease
        limiterHoldFrames = Int(coefficients.limiterHoldFrames)
        reset()
    }

    private func reset() {
        meanSquare = 0
        gainReductionDb = 0
        envelope = 0
        holdRemaining = 0
    }

    func process(_ buffers: UnsafeMutableAudioBufferListPointer, frames: Int, startOfStream: Bool) {
        if startOfStream { reset() }
        guard supported, channels > 0, frames > 0 else { return }
        if interleaved {
            guard let data = buffers.first?.mData?.assumingMemoryBound(to: Float.self) else { return }
            let stride = Int(buffers.first?.mNumberChannels ?? 0)
            guard stride > 0 else { return }
            for frame in 0..<frames {
                let base = frame * stride
                var peak: Float = 0
                for channel in 0..<stride { peak = max(peak, abs(data[base + channel])) }
                let gain = frameGain(peak: peak, maxSquare: peak * peak)
                for channel in 0..<stride { data[base + channel] *= gain }
            }
        } else {
            // On the stack: nothing is allocated on the audio thread.
            withUnsafeTemporaryAllocation(of: UnsafeMutablePointer<Float>.self, capacity: buffers.count) { planes in
                var count = 0
                for buffer in buffers {
                    guard let data = buffer.mData else { continue }
                    planes[count] = data.assumingMemoryBound(to: Float.self)
                    count += 1
                }
                guard count > 0 else { return }
                for frame in 0..<frames {
                    var peak: Float = 0
                    for plane in 0..<count { peak = max(peak, abs(planes[plane][frame])) }
                    let gain = frameGain(peak: peak, maxSquare: peak * peak)
                    for plane in 0..<count { planes[plane][frame] *= gain }
                }
            }
        }
    }

    private func frameGain(peak: Float, maxSquare: Float) -> Float {
        var preGain = boost
        if nightMode {
            meanSquare += rmsCoeff * (maxSquare - meanSquare)
            let levelDb = 10 * log10(meanSquare + floor)
            let target = reductionDb(levelDb)
            let coeff = target > gainReductionDb ? attackCoeff : releaseCoeff
            gainReductionDb += coeff * (target - gainReductionDb)
            preGain *= Self.dbToLinear(makeupDb - gainReductionDb)
        }

        let level = peak * preGain
        if level >= envelope {
            envelope = level
            holdRemaining = limiterHoldFrames
        } else if holdRemaining > 0 {
            holdRemaining -= 1
        } else {
            envelope = level + limiterReleaseCoeff * (envelope - level)
        }
        if envelope <= kneeStart { return preGain }
        return preGain * softCeiling(envelope) / envelope
    }

    /// The soft-knee curve: how many dB to take off a signal at [levelDb].
    private func reductionDb(_ levelDb: Float) -> Float {
        let over = levelDb - thresholdDb
        let slope = 1 - 1 / ratio
        let halfKnee = kneeDb / 2
        if over <= -halfKnee { return 0 }
        if over < halfKnee { return slope * (over + halfKnee) * (over + halfKnee) / (2 * kneeDb) }
        return slope * over
    }

    /// Unity up to the knee, then bending toward (never reaching) the ceiling.
    private func softCeiling(_ level: Float) -> Float {
        let span = ceiling - kneeStart
        return kneeStart + span * tanh((level - kneeStart) / span)
    }

    private static func dbToLinear(_ db: Float) -> Float { exp(db * 0.115129255) }
}
