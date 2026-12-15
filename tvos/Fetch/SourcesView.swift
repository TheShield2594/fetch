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
                            playing = stream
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
                }
            )
        }
    }
}

extension StreamSummary: Identifiable {}
