import SwiftUI

/// The Apple TV app (plans/026-apple-tv-build.md). For now a shell that proves the shared
/// Kotlin framework links and runs: it lists the installed addons and opens their catalogs.
@main
struct FetchApp: App {
    @StateObject private var addons = AddonStore()

    var body: some Scene {
        WindowGroup {
            AddonsView()
                .environmentObject(addons)
                .task { await addons.load() }
        }
    }
}
