import SwiftUI

// What's chosen is shown with a tick and said by VoiceOver as "Selected": the row carries the trait
// and the tick itself stays silent, so every list of choices reads the same.

/// The tick of a chosen row. [shown] false keeps its space, so the row's text doesn't move.
struct Tick: View {
    var shown = true

    var body: some View {
        Image(systemName: "checkmark").opacity(shown ? 1 : 0).accessibilityHidden(true)
    }
}

extension View {
    /// Has VoiceOver say "Selected" for a chosen button or row.
    func chosen(_ on: Bool) -> some View {
        accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// A row that is chosen or not, with its tick at the end.
struct TickRow<Content: View>: View {
    let on: Bool
    let action: () -> Void
    @ViewBuilder let content: Content

    init(on: Bool, action: @escaping () -> Void, @ViewBuilder content: () -> Content) {
        self.on = on
        self.action = action
        self.content = content()
    }

    var body: some View {
        Button(action: action) {
            HStack {
                content
                Spacer()
                if on { Tick() }
            }
        }
        .chosen(on)
    }
}

/// A row of the player's panels: the tick comes first, over a column as wide as the panel gives it.
struct PanelRow<Content: View>: View {
    let on: Bool
    var alignment: VerticalAlignment = .center
    let action: () -> Void
    @ViewBuilder let content: Content

    init(on: Bool, alignment: VerticalAlignment = .center, action: @escaping () -> Void, @ViewBuilder content: () -> Content) {
        self.on = on
        self.alignment = alignment
        self.action = action
        self.content = content()
    }

    var body: some View {
        Button(action: action) {
            HStack(alignment: alignment, spacing: 16) {
                Tick(shown: on)
                content
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .chosen(on)
    }
}

/// One of a few choices beside each other, ticked when it's the one.
struct ChoiceButton: View {
    let title: String
    let on: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            if on {
                Label { Text(verbatim: title) } icon: { Tick() }
            } else {
                Text(verbatim: title)
            }
        }
        .chosen(on)
    }
}

/// A choice in a `Menu`. The menu draws a toggle's tick and says it's selected; it keeps neither the
/// trait nor the silent tick of a plain button. Choosing the one already chosen does nothing.
struct MenuChoice: View {
    let title: String
    let on: Bool
    let choose: () -> Void

    var body: some View {
        Toggle(isOn: Binding(get: { on }, set: { _ in if !on { choose() } })) {
            Text(verbatim: title)
        }
    }
}

/// Colours by name, for VoiceOver: a swatch shows nothing else.
enum ColourNames {
    /// The names of `PROFILE_AVATAR_COLORS`, in its order, as the Android TV's.
    private static let profile = ["Crimson", "Ocean", "Violet", "Emerald", "Amber", "Rose", "Cyan", "Brown"]

    static func profile(at index: Int) -> String {
        profile.indices.contains(index) ? tr(profile[index]) : tr("Color %@", String(index + 1))
    }

    /// The plain name of a "#RRGGBB", by its hue, as the desktop app's; the code itself when it isn't one.
    static func of(_ hex: String) -> String {
        let digits = hex.hasPrefix("#") ? String(hex.dropFirst()) : hex
        guard digits.count == 6, let rgb = Int(digits, radix: 16) else { return hex }
        let red = Double((rgb >> 16) & 0xFF) / 255
        let green = Double((rgb >> 8) & 0xFF) / 255
        let blue = Double(rgb & 0xFF) / 255
        let most = max(red, green, blue)
        let spread = most - min(red, green, blue)
        if most < 0.12 { return tr("Black") }
        if spread / most < 0.1 { return most > 0.95 ? tr("White") : tr("Gray") }
        var hue: Double
        if most == red {
            hue = 60 * (green - blue) / spread
        } else if most == green {
            hue = 60 * (blue - red) / spread + 120
        } else {
            hue = 60 * (red - green) / spread + 240
        }
        if hue < 0 { hue += 360 }
        switch hue {
        case ..<14, 345...: return tr("Red")
        case ..<36: return tr("Orange")
        case ..<65: return tr("Yellow")
        case ..<165: return tr("Green")
        case ..<200: return tr("Cyan")
        case ..<250: return tr("Blue")
        case ..<295: return tr("Purple")
        default: return tr("Pink")
        }
    }
}
