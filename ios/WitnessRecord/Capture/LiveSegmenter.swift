import Foundation
import AVFoundation
import UniformTypeIdentifiers

/// Witness Realtime: encodes the primary camera into ~2 s fragmented-MP4
/// segments for the live relay (spec: Witness_Realtime_Spec.md §3).
///
/// Runs beside the chunk writers and never touches them. Any failure here
/// marks the segmenter dead and recording carries on exactly as before.
final class LiveSegmenter: NSObject, AVAssetWriterDelegate {

    /// Called on an AVFoundation queue with each finished segment, in order.
    /// `isInit` marks the codec-configuration segment; `codecs` is set on it.
    var onSegment: ((_ data: Data, _ isInit: Bool, _ codecs: String?, _ duration: Double?) -> Void)?

    private let writer: AVAssetWriter
    private let videoInput: AVAssetWriterInput
    private let audioInput: AVAssetWriterInput
    private(set) var failed = false

    static let segmentSeconds = 2.0

    /// - Parameter sourceWidth/sourceHeight: delivered frame size; the stream
    ///   is scaled so its shorter side is 720, keeping the aspect ratio.
    init(sourceWidth: Int, sourceHeight: Int) throws {
        writer = AVAssetWriter(contentType: UTType(AVFileType.mp4.rawValue)!)
        writer.outputFileTypeProfile = .mpeg4AppleHLS
        writer.preferredOutputSegmentInterval = CMTime(seconds: Self.segmentSeconds, preferredTimescale: 600)

        let (w, h) = Self.streamSize(sourceWidth: sourceWidth, sourceHeight: sourceHeight)

        videoInput = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: w,
            AVVideoHeightKey: h,
            AVVideoScalingModeKey: AVVideoScalingModeResizeAspectFill,
            AVVideoCompressionPropertiesKey: [
                AVVideoAverageBitRateKey: 1_200_000,
                AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel,
                AVVideoMaxKeyFrameIntervalDurationKey: Self.segmentSeconds,
                AVVideoAllowFrameReorderingKey: false,
                AVVideoExpectedSourceFrameRateKey: 30,
            ],
        ])
        videoInput.expectsMediaDataInRealTime = true

        audioInput = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC,
            AVNumberOfChannelsKey: 1,
            AVSampleRateKey: 44_100,
            AVEncoderBitRateKey: 64_000,
        ])
        audioInput.expectsMediaDataInRealTime = true

        super.init()
        guard writer.canAdd(videoInput), writer.canAdd(audioInput) else {
            throw NSError(domain: "WitnessRecord", code: 40,
                          userInfo: [NSLocalizedDescriptionKey: "Live writer rejected inputs"])
        }
        writer.add(videoInput)
        writer.add(audioInput)
        writer.delegate = self
    }

    /// The stream's frame size: shorter side 720, aspect kept, both even.
    static func streamSize(sourceWidth: Int, sourceHeight: Int) -> (width: Int, height: Int) {
        let short = max(1, min(sourceWidth, sourceHeight))
        let scale = min(1.0, 720.0 / Double(short))
        return (Int((Double(sourceWidth) * scale) / 2) * 2,
                Int((Double(sourceHeight) * scale) / 2) * 2)
    }

    func append(_ sampleBuffer: CMSampleBuffer, isVideo: Bool) {
        guard !failed else { return }
        if writer.status == .unknown {
            guard isVideo else { return }
            let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
            writer.initialSegmentStartTime = pts
            guard writer.startWriting() else { fail("startWriting"); return }
            writer.startSession(atSourceTime: pts)
        }
        guard writer.status == .writing else {
            if writer.status == .failed { fail("status failed") }
            return
        }
        let input = isVideo ? videoInput : audioInput
        // Real-time: drop rather than queue. A dropped live frame costs a
        // stutter for viewers; queueing would cost the main recording.
        if input.isReadyForMoreMediaData { input.append(sampleBuffer) }
    }

    /// Flushes the last partial segment, then calls back.
    func finish(completion: @escaping () -> Void) {
        guard writer.status == .writing else { completion(); return }
        videoInput.markAsFinished()
        audioInput.markAsFinished()
        writer.finishWriting(completionHandler: completion)
    }

    private func fail(_ why: String) {
        failed = true
        let detail = "\(why): \(writer.error?.localizedDescription ?? "unknown")"
        Task { await EventLogger.shared.log("realtime.segmenter_failed", detail: detail) }
    }

    // MARK: AVAssetWriterDelegate

    func assetWriter(_ writer: AVAssetWriter,
                     didOutputSegmentData segmentData: Data,
                     segmentType: AVAssetSegmentType,
                     segmentReport: AVAssetSegmentReport?) {
        switch segmentType {
        case .initialization:
            onSegment?(segmentData, true, Self.codecsString(fromInit: segmentData), nil)
        case .separable:
            let dur = segmentReport?.trackReports.first(where: { $0.mediaType == .video })?.duration.seconds
            onSegment?(segmentData, false, nil, dur)
        @unknown default:
            break
        }
    }

    /// RFC 6381 codecs string for MSE, read from the init segment's avcC box
    /// so it matches whatever profile and level the encoder actually chose.
    /// Audio is listed only if the init segment really has an AAC track
    /// (no microphone means no track, and MSE rejects a codec it can't find).
    static func codecsString(fromInit data: Data) -> String {
        let bytes = [UInt8](data)
        func find(_ tag: String) -> Int? {
            let t = Array(tag.utf8)
            guard bytes.count > 8 else { return nil }
            for i in 0..<(bytes.count - 8) where Array(bytes[i..<i + 4]) == t { return i }
            return nil
        }
        var codecs: [String] = []
        if let i = find("avcC") {
            // avcC payload: version, profile, compatibility, level
            codecs.append(String(format: "avc1.%02x%02x%02x", bytes[i + 5], bytes[i + 6], bytes[i + 7]))
        }
        if find("mp4a") != nil { codecs.append("mp4a.40.2") }
        return codecs.isEmpty ? "avc1.640028" : codecs.joined(separator: ",")
    }
}
