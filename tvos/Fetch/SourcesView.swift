import FetchShared
import SwiftUI

/// Every addon's sources for one movie or episode, listed as they answer.
struct SourcesView: View {
    let meta: MetaDetail
    let videoId: String
    let title: String

    @EnvironmentObject private var store: AddonStore
    @State private var answers: [AddonStreams] = []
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
            }
            ForEach(Array(answers.enumerated()), id: \.offset) { _, answer in
                Section(answer.addonName) {
                    if let error = answer.error {
                        Text(error).foregroundStyle(.secondary)
                    } else if answer.streams.isEmpty {
                        Text("No sources").foregroundStyle(.secondary)
                    }
                    ForEach(Array(answer.streams.enumerated()), id: \.offset) { _, stream in
                        Button {
                            select(stream)
                        } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(stream.name).font(.headline)
                                if !stream.detail.isEmpty {
                                    Text(stream.detail).font(.caption).foregroundStyle(.secondary).lineLimit(3)
                                }
                                if let reason = stream.unplayableReason {
                                    Text(reason).font(.caption2).foregroundStyle(.orange)
                                }
                            }
                        }
                        .disabled(stream.url == nil)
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
            Text(SourcePlayerChoice.looksUnplayable(stream.url ?? "")
                ? "This looks like an MKV file, which Fetch's player can't open yet. Another player won't update Continue Watching."
                : "Another player won't update Continue Watching.")
        }
        .alert("Couldn't open the player", isPresented: Binding(get: { openFailed != nil }, set: { if !$0 { openFailed = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(openFailed ?? "")
        }
        .task {
            for await answer in store.kit.sources(type: meta.type, videoId: videoId) {
                answers.append(answer)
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

extension StreamSummary: Identifiable {}
