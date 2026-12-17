import FetchShared
import SwiftUI

/// Plays one source of a movie or episode with the player extras (skip segments, Up Next, the
/// sleep timer), and goes on to the next episode when Up Next starts it: its sources are asked
/// for, the same release is picked when an addon groups them (its binge group), else Play best
/// match's, and the next player opens in place of this one.
struct EpisodePlayback: View {
    let meta: MetaDetail
    let stream: StreamSummary
    let videoId: String
    let title: String

    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var playing: Playing?
    @State private var finding: EpisodeSummary?
    @State private var failure: String?

    /// What is open in the player.
    private struct Playing: Identifiable {
        let videoId: String
        let title: String
        let stream: StreamSummary
        let extras: PlayerExtrasModel

        var id: String { videoId }
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let playing {
                player(for: playing)
                    .id(playing.id)
            } else if let finding {
                VStack(spacing: 24) {
                    ProgressView()
                    Text(tr("Finding a source for %@…", "S\(finding.season) E\(finding.episode)")).font(.title3)
                }
            } else if let failure {
                VStack(spacing: 24) {
                    Text("Couldn't play the next episode").font(.title2.bold())
                    Text(tr(failure)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    Button("Back") { dismiss() }
                }
                .padding(80)
            }
        }
        .onAppear {
            if playing == nil && finding == nil && failure == nil {
                open(videoId: videoId, title: title, stream: stream)
            }
        }
    }

    private func player(for item: Playing) -> some View {
        PlayerView(
            link: item.stream.url ?? "",
            title: item.title,
            resume: store.kit.resumePoint(videoId: item.videoId),
            onProgress: { position, duration in
                store.kit.recordProgress(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
            },
            onPlayback: { event, position, duration in
                switch event {
                case .started:
                    store.kit.playbackStarted(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                case .paused:
                    store.kit.playbackPaused(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                case .stopped:
                    store.kit.playbackStopped(contentId: meta.id, videoId: item.videoId, positionMs: position, durationMs: duration)
                    // A source from the profile's media server hears where it stopped too.
                    if let url = item.stream.url {
                        store.kit.reportToMediaServer(streamUrl: url, positionMs: position, durationMs: duration)
                    }
                }
            },
            extras: item.extras
        )
    }

    private func open(videoId: String, title: String, stream: StreamSummary) {
        let extras = PlayerExtrasModel(kit: store.kit, contentId: meta.id, videoId: videoId)
        extras.close = { dismiss() }
        extras.playNext = { next in
            Task { await playNext(next, after: stream) }
        }
        finding = nil
        playing = Playing(videoId: videoId, title: title, stream: stream, extras: extras)
    }

    /// Closes this episode's player (it saves where it got to and reports the stop), then finds
    /// the next one's source and opens it.
    private func playNext(_ next: EpisodeSummary, after previous: StreamSummary) async {
        finding = next
        playing = nil
        var answers: [AddonStreams] = []
        for await answer in store.kit.sources(type: meta.type, videoId: next.id) {
            answers.append(answer)
        }
        guard finding?.id == next.id else { return }
        // The sleep timer ran out while the source was found: stop here.
        if SleepTimer.shared.hasExpired {
            SleepTimer.shared.set(nil)
            dismiss()
            return
        }
        guard let source = store.kit.nextEpisodeSource(answers: answers, previous: previous), source.url != nil else {
            finding = nil
            failure = tr("None of your addons had a source Fetch can play for %@.", "S\(next.season) E\(next.episode)")
            return
        }
        open(videoId: next.id, title: "\(meta.name) · S\(next.season) E\(next.episode) · \(next.title)", stream: source)
    }
}
