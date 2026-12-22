import FetchShared
import SwiftUI

/// Settings › Live TV: starting on the last channel and the favourite teams, which follow the
/// profile to its other devices, as on the Android TV.
struct LiveTvChoiceRows: View {
    @EnvironmentObject private var store: AddonStore
    @State private var startsOnLast = false
    @State private var teams = ""

    var body: some View {
        Group {
            Toggle(isOn: Binding(get: { startsOnLast }, set: { on in
                if store.kit.setLiveTvStartsOnLastChannel(on: on) { startsOnLast = on }
            })) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Start on the last channel")
                    Text("Live TV opens playing what you watched last. Back goes to the guide.").font(.caption).foregroundStyle(.secondary)
                }
            }
            NavigationLink {
                LiveTvTeamsEditor(teams: teams) { read() }
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    LabeledContent(tr("Favourite teams"), value: teams.isEmpty ? tr("None") : teams)
                    Text("Their games come first on Home.").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .onAppear(perform: read)
    }

    private func read() {
        startsOnLast = store.kit.liveTvStartsOnLastChannel()
        teams = store.kit.liveTvTeams()
    }
}

private struct LiveTvTeamsEditor: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    let saved: () -> Void
    @State private var text: String

    init(teams: String, saved: @escaping () -> Void) {
        self.saved = saved
        _text = State(initialValue: teams)
    }

    var body: some View {
        List {
            Section {
                TextField(tr("Bears, Arsenal"), text: $text)
                    .autocorrectionDisabled()
            } footer: {
                Text("Separate teams with commas, spelled as your guide shows them.")
            }
            Button(tr("Save")) {
                if store.kit.setLiveTvTeams(text: text) {
                    saved()
                    dismiss()
                }
            }
        }
        .navigationTitle(tr("Favourite teams"))
    }
}

/// Live TV is off until turned on: with an addon that has channels, Home offers it once ([ready]
/// while Home itself is on screen), as on the Android TV.
struct LiveTvOffer: ViewModifier {
    let ready: Bool
    @EnvironmentObject private var store: AddonStore
    /// The live-TV addon the offer is about.
    @State private var addon: String?

    func body(content: Content) -> some View {
        content
            .task(id: "\(ready)-\(store.currentSlot)-\(store.addonsVersion)") {
                addon = ready ? store.kit.liveTvOffer() : nil
            }
            .alert(
                tr("Turn on Live TV?"),
                isPresented: Binding(get: { addon != nil }, set: { if !$0 { addon = nil } }),
                presenting: addon
            ) { _ in
                Button("Turn on Live TV") { store.answerLiveTvOffer(turnOn: true) }
                Button("Open Settings") {
                    store.answerLiveTvOffer(turnOn: false)
                    store.tab = .settings
                }
                Button("Not now", role: .cancel) { store.answerLiveTvOffer(turnOn: false) }
            } message: { addon in
                Text(tr("%@ has live channels. Live TV adds them to the sidebar with a guide, and shows live sports on Home when the guide lists any.", addon))
            }
    }
}

/// The prompt when a programme with a reminder starts, as on the Android TV: over any tab, but
/// not over a player, where a line says so and this waits for it to close.
struct LiveReminderHost: ViewModifier {
    @EnvironmentObject private var store: AddonStore
    @ObservedObject private var idle = AmbientIdle.shared
    @State private var due: LiveReminderSummary?

    func body(content: Content) -> some View {
        content
            .task(id: "\(store.currentSlot)-\(idle.suspended)") {
                while !Task.isCancelled {
                    // Another profile, a player, or a programme that is over: nothing to show.
                    let next: LiveReminderSummary? = idle.suspended == 0 && store.phase == .ready ? store.kit.dueLiveTvReminder() : nil
                    if next?.key != due?.key { due = next }
                    try? await Task.sleep(nanoseconds: 15_000_000_000)
                }
            }
            .alert(
                due.map { tr("%@ has started", $0.title) } ?? "",
                isPresented: Binding(get: { due != nil }, set: { if !$0 { due = nil } }),
                presenting: due
            ) { reminder in
                Button("Watch now") { store.watchReminder(reminder) }
                Button("Dismiss", role: .cancel) { _ = store.kit.answerLiveTvReminder(key: reminder.key, watch: false) }
            } message: { reminder in
                Text(verbatim: reminder.channelName + " · " + GuideWindow.times(from: reminder.startMs, to: reminder.endMs))
            }
    }
}

/// Settings › Live TV: an XMLTV guide address for each live-TV addon, as on the Android TV.
/// Addons carry no guide in the Stremio protocol, so a provider's XMLTV file fills it, matched to
/// the addon's channels by tvg-id or by name.
struct LiveTvGuideRows: View {
    @EnvironmentObject private var store: AddonStore
    @State private var addons: [LiveTvGuideAddonSummary] = []

    var body: some View {
        ForEach(addons, id: \.baseUrl) { addon in
            NavigationLink {
                LiveTvGuideEditor(addon: addon) { addons = store.kit.liveTvGuideAddons() }
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    LabeledContent(tr("XMLTV guide"), value: addon.guideUrl.map(Self.host) ?? tr("Not set"))
                    Text(tr("A guide for %@’s channels, matched by tvg-id or channel name.", addon.name))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .onAppear { addons = store.kit.liveTvGuideAddons() }
    }

    /// The address's host, which is all a row has room for.
    static func host(_ url: String) -> String {
        URL(string: url)?.host ?? url
    }
}

private struct LiveTvGuideEditor: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    let addon: LiveTvGuideAddonSummary
    let saved: () -> Void
    @State private var url: String
    @State private var invalid = false

    init(addon: LiveTvGuideAddonSummary, saved: @escaping () -> Void) {
        self.addon = addon
        self.saved = saved
        _url = State(initialValue: addon.guideUrl ?? "")
    }

    var body: some View {
        List {
            Section {
                TextField("https://", text: $url)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.URL)
            } footer: {
                Text(invalid
                    ? tr("Enter an http:// or https:// address.")
                    : tr("For %@. Paste the XMLTV address your IPTV provider gives (often ending in .xml or .xml.gz). Leave it empty to use only what the addon provides.", addon.name))
            }
            Button(tr("Save")) {
                if store.kit.setLiveTvGuideUrl(addonBaseUrl: addon.baseUrl, url: url) {
                    saved()
                    dismiss()
                } else {
                    invalid = true
                }
            }
        }
        .navigationTitle(tr("XMLTV guide"))
    }
}
