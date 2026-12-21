import FetchShared
import SwiftUI

/// Ask a helper, on the Apple TV, as the Android TV's `HelpSessionController`: Get help (Settings ›
/// Check everything) asks the paired Fetch website for a short code; whoever types it there sees
/// this Apple TV's Check everything report and may change the open profile's settings and addons
/// for up to an hour. Only this Apple TV starts it, and Stop ends it at once.
///
/// While it is open this asks the website every few seconds who is helping and whether they
/// changed anything; a change is synced straight away, so the helper sees it take effect.
@MainActor
final class HelpSession: ObservableObject {
    static let shared = HelpSession()

    enum State: Equatable {
        case off
        case starting
        /// The code is out; nobody has typed it yet.
        case waiting(code: String, helpUrl: String?, expiresAt: Date)
        case connected(helper: String, expiresAt: Date)
        case stopping
        case failed

        var isOpen: Bool {
            switch self {
            case .waiting, .connected: return true
            default: return false
            }
        }

        var expiresAt: Date? {
            switch self {
            case let .waiting(_, _, date), let .connected(_, date): return date
            default: return nil
            }
        }
    }

    @Published private(set) var state: State = .off

    private var pollTask: Task<Void, Never>?
    private var lastChangedAt: String?
    private var latestRows: [HelpReportRowSummary] = []
    private var sentRows: [HelpReportRowSummary]?

    /// Asks the website for a code for the open profile, sending Check everything's [rows] with it.
    func start(store: AddonStore, rows: [HelpReportRowSummary]) {
        guard state == .off || state == .failed else { return }
        latestRows = rows
        state = .starting
        Task {
            do {
                let started = try await store.kit.startHelpSession(rows: rows, appVersion: AddonStore.appVersion)
                // Stop pressed while the code was on its way: end it on the website too.
                guard state == .starting else {
                    try? await store.kit.stopHelpSession()
                    return
                }
                lastChangedAt = nil
                sentRows = rows
                let expires = Self.date(started.expiresAt) ?? Date().addingTimeInterval(3600)
                if let helper = started.helperName {
                    state = .connected(helper: helper, expiresAt: expires)
                } else {
                    state = .waiting(code: started.code ?? "", helpUrl: started.helpUrl, expiresAt: expires)
                }
                await sendReport(store: store)
                poll(store: store, every: Int(started.pollIntervalSec))
            } catch {
                if state == .starting { state = .failed }
            }
        }
    }

    /// Stop: tried again while the website can't be reached, since the helper keeps their way in
    /// until it hears; the hour running out ends it there too.
    func stop(store: AddonStore) {
        guard state.isOpen || state == .starting else {
            if state == .failed { state = .off }
            return
        }
        let endsAt = state.expiresAt ?? Date().addingTimeInterval(3600)
        pollTask?.cancel()
        pollTask = nil
        state = .stopping
        Task {
            var wait: UInt64 = 2
            while true {
                do {
                    try await store.kit.stopHelpSession()
                    break
                } catch {
                    if Date() >= endsAt { break }
                    try? await Task.sleep(nanoseconds: wait * 1_000_000_000)
                    wait = min(wait * 2, 30)
                }
            }
            if state == .stopping { state = .off }
        }
    }

    /// Check everything changed: the helper sees it the next time their page asks.
    func update(store: AddonStore, rows: [HelpReportRowSummary]) {
        latestRows = rows
        guard state.isOpen else { return }
        Task { await sendReport(store: store) }
    }

    private func sendReport(store: AddonStore) async {
        let rows = latestRows
        guard state.isOpen, sentRows.map({ Self.same($0, rows) }) != true else { return }
        // One that fails goes at the next check.
        if (try? await store.kit.sendHelpReportNow(rows: rows, appVersion: AddonStore.appVersion)) != nil {
            sentRows = rows
        }
    }

    private func poll(store: AddonStore, every seconds: Int) {
        pollTask?.cancel()
        pollTask = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(max(seconds, 3)) * 1_000_000_000)
                guard !Task.isCancelled, state.isOpen else { return }
                if let expires = state.expiresAt, expires <= Date() {
                    state = .off
                    return
                }
                // A failed check is tried again next time; the hour still ends it.
                guard let session = try? await store.kit.loadHelpSession() else { continue }
                guard state.isOpen else { return }
                guard session.open else {
                    state = .off
                    return
                }
                let expires = Self.date(session.expiresAt) ?? state.expiresAt ?? Date()
                if let helper = session.helperName {
                    state = .connected(helper: helper, expiresAt: expires)
                } else if case let .waiting(code, url, _) = state {
                    state = .waiting(code: code, helpUrl: url, expiresAt: expires)
                }
                if let changed = session.changedAt, changed != lastChangedAt {
                    lastChangedAt = changed
                    // Pull what the helper changed now, not at the next minute's sync.
                    await store.syncAccount()
                }
                await sendReport(store: store)
            }
        }
    }

    private static func same(_ a: [HelpReportRowSummary], _ b: [HelpReportRowSummary]) -> Bool {
        a.count == b.count && zip(a, b).allSatisfy { $0.key == $1.key && $0.tone == $1.tone && $0.title == $1.title && $0.detail == $1.detail }
    }

    private static func date(_ text: String?) -> Date? {
        guard let text else { return nil }
        let precise = ISO8601DateFormatter()
        precise.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return precise.date(from: text) ?? ISO8601DateFormatter().date(from: text)
    }
}

/// While someone helps from the Fetch website, a line at the top of every tab says who, and
/// where to stop it.
struct HelperBanner: View {
    @ObservedObject private var session = HelpSession.shared

    var body: some View {
        if case let .connected(helper, _) = session.state {
            Text(tr("%@ is helping with this TV · Stop in Settings › Check everything", helper))
                .font(.callout)
                .padding(.horizontal, 30)
                .padding(.vertical, 12)
                .background(.regularMaterial, in: Capsule())
                .padding(.top, 20)
                .allowsHitTesting(false)
        }
    }
}
