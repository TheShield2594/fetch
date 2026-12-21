import FetchShared
import Foundation

/// The link a player last opened and its length, for Settings › Advanced's speed test, as the
/// Android TV keeps its last stream for its diagnostics. Kept while the app runs, never written
/// down: a debrid link is as good as a password while it lasts.
enum LastPlayedStream {
    static var link: String?
    static var durationMs: Int64 = 0
}

/// One run of the Android TV's stream speed test baseline: the last played link read over one
/// connection, as both of the Apple TV's players read it, measured by the shared
/// `StreamThroughputMeter` (a warm-up left out, then up to 64 MB or 8 s). The Android TV's
/// parallel rows measure its own multi-connection reader, which neither player here has.
final class StreamSpeedMeasurement: NSObject, URLSessionDataDelegate {
    private let queue: OperationQueue = {
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        return queue
    }()
    private var session: URLSession?
    private var meter: SpeedMeter?
    private var continuation: CheckedContinuation<Double, Never>?
    private var cancelled = false
    private let started = Date()

    /// Megabits a second over one connection to [url]; 0 when it couldn't be read.
    static func run(_ url: URL) async -> Double {
        let measurement = StreamSpeedMeasurement()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                measurement.start(url, continuation)
            }
        } onCancel: {
            measurement.queue.addOperation {
                measurement.cancelled = true
                measurement.finish(0)
            }
        }
    }

    /// The file's size from a HEAD request, else a GET's Content-Length; 0 when the server doesn't say.
    static func contentLength(_ url: URL) async -> Int64 {
        var head = URLRequest(url: url)
        head.httpMethod = "HEAD"
        head.timeoutInterval = 15
        if let (_, response) = try? await URLSession.shared.data(for: head),
           let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
           response.expectedContentLength > 0 {
            return response.expectedContentLength
        }
        var get = URLRequest(url: url)
        get.timeoutInterval = 15
        // The answer's headers are enough: the body isn't read.
        guard let (bytes, response) = try? await URLSession.shared.bytes(for: get) else { return 0 }
        bytes.task.cancel()
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { return 0 }
        return max(response.expectedContentLength, 0)
    }

    private var nowMs: Int64 { Int64(Date().timeIntervalSince(started) * 1000) }

    private func start(_ url: URL, _ continuation: CheckedContinuation<Double, Never>) {
        queue.addOperation { [self] in
            if cancelled {
                continuation.resume(returning: 0)
                return
            }
            self.continuation = continuation
            let configuration = URLSessionConfiguration.ephemeral
            configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
            configuration.timeoutIntervalForRequest = 15
            let session = URLSession(configuration: configuration, delegate: self, delegateQueue: queue)
            self.session = session
            session.dataTask(with: url).resume()
            // However slow the server, the test ends.
            let limit = Double(SpeedTests.shared.testMaxMs) / 1000
            DispatchQueue.global().asyncAfter(deadline: .now() + limit) { [weak self] in
                self?.queue.addOperation { self?.stop() }
            }
        }
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            completionHandler(.cancel)
            finish(0)
            return
        }
        // The warm-up starts once the server answers, as the Android TV's: connecting isn't measured.
        meter = SpeedTests.shared.meter(startedAtMs: nowMs)
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard let meter else { return }
        if meter.add(bytes: Int64(data.count), nowMs: nowMs) { finish(meter.mbps) }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        stop()
    }

    /// The stream ended, failed or ran out of time: what was measured stands.
    private func stop() {
        // Failed or timed out before the server answered: nothing was measured.
        guard let meter else { return finish(0) }
        meter.finish(nowMs: nowMs)
        finish(meter.mbps)
    }

    private func finish(_ mbps: Double) {
        guard let continuation else { return }
        self.continuation = nil
        session?.invalidateAndCancel()
        session = nil
        continuation.resume(returning: mbps)
    }
}
