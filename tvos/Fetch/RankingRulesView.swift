import FetchShared
import SwiftUI

/// Settings › Playback › Stream ranking: the rules Best match and the source list rank by, as the
/// Android TV's Stream Selection has them. They live in the profile's settings, so the other
/// apps follow each change. Without a website they're kept on this Apple TV.
struct RankingRulesView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var sections: [RankingSectionSummary] = []
    @State private var conflicts: [String] = []
    @State private var saving = false
    @State private var saveFailed = false

    var body: some View {
        List {
            ForEach(sections, id: \.title) { section in
                Section {
                    ForEach(section.rules, id: \.id) { rule in
                        rowView(rule).disabled(saving || !rule.available)
                    }
                } header: {
                    Text(verbatim: tr(section.title))
                } footer: {
                    if section.title == "Limits", !conflicts.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            ForEach(conflicts, id: \.self) { conflict in
                                Text(verbatim: tr(conflict)).foregroundStyle(.orange)
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle("Stream ranking")
        .onAppear(perform: reload)
        .alert("Couldn’t save. Try again.", isPresented: $saveFailed) {
            Button("OK") {}
        }
    }

    @ViewBuilder
    private func rowView(_ rule: RankingRuleSummary) -> some View {
        switch rule.kind {
        case "toggle":
            Toggle(isOn: Binding(get: { rule.on }, set: { on in save(rule.id, [on ? "true" : "false"]) })) {
                label(rule)
            }
        case "choice":
            Picker(selection: Binding(get: { rule.values.first ?? "" }, set: { value in save(rule.id, [value]) })) {
                ForEach(rule.options, id: \.value) { option in
                    Text(verbatim: Self.name(option)).tag(option.value)
                }
            } label: {
                label(rule)
            }
        case "multi":
            NavigationLink {
                RankingChoicesView(rule: rule) { values in save(rule.id, values) }
            } label: {
                HStack {
                    label(rule)
                    Spacer()
                    Text(verbatim: summary(rule)).foregroundStyle(.secondary).lineLimit(1)
                }
            }
        default:
            NavigationLink {
                RankingNamesView(rule: rule) { text in save(rule.id, [text]) }
            } label: {
                HStack {
                    label(rule)
                    Spacer()
                    Text(verbatim: rule.values.isEmpty ? tr("None") : rule.values.joined(separator: ", "))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
        }
    }

    private func label(_ rule: RankingRuleSummary) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(verbatim: tr(rule.title))
            if let subtitle = rule.subtitle {
                Text(verbatim: tr(subtitle)).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    /// What's picked, in order; "Any" for a preference with nothing picked, "None" for a list to skip.
    private func summary(_ rule: RankingRuleSummary) -> String {
        let names: [String] = rule.values.compactMap { value in
            rule.options.first { $0.value == value }.map { Self.name($0) }
        }
        if names.isEmpty { return rule.id.hasPrefix("excluded") ? tr("None") : tr("Any") }
        return names.joined(separator: ", ")
    }

    /// A choice's name: a language in the app's language, anything else as the Android TV words it.
    static func name(_ option: RankingOptionSummary) -> String {
        guard let language = option.language else { return tr(option.label) }
        return AudioLanguages.name(language)
    }

    private func reload() {
        sections = store.kit.rankingRuleSections()
        conflicts = store.kit.rankingConflicts()
    }

    private func save(_ id: String, _ values: [String]) {
        saving = true
        Task {
            let saved = (try? await store.kit.saveRankingRule(id: id, values: values)) ?? false
            saving = false
            reload()
            if !saved { saveFailed = true }
        }
    }
}

/// Several choices of a rule; where the order counts, the first one picked is the first choice.
private struct RankingChoicesView: View {
    let rule: RankingRuleSummary
    let save: ([String]) -> Void
    @State private var picked: [String]

    init(rule: RankingRuleSummary, save: @escaping ([String]) -> Void) {
        self.rule = rule
        self.save = save
        _picked = State(initialValue: rule.values)
    }

    var body: some View {
        List {
            Section {
                ForEach(rule.options, id: \.value) { option in
                    Button {
                        if let index = picked.firstIndex(of: option.value) {
                            picked.remove(at: index)
                        } else {
                            picked.append(option.value)
                        }
                        save(picked)
                    } label: {
                        HStack {
                            Text(verbatim: RankingRulesView.name(option))
                            Spacer()
                            if let index = picked.firstIndex(of: option.value) {
                                if rule.ordered {
                                    Text(verbatim: "\(index + 1)")
                                } else {
                                    Tick()
                                }
                            }
                        }
                    }
                    .chosen(picked.contains(option.value))
                }
            } footer: {
                if let subtitle = rule.subtitle { Text(verbatim: tr(subtitle)) }
            }
        }
        .navigationTitle(Text(verbatim: tr(rule.title)))
    }
}

/// Names typed for a rule (release groups, keywords, addons), separated by commas.
private struct RankingNamesView: View {
    let rule: RankingRuleSummary
    let save: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var text: String

    init(rule: RankingRuleSummary, save: @escaping (String) -> Void) {
        self.rule = rule
        self.save = save
        _text = State(initialValue: rule.values.joined(separator: ", "))
    }

    private var hint: String {
        if rule.id.hasSuffix("Keywords") { return tr("Separate keywords with commas.") }
        if rule.id.hasSuffix("Addons") { return tr("Separate addon names with commas, as they appear in the source list.") }
        return tr("Separate groups with commas, for example FLUX, NTb.")
    }

    var body: some View {
        List {
            Section {
                TextField(tr(rule.title), text: $text)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                Button("Save") {
                    save(text)
                    dismiss()
                }
            } footer: {
                Text(verbatim: hint)
            }
        }
        .navigationTitle(Text(verbatim: tr(rule.title)))
    }
}
