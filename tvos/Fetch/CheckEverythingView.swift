import CoreImage.CIFilterBuiltins
import FetchShared
import SwiftUI
import UIKit

/// Settings › Check everything (#1644), as on the Android TV: one row per thing that can quietly
/// stop Fetch working, green when it's fine and amber when it needs you, said in a plain sentence
/// with one thing to do about it. Everything is checked when the page opens, and again on a row's
/// Try again. Get help shares the rows with a helper on the Fetch website; the diagnostics code
/// carries them to a phone.
struct CheckEverythingView: View {
    @EnvironmentObject private var store: AddonStore
    @ObservedObject private var help = HelpSession.shared

    enum Tone: String { case good, attention, checking }

    struct Row: Identifiable {
        let key: String
        let title: String
        var tone: Tone
        var detail: String
        var id: String { key }
    }

    @State private var sources = Row(key: "sources", title: tr("Sources"), tone: .checking, detail: tr("Checking…"))
    @State private var sync = Row(key: "sync", title: tr("Website sync"), tone: .checking, detail: tr("Checking…"))
    @State private var servers: Row?
    @State private var trackers: Row?
    @State private var storage = Row(key: "storage", title: tr("Storage"), tone: .checking, detail: tr("Checking…"))
    @State private var clock = Row(key: "clock", title: tr("TV clock"), tone: .checking, detail: tr("Checking…"))
    @State private var showingDiagnostics = false

    private var rows: [Row] { [sources, sync, servers, trackers, storage, clock].compactMap { $0 } }

    var body: some View {
        List {
            Section {
                ForEach(rows) { row in
                    Button {
                        act(on: row)
                    } label: {
                        CheckRowLabel(row: row)
                    }
                    .disabled(row.tone == .checking)
                }
            } footer: {
                Text("Green means it’s fine. Amber means it needs you: select the row to fix it.")
            }
            if store.kit.helpAvailable {
                HelpSection(rows: reportRows)
            }
            Section {
                Button("Copy diagnostics to your phone") { showingDiagnostics = true }
            }
        }
        .navigationTitle("Check everything")
        .task { await checkAll() }
        .onChange(of: rows.map { "\($0.key)\($0.tone)\($0.detail)" }) { _, _ in
            help.update(store: store, rows: reportRows)
        }
        .sheet(isPresented: $showingDiagnostics) {
            DiagnosticsCode(report: diagnosticsReport)
        }
    }

    // MARK: - Checks

    private func checkAll() async {
        async let a: Void = checkSources()
        async let b: Void = checkSync()
        async let c: Void = checkServers()
        async let d: Void = checkTrackers()
        async let e: Void = checkClock()
        checkStorage()
        _ = await (a, b, c, d, e)
    }

    private func checkSources() async {
        sources.tone = .checking
        sources.detail = tr("Checking…")
        guard let result = try? await store.kit.checkSourcesNow() else {
            sources.tone = .attention
            sources.detail = tr("Fetch couldn’t check your sources.")
            return
        }
        if result.count == 0 {
            sources.tone = .attention
            sources.detail = tr("No sources yet. Add one in Addons.")
        } else if result.failing.isEmpty {
            sources.tone = .good
            sources.detail = trCount("All %ld of your sources are answering.", Int(result.count))
        } else {
            sources.tone = .attention
            sources.detail = result.failing.map { tr("%@ isn’t answering.", $0) }.joined(separator: " ")
        }
    }

    private func checkSync() async {
        guard store.isPaired else {
            sync.tone = store.signedOutNotice ? .attention : .good
            sync.detail = store.signedOutNotice ? tr("Your website signed this TV out.") : tr("Not set up on this TV.")
            return
        }
        sync.tone = .checking
        sync.detail = tr("Checking…")
        await store.syncAccount()
        if !store.isPaired {
            sync.tone = .attention
            sync.detail = tr("Your website signed this TV out.")
        } else if store.syncError != nil {
            sync.tone = .attention
            sync.detail = tr("Fetch couldn’t reach your website.")
        } else {
            sync.tone = .good
            sync.detail = tr("Up to date with your Fetch website.")
        }
    }

    private func checkServers() async {
        guard store.kit.mediaServers().contains(where: { $0.enabled }) else {
            servers = nil
            return
        }
        servers = Row(key: "servers", title: tr("Media servers"), tone: .checking, detail: tr("Checking…"))
        let result = (try? await store.kit.checkMediaServersNow()) ?? []
        let failing = result.filter { !$0.ok }
        servers?.tone = failing.isEmpty ? .good : .attention
        servers?.detail = failing.isEmpty
            ? tr("Your media servers are answering.")
            : failing.map { tr("%@ isn’t answering.", $0.name) }.joined(separator: " ")
    }

    private func checkTrackers() async {
        trackers = Row(key: "trackers", title: tr("Trackers"), tone: .checking, detail: tr("Checking…"))
        let result = (try? await store.kit.checkTrackersNow()) ?? []
        guard !result.isEmpty else {
            trackers = nil
            return
        }
        let problems = result.compactMap { tracker -> String? in
            switch tracker.status {
            case "signedOut": // the kit's TRACKER_CHECK_SIGNED_OUT
                return tr("%@ signed this TV out. Sign in again in Settings.", tracker.service)
            case "unreachable": // TRACKER_CHECK_UNREACHABLE
                return tr("Fetch couldn’t reach %@.", tracker.service)
            default: return nil
            }
        }
        trackers?.tone = problems.isEmpty ? .good : .attention
        trackers?.detail = problems.isEmpty ? tr("Your trackers are answering.") : problems.joined(separator: " ")
    }

    private func checkStorage() {
        let folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first ?? URL(fileURLWithPath: NSTemporaryDirectory())
        // tvOS has no "important usage" capacity key, only the plain free-space figure.
        guard let values = try? folder.resourceValues(forKeys: [.volumeAvailableCapacityKey]),
              let capacity = values.volumeAvailableCapacity
        else {
            storage.tone = .good
            storage.detail = tr("Fetch couldn’t read the free space.")
            return
        }
        let free = Int64(capacity)
        let amount = ByteCountFormatter.string(fromByteCount: free, countStyle: .file)
        if store.kit.isStorageLow(freeBytes: free) {
            storage.tone = .attention
            storage.detail = tr("Your TV is nearly full: %@ free. Films can stutter and progress may not save.", amount)
        } else {
            storage.tone = .good
            storage.detail = tr("%@ free.", amount)
        }
    }

    /// Compares this Apple TV's clock with the Date of a server Fetch can always reach.
    private func checkClock() async {
        clock.tone = .checking
        clock.detail = tr("Checking…")
        var request = URLRequest(url: URL(string: "https://api.github.com/")!)
        request.httpMethod = "HEAD"
        request.cachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        request.timeoutInterval = 15
        let started = Date()
        do {
            let (_, response) = try await URLSession.shared.data(for: request)
            let roundTrip = Date().timeIntervalSince(started)
            guard let header = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Date"),
                  let server = Self.httpDate.date(from: header)
            else {
                clockUnreachable()
                return
            }
            let result = store.kit.clockCheck(
                deviceNowMs: Int64(Date().timeIntervalSince1970 * 1000),
                serverDateMs: Int64(server.timeIntervalSince1970 * 1000),
                roundTripMs: Int64(roundTrip * 1000)
            )
            if result.skewMs == 0 {
                clock.tone = .good
                clock.detail = tr("The TV’s clock is right.")
                return
            }
            let amount: String
            switch result.unit {
            case "days": amount = trCount("%ld days", Int(result.amount))
            case "hours": amount = trCount("%ld hours", Int(result.amount))
            default: amount = trCount("%ld minutes", Int(result.amount))
            }
            clock.tone = .attention
            clock.detail = result.skewMs > 0
                ? tr("The TV’s clock is %@ fast. Sources and sign-ins can fail when it’s wrong.", amount)
                : tr("The TV’s clock is %@ slow. Sources and sign-ins can fail when it’s wrong.", amount)
        } catch let error as URLError where error.code == .serverCertificateNotYetValid || error.code == .serverCertificateHasBadDate {
            // A certificate "not valid yet" or "expired" is how a far-out clock shows up first.
            clock.tone = .attention
            clock.detail = tr("The TV’s clock looks badly wrong, so secure sites won’t open.")
        } catch {
            clockUnreachable()
        }
    }

    private func clockUnreachable() {
        clock.tone = .attention
        clock.detail = tr("Fetch couldn’t check the clock. Your internet may be down.")
    }

    private static let httpDate: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "GMT")
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return formatter
    }()

    /// A row's one thing to do: Addons for sources, Try again for the rest.
    private func act(on row: Row) {
        switch row.key {
        case "sources" where row.tone == .attention && sources.detail == tr("No sources yet. Add one in Addons."):
            store.tab = .addons
        case "sources": Task { await checkSources() }
        case "sync": Task { await checkSync() }
        case "servers": Task { await checkServers() }
        case "trackers": Task { await checkTrackers() }
        case "storage": checkStorage()
        default: Task { await checkClock() }
        }
    }

    // MARK: - Reports

    private var reportRows: [HelpReportRowSummary] {
        rows.map { HelpReportRowSummary(key: $0.key, tone: $0.tone.rawValue, title: $0.title, detail: $0.detail) }
    }

    /// The report a problem needs, left in English as a log is, and without any address or key.
    private var diagnosticsReport: String {
        let device = UIDevice.current
        var lines = [
            "Fetch \(AddonStore.appVersion) (Apple TV)",
            "\(device.model), \(device.systemName) \(device.systemVersion)",
        ]
        lines += rows.map { "\($0.key): \($0.tone.rawValue)" }
        return lines.joined(separator: "\n")
    }
}

private struct CheckRowLabel: View {
    let row: CheckEverythingView.Row

    var body: some View {
        HStack(alignment: .top, spacing: 30) {
            Group {
                switch row.tone {
                case .good: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                case .attention: Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                case .checking: ProgressView()
                }
            }
            .frame(width: 50)
            VStack(alignment: .leading, spacing: 6) {
                Text(row.title)
                Text(row.detail).font(.callout).foregroundStyle(.secondary)
            }
            Spacer()
            Text(row.tone == .good ? tr("Fine") : row.tone == .attention ? tr("Needs you") : tr("Checking…"))
                .font(.callout)
                .foregroundStyle(row.tone == .attention ? .orange : .secondary)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Ask a helper: Get help, the code while nobody has typed it, who is helping, and Stop.
private struct HelpSection: View {
    @EnvironmentObject private var store: AddonStore
    @ObservedObject private var help = HelpSession.shared
    let rows: [HelpReportRowSummary]

    var body: some View {
        Section {
            switch help.state {
            case .off:
                Button("Get help") { help.start(store: store, rows: rows) }
            case .starting:
                LabeledContent("Getting a code…") { ProgressView() }
            case let .waiting(code, url, _):
                Button {
                    help.stop(store: store)
                } label: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(code).font(.title2.monospacedDigit())
                        Text(url.map { tr("Your code is %@. Your helper types it at %@. It works for an hour; select to stop.", code, $0) }
                            ?? tr("Your code is %@. Your helper types it on the Fetch website, under Help. It works for an hour; select to stop.", code))
                            .font(.callout).foregroundStyle(.secondary)
                    }
                }
            case let .connected(helper, _):
                Button {
                    help.stop(store: store)
                } label: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Stop")
                        Text(tr("%@ is helping. They can change settings and turn addons on or off. Select to stop.", helper))
                            .font(.callout).foregroundStyle(.secondary)
                    }
                }
            case .stopping:
                LabeledContent("Ending help…") { ProgressView() }
            case .failed:
                Button("Couldn’t get a code. Check the internet and try again.") { help.start(store: store, rows: rows) }
            }
        } header: {
            Text("Ask a helper")
        } footer: {
            Text("Someone you trust can see this screen and fix things from the Fetch website, for an hour or until you stop it.")
        }
    }
}

/// The diagnostics as a QR code of plain text: the phone's camera reads it and offers to copy it,
/// ready to paste into a report. The same text is shown under it.
private struct DiagnosticsCode: View {
    @Environment(\.dismiss) private var dismiss
    let report: String

    var body: some View {
        VStack(spacing: 40) {
            Text("Copy diagnostics to your phone").font(.title2)
            Text("Scan the code with your phone’s camera.").foregroundStyle(.secondary)
            if let image = Self.qrCode(report) {
                Image(uiImage: image)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: 420, height: 420)
                    .accessibilityLabel(tr("Copy diagnostics to your phone"))
            }
            Text(report).font(.caption.monospaced()).foregroundStyle(.secondary)
            Button("Close") { dismiss() }
        }
        .padding(60)
    }

    private static func qrCode(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let image = CIContext().createCGImage(output, from: output.extent)
        else { return nil }
        return UIImage(cgImage: image)
    }
}
