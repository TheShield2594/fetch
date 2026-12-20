import FetchShared
import SwiftUI
import UIKit

// Skip markers from the player (#1634), as on the Android TV: report a wrong AniSkip marker, and
// with an IntroDB API key mark an episode's intro (a movie's end credits) and send it to IntroDB.

/// The mpv player's Skip markers rows, in its audio and subtitles panel (Down): the Mark button
/// while marking is possible, and Report wrong marker while playback is inside a marker that can
/// be reported. Nothing when neither applies.
struct SkipMarkerRows: View {
    @ObservedObject var extras: PlayerExtrasModel

    var body: some View {
        if extras.markLabel != nil || extras.reportableMarker != nil {
            Text("Skip markers").font(.headline).foregroundStyle(.secondary).padding(.top, 12)
            if let label = extras.markLabel {
                Button {
                    extras.markSkipSegment()
                } label: {
                    Label(label, systemImage: "flag")
                        .foregroundStyle(extras.markStart != nil ? Color.accentColor : Color.primary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if extras.reportableMarker != nil {
                Button {
                    extras.reportMarker()
                } label: {
                    Label("Report wrong marker", systemImage: "exclamationmark.bubble")
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }
}

/// Apple's player's Skip markers menu, in its transport bar: the same two actions. Nil when
/// neither applies.
enum SkipMarkerMenu {
    @MainActor
    static func make(_ extras: PlayerExtrasModel) -> UIMenu? {
        var actions: [UIAction] = []
        if let label = extras.markLabel {
            actions.append(UIAction(title: label, image: UIImage(systemName: "flag"),
                                    state: extras.markStart != nil ? .on : .off) { _ in extras.markSkipSegment() })
        }
        if extras.reportableMarker != nil {
            actions.append(UIAction(title: tr("Report wrong marker"), image: UIImage(systemName: "exclamationmark.bubble")) { _ in
                extras.reportMarker()
            })
        }
        guard !actions.isEmpty else { return nil }
        return UIMenu(title: tr("Skip markers"), image: UIImage(systemName: "flag"), children: actions)
    }
}

/// Settings › Playback › Skip markers, the Android TV's: the IntroDB server markers come from, and
/// the API key that lets the player send them. Kept on this Apple TV (the key in the Keychain),
/// not in the profile, as on the Android TV.
struct SkipMarkerSettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var server = ""
    @State private var key = ""
    @State private var hasKey = false
    @State private var defaultServer = ""
    @State private var invalid = false
    @State private var loaded = false
    /// The Keychain didn't take a Save or Clear: the screen stays, saying so.
    @State private var unsaved = false

    var body: some View {
        List {
            Section {
                TextField(defaultServer, text: $server)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.URL)
                    .onChange(of: server) { _, _ in invalid = false }
            } header: {
                Text("IntroDB server")
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Where intro, recap and credits markers for regular TV and movies come from")
                    Text(invalid ? tr("Enter an http or https address") : tr("An IntroDB-compatible API. Leave empty to use the public server."))
                }
            }
            Section {
                SecureField("idb_…", text: $key)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                if hasKey {
                    Button("Clear", role: .destructive) {
                        // The button stays while the Keychain still holds the key.
                        unsaved = !store.kit.setIntroDbApiKey(key: "")
                        if !unsaved {
                            key = ""
                            hasKey = false
                        }
                    }
                }
            } header: {
                Text("IntroDB API key")
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Lets you mark intros and end credits from the player and send them to IntroDB")
                    Text("Create a key on introdb.app. It starts with idb_.")
                }
            }
            Button("Save") {
                guard store.kit.isIntroDbServerValid(server: server) else {
                    invalid = true
                    return
                }
                // An empty field keeps the key already saved; Clear removes it. The screen stays
                // up, saying so, when the Keychain didn't take either.
                let serverSaved = store.kit.setIntroDbServer(server: server)
                let keySaved = key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    || store.kit.setIntroDbApiKey(key: key)
                if keySaved, !key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { hasKey = true }
                unsaved = !(serverSaved && keySaved)
                if !unsaved { dismiss() }
            }
            if unsaved {
                Text("Couldn't save the IntroDB settings. Try again.")
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Skip markers")
        .onAppear {
            guard !loaded else { return }
            let settings = store.kit.skipMarkerSettings()
            server = settings.server
            hasKey = settings.hasApiKey
            defaultServer = settings.defaultServer
            loaded = true
        }
    }
}

/// Settings › Playback's row for [SkipMarkerSettingsView], with the server in use.
struct SkipMarkerSettingsLink: View {
    @EnvironmentObject private var store: AddonStore
    @State private var summary: SkipMarkerSettingsSummary?

    var body: some View {
        NavigationLink {
            SkipMarkerSettingsView()
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                Text("Skip markers")
                if let summary {
                    let server = summary.server.isEmpty ? tr("Default (%@)", Self.host(summary.defaultServer)) : Self.host(summary.server)
                    Text(verbatim: server).font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .onAppear { summary = store.kit.skipMarkerSettings() }
    }

    static func host(_ url: String) -> String {
        URL(string: url)?.host ?? url
    }
}
