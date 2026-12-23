import FetchShared
import SwiftUI
import UIKit

/// The app's state over the shared kit: the sign-in to a Fetch website, the profiles, the open
/// profile's addons and Continue Watching. Profiles, addons and watch progress are kept by the
/// kit in Application Support (one folder per profile); the sign-in in the Keychain.
@MainActor
final class AddonStore: ObservableObject {
    enum Phase: Equatable {
        /// Starting up: syncing with the website and loading addons.
        case loading
        /// First run: offer to sign in to a Fetch website.
        case welcome
        /// Pick a profile (or enter its PIN).
        case choosingProfile
        case ready
    }

    @Published private(set) var addons: [AddonSummary] = [] {
        didSet { disabledAddons = kit.disabledAddons() }
    }
    /// The profile's addons that are switched off: listed in Addons to switch back on.
    @Published private(set) var disabledAddons: [DisabledAddonSummary] = []
    @Published private(set) var phase: Phase = .loading
    /// The last install that failed, and why; shown until the next install.
    @Published var installError: String?
    /// Continue Watching, refreshed after playback and from the website every minute.
    @Published private(set) var continueWatching: [ProgressSummary] = [] {
        // The Top Shelf's row, in a build with the extension.
        didSet { TopShelfFeed.publish(continueWatching) }
    }
    /// Next Up episodes not aired yet, for Home's Upcoming row (only with the profile's Continue
    /// Watching order set to a separate row).
    @Published private(set) var upcoming: [ProgressSummary] = []
    /// How the profile lays Home and the title page out (synced from the website), read again
    /// with Continue Watching and after each sync.
    @Published private(set) var layout: LayoutSummary
    /// The profile's Experience mode is Essential: Settings shows fewer pages and rows, and changes
    /// none of them (docs/essential-mode.md). Read with [layout].
    @Published private(set) var isEssential = false
    /// Goes up when the profile's layout settings change: Home loads its rows again.
    @Published private(set) var layoutVersion = 0
    /// Goes up when Settings › Ambient Mode changes, so its idle wait starts again with the new settings.
    @Published private(set) var ambientVersion = 0
    /// The open profile's theme (Settings › Theme, kept on this Apple TV); nil until a profile opens.
    @Published private(set) var theme: ThemeLookSummary?
    private var layoutKey = ""
    /// The profile's TMDB settings, as [FetchKit.tmdbKey] gives them: Home's hero is read again when they change.
    @Published private(set) var tmdbKey = ""
    /// Bumped when the addons or Home layout change, so Home reloads its rows.
    @Published private(set) var addonsVersion = 0
    /// Bumped each time the app comes back to the foreground with a profile open: what the website
    /// doesn't version for the sync (the profile's collections) is read again then.
    @Published private(set) var resumeCount = 0
    /// The tab on screen. Settings and Addons hold the parent-PIN gate open while they show.
    @Published var tab: AppTab = .home {
        didSet { if tab != oldValue { tabChanged(from: oldValue) } }
    }
    /// Goes up when the parent-PIN gate opens or locks ([parentGateOpen]).
    @Published var gateVersion = 0
    /// A one-off action waiting for the parent PIN ([runGuarded]).
    @Published var gateRequest: ParentGateRequest?
    /// A title a Top Shelf item opened (fetchtv://), for Home to show once it's on screen.
    @Published var openRequest: Route?
    /// Goes up each time a screen asks for Home itself ([goHome]): Home's tab closes what it has open.
    @Published private(set) var homeRequests = 0

    /// Home's tab, with nothing open over Home: where a Simple profile goes back to from the
    /// player, as on the Android TV.
    func goHome() {
        tab = .home
        homeRequests += 1
    }
    @Published private(set) var profiles: [ProfileSummary] = []
    @Published private(set) var currentSlot: Int32 = 1
    @Published private(set) var isPaired = false
    /// The last sync with the website failed; Settings shows why.
    @Published private(set) var syncError: String?
    /// The main profile, when the open profile reads its addons and its PIN is needed for them to
    /// sync with the website (#1547); the list kept here is used meanwhile.
    @Published private(set) var addonsPinProfile: ProfileSummary?
    /// The website signed this Apple TV out; shown once.
    @Published var signedOutNotice = false
    /// The open profile is connected to Trakt.
    @Published private(set) var traktConnected = false
    /// The Trakt account's name, when Trakt said it.
    @Published private(set) var traktUser: String?
    /// The open profile is connected to Simkl.
    @Published private(set) var simklConnected = false
    /// The Simkl account's name, when Simkl said it.
    @Published private(set) var simklUser: String?
    /// The open profile is connected to an MDBList account (its watchlist and lists).
    @Published private(set) var mdbListConnected = false
    /// The MDBList account's name.
    @Published private(set) var mdbListUser: String?
    /// The open profile is connected to AniList (a scrobble target).
    @Published private(set) var aniListConnected = false
    /// The AniList account's name.
    @Published private(set) var aniListUser: String?
    /// The open profile is connected to MyAnimeList (a scrobble target).
    @Published private(set) var malConnected = false
    /// The MyAnimeList account's name.
    @Published private(set) var malUser: String?
    /// The open profile's Jellyfin, Emby and Plex servers.
    @Published private(set) var mediaServers: [MediaServerSummary] = []
    /// Bumped when a server, or which of its libraries are picked, changes, so Home reloads its rows.
    @Published private(set) var mediaServersVersion = 0
    /// Goes up when a filter row is saved or deleted, so Home loads its rows again.
    @Published private(set) var filterRowsVersion = 0
    /// Why the last change to a server couldn't be saved (the Keychain refused it), shown in Settings.
    @Published var mediaServerError: String?

    let kit: FetchKit
    private let defaults = UserDefaults.standard
    private let legacyAddonsKey = "installedAddonManifests"
    private let welcomedKey = "welcomed"
    private var pollTask: Task<Void, Never>?
    /// Bumped each time a profile opens or the picker shows: work started for an earlier one
    /// publishes nothing.
    private var openCount = 0

    init() {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
        let made = FetchKit(
            storageDirectory: support?.appendingPathComponent("Fetch").path ?? NSTemporaryDirectory(),
            secrets: Keychain(),
            deviceName: UIDevice.current.name,
            traktClientId: Self.buildSetting("FetchTraktClientId"),
            traktClientSecret: Self.buildSetting("FetchTraktClientSecret"),
            simklClientId: Self.buildSetting("FetchSimklClientId"),
            mdbListClientId: Self.buildSetting("FetchMdbListClientId"),
            aniListClientId: Self.buildSetting("FetchAniListClientId"),
            malClientId: Self.buildSetting("FetchMalClientId"),
            malRedirectUri: Self.buildSetting("FetchMalRedirectUri"),
            appVersion: Self.appVersion
        )
        // The calendar of a profile without the Fetch website asks TMDB with this build's key.
        made.buildTmdbKey = Self.buildSetting("FetchTmdbApiKey")
        kit = made
        _layout = Published(initialValue: made.layoutSettings())
        _isEssential = Published(initialValue: made.isEssential())
        // Earlier builds kept the addon links here; the kit keeps them per profile now.
        if let links = defaults.stringArray(forKey: legacyAddonsKey) {
            // The old links go only once the kit has them on disk; until then they're tried again.
            if kit.adoptAddonLinks(links: links) {
                defaults.removeObject(forKey: legacyAddonsKey)
            }
            defaults.set(true, forKey: welcomedKey)
        }
        refreshAccount()
    }

    var currentProfile: ProfileSummary? { profiles.first { $0.slot == currentSlot } }

    var serverAddress: String? { kit.serverAddress }
    var pairedDeviceName: String? { kit.pairedDeviceName }

    /// A value the build put in Info.plist (project.yml), or "" when it had none.
    private static func buildSetting(_ key: String) -> String {
        let value = (Bundle.main.object(forInfoDictionaryKey: key) as? String ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        // An unset variable XcodeGen left as written.
        return value.hasPrefix("$") ? "" : value
    }

    static var appVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "FetchVersionName") as? String
            ?? Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
            ?? "tvOS"
    }

    // MARK: - Start-up

    /// At launch: the welcome screen on a first run; otherwise sync with the website, then the
    /// profile picker when there is a choice (or a PIN) to make, else straight to Home.
    func start() async {
        if !kit.isPaired && !defaults.bool(forKey: welcomedKey) {
            phase = .welcome
            return
        }
        phase = .loading
        await syncAccount()
        if signedOutNotice || profiles.count > 1 || !kit.canOpenProfile(slot: currentSlot) {
            phase = .choosingProfile
        } else {
            await open(slot: currentSlot)
        }
    }

    /// The welcome screen's "Not now": the app on its own, without a website.
    func skipWelcome() async {
        defaults.set(true, forKey: welcomedKey)
        await start()
    }

    /// Paired from the welcome screen or Settings: take the website's profiles and choose one.
    func didPair() async {
        defaults.set(true, forKey: welcomedKey)
        phase = .loading
        await syncAccount()
        if profiles.count == 1 && kit.canOpenProfile(slot: profiles[0].slot) {
            await open(slot: profiles[0].slot)
        } else {
            phase = .choosingProfile
        }
    }

    // MARK: - Profiles

    func canOpen(_ profile: ProfileSummary) -> Bool { kit.canOpenProfile(slot: profile.slot) }

    /// The open profile is a Simple profile (see `FetchKit.isSimpleProfile`).
    var isSimple: Bool { currentProfile?.isSimple == true }

    /// Turns Simple on or off for [profile], on this Apple TV only; false when it couldn't be saved.
    func setSimple(_ profile: ProfileSummary, _ simple: Bool) -> Bool {
        let saved = kit.setSimple(slot: profile.slot, simple: simple)
        refreshAccount()
        return saved
    }

    /// Opens [slot] (its PIN already entered when it has one): its addons, Home and Continue Watching.
    func open(slot: Int32) async {
        pollTask?.cancel()
        openCount += 1
        let opening = openCount
        guard kit.openProfile(slot: slot) else {
            phase = .choosingProfile
            return
        }
        // Nothing of the last profile shows while this one loads, and it opens on Home.
        tab = .home
        addons = []
        continueWatching = []
        upcoming = []
        phase = .loading
        refreshAccount()
        refreshProgress()
        if kit.isPaired {
            // The open profile's addons and layout, now that it is the one in use. Offline it
            // opens with what is kept here; gone or locked on the website, back to the picker.
            do {
                let result = try await kit.syncWithWebsite(appVersion: Self.appVersion)
                guard opening == openCount else { return }
                syncError = result.error
                // The website may have added or renamed profiles: Settings shows them.
                refreshAccount()
                if result.profileGone {
                    phase = .choosingProfile
                    return
                }
            } catch is CancellationError {
                return
            } catch {
                guard opening == openCount else { return }
                syncError = error.localizedDescription
            }
        }
        let loaded: [AddonSummary]
        do {
            loaded = try await kit.loadAddons()
        } catch {
            loaded = []
        }
        // Another profile was opened meanwhile: its own open finishes the job.
        guard opening == openCount, kit.currentSlot == slot else { return }
        addons = loaded
        theme = kit.currentThemeLook()
        phase = .ready
        addonsVersion += 1
        await refreshWatchState(force: true)
        startPolling()
    }

    func switchProfile() {
        pollTask?.cancel()
        openCount += 1
        refreshAccount()
        phase = .choosingProfile
    }

    func signOut() {
        kit.signOut()
        refreshAccount()
    }

    func dismissSignedOutNotice() {
        kit.dismissSignedOutNotice()
        signedOutNotice = false
    }

    // MARK: - Sync

    /// Profiles, then the open profile's addons, Home layout and settings, from the website.
    func syncAccount() async {
        guard kit.isPaired else {
            refreshAccount()
            return
        }
        let opened = openCount
        do {
            let result = try await kit.syncWithWebsite(appVersion: Self.appVersion)
            // Set when the sync stopped after the addon list changed: the list below still loads.
            syncError = result.error
            refreshAccount()
            // The picker showed, or another profile opened, while it ran: it was about that one.
            guard opened == openCount else { return }
            if result.profileGone && phase == .ready {
                switchProfile()
                return
            }
            if result.addonsChanged && phase == .ready {
                let loaded = try? await kit.loadAddons()
                guard opened == openCount, phase == .ready else { return }
                addons = loaded ?? addons
            }
            if (result.addonsChanged || result.homeChanged) && phase == .ready {
                addonsVersion += 1
            }
            // Live TV may have been turned on or off on another device.
            if phase == .ready, liveTvEnabled != kit.liveTvEnabled() {
                liveTvEnabled = kit.liveTvEnabled()
                findLiveTvServers()
            }
            // The profile's layout settings may have changed with it (Continue Watching's order too).
            if phase == .ready { refreshProgress() }
        } catch is CancellationError {
            return
        } catch {
            syncError = error.localizedDescription
            refreshAccount()
        }
    }

    /// The website's watch state into Continue Watching (at most once a minute unless [force]).
    func refreshWatchState(force: Bool) async {
        let changed = (try? await kit.refreshWatchState(force: force)) == true
        // Upcoming episodes go by today's date, so a new day moves those that aired today.
        let today = Calendar.current.startOfDay(for: Date())
        if changed || today != progressDay {
            refreshProgress()
        }
        // Trakt or Simkl may have signed the profile out meanwhile.
        refreshTrackers()
    }

    /// Every minute while the app is open: watch state from the website (and Trakt and Simkl,
    /// every five minutes), as on TV.
    private func startPolling() {
        pollTask?.cancel()
        guard kit.isPaired || anyTrackerConnected else { return }
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 60 * 1_000_000_000)
                guard !Task.isCancelled else { return }
                await self?.refreshWatchState(force: false)
            }
        }
    }

    /// Back in the foreground: the website may have changed meanwhile.
    func resumed() async {
        // Leaving the app ends a parent's unlock on a restricted profile, as on the Android TV.
        kit.lockParentGate()
        parentGateChanged()
        guard phase == .ready, kit.isPaired || anyTrackerConnected else { return }
        if kit.isPaired {
            await syncAccount()
            // The sync may have sent the profile back to the picker.
            guard phase == .ready else { return }
        }
        await refreshWatchState(force: true)
        startPolling()
        resumeCount += 1
    }

    private func refreshAccount() {
        isPaired = kit.isPaired
        profiles = kit.profiles()
        if currentSlot != kit.currentSlot {
            // The channels another profile watched aren't this one's last channel.
            liveCurrent = nil
            livePrevious = nil
            liveLineup = []
        }
        currentSlot = kit.currentSlot
        addonsPinProfile = kit.addonsPinProfile()
        if kit.wasSignedOutByWebsite { signedOutNotice = true }
        refreshTrackers()
    }

    // MARK: - Trakt, Simkl, MDBList, AniList and MyAnimeList

    /// A tracker whose watch state Continue Watching reads (AniList and MyAnimeList only hear plays).
    private var anyTrackerConnected: Bool { traktConnected || simklConnected || mdbListConnected }

    /// This build was made with the tracker's client id.
    func isAvailable(_ tracker: Tracker) -> Bool {
        switch tracker {
        case .trakt: kit.traktAvailable
        case .simkl: kit.simklAvailable
        case .mdblist: kit.mdbListAvailable
        case .anilist: kit.aniListAvailable
        case .mal: kit.malAvailable
        }
    }

    func isConnected(_ tracker: Tracker) -> Bool {
        switch tracker {
        case .trakt: traktConnected
        case .simkl: simklConnected
        case .mdblist: mdbListConnected
        case .anilist: aniListConnected
        case .mal: malConnected
        }
    }

    /// The account's name, when the tracker said it.
    func userName(_ tracker: Tracker) -> String? {
        switch tracker {
        case .trakt: traktUser
        case .simkl: simklUser
        case .mdblist: mdbListUser
        case .anilist: aniListUser
        case .mal: malUser
        }
    }

    private func refreshTrackers() {
        let trakt = kit.traktAccount()
        traktConnected = trakt != nil
        traktUser = trakt?.userName
        let simkl = kit.simklAccount()
        simklConnected = simkl != nil
        simklUser = simkl?.userName
        let mdbList = kit.mdbListAccount()
        mdbListConnected = mdbList != nil
        mdbListUser = mdbList?.userName
        let aniList = kit.aniListAccount()
        aniListConnected = aniList != nil
        aniListUser = aniList?.userName
        let mal = kit.malAccount()
        malConnected = mal != nil
        malUser = mal?.userName
        refreshMediaServers()
        liveTvEnabled = kit.liveTvEnabled()
    }

    // MARK: - Live TV

    /// The open profile turned the Live TV tab on (Settings › Live TV).
    @Published private(set) var liveTvEnabled = false

    /// The guide's channels as they were listed when one was played, for changing channel in the player.
    var liveLineup: [LiveChannelSummary] = []

    /// The profile Live TV last opened for: "Start on the last channel" plays it once for each.
    var liveTvOpenedSlot: Int32?

    /// A channel that played, with the channels it was one of.
    struct LiveTuned {
        let slot: Int32
        let channel: LiveChannelSummary
        let lineup: [LiveChannelSummary]
    }

    /// The channel watched last, and the one before it, for Last channel; kept until the app closes.
    @Published private var liveCurrent: LiveTuned?
    private var livePrevious: LiveTuned?

    /// The channel [videoId] of the lineup started playing.
    func liveStarted(videoId: String) {
        guard let channel = liveChannel(videoId: videoId) else { return }
        if let liveCurrent, liveCurrent.channel.key != channel.key { livePrevious = liveCurrent }
        liveCurrent = LiveTuned(slot: currentSlot, channel: channel, lineup: liveLineup)
        kit.liveChannelStarted(channelKey: channel.key)
    }

    /// The last channel this profile watched other than [videoId], the one playing (nil in the guide).
    func lastLiveChannel(besides videoId: String?) -> LiveTuned? {
        [liveCurrent, livePrevious].compactMap { $0 }.first { $0.slot == currentSlot && $0.channel.videoId != videoId }
    }

    /// The channel [videoId] is in the lineup, or as it last played.
    func liveChannel(videoId: String) -> LiveChannelSummary? {
        liveLineup.first { $0.videoId == videoId } ?? [liveCurrent, livePrevious].compactMap { $0?.channel }.first { $0.videoId == videoId }
    }

    /// Moves on when a media server turns out to have Live TV channels, or no longer has them.
    @Published private(set) var liveTvServersVersion = 0

    /// The tab shows once it is on and an addon or a media server has live channels, as on the Android TV.
    var showsLiveTv: Bool {
        _ = addonsVersion
        _ = liveTvServersVersion
        return liveTvEnabled && !kit.liveTvSources().isEmpty
    }

    /// Saved quietly: a choice that couldn't be written stays as it was.
    func setLiveTvEnabled(_ on: Bool) {
        if kit.setLiveTvEnabled(on: on) {
            liveTvEnabled = on
            findLiveTvServers()
        }
    }

    /// The one-time offer to turn Live TV on was answered.
    func answerLiveTvOffer(turnOn: Bool) {
        guard kit.answerLiveTvOffer(turnOn: turnOn), turnOn else { return }
        liveTvEnabled = kit.liveTvEnabled()
        findLiveTvServers()
    }

    /// Opens a reminder's channel on Home, as its prompt asks for.
    func watchReminder(_ reminder: LiveReminderSummary) {
        guard let channel = kit.answerLiveTvReminder(key: reminder.key, watch: true),
              let meta = kit.liveChannelPage(channelKey: channel.key) else { return }
        // Channel Up and Down go on through the guide's channels when this one is among them.
        if !liveLineup.contains(where: { $0.key == channel.key }) { liveLineup = [channel] }
        tab = .home
        openRequest = .sources(meta, videoId: channel.videoId, title: channel.name)
    }

    /// Asks the profile's media servers for Live TV channels while the tab is on; quiet on failure.
    func findLiveTvServers() {
        guard kit.liveTvEnabled() else { return }
        Task {
            if (try? await kit.findLiveTvServers()) == true {
                liveTvServersVersion += 1
            }
        }
    }

    // MARK: - Media servers

    /// Reads the open profile's servers again; Home reloads their rows.
    func refreshMediaServers() {
        mediaServers = kit.mediaServers()
        mediaServersVersion += 1
        findLiveTvServers()
    }

    /// Bumped when the collections editor saves: Home reads the profile's collections again.
    @Published private(set) var collectionsVersion = 0

    func collectionsChanged() {
        collectionsVersion += 1
    }

    /// A row was shown or hidden in Settings › Home rows: Home loads its rows and collections again.
    func homeRowsChanged() {
        addonsVersion += 1
    }

    func filterRowsChanged() {
        filterRowsVersion += 1
    }

    func removeMediaServer(_ server: MediaServerSummary) {
        mediaServerError = kit.removeMediaServer(id: server.id)
        refreshMediaServers()
    }

    func setMediaServer(_ server: MediaServerSummary, enabled: Bool) {
        mediaServerError = kit.setMediaServerEnabled(id: server.id, on: enabled)
        refreshMediaServers()
    }

    func setLibrary(_ library: MediaServerLibrary, of server: MediaServerSummary, picked: Bool) {
        mediaServerError = kit.setMediaServerLibrary(id: server.id, libraryId: library.id, on: picked)
        refreshMediaServers()
    }

    /// The open profile just connected a tracker: its Continue Watching and watched marks come in now.
    func didConnect(_ tracker: Tracker) async {
        refreshTrackers()
        await refreshWatchState(force: true)
        startPolling()
    }

    /// An AniList or MyAnimeList import added watched marks.
    func didImport() {
        refreshProgress()
    }

    func signOut(of tracker: Tracker) {
        switch tracker {
        case .trakt: kit.signOutOfTrakt()
        case .simkl: kit.signOutOfSimkl()
        case .mdblist: kit.signOutOfMdbList()
        case .anilist: kit.signOutOfAniList()
        case .mal: kit.signOutOfMal()
        }
        refreshTrackers()
        refreshProgress()
        startPolling()
    }

    // MARK: - Addons

    /// How one install went, for a caller that must not read [installError] after another install.
    enum InstallOutcome {
        case installed(AddonSummary)
        case failed(String)
        case cancelled
    }

    @discardableResult
    func install(_ link: String) async -> InstallOutcome {
        installError = nil
        let trimmed = link.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .cancelled }
        do {
            let addon = try await kit.installAddon(link: trimmed)
            addons.removeAll { $0.id == addon.id }
            addons.append(addon)
            addonsVersion += 1
            await syncAccount()
            return .installed(addon)
        } catch is CancellationError {
            return .cancelled
        } catch {
            let message = error.localizedDescription
            installError = message
            return .failed(message)
        }
    }

    /// Puts the addon [link] loads in place of [addonId]: a configured addon's new link, sent
    /// back from the phone, as the Android TV's Configure does.
    func replace(_ addonId: String, with link: String) async -> InstallOutcome {
        installError = nil
        let trimmed = link.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return .cancelled }
        do {
            let addon = try await bridgeReplace(addonId, trimmed)
            if let index = addons.firstIndex(where: { $0.id == addonId }) {
                addons[index] = addon
                addons = addons.enumerated().filter { $0.offset == index || $0.element.id != addon.id }.map(\.element)
            } else {
                addons.removeAll { $0.id == addon.id }
                addons.append(addon)
            }
            addonsVersion += 1
            await syncAccount()
            return .installed(addon)
        } catch is CancellationError {
            return .cancelled
        } catch {
            return .failed(error.localizedDescription)
        }
    }

    private func bridgeReplace(_ addonId: String, _ link: String) async throws -> AddonSummary {
        try await kit.bridge { completion in self.kit.replaceAddon(addonId: addonId, link: link, completion: completion) }
    }

    func remove(_ addon: AddonSummary) {
        kit.uninstall(addonId: addon.id)
        addons.removeAll { $0.id == addon.id }
        addonsVersion += 1
        Task { await syncAccount() }
    }

    /// A backup restored from the phone changed the open profile: its addons go up to the
    /// website (when signed in), then its addons, Home and Continue Watching load again.
    func restoredBackup() async {
        if kit.isPaired { await syncAccount() }
        guard phase == .ready else { return }
        if let loaded = try? await kit.loadAddons() { addons = loaded }
        addonsVersion += 1
        refreshProgress()
    }

    /// Switches [addon] off for this profile, as the Android TV's addon switch: it stays in the
    /// list (and on the website's), but isn't asked for catalogs, details or sources.
    func disable(_ addon: AddonSummary) {
        kit.disableAddon(addonId: addon.id)
        addons.removeAll { $0.id == addon.id }
        addonsVersion += 1
        Task { await syncAccount() }
    }

    /// As [disable], from Addon health, where an addon that didn't load can be switched off too.
    func disable(manifestUrl: String) {
        if let id = kit.disableAddonAt(manifestUrl: manifestUrl) { addons.removeAll { $0.id == id } }
        disabledAddons = kit.disabledAddons()
        addonsVersion += 1
        Task { await syncAccount() }
    }

    /// Switches a switched-off addon back on and loads it.
    func enable(_ addon: DisabledAddonSummary) async {
        kit.enableAddon(manifestUrl: addon.manifestUrl)
        disabledAddons = kit.disabledAddons()
        if let loaded = try? await kit.loadAddons() { addons = loaded }
        addonsVersion += 1
        await syncAccount()
    }

    /// Moves [addon] one place up (-1) or down (+1). The order is the one detail pages and
    /// sources ask addons in, and Home's row order.
    func move(_ addon: AddonSummary, by offset: Int) {
        guard let from = addons.firstIndex(where: { $0.id == addon.id }) else { return }
        let to = from + offset
        guard addons.indices.contains(to) else { return }
        addons.swapAt(from, to)
        kit.reorder(addonIds: addons.map(\.id))
        addonsVersion += 1
        Task { await syncAccount() }
    }

    // MARK: - Watch progress

    /// The day Continue Watching and Upcoming were last read for.
    private var progressDay = Calendar.current.startOfDay(for: Date())

    func refreshProgress() {
        progressDay = Calendar.current.startOfDay(for: Date())
        layout = kit.layoutSettings()
        isEssential = kit.isEssential()
        let key = kit.layoutKey()
        if key != layoutKey {
            if !layoutKey.isEmpty { layoutVersion += 1 }
            layoutKey = key
        }
        let tmdb = kit.tmdbKey()
        if tmdb != tmdbKey { tmdbKey = tmdb }
        continueWatching = kit.continueWatching()
        upcoming = kit.upcomingEpisodes()
        enrichWatching()
    }

    /// The lookup of TMDB's art for Continue Watching, while one runs.
    private var enrichingWatching: Task<Void, Never>?
    /// Asked for again while one ran (another profile's cards, say): looked up once it ends.
    private var enrichWatchingAgain = false

    /// TMDB's art and episode titles on Continue Watching, when the profile uses them: shown once
    /// they come (cards already looked up come at once from the kit).
    private func enrichWatching() {
        guard !continueWatching.isEmpty || !upcoming.isEmpty else { return }
        guard enrichingWatching == nil else {
            enrichWatchingAgain = true
            return
        }
        enrichingWatching = Task { [weak self] in
            guard let self else { return }
            let changed = (try? await kit.enrichWatching()) ?? false
            enrichingWatching = nil
            if changed {
                continueWatching = kit.continueWatching()
                upcoming = kit.upcomingEpisodes()
            }
            if enrichWatchingAgain {
                enrichWatchingAgain = false
                enrichWatching()
            }
        }
    }

    /// Removing a shuffling show's card couldn't be saved, so it stays; Home says so.
    @Published var hideFailed = false

    func hide(_ item: ProgressSummary) {
        if !kit.hideFromContinueWatching(contentId: item.contentId) {
            hideFailed = true
        }
        refreshProgress()
    }

    // MARK: - Not interested and Hide watched

    /// Bumped when the profile's hidden titles change: rows filtered by them show it at once (the
    /// kit has the change before the website does).
    @Published private(set) var hiddenVersion = 0

    func notInterested(_ meta: MetaSummary) {
        kit.notInterested(meta: meta) { [weak self] _, _ in self?.hiddenSaved() }
        hiddenVersion += 1
    }

    func restore(_ title: HiddenTitleSummary) {
        kit.restoreHiddenTitle(title: title) { [weak self] _, _ in self?.hiddenSaved() }
        hiddenVersion += 1
    }

    func setHideWatched(_ hide: Bool) {
        kit.setHideWatched(hide: hide) { [weak self] _, _ in self?.hiddenSaved() }
        hiddenVersion += 1
    }

    /// A save finished: the kit now holds what the website kept (another TV's restore merged
    /// in, or the edit undone if it failed), so the rows show that.
    nonisolated private func hiddenSaved() {
        Task { @MainActor [weak self] in self?.hiddenVersion += 1 }
    }
    // MARK: - Play queue

    /// Bumped when the profile's play queue changes here, so the player's Queue reads it again.
    @Published private(set) var queueVersion = 0

    /// The profile's play queue, as the Android TV keeps it (synced through the website).
    var queue: [QueueSummary] {
        _ = queueVersion
        return kit.queue()
    }

    /// Adding to the queue from Home didn't save; Home says so.
    @Published var queueSaveFailed = false

    func addToQueue(_ item: ProgressSummary) {
        kit.addToQueue(item: item) { [weak self] saved, _ in
            let ok = saved?.boolValue == true
            self?.queueSaved { [weak self] in if !ok { self?.queueSaveFailed = true } }
        }
    }

    /// A video started: out of the queue. [then] runs once the change is in.
    func queueStarted(videoId: String, then: @escaping @MainActor () -> Void = {}) {
        kit.queueStarted(videoId: videoId) { [weak self] _, _ in self?.queueSaved(then) }
    }

    /// The episode autoplay plays next leads the queue. [then] runs once the change is in.
    func seedQueue(meta: MetaDetail, next: EpisodeSummary, then: @escaping @MainActor () -> Void = {}) {
        kit.seedQueue(contentId: meta.id, contentType: meta.type, name: meta.name, poster: meta.poster, backdrop: meta.background, next: next) { [weak self] _, _ in
            self?.queueSaved(then)
        }
    }

    nonisolated private func queueSaved(_ then: @escaping @MainActor () -> Void = {}) {
        Task { @MainActor [weak self] in
            self?.queueVersion += 1
            then()
        }
    }
}

extension AddonStore {
    /// Settings › Ambient Mode changed.
    func ambientChanged() {
        ambientVersion += 1
    }

    /// Settings › Theme changed: the app takes the profile's new colours.
    func themeChanged() {
        theme = kit.currentThemeLook()
    }
}
