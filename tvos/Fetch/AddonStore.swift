import FetchShared
import SwiftUI

/// The installed addons and the shared kit. Addon addresses are kept in UserDefaults and
/// installed again at launch (Cinemeta when there are none); watch progress lives in the kit,
/// in Application Support.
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
    /// Continue Watching, refreshed after playback.
    @Published private(set) var continueWatching: [ProgressSummary] = []
    /// Bumped when the addons change, so Home reloads its rows.
    @Published private(set) var addonsVersion = 0

    let kit: FetchKit
    private let defaults = UserDefaults.standard
    private let key = "installedAddonManifests"

    init() {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
        kit = FetchKit(storageDirectory: support?.appendingPathComponent("Fetch").path ?? NSTemporaryDirectory())
        continueWatching = kit.continueWatching()
    }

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
        addonsVersion += 1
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
            addonsVersion += 1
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
        addonsVersion += 1
    }

    /// Moves [addon] one place up (-1) or down (+1). The order is the one detail pages and
    /// sources ask addons in, and Home's row order.
    func move(_ addon: AddonSummary, by offset: Int) {
        guard let from = addons.firstIndex(where: { $0.id == addon.id }) else { return }
        let to = from + offset
        guard addons.indices.contains(to) else { return }
        addons.swapAt(from, to)
        kit.reorder(addonIds: addons.map(\.id))
        savedLinks = addons.map(\.manifestUrl) + savedLinks.filter { link in !addons.contains { $0.manifestUrl == link } }
        addonsVersion += 1
    }

    func refreshProgress() {
        continueWatching = kit.continueWatching()
    }

    func hide(_ item: ProgressSummary) {
        kit.hideFromContinueWatching(contentId: item.contentId)
        refreshProgress()
    }
}
