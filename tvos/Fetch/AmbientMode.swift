import FetchShared
import SwiftUI
import UIKit

/// When the remote was last used, and whether Ambient Mode is up: the Android TV's
/// `AmbientIdleController`. Every press and swipe anywhere in the app counts, through
/// [InteractionRecognizer] on the window; the player and trailers hold Ambient Mode off while
/// they play ([ambientSuspended]).
@MainActor
final class AmbientIdle: ObservableObject {
    static let shared = AmbientIdle()

    @Published private(set) var lastInteraction = Date()
    @Published private(set) var isShowing = false
    @Published private(set) var suspended = 0

    private var installed = false

    func interacted() {
        lastInteraction = Date()
    }

    func show() {
        guard suspended == 0 else { return }
        isShowing = true
    }

    func dismiss() {
        isShowing = false
        interacted()
    }

    func suspend() {
        suspended += 1
        if isShowing { dismiss() }
    }

    func resume() {
        suspended = max(0, suspended - 1)
        interacted()
    }

    /// Watches the app's window for presses and swipes; once.
    func install() {
        guard !installed else { return }
        let window = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first { $0.isKeyWindow } ?? UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first
        guard let window else { return }
        let recognizer = InteractionRecognizer { [weak self] in
            Task { @MainActor in self?.interacted() }
        }
        window.addGestureRecognizer(recognizer)
        installed = true
    }
}

/// Notes every press and touch the window gets, and lets it through untouched.
final class InteractionRecognizer: UIGestureRecognizer, UIGestureRecognizerDelegate {
    private let onInteraction: () -> Void

    init(onInteraction: @escaping () -> Void) {
        self.onInteraction = onInteraction
        super.init(target: nil, action: nil)
        cancelsTouchesInView = false
        delaysTouchesBegan = false
        delaysTouchesEnded = false
        delegate = self
    }

    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent) {
        onInteraction()
        state = .failed
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        onInteraction()
        state = .failed
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
        true
    }
}

extension View {
    /// Holds Ambient Mode off while this view is on screen (the player, a trailer).
    func ambientSuspended() -> some View {
        onAppear { AmbientIdle.shared.suspend() }
            .onDisappear { AmbientIdle.shared.resume() }
    }
}

/// Ambient Mode over the whole app, as the Android TV's `AmbientModeHost`: after the profile's
/// idle time with no press, the artwork slideshow or the clock; any press ends it, and that
/// press does nothing else. It runs until the Apple TV's own screen saver takes over.
struct AmbientModeHost: View {
    @EnvironmentObject private var store: AddonStore
    @ObservedObject private var idle = AmbientIdle.shared
    @State private var slides: [MetaSummary] = []
    @State private var loadedAt: Date?
    @State private var loadedKeys: [String]?
    @FocusState private var focused: Bool

    private var settings: AmbientSettingsSummary { store.kit.ambientSettings() }

    var body: some View {
        ZStack {
            if idle.isShowing {
                Group {
                    if settings.clock {
                        AmbientClockFace(resume: store.continueWatching.first { !$0.upcoming })
                    } else {
                        AmbientSlideshow(slides: slides)
                    }
                }
                .ignoresSafeArea()
                .transition(.opacity)
                .focusable()
                .focused($focused)
                .onAppear { focused = true }
                // The press that wakes it is used up here, as on the Android TV.
                .onTapGesture { idle.dismiss() }
                .onMoveCommand { _ in idle.dismiss() }
                .onPlayPauseCommand { idle.dismiss() }
                .onExitCommand { idle.dismiss() }
            }
        }
        .animation(.easeInOut(duration: 0.8), value: idle.isShowing)
        .onAppear { idle.install() }
        // Waits out the idle time from the last press; a press starts the wait again.
        .task(id: "\(idle.lastInteraction.timeIntervalSince1970)-\(store.currentSlot)-\(store.ambientVersion)-\(idle.suspended)") {
            let settings = self.settings
            guard settings.enabled, store.phase == .ready, idle.suspended == 0, !idle.isShowing else { return }
            let wait = idle.lastInteraction.addingTimeInterval(Double(settings.timeoutMinutes) * 60).timeIntervalSinceNow
            if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000)) }
            guard !Task.isCancelled else { return }
            idle.show()
        }
        .task(id: idle.isShowing) {
            guard idle.isShowing, !settings.clock else { return }
            await loadSlides()
        }
    }

    /// The slides, read again when the catalogs changed or after half an hour; else reshuffled.
    private func loadSlides() async {
        let keys = settings.catalogKeys
        let stale = loadedAt.map { Date().timeIntervalSince($0) > 30 * 60 } ?? true
        if keys == loadedKeys, !stale, !slides.isEmpty {
            slides.shuffle()
            return
        }
        if let loaded = try? await store.kit.loadAmbientSlides() {
            slides = loaded
            loadedKeys = keys
            loadedAt = Date()
        }
    }
}

/// Backdrops one at a time, ten seconds each, with a slow drift and the title's logo or name and
/// genres, as the Android TV's `AmbientSlideshow`.
struct AmbientSlideshow: View {
    let slides: [MetaSummary]
    @State private var index = 0
    @State private var drift = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            Color.black
            if let slide = slides.isEmpty ? nil : slides[index % slides.count] {
                RemoteImage(url: slide.background, placeholder: "")
                    .scaleEffect(drift && !reduceMotion ? 1.08 : 1.0)
                    .animation(.linear(duration: 11), value: drift)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .clipped()
                    .id(slide.id)
                    .transition(.opacity)
                LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .center, endPoint: .bottom)
                VStack(alignment: .leading, spacing: 12) {
                    if let logo = slide.logo, let url = URL(string: logo) {
                        AsyncImage(url: url) { phase in
                            if let image = phase.image {
                                image.resizable().aspectRatio(contentMode: .fit)
                            } else {
                                Text(verbatim: slide.name).font(.title.bold())
                            }
                        }
                        .frame(maxWidth: 520, maxHeight: 160, alignment: .bottomLeading)
                    } else {
                        Text(verbatim: slide.name).font(.title.bold())
                    }
                    if !slide.genres.isEmpty {
                        Text(verbatim: slide.genres.prefix(3).map { tr($0) }.joined(separator: " · "))
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }
                .id("\(slide.id)-text")
                .transition(.opacity)
                .padding(80)
            }
        }
        .animation(.easeInOut(duration: 0.9), value: index)
        .task(id: slides.count) {
            index = 0
            guard !slides.isEmpty else { return }
            while !Task.isCancelled {
                drift = false
                try? await Task.sleep(nanoseconds: 50_000_000)
                drift = true
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                guard !Task.isCancelled else { return }
                index += 1
            }
        }
    }
}

/// The time, the date, and what to resume, as the Android TV's `AmbientClock`; it drifts a
/// little each minute so nothing sits in one place for long.
struct AmbientClockFace: View {
    let resume: ProgressSummary?
    @State private var offset = CGSize.zero

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            ZStack {
                Color.black
                VStack(spacing: 24) {
                    Text(context.date, format: .dateTime.hour().minute())
                        .font(.system(size: 180, weight: .thin, design: .rounded))
                        .monospacedDigit()
                    Text(context.date, format: .dateTime.weekday(.wide).month(.wide).day())
                        .font(.title3)
                        .foregroundStyle(.secondary)
                    if let resume {
                        VStack(spacing: 6) {
                            Text("Resume").font(.caption).foregroundStyle(.secondary)
                            Text(verbatim: resume.name).font(.headline)
                            Text(verbatim: resume.label).font(.caption).foregroundStyle(.secondary)
                        }
                        .padding(.top, 40)
                    }
                }
                .offset(offset)
            }
            .onChange(of: Calendar.current.component(.minute, from: context.date)) { _, _ in
                withAnimation(.easeInOut(duration: 2)) {
                    offset = CGSize(width: .random(in: -60...60), height: .random(in: -40...40))
                }
            }
        }
    }
}

/// Settings › Ambient Mode: on or off, how long to wait, artwork or the clock, and up to three
/// catalogs for the artwork. Kept on this Apple TV for the profile, as on the Android TV.
struct AmbientSettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var enabled = true
    @State private var timeout = 5
    @State private var clock = false
    @State private var keys: [String] = []
    @State private var catalogs: [AmbientCatalogSummary] = []

    var body: some View {
        Form {
            Toggle(isOn: $enabled) {
                VStack(alignment: .leading) {
                    Text("Ambient Mode")
                    Text("Fill the screen with backdrops after a period with no remote input").font(.caption).foregroundStyle(.secondary)
                }
            }
            // Essential mode has only the switch, as on the Android TV.
            if enabled && !store.isEssential {
                Picker(selection: $timeout) {
                    ForEach(store.kit.ambientTimeoutOptions.map { Int(truncating: $0) }, id: \.self) { minutes in
                        Text(verbatim: trCount("%ld minutes", minutes)).tag(minutes)
                    }
                } label: {
                    Text("Start After")
                }
                Picker(selection: $clock) {
                    Text("Artwork").tag(false)
                    Text("Clock").tag(true)
                } label: {
                    Text("Show")
                }
                if !clock {
                    Section {
                        if catalogs.isEmpty {
                            Text("No catalogs to choose from yet. Install an add-on with catalogs to pick some.")
                                .foregroundStyle(.secondary)
                        }
                        ForEach(catalogs, id: \.key) { catalog in
                            Button {
                                toggle(catalog.key)
                            } label: {
                                HStack {
                                    VStack(alignment: .leading) {
                                        Text(verbatim: catalog.title)
                                        Text(verbatim: catalog.source).font(.caption).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    if keys.contains(catalog.key) { Image(systemName: "checkmark") }
                                }
                            }
                            .disabled(!keys.contains(catalog.key) && keys.count >= Int(store.kit.ambientMaxCatalogs))
                        }
                    } header: {
                        Text("Catalogs")
                    } footer: {
                        Text(keys.isEmpty ? tr("With none chosen, the artwork comes from Home's first catalog.") : tr("Choose up to 3 catalogs"))
                    }
                }
            }
        }
        .navigationTitle(tr("Ambient Mode"))
        .onAppear(perform: load)
        .onChange(of: enabled) { _, _ in save() }
        .onChange(of: timeout) { _, _ in save() }
        .onChange(of: clock) { _, _ in save() }
        .onChange(of: keys) { _, _ in save() }
    }

    private func load() {
        let settings = store.kit.ambientSettings()
        enabled = settings.enabled
        timeout = Int(settings.timeoutMinutes)
        clock = settings.clock
        keys = settings.catalogKeys
        catalogs = store.kit.ambientCatalogs()
    }

    private func toggle(_ key: String) {
        if let index = keys.firstIndex(of: key) {
            keys.remove(at: index)
        } else if keys.count < Int(store.kit.ambientMaxCatalogs) {
            keys.append(key)
        }
    }

    private func save() {
        store.kit.saveAmbientSettings(enabled: enabled, timeoutMinutes: Int32(timeout), catalogKeys: keys, clock: clock)
        store.ambientChanged()
    }
}
