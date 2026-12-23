import FetchShared
import SwiftUI

/// Settings › Advanced, the Android TV's Advanced page as far as it applies here: how long to
/// wait for an addon's sources, and clearing Continue Watching's cached art and episode lists.
/// Kept on this Apple TV.
struct AdvancedSettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var timeoutSeconds: Int32 = 25
    @State private var skipSlow = false
    @State private var confirmClear = false
    @State private var cleared = false
    @ObservedObject private var speedTest = SpeedTestModel.shared

    var body: some View {
        List {
            ExperienceModeSection()
            // Essential mode keeps only the way back.
            if !store.isEssential { tuning }
        }
        .navigationTitle("Advanced")
        .onAppear {
            timeoutSeconds = store.kit.addonTimeoutSeconds
            skipSlow = store.kit.skipSlowAddons
        }
        .alert("Clear the Continue Watching cache?", isPresented: $confirmClear) {
            Button("Clear", role: .destructive) {
                store.kit.clearContinueWatchingCache()
                store.refreshProgress()
                cleared = true
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Artwork and details are fetched again the next time Home loads. Your progress is kept.")
        }
    }

    @ViewBuilder
    private var tuning: some View {
        Section {
            Toggle(isOn: Binding(get: { skipSlow }, set: { on in
                skipSlow = on
                store.kit.chooseSkipSlowAddons(skip: on)
            })) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Don’t wait for slow addons")
                    Text(tr("Give up on an addon after %@ s. Results come faster, but slow addons may be left out.", String(store.kit.fastAddonTimeoutSeconds)))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Picker(selection: Binding(get: { timeoutSeconds }, set: { seconds in
                timeoutSeconds = seconds
                store.kit.chooseAddonTimeout(seconds: seconds)
            })) {
                ForEach(store.kit.addonTimeoutOptions.map(\.int32Value), id: \.self) { seconds in
                    Text(timeoutLabel(seconds)).tag(seconds)
                }
            } label: {
                Text("Addon timeout")
            }
            .disabled(skipSlow)
        } header: {
            Text("Addons")
        } footer: {
            if skipSlow {
                Text("Turn off “Don’t wait for slow addons” to set your own timeout.")
            } else {
                Text("How long to wait for each addon’s streams, catalogs and details before giving up on it")
            }
        }
        Section {
            if let link = LastPlayedStream.link, let url = URL(string: link) {
                Button {
                    speedTest.run(url)
                } label: {
                    HStack {
                        Text(speedTest.running ? "Measuring Baseline…" : "Run Last Played Stream Speed Test")
                        if speedTest.running {
                            Spacer()
                            ProgressView()
                        }
                    }
                }
                .disabled(speedTest.running)
                if let host = url.host {
                    LabeledContent { EmptyView() } label: { Text(tr("Server: %@", host)) }
                }
                if let bitrate = speedTest.bitrate(for: link) {
                    LabeledContent { EmptyView() } label: { Text(tr("Average Video Bitrate: %@", Self.mbps(Double(bitrate) / 1_000_000))) }
                }
                if speedTest.link == link, speedTest.running || speedTest.mbps != nil {
                    LabeledContent {
                        if let mbps = speedTest.mbps, !speedTest.running {
                            Text(verbatim: Self.mbps(mbps))
                        } else {
                            ProgressView()
                        }
                    } label: {
                        Text("Standard Single Connection (Baseline)")
                    }
                    if speedTest.mbps == 0, !speedTest.running {
                        Text("Connection failed. The last played stream link may have expired or is unreachable. Please play the video again and retry.")
                            .foregroundStyle(.red)
                    }
                }
            } else {
                Text("No playback recorded. Play a video to run diagnostic tests on its host.")
                    .foregroundStyle(.secondary)
            }
        } header: {
            Text("Network tests")
        }
        Section {
            Button("Clear Continue Watching cache") { confirmClear = true }
            if cleared {
                Text("Cache cleared").foregroundStyle(.secondary)
            }
        } header: {
            Text("Cache")
        } footer: {
            Text("Remove cached thumbnails, titles, and enrichment data for Continue Watching")
        }
    }

    /// Megabits a second, one decimal under 10, as the Android TV's settings write them.
    private static func mbps(_ value: Double) -> String {
        tr("%@ Mbps", String(format: value < 10 ? "%.1f" : "%.0f", value))
    }

    private func timeoutLabel(_ seconds: Int32) -> String {
        seconds == store.kit.defaultAddonTimeoutSeconds
            ? tr("%@ s (default)", String(seconds))
            : tr("%@ s", String(seconds))
    }
}

/// Essential or Advanced, the profile's synced Experience mode: Essential hides the settings for
/// tuning, here and in Settings, without changing any (docs/essential-mode.md).
private struct ExperienceModeSection: View {
    @EnvironmentObject private var store: AddonStore
    @State private var confirming = false
    @State private var saving = false
    @State private var saveFailed = false

    var body: some View {
        let essential = store.isEssential
        Section {
            LabeledContent(tr("Experience mode"), value: tr(essential ? "Essential" : "Advanced"))
            Button(tr(essential ? "Show advanced settings" : "Hide advanced settings")) { confirming = true }
                .disabled(saving)
        } footer: {
            Text(tr(essential
                ? "Show full layout, plug-in, integration, catalog, Home folder, and tuning settings."
                : "Hide advanced setup surfaces without changing your saved values."))
        }
        .alert(tr(essential ? "Show advanced settings?" : "Hide advanced settings?"), isPresented: $confirming) {
            Button(tr(essential ? "Show advanced settings" : "Hide advanced settings")) { save(!essential) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(tr(essential
                ? "This reveals the full settings surface, including advanced setup, catalog, Home folder, and tuning controls."
                : "Advanced setup surfaces will be hidden, but your saved settings stay unchanged. You can switch back anytime."))
        }
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    private func save(_ essential: Bool) {
        saving = true
        Task {
            let saved = (try? await store.kit.saveEssential(essential)) ?? false
            saving = false
            if saved { store.refreshProgress() } else { saveFailed = true }
        }
    }
}

/// The speed test's state, kept while the app runs so leaving Settings doesn't stop or forget
/// it, as the Android TV keeps its test in the view model (#888).
@MainActor
final class SpeedTestModel: ObservableObject {
    static let shared = SpeedTestModel()

    /// The link the result is for.
    @Published private(set) var link: String?
    @Published private(set) var running = false
    /// Megabits a second over one connection; 0 when the link couldn't be read.
    @Published private(set) var mbps: Double?
    /// The file's size, by link, for its average bitrate.
    @Published private var sizes: [String: Int64] = [:]
    private var task: Task<Void, Never>?

    func run(_ url: URL) {
        guard !running else { return }
        let link = url.absoluteString
        self.link = link
        mbps = nil
        running = true
        task = Task {
            // Asked again after a failed lookup (0), so the bitrate can still show.
            if (sizes[link] ?? 0) <= 0 { sizes[link] = await StreamSpeedMeasurement.contentLength(url) }
            let result = await StreamSpeedMeasurement.run(url)
            mbps = result
            running = false
        }
    }

    /// The average bitrate of [link] in bits a second, once its size is known and it has played long enough to know its length.
    func bitrate(for link: String) -> Int64? {
        guard let size = sizes[link] else {
            Task { await loadSize(link) }
            return nil
        }
        return SpeedTests.shared.averageBitrate(contentLength: size, durationMs: LastPlayedStream.durationMs)?.int64Value
    }

    private var asked = Set<String>()

    private func loadSize(_ link: String) async {
        guard !asked.contains(link), let url = URL(string: link) else { return }
        asked.insert(link)
        sizes[link] = await StreamSpeedMeasurement.contentLength(url)
    }
}
