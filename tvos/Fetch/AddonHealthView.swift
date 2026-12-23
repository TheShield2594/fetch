import FetchShared
import SwiftUI

/// Addons › Addon health: how each addon answered its last requests, worst first, as the Android
/// TV's panel. Selecting one shows its last error in full, with a way to disable it when it keeps failing.
struct AddonHealthView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var order = ""
    @State private var addons: [AddonHealthSummary] = []
    @State private var opened: AddonHealthSummary?
    @State private var confirmClear = false

    var body: some View {
        List {
            Section {
                Picker("Sort by", selection: $order) {
                    ForEach(store.kit.addonHealthOrders, id: \.key) { (choice: AddonHealthOrder) in
                        Text(tr(choice.label)).tag(choice.key)
                    }
                }
            }
            Section {
                ForEach(addons, id: \.manifestUrl) { (addon: AddonHealthSummary) in
                    Button { opened = addon } label: { row(addon) }
                }
            } footer: {
                Text(tr("Over each addon’s last %@ requests for streams, catalogs and details", "\(store.kit.addonHealthWindow)"))
            }
            Section {
                Button("Clear history", role: .destructive) { confirmClear = true }
                    .disabled(addons.allSatisfy { $0.requests == 0 })
            }
        }
        .navigationTitle("Addon health")
        .onAppear {
            if order.isEmpty { order = store.kit.addonHealthOrders.first?.key ?? "" }
            load()
        }
        .onChange(of: order) { load() }
        .alert(
            Text(verbatim: opened?.name ?? ""),
            isPresented: Binding(get: { opened != nil }, set: { if !$0 { opened = nil } }),
            presenting: opened
        ) { addon in
            if addon.suggestDisabling {
                Button("Disable", role: .destructive) {
                    store.disable(manifestUrl: addon.manifestUrl)
                    load()
                }
            }
            Button("Close", role: .cancel) {}
        } message: { addon in
            Text(verbatim: details(addon).joined(separator: "\n"))
        }
        .alert("Clear history", isPresented: $confirmClear) {
            Button("Clear history", role: .destructive) {
                store.kit.clearAddonHealth()
                load()
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    private func load() {
        addons = store.kit.addonHealth(orderKey: order)
    }

    private func row(_ addon: AddonHealthSummary) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(verbatim: addon.name).lineLimit(2)
            ForEach(Array(details(addon).enumerated()), id: \.offset) { _, line in
                Text(verbatim: line)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        }
        .padding(.vertical, 6)
        .accessibilityElement(children: .combine)
    }

    /// "Median 0.4 s · Failure rate: 12% · Last success 5 minutes ago", then what is wrong with it.
    private func details(_ addon: AddonHealthSummary) -> [String] {
        guard addon.requests > 0 else { return [tr("No requests yet")] }
        var facts: [String] = []
        if addon.medianMs >= 0 {
            let seconds = (Double(addon.medianMs) / 1000).formatted(.number.precision(.fractionLength(1)))
            facts.append(tr("Median %@", "\(seconds) s"))
        }
        facts.append("\(tr("Failure rate")): \(addon.failurePercent)%")
        facts.append(addon.lastSuccessAtMs > 0 ? tr("Last success %@", ago(addon.lastSuccessAtMs)) : tr("No success yet"))
        var lines = [facts.joined(separator: " · ")]
        if addon.suggestDisabling {
            lines.append(tr("Failed %@ times in a row · consider disabling it", "\(addon.failuresInARow)"))
        }
        if let error = addon.lastError {
            lines.append(tr("Last error: %@", error))
        }
        return lines
    }

    private func ago(_ ms: Int64) -> String {
        RelativeDateTimeFormatter().localizedString(for: Date(timeIntervalSince1970: Double(ms) / 1000), relativeTo: Date())
    }
}
