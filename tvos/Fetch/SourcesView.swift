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
        return Button {
            select(stream)
        } label: {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 12) {
                    Text(stream.name).font(.headline)
                    Text(stream.addonName).font(.caption).foregroundStyle(.secondary)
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

extension StreamSummary: Identifiable {}
