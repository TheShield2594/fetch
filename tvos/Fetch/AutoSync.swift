import FetchShared
import Foundation

/// Auto Sync in mpv, as the Android TV's "Auto Sync Subtitles": an addon's subtitle is compared
/// with a text subtitle track inside the video, which mpv plays hidden beside it, and moved to
/// match (`AutoSyncSession`, the desktop's engine). Apple's player shows only the file's own
/// subtitles, which are in time already.
///
/// This holds the comparison for the subtitle showing; the player applies what it finds.
@MainActor
final class AutoSyncRunner: ObservableObject {
    /// The Android TV's three settings (Settings › Playback), this Apple TV's own as they are each Android TV's.
    static let enabledKey = "mpv.autoSync"
    static let toleranceKey = "mpv.autoSyncToleranceMs"
    static let thoroughKey = "mpv.autoSyncThorough"

    static var isOn: Bool { UserDefaults.standard.bool(forKey: enabledKey) }
    static var toleranceMs: Int { UserDefaults.standard.integer(forKey: toleranceKey) }
    /// On until turned off.
    static var isThorough: Bool { UserDefaults.standard.object(forKey: thoroughKey) as? Bool ?? true }

    /// The delay it set, taken back when another subtitle is chosen; nil when it set none, or you moved it since.
    private(set) var appliedDelay: Double?
    /// The addon's link of the subtitle being compared, or already done.
    private var subtitle: String?
    /// Re-timed copies, by their path: the addon's link each stands for.
    private var copies: [String: String] = [:]
    /// What was found for each subtitle, for when it's chosen again.
    private var found: [String: AutoSyncOutcome] = [:]
    /// mpv's id for the video's own track being read.
    private var reference: Int?
    private var task: Task<Void, Never>?
    private weak var controller: MPVViewController?

    /// What the player does with an answer: show it, and say so when it's new.
    typealias Apply = @MainActor (AutoSyncOutcome, _ announce: Bool) -> Void

    /// The subtitle showing changed (or mpv listed its tracks again): starts comparing an addon's
    /// one that isn't done yet, and stops for anything else.
    func follow(_ tracks: [MPVTrack], extras: PlayerExtrasModel, position: @escaping @MainActor () -> Double,
                controller: MPVViewController?, resetDelay: () -> Void, say: @escaping @MainActor (String) -> Void, apply: @escaping Apply) {
        guard Self.isOn, let controller else { return }
        self.controller = controller
        let shown = tracks.first { $0.kind == .subtitle && $0.selected && $0.isExternal }?.externalUrl
        let link = shown.map { copies[$0] ?? $0 }
        guard link != subtitle else { return }
        stop()
        // A delay found for the subtitle before doesn't belong to this one.
        if appliedDelay != nil {
            appliedDelay = nil
            resetDelay()
        }
        subtitle = link
        guard let link, link.hasPrefix("http://") || link.hasPrefix("https://") else { return }
        if let known = found[link] {
            apply(known, false)
            return
        }
        let own = tracks.filter { $0.kind == .subtitle && !$0.isExternal }
        let language = extras.addonSubtitles.first { $0.url == link }?.language ?? ""
        let track = Int(AutoSyncs.shared.referenceTrack(
            tracks: own.map { AutoSyncTrack(id: Int32($0.id), codec: $0.codec, language: $0.language, forced: $0.isForced) },
            language: language
        ))
        guard track >= 0 else {
            say(tr("Sync failed: this video has no embedded subtitles to compare with."))
            return
        }
        reference = track
        task = Task { [weak self] in
            await self?.run(link, extras: extras, position: position, say: say, apply: apply)
        }
    }

    private func run(_ link: String, extras: PlayerExtrasModel, position: @escaping @MainActor () -> Double,
                     say: @escaping @MainActor (String) -> Void, apply: @escaping Apply) async {
        let session: AutoSyncSession
        do {
            session = try await extras.autoSync(url: link, thorough: Self.isThorough, toleranceMs: Self.toleranceMs)
        } catch {
            if !Task.isCancelled { say(tr(error.localizedDescription)) }
            return
        }
        guard !Task.isCancelled else { return }
        watch()
        while !Task.isCancelled, !session.finished {
            try? await Task.sleep(nanoseconds: UInt64(session.pollMs) * 1_000_000)
            guard !Task.isCancelled, let controller else { return }
            let shown = await controller.readHiddenSubtitle()
            guard !Task.isCancelled, session.observe(positionSec: position(), start: shown.start, end: shown.end, text: shown.text) else { continue }
            let outcome: AutoSyncOutcome? = await withCheckedContinuation { continuation in
                _ = session.compare { continuation.resume(returning: $0) }
            }
            guard !Task.isCancelled, let outcome else { continue }
            if outcome.failed {
                say(tr("Sync failed: Auto Sync couldn’t match this subtitle to the video."))
            } else {
                // Set first: showing it changes the tracks, and [follow] then sees it's done.
                subtitle = outcome.url
                found[outcome.url] = outcome
                apply(outcome, true)
            }
        }
        unwatch()
    }

    /// Has mpv play the video's own track hidden. Also after another subtitle was selected, which takes it off.
    func watch() {
        guard task != nil, let reference else { return }
        controller?.setHiddenSubtitle(reference)
    }

    private func unwatch() {
        task = nil
        reference = nil
        controller?.setHiddenSubtitle(nil)
    }

    /// Ends the comparison; what it already did stays.
    func stop() {
        guard let task else { return }
        task.cancel()
        unwatch()
    }

    /// You set the delay yourself: it stays, and nothing moves it again.
    func delayChosenByHand() {
        stop()
        appliedDelay = nil
    }

    func applied(delay: Double) { appliedDelay = delay }

    /// Writes [outcome]'s re-timed text to a file for mpv to load; its path, or nil when it can't be written.
    func writeCopy(of outcome: AutoSyncOutcome) -> String? {
        let file = FileManager.default.temporaryDirectory
            .appendingPathComponent("autosync-\(UUID().uuidString)")
            .appendingPathExtension(outcome.retimedExtension)
        guard (try? outcome.retimed.write(to: file, atomically: true, encoding: .utf8)) != nil else { return nil }
        copies[file.path] = outcome.url
        return file.path
    }

    /// The re-timed copies loaded so far, but [path]: one that replaces them takes them off the list.
    func copies(besides path: String) -> Set<String> { Set(copies.keys).subtracting([path]) }

    func isCopy(_ path: String) -> Bool { copies[path] != nil }

    /// The player closed.
    func close() {
        stop()
        copies.keys.forEach { try? FileManager.default.removeItem(atPath: $0) }
        copies = [:]
    }
}
