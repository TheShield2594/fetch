import FetchShared
import SwiftUI
import UIKit

// Settings › Theme and Settings › App icon (#1644), as on the Android TV: kept on this Apple TV,
// never synced. A theme is kept for each profile; the app icon is the Apple TV's own, one for
// everyone. Text size, bold text, contrast and motion follow tvOS's own Accessibility settings,
// so the Android TV's AMOLED, high-contrast, reduce-motion and font choices aren't repeated here.

/// The profile's theme on every tab: its accent as the tint, its ground behind the screens.
struct ProfileTheme: ViewModifier {
    let look: ThemeLookSummary?

    func body(content: Content) -> some View {
        if let look, let accent = Color(hex: look.accent) {
            content
                .tint(accent)
                .background((Color(hex: look.background) ?? .black).ignoresSafeArea())
        } else {
            content
        }
    }
}

/// A theme's name as the picker shows it.
private func themeName(_ theme: String) -> String {
    switch theme {
    case "CUSTOM": return tr("Custom")
    case "FETCH": return tr("Fetch")
    case "WHITE": return tr("White")
    case "OCEAN": return tr("Ocean")
    case "EMERALD": return tr("Emerald")
    case "AMBER": return tr("Amber")
    default: return theme
    }
}

/// The accent drawn as the theme draws it: one colour, or Custom's gradient.
private struct AccentSwatch: View {
    let look: ThemeLookSummary
    var size: CGFloat = 44

    var body: some View {
        Circle()
            .fill(LinearGradient(colors: look.gradient.compactMap { Color(hex: $0) }, startPoint: .leading, endPoint: .trailing))
            .frame(width: size, height: size)
            .overlay(Circle().strokeBorder(.white.opacity(0.25), lineWidth: 1))
            .accessibilityHidden(true)
    }
}

/// Settings › Theme: the built-in themes and Custom, for the open profile.
struct ThemeView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var settings: ThemeSettingsSummary?
    @State private var editing = false

    var body: some View {
        Form {
            if let settings {
                Section {
                    ForEach(store.kit.themeNames, id: \.self) { name in
                        Button {
                            if name == "CUSTOM" {
                                editing = true
                            } else {
                                select(name)
                            }
                        } label: {
                            HStack(spacing: 30) {
                                AccentSwatch(look: store.kit.themeLook(theme: name, customColors: settings.customColors))
                                Text(themeName(name))
                                Spacer()
                                if settings.theme == name {
                                    Image(systemName: "checkmark").accessibilityLabel(tr("Selected"))
                                }
                            }
                        }
                    }
                } footer: {
                    Text("Pick the accent color used across the app")
                }
            }
        }
        .navigationTitle("Theme")
        .onAppear { settings = store.kit.themeSettings() }
        .sheet(isPresented: $editing) {
            CustomThemeEditor(initial: settings?.customColors ?? []) {
                settings = store.kit.themeSettings()
                store.themeChanged()
            }
            .environmentObject(store)
        }
    }

    private func select(_ name: String) {
        _ = store.kit.saveTheme(theme: name, customColors: [])
        settings = store.kit.themeSettings()
        store.themeChanged()
    }
}

/// Custom: one colour or a gradient of three, each picked from the Android TV's swatches, with a
/// preview of the Play button. Colours whose label wouldn't read aren't saved.
private struct CustomThemeEditor: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    let onSave: () -> Void
    @State private var colors: [String]
    @State private var gradient: Bool
    @State private var editingIndex = 1
    @State private var error: String?

    init(initial: [String], onSave: @escaping () -> Void) {
        let start = initial.count == 3 ? initial : ["#B75AFF", "#EC70A9", "#FFB37A"]
        _colors = State(initialValue: start)
        _gradient = State(initialValue: Set(start).count > 1)
        self.onSave = onSave
    }

    /// What is saved: the gradient's three, or the middle one three times.
    private var picked: [String] { gradient ? colors : Array(repeating: colors[1], count: 3) }

    private var look: ThemeLookSummary { store.kit.themeLook(theme: "CUSTOM", customColors: picked) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Style", selection: $gradient) {
                        Text("Single color").tag(false)
                        Text("Gradient").tag(true)
                    }
                    if gradient {
                        Picker("Color", selection: $editingIndex) {
                            ForEach(0..<3, id: \.self) { index in
                                Text(tr("Color %@", String(index + 1))).tag(index)
                            }
                        }
                    }
                } header: {
                    Text(gradient ? "Your custom gradient" : "Your custom color")
                } footer: {
                    Text(gradient
                        ? tr("Choose three colors for your theme. Select a color to edit it.")
                        : tr("Choose a color for your theme."))
                }
                Section {
                    LazyVGrid(columns: Array(repeating: GridItem(.fixed(90), spacing: 24), count: 9), spacing: 24) {
                        ForEach(store.kit.themeSwatches, id: \.self) { swatch in
                            Button {
                                colors[gradient ? editingIndex : 1] = swatch
                                error = nil
                            } label: {
                                Circle()
                                    .fill(Color(hex: swatch) ?? .gray)
                                    .frame(width: 60, height: 60)
                                    .overlay {
                                        if colors[gradient ? editingIndex : 1] == swatch {
                                            Image(systemName: "checkmark").foregroundStyle(.black)
                                        }
                                    }
                            }
                            .buttonStyle(.card)
                            .accessibilityLabel(swatch)
                        }
                    }
                    .padding(.vertical, 12)
                }
                Section {
                    HStack(spacing: 30) {
                        Label("Play", systemImage: "play.fill")
                            .font(.headline)
                            .foregroundStyle(Color(hex: look.label) ?? .white)
                            .padding(.horizontal, 40)
                            .padding(.vertical, 18)
                            .background(
                                LinearGradient(colors: look.gradient.compactMap { Color(hex: $0) }, startPoint: .leading, endPoint: .trailing),
                                in: Capsule()
                            )
                        Spacer()
                    }
                    .padding(24)
                    .background(Color(hex: look.card) ?? .black, in: RoundedRectangle(cornerRadius: 16))
                    if look.adjusted {
                        Text("Lightened a little so buttons stay visible on dark backgrounds").foregroundStyle(.secondary)
                    }
                    if !look.meetsContrast {
                        Text("Text would be hard to read on these colors. Pick colors closer in brightness to save.").foregroundStyle(.orange)
                    }
                } header: {
                    Text("Preview")
                }
                Section {
                    Button("Save theme", action: save).disabled(!look.meetsContrast)
                    if let error { Text(tr(error)).foregroundStyle(.orange) }
                }
            }
            .navigationTitle("Custom")
        }
    }

    private func save() {
        if let refused = store.kit.saveTheme(theme: "CUSTOM", customColors: picked) {
            error = refused
            return
        }
        onSave()
        dismiss()
    }
}

/// Settings › App icon: the Apple TV's alternate icons, one per theme family, as the Android TV's
/// launcher styles (Rose gold is retired there, so it isn't offered).
struct AppIconView: View {
    private struct Style: Identifiable {
        /// The asset catalog's alternate icon; nil for the primary one.
        let icon: String?
        let preview: String
        let name: String
        var id: String { preview }
    }

    private let styles = [
        Style(icon: nil, preview: "IconPreview-original", name: "Original"),
        Style(icon: "AppIcon-arctic-blue", preview: "IconPreview-arctic-blue", name: "Arctic blue"),
        Style(icon: "AppIcon-emerald", preview: "IconPreview-emerald", name: "Emerald"),
        Style(icon: "AppIcon-copper", preview: "IconPreview-copper", name: "Copper"),
        Style(icon: "AppIcon-graphite", preview: "IconPreview-graphite", name: "Graphite"),
    ]
    @State private var current = UIApplication.shared.alternateIconName
    @State private var failed = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 40) {
                Text("Each style matches one of the themes.").foregroundStyle(.secondary)
                LazyVGrid(columns: Array(repeating: GridItem(.fixed(400), spacing: 60), count: 3), spacing: 60) {
                    ForEach(styles) { style in
                        Button {
                            choose(style.icon)
                        } label: {
                            VStack(spacing: 16) {
                                Image(style.preview)
                                    .resizable()
                                    .aspectRatio(400.0 / 240.0, contentMode: .fit)
                                    .frame(width: 400)
                                HStack {
                                    Text(tr(style.name))
                                    if current == style.icon {
                                        Image(systemName: "checkmark.circle.fill").accessibilityLabel(tr("Selected"))
                                    }
                                }
                                .padding(.bottom, 12)
                            }
                        }
                        .buttonStyle(.card)
                    }
                }
                if failed {
                    Text("The icon could not be changed. Please try again.").foregroundStyle(.orange)
                }
            }
            .padding(60)
        }
        .navigationTitle("App icon")
    }

    private func choose(_ icon: String?) {
        guard UIApplication.shared.supportsAlternateIcons, icon != current else { return }
        failed = false
        UIApplication.shared.setAlternateIconName(icon) { error in
            Task { @MainActor in
                if error == nil {
                    current = icon
                } else {
                    failed = true
                }
            }
        }
    }
}
