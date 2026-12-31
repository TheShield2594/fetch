import Foundation
import FetchShared

/// What went wrong in a FetchKit call: its message, ready to show.
/// A FetchKit call's error, in the Apple TV's language where tvos/strings or the Android TV
/// translate the kit's English.
struct FetchError: LocalizedError {
    let message: String
    var errorDescription: String? { tr(message) }
}

/// `async` versions of FetchKit's callbacks. Cancelling the Swift task cancels the Kotlin call.
@MainActor
extension FetchKit {
    func installAddon(link: String) async throws -> AddonSummary {
        try await bridge { completion in self.install(link: link, completion: completion) }
    }

    func loadCatalog(_ catalog: CatalogSummary, skip: Int, genre: String? = nil) async throws -> CatalogPage {
        try await bridge { completion in self.catalog(catalog: catalog, skip: Int32(skip), genre: genre, completion: completion) }
    }

    func loadShufflePick(type: String, id: String, includeWatched: Bool, again: Bool) async throws -> ShufflePick {
        try await bridge { completion in
            self.shufflePick(type: type, id: id, includeWatched: includeWatched, again: again, completion: completion)
        }
    }

    /// The phone's backup request (`{"addons": true, "pins": {...}}`) as the backup file.
    func saveBackup(request: String) async throws -> BackupFile {
        try await bridge { completion in self.exportBackup(request: request, completion: completion) }
    }

    /// Restores a backup file's text; fails with the message to show when it isn't one.
    func loadBackup(text: String) async throws -> BackupRestoreSummary {
        try await bridge { completion in self.restoreBackup(text: text, completion: completion) }
    }

    func loadHome() async throws -> [CatalogRow] {
        try await bridge { completion in self.home(completion: completion) }
    }

    func loadPostPlay(contentId: String) async throws -> [PostPlaySummary] {
        try await bridge { completion in self.postPlay(contentId: contentId, completion: completion) }
    }

    func loadBecauseYouWatched() async throws -> [SuggestionRow] {
        try await bridge { completion in self.becauseYouWatched(completion: completion) }
    }

    func loadDiscoverSetup(type: String) async throws -> DiscoverSetup {
        try await bridge { completion in self.discoverSetup(type: type, completion: completion) }
    }

    func loadDiscover(_ query: DiscoverQuery, after cursor: DiscoverCursor?) async throws -> DiscoverPage {
        try await bridge { completion in self.discover(query: query, cursor: cursor, completion: completion) }
    }

    func loadDiscoverTrending(type: String, hideWatched: Bool) async throws -> [MetaSummary] {
        try await bridge { completion in self.discoverTrending(type: type, hideWatched: hideWatched, completion: completion) }
    }

    func loadStats() async throws -> StatsSummary {
        try await bridge { completion in self.stats(completion: completion) }
    }

    func loadYearInReview(_ year: Int) async throws -> YearReviewSummary {
        try await bridge { completion in self.yearInReview(year: Int32(year), completion: completion) }
    }

    func searchCatalogs(_ query: String) async throws -> [CatalogRow] {
        try await bridge { completion in self.search(query: query, completion: completion) }
    }

    /// Every searchable catalog's answers to [query], for `arrangeSearch` to merge.
    func loadSearchResults(_ query: String) async throws -> SearchResultsSummary {
        try await bridge { completion in self.searchResults(query: query, completion: completion) }
    }

    /// People TMDB finds as [query], for Search's People row (none without TMDB).
    func loadSearchPeople(_ query: String) async throws -> [PersonHitSummary] {
        try await bridge { completion in self.searchPeople(query: query, completion: completion) }
    }

    /// Titles to complete [query] with, best match first.
    func loadSearchSuggestions(_ query: String) async throws -> [String] {
        try await bridge { completion in self.searchSuggestions(query: query, completion: completion) }
    }

    func loadMeta(type: String, id: String) async throws -> MetaDetail {
        try await bridge { completion in self.meta(type: type, id: id, completion: completion) }
    }

    // MARK: Synced settings pages

    /// Turns a synced setting on or off on the website; false when it wasn't saved.
    func setSynced(feature: String, key: String, on: Bool) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.setSyncedToggle(feature: feature, key: key, on: on, completion: completion)
        }
        return saved.boolValue
    }

    /// Switches the profile between Essential and Advanced; false when it wasn't saved.
    func saveEssential(_ essential: Bool) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.setEssential(essential: essential, completion: completion)
        }
        return saved.boolValue
    }

    /// Picks a synced setting's choice on the website; false when it wasn't saved.
    func setSynced(feature: String, key: String, choice: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.setSyncedChoice(feature: feature, key: key, value: choice, completion: completion)
        }
        return saved.boolValue
    }

    /// Sets a Best match rule; false when it wasn't saved.
    func saveRankingRule(id: String, values: [String]) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.setRankingRule(id: id, values: values, completion: completion)
        }
        return saved.boolValue
    }

    // MARK: Badge packs

    /// Adds the badge pack at [url] and uses it; throws why it couldn't, false when it wasn't saved.
    func addPack(_ url: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.addBadgePack(url: url, completion: completion) }
        return saved.boolValue
    }

    /// Makes the pack at [url] the one in use.
    func usePack(_ url: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.useBadgePack(url: url, completion: completion) }
        return saved.boolValue
    }

    /// Reads the pack at [url] again.
    func updatePack(_ url: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.updateBadgePack(url: url, completion: completion) }
        return saved.boolValue
    }

    /// Removes the pack at [url].
    func removePack(_ url: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.removeBadgePack(url: url, completion: completion) }
        return saved.boolValue
    }

    // MARK: Collections editor

    func loadEditableCollections() async throws -> [EditableCollection] {
        try await bridge { completion in self.editableCollections(completion: completion) }
    }

    /// Runs one collections edit; the editor's list once the website has it.
    func editCollections(_ start: (@escaping ([EditableCollection]?, String?) -> Void) -> FetchRequest) async throws -> [EditableCollection] {
        try await bridge(start)
    }

    func searchTmdbSources(kind: String, query: String) async throws -> [TmdbSourceHit] {
        try await bridge { completion in self.searchTmdbSources(kind: kind, query: query, completion: completion) }
    }

    /// Home's hero details: with TMDB's when the profile uses TMDB on Home.
    func loadHomeMeta(type: String, id: String) async throws -> MetaDetail {
        try await bridge { completion in self.homeMeta(type: type, id: id, completion: completion) }
    }

    /// The TMDB movie collection of a title page opened through `loadMeta`; no titles when it has none.
    func loadTitleCollection(id: String) async throws -> TitleCollectionSummary {
        try await bridge { completion in self.titleCollection(id: id, completion: completion) }
    }

    /// Looks up TMDB's art for Continue Watching; true when there is new art to show.
    func enrichWatching() async throws -> Bool {
        let changed: KotlinBoolean = try await bridge { completion in self.enrichContinueWatching(completion: completion) }
        return changed.boolValue
    }

    func loadAddons() async throws -> [AddonSummary] {
        try await bridge { completion in self.loadAddons(completion: completion) }
    }

    func pairThroughHub(onCode: @escaping (PairingCode) -> Void) async throws -> PairingResult {
        try await bridge { completion in self.pairViaHub(onCode: onCode, completion: completion) }
    }

    func pair(address: String, onCode: @escaping (PairingCode) -> Void) async throws -> PairingResult {
        try await bridge { completion in self.pairWithAddress(address: address, onCode: onCode, completion: completion) }
    }

    /// Connects the open profile to Trakt: [onCode] gets the code to enter at trakt.tv/activate.
    func connectTrakt(onCode: @escaping (TrackerCode) -> Void) async throws -> TrackerAccountSummary {
        try await bridge { completion in self.signInToTrakt(onCode: onCode, completion: completion) }
    }

    /// Connects the open profile to Simkl: [onCode] gets the PIN to enter at simkl.com/pin.
    func connectSimkl(onCode: @escaping (TrackerCode) -> Void) async throws -> TrackerAccountSummary {
        try await bridge { completion in self.signInToSimkl(onCode: onCode, completion: completion) }
    }

    /// Connects the open profile to MDBList: [onCode] gets the code to enter at mdblist.com.
    func connectMdbList(onCode: @escaping (TrackerCode) -> Void) async throws -> TrackerAccountSummary {
        try await bridge { completion in self.signInToMdbList(onCode: onCode, completion: completion) }
    }

    /// Connects the open profile to AniList with the token AniList showed after signing in.
    func connectAniList(token: String) async throws -> TrackerAccountSummary {
        try await bridge { completion in self.connectAniList(token: token, completion: completion) }
    }

    /// Connects the open profile to MyAnimeList with the code its sign-in page showed.
    func connectMal(code: String) async throws -> TrackerAccountSummary {
        try await bridge { completion in self.connectMal(code: code, completion: completion) }
    }

    /// Takes the open profile's AniList lists in as watched marks on this Apple TV.
    func importAniList() async throws -> AnimeImportSummary {
        try await bridge { completion in self.importAniList(completion: completion) }
    }

    /// Takes the open profile's MyAnimeList list in as watched marks on this Apple TV.
    func importMal() async throws -> AnimeImportSummary {
        try await bridge { completion in self.importMal(completion: completion) }
    }

    /// Copies [source]'s watch history into the open profile's source of truth (`importChoices()`).
    func importHistory(from source: String) async throws -> ImportSummary {
        try await bridge { completion in self.importHistory(source: source, completion: completion) }
    }

    /// The lines of an addon's subtitle file, for the player's Sync Line.
    func subtitleLines(url: String) async throws -> [SubtitleLineSummary] {
        try await bridge { completion in self.subtitleLines(url: url, completion: completion) }
    }

    /// Auto Sync for the addon subtitle at `url`, against a text track inside the video.
    func autoSync(url: String, offered: [AddonSubtitleSummary], thorough: Bool, toleranceMs: Int) async throws -> AutoSyncSession {
        try await bridge { completion in
            self.autoSync(url: url, offered: offered, thorough: thorough, toleranceMs: Int32(toleranceMs), completion: completion)
        }
    }

    /// A Stremio link code for `importFromStremio(code:)`, and the page a phone approves it on.
    func stremioLinkCode() async throws -> StremioCodeSummary {
        try await bridge { completion in self.stremioLinkCode(completion: completion) }
    }

    /// Waits for the Stremio link code to be approved, imports the account's library, then signs it out.
    func importFromStremio(code: String) async throws -> ImportSummary {
        try await bridge { completion in self.importFromStremio(code: code, completion: completion) }
    }

    /// The skip segments and Up Next timing for one playback (see `PlayerExtrasModel`).
    func playbackExtras(contentId: String, videoId: String) async throws -> PlaybackExtrasSession {
        try await bridge { completion in self.playbackExtras(contentId: contentId, videoId: videoId, completion: completion) }
    }

    /// Sends the marker recorded with the player's Mark button to IntroDB; true once it took it.
    func submitMarker(contentId: String, videoId: String, start: Double, end: Double) async throws -> Bool {
        let sent: KotlinBoolean = try await bridge { completion in
            self.submitSkipMarker(contentId: contentId, videoId: videoId, startSec: start, endSec: end, completion: completion)
        }
        return sent.boolValue
    }

    /// Reports the Skip button's marker as wrong (`PlaybackMoment.buttonReportId`); true once AniSkip took it.
    func reportMarker(_ reportId: String) async throws -> Bool {
        let reported: KotlinBoolean = try await bridge { completion in self.reportSkipMarker(reportId: reportId, completion: completion) }
        return reported.boolValue
    }

    /// How to play a YouTube trailer in Apple's player, or why it can't be (in `error`).
    func loadTrailer(ytId: String, language: String, region: String) async throws -> TrailerSummary {
        try await bridge { completion in self.trailer(ytId: ytId, language: language, region: region, completion: completion) }
    }

    /// A title's YouTube trailers to try, best first: TMDB's (unless the profile turns them off), then the addon's.
    func loadTrailerIds(contentId: String) async throws -> [String] {
        try await bridge { completion in self.trailerIds(contentId: contentId, completion: completion) }
    }

    /// The trailers to try behind Home's hero for a title; none while the hero trailer is off.
    func loadHeroTrailerIds(type: String, id: String) async throws -> [String] {
        try await bridge { completion in self.heroTrailerIds(type: type, id: id, completion: completion) }
    }

    /// Ambient Mode's slideshow titles, from the profile's chosen catalogs (else Home's first).
    func loadAmbientSlides() async throws -> [MetaSummary] {
        try await bridge { completion in self.ambientSlides(completion: completion) }
    }

    // Check everything (CheckEverythingView.swift).

    func checkSourcesNow() async throws -> SourcesCheckSummary {
        try await bridge { completion in self.checkSources(completion: completion) }
    }

    func checkMediaServersNow() async throws -> [ServerCheckSummary] {
        try await bridge { completion in self.checkMediaServers(completion: completion) }
    }

    func checkTrackersNow() async throws -> [TrackerCheckSummary] {
        try await bridge { completion in self.checkTrackers(completion: completion) }
    }

    // Ask a helper (HelpSession.swift).

    func startHelpSession(rows: [HelpReportRowSummary], appVersion: String) async throws -> HelpSessionSummary {
        try await bridge { completion in self.startHelp(rows: rows, appVersion: appVersion, completion: completion) }
    }

    func loadHelpSession() async throws -> HelpSessionSummary {
        try await bridge { completion in self.helpSession(completion: completion) }
    }

    func sendHelpReportNow(rows: [HelpReportRowSummary], appVersion: String) async throws {
        let _: KotlinBoolean = try await bridge { completion in self.sendHelpReport(rows: rows, appVersion: appVersion, completion: completion) }
    }

    func stopHelpSession() async throws {
        let _: KotlinBoolean = try await bridge { completion in self.stopHelp(completion: completion) }
    }

    func loadPostPlayTrailerIds(type: String, id: String) async throws -> [String] {
        try await bridge { completion in self.postPlayTrailerIds(type: type, id: id, completion: completion) }
    }

    /// The first of [ids] YouTube lets this Apple TV play, as a URL for AVPlayer; nil when none.
    func firstPlayableTrailer(_ ids: [String]) async -> URL? {
        let language = Locale.current.language.languageCode?.identifier ?? "en"
        let region = Locale.current.region?.identifier ?? "US"
        for ytId in ids {
            guard !Task.isCancelled else { return nil }
            if let link = try? await loadTrailer(ytId: ytId, language: language, region: region).url,
               let url = URL(string: link) {
                return url
            }
        }
        return nil
    }

    /// The addons' subtitles for one video, the profile's languages first.
    func loadAddonSubtitles(contentId: String, videoId: String, session: SubtitleSession) async throws -> [AddonSubtitleSummary] {
        try await bridge { completion in self.addonSubtitles(contentId: contentId, videoId: videoId, session: session, completion: completion) }
    }

    /// The MDBList account's lists, each saying whether it shows here (Settings › MDBList › Library lists).
    func loadMdbListLibraryLists() async throws -> [MdbListLibraryListSummary] {
        try await bridge { completion in self.mdbListLibraryLists(completion: completion) }
    }

    /// Home's MDBList rows: the watchlist, then each list. None while MDBList isn't connected.
    func loadMdbListRows() async throws -> [CatalogRow] {
        try await bridge { completion in self.mdbListRows(completion: completion) }
    }

    func loadMdbListMembership(_ meta: MetaDetail) async throws -> ListMembership {
        try await bridge { completion in self.mdbListMembership(type: meta.type, id: meta.id, completion: completion) }
    }

    func watchlistOnMdbList(_ meta: MetaDetail, on: Bool) async throws -> ListMembership {
        try await bridge { completion in
            self.setMdbListWatchlisted(type: meta.type, id: meta.id, name: meta.name, on: on, completion: completion)
        }
    }

    func listOnMdbList(_ meta: MetaDetail, listId: Int64, on: Bool) async throws -> ListMembership {
        try await bridge { completion in
            self.setMdbListListed(listId: listId, type: meta.type, id: meta.id, name: meta.name, on: on, completion: completion)
        }
    }

    /// Signs the open profile in to a Jellyfin or Emby server ("jellyfin" or "emby").
    func connectMediaServer(kind: String, address: String, user: String, password: String) async throws -> MediaServerSummary {
        try await bridge { completion in
            self.signInToMediaServer(kind: kind, address: address, user: user, password: password, completion: completion)
        }
    }

    /// Connects the open profile to Plex: [onCode] gets the code to enter at plex.tv/link.
    func connectPlex(onCode: @escaping (PlexCode) -> Void) async throws -> [MediaServerSummary] {
        try await bridge { completion in self.linkPlex(onCode: onCode, completion: completion) }
    }

    /// Reads a server's libraries again, keeping which were picked.
    func reloadLibraries(of server: MediaServerSummary) async throws -> MediaServerSummary {
        try await bridge { completion in self.refreshMediaServerLibraries(id: server.id, completion: completion) }
    }

    /// Home's "Recently added" rows from the open profile's servers. None without servers.
    func loadMediaServerRows() async throws -> [CatalogRow] {
        try await bridge { completion in self.mediaServerRows(completion: completion) }
    }

    // MARK: YouTube

    func loadYouTubeSignInCode() async throws -> YouTubeSignInCode {
        try await bridge { completion in self.startYouTubeSignIn(completion: completion) }
    }

    func loadYouTubeSignInPoll() async throws -> YouTubeSignInPoll {
        try await bridge { completion in self.pollYouTubeSignIn(completion: completion) }
    }

    func loadYouTubeChannels() async throws -> [YouTubeChannelSummary] {
        try await bridge { completion in self.youTubeChannels(completion: completion) }
    }

    func loadYouTubeFeed(_ feed: String, query: String? = nil) async throws -> YouTubePageSummary {
        try await bridge { completion in self.youTubeFeed(feed: feed, query: query, completion: completion) }
    }

    func loadYouTubeMore(_ feed: String, token: String) async throws -> YouTubePageSummary {
        try await bridge { completion in self.youTubeMore(feed: feed, token: token, completion: completion) }
    }

    func loadYouTubeBrowse(browseId: String, params: String?) async throws -> YouTubePageSummary {
        try await bridge { completion in self.youTubeBrowse(browseId: browseId, params: params, completion: completion) }
    }

    func loadYouTubeSuggestions(_ query: String) async throws -> [String] {
        try await bridge { completion in self.youTubeSuggestions(query: query, completion: completion) }
    }

    func loadYouTubeHomeRow() async throws -> [YouTubeVideoSummary] {
        try await bridge { completion in self.youTubeHomeRow(completion: completion) }
    }

    func loadYouTubeKidsHome() async throws -> YouTubeKidsSummary {
        try await bridge { completion in self.youTubeKidsHome(completion: completion) }
    }

    func loadYouTubeKidsTab(params: String) async throws -> [YouTubeVideoSummary] {
        try await bridge { completion in self.youTubeKidsTab(params: params, completion: completion) }
    }

    func loadYouTubePlayback(_ video: YouTubeVideoSummary, kids: Bool) async throws -> YouTubePlaybackSummary {
        let locale = Locale.current
        return try await bridge { completion in
            self.youTubePlay(
                videoId: video.videoId,
                watchedPercent: video.watchedPercent,
                durationLabel: video.duration,
                language: locale.language.languageCode?.identifier ?? "en",
                region: locale.region?.identifier ?? "US",
                kids: kids,
                completion: completion
            )
        }
    }

    /// Captions, the signed-in channel's rating and subscription, what plays next: what the YouTube player offers beside the video.
    func loadYouTubeExtras(videoId: String, playlistId: String?, playlistIndex: Int32, kids: Bool) async throws -> YouTubeExtrasSummary {
        try await bridge { completion in
            self.youTubeExtras(videoId: videoId, playlistId: playlistId, playlistIndex: playlistIndex, kids: kids,
                               deviceLanguage: PlayerExtrasModel.deviceLanguage, completion: completion)
        }
    }

    /// Return YouTube Dislike's counts; nil while they're off or unknown.
    func loadYouTubeVotes(videoId: String) async -> YouTubeVotesSummary? {
        let votes: [YouTubeVotesSummary]? = try? await bridge { completion in self.youTubeVotes(videoId: videoId, completion: completion) }
        return votes?.first
    }

    func subscribeYouTube(videoId: String, subscribed: Bool) async throws {
        let _: KotlinBoolean = try await bridge { completion in
            self.youTubeSubscribe(videoId: videoId, subscribed: subscribed, completion: completion)
        }
    }

    func loadYouTubePlaylists(videoId: String) async throws -> [YouTubePlaylistOptionSummary] {
        try await bridge { completion in self.youTubePlaylists(videoId: videoId, completion: completion) }
    }

    func setYouTubeInPlaylist(playlistId: String, videoId: String, inPlaylist: Bool) async throws {
        let _: KotlinBoolean = try await bridge { completion in
            self.youTubeSetInPlaylist(playlistId: playlistId, videoId: videoId, inPlaylist: inPlaylist, completion: completion)
        }
    }

    func createYouTubePlaylist(title: String, videoId: String, privacy: String) async throws {
        let _: KotlinBoolean = try await bridge { completion in
            self.youTubeCreatePlaylist(title: title, videoId: videoId, privacy: privacy, completion: completion)
        }
    }

    /// The cues of a YouTube caption track; nil turns captions off (and is remembered).
    func loadYouTubeCaptions(videoId: String, trackId: String?) async throws -> [YouTubeCaptionCueSummary] {
        try await bridge { completion in self.youTubeCaptions(videoId: videoId, trackId: trackId, completion: completion) }
    }

    func rateYouTube(videoId: String, status: String) async throws {
        let _: KotlinBoolean = try await bridge { completion in self.youTubeRate(videoId: videoId, status: status, completion: completion) }
    }

    func loadYouTubeDetails(videoId: String) async throws -> YouTubeDetailsSummary {
        try await bridge { completion in self.youTubeDetails(videoId: videoId, completion: completion) }
    }

    func loadYouTubeComments(token: String) async throws -> YouTubeCommentsPageSummary {
        try await bridge { completion in self.youTubeComments(token: token, completion: completion) }
    }

    /// The Servers page: a shelf for each picked library of the open profile's enabled servers.
    func loadMediaServerShelves() async throws -> [ServerShelfSummary] {
        try await bridge { completion in self.mediaServerShelves(completion: completion) }
    }

    /// A Live TV source's channels, narrowed to `genre` (nil for all).
    func loadLiveTvChannels(sourceKey: String, genre: String?) async throws -> LiveChannelList {
        try await bridge { completion in self.liveTvChannels(sourceKey: sourceKey, genre: genre, completion: completion) }
    }

    /// A Live TV source's favourite channels, from every genre it needs.
    func loadLiveTvFavourites(sourceKey: String) async throws -> LiveChannelList {
        try await bridge { completion in self.liveTvFavouriteChannels(sourceKey: sourceKey, completion: completion) }
    }

    /// The channels [query] finds in the guide, and where the time shown goes to show them.
    func findInLiveGuide(_ channels: [LiveChannelSummary], query: String, windowStart: Int64, widthMs: Int64) async throws -> LiveGuideFound {
        try await bridge { completion in
            self.searchLiveGuide(channels: channels, query: query, windowStart: windowStart, widthMs: widthMs, completion: completion)
        }
    }

    /// Home's Live now row: the games on now on the profile's channels; empty when there are none.
    func loadLiveNow() async throws -> LiveNowSummary {
        try await bridge { completion in self.liveNow(completion: completion) }
    }

    /// The finished recordings of the profile's servers with Live TV; empty when there are none.
    func loadLiveTvRecordings() async throws -> [LiveRecordingSummary] {
        try await bridge { completion in self.liveTvRecordings(completion: completion) }
    }

    /// What is on a channel from now on, when its addon says; empty without a guide.
    func loadLiveTvProgrammes(channelKey: String) async throws -> [LiveProgrammeSummary] {
        try await bridge { completion in self.liveTvProgrammes(channelKey: channelKey, completion: completion) }
    }

    /// The genres a filter row reading `sourceKey` can pick.
    func loadFilterRowGenres(sourceKey: String) async throws -> [String] {
        try await bridge { completion in self.filterRowGenres(sourceKey: sourceKey, completion: completion) }
    }

    /// Asks the profile's media servers whether they have Live TV channels; true when Live TV's sources changed.
    func findLiveTvServers() async throws -> Bool {
        let changed: KotlinBoolean = try await bridge { completion in self.probeLiveTvServers(completion: completion) }
        return changed.boolValue
    }

    /// Merges the media servers' resume points into Continue Watching; true when it changed.
    func mergeServerResume() async throws -> Bool {
        let changed: KotlinBoolean = try await bridge { completion in self.refreshServerResume(completion: completion) }
        return changed.boolValue
    }

    /// A cast page, in this Apple TV's language.
    /// A cast page. [credits]: "crew" to show their work behind the camera first (a title's
    /// directors and writers), "cast" their acting, "auto" by what they are known for.
    func loadPerson(tmdbId: Int, name: String, credits: String = "auto") async throws -> PersonSummary {
        let language = Locale.preferredLanguages.first ?? "en"
        return try await bridge { completion in
            self.personPage(tmdbId: Int32(tmdbId), name: name, language: language, credits: credits, completion: completion)
        }
    }

    /// The Library's lists: the website's, Trakt's and MDBList's, then the watch history.
    func loadLibraryLists() async throws -> [LibraryListSummary] {
        try await bridge { completion in self.libraryLists(completion: completion) }
    }

    func loadLibraryItems(source: String, listId: String) async throws -> [LibraryItemSummary] {
        try await bridge { completion in self.libraryItems(source: source, listId: listId, completion: completion) }
    }

    /// Takes a title off a Library list (a title in progress off Continue Watching).
    func removeFromLibrary(source: String, listId: String, type: String, id: String, name: String) async throws {
        let _: KotlinBoolean = try await bridge { completion in
            self.removeFromLibraryList(source: source, listId: listId, type: type, id: id, name: name, completion: completion)
        }
    }

    /// Puts a title on a Library list, for Select's Add to list and Move to list.
    func addToLibrary(source: String, listId: String, type: String, id: String, name: String) async throws {
        let _: KotlinBoolean = try await bridge { completion in
            self.addToLibraryList(source: source, listId: listId, type: type, id: id, name: name, completion: completion)
        }
    }

    /// Marks a Library title watched or unwatched, as its page's "Mark as watched" does.
    func markLibraryWatched(type: String, id: String, watched: Bool) async throws {
        let _: KotlinBoolean = try await bridge { completion in
            self.setLibraryWatched(type: type, id: id, watched: watched, completion: completion)
        }
    }

    func loadManagedLists(source: String) async throws -> ListManagement {
        try await bridge { completion in self.managedLists(source: source, completion: completion) }
    }

    func createList(source: String, name: String, description: String, privacy: String) async throws -> ListManagement {
        try await bridge { completion in
            self.createLibraryList(source: source, name: name, description: description, privacy: privacy, completion: completion)
        }
    }

    func updateList(source: String, id: String, name: String, description: String, privacy: String) async throws -> ListManagement {
        try await bridge { completion in
            self.updateLibraryList(source: source, id: id, name: name, description: description, privacy: privacy, completion: completion)
        }
    }

    func deleteList(source: String, id: String) async throws -> ListManagement {
        try await bridge { completion in self.deleteLibraryList(source: source, id: id, completion: completion) }
    }

    func moveList(source: String, id: String, up: Bool) async throws -> ListManagement {
        try await bridge { completion in self.moveLibraryList(source: source, id: id, up: up, completion: completion) }
    }

    /// Saves Settings › Playback's switches in the profile's settings on the website.
    func savePlayback(_ settings: PlaybackSettingsSummary) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.savePlaybackSettings(summary: settings, completion: completion) }
        return saved.boolValue
    }

    /// Saves "Auto stream selection" in the profile's settings on the website.
    func saveAutoPlay(_ settings: AutoPlaySettingsSummary) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.saveAutoPlaySettings(summary: settings, completion: completion) }
        return saved.boolValue
    }

    /// The title's original language from TMDB ("ja"); nil when TMDB is off or doesn't say.
    func titleOriginalLanguage(type: String, contentId: String) async -> String? {
        let found: String? = try? await bridge { completion in self.originalLanguage(type: type, contentId: contentId, completion: completion) }
        return found.flatMap { $0.isEmpty ? nil : $0 }
    }

    /// Saves the player's seek steps, timings and audio languages in the profile's settings on the website.
    func saveControls(_ settings: PlayerControlsSummary) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.savePlayerControls(summary: settings, completion: completion) }
        return saved.boolValue
    }

    /// Saves the player's subtitle style in the profile's settings; false when it wasn't saved.
    func saveSubtitles(_ style: SubtitleStyleSummary) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.saveSubtitleStyle(style: style, completion: completion) }
        return saved.boolValue
    }

    /// The content advisory for [imdbId] as a video starts; empty when there's none.
    func loadParentalGuide(imdbId: String) async throws -> [ParentalLineSummary] {
        try await bridge { completion in self.parentalGuide(imdbId: imdbId, completion: completion) }
    }

    /// Saves a rule from a source's menu in the profile's Stream Selection rules on the website.
    func saveSourceRule(_ rule: SourceRuleSummary) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.addSourceRule(rule: rule, completion: completion) }
        return saved.boolValue
    }

    /// Saves "Prefer this next time?"'s suggestion at [index] in the profile's Stream Selection rules.
    func savePreferenceSuggestion(_ index: Int) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.applyPreferenceSuggestion(index: Int32(index), completion: completion)
        }
        return saved.boolValue
    }

    /// A Simple profile's Watchlist row on Home: movies and shows, newest first.
    func loadSimpleWatchlist() async throws -> [MetaSummary] {
        try await bridge { completion in self.simpleWatchlist(completion: completion) }
    }

    /// Home's Ready tonight row: watchlist movies whose Best match starts at once.
    func loadReadyTonight(continueWatching: [ProgressSummary]) async throws -> [MetaSummary] {
        try await bridge { completion in self.readyTonight(continueWatching: continueWatching, completion: completion) }
    }

    /// Asks the addons about a few titles in the background (see `FetchKit.checkReady`); true when it asked about any.
    func runReadyCheck(continueWatching: [ProgressSummary]) async throws -> Bool {
        let asked: KotlinBoolean = try await bridge { completion in self.checkReady(continueWatching: continueWatching, completion: completion) }
        return asked.boolValue
    }

    /// Chooses Home's filter (see `FetchKit.setHomeFilter`): true once the website has it.
    func saveHomeFilter(_ filter: String) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in self.setHomeFilter(filter: filter, completion: completion) }
        return saved.boolValue
    }

    /// The rows Home can show, in Home's order, each shown or hidden on the profile's Home layout.
    func loadHomeRows() async throws -> [HomeRowChoice] {
        try await bridge { completion in self.homeRows(completion: completion) }
    }

    /// Shows or hides one of Home's rows on the profile's Home layout on the website; the rows as they are now.
    func saveHomeRow(_ key: String, shown: Bool) async throws -> [HomeRowChoice] {
        try await bridge { completion in self.setHomeRowShown(key: key, shown: shown, completion: completion) }
    }

    /// The profile's collections on the website, pinned ones first.
    func loadCollections() async throws -> [CollectionSummary] {
        try await bridge { completion in self.collections(completion: completion) }
    }

    /// A page (from 1) of a folder tab's titles; TMDB sources in this Apple TV's language.
    func loadFolderPage(_ folder: FolderSummary, tab: Int32, page: Int32) async throws -> FolderPage {
        let language = Locale.preferredLanguages.first ?? "en"
        return try await bridge { completion in
            self.folderPage(collectionId: folder.collectionId, folderId: folder.id, tab: tab, page: page, language: language, completion: completion)
        }
    }

    /// The calendar: [days] days ahead, then the past week, by local day.
    func loadCalendar(days: Int) async throws -> [CalendarDaySummary] {
        try await bridge { completion in self.calendar(days: Int32(days), completion: completion) }
    }

    /// Marks a calendar entry watched, or not; false when no addon lists the episode.
    func markCalendarEntry(_ entry: CalendarEntrySummary, watched: Bool) async throws -> Bool {
        let saved: KotlinBoolean = try await bridge { completion in
            self.setCalendarWatched(
                seriesId: entry.seriesId, isMovie: entry.isMovie, season: entry.season, episode: entry.episode,
                watched: watched, completion: completion
            )
        }
        return saved.boolValue
    }

    /// Home's Trakt rows: the watchlist, then each list. None while Trakt isn't connected.
    func loadTraktRows() async throws -> [CatalogRow] {
        try await bridge { completion in self.traktRows(completion: completion) }
    }

    /// Where the title is on the profile's Fetch website watchlist and lists.
    func loadFetchMembership(_ meta: MetaDetail) async throws -> ListMembership {
        try await bridge { completion in self.fetchListMembership(id: meta.id, completion: completion) }
    }

    func watchlistOnFetch(_ meta: MetaDetail, on: Bool) async throws -> ListMembership {
        try await bridge { completion in
            self.setFetchWatchlisted(type: meta.type, id: meta.id, name: meta.name, on: on, completion: completion)
        }
    }

    func listOnFetch(_ meta: MetaDetail, listKey: String, on: Bool) async throws -> ListMembership {
        try await bridge { completion in
            self.setFetchListed(listKey: listKey, type: meta.type, id: meta.id, name: meta.name, on: on, completion: completion)
        }
    }

    func loadTraktMembership(id: String) async throws -> ListMembership {
        try await bridge { completion in self.traktMembership(id: id, completion: completion) }
    }

    func watchlistOnTrakt(_ meta: MetaDetail, on: Bool) async throws -> ListMembership {
        try await bridge { completion in
            self.setTraktWatchlisted(type: meta.type, id: meta.id, name: meta.name, on: on, completion: completion)
        }
    }

    func listOnTrakt(_ meta: MetaDetail, listId: Int64, on: Bool) async throws -> ListMembership {
        try await bridge { completion in
            self.setTraktListed(listId: listId, type: meta.type, id: meta.id, name: meta.name, on: on, completion: completion)
        }
    }

    /// Which of Simkl's lists the title is on, and the lists it can move to.
    func loadSimklPlacement(_ meta: MetaDetail) async throws -> SimklPlacement {
        try await bridge { completion in self.simklPlacement(type: meta.type, id: meta.id, completion: completion) }
    }

    /// Moves the title to Simkl's list `status`, or off Simkl's lists ("").
    func moveOnSimkl(_ meta: MetaDetail, status: String) async throws -> SimklPlacement {
        try await bridge { completion in
            self.setSimklStatus(type: meta.type, id: meta.id, name: meta.name, status: status, completion: completion)
        }
    }

    /// MDBList's ratings for the title, as the profile shows them; none when they're off.
    func loadRatings(_ meta: MetaDetail) async throws -> [RatingBadge] {
        try await bridge { completion in self.ratings(type: meta.type, id: meta.id, completion: completion) }
    }

    func loadRatings(type: String, id: String) async throws -> [RatingBadge] {
        try await bridge { completion in self.ratings(type: type, id: id, completion: completion) }
    }

    func loadTraktComments(_ meta: MetaDetail) async throws -> [TraktCommentSummary] {
        try await bridge { completion in self.traktComments(type: meta.type, id: meta.id, completion: completion) }
    }

    /// More like this from the profile's chosen source (Trakt, Simkl or TMDB).
    func loadMoreLikeThis(_ meta: MetaDetail) async throws -> [MetaSummary] {
        try await bridge { completion in self.moreLikeThis(type: meta.type, id: meta.id, completion: completion) }
    }

    func unlockProfile(slot: Int32, pin: String) async throws -> UnlockResultSummary {
        try await bridge { completion in self.unlock(slot: slot, pin: pin, completion: completion) }
    }

    func checkProfilePinAsync(slot: Int32, pin: String) async throws -> UnlockResultSummary {
        try await bridge { completion in self.checkProfilePin(slot: slot, pin: pin, completion: completion) }
    }

    func checkParentPinAsync(_ pin: String) async throws -> UnlockResultSummary {
        try await bridge { completion in self.checkParentPin(pin: pin, completion: completion) }
    }

    func unlockAddonsAsync(_ pin: String) async throws -> UnlockResultSummary {
        try await bridge { completion in self.unlockAddons(pin: pin, completion: completion) }
    }

    func syncWithWebsite(appVersion: String) async throws -> SyncSummary {
        try await bridge { completion in self.sync(appVersion: appVersion, completion: completion) }
    }

    /// Reads the website's watch state into Continue Watching; true when it changed.
    func refreshWatchState(force: Bool) async throws -> Bool {
        let changed: KotlinBoolean = try await bridge { completion in self.refreshWatchState(force: force, completion: completion) }
        return changed.boolValue
    }

    /// Each addon's sources as it answers; the sequence ends when all have answered or timed out.
    func sources(type: String, videoId: String) -> AsyncStream<AddonStreams> {
        AsyncStream { continuation in
            let request = self.streams(
                type: type,
                videoId: videoId,
                onAnswer: { continuation.yield($0) },
                onDone: { continuation.finish() }
            )
            continuation.onTermination = { _ in
                DispatchQueue.main.async { request.cancel() }
            }
        }
    }

    /// Starts a call and waits for its completion. FetchKit completes on the main queue, and a
    /// cancelled call never completes, so cancelling ends the wait here instead.
    /// Internal so feature files can add their own `async` wrappers beside their screens.
    func bridge<T>(_ start: (@escaping (T?, String?) -> Void) -> FetchRequest) async throws -> T {
        let pending = Pending<T>()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<T, Error>) in
                pending.continuation = continuation
                if Task.isCancelled {
                    pending.finish(.failure(CancellationError()))
                    return
                }
                pending.request = start { result, error in
                    if let result {
                        pending.finish(.success(result))
                    } else {
                        pending.finish(.failure(FetchError(message: error ?? "Something went wrong")))
                    }
                }
            }
        } onCancel: {
            DispatchQueue.main.async {
                pending.request?.cancel()
                pending.finish(.failure(CancellationError()))
            }
        }
    }
}

/// One call's continuation, resumed once. Only touched on the main queue.
private final class Pending<T>: @unchecked Sendable {
    var continuation: CheckedContinuation<T, Error>?
    var request: FetchRequest?

    func finish(_ result: Result<T, Error>) {
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(with: result)
    }
}

// MARK: - Title page and poster menus: ratings and watched marks

extension FetchKit {
    /// The profile's rating of the title (0 for none) and the trackers a rating goes to.
    func loadTitleRating(type: String, id: String) async throws -> TitleRatingSummary {
        try await bridge { completion in self.titleRating(type: type, id: id, completion: completion) }
    }

    /// Rates the title 1 to 10 on Trakt and Simkl, or takes the rating off (0).
    func rate(type: String, id: String, name: String, rating: Int) async throws -> TitleRatingSummary {
        try await bridge { completion in
            self.rateTitle(type: type, id: id, name: name, rating: Int32(rating), completion: completion)
        }
    }

    /// A page of a studio's or network's titles on TMDB: its movies or shows, popular or top rated.
    func loadCompanyPage(_ company: CompanySummary, movies: Bool, topRated: Bool, page: Int) async throws -> FolderPage {
        let language = Locale.preferredLanguages.first ?? "en"
        return try await bridge { completion in
            self.companyPage(kind: company.kind, tmdbId: company.tmdbId, movies: movies, topRated: topRated,
                             page: Int32(page), language: language, completion: completion)
        }
    }

    /// Marks a poster's movie, or every episode of its show, watched or unwatched.
    func markTitleWatched(type: String, id: String, watched: Bool) async throws -> Bool {
        let done: KotlinBoolean = try await bridge { completion in
            self.setTitleWatched(type: type, id: id, watched: watched, completion: completion)
        }
        return done.boolValue
    }
}

// MARK: - Home's built-in rows and the episode menu

extension FetchKit {
    /// Home's built-in Watchlist row: the profile's watchlist, newest first (none on a kids Home).
    func loadHomeWatchlist() async throws -> [MetaSummary] {
        try await bridge { completion in self.homeWatchlist(completion: completion) }
    }

    /// The show's episodes' IMDb ratings, for its page's Ratings section.
    func loadEpisodeRatings(_ meta: MetaDetail) async throws -> [EpisodeRatingSummary] {
        try await bridge { completion in self.episodeRatings(contentId: meta.id, completion: completion) }
    }

    /// Trakt's most liked comments on one of the show's episodes.
    func loadEpisodeComments(_ meta: MetaDetail, season: Int, episode: Int) async throws -> [TraktCommentSummary] {
        try await bridge { completion in
            self.traktEpisodeComments(id: meta.id, season: Int32(season), episode: Int32(episode), completion: completion)
        }
    }
}
