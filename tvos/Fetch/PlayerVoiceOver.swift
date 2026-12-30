import SwiftUI
import UIKit

/// What VoiceOver says that nothing on screen has focus to say. In the mpv player the video is one
/// focusable surface and what's drawn over it never takes focus, so the surface says it all: the
/// title, where the video is, and what the remote does. A card that appears by itself (Skip, Up
/// Next) is announced.
enum PlayerSpeech {
    /// The card Select, Menu or Up answers, as it's heard.
    struct Prompt: Equatable {
        let text: String
        let hint: String
        /// "Next episode in 10", while a countdown runs.
        var countdown: String?

        /// Changes when there's something new to say, not at each second of the countdown.
        var key: String { "\(text)|\(countdown != nil)" }
        var spoken: String { [countdown, text, hint].compactMap { $0 }.joined(separator: ". ") }
    }

    static func announce(_ text: String) {
        guard UIAccessibility.isVoiceOverRunning, !text.isEmpty else { return }
        UIAccessibility.post(notification: .announcement, argument: text)
    }

    /// "1 hour, 2 minutes", and the seconds too when [exact].
    static func time(_ seconds: Double, exact: Bool) -> String {
        guard seconds.isFinite else { return "" }
        let whole = Duration.seconds(Int64(max(seconds, 0)))
        return exact
            ? whole.formatted(.units(allowed: [.hours, .minutes, .seconds], width: .wide))
            : Duration.seconds(Int64(max(seconds, 0)) / 60 * 60).formatted(.units(allowed: [.hours, .minutes], width: .wide))
    }

    /// How long something that goes by itself stays up: with VoiceOver three times as long and at
    /// least 15 seconds, as the Android TV's controls with a screen reader (`controlsAutoHideDelayMs`).
    static func linger(_ seconds: Int) -> Int {
        UIAccessibility.isVoiceOverRunning ? max(seconds * 3, 15) : seconds
    }
}

/// Says a message that focus isn't on (an error, a search's progress) once it has been up a moment,
/// and again when it changes. The wait lets the move of focus that often comes with it go first, or
/// that would cut it off; a message gone by then is never said.
private struct Announced: ViewModifier {
    struct Message: Equatable {
        let text: String?
        let count: Int
    }

    let message: Message

    func body(content: Content) -> some View {
        content.task(id: message) {
            guard let text = message.text else { return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            PlayerSpeech.announce(text)
        }
    }
}

extension View {
    /// Announces [text], already in the Apple TV's language, when it appears or changes (nil:
    /// nothing). Raise [count] to say the same words again, as for a second wrong PIN. In a long
    /// list put this on the list, not the row: a row scrolled out of sight says nothing.
    func announced(_ text: String?, count: Int = 0) -> some View {
        modifier(Announced(message: Announced.Message(text: text, count: count)))
    }
}

/// Speaks for the player's surface. While a panel is open its buttons speak for themselves.
struct PlayerVoiceOver: ViewModifier {
    let title: String
    let value: String
    let hint: String
    let panelOpen: Bool
    let prompt: PlayerSpeech.Prompt?
    /// A note shown for a moment ("Skipped intro").
    let note: String?
    let scrubTarget: Double?

    func body(content: Content) -> some View {
        content
            .accessibilityElement(children: panelOpen ? .contain : .ignore)
            .accessibilityLabel(Text(verbatim: panelOpen ? "" : title))
            .accessibilityValue(Text(verbatim: panelOpen ? "" : value))
            .accessibilityHint(Text(verbatim: panelOpen ? "" : hint))
            .onChange(of: prompt?.key) { _, _ in
                if let prompt { PlayerSpeech.announce(prompt.spoken) }
            }
            .onChange(of: note) { _, note in
                if let note { PlayerSpeech.announce(note) }
            }
            // Once the scrub point rests: a swipe moves it many times a second.
            .task(id: scrubTarget) {
                guard let scrubTarget else { return }
                try? await Task.sleep(nanoseconds: 300_000_000)
                guard !Task.isCancelled else { return }
                PlayerSpeech.announce(PlayerSpeech.time(scrubTarget, exact: true))
            }
    }
}
