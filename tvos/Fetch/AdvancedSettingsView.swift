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

    var body: some View {
        List {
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

    private func timeoutLabel(_ seconds: Int32) -> String {
        seconds == store.kit.defaultAddonTimeoutSeconds
            ? tr("%@ s (default)", String(seconds))
            : tr("%@ s", String(seconds))
    }
}
