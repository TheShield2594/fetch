import FetchShared
import SwiftUI

/// Every addon's sources for one movie or episode, ranked best first as they answer, with
/// "Play best match" on top: the same Stream Selection rules and chips as the other apps.
struct SourcesView: View {
    let meta: MetaDetail
    let videoId: String
    let title: String

    @EnvironmentObject private var store: AddonStore
    @State private var answers: [AddonStreams] = []
    @State private var ranked: RankedSources?
    @State private var finished = false
    @State private var playing: StreamSummary?
    /// The source waiting for "where to play it?".
    @State private var choosing: StreamSummary?
    @State private var openFailed: String?
    /// How badges show, synced from the website as on the Android TV app.
    @State private var badges: BadgeDisplay?
    @AppStorage(SourcePlayerChoice.key) private var preferred = SourcePlayerChoice.ask.rawValue

    var body: some View {
        List {
            Section {
                Text(title).font(.headline)
                if !finished {
                    HStack(spacing: 16) {
                        ProgressView()
                        Text("Asking your addons… \(answers.count) answered").foregroundStyle(.secondary)
                    }
                }
                if let best = ranked?.best {
                    Button {
                        select(best)
                    } label: {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Play best match").font(.headline)
                            Text(best.addonName).font(.caption).foregroundStyle(.secondary)
                            SourceChips(chips: best.chips)
                        }
                    }
                }
            }
            if let ranked, !ranked.sources.isEmpty {
                Section("All sources, best first") {
                    ForEach(Array(ranked.sources.enumerated()), id: \.offset) { _, item in
                        sourceRow(item)
                    }
                }
            }
            let failed = answers.filter { $0.error != nil }
            if !failed.isEmpty {
                Section("Didn't answer") {
                    ForEach(Array(failed.enumerated()), id: \.offset) { _, answer in
                        LabeledContent(answer.addonName, value: answer.error ?? "")
                    }
                }
            }
            if finished && answers.allSatisfy({ $0.streams.isEmpty }) {
                Text(answers.isEmpty ? "None of your addons offer sources for this." : "No addon found a source.")
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle(meta.name)
        .confirmationDialog(
            "Play this source in",
            isPresented: Binding(get: { choosing != nil }, set: { if !$0 { choosing = nil } }),
            presenting: choosing
        ) { stream in
            Button("Fetch") { playing = stream }
            ForEach(ExternalPlayer.installed) { player in
                Button(player.name) { openExternally(stream, in: player) }
            }
        } message: { stream in
            Text("Another player won't update Continue Watching.")
        }
        .alert("Couldn't open the player", isPresented: Binding(get: { openFailed != nil }, set: { if !$0 { openFailed = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(openFailed ?? "")
        }
        .task {
            badges = store.kit.badgeDisplay()
            for await answer in store.kit.sources(type: meta.type, videoId: videoId) {
                answers.append(answer)
                // Ranked by the profile's Stream Selection rules, synced from the website.
                ranked = store.kit.rankSources(answers: answers)
            }
            finished = true
        }
        .fullScreenCover(item: $playing, onDismiss: { store.refreshProgress() }) { stream in
            PlayerView(
                link: stream.url ?? "",
                title: title,
                resumeSeconds: Double(store.kit.resumeSeconds(videoId: videoId)),
                onProgress: { position, duration in
                    store.kit.recordProgress(contentId: meta.id, videoId: videoId, positionMs: position, durationMs: duration)
                },
                onPlayback: { event, position, duration in
                    switch event {
                    case .started:
                        store.kit.playbackStarted(contentId: meta.id, videoId: videoId, positionMs: position, durationMs: duration)
                    case .paused:
                        store.kit.playbackPaused(contentId: meta.id, videoId: videoId, positionMs: position, durationMs: duration)
                    case .stopped:
                        store.kit.playbackStopped(contentId: meta.id, videoId: videoId, positionMs: position, durationMs: duration)
                    }
                }
            )
        }
    }
}

extension SourcesView {
    /// Plays [stream] where Settings says, or asks when there's a choice to make.
    private func select(_ stream: StreamSummary) {
        let installed = ExternalPlayer.installed
        switch SourcePlayerChoice(rawValue: preferred) ?? .ask {
        case .fetch:
            playing = stream
        case .external(let player) where installed.contains(player):
            openExternally(stream, in: player)
        default:
            if installed.isEmpty { playing = stream } else { choosing = stream }
        }
    }

    private func openExternally(_ stream: StreamSummary, in player: ExternalPlayer) {
        guard let link = stream.url else { return }
        Task {
            if !(await player.open(link)) {
                openFailed = "\(player.name) didn't open this source."
            }
        }
    }
}

extension SourcesView {
    private func sourceRow(_ item: RankedSource) -> some View {
        let stream = item.source
        let showLogo = badges?.showAddonLogo ?? true
        let onTop = badges?.badgesOnTop ?? false
        let strip = SourceBadges(badges: stream.badges, size: (badges?.showFileSize ?? true) ? stream.sizeBadge : nil)
        return Button {
            select(stream)
        } label: {
            HStack(alignment: .center, spacing: 24) {
                VStack(alignment: .leading, spacing: 6) {
                    if onTop { strip }
                    HStack(spacing: 12) {
                        Text(stream.name).font(.headline)
                        // As on the Android TV app, the addon switch hides its name with its logo.
                        if showLogo {
                            Text(stream.addonName).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    SourceChips(chips: stream.chips)
                    if !stream.detail.isEmpty {
                        Text(stream.detail).font(.caption).foregroundStyle(.secondary).lineLimit(3)
                    }
                    if let ruledOut = item.ruledOut {
                        Text("Not auto-played: \(ruledOut)").font(.caption2).foregroundStyle(.secondary)
                    }
                    if let reason = stream.unplayableReason {
                        Text(reason).font(.caption2).foregroundStyle(.orange)
                    }
                    if !onTop { strip }
                }
                Spacer(minLength: 0)
                if showLogo, let logo = stream.addonLogo, let url = URL(string: logo) {
                    AsyncImage(url: url) { image in
                        image.resizable().scaledToFit()
                    } placeholder: {
                        Color.clear
                    }
                    .frame(width: 56, height: 56)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
                    .accessibilityLabel(stream.addonName)
                }
            }
        }
        .disabled(stream.url == nil)
    }
}

/// What a source's release name says ("4K", "DV P8", "HEVC", "DD+ Atmos", "18.2 GB", "Cached"), as on the other apps.
private struct SourceChips: View {
    let chips: [String]

    var body: some View {
        if !chips.isEmpty {
            HStack(spacing: 8) {
                ForEach(Array(chips.enumerated()), id: \.offset) { _, chip in
                    Text(chip)
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(chip == "Cached" ? Color.green.opacity(0.35) : Color.white.opacity(0.15), in: Capsule())
                }
            }
        }
    }
}

/// A source's badge-pack images and its "SIZE 4.2 GB" chip, drawn as the Android TV app's
/// StreamBadgeChips: each image on its pack's fill and outline, the size chip last.
private struct SourceBadges: View {
    let badges: [BadgeSummary]
    let size: String?

    var body: some View {
        if !badges.isEmpty || size != nil {
            // One line, cut off at the edge as on the Android TV app, however many packs match.
            HStack(spacing: 8) {
                ForEach(Array(badges.enumerated()), id: \.offset) { _, badge in
                    BadgeImage(badge: badge)
                }
                if let size {
                    Text(size)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 10)
                        .frame(height: 30)
                        .background(Color.black, in: RoundedRectangle(cornerRadius: 6))
                }
            }
            .fixedSize(horizontal: true, vertical: false)
            .frame(maxWidth: .infinity, alignment: .leading)
            .clipped()
        }
    }
}

private struct BadgeImage: View {
    let badge: BadgeSummary

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 6)
        AsyncImage(url: URL(string: badge.imageURL)) { image in
            image.resizable().scaledToFit()
        } placeholder: {
            Color.clear
        }
        .frame(minWidth: 50, maxWidth: 138)
        .frame(height: 24)
        .padding(.horizontal, 4)
        .padding(.vertical, 3)
        .background(Color(argbHex: badge.fillColor) ?? .clear, in: shape)
        .overlay {
            if let border = Color(argbHex: badge.borderColor) {
                shape.strokeBorder(border, lineWidth: 1)
            }
        }
        .accessibilityLabel(badge.name)
    }
}

extension Color {
    /// `AARRGGBB` hex, as the kit gives badge colours; nil for nil.
    init?(argbHex: String?) {
        guard let argbHex, argbHex.count == 8, let value = UInt32(argbHex, radix: 16) else { return nil }
        self.init(
            .sRGB,
            red: Double((value >> 16) & 0xFF) / 255,
            green: Double((value >> 8) & 0xFF) / 255,
            blue: Double(value & 0xFF) / 255,
            opacity: Double((value >> 24) & 0xFF) / 255
        )
    }
}

extension StreamSummary: Identifiable {}
