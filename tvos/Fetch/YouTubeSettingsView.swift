import FetchShared
import SwiftUI

/// Settings › YouTube, as the Android TV's YouTube settings page: the profile's YouTube sign-in
/// (by code or QR, as Trakt's), the channel it acts as, SponsorBlock, watch history, what the feeds
/// leave out, Home's YouTube row, video quality, autoplay, DeArrow and dislike counts. Each profile keeps its own.
struct YouTubeSettingsView: View {
    @EnvironmentObject private var store: AddonStore
    @State private var settings: YouTubeSettingsSummary?
    @State private var signingIn = false
    @State private var channels: [YouTubeChannelSummary] = []

    var body: some View {
        List {
            if let settings {
                Section {
                    if settings.signedIn {
                        LabeledContent(tr("Signed in as"), value: settings.accountName ?? "YouTube")
                        if channels.count > 1 {
                            Menu {
                                ForEach(channels, id: \.name) { channel in
                                    Button {
                                        store.kit.selectYouTubeChannel(pageId: channel.pageId, name: channel.name)
                                        reload()
                                    } label: {
                                        if channel.selected { Label(channel.name, systemImage: "checkmark") } else { Text(verbatim: channel.name) }
                                    }
                                }
                            } label: {
                                Text("Channel")
                            }
                        }
                        Button(tr("Sign out"), role: .destructive) {
                            store.kit.signOutOfYouTube()
                            reload()
                        }
                    } else {
                        Button(tr("Sign in")) { signingIn = true }
                    }
                } header: {
                    Text(verbatim: "YouTube")
                } footer: {
                    Text("Signed in, the YouTube tab shows your home feed, subscriptions, history and playlists.")
                }
                Section {
                    toggle("SponsorBlock", YouTubeSettingKeys.shared.SPONSOR_BLOCK, settings.sponsorBlock)
                    toggle("Watch history", YouTubeSettingKeys.shared.WATCH_HISTORY, settings.watchHistory)
                    toggle("Show Shorts", YouTubeSettingKeys.shared.SHOW_SHORTS, settings.showShorts)
                    toggle("Show live streams", YouTubeSettingKeys.shared.SHOW_LIVE, settings.showLive)
                    toggle("Hide watched videos", YouTubeSettingKeys.shared.HIDE_WATCHED, settings.hideWatched)
                    toggle("YouTube row on Home", YouTubeSettingKeys.shared.HOME_ROW, settings.homeRow)
                }
                Section {
                    Picker("Video quality", selection: Binding(get: { Int(settings.maxVideoHeight) }, set: { height in
                        store.kit.setYouTubeMaxVideoHeight(height: Int32(height))
                        reload()
                    })) {
                        ForEach(YouTubeVideoHeights.shared.options.map(\.intValue), id: \.self) { height in
                            Text(tr("Up to %@p", String(height))).tag(height)
                        }
                    }
                } footer: {
                    Text("The highest quality to play, when the video and this device have it")
                }
                Section {
                    toggle("Auto-play next video", YouTubeSettingKeys.shared.AUTOPLAY, settings.autoplay)
                } footer: {
                    Text(tr("When a video ends, play YouTube’s Up Next pick after a 10-second countdown"))
                }
                Section {
                    toggle("Community titles and thumbnails", YouTubeSettingKeys.shared.DEARROW, settings.deArrow)
                } footer: {
                    Text(tr("Show less clickbaity titles and thumbnails that DeArrow users have submitted, where there are any"))
                }
                Section {
                    toggle("Show dislike counts", YouTubeSettingKeys.shared.RETURN_DISLIKE, settings.returnDislike)
                } footer: {
                    Text(tr("Show like and dislike counts in the player, estimated by Return YouTube Dislike. It’s told which videos you play"))
                }
            }
        }
        .navigationTitle(Text(verbatim: "YouTube"))
        .onAppear { reload() }
        .sheet(isPresented: $signingIn, onDismiss: reload) {
            YouTubeSignInView()
        }
    }

    private func toggle(_ title: String, _ key: String, _ on: Bool) -> some View {
        // "SponsorBlock" is the service's name, the same in every language.
        Toggle(title == "SponsorBlock" ? title : tr(title), isOn: Binding(get: { on }, set: { value in
            store.kit.setYouTubeSetting(key: key, on: value)
            reload()
        }))
    }

    private func reload() {
        settings = store.kit.youTubeSettings()
        // The tab bar shows or hides YouTube with the sign-in.
        store.objectWillChange.send()
        guard settings?.signedIn == true else {
            channels = []
            return
        }
        Task { channels = (try? await store.kit.loadYouTubeChannels()) ?? [] }
    }
}

/// YouTube's device sign-in: a code to enter at youtube.com/activate, or a QR code that opens it,
/// polled until approved, as the Android TV's.
struct YouTubeSignInView: View {
    @EnvironmentObject private var store: AddonStore
    @Environment(\.dismiss) private var dismiss
    @State private var code: YouTubeSignInCode?
    @State private var message: String?
    @State private var attempt = 0
    @State private var running = true

    var body: some View {
        VStack(spacing: 40) {
            Text(tr("Connect %@", "YouTube")).font(.title.bold())
            if let code {
                HStack(spacing: 80) {
                    if let image = QRCode.image(for: code.verificationUrl) {
                        Image(uiImage: image)
                            .interpolation(.none)
                            .resizable()
                            .frame(width: 360, height: 360)
                            .padding(20)
                            .background(Color.white)
                            .clipShape(RoundedRectangle(cornerRadius: 16))
                    }
                    VStack(alignment: .leading, spacing: 24) {
                        Text(tr("Scan the code, or open %@ on your phone or computer and enter:",
                                code.verificationUrl.replacingOccurrences(of: "https://", with: "")))
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: 800, alignment: .leading)
                        Text(code.userCode)
                            .font(.system(size: 96, weight: .bold, design: .monospaced))
                            .tracking(12)
                        Text(tr("The code works for about %@ minutes.", String(max(1, Int(code.expiresInSeconds) / 60))))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            } else if running {
                ProgressView()
            }
            if let message {
                Text(tr(message)).foregroundStyle(.secondary).multilineTextAlignment(.center).frame(maxWidth: 1100)
            }
            HStack(spacing: 40) {
                if !running {
                    Button("Try again") { attempt += 1 }
                }
                Button("Cancel") {
                    store.kit.cancelYouTubeSignIn()
                    dismiss()
                }
            }
        }
        .padding(80)
        .task(id: attempt) { await signIn() }
    }

    private func signIn() async {
        running = true
        code = nil
        message = nil
        do {
            let started = try await store.kit.loadYouTubeSignInCode()
            code = started
            var interval = max(1, Int(started.intervalSeconds))
            while !Task.isCancelled {
                try await Task.sleep(for: .seconds(interval))
                let poll = try await store.kit.loadYouTubeSignInPoll()
                switch poll.state {
                case YouTubeSignInStates.shared.APPROVED:
                    dismiss()
                    return
                case YouTubeSignInStates.shared.PENDING:
                    if poll.intervalSeconds > 0 { interval = Int(poll.intervalSeconds) }
                case YouTubeSignInStates.shared.EXPIRED:
                    throw SignInStopped(message: "The code expired. Try again.")
                case YouTubeSignInStates.shared.DENIED:
                    throw SignInStopped(message: "The sign-in was turned down.")
                default:
                    // A network hiccup: keep waiting, as the Android TV does.
                    continue
                }
            }
        } catch is CancellationError {
            return
        } catch let stopped as SignInStopped {
            code = nil
            message = stopped.message
            running = false
        } catch {
            code = nil
            message = error.localizedDescription
            running = false
        }
    }

    private struct SignInStopped: Error {
        let message: String
    }
}
