import FetchShared
import SwiftUI

/// Settings › Playback › Badge packs: the picture badges sources get, as the Android TV's Fusion
/// Style settings have them. A pack is added by its address; one is used at a time. They live in
/// the profile's settings, so the other apps follow each change. Without a website they're kept on
/// this Apple TV.
struct BadgePacksView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var packs: [BadgePackSummary] = []
    @State private var address = ""
    @State private var saving = false
    @State private var failure: String?

    var body: some View {
        List {
            Section {
                if packs.isEmpty {
                    Text("No badge packs yet.").foregroundStyle(.secondary)
                }
                ForEach(packs, id: \.url) { pack in
                    NavigationLink {
                        BadgePackView(url: pack.url)
                    } label: {
                        HStack(spacing: 24) {
                            Text(verbatim: Self.name(pack)).lineLimit(1)
                            Spacer()
                            if pack.isActive { Tick() }
                        }
                    }
                    .chosen(pack.isActive)
                }
            } footer: {
                Text("Badge packs add picture badges to your sources, like Dolby Vision or Remux. One pack is used at a time.")
            }
            Section {
                TextField("Badge pack address", text: $address)
                    .keyboardType(.URL)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                Button(action: add) {
                    HStack(spacing: 16) {
                        Text("Add")
                        if saving { ProgressView() }
                    }
                }
                .disabled(saving || address.trimmingCharacters(in: .whitespaces).isEmpty)
            } footer: {
                Text("You can add up to 3 badge packs.")
            }
        }
        .navigationTitle("Badge packs")
        .onAppear(perform: reload)
        .badgePackFailure($failure)
    }

    /// A pack's name: the website's own names for one pasted in or put together there, else its address.
    static func name(_ pack: BadgePackSummary) -> String {
        if pack.url == "fetch://custom" { return tr("Custom badges") }
        let pasted = "pasted:pack-"
        if pack.url.hasPrefix(pasted) { return tr("Pasted pack %@", String(pack.url.dropFirst(pasted.count))) }
        return pack.name
    }

    private func reload() { packs = store.kit.badgePacks() }

    private func add() {
        let url = address
        saving = true
        Task {
            failure = await BadgePackEdit.failure { try await store.kit.addPack(url) }
            saving = false
            if failure == nil { address = "" }
            reload()
        }
    }
}

/// One badge pack: use it, read it again, remove it, and see its badges.
private struct BadgePackView: View {
    let url: String
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var pack: BadgePackSummary?
    @State private var saving = false
    @State private var failure: String?
    @State private var confirmRemove = false

    var body: some View {
        List {
            if let pack {
                Section {
                    Button { edit { try await store.kit.usePack(url) } } label: {
                        HStack {
                            Text("Use this pack")
                            Spacer()
                            if pack.isActive { Tick() }
                        }
                    }
                    .chosen(pack.isActive)
                    .disabled(saving || pack.isActive)
                    if pack.canUpdate {
                        Button("Update this pack") { edit { try await store.kit.updatePack(url) } }.disabled(saving)
                    }
                    Button("Remove", role: .destructive) { confirmRemove = true }.disabled(saving)
                } footer: {
                    if pack.canUpdate { Text(verbatim: url) }
                }
                Section {
                    if pack.badges.isEmpty {
                        Text("This pack has no pictures.").foregroundStyle(.secondary)
                    } else {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 16)], spacing: 16) {
                            ForEach(Array(pack.badges.enumerated()), id: \.offset) { _, badge in
                                BadgeImage(badge: badge)
                            }
                        }
                        // Focusable, so a long pack can be scrolled through.
                        .focusable()
                    }
                }
            }
        }
        .navigationTitle(Text(verbatim: pack.map { BadgePacksView.name($0) } ?? ""))
        .onAppear(perform: reload)
        .badgePackFailure($failure)
        .alert(tr("Remove %@?", pack.map { BadgePacksView.name($0) } ?? ""), isPresented: $confirmRemove) {
            Button("Remove", role: .destructive) { edit { try await store.kit.removePack(url) } }
            Button("Cancel", role: .cancel) {}
        }
    }

    /// The pack as it is now; the page closes once it's gone.
    private func reload() {
        pack = store.kit.badgePacks().first { $0.url.caseInsensitiveCompare(url) == .orderedSame }
        if pack == nil { dismiss() }
    }

    private func edit(_ change: @escaping () async throws -> Bool) {
        saving = true
        Task {
            failure = await BadgePackEdit.failure(change)
            saving = false
            if failure == nil { reload() }
        }
    }
}

private enum BadgePackEdit {
    /// What went wrong with [change], to show; nil once it's saved.
    @MainActor
    static func failure(_ change: () async throws -> Bool) async -> String? {
        do {
            return try await change() ? nil : tr("Couldn’t save. Try again.")
        } catch is CancellationError {
            return nil
        } catch {
            return tr(error.localizedDescription)
        }
    }
}

private extension View {
    func badgePackFailure(_ failure: Binding<String?>) -> some View {
        alert(
            Text(verbatim: failure.wrappedValue ?? ""),
            isPresented: Binding(get: { failure.wrappedValue != nil }, set: { if !$0 { failure.wrappedValue = nil } })
        ) {
            Button("OK") {}
        }
    }
}
