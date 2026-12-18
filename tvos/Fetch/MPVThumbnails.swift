import Combine
import CoreGraphics
import Foundation
import Libmpv

/// Thumbnails while scrubbing in mpv, as the Android TV's seek thumbnails: a second, silent mpv
/// opens the same link, decodes the keyframe nearest the scrub point on the CPU and draws it
/// small with mpv's software renderer. Made on the first scrub of a video and closed with the
/// player. Not for live channels or HLS and DASH streams, as on the Android TV.
@MainActor
final class ScrubThumbnails: ObservableObject {
    /// The last frame drawn, and the time it was asked for.
    @Published private(set) var image: CGImage?
    @Published private(set) var imageTime: Double?

    private var thumbnailer: MPVThumbnailer?
    private var failed = false

    /// Whether [url] gets thumbnails: not a live channel, and not a stream of short segments
    /// (HLS or DASH), whose keyframes are costly to reach.
    static func supports(_ url: URL, live: Bool) -> Bool {
        guard !live else { return false }
        // The whole link, so a manifest named in the query (/play?file=x.mpd) counts too.
        let link = url.absoluteString.lowercased()
        return !link.contains(".m3u8") && !link.contains(".mpd")
    }

    /// Asks for the frame at [seconds] of [url]; only the latest ask is drawn.
    func request(_ seconds: Double, of url: URL) {
        guard !failed else { return }
        if thumbnailer == nil {
            let made = MPVThumbnailer { [weak self] image, time in
                self?.image = image
                self?.imageTime = time
            }
            guard made.start(url: url) else {
                failed = true
                return
            }
            thumbnailer = made
        }
        thumbnailer?.request(seconds)
    }

    func close() {
        thumbnailer?.close()
        thumbnailer = nil
        image = nil
        imageTime = nil
    }
}

/// The second mpv. Everything that touches it runs on [queue]; frames go to [onFrame] on main.
final class MPVThumbnailer {
    static let width = 384
    static let height = 216
    private static let stride = width * 4

    private let queue = DispatchQueue(label: "mpv-thumbnails", qos: .utility)
    private let onFrame: @MainActor (CGImage, Double) -> Void
    // Only touched on [queue].
    private var mpv: OpaquePointer?
    private var render: OpaquePointer?
    private var buffer: UnsafeMutableRawPointer?
    private var loaded = false
    /// The time of the seek mpv is working on, and the one asked for since.
    private var seeking: Double?
    private var wanted: Double?

    init(onFrame: @escaping @MainActor (CGImage, Double) -> Void) {
        self.onFrame = onFrame
    }

    func start(url: URL) -> Bool {
        queue.sync { open(url: url) }
    }

    func request(_ seconds: Double) {
        queue.async { [self] in
            wanted = seconds
            seekIfIdle()
        }
    }

    /// Frees mpv on [queue]; the strong capture keeps this alive until then.
    func close() {
        queue.async { [self] in
            if let render {
                mpv_render_context_set_update_callback(render, nil, nil)
                mpv_render_context_free(render)
            }
            render = nil
            if let mpv {
                mpv_set_wakeup_callback(mpv, nil, nil)
                mpv_terminate_destroy(mpv)
            }
            mpv = nil
            buffer?.deallocate()
            buffer = nil
        }
    }

    private func open(url: URL) -> Bool {
        guard let handle = mpv_create() else { return false }
        let options: [(String, String)] = [
            ("vo", "libmpv"),
            ("hwdec", "no"),
            ("aid", "no"),
            ("sid", "no"),
            ("pause", "yes"),
            ("keep-open", "yes"),
            ("hr-seek", "no"),
            ("cache", "no"),
            ("demuxer-max-bytes", "8MiB"),
            ("demuxer-readahead-secs", "0"),
            ("sub-auto", "no"),
            ("audio-file-auto", "no"),
            ("osd-level", "0"),
            ("vd-lavc-skiploopfilter", "all"),
            ("vd-lavc-fast", "yes"),
            ("sws-fast", "yes"),
            ("sw-fast", "yes"),
        ]
        for (name, value) in options {
            mpv_set_option_string(handle, name, value)
        }
        guard mpv_initialize(handle) >= 0 else {
            mpv_terminate_destroy(handle)
            return false
        }
        var context: OpaquePointer?
        let created = "sw".withCString { api -> Int32 in
            var params = [
                mpv_render_param(type: MPV_RENDER_PARAM_API_TYPE, data: UnsafeMutableRawPointer(mutating: api)),
                mpv_render_param(type: MPV_RENDER_PARAM_INVALID, data: nil),
            ]
            return mpv_render_context_create(&context, handle, &params)
        }
        guard created >= 0, let context else {
            mpv_terminate_destroy(handle)
            return false
        }
        mpv = handle
        render = context
        buffer = UnsafeMutableRawPointer.allocate(byteCount: Self.stride * Self.height, alignment: 64)
        let me = Unmanaged.passUnretained(self).toOpaque()
        mpv_render_context_set_update_callback(context, { context in
            guard let context else { return }
            let thumbnailer = Unmanaged<MPVThumbnailer>.fromOpaque(context).takeUnretainedValue()
            // Not from the callback itself: mpv's render calls go on the render queue.
            thumbnailer.queue.async { thumbnailer.drawIfNew() }
        }, me)
        mpv_set_wakeup_callback(handle, { context in
            guard let context else { return }
            let thumbnailer = Unmanaged<MPVThumbnailer>.fromOpaque(context).takeUnretainedValue()
            thumbnailer.queue.async { thumbnailer.readEvents() }
        }, me)
        command(["loadfile", url.absoluteString, "replace"])
        return true
    }

    private func readEvents() {
        guard let mpv else { return }
        while let event = mpv_wait_event(mpv, 0) {
            let id = event.pointee.event_id
            if id == MPV_EVENT_NONE || id == MPV_EVENT_SHUTDOWN { break }
            if id == MPV_EVENT_FILE_LOADED {
                loaded = true
                seekIfIdle()
            }
        }
    }

    /// Starts the latest asked-for seek once mpv isn't busy with one.
    private func seekIfIdle() {
        guard loaded, seeking == nil, let target = wanted else { return }
        wanted = nil
        seeking = target
        command(["seek", String(format: "%.2f", target), "absolute+keyframes"])
    }

    private func drawIfNew() {
        guard let render, let buffer else { return }
        let flags = mpv_render_context_update(render)
        guard flags & UInt64(MPV_RENDER_UPDATE_FRAME.rawValue) != 0 else { return }
        var size: [Int32] = [Int32(Self.width), Int32(Self.height)]
        var stride = Self.stride
        let drawn: Int32 = size.withUnsafeMutableBufferPointer { sizePointer in
            "rgb0".withCString { format in
                withUnsafeMutablePointer(to: &stride) { stridePointer in
                    var params = [
                        mpv_render_param(type: MPV_RENDER_PARAM_SW_SIZE, data: UnsafeMutableRawPointer(sizePointer.baseAddress)),
                        mpv_render_param(type: MPV_RENDER_PARAM_SW_FORMAT, data: UnsafeMutableRawPointer(mutating: format)),
                        mpv_render_param(type: MPV_RENDER_PARAM_SW_STRIDE, data: UnsafeMutableRawPointer(stridePointer)),
                        mpv_render_param(type: MPV_RENDER_PARAM_SW_POINTER, data: buffer),
                        mpv_render_param(type: MPV_RENDER_PARAM_INVALID, data: nil),
                    ]
                    return mpv_render_context_render(render, &params)
                }
            }
        }
        // A frame before the first seek is the file's opening one: not asked for.
        guard drawn >= 0, let time = seeking else { return }
        seeking = nil
        if let image = makeImage(from: buffer) {
            let deliver = onFrame
            DispatchQueue.main.async { MainActor.assumeIsolated { deliver(image, time) } }
        }
        seekIfIdle()
    }

    private func makeImage(from buffer: UnsafeMutableRawPointer) -> CGImage? {
        let data = Data(bytes: buffer, count: Self.stride * Self.height)
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        // "rgb0": red first, then green and blue, then a byte to ignore.
        return CGImage(
            width: Self.width, height: Self.height,
            bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: Self.stride,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
            provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent
        )
    }

    private func command(_ args: [String]) {
        guard let mpv else { return }
        var cStrings: [UnsafeMutablePointer<CChar>?] = args.map { strdup($0) }
        cStrings.append(nil)
        defer { cStrings.forEach { free($0) } }
        cStrings.withUnsafeMutableBufferPointer { pointer in
            pointer.baseAddress!.withMemoryRebound(to: UnsafePointer<CChar>?.self, capacity: pointer.count) {
                _ = mpv_command_async(mpv, 0, $0)
            }
        }
    }
}
