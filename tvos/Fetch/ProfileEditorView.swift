import FetchShared
import SwiftUI

@MainActor
extension FetchKit {
    func saveProfileAsync(_ editor: ProfileDraft) async throws -> String {
        try await bridge { completion in
            self.saveProfile(
                slot: editor.slot, name: editor.name, avatarColorHex: editor.avatarColorHex,
                usesPrimaryAddons: editor.usesPrimaryAddons, isKidsProfile: editor.isKidsProfile,
                maxRating: editor.maxRating, allowUnrated: editor.allowUnrated,
                dailyMinutes: editor.dailyMinutes, bedtimeStartMinute: editor.bedtimeStartMinute,
                hardStop: editor.hardStop, approvedTitlesOnly: editor.approvedTitlesOnly, completion: completion
            )
        }
    }

    func deleteProfileAsync(slot: Int32, currentPin: String?) async throws -> String {
        try await bridge { completion in self.deleteProfile(slot: slot, currentPin: currentPin, completion: completion) }
    }

    func setProfilePinAsync(slot: Int32, pin: String?, currentPin: String?) async throws -> String {
        try await bridge { completion in self.setProfilePin(slot: slot, pin: pin, currentPin: currentPin, completion: completion) }
    }
}

/// The editor's copy of a profile, changed field by field and saved as a whole.
struct ProfileDraft {
    var slot: Int32
    var isNew: Bool
    var isPrimary: Bool
    var isOpen: Bool
    var hasPin: Bool
    var name: String
    var avatarColorHex: String?
    var usesPrimaryAddons: Bool
    var isKidsProfile: Bool
    var maxRating: String?
    var allowUnrated: Bool
    /// 0 for no limit.
    var dailyMinutes: Int32
    /// -1 for no bedtime.
    var bedtimeStartMinute: Int32
    var hardStop: Bool
    var approvedTitlesOnly: Bool

    init(_ summary: ProfileEditorSummary) {
        slot = summary.slot
        isNew = summary.isNew
        isPrimary = summary.isPrimary
        isOpen = summary.isOpen
        hasPin = summary.hasPin
        name = summary.name
        avatarColorHex = summary.avatarColorHex
        usesPrimaryAddons = summary.usesPrimaryAddons
        isKidsProfile = summary.isKidsProfile
        maxRating = summary.maxRating
        allowUnrated = summary.allowUnrated
        dailyMinutes = summary.dailyMinutes
        bedtimeStartMinute = summary.bedtimeStartMinute
        hardStop = summary.hardStop
        approvedTitlesOnly = summary.approvedTitlesOnly
    }
}

/// What a `ProfileChange` from the kit means for the person, or nil when it was saved.
func profileChangeMessage(_ change: String, failed: String) -> String? {
    switch change {
    case "SAVED": return nil
    case "PIN_NEEDED": return tr("Open this profile with its PIN first, then try again.")
    case "WRONG_PIN": return tr("Incorrect PIN. Try again.")
    case "NEEDS_GROWN_UP": return tr("Switch to a grown-up’s profile to add a profile or loosen its limits.")
    case "LAST_GROWN_UP": return tr("Every account needs at least one grown-up profile. Add another grown-up profile first.")
    default: return tr(failed)
    }
}

/// Settings › Manage profiles: the Android TV's Manage profiles, on the Fetch website's profiles.
/// Settings is behind the parent-PIN gate, so a restricted profile needs a parent to get here.
struct ManageProfilesView: View {
    @EnvironmentObject private var store: AddonStore

    var body: some View {
        List {
            Section {
                ForEach(store.profiles, id: \.slot) { (profile: ProfileSummary) in
                    NavigationLink {
                        ProfileEditorLoader(slot: profile.slot)
                    } label: {
                        HStack(spacing: 30) {
                            ProfileAvatar(profile: profile, size: 70)
                            Text(verbatim: profile.name)
                        }
                    }
                }
            } footer: {
                Text("Select a profile to edit, switch, or create a new one")
            }
            if let fresh = store.kit.blankProfileEditor() {
                Section {
                    NavigationLink("Add profile") {
                        ProfileEditorView(draft: ProfileDraft(fresh))
                    }
                }
            }
        }
        .navigationTitle("Manage profiles")
    }
}

/// Reads the profile when the page opens, so it shows the profile as it is now.
private struct ProfileEditorLoader: View {
    let slot: Int32
    @EnvironmentObject private var store: AddonStore

    var body: some View {
        if let summary = store.kit.profileEditor(slot: slot) {
            ProfileEditorView(draft: ProfileDraft(summary))
        } else {
            Text("Could not save profile. Try again.").foregroundStyle(.secondary)
        }
    }
}

/// One profile's name, colour, addons and parental limits, saved to the Fetch website, as the
/// Android TV's profile editor and Parental limits dialog. Its PIN is set, changed and removed
/// here too; it is deleted here unless it's the main profile or the one open.
struct ProfileEditorView: View {
    @State var draft: ProfileDraft
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var saving = false
    @State private var message: String?
    @State private var confirmDelete = false
    @State private var pinForm: ProfilePinForm.Mode?
    /// The parent's PIN being asked for, and the page that waits for it.
    @State private var askingParent: ParentPinRequest?
    @State private var page: ProfilePage?
    /// The kids profile's always-allowed titles as the website has them.
    @State private var approved: [MetaSummary] = []
    @State private var clearing = false

    var body: some View {
        List {
            Section {
                TextField("Profile name", text: $draft.name)
                    .autocorrectionDisabled()
            }
            Section("Choose avatar") {
                ScrollView(.horizontal) {
                    HStack(spacing: 24) {
                        ForEach(Array(store.kit.profileAvatarColors.enumerated()), id: \.element) { (index: Int, hex: String) in
                            Button {
                                draft.avatarColorHex = hex
                            } label: {
                                Circle()
                                    .fill(Color(hex: hex) ?? .gray)
                                    .frame(width: 70, height: 70)
                                    .overlay {
                                        if draft.avatarColorHex?.uppercased() == hex.uppercased() {
                                            Tick().font(.title3.bold()).foregroundStyle(.white)
                                        }
                                    }
                            }
                            .buttonStyle(.card)
                            .accessibilityLabel(Text(verbatim: ColourNames.profile(at: index)))
                            .chosen(draft.avatarColorHex?.uppercased() == hex.uppercased())
                        }
                    }
                    .padding(20)
                }
            }
            if !draft.isPrimary {
                Section {
                    Button(draft.usesPrimaryAddons ? tr("Addons: Same as %@", mainName) : tr("Addons: Separate")) {
                        draft.usesPrimaryAddons.toggle()
                    }
                }
            }
            limitsSection
            if draft.isKidsProfile {
                approvedSection
            }
            if !draft.isNew {
                pinSection
                pagesSection
            }
            Section {
                Button(saving ? tr("Saving…") : (draft.isNew ? tr("Create") : tr("Save"))) {
                    Task { await save() }
                }
                .disabled(saving || draft.name.trimmingCharacters(in: .whitespaces).isEmpty)
                if let message {
                    Text(message).foregroundStyle(.red)
                }
                if !draft.isNew && !draft.isPrimary && !draft.isOpen {
                    Button("Delete profile", role: .destructive) { confirmDelete = true }
                }
            }
        }
        .announced(message)
        .navigationTitle(draft.isNew ? tr("Create profile") : tr("Edit profile"))
        .alert("Delete profile?", isPresented: $confirmDelete) {
            Button("Delete", role: .destructive) {
                if draft.hasPin {
                    pinForm = .delete
                } else {
                    Task { await delete(currentPin: nil) }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This will permanently delete this profile and all its data including library, watch history, and addon settings. This cannot be undone.")
        }
        .onAppear { approved = store.kit.approvedTitlesOf(slot: draft.slot) }
        .navigationDestination(item: $page) { page in
            switch page {
            case .copy: CopySettingsView(slot: draft.slot, name: draft.name)
            case .activity: ViewingActivityView(slot: draft.slot, name: draft.name)
            }
        }
        .fullScreenCover(item: $askingParent) { request in
            PinEntryView(profile: request.parent, purpose: .parent) {
                askingParent = nil
                request.action()
            }
        }
        .sheet(item: $pinForm) { mode in
            ProfilePinForm(mode: mode, profileName: draft.name) { pin, currentPin in
                await pinFormDone(mode: mode, pin: pin, currentPin: currentPin)
            }
        }
    }

    private var mainName: String {
        store.profiles.first(where: { $0.isPrimary })?.name ?? ""
    }

    @ViewBuilder private var limitsSection: some View {
        Section {
            Button(tr("Kids profile: %@", onOff(draft.isKidsProfile))) {
                draft.isKidsProfile.toggle()
                if draft.isKidsProfile {
                    // The kids preset, as the website and the Android TV apply it.
                    draft.maxRating = store.kit.kidsPresetRating
                    draft.allowUnrated = false
                }
            }
            Button(tr("Maximum rating: %@", ratingLabel(draft.maxRating))) {
                draft.maxRating = next(in: store.kit.profileRatingChoices.map { Optional($0) } + [nil], after: draft.maxRating)
            }
            Button(tr("Show unrated titles: %@", onOff(draft.allowUnrated))) {
                draft.allowUnrated.toggle()
            }
            if draft.isKidsProfile {
                Button(tr("Daily screen time: %@", minutesLabel(draft.dailyMinutes))) {
                    let choices: [Int32] = [0] + store.kit.profileDailyMinuteChoices.map { $0.int32Value }
                    draft.dailyMinutes = next(in: choices, after: draft.dailyMinutes)
                }
                Button(bedtimeLabel) {
                    let choices: [Int32] = [-1] + store.kit.profileBedtimeChoices.map { $0.int32Value }
                    draft.bedtimeStartMinute = next(in: choices, after: draft.bedtimeStartMinute)
                }
                Button(draft.hardStop ? tr("At the limit: stop right away") : tr("At the limit: finish what’s playing")) {
                    draft.hardStop.toggle()
                }
            }
        } header: {
            Text("Parental limits")
        }
    }

    /// "Approved titles only", and the titles allowed whatever their rating, as the Android TV's
    /// Parental limits lists them. A title is allowed from its poster's menu on the main profile.
    @ViewBuilder private var approvedSection: some View {
        Section {
            Button(tr("Approved titles only: %@", onOff(draft.approvedTitlesOnly))) {
                draft.approvedTitlesOnly.toggle()
            }
        } footer: {
            if draft.approvedTitlesOnly {
                Text("Only always-allowed titles show on this profile. Allow a title from its poster’s long-press menu on the main profile.")
            }
        }
        if !draft.isNew && !approved.isEmpty {
            Section {
                ForEach(approved, id: \.id) { (title: MetaSummary) in
                    Button {
                        guarded { Task { await clear(title) } }
                    } label: {
                        Text(verbatim: title.name)
                    }
                    .disabled(clearing)
                }
            } header: {
                Text("Always allowed titles")
            } footer: {
                Text("Select a title to leave it to the rating limit again")
            }
        }
    }

    /// Copy settings and Viewing activity, as in the Android TV's profile options.
    private var pagesSection: some View {
        Section {
            if store.profiles.count > 1 {
                Button("Copy settings") {
                    // Into a profile with limits, it's the parent's call, like the limits.
                    if draft.isKidsProfile || draft.maxRating != nil { guarded { page = .copy } } else { page = .copy }
                }
            }
            Button("Viewing activity") {
                // The open profile's own is its to read.
                if draft.isOpen { page = .activity } else { guarded { page = .activity } }
            }
        }
    }

    /// Runs [action] once the main profile's PIN is entered, when there is one to ask for.
    private func guarded(_ action: @escaping () -> Void) {
        if store.kit.profilePagesNeedParentPin(), let parent = store.kit.parentGateProfile() {
            askingParent = ParentPinRequest(parent: parent, action: action)
        } else {
            action()
        }
    }

    private func clear(_ title: MetaSummary) async {
        clearing = true
        defer { clearing = false }
        message = nil
        do {
            let change = try await store.kit.setTitleApprovedAsync(slot: draft.slot, title: title, approved: false)
            message = profileChangeMessage(change, failed: "Could not save profile. Try again.")
            approved = store.kit.approvedTitlesOf(slot: draft.slot)
        } catch {
            message = error.localizedDescription
        }
    }

    @ViewBuilder private var pinSection: some View {
        Section {
            if draft.hasPin {
                Button("Change PIN") { pinForm = .change }
                Button("Remove PIN") { pinForm = .remove }
            } else if draft.isOpen {
                Button("Set PIN") { pinForm = .set }
            }
        }
    }

    private var bedtimeLabel: String {
        guard draft.bedtimeStartMinute >= 0 else { return tr("Bedtime: Off") }
        return tr("Bedtime: %@ to %@", timeLabel(Int(draft.bedtimeStartMinute)), timeLabel(7 * 60))
    }

    private func onOff(_ on: Bool) -> String { on ? tr("On") : tr("Off") }

    private func ratingLabel(_ rating: String?) -> String {
        switch rating {
        case "ALL_AGES": return tr("All ages (G, TV-Y, TV-G)")
        case "OLDER_KIDS": return tr("Older kids (TV-Y7)")
        case "PARENTAL_GUIDANCE": return tr("PG, TV-PG")
        case "TEENS": return tr("PG-13, TV-14")
        case "MATURE": return tr("R, TV-MA")
        default: return tr("No limit")
        }
    }

    private func minutesLabel(_ minutes: Int32) -> String {
        let minutes = Int(minutes)
        if minutes <= 0 { return tr("No limit") }
        if minutes < 60 { return tr("%@ min", String(minutes)) }
        if minutes % 60 == 0 { return tr("%@ h", String(minutes / 60)) }
        return tr("%@ h %@ min", String(minutes / 60), String(minutes % 60))
    }

    private func timeLabel(_ minuteOfDay: Int) -> String {
        var components = DateComponents()
        components.hour = minuteOfDay / 60
        components.minute = minuteOfDay % 60
        let date = Calendar.current.date(from: components) ?? Date()
        return date.formatted(date: .omitted, time: .shortened)
    }

    private func next<T: Equatable>(in choices: [T], after current: T) -> T {
        let index = choices.firstIndex(of: current) ?? -1
        return choices[(index + 1) % choices.count]
    }

    private func save() async {
        saving = true
        defer { saving = false }
        message = nil
        do {
            let change = try await store.kit.saveProfileAsync(draft)
            if let problem = profileChangeMessage(change, failed: draft.isNew ? "Could not create profile. Try again." : "Could not save profile. Try again.") {
                message = problem
                return
            }
            await store.syncAccount()
            dismiss()
        } catch {
            message = error.localizedDescription
        }
    }

    private func delete(currentPin: String?) async -> String? {
        do {
            let change = try await store.kit.deleteProfileAsync(slot: draft.slot, currentPin: currentPin)
            if let problem = profileChangeMessage(change, failed: "Could not delete profile. Try again.") {
                message = problem
                return problem
            }
            pinForm = nil
            await store.syncAccount()
            dismiss()
            return nil
        } catch {
            message = error.localizedDescription
            return message
        }
    }

    /// Runs the PIN form's change; answers what went wrong, or nil when done.
    private func pinFormDone(mode: ProfilePinForm.Mode, pin: String?, currentPin: String?) async -> String? {
        if mode == .delete {
            return await delete(currentPin: currentPin)
        }
        do {
            let change = try await store.kit.setProfilePinAsync(slot: draft.slot, pin: mode == .remove ? nil : pin, currentPin: currentPin)
            if let problem = profileChangeMessage(change, failed: "Could not save PIN. Try again.") { return problem }
            draft.hasPin = mode != .remove
            await store.syncAccount()
            pinForm = nil
            return nil
        } catch {
            return error.localizedDescription
        }
    }
}

/// A page of the profile's that opens from its editor.
private enum ProfilePage: Hashable, Identifiable {
    case copy, activity
    var id: Self { self }
}

/// What waits for the main profile's PIN.
private struct ParentPinRequest: Identifiable {
    let id = UUID()
    let parent: ProfileSummary
    let action: () -> Void
}

/// The PINs a profile change needs: the current one (to change, remove or delete) and a new one
/// twice (to set or change), as the Android TV's PIN overlays ask them. PINs are 4 to 8 digits.
struct ProfilePinForm: View {
    enum Mode: Identifiable {
        case set, change, remove, delete
        var id: Self { self }
    }

    let mode: Mode
    let profileName: String
    /// The new PIN (nil when removing) and the current one; answers a problem to show, or nil.
    let onDone: (String?, String?) async -> String?

    @State private var current = ""
    @State private var pin = ""
    @State private var confirm = ""
    @State private var message: String?
    /// Goes up with each OK, so VoiceOver says the same words again.
    @State private var attempts = 0
    @State private var working = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 40) {
            Text(heading).font(.title2.bold()).multilineTextAlignment(.center)
            if mode != .set {
                SecureField("PIN", text: $current).keyboardType(.numberPad).frame(maxWidth: 600)
            }
            if mode == .set || mode == .change {
                Text("Use 4 to 8 digits, then press OK. This PIN will be required before opening this profile.")
                    .foregroundStyle(.secondary).multilineTextAlignment(.center)
                SecureField("PIN", text: $pin).keyboardType(.numberPad).frame(maxWidth: 600)
                Text("Confirm your new PIN.").foregroundStyle(.secondary)
                SecureField("PIN", text: $confirm).keyboardType(.numberPad).frame(maxWidth: 600)
            }
            if let message {
                Text(message).foregroundStyle(.red).multilineTextAlignment(.center)
                    .announced(message, count: attempts)
            }
            HStack(spacing: 40) {
                Button("OK") { Task { await submit() } }.disabled(working)
                Button("Cancel") { dismiss() }
            }
        }
        .padding(60)
    }

    private var heading: String {
        switch mode {
        case .set: return tr("Create a PIN for %@.", profileName)
        case .change: return tr("Enter current PIN to change PIN for %@.", profileName)
        case .remove: return tr("Enter current PIN to remove lock for %@.", profileName)
        case .delete: return tr("Enter current PIN to delete %@.", profileName)
        }
    }

    private static func valid(_ pin: String) -> Bool {
        (4...8).contains(pin.count) && pin.allSatisfy(\.isASCIIDigit)
    }

    private func submit() async {
        attempts += 1
        message = nil
        if mode == .set || mode == .change {
            guard Self.valid(pin) else {
                message = tr("Use 4 to 8 digits, then press OK. This PIN will be required before opening this profile.")
                return
            }
            guard pin == confirm else {
                pin = ""
                confirm = ""
                message = tr("PINs did not match. Enter a new PIN again.")
                return
            }
        }
        if mode != .set && current.isEmpty { return }
        working = true
        defer { working = false }
        message = await onDone(mode == .remove || mode == .delete ? nil : pin, mode == .set ? nil : current)
    }
}

private extension Character {
    var isASCIIDigit: Bool { ("0"..."9").contains(self) }
}
