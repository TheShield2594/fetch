import FetchShared
import SwiftUI

/// The installed addons. Their manifest addresses are kept in UserDefaults and installed
/// again at launch; Cinemeta is installed when there are none.
@MainActor
final class AddonStore: ObservableObject {
    enum Phase: Equatable {
        case loading
        case ready
    }

    @Published private(set) var addons: [AddonSummary] = []
    @Published private(set) var phase: Phase = .loading
    /// The last install that failed, and why; shown until the next install.
    @Published var installError: String?

    let kit = FetchKit()
    private let defaults = UserDefaults.standard
    private let key = "installedAddonManifests"

    private var savedLinks: [String] {
        get { defaults.stringArray(forKey: key) ?? [FetchDefaults.shared.cinemetaManifest] }
        set { defaults.set(newValue, forKey: key) }
    }

    func load() async {
        phase = .loading
        var loaded: [AddonSummary] = []
        for link in savedLinks {
            // An addon that is down at launch stays saved and is tried again next time.
            if let addon = try? await kit.installAddon(link: link) {
                loaded.append(addon)
            }
        }
        addons = loaded
        phase = .ready
    }

    func install(_ link: String) async {
        installError = nil
        let trimmed = link.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        do {
            let addon = try await kit.installAddon(link: trimmed)
            addons.removeAll { $0.id == addon.id }
            addons.append(addon)
            savedLinks = savedLinks.filter { $0 != addon.manifestUrl } + [addon.manifestUrl]
        } catch is CancellationError {
            return
        } catch {
            installError = error.localizedDescription
        }
    }

    func remove(_ addon: AddonSummary) {
        kit.uninstall(addonId: addon.id)
        addons.removeAll { $0.id == addon.id }
        savedLinks = savedLinks.filter { $0 != addon.manifestUrl }
    }
}
