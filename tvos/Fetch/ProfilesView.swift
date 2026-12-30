import FetchShared
import SwiftUI

/// Who's watching: the device's profiles (the website's, once paired). A profile with a PIN
/// asks for it unless it was entered here lately. Holding Select on one (not a kids profile)
/// turns Simple on or off on this Apple TV, as the Android TV's long-press menu does.
struct ProfilePickerView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var asking: PinRequest?
    /// "Gran is now Simple", or that it couldn't be saved.
    @State private var notice: String?

    var body: some View {
        VStack(spacing: 60) {
            Text("Who's watching?").font(.largeTitle.bold())
            if store.signedOutNotice {
                VStack(spacing: 16) {
                    Text("This Apple TV was signed out on your Fetch website. Your profiles stay here; sign in again in Settings to sync them.")
                        .foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
                    Button("OK") { store.dismissSignedOutNotice() }
                }
            }
            HStack(spacing: 50) {
                ForEach(store.profiles, id: \.slot) { profile in
                    Button {
                        if store.canOpen(profile) {
                            Task { await store.open(slot: profile.slot) }
                        } else {
                            asking = PinRequest(profile: profile)
                        }
                    } label: {
                        VStack(spacing: 20) {
                            ProfileAvatar(profile: profile, size: 200)
                            Text(profile.name).font(.title3)
                            if profile.hasPin {
                                Image(systemName: "lock.fill").foregroundStyle(.secondary)
                            }
                        }
                        .padding(20)
                    }
                    .buttonStyle(.card)
                    .contextMenu {
                        if !profile.isKidsProfile {
                            Button(tr("Simple: %@", profile.isSimple ? tr("On") : tr("Off"))) {
                                // A profile's own PIN guards it, as opening it would; entering it
                                // here changes the setting only, and doesn't open the profile.
                                if store.canOpen(profile) {
                                    toggleSimple(profile)
                                } else {
                                    asking = PinRequest(profile: profile, togglesSimple: true)
                                }
                            }
                        }
                    }
                }
            }
            if let notice {
                Text(verbatim: notice).foregroundStyle(.secondary)
            }
        }
        .padding(80)
        .fullScreenCover(item: $asking) { request in
            PinEntryView(profile: request.profile, purpose: request.togglesSimple ? .setting : .open) {
                asking = nil
                if request.togglesSimple {
                    toggleSimple(request.profile)
                } else {
                    Task { await store.open(slot: request.profile.slot) }
                }
            }
        }
    }

    private func toggleSimple(_ profile: ProfileSummary) {
        let simple = !profile.isSimple
        if !store.setSimple(profile, simple) {
            notice = tr("Couldn’t save. Try again.")
        } else {
            notice = simple ? tr("%@ is now Simple", profile.name) : tr("%@ is no longer Simple", profile.name)
        }
    }
}

/// A profile waiting for its PIN; to turn Simple on or off when [togglesSimple], else to open it.
struct PinRequest: Identifiable {
    let profile: ProfileSummary
    var togglesSimple = false
    var id: Int32 { profile.slot }
}

struct ProfileAvatar: View {
    let profile: ProfileSummary
    var size: CGFloat = 120

    var body: some View {
        // The first character as shown (an emoji or accented letter whole), else the kit's.
        Text(profile.name.trimmingCharacters(in: .whitespacesAndNewlines).first.map { String($0).uppercased() } ?? profile.initial)
            .font(.system(size: size * 0.45, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(Color(hex: profile.avatarColorHex) ?? .accentColor)
            .clipShape(Circle())
    }
}

/// What a PIN is asked for. [open]: to open the profile, which then opens without it for a while.
/// [setting]: the profile's own PIN to change one of its settings (Simple); [parent]: the main
/// profile's PIN for a parent's say-so (more screen time); [addons]: the main profile's PIN so
/// the open profile, which reads its addons, can sync them with the website; [gate]: the main
/// profile's PIN to open the parent-PIN gate (Settings, Addons) on a restricted profile. Those
/// check the PIN only, so the profile still asks for it on the profile picker after.
enum PinPurpose {
    case open, setting, parent, addons, gate
}

/// A profile's PIN, on a number pad (the remote has no digits), or on the keyboard for a PIN set
/// on the website before PINs were digits only (4 to 128 characters, still accepted there).
struct PinEntryView: View {
    let profile: ProfileSummary
    /// What the PIN is for. Only [PinPurpose.open] lets the profile open without it after.
    var purpose: PinPurpose = .open
    let onOpened: () -> Void

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var pin = ""
    @State private var message: String?
    /// PINs refused: the same message is said again for each.
    @State private var refusals = 0
    @State private var checking = false
    @State private var check: Task<Void, Never>?
    @State private var useKeyboard = false

    /// The longest PIN the website accepts.
    private static let maxLength = 128
    private let keys = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK"]

    var body: some View {
        VStack(spacing: 40) {
            ProfileAvatar(profile: profile, size: 140)
            Text(tr("Enter %@'s PIN", profile.name)).font(.title2.bold())
            if useKeyboard {
                SecureField("PIN", text: $pin)
                    .frame(maxWidth: 700)
                    .onSubmit { press("OK") }
                    .disabled(checking)
            } else {
                Text(String(repeating: "●", count: min(pin.count, 12)).padding(toLength: max(4, min(pin.count, 12)), withPad: "○", startingAt: 0))
                    .font(.system(size: 50, design: .monospaced))
                    .tracking(16)
                    // The dots mean nothing read out: "PIN", and how many digits are in.
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text("PIN"))
                    .accessibilityValue(Text(verbatim: "\(pin.count)"))
            }
            if let message {
                Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            if useKeyboard {
                Button("OK") { press("OK") }
                    .disabled(checking || pin.count < 4)
            } else {
                LazyVGrid(columns: Array(repeating: GridItem(.fixed(160), spacing: 30), count: 3), spacing: 30) {
                    ForEach(keys, id: \.self) { key in
                        Button {
                            press(key)
                        } label: {
                            Text(key == "OK" ? tr("OK") : key).font(.title2).frame(width: 120, height: 70)
                        }
                        .disabled(checking || (key == "OK" && pin.count < 4))
                        .accessibilityLabel(Text(verbatim: key == "⌫" ? tr("Delete") : key == "OK" ? tr("OK") : key))
                    }
                }
            }
            HStack(spacing: 40) {
                Button(useKeyboard ? tr("Use the number pad") : tr("PIN has letters? Use the keyboard")) {
                    pin = ""
                    useKeyboard.toggle()
                }
                Button("Cancel") {
                    check?.cancel()
                    dismiss()
                }
            }
        }
        .padding(60)
        .announced(message.map { tr($0) }, count: refusals)
        .onDisappear { check?.cancel() }
    }

    private func press(_ key: String) {
        switch key {
        case "⌫":
            if !pin.isEmpty { pin.removeLast() }
        case "OK":
            guard pin.count >= 4, pin.count <= Self.maxLength else { return }
            check?.cancel()
            check = Task { await verify() }
        default:
            if pin.count < Self.maxLength { pin.append(key) }
        }
    }

    private func verify() async {
        checking = true
        defer { checking = false }
        do {
            let result: UnlockResultSummary
            switch purpose {
            case .open: result = try await store.kit.unlockProfile(slot: profile.slot, pin: pin)
            case .setting: result = try await store.kit.checkProfilePinAsync(slot: profile.slot, pin: pin)
            case .parent: result = try await store.kit.checkParentPinAsync(pin)
            case .addons: result = try await store.kit.unlockAddonsAsync(pin)
            case .gate: result = try await store.kit.unlockParentGateAsync(pin)
            }
            // Left the screen meanwhile: the answer opens nothing.
            guard !Task.isCancelled else { return }
            pin = ""
            if !result.opened { refusals += 1 }
            if result.opened {
                onOpened()
            } else if result.retryAfterSeconds > 0 {
                message = tr("That’s a few too many tries. Take a break and try again in %@.", pinWait(Int(result.retryAfterSeconds)))
            } else if result.cantCheck {
                message = "The Fetch website can't be reached to check the PIN. Try again when it's back."
            } else {
                message = "That PIN isn't right."
            }
        } catch is CancellationError {
            return
        } catch {
            pin = ""
            refusals += 1
            message = error.localizedDescription
        }
    }

    /// The wait in words, as the Android TV's `pinWaitInWords`: under a minute in seconds, else
    /// whole minutes rounded up, so the wait is never short ("2 minutes", not "Try again in 120s").
    private func pinWait(_ retryAfterSeconds: Int) -> String {
        let seconds = max(retryAfterSeconds, 1)
        if seconds < 60 { return trCount("%ld seconds", seconds) }
        return trCount("%ld minutes", (seconds + 59) / 60)
    }
}

extension Color {
    /// `#RRGGBB`; nil for anything else.
    init?(hex: String?) {
        guard var text = hex?.trimmingCharacters(in: .whitespaces) else { return nil }
        if text.hasPrefix("#") { text.removeFirst() }
        guard text.count == 6, let value = UInt32(text, radix: 16) else { return nil }
        self.init(
            red: Double((value >> 16) & 0xff) / 255,
            green: Double((value >> 8) & 0xff) / 255,
            blue: Double(value & 0xff) / 255
        )
    }
}
