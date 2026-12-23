import FetchShared
import SwiftUI

// Pages that open from a profile's editor (ProfileEditorView.swift), as from the Android TV's
// profile options: Copy settings and Viewing activity; and Parental limits for this title, from a
// poster's menu on the main profile (PosterActions.swift).

@MainActor
extension FetchKit {
    func copyProfileSettingsAsync(from: Int32, to: Int32, missingKeys: Bool) async throws -> String {
        try await bridge { completion in
            self.applyProfileSettings(from: from, to: to, missingKeys: missingKeys, completion: completion)
        }
    }

    func loadViewingActivity(slot: Int32) async throws -> ViewingActivityResult {
        try await bridge { completion in self.viewingActivity(slot: slot, completion: completion) }
    }

    func setTitleApprovedAsync(slot: Int32, title: MetaSummary, approved: Bool) async throws -> String {
        try await bridge { completion in
            self.setTitleApproved(
                slot: slot, id: title.id, type: title.type, name: title.name, poster: title.posterFallback ?? title.poster,
                background: title.background, approved: approved, completion: completion
            )
        }
    }
}

/// Copies another profile's settings into this one, once, as the Android TV's Copy settings.
struct CopySettingsView: View {
    let slot: Int32
    let name: String

    @EnvironmentObject private var store: AddonStore
    @State private var source: Int32?
    @State private var withKeys = false
    @State private var copying = false
    @State private var message: String?
    @State private var failed = false

    private var sources: [ProfileSummary] { store.profiles.filter { $0.slot != slot } }

    var body: some View {
        List {
            Section {
                ForEach(sources, id: \.slot) { (profile: ProfileSummary) in
                    Button {
                        source = profile.slot
                    } label: {
                        HStack {
                            Text(verbatim: label(profile))
                            Spacer()
                            if source == profile.slot { Image(systemName: "checkmark") }
                        }
                    }
                    .accessibilityAddTraits(source == profile.slot ? .isSelected : [])
                }
            } header: {
                Text("Copy from")
            } footer: {
                Text("Choose a source profile. Its supported TV settings will replace this profile’s settings once.")
            }
            Section {
                Button(withKeys ? tr("API Keys: Copy Missing Keys") : tr("API Keys: Do Not Copy")) { withKeys.toggle() }
            } footer: {
                Text("Existing API keys are kept. OAuth, addons, home layout, PIN, history, library, downloads, and device-specific settings stay unchanged.")
            }
            Section {
                Button(copying ? tr("Copying…") : tr("Copy settings")) {
                    Task { await copy() }
                }
                if let message {
                    Text(message).foregroundStyle(failed ? Color.red : Color.secondary)
                }
            }
            .disabled(copying || source == nil)
        }
        .navigationTitle(tr("Copy settings to %@", name))
        .onAppear { if source == nil { source = sources.first?.slot } }
    }

    private func label(_ profile: ProfileSummary) -> String {
        profile.isPrimary ? tr("%@ (Main)", profile.name) : profile.name
    }

    private func copy() async {
        guard let from = sources.first(where: { $0.slot == source }) else { return }
        copying = true
        defer { copying = false }
        message = nil
        do {
            let change = try await store.kit.copyProfileSettingsAsync(from: from.slot, to: slot, missingKeys: withKeys)
            let problem = profileChangeMessage(change, failed: "Could not copy settings. Check your connection and try again.")
            failed = problem != nil
            message = problem ?? tr("Settings copied from %@ to %@.", from.name, name)
            // The open profile's screens follow what it was given.
            if problem == nil && slot == store.currentSlot { await store.syncAccount() }
        } catch {
            failed = true
            message = tr("Could not copy settings. Check your connection and try again.")
        }
    }
}

/// What a profile finished and stopped part way through, newest first, as the Android TV's.
struct ViewingActivityView: View {
    let slot: Int32
    let name: String

    @EnvironmentObject private var store: AddonStore
    @State private var rows: [ViewingActivityRow]?
    @State private var problem: String?

    var body: some View {
        List {
            if let problem {
                Text(problem).foregroundStyle(.secondary)
            } else if let rows {
                if rows.isEmpty {
                    Text("Nothing watched on this profile yet.").foregroundStyle(.secondary)
                }
                ForEach(rows, id: \.key) { (row: ViewingActivityRow) in
                    HStack(spacing: 30) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(verbatim: row.title).lineLimit(1)
                            if row.isEpisode {
                                Text(verbatim: episodeLine(row)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                            }
                        }
                        Spacer()
                        VStack(alignment: .trailing, spacing: 6) {
                            Text(Date(timeIntervalSince1970: Double(row.watchedAtMs) / 1000), format: .dateTime.day().month().year().hour().minute())
                            Text(row.percentWatched < 0 ? tr("Finished") : tr("%@ watched", (Double(row.percentWatched) / 100).formatted(.percent)))
                                .foregroundStyle(.secondary)
                        }
                        .font(.caption)
                    }
                    // Rows only show; they take the focus so the remote can scroll the list.
                    .focusable()
                    .accessibilityElement(children: .combine)
                }
            } else {
                HStack(spacing: 20) {
                    ProgressView()
                    Text("Loading…")
                }
            }
        }
        .navigationTitle(tr("%@’s viewing activity", name))
        .task { await load() }
    }

    private func episodeLine(_ row: ViewingActivityRow) -> String {
        let tag = "S\(row.season) E\(row.episode)"
        return row.episodeTitle.map { "\(tag) · \($0)" } ?? tag
    }

    private func load() async {
        do {
            let read = try await store.kit.loadViewingActivity(slot: slot)
            problem = profileChangeMessage(read.change, failed: "Couldn’t load this. Check your connection and try again.")
            rows = read.rows
        } catch is CancellationError {
        } catch {
            problem = error.localizedDescription
        }
    }
}

/// Which kids profiles a title is always allowed for, whatever its rating: the Android TV's
/// Parental limits for this title, opened from a poster's menu on the main profile.
struct TitleApprovalSheet: View {
    let title: MetaSummary

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var profiles: [TitleApprovalSummary] = []
    @State private var saving = false
    @State private var message: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 32) {
            Text(verbatim: title.name).font(.title2.bold())
            Text("Parental limits for this title").foregroundStyle(.secondary)
            ForEach(profiles, id: \.slot) { (profile: TitleApprovalSummary) in
                Button(profile.approved ? tr("%@: always allowed", profile.name) : tr("%@: rating limit decides", profile.name)) {
                    Task { await change(profile) }
                }
                .disabled(saving)
            }
            if let message {
                Text(message).foregroundStyle(.red)
            }
            Button("Close") { dismiss() }
        }
        .padding(80)
        .onAppear { profiles = store.kit.titleApprovals(id: title.id) }
    }

    private func change(_ profile: TitleApprovalSummary) async {
        saving = true
        defer { saving = false }
        do {
            let change = try await store.kit.setTitleApprovedAsync(slot: profile.slot, title: title, approved: !profile.approved)
            message = profileChangeMessage(change, failed: "Could not save profile. Try again.")
            profiles = store.kit.titleApprovals(id: title.id)
        } catch is CancellationError {
        } catch {
            message = error.localizedDescription
        }
    }
}
