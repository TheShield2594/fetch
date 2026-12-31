# Watch sync: the contract

How a play on the TV (or desktop) reaches the Fetch website and back, and the rules that keep
every surface showing the same Continue Watching and Next Up. Read this **before changing
anything listed under "Where it lives"**. The design was reviewed end to end in December 2026
and every rule below exists because breaking it caused a visible bug. Change one only with a
reason this document doesn't already answer, and update this document in the same change.

## What "in sync" means

- Finish an episode on the TV: the TV's Next Up moves to the next episode **at once**, and the
  website's Up next shows it within **30 seconds** while the page is open (at once on returning
  to the tab).
- Pause on the TV: the website lists the resume point within 30 seconds; the TV shows it at once.
- Mark, unmark or finish something on the website: the TV follows within **about a minute**
  (its poll), at once after the TV's own writes.
- A finish is counted **once**, however many times a client reports it, and is **never lost**:
  a report that fails is kept and sent again. So is a mark or unmark made by hand on the TV or
  the desktop, and that device shows it meanwhile: the website's next read doesn't undo it on screen.
- The TV and the website show the **same** titles in Continue Watching / Up next for the website
  source. Neither hides something the other shows.

## The moving parts

```
TV player ──scrobble start/pause/stop──▶ API /scrobble/*  ──▶ WatchEvent, PlaybackProgress,
   │        PUT /playback (resume point)  ▲                     SeriesProgress (Up next)
   │        POST /watch (marks, replays)  │
   │                                      │ GET /playback, /watch/state (TV poll, 60 s)
   ▼                                      │
TV snapshot (FetchWebsiteTrackingRepository) ◀──────────┘
   + optimistic edits + pending watches           Website (React) reads the same API:
                                                  Shelf / Discover, 30 s while visible,
                                                  at once on return or on its own writes
```

### Thresholds (do not "align" them; they are deliberately different)

| Rule | Value | Where |
| --- | --- | --- |
| Server records a watch on a scrobble stop at | **80%** | `WATCHED_PROGRESS_PERCENT` (api `lib/playback.ts`), `SCROBBLE_COMPLETE_THRESHOLD` |
| TV treats its own playback as finished at | **90%, or about 3 min left** | `WatchProgress.isCompleted` (shared) |
| A website resume point is finished on the TV | **never** (only a recorded watch finishes it) | `FETCH_WEBSITE_RESUME_POINTS_NEVER_FINISHED` |
| Trackers' watched line for the outbox | 80% | `TRACKING_WATCHED_PERCENT` |

Why: the website keeps a resume point only while the title is unwatched (recording a watch
clears it) and lists every one it keeps. If the TV judged those by 80% or 90%, an 85% point
would show on the website and not on the TV. Between 80% and 90% the TV's player keeps the
title "in progress" locally while the stop records the watch on the website; on the website
source the website's answer wins, so both show the next episode.

### Keys: one title, one key

The website keys a film by its id and an episode by its **series** id plus season/episode. The
id is the IMDb id when one is known, otherwise a prefixed id (`tmdb:603`, `kitsu:1376`).
Scrobbles, resume points, pending marks and history writes must all land on the **same** key,
or a resume point is never cleared by the watch that finishes it.

- Scrobbles / history: `TrackingMediaReference.websiteTarget()` (app). A film from an anime
  catalog (kind ANIME, catalog type `movie`) is a film.
- Resume points / pending marks / optimistic rows: `WatchProgress.websiteTitleId()` (shared):
  the title's IMDb id, else the series IMDb id from a `<series>:<s>:<e>` video id (or a film's
  bare IMDb video id), else the title's own id. A title the website can't key stays local.

## Rules, by surface

### Server (web/apps/api)

1. **A finish counts once.** Same-UTC-day plays of a title increment `plays`. On top of that,
   within `SAME_FINISH_WINDOW_MS` (15 min):
   - a stop that loses the race for its session (`updateMany` claim) records nothing;
   - a finished stop with no open session, when the title has a dated watch within 15 min,
     answers that watch (a retried stop whose first answer was lost);
   - `POST /watch` with `replay: true` answers an existing play within 15 min of `watchedAt`.
2. **A manual mark sent again is answered, not counted again (#1532).** `POST /watch` takes an
   optional `clientWriteId` (8–64 characters of `[A-Za-z0-9_-]`): a retry of the same manual mark
   after its answer was lost answers the row this profile already recorded under that id (200,
   no second play), whether or not `dateUnknown` is set, and independently of `replay` — whose
   15-minute window can't cover a mark dated long ago. A request without the id behaves exactly
   as before, and a new mark (a new id) still counts. The row stores the id
   (`WatchEvent.clientWriteId`, unique per profile), so two attempts that race are settled by the
   unique index: the loser's create fails and its retry finds the winner's row. When both reach
   a play already recorded that day, the first claims that row for its id before adding its play
   (`rowAlreadyHoldsWrite`), so the second waits on the row, finds the id there and adds nothing.
3. **A finished stop whose start never arrived is still recorded** (`sessionlessStop`), when it
   carries `type` (and season/episode for an episode).
4. **A late resume point can't resurrect a finish.** `PUT /playback` at ≥80% within 15 min of a
   watch of the same title is not saved and answers `{ playback: null }`.
5. **Recording a watch clears the resume point** saved before it, tolerating a client clock up
   to 15 min behind ours (`clearPlaybackProgress`). Reads also drop resume points a later watch
   has overtaken (`withoutOvertakenPlayback`), which covers imports.
6. `/watch/state` reports each title's latest watch. "Date unknown" plays carry the time the
   client chose for ordering; the website's own Up next orders by the same time, so both agree.
7. **Next Up is never guessed.** `GET /series/progress` and `POST /series/:imdbId/watch-next`
   (`routes/series.ts`) read the profile's "next up from furthest" setting and Next Up dismissals
   from its TV settings. When that read fails the request fails: taking the default instead could
   mark a different episode from the one the card showed, or bring a dismissed show back.

### TV (app/, shared/)

1. **Finishing is instant.** When the player's progress is finished (`isCompleted`), the website
   provider does **not** PUT a 100% resume point; it adds a **pending watch**
   (`PendingWebsiteWatches`, 20 min TTL, 10 min clock skew) to the snapshot. Every read re-applies
   pending watches until the website shows the watch, so a poll landing before the stop can't
   take the mark (and Next Up's step) back off screen. A watch waiting in the outbox (rule 3) is
   held again on every retry, so it stays on screen for as long as it waits, not just 20 min.
2. **The stop records the watch.** The scrobble STOP goes to the website with the event's own
   profile slot. If it fails, or the TV has no website profile to send it as, it **throws**, so
   `ScrobbleOutbox` keeps it.
3. **The outbox never silently drops a play.** Replays go through the history writer with the
   original time and `replay: true`. Failures within an hour count as one attempt (20 attempts,
   30 days max); a retry runs every 15 minutes while entries wait, and on resume and after any
   scrobble that got through. A play that **can't be sent yet waits without counting an
   attempt**: one for a profile that isn't active (the Trakt, Simkl and MDBList writers act for
   the active profile only and skip others without an error), and one whose provider reads as
   signed out (its sign-in hasn't loaded at start-up, or has lapsed). A profile switch or a
   sign-in change drains at once. Only the age and attempt limits give up on a play (#1520). The
   age counts from when the play was kept, not when it was watched.
4. **A mark or unmark made by hand is never lost either** (#1523). When a history writer fails a
   manual mark, unmark, season or batch mark (`WatchProgressRepositoryImpl.broadcastHistory*`),
   each title goes to the outbox: a mark with its own time (and `dateUnknown`), an unmark as a
   removal. A title holds **one** waiting write per provider, so the last thing the viewer did is
   what is sent, and a mark or unmark that later gets through directly drops an opposite one
   still waiting (`supersede`; only when the writer actually sent it, not when it skipped another
   profile). While one waits, the website writer **holds** it on that slot's snapshot
   (`holdWhileQueued`): a mark as a pending watch, an unmark as a **pending unwatch**
   (`PendingWebsiteUnwatches`), which every read keeps off the snapshot until the website no
   longer shows the title, shows a watch made after the unmark (more than the 10 min clock skew
   later), or 20 min pass without the outbox holding it again. The confirmed writes
   (`markAsCompletedConfirmed`, `removeFromHistoryConfirmed`) are **not** kept: they report the
   failure and put this TV's record back, so a retry would undo what the viewer was shown. A manual
   mark carried a `clientWriteId` from the moment it was made (`toTrackingHistoryItem`), which the
   outbox keeps with it and the website writer sends on every replay: the retried mark reaches the
   server as the same write (server rule 2), so a lost answer doesn't count a second play. A new
   mark makes a new id, so a deliberate rewatch still counts. Finishes are unchanged: they keep
   `replay: true` and carry no id.
5. **The website overrules local marks on the website source.** Next Up does not skip episodes
   the TV marked locally (`localEpisodesWatchedSinceSeed`) when the progress source is the
   website: the snapshot already carries this TV's marks, and an unmark on the website must win.
6. **Website → TV within a minute.** While a screen collects website state the repository reads
   when the held read turns 60 s old (`nextPollDelayMs`), at once on a profile switch or sign-in,
   and 2 s after a conflicting write (`mutationGeneration`).
7. **Writes are per profile slot.** History edits, pending marks and optimistic edits apply to
   the slot that made them (`mutateFor`), never to whichever profile is active later.
8. A resume-point PUT that fails is forgotten by `RemoteProgressWriteDeduplicator`, so the same
   position saved again is sent.

### Website (web/apps/web)

1. **Network first for watch state.** The service worker serves per-profile watch routes
   (tier `revalidate` in `packages/shared/src/api-cache-routes.ts`) network-first with a 4 s
   timeout, falling back to cache only offline. Metadata stays stale-while-revalidate.
2. **Shelf and Discover follow changes made elsewhere**: `useRefreshWhileVisible` (30 s while the
   tab is visible and online, skipped when the data is under 15 s old), `useRefreshOnReturn`, and
   `WATCH_STATE_STALE_EVENT` (raised by `markWatchStateStale` after the website's own writes) for
   an immediate re-read. In the installed app a pull down from the top (`usePullToRefresh`) runs
   the same loads by hand; it adds a trigger, and changes no timing or threshold above.
3. **No stale read overwrites a fresh write.** Marks, dismissals and their Undo cancel any
   in-flight watch-state read (`cancelWatchStateRead`, generation counter) before applying.
   The Shelf's full load, which a pull can start under a page in use, keeps only its lists and
   library when one of those happened while it was out (`watchWrites`). On a first visit, with
   nothing on the page yet, that load shows Up next once progress, the check-in and the resume
   points have all answered, ahead of the library (#1735), under the same `watchWrites` check;
   a change made before the library is in keeps that load's watched marks, added to what was just
   marked, since there were none before it. Over anything already shown, or
   when one of the three failed, it waits for the whole load.
4. Watch-domain invalidation clears `shelf:playback` along with progress and history.

### Desktop (desktop/) and Apple TV (tvos/)

Both use `WebsiteWatchTracker` (shared, `data/website/api`), so every rule in this section holds
for both; the desktop's `FetchWebsiteTracker` only wraps it for Compose. The Apple TV's
`FetchKit` drives it from its player (scrobble start, pause and stop; a resume point at most every
30 s between started and 80%) and merges its reads into Continue Watching with
`FetchWebsiteProgress.merge`, as the desktop does, on start, on a profile switch, on coming back
to the foreground and every minute while the app is open with the website paired or Trakt, Simkl
or MDBList connected (whatever screen shows: tvOS suspends an app it puts in the background, so
the poll stops there with it, which is what "while Home is shown" was guarding on the TV). The Apple TV's tracker reads playback and watch state but not lists (its
Library reads the website's lists, and Trakt's, apart from watch state), so a list the website
fails to load can't hold back its watch state. A finish is
shown at once from the local record (Next Up included); the
merge only adds the website's state to it, so a read landing before the stop can't take it back.
Both take the website's resume points and Next Up by the profile's watch progress source
(shared `effectiveProgressSource` and `playbackForSource` in `data/tracking/TrackingProgress.kt`):
with Trakt (or Simkl, or MDBList) connected and chosen, only its resume points and Next Up count, as on the
TV; the website's watched marks always do, and so do those of every connected tracker. Without a
tracker (or with the website chosen) the website is the source, as before. A Trakt, Simkl or MDBList
scrobble from the Apple TV goes by the IMDb id the title's page gave, so a title an addon knows by
its own id (`kitsu:`) scrobbles too. To Trakt an episode goes by Trakt's own numbering when the
addon numbers the show another way (anime above all), as the TV's `TraktEpisodeMappingService`
does, with the same shared rules (`data/repository/TraktEpisodeMapping.kt`: by title, else by
index in the season, else in the whole show; unchanged when both number it alike or no match is
sure): scrobbles, finishes kept for later and marks made by hand are mapped to Trakt's numbers,
and Trakt's resume points and watched episodes are mapped back to the addon's
(`remapTraktReads`) for the shows Continue Watching and Next Up use, so a mark and its Next Up
step land on the episode the viewer played. The desktop does the same
(`desktop/.../tracking/TraktNumbering.kt`, used by `TrackingState`), because its Trakt marks and
Next Up used to land on another episode for those shows: the addon's list is the open page's or
asked of the addons (a sync at start-up waits for them to load, up to 20 s), each show's two lists
are kept for six hours (the addon's only until the addons change), and at most 20 shows are mapped
back per read. A show no addon describes opens from a media server, which lists only the episodes
it has: that list is never used for the mapping. A finish or mark in its
outbox keeps the addon's numbers, and Trakt's beside them (`serviceSeason`, `serviceEpisode`) when
they were known then, so changing addons can't make it another episode; else (offline, usually) it
is mapped by the addons' list when it is sent, and while no addon can list the show
it goes on waiting, uncounted. Specials are in neither list and keep their numbers. A show whose lists can't be read keeps Trakt's numbers in that read, and is
asked for again with the next. AniList and MyAnimeList on the Apple TV and the desktop, as on the
TV, only hear a finished episode (a stop at 80%) and are never a watch progress source: they
change nothing above.

**Apple TV outbox.** A finish (a stop at 80%) that AniList, MyAnimeList, Trakt, Simkl or MDBList
didn't take is kept in the profile's folder (`outbox.json`, `tvos/kit/.../Outbox.kt` over the
shared `TrackingOutbox`), so it survives the app quitting, with the TV outbox's limits (200
entries, 20 attempts counted at most once an hour, 30 days from when it was kept): sent again when
the profile opens, every 15 minutes while it waits (at the poll's refresh, or the next playback
event when no poll runs), and after any scrobble that got through, as the account it was made
under (dropped unsent once another account is connected; waiting, uncounted, while signed out).
Trakt, Simkl and MDBList get it as a history entry with the stop's time (`sync/history`,
MDBList's `sync/watched`), Trakt's mapped by the episode list known when it is sent. The website's
own finishes and marks still wait in its tracker's queue above, not here. Marks made by hand to
Trakt, Simkl or MDBList are still dropped when they fail there (the desktop keeps them, below).

**"Resume from where?" on the Apple TV** (#1716), as the TV's `ResumeConflictPolicy`, only chooses
where one playback starts: the newest position still leads everywhere else, and nothing is written
or sent until that playback reports its own. The Apple TV keeps where it stopped each video itself
in `device-positions.json` beside `progress.json` (shared `data/history/ResumeChoices.kt`), since a
newer position from elsewhere replaces its own there; that file is never merged, synced or read by
Continue Watching, and a finish, a mark by hand or a removal takes the video out of it.

**Desktop outbox.** The desktop keeps the same outbox (`outbox.json` in the profile's folder,
`desktop/.../tracking/TrackerOutbox.kt` over the shared `TrackingOutbox`, sent by `TrackingState`),
with the same limits and account rule: a finish (a stop at 80%) for Trakt, Simkl, MDBList, AniList
and MyAnimeList, and for the first three also a watched mark made by hand, with its own time. A mark taken off again drops its waiting one;
an unmark that fails isn't kept. An AniList or MyAnimeList finish also waits when Simkl couldn't be
asked which anime it is (that is not "not anime"), and carries the sign-in's own id when the
service didn't give the account's name, so it is never sent to an account that may be another; one
whose sign-in goes while it is being sent goes on waiting. It is tried when the profile opens, every 15 minutes while
anything waits, and after a scrobble that got through. The website's finishes and marks wait in its
tracker's queue, as above. When `outbox.json` can't be written, the entries still wait in memory and
are still sent, and the app says so once until a save works again: until then a restart can lose
them, or send again what was already taken.

**Removing a card from Continue Watching on the desktop** hides it here at once and removes the
title's resume points, every episode's, from the paired website and every connected tracker,
whichever is the watch progress source. The removals go into the outbox at once but are only sent
after six seconds, the time Undo shows for (the TV's `CW_REMOVAL_UNDO_WINDOW_MS`): Undo drops them
and puts the card back (`WatchHistory.unhide`, unless the title was played again meanwhile), and
closing Fetch in that time sends them at the next start. A point saved more than 15 minutes (the
clock skew) after the removal stays.

**Removing a card from Continue Watching on the Apple TV** (`FetchKit.hideFromContinueWatching`)
does what the TV's `WatchProgressRepositoryImpl.removeProgress` does: the card goes at once
(`WatchHistory.hide`, whose removal time keeps every older resume point, the website's and the
trackers', out of the list here), and the title's resume points, every episode's, are removed on
the website (`WebsiteWatchTracker.forgetPosition`, which reads the website's points first so one
saved since the last read goes too) and on Trakt, Simkl and MDBList when connected
(`DELETE sync/playback/{id}`; MDBList's playback removal). One that can't go now (unreachable, a
server error) is kept in the outbox above and sent again; a retry removes only points dated up to
15 minutes (the clock skew) after the removal, so a point saved since by watching the title again
stays. A website removal kept for one website profile is dropped once another has the slot.
Removing a show's card there also writes the TV's Next Up dismissal
(`trakt_settings.dismissed_next_up_keys`, by the shared `NextUpDismissals` and
`SyncedNextUpDismissals`), so the show stays off Next Up on the profile's other devices, and one
written on the TV hides the show's Next Up here. The TV's rules hold: a dismissal hides a Next Up
card only, never something part watched; a later episode offered, the dismissed unaired episode
airing, playing the show or marking it watched, or Settings › Layout › Hidden from Up Next brings
it back. The Apple TV's progress doesn't keep the episode a card came from, so its dismissals
carry no seed and it never brings a show back for a moved seed alone (the later episode that
follows from one does). A dismissal or restore the website doesn't have yet counts at once, is
kept on disk and is sent again with each watch-state read.
The desktop does the same (`AppState.removeFromContinueWatching`, by the shared `NextUpHiding` both
use): removing a show's card, Next Up or part watched, writes the dismissal, a synced dismissal hides
the show's Next Up there, and Undo, playing the show, marking it watched or Settings › Layout ›
Hidden from Up Next takes it back. It goes up with the desktop's other settings, merged show by show
(`SyncSettingsBlob.mergeSharedSettings`), so one made on a TV meanwhile stays. Importing either list on the Apple TV
(`FetchKit.importAniList`, `importMal`), as the TV's import into its local marks does, only adds
watched marks (`mal:<id>:<episode>`) to the profile on that Apple TV, never resume points, Next
Up or anything on the website. The desktop's import (`AnimeTrackingState.import`) does the same, to
the profile on that computer.
On the Apple TV, which of the merged entries Continue Watching lists, and in what order, follows
the profile's synced Layout settings as on the TV (#1640): `show_unaired_next_up` (the
`layout_settings` copy the TV reads, on by default) keeps a Next Up episode that hasn't aired
in the list, marked as upcoming with its air date; off, it is left out. `continue_watching_sort_mode`
orders them, and its separate Upcoming row takes them out of Continue Watching into a row of
their own (`FetchKit.upcomingEpisodes`), as the TV's `splitUpcomingItems`. Both go through the
shared `WatchHistory.continueWatchingRows`, after the merge: they only choose what shows, never
what the progress holds, so the rules above are unchanged. An upcoming episode is never what a
title page's Play or Continue starts (no addon has it yet), and Home's ready check skips it.
A show that shuffles shows as on the TV's Home (`applyHomeShuffle`; #1639, the owner's go-ahead
given): caught up, it keeps a Next Up card in Continue Watching while it shuffles (within the
profile's Continue Watching window, until removed from Continue Watching, which holds until it is
watched again, even when a newly listed episode makes it a real Next Up again; the removal is
kept with the show's shuffle setting, not in the progress), and its
Next Up card names Home's own shuffled pick for the visit, which the card plays, once the show's
episodes are known (from its open page or the Next Up episode lookup). Both are made by the shared
`ShuffleContinueWatching` on a copy of the progress that `continueWatchingRows` reads and nothing
saves: the caught-up seed, the Next Up entry and every watched mark stay exactly as above, and the
pick is never scrobbled or marked until it is played. A picked card is not upcoming (the pick has
aired), and the ready check still skips a shuffling show's card.
On the Apple TV a show's title page with nothing to resume or continue still has a Play button
(#1544): the shared `NextToWatch` (`FetchKit.nextToWatch`) picks what it starts from the progress
and the page's episodes, as the TV's `nextToWatch`: a part-watched episode (resume), the Next Up
entry, the episode after the furthest watched (the profile's "next up from furthest" setting), else
the first episode ("Play S1 E1"); never one that hasn't aired, never a special unless the show has
only specials. It only reads the progress: nothing is marked, scrobbled or seeded until the episode
plays, so the rules above are unchanged. A Continue Watching card's Select plays its episode at its
resume point, as the TV's card does; **Start from beginning** (on the card, an episode row and the
title page) starts that one playback at 0 and changes nothing else (the next report sends the new
position as any playback does). **Remove** on a card waits six seconds for Undo before it calls the
same `hideFromContinueWatching` (18 with VoiceOver on, as six is too short to hear that it was
removed and reach Undo, #1755); leaving Home in that time removes it at once.
Home's New episodes row (`FetchKit.newEpisodes`, shared `NewEpisodes`) only reads Continue Watching's
Next Up cards that aired in the last week; it holds nothing of its own and plays as the card does.
A Continue Watching entry also keeps its episode's still (`episodeThumbnail`, from the episode
list it was recorded with) for the card; a merge that replaces the entry may drop it, and the
card then uses the open title's episode list or the show's art.
Both merge their media servers' resume points (Jellyfin, Emby, Plex) into Continue Watching with
`WatchHistory.mergeRemote` (the Apple TV with `FetchKit.refreshServerResume`, as Home opens): a
server's resume point wins only when newer, never brings back something finished here, and is
kept by `dropRemoteSources`, as the website's rules above don't cover servers.
A channel played on the Apple TV (`FetchKit.isLiveChannel`: one its Live TV tab listed, by the type
and id its channel lists handed out, so a movie under the same id is still a movie; or one opened
from anywhere else, Search, Home or after a restart, by the type it plays as: `channel`, or `tv`
playing the title itself, as a show under `tv` always plays an episode) keeps no resume point
and reaches none of the hooks above: `EpisodePlayback` doesn't record its progress or report its
start, pause or stop, so it is never scrobbled, queued, marked or put in Continue Watching, as the
TV skips a channel from its guide (`LiveTvChannels`). The TV's player checks it at each scrobble
(`emitScrobbleStart`, `emitScrobblePause`, `emitScrobbleStop`) as well as at each save, so a channel
whose addon calls it a movie isn't scrobbled as one, and an end of a live stream is a dropped stream
it reopens (`reconnectEndedLiveStream`), never a finished title. Only its screen time is counted
(`FetchKit.recordScreenTime`), which isn't watch state. A Jellyfin, Emby or Plex channel's stop is
also reported to its server (`reportToMediaServer`), only so the server closes the live stream it
opened; a stream with a `liveStreamId` is never marked played (`DeviceMediaServers.reportStopped`),
and Plex's sends no timeline for it, only the end of its transcode (`PlexServerClient.reportPosition`).
On the Apple TV the first merge after a profile opens also drops the resume points of any source
but the one in use (they may have been kept under another choice), and a tracker's read
overtaken by a disconnect, another account or a refused sign-in adds nothing: its resume points
leave. The Apple TV reads Trakt, Simkl and MDBList the same way (`FetchKit.pullTracker`, one
`TrackerSync` each, at most every five minutes); Simkl has no refresh token, so a 401 from it
signs the profile out of Simkl at once. MDBList is read through the desktop's sync client, moved
to shared code (`data/mdblist/sync/MdbListSync.kt`) for both: its resume points at 80% or past
(`MDBLIST_COMPLETION_PERCENT`, as on TV and the desktop) and those in a show or season dropped on
MDBList stay out, and only titles with an IMDb id are taken in. Its history doesn't say when each
was watched, so it seeds no Next Up of its own, as on the desktop; the Apple TV doesn't keep the
desktop's journal cache and reads the whole history each time. The source is worked out when a read is applied, from the
profile's choices as they are then (a sync during the read may have changed them), and again for
a tracker found signed out (a refused scrobble or mark signs it out between refreshes), so its
resume points leave at the next refresh. A tracker that has just become the source (the chosen
one disconnected, or the choice changed) was last merged without its resume points, so it is
read again at the next refresh rather than up to five minutes later.

Uses the shared projection and edits. A finished stop that fails is kept in memory and sent
before each read as a dated watch with `replay: true` (lost if the app quits first). It is kept
for the website profile the stop went to (else the one in the slot when it was sent), so a sync
that gives the slot to another website profile while the stop is out can't send its retry there
(#1547). Two finishes of a title that both fail are two plays: a finish doesn't replace an
earlier finish still waiting, only a mark or unmark made by hand replaces what waits (#1547).
A resume point (`savePosition`) goes up in the order it was saved, and a pause or stop waits
for the title's point still on its way before it is sent: a save landing after the stop would
move the resume point back, or bring one back after the watch the stop recorded, which the
server's late-save guard (rule 4) only refuses at 80% and past (#1547).
A film the website has watched since its resume point here was saved (`movieWatchedAt`, the
website's clock allowed to be up to 15 min behind this device's) leaves Continue Watching in
`FetchWebsiteProgress.merge`: a stop between the website's 80% and this device's own 90% records
the watch there while the point stays here, and a film has no Next Up to replace it. A point
saved after that watch (a rewatch) stays, and an episode is left to Next Up (#1547). On the Apple
TV each profile keeps its own tracker, and so its own queue, for as long as the sign-in lasts
(by slot and website profile), so a stop still waiting when another profile opens is sent the
next time its own profile is open; and a stop goes through the tracker of the profile that
played, even when another profile opens before it is sent.
`scrobble` answers whether the write landed: true when the website took it or when it is a failed
finish kept in the queue, false otherwise (a pause or a stop short of 80% that failed is not kept).
The player ignores the answer.
An import into the website, the Apple TV's (`FetchKit.writeImport`, used by every import source,
Stremio's included) and the desktop's (`HistoryImportState`, #1704), sends marks through
`setWatched` with their own time (`dateUnknown` when there is none) and each resume point as a
`PUT /playback` (`WebsiteWatchTracker.importPosition`). It isn't a pause: `/scrobble/pause` answers
404 unless the title is playing, and would pause it where it is. A mark counts as imported when the
website took it or it waits in the queue below, a point only when the website kept it (it answers
`playback: null` when a finish just recorded stands instead); anything else counts as failed. Neither import starts from a website it couldn't read again, and the desktop's stops
writing to a tracker whose account changes while it runs, a request sent again after a 401 included.
Into Trakt, Simkl or MDBList it sends marks up to 50 to a request
(`TrackerImportTarget`), as those services limit how often they are written to. Every import plans
by the shared `planTrackingImport`: it only adds, and keeps whichever resume point is newer.

A mark or unmark made by hand (`FetchWebsiteTracker.setWatched`) shows at once and goes into the
same queue when the website doesn't take it (#1523): a mark with its own time and `dateUnknown`,
not as a replay, and with a `clientWriteId` made when the write was created and sent on every
attempt of it (#1532), so a retry after a lost answer is answered by the server rather than
counted again; an unmark as the matching `DELETE`. A title holds **one** waiting write, the last
thing done to it, except that several failed finishes (above) each wait as their own play. Every read lays the waiting writes over what the website says (`withUnsent`), so
the minute poll doesn't undo them on screen, and they are sent before the read. An answer that
means "never" (a 4xx other than 401, 408, 425, 429 or a locked profile) drops the write, and the
website is read again so what it holds shows; anything else keeps it. Each write carries the website
profile it was made for, and is dropped unsent if that profile has left the slot since. Writes go
up one at a time, so a newer one to a title can't be overtaken by an older one already on its way.

On the Apple TV a mark or unmark made by hand (a movie, an episode, a season, or every episode up
to one; from a title's page, or from the Library's menu and Select, which mark a show's aired
episodes through `FetchKit.setLibraryWatched`) goes through `FetchKit.setWatched`: it shows at once from `WatchHistory.setWatched` (Next
Up steps on as after a finish), then only the titles whose mark changed go to the website through
the tracker of the profile that made it, the same `WebsiteWatchTracker.setWatched` as the desktop
(and so its queue), and, with Trakt, Simkl or MDBList connected, to its history (`sync/history` or
`sync/history/remove` on Trakt and Simkl, `sync/watched` or `sync/watched/remove` on MDBList), by
the IMDb id the title's page gave. Each tracker's writes go one
batch at a time in the order the marks were made (so a quick mark then unmark can't land the other
way round), each title on its own (one that fails doesn't stop the rest). A tracker's write
that fails is dropped, as the desktop's is, and one still queued when its tracker is signed out
(or connected to another account) is dropped unsent rather than written to the account connected
now. While one is queued or on its way that tracker's read
waits, and a read that a mark made by hand for it overtook isn't merged (the merge only adds
watched marks, so it would bring an unmark back); it is read again on the next refresh.
**Mark as watched on…** (a movie or an episode; `FetchKit.setWatchedOn`, the Android TV's) is the
same path with a time: the shared `watchedAtFor` (each video's release date at noon UTC, a day
picked at its local noon, or now with the website told the date is unknown; never in the future)
goes to the website as the mark's `watchedAt` (`dateUnknown` for an unknown date) and to Trakt's
and Simkl's `sync/history` as `watched_at`; MDBList, which takes no time, gets now. On the Apple TV
itself it counts as a mark made now, as any mark by hand: `WatchHistory.setWatched` is unchanged.

## Known limits (accepted, not bugs)

- A Trakt play can count twice if only the TV's own Trakt call fails and the outbox replays it
  while the website's Trakt push also succeeded.
- Right after finishing, Next Up can show for a moment without the next episode's artwork while
  metadata loads.
- The TV keeps polling while a screen collects website state, including on a backgrounded app
  that keeps the flow alive.
- Media-server items (`srv1` ids) never reach the website; they stay on the device. On the Apple
  TV and the desktop (`ServersState.mirrorWatched`, `playedStates`) a mark made by hand on one goes to its server (Jellyfin and Emby `PlayedItems`, Plex
  `/:/scrobble` and `/:/unscrobble`), and opening one takes the server's played state into the
  marks (`ServerUserStateProjection` on the TV). A mark made by hand on a catalog title goes to
  each server's copy of it too, found by IMDb id as its sources are (`DeviceMediaServers.mirrorPlayed`,
  the TV's `ServerWatched.mirror`); one a server doesn't take is left as it is there.
- The website's profile PIN token lives 11 h in memory on the TV; after it expires a locked
  profile shows nothing until the PIN is entered again.
- The desktop's and the Apple TV's queue of unsent website finishes, marks and unmarks is in
  memory only: lost if the app quits first. Both keep Trakt, Simkl and MDBList finishes and their
  Continue Watching removals in an outbox on disk, and their AniList and MyAnimeList finishes
  too; the desktop also keeps watched marks made by hand, the Apple TV doesn't. Neither keeps an
  unmark that fails.
- A Continue Watching removal the Apple TV or the desktop replays later removes a resume point saved within 15
  minutes after it (the clock skew), even one saved by watching again in that window.
- Holds on the TV are in memory: after a restart, a waiting mark or unmark shows its old state
  until the outbox's first drain (at start-up) holds it again.
- A Trakt history import (Settings › Tracking › Import) on the desktop and the Apple TV copies
  episodes by Trakt's numbers, unmapped.
- On the desktop, an unmark made on the website doesn't remove the desktop's own local watched
  mark.
- A backup restored on the Apple TV (#1631) adds its resume points and watched marks to the
  profile's progress on that Apple TV only (`TvBackupFormat.mergeProgress`: the newer point per
  title wins, and nothing finished or caught up here since comes back). Nothing is sent to the
  website or a tracker for them, and their reads still merge over them as above. Resume points
  read from a tracker and Next Up cards aren't in a backup.
- On the desktop and the Apple TV, a resume point removed on the website stays in Continue
  Watching here until it is replaced or watched: `FetchWebsiteProgress.merge` adds and updates
  but never removes, so a failed or partial read can't take a title away either. The one thing
  it removes is a film's point the website has watched since (above), which a read only shows
  once the watch is there.

## Where it lives

- API: `web/apps/api/src/routes/{scrobble,playback,watch,series}.ts`, `src/lib/{playback,watch-event,series-progress}.ts`
- Website: `web/apps/web/src/sw.js`, `src/api/runtime.ts`, `src/pages/{ShelfPage,DiscoverPage}.tsx`,
  `src/hooks/{useRefreshWhileVisible,useRefreshOnReturn}.ts`, `packages/shared/src/api-cache-routes.ts`
- Shared (TV + desktop): `shared/src/{commonMain,jvmMain}/kotlin/com/fetch/tv/data/website/*`,
  `shared/.../domain/model/WatchProgress.kt`
  and the timestamps they read and write: `shared/src/*/kotlin/com/fetch/tv/core/util/IsoTime*.kt`
  (`fetchWebsiteTimestamp`, `addedAt`, a pending watch's `watchedAt`). On Android and desktop
  these are the java.time calls they always were; `IsoTimeParityTest` holds the tvOS versions to them.
  `PendingWebsiteWatches` keeps its watches in `core/util/Concurrency.kt`'s `ConcurrentMap`, a
  `ConcurrentHashMap` on Android and desktop as before; `applyTo` removes entries while it walks them.
- TV: `app/src/main/java/com/fetch/tv/data/website/{FetchWebsiteTracking,FetchWebsiteTrackingRepository,PendingWebsiteUnwatches}.kt`,
  `app/.../core/tracking/{ScrobbleOutbox,TrackingScrobbleCoordinator,TrackingWrites}.kt`,
  `app/.../data/repository/WatchProgressRepositoryImpl.kt` (manual marks and unmarks),
  `app/.../ui/screens/home/HomeViewModelContinueWatching.kt`
- Continue Watching's unaired and Upcoming rules (TV layout settings, shared):
  `shared/src/commonMain/kotlin/com/fetch/tv/data/history/WatchHistory.kt` (`continueWatchingRows`),
  read on the Apple TV with `shared/.../core/sync/SyncedLayoutSettings.kt`, and its shuffle cards,
  `shared/src/commonMain/kotlin/com/fetch/tv/data/history/ShuffleContinueWatching.kt` (with the
  Apple TV's `tvos/kit/.../Shuffle.kt`)
- Next Up dismissals: `shared/src/commonMain/kotlin/com/fetch/tv/data/local/NextUpDismissals.kt`
  (the TV's rules), and for the Apple TV `shared/.../core/sync/SyncedNextUpDismissals.kt` and
  `tvos/kit/.../NextUpDismissing.kt` (`FetchKit.hideFromContinueWatching`, `hiddenNextUp`, `restoreNextUp`);
  for the Apple TV and the desktop `shared/.../data/history/NextUpHiding.kt`, and the desktop's `AppState.restoreNextUp`
- The Apple TV title page's Play pick: `shared/src/commonMain/kotlin/com/fetch/tv/data/history/NextToWatch.kt`
  (`FetchKit.nextToWatch`, read by `tvos/Fetch/DetailView.swift`)
- Desktop and Apple TV: `shared/src/commonMain/kotlin/com/fetch/tv/data/website/api/WebsiteWatchTracker.kt`
  (the tracker, its bodies and the progress merge), the desktop's wrapper
  `desktop/src/main/kotlin/com/fetch/desktop/website/FetchWebsiteTracking.kt`, and the Apple TV's
  `tvos/kit/src/appleMain/kotlin/com/fetch/tv/kit/FetchKit.kt` (playback hooks, `refreshWatchState`,
  `pullTracker`, `TrackerSync`) with `Trackers.kt`, `Trakt.kt`, `Simkl.kt` and `MdbList.kt` beside it,
  MDBList's sync client shared with the desktop, `shared/src/commonMain/kotlin/com/fetch/tv/data/mdblist/sync/MdbListSync.kt`,
  and the progress-source rules they share, `shared/src/commonMain/kotlin/com/fetch/tv/data/tracking/TrackingProgress.kt`
  (the Apple TV's player calls the hooks from `tvos/Fetch/EpisodePlayback.swift`, which skips them for a Live TV channel),
  the Apple TV's outbox `tvos/kit/src/appleMain/kotlin/com/fetch/tv/kit/Outbox.kt` over the shared
  `shared/src/commonMain/kotlin/com/fetch/tv/data/tracking/TrackingOutbox.kt`, the desktop's
  `desktop/src/main/kotlin/com/fetch/desktop/tracking/TrackerOutbox.kt` and `TrackingState.kt` over the same (with `TraktNumbering.kt` and
  `AnimeTrackingState.kt` beside the outbox), and the Trakt episode mapping
  `shared/src/commonMain/kotlin/com/fetch/tv/data/repository/TraktEpisodeMapping.kt` (the TV's
  `TraktEpisodeMappingService` uses it too)

## Tests that guard it (run all of them after any change here)

```bash
cd web/apps/api && npx vitest run src/routes/scrobble.test.ts src/routes/playback.test.ts src/routes/watch.test.ts src/routes/series.test.ts src/lib/playback.test.ts src/lib/watch-event.test.ts
```

```bash
cd web/apps/web && npx vitest run src/sw.test.ts src/pages/ShelfPage.test.tsx src/hooks src/api
```

```bash
./gradlew :shared:jvmTest --tests '*FetchWebsite*' --tests '*PendingWebsite*' --tests '*WatchProgress*' --tests '*IsoTimeParity*' --tests '*WatchHistory*' --tests '*NextUpDismissals*' --tests '*NextUpHiding*' --tests '*ShuffleContinueWatching*' --tests '*NextToWatch*' --tests '*TrackingOutbox*' --tests '*TraktEpisodeMapping*' --tests '*TraktReadRemap*'
```

```bash
./gradlew :app:testDebugUnitTest --tests '*FetchWebsite*' --tests '*ScrobbleOutbox*' --tests '*WatchProgressRepository*'
```

```bash
./gradlew :desktop:test --tests '*FetchWebsite*' --tests '*TrackerOutbox*' --tests '*TrackingState*'
```

```bash
./gradlew -Pfetch.desktopOnly=true :tvos-kit:tvosSimulatorArm64Test   # macOS only; CI runs it in .github/workflows/tvos.yml
```
