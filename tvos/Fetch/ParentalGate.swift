import FetchShared
import SwiftUI

/// The parent-PIN gate, as the Android TV's `ParentalGate`: a kids profile, or one with an age
/// limit, needs the main profile's PIN to open Settings or Addons, or to leave the profile, sign
/// out, connect a tracker or use phone setup (all reached from those tabs). The rules (when it
/// applies, how long an unlock lasts) are the shared `ParentPinGate`'s, through the kit.

@MainActor
extension FetchKit {
    /// Checks the main profile's PIN for the gate; when right, the gate opens for the open profile.
    func unlockParentGateAsync(_ pin: String) async throws -> UnlockResultSummary {
        try await bridge { completion in self.unlockParentGate(pin: pin, completion: completion) }
    }
}

/// A one-off action waiting for the parent PIN.
struct ParentGateRequest: Identifiable {
    let id = UUID()
    let action: () -> Void
}

extension AddonStore {
    /// Whether the open profile can use guarded screens and actions now (no PIN needed, or it was entered).
    var parentGateOpen: Bool {
        _ = gateVersion
        return !kit.parentGateNeeded()
    }

    /// The gate locked or opened: guarded screens read it again.
    func parentGateChanged() {
        gateVersion += 1
    }

    /// Runs [action] now when no parent PIN is needed, otherwise once it is entered (a
    /// [ParentGated] screen asks for it). After a one-off action the gate locks again unless a
    /// guarded screen is open, as on the Android TV.
    func runGuarded(_ action: @escaping () -> Void) {
        if parentGateOpen {
            action()
            kit.parentGateFinishedOneOff()
            parentGateChanged()
        } else {
            gateRequest = ParentGateRequest(action: action)
        }
    }

    /// Which tabs only open with the parent PIN on a restricted profile, by the key the gate holds them open by.
    static func guardKey(_ tab: AppTab) -> String? {
        switch tab {
        case .settings: "settings"
        case .addons: "addons"
        default: nil
        }
    }

    /// The tab on screen changed: a guarded tab holds the gate open while it shows, and leaving
    /// the last one locks it. The new tab is marked first, so going from Settings to Addons keeps it open.
    func tabChanged(from old: AppTab) {
        if let key = Self.guardKey(tab) { kit.openGuardedScreen(key: key) }
        if let key = Self.guardKey(old), old != tab { kit.closeGuardedScreen(key: key) }
        parentGateChanged()
    }
}

/// Shows [content] once the parent PIN was entered, when the open profile needs it (Android's
/// `ParentalGuardedRoute`); otherwise a short explanation and a button that asks for it. It never
/// asks by itself: on Apple TV a tab opens as the focus passes over it. It also asks for the PIN
/// for one-off actions started inside it ([AddonStore.runGuarded]).
struct ParentGated<Content: View>: View {
    /// The tab it's on: only the tab on screen asks for the PIN for a one-off action.
    let tab: AppTab
    @ViewBuilder let content: () -> Content

    @EnvironmentObject private var store: AddonStore
    @State private var asking = false

    var body: some View {
        Group {
            if store.parentGateOpen {
                content()
            } else {
                locked
                    .fullScreenCover(isPresented: $asking) {
                        if let parent = store.kit.parentGateProfile() {
                            PinEntryView(profile: parent, purpose: .gate) {
                                asking = false
                                store.parentGateChanged()
                            }
                        }
                    }
            }
        }
        .fullScreenCover(item: Binding(get: { store.tab == tab ? store.gateRequest : nil }, set: { store.gateRequest = $0 })) { request in
            if let parent = store.kit.parentGateProfile() {
                PinEntryView(profile: parent, purpose: .gate) {
                    store.gateRequest = nil
                    store.runGuarded(request.action)
                }
            }
        }
    }

    private var locked: some View {
        VStack(spacing: 40) {
            Image(systemName: "lock.fill").font(.system(size: 80)).foregroundStyle(.secondary)
            Text("This profile has parental limits. A parent’s PIN is needed to continue.")
                .font(.title3)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 1100)
            Button(tr("Enter %@'s PIN", store.kit.parentGateProfile()?.name ?? "")) { asking = true }
        }
        .padding(80)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
