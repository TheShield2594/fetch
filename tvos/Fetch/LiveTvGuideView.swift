import FetchShared
import SwiftUI

/// Settings › Live TV: an XMLTV guide address for each live-TV addon, as on the Android TV.
/// Addons carry no guide in the Stremio protocol, so a provider's XMLTV file fills it, matched to
/// the addon's channels by tvg-id or by name.
struct LiveTvGuideRows: View {
    @EnvironmentObject private var store: AddonStore
    @State private var addons: [LiveTvGuideAddonSummary] = []

    var body: some View {
        ForEach(addons, id: \.baseUrl) { addon in
            NavigationLink {
                LiveTvGuideEditor(addon: addon) { addons = store.kit.liveTvGuideAddons() }
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    LabeledContent(tr("XMLTV guide"), value: addon.guideUrl.map(Self.host) ?? tr("Not set"))
                    Text(tr("A guide for %@’s channels, matched by tvg-id or channel name.", addon.name))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .onAppear { addons = store.kit.liveTvGuideAddons() }
    }

    /// The address's host, which is all a row has room for.
    static func host(_ url: String) -> String {
        URL(string: url)?.host ?? url
    }
}

private struct LiveTvGuideEditor: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    let addon: LiveTvGuideAddonSummary
    let saved: () -> Void
    @State private var url: String
    @State private var invalid = false

    init(addon: LiveTvGuideAddonSummary, saved: @escaping () -> Void) {
        self.addon = addon
        self.saved = saved
        _url = State(initialValue: addon.guideUrl ?? "")
    }

    var body: some View {
        List {
            Section {
                TextField("https://", text: $url)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.URL)
            } footer: {
                Text(invalid
                    ? tr("Enter an http:// or https:// address.")
                    : tr("For %@. Paste the XMLTV address your IPTV provider gives (often ending in .xml or .xml.gz). Leave it empty to use only what the addon provides.", addon.name))
            }
            Button(tr("Save")) {
                if store.kit.setLiveTvGuideUrl(addonBaseUrl: addon.baseUrl, url: url) {
                    saved()
                    dismiss()
                } else {
                    invalid = true
                }
            }
        }
        .navigationTitle(tr("XMLTV guide"))
    }
}
