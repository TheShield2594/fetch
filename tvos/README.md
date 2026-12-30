# Fetch for Apple TV

The Apple TV 4K app (plan: [`plans/026-apple-tv-build.md`](../plans/026-apple-tv-build.md)).
It's a SwiftUI app over the same Kotlin code as the Android TV and desktop apps: Home, Search,
detail pages, sources ranked by your Stream Selection rules, and playback (MP4, HLS, MKV and
more), with profiles and sync from your Fetch website.

It isn't on the App Store. You install it yourself, signed with your own Apple ID.

## Install it

1. Get `Fetch-<version>-tvos.ipa`:
   - from a [release](https://github.com/TheShield2594/fetch/releases), or
   - from the **Apple TV** workflow's run in Actions (the `fetch-tvos-ipa` artifact). Every branch
     that changes the app has one.
2. Install it with one of these. Both sign it with your Apple ID.
   - **[Sideloadly](https://sideloadly.io)** (macOS or Windows): pair the Apple TV with your computer
     (Apple TV: Settings › Remotes and Devices › Remote App and Devices), choose the Apple TV in
     Sideloadly, drop in the IPA, sign in with your Apple ID and start.
   - **[ATVLoadly](https://atvloadly.com)** (runs on a server or NAS on your network): add the IPA
     and your Apple ID in its web page. It signs the app again before it expires, by itself.

### How long it lasts

- **Free Apple ID:** the signature lasts 7 days. After that the app won't open until you install it
  again. ATVLoadly does that for you; with Sideloadly, install again each week. A free Apple ID
  can also only have a few apps signed at a time.
- **Paid Apple Developer account:** the signature lasts a year.

Your profiles, addons, progress and sign-in are kept when you install again over the old app.
Deleting the app deletes them (sign in again and the website brings them back).

### Top Shelf

`Fetch-<version>-tvos-topshelf.ipa` (in the same artifact) is the same app with a Top Shelf
extension. With Fetch in the top row of the Home Screen, the shelf above it shows your **Continue
Watching**. Selecting an item opens its page in Fetch, and Play starts it where you stopped.

- It shows the cards of the profile that was open last.
- Its art is what Home's cards show.

It needs a **paid Apple Developer account**. The extension is a second app with its own App ID,
and the two share an App Group (`group.com.fetch.tv`). A free Apple ID gets only a few App IDs a
week and can't always make the group. The plain IPA is one app and works with any Apple ID.

## Sign in to your Fetch website

On first start Fetch offers to sign in. It shows a code and a QR code: confirm it at
[watchfetch.tv/link](https://watchfetch.tv/link) (or by scanning) while signed in to your Fetch
website, or choose **Enter the website's address** to pair with it directly. Later, sign in or
out in **Settings**.

Once signed in, as on the Android TV app:

- **Profiles** are your website's, with their PINs. The PIN is checked by the website, then
  trusted on this Apple TV for 11 hours; offline, the last PIN entered here still works.
  **Settings › Manage profiles** adds, edits and deletes them on the website, as the Android
  TV's Manage profiles: name, colour, whose addons it reads, kids mode, the age limit and unrated
  titles, a kids profile's daily screen time, bedtime and what happens at the limit, and its PIN
  (set from the profile itself; changed, removed or the profile deleted with the current PIN).
  The website decides who may: a kids profile can't add a profile or loosen a limit, and the
  last grown-up profile stays one.
- A profile's page there also has the Android TV's **Copy settings** (another profile's synced
  settings, once, and if you choose the API keys this one lacks; addons, the Home layout, hidden
  titles, history, library and the PIN stay as they are) and **Viewing activity** (what it finished
  or stopped part way through, newest first). A kids profile's has **Approved titles only** and
  its **Always allowed titles**. With the main profile open, hold Select on a poster for **Parental
  limits for this title**, which allows it for a kids profile whatever its rating. From another
  profile, another's activity, and changes to a profile with limits, ask for the main profile's PIN
  when it has one. A profile with a PIN of its own must have been opened with it here first.
  The Android TV's per-title "hidden" list stays on that TV, so it isn't offered here.
- **Addons** are each profile's list on the website (a profile set to use the main profile's
  addons uses those). Adding, removing, reordering or disabling them here goes back to the
  website; a disabled addon stays in the list under **Disabled**, to enable again. When
  the main profile has a PIN, a profile using its addons keeps the list it has here, and the
  Addons tab offers **Enter <main profile>'s PIN** to sync it; the main profile still asks for its
  PIN on the profile picker after.
- **Addon health** (Addons tab): each addon's median response time, failure rate, last success and
  last error over its last 50 requests, worst first or sorted your way, as on the Android TV.
  Selecting one that keeps failing offers to disable it. Kept on this Apple TV only.
- **Home** follows the profile's Home layout from the website: row order, names and hidden rows.
  **Settings › Home rows** lists every row (the addons' catalogs, the profile's Home folders and
  the built-in Live now, Watchlist and New episodes) with a switch for each, as the Android TV's
  Customise Home: a row turned off stays off Home on the Android TV and the website too, and one
  hidden there shows as off here. Hold Select on a row to move it up or down, or to pin it to the
  top of Home on every device of the profile (also under Hold Select on a row's **View all** on
  Home). While the profile follows its addons' order, folders and built-in rows move past a whole
  addon's catalogs at a time and the catalogs stay.
  **View all** under an addon's row pages through the whole catalog, and its **Genre** menu
  narrows it to one of the genres the addon declares, as the Android TV's See all. **Year**,
  **Rating**, **Sort** and **Hide watched** narrow and reorder the titles loaded so far.
  With more than one kind of title on Home, a filter above the rows shows All, Movies, Shows (and
  Anime, with anime catalogs). The choice is saved to the profile on the website, where the
  Android TV reads it too; collections show under All only.
- **The hero** above Home's rows shows the focused title as the Android TV does: its backdrop
  behind the whole screen, its logo (or name), year, runtime, genres, IMDb rating and plot. A
  card whose catalog has no backdrop or plot gets them from the title's page once focus rests on
  it, along with its age rating. With **Show on hero** on in the website's MDBList settings (and an
  MDBList key), MDBList's ratings show beside the age rating in place of the IMDb rating.
  **Hero section** in the website's Home layout settings turns it off; a kids profile has none.
  With **Full-screen hero backdrop** turned off there, the backdrop fills only the hero's band at
  the top right instead of the whole screen.
  With the website's focused-card trailer setting on (it plays in the hero), the focused card's
  trailer plays behind the hero once focus rests on it, muted unless that setting turns sound on;
  it stops when focus moves or you leave Home.
- **Spotlight:** while Continue Watching is empty, Home opens on a row of six wide cards from
  its first three catalog rows (titles with a backdrop and logo first, none you've watched). The
  pick changes once a day, and while focus rests on the row it moves to the next card every ten
  seconds (not with Reduce Motion, VoiceOver or Switch Control on, nor once you've moved along
  the row yourself).
- **Ready tonight:** a green dot marks a Continue Watching card whose best source is a cached
  debrid copy found in the last day, so Play starts it at once. Watchlist movies (Trakt's, else
  MDBList's, else the website's) that are ready get a **Ready tonight** row under Continue
  Watching, with a line under its title saying what it is. While Home is open, the Apple TV asks the addons about up to six titles at a time
  in the background, each at most every twelve hours, so the picks stay fresh.
- **Best match preview:** a title page names the file Play starts under its buttons ("4K · DV ·
  Atmos · Cached"). A pick found in the last day shows at once; otherwise the page asks the
  addons after eight seconds, or three with Play focused, so a page you only pass through asks
  nothing. Once the addons have answered, a part-watched movie's Sources button says how many
  sources there are ("Sources (12)"), or that every one was ruled out by your stream rules. The
  website's "Show the pick on the Play button" setting turns it off, and with it
  the background check above (as does "Check what's ready in the background").
- **Not interested:** hold Select on a poster in an addon's row, View all, Discover, Search or
  More like this, and choose Not interested to stop the title coming back there. **Settings › Hidden
  titles** brings one back, and **Hide watched titles** leaves watched movies and finished shows
  out of Home's addon rows and View all. Continue Watching, the library and your lists keep
  them. Both follow the profile through the website, as the Android TV's do.
- **Watch progress:** what you play is sent as it plays, and finishing something records the
  watch. Continue Watching and Next Up take the website's state on start and every minute.
- **Play on a title page:** a show with nothing to resume or continue still has Play, named for
  the episode it starts ("Play S1 E1", "Next S2 E4"), picked as the Android TV picks it (the
  shared `NextToWatch`): never an episode that hasn't aired. When a title or episode has a resume
  point, hold Select on Play, the episode or the Continue Watching card for **Start from
  beginning**. Episode rows show a bar for how far you got.
- **Continue Watching cards** play their episode at once from where you stopped. Hold Select for
  Go to details, Start from beginning, Add to queue and Remove; Remove can be undone for six
  seconds.
- **Poster menu:** hold Select on a poster on Home, View all, Discover or More like this for Go to
  details, Manage lists (the website's watchlist and lists, Trakt's and MDBList's), Mark as watched
  or unwatched, Rate and Not interested. Play/Pause on a Home poster starts it (Best match).
  A Simple profile has no menu.
- **Rating:** with Trakt or Simkl connected, **Rate** on a title's page (and in the poster menu)
  gives it a score from 1 to 10 on both, or removes it; the button shows your rating. A profile
  with an age limit or kids' rules can't rate.
- **Studios and networks:** a title's page shows its networks and studios (with TMDB); each opens a
  page of their popular and top rated movies and shows.
- **Read more** opens a long synopsis in full.
- **Built-in rows:** Home shows the Android TV's **Watchlist** (your watchlist, newest first:
  Trakt's, else MDBList's, else the website's; left out while that Trakt or MDBList watchlist has
  its own row) and **New episodes** (shows you follow with an episode out in the last week that
  you haven't watched, saying when it aired; Select plays it) ahead of the catalogs until you
  move them in **Settings › Home rows**. Hold Select on
  a catalog row's View all and choose **Show as a Top 10 chart** to show its first ten titles with
  their places; the button under the chart turns it back. Kept per profile on this Apple TV, as the
  Android TV keeps them (the website's Home layout doesn't carry them); a kids profile has them only
  with "approved titles only".
- **Episode menu:** hold Select on an episode for Start from beginning, Mark watched, **Mark as
  watched on…** (its release date, a day you pick, or an unknown date; also on a movie's Mark
  watched), Mark watched up to here and **Open episode comments** (Trakt's). A show's page has a
  **Ratings** section of its episodes' IMDb ratings, a season at a time, when the build has the
  ratings services (below) and the profile's synced "Episode ratings" shows them.

- **Season menu:** hold Select on a season for Mark it watched or unwatched, **Mark season as
  watched on…** (each episode's release date, a day or an unknown date) and **Mark previous seasons
  as watched**.

- **Parental controls:** a profile's age limit hides titles above it everywhere (Home, search,
  catalogs, lists, Continue Watching, and a title's page). A title's rating is its addon's, else
  TMDB's, with the profile's TMDB key; without a key, or for a title TMDB doesn't rate, it counts
  as unrated, which the profile's "allow unrated" decides. A kids profile follows its rules from
  the website: approved titles (their own rows, and the only titles with "approved titles only"),
  the daily screen time and bedtime (counted on this Apple TV), stopping at the limit or after
  the title, and the cap on episodes autoplayed in a row. At the limit, a parent (with the main
  profile's PIN, when it has one) can add 15 or 30 minutes or lift the limits until midnight.
  When the main profile has a PIN, a kids profile or one with an age limit needs that PIN to open
  the **Settings** and **Addons** tabs, and so to switch profile, sign out, connect or disconnect
  a tracker or configure from a phone, as on the Android TV. The tab shows **Enter <main
  profile>'s PIN**; once entered, it stays open while you're on Settings or Addons, and locks
  again when you go to another tab, open another profile, or leave the app.

- **Library** (its own tab) has the Android TV's tabs. **Watchlist**: the profile's watchlist on
  the website, its Trakt and MDBList watchlists and Simkl's Plan to watch (a choice of them when
  there are several). **In progress**: what it started on this Apple TV and didn't finish, with
  how far in. **History**: what it watched here, newest first, by month. **Lists**: its other lists on the
  website, Trakt, MDBList and Simkl (Watching, On hold, Completed, Dropped) while connected. A
  tab shows as a poster grid, by type (all, movies, shows), watched or not, in the list's own
  order or sorted by when added, release year or title, as on the Android TV. Hold Select on a
  poster for **Go to details**, **Mark as watched** (or unwatched: a show's aired episodes, as
  its page does) and **Remove** (off the list, or off Continue Watching for a title in
  progress; Simkl asks first, as taking a title off its lists clears its history there).
  **Select** chooses several titles at once to remove, mark watched, **Add to list** or **Move
  to list** (onto the website's, Trakt's or MDBList's lists or Simkl's Plan to watch; Move isn't
  offered on Simkl's lists, which ask before each removal). **Upcoming** opens the Calendar tab. The Library reads its
  lists again when you come back to it, so a change made on a title's page, pairing, another
  profile or a tracker connecting shows at once.
  **Manage lists** (while paired, or while Trakt or MDBList is connected) creates the
  profile's lists there, and edits, deletes or (Trakt's) puts them in order: a name, a
  description on the website and Trakt, and who can see it (the website's are private to the
  profile; Trakt: private, anyone with the link, friends or public; MDBList: private or public).
  Only MDBList's own static lists can be changed, and the website keeps its watchlist and
  collection. Home and the Library show each change at once.
  A profile without the Fetch website keeps lists of its own on this Apple TV, as the Android
  TV's local lists: Manage lists makes, edits, orders and deletes them (private, with a
  description), the Library shows them, and a title's page puts titles on them.
  While paired, a title's page has **Watchlist** and **Lists** buttons for the website's own
  watchlist and lists too (named "Fetch Watchlist", "Fetch Lists" when Trakt or MDBList show
  theirs): titles go on and off them as on the Android TV. Smart lists fill themselves on the
  website, so they aren't offered.

- **Cast pages.** A title's page lists its directors, writers and cast; each opens their page
  from TMDB, with the profile's TMDB key from the website, as on the Android TV: photo, when and
  where they were born (and died) and their age, biography, then **Known for** (their best-known
  released titles), their movies and their TV shows (released newest first, then announced,
  each with the year and their role; appearances as themselves and on talk shows left out).
  For someone known for directing or writing the rows are their work behind the camera. A title
  opened from there is found by its IMDb id.

- **Search** asks every addon catalog that takes a search, and each library you picked on your
  media servers, and merges the answers, as on the Android TV (a title on your server and in an
  addon shows once, with both as its sources): a **Top result**, then one row each for movies, series and any other type, each
  title once however many addons found it, best match first (how closely its name matches, how
  many addons found it, where they put it). **All / Movies / Series / In my library** narrow
  them ("In my library": titles on the profile's website, Trakt, Simkl or MDBList lists). A
  **People** row (with the profile's TMDB key and TMDB on) opens cast pages. While you type,
  tvOS's search field offers titles to complete it with, from the first addon that searches;
  before you type, **Recent searches** (kept for each profile on this Apple TV, at most eight;
  hold Select on one to remove it, or **Clear history**) search again. Dictation works as in any
  tvOS search field.

- **Shuffle.** When the profile's Layout settings turn on the Shuffle button for shows, a show's
  page has **Shuffle**: it picks an episode from those not watched yet, or from all of them,
  never the same one twice until every other has come up. Playing it keeps shuffle on for that
  show, so its Play button is a new shuffled episode on every visit (a part-watched one is
  continued first), until **Stop shuffle**. Its Continue Watching card on Home shows a shuffle
  badge, and says **Shuffle** in place of the next episode. In the player, Up Next goes on to another shuffled
  episode rather than the next one. As on the Android TV.

- **Calendar** (its own tab) shows the upcoming episodes of the series the profile follows, by
  the day they air (14, 30, 60 or 90 days ahead), and what aired in the past week, from the
  Fetch website's calendar as on the Android TV: air times, premiere and finale badges, and a
  button to mark what has aired watched or not, as the title's page would. A profile without
  the website gets one worked out here, as on the Android TV: the 30 series it watched most
  recently on this Apple TV, each one's next episode and the past week's from TMDB (with the
  build's TMDB key, `TMDB_API_KEY`, or the profile's).

- **Collections** from the website show on Home as the Android TV shows them: each a row of
  its folders' tiles (cover, emoji or name, in the folder's shape), pinned ones above the
  catalogs. A folder opens to a tab for each source, and "All" for them together, paging as
  you scroll. Sources: addon catalogs (an addon that isn't installed is read from its address),
  website lists, Trakt lists, and TMDB lists, collections, companies, networks, people and
  Discover filters (with the profile's TMDB key). A local list from another device can't be
  read here, and an addon switched off for the profile isn't read. Home reads the collections
  again when the app comes back to the foreground, so an edit on the website shows then.

The synced settings pages (**Settings › Layout, Details, TMDB, MDBList ratings, Anime Skip,
Tracking**, and Playback) change the profile's settings on the website, as the Android TV's do.
Without a website, Playback, Layout, Details, TMDB, MDBList ratings and Anime Skip are kept on this
Apple TV for the profile (once signed in, the website's are used instead), and Tracking isn't
offered. TMDB, MDBList
ratings and Anime Skip each take an API key (or Client ID) typed here: signed in, it's saved for
the profile on the website, where its other devices read it; without a website it stays on this
Apple TV, so TMDB's details, artwork, Discover and cast pages work without one.

**Layout › Poster card** follows the Android TV's card **Width** (Balanced is the size posters always
had here; grids fit more or fewer across) and **Corner radius** (Theme keeps tvOS's own card; a
Simple profile keeps its big cards). **Layout › Tab bar** shows or hides the Discover and Library
tabs, the Android TV's sidebar switches. Its switch to start with the sidebar collapsed has no
counterpart: tvOS hides the tab bar by itself.

Not yet on Apple TV: the Android TV's settings with no Apple TV page (badge packs).

## Trakt

**Settings › Trakt › Connect Trakt** shows a code: enter it at
[trakt.tv/activate](https://trakt.tv/activate), or scan the QR code. Each profile connects its
own Trakt account. While connected:

- What you play scrobbles to Trakt as it plays; finishing it records the watch there. An anime
  episode an addon numbers its own way goes to Trakt by Trakt's numbering, as on the Android TV.
  A finish Trakt (or Simkl, MDBList, AniList or MyAnimeList) couldn't take is kept on the Apple TV
  and sent again later, even after the app quits.
- **Remove from Continue Watching** also removes the title's resume points from the website and
  Trakt, Simkl and MDBList, as on the Android TV; one that can't go now is sent again later.
- Continue Watching takes Trakt's progress and Next Up when Trakt is the profile's watch
  progress source (Settings › Tracking here, on the Android TV app or the website; Trakt is the
  default). Trakt is read on start, after connecting, and every five minutes after that.
- Home shows the profile's Trakt watchlist and its lists (up to 20) as rows, before the addons'.
  They're read at most every five minutes (a minute after Trakt couldn't be reached).
- A title's page has **Watchlist** and **Lists** buttons to add it or take it off, read from and
  written to Trakt.

Without connecting, a title's page still shows **More like this** and the most liked
**Comments on Trakt** (spoilers hidden until opened) for titles with an IMDb id. **"More like
this" from** in the profile's Trakt settings on the website picks where More like this comes
from: Trakt, TMDB or Simkl (Simkl once connected here; TMDB with TMDB and its More like this on).

**Mark watched** (a movie's button, a season's button, or an episode's menu, which also marks
every episode up to it, earlier seasons included) works without Trakt; it goes to the website when paired and to Trakt
and Simkl when connected.

The IPA has Trakt only when it was built with a Trakt client id (`TRAKT_CLIENT_ID`, below).

## Simkl

**Settings › Simkl › Connect Simkl** shows a PIN: enter it at
[simkl.com/pin](https://simkl.com/pin), or scan the QR code to open that page. Each profile
connects its own Simkl account, alongside Trakt or instead of it. While connected, what you play
scrobbles to Simkl, Mark watched goes to its history, and Continue Watching takes Simkl's progress
and Next Up when Simkl is the profile's watch progress source (or the only tracker connected); its
watched marks always count. Simkl is read on start, after connecting, and every five minutes after
that.

Simkl's lists (Watching, Plan to watch, On hold, Completed, Dropped) are in the Library, as on the
Android TV app. A title's page has a **Simkl** button (named for the list it's on) that moves it to
another: a movie to Plan to watch or Dropped, a show to any but Completed, which Simkl fills as
it's watched. **Remove from Simkl** asks first: Simkl takes it off its lists by clearing its watched
history and rating there too. Titles need an IMDb id for this.

The IPA has Simkl only when it was built with a Simkl client id (`SIMKL_CLIENT_ID`, below).

## MDBList ratings

A title's page shows MDBList's ratings (IMDb, Rotten Tomatoes, Metacritic and the rest) under its
details when the profile has them on. **Settings › MDBList ratings** turns them on, picks the
providers (hold Select on one to move it up or down; the first three that are on show in Home's
hero with **Use ratings on hero**) and takes the MDBList API key, as on the Android TV; signed in,
they're the profile's on your Fetch website (the key syncs encrypted), so a change on the Android
TV or desktop app shows here too. Ratings are read once per title per session; a
title without an IMDb id, or MDBList being unreachable, just shows none.

## MDBList lists

**Settings › MDBList › Connect MDBList** shows a code: enter it at mdblist.com, or scan the QR
code to open that page with the code filled in. Each profile connects its own MDBList account.
While connected:

- Home shows the profile's MDBList watchlist, then its lists (its own, those it mirrors from other
  services and those it liked; up to 20) as rows, after Trakt's. They're read at most every five
  minutes (a minute after MDBList couldn't be reached). Titles without an IMDb id are left out,
  as addons find titles by it.
- **Library lists** picks which of those lists show, on Home, in the Library and on the Lists
  button. Kept per profile on this Apple TV; the watchlist always shows.
- A title's page has **Watchlist** and **Lists** buttons to add it or take it off; only the
  profile's own static lists can be changed (dynamic, external and liked lists are filled on
  MDBList). With Trakt connected too, the buttons are named for each service.
- Playback scrobbles to MDBList, **Mark watched** goes to its history, and Continue Watching
  takes MDBList's resume points when it is the profile's watch progress source (or the only
  tracker connected); its watched history always counts. Resume points at 80% or past, and those
  in a show you dropped on MDBList, stay out. MDBList's history doesn't say when you watched, so
  Next Up comes from what was watched here rather than from MDBList. Like Trakt and Simkl, only
  titles with an IMDb id are synced.

The ratings above don't need this: they use the website's MDBList key. The IPA has the MDBList
sign-in only when it was built with an MDBList client id (`MDBLIST_CLIENT_ID`, below).

## AniList

AniList keeps your anime list up to date as you watch, as on the Android TV app. It never
changes Continue Watching; that stays with your watch progress source. Its list can be imported
as watched marks (below).

**Settings › AniList › Connect AniList** shows a QR code. AniList has no code to enter on a TV,
so:

1. Scan it with your phone, sign in to AniList and approve Fetch.
2. AniList shows a long token. Copy all of it.
3. On the Apple TV, select **Token from AniList**. Your iPhone offers the Apple TV keyboard:
   paste the token there, then choose **Connect**.

Each profile connects its own AniList account. The token lasts about a year; AniList can't renew
it, so then the profile shows as disconnected and you connect again.

Finishing an anime episode (80% or more) moves its AniList entry forward to that episode, by the
Android TV's rules: progress only moves forward, the last episode completes the entry, and a
planned, paused or dropped entry becomes Watching. A title Fetch can't match to an entry is
skipped. Titles with an `anilist:` or `mal:` id are matched by it. Titles known only by a
`kitsu:` id (as the Kitsu addon lists them) and shows listed by IMDb id (Cinemeta) go through
Simkl's anime mapping, which needs `SIMKL_CLIENT_ID` in the build (no Simkl sign-in); without it
they are skipped. The IPA has AniList only
when it was built with an AniList client id (`ANILIST_CLIENT_ID`, below; see
[docs/anime-tracking.md](../docs/anime-tracking.md) for registering one).

**Import watched episodes from AniList** (once connected) marks what your lists say you've
watched, as the Android TV's import does: an entry at episode 7 marks episodes 1 to 7 of that
anime (as anime catalogs list it, by its MyAnimeList id, or its AniList id when it has none), and
a film you've completed or started is marked. Planned entries are skipped. Marks are only added,
so running it again is safe. They stay on this Apple TV's profile: the website, Trakt and Simkl
know titles by IMDb id, so they aren't sent there.

## Import from another source

**Settings › Import from another source** copies a profile's watch history and resume points
from one place it has into its source of truth, as the Android TV's import does. The source of
truth is the watch progress source it uses (the Fetch website, Trakt, Simkl or MDBList) while
that is connected, else this Apple TV; the others are offered as sources. Titles watched there are
marked watched; a resume point is copied unless the target has a newer one; nothing is removed.
Opening another profile while it runs stops the rest.

**Stremio account** is always offered, as on the Android TV: the Apple TV shows a link code and a
QR code of its page on stremio.com; approve it there from a phone (accounts made with Google,
Facebook or Apple work too, and no password is typed on the TV). Fetch reads the library once,
imports it as above and signs the session out again. A series' watched episodes are placed with
the episode list from your addons; a series none of them knows brings only its last watched
episode, and the summary says how many. The code is waited on for ten minutes; opening another
profile before it is approved imports nothing.

## MyAnimeList

MyAnimeList works as AniList does: finishing an anime episode moves its entry forward, by the
same rules and the same matching, and it never changes Continue Watching. **Import watched
episodes from MyAnimeList** brings your list in as AniList's import does.

**Settings › MyAnimeList › Connect MyAnimeList** shows a QR code:

1. Scan it with your phone, sign in to MyAnimeList and choose **Allow**.
2. You land on a Fetch page showing a sign-in code. Tap **Copy code**.
3. On the Apple TV, select **Code from the sign-in page**, paste the code from your iPhone's
   Apple TV keyboard and choose **Connect**. Do it straight away: the code expires in minutes.

The QR code stays the same for 20 minutes while it waits; after that, a new one is shown. Each
profile connects its own account, and the sign-in renews itself before it runs out. If
MyAnimeList refuses the renewal (for example after you revoke Fetch on its site), the profile
shows as disconnected and you connect again.

The IPA has MyAnimeList only when it was built with a MyAnimeList client id (`MAL_CLIENT_ID`,
below), registered with the callback page as its redirect address (`MAL_REDIRECT_URI`, blank for
this repository's GitHub Pages page). [docs/anime-tracking.md](../docs/anime-tracking.md) covers
both.

## Sources

Every addon's sources come in one list, best first by the profile's Stream Selection rules (set
in **Settings › Playback › Stream ranking** or on your Fetch website), with **Play best match** on top. Each
source shows what its release name says (4K, DV P8, HEVC, DD+ Atmos, size, Cached) and why
auto-play would skip it. Hold Select on a source for the Android TV's rules from it: **Prefer**
its addon, or **Never play** its release group. They are saved in the profile's Stream Selection
rules on the website, where the phone hub and the Android TV see them, and the list is ranked
again at once.

Your stream badges are the profile's too, as on the Android TV app: the badge packs you imported
(on the website), and the size badge, the addon's logo and name, and whether badges sit above or
below each source (**Settings › Playback › Streams**).

## Media servers

Settings › Media servers signs the open profile in to your own Jellyfin, Emby or Plex server, as
on the Android TV and desktop apps:

- **Jellyfin or Emby**: the server's address (`192.168.1.20:8096`), your user name and password.
- **Plex**: scan the QR code, or open plex.tv/link, and enter the code shown. Every server your
  Plex account can reach is added.

A server's copies of a title then come first in its sources, labelled with the server's name
("Jellyfin · Den"), and Home shows what was added lately to each library you picked. Titles only
on your server open from those rows and play from the server. The server hears when you start,
pause and resume, where you are as it plays, and where you got to when you stop, and marks it
played when you finished. Marking a title watched or unwatched here changes it on the server
too (a catalog title's copy on your server included), and opening a server title takes the
server's watched marks. Each profile keeps its own servers; the
sign-in is kept in the Keychain.

What you were watching on your servers joins Continue Watching as Home opens (a server's resume
point wins when it is newer than this Apple TV's, as on the desktop), and **View all** under a
library's row browses the whole library.

While one of the profile's servers is on, a **Servers** tab shows a shelf for each library you
picked, as the Android TV's Servers page: its newest titles, with **View all** when it holds more.
A library that couldn't be read says so with **Retry** (the server didn't answer), **Sign in
again** (it turned the sign-in down) or **Open server settings** (the library is gone or not
allowed). With no library picked, **Choose libraries** opens the server's settings.

### Filter rows

**Settings › Filter rows** builds Home rows of your own, as on the Android TV: "unwatched sci-fi
from my Jellyfin". A row reads one of your servers' picked libraries, narrowed by genre, years,
watched or not and a lowest rating, in the order you choose (the server does the filtering); or
an addon catalog that takes a genre, which can only be narrowed by genre. A library's row shows
after its "Recently added" row, an addon catalog's after that catalog's row, and **View all**
under one browses the rest (a random order is one page, as the server shuffles each request).
Each profile keeps its own rows on this Apple TV; they aren't synced, as they point at this
device's servers and addons.

**Media server quality** (Original, or 20 down to 2 Mbps) has the server transcode a file over the
limit, for a slow connection, as on the Android TV and the desktop. It is kept on this Apple TV and
applies to sources listed from then on. A transcode doesn't carry the file's embedded subtitles, and
live channels aren't limited. Jellyfin, Emby and Plex live TV is in the Live TV tab (below).

## Live TV

Turn on Settings › Live TV and, once an addon with live channels is installed (a catalog of the
`tv` type, as IPTV addons have) or one of your Jellyfin, Emby or Plex servers has Live TV channels, a
**Live TV** tab lists them, as on the Android TV. No addon is needed for a server's channels:

- Pick the source (each live catalog of your addons, and each Jellyfin, Emby or Plex server of
  yours that has Live TV) and narrow it to a genre, a country or your favourites. A genre with no
  channels lists them all instead. The last genre picked is kept.
- The guide has a row per channel with its programmes across two hours; the arrows at the ends of
  a row show an hour earlier or later, up to a day ahead. Programmes come from the addon's XMLTV
  guide, when one is set for it in Settings › Live TV (matched by tvg-id or channel name, `.xml`
  or `.xml.gz`), else from the channel's page when its addon lists them there, or from the
  server's own guide. Select a programme for its picture, times and description. Hold Select on a
  channel or programme to add the channel to your favourites or take it out. **Search** finds
  channels by name, number or a programme still to end, and moves to the first one later on.
- **Remind me when it starts**, on a programme still to come, prompts you on this Apple TV while
  Fetch is open; over a player a line says so, and the prompt waits for it to close.
- **Channel number** goes to a channel by its number, on a pad (the Siri Remote has no number
  keys): the channel's own, or its place in the list when none has one. **Last channel** goes
  back to the one you watched last, and **Start on the last channel** (Settings › Live TV) plays
  it when the tab first opens.
- Select plays the channel at once: the stream that last played on it, for up to eight seconds,
  else the first of your sources that answers. Hold Select and choose **Play manually** for the
  list of sources. A channel that drops is opened again after 1, 2 and 4 seconds, then from its
  next source. A channel keeps no resume point,
  and isn't added to Continue Watching or sent to the website or your trackers.

The first time a profile has an addon with live channels, Home offers to turn Live TV on. Each
profile keeps its own choices, which follow it to its other devices through the website (Live TV on
or off, favourites, genres, guides, teams, league, starting on the last channel); reminders and the
last channel stay on this Apple TV. As on the Android TV, Live TV isn't offered to a kids profile
or one with an age limit (channels carry no rating to check), and a kids profile's channel time
still counts toward its day. A server's channel is opened on the server (a tuner) when its sources
list, and closed when you stop playing it or leave its sources without playing (Plex's by ending
the transcode of the tuned session). While a channel plays in the mpv player, left and right on
the remote change to the channel before or after it in the list it was picked from (as Channel
Down and Up do on the Android TV); Up lists the channels, with Last channel first. Apple's player,
which Plex's channels use, keeps left and right for itself, so there Previous channel, Next
channel, Last channel and Channels are buttons over its progress bar. A channel plays as soon as
one of your sources has something for it; when nothing of it plays, the channel before comes back
and the player says why. Under the guide, a
**Recordings** row lists the finished recordings of your Jellyfin, Emby and Plex servers that have
Live TV; one plays from its server like any of its titles, with a resume point.

Home's **Live now** row shows the games on now on your channels, found from their guides by the
Android TV's rules (`core/livetv/LiveSports.kt`), games of your favourite teams (Settings
› Live TV) first, then favourite channels, while Live TV is on. With games of two or more leagues,
buttons under the row narrow it to one.
Live now, Watchlist and New episodes are turned off, moved and pinned in **Settings › Home rows**
like any other row, or in the website's Home rows.
Not on the Apple TV yet: games coming up later, and recording a programme on its server.

## Playing sources

Fetch has two players. MP4 and HLS sources play in Apple's player, which does Dolby Vision and
Atmos best. MKV and everything else (most debrid sources) play in mpv
([MPVKit](https://github.com/mpvkit/MPVKit), its LGPL build). A source Apple's player can't open
before it starts is tried in mpv; one that fails mid-way shows the error instead. mpv and FFmpeg
are LGPL and linked statically: Settings › Open-source licenses has the license text and where
the source is, so anyone can rebuild the app with their own MPVKit.
In mpv:

- Play/pause on the remote's play button or a click.
- Playing, left and right skip back 10 s and forward 30 s. Paused, they **scrub**: each press
  moves the point further the faster they come (10 s up to 5 min); play goes there, Menu stays
  put. A swipe across the remote's touch surface moves it by how far you swipe: the whole
  surface is a tenth of the video (one to ten minutes).
- While scrubbing, a **thumbnail** of the scrub point shows above the bar, as the Android TV's
  seek thumbnails: a second, silent mpv opens the same link and draws the nearest keyframe
  small. Not for live channels or HLS and DASH streams. The profile's **Seek thumbnails** setting
  on the website turns them off.
- Down (or up) opens **Audio & subtitles**: the audio track and its timing (earlier or later in
  25 ms steps, kept for each sound system: HDMI, an AirPlay speaker and Bluetooth headphones
  each keep their own, and switching between them mid-film switches the delay; plus any delay
  the addon gives the file),
  subtitles (or off), the subtitle style (size, colour, a dark box, position, bold, outline) and
  timing (earlier or later by a quarter second, for this video, or **Sync Line**: press Sync
  when you hear a line, then pick that line from the addon subtitle's file, and the delay is set
  to match, as on the Android TV; it reads the file, so it needs an addon's subtitles, not the
  video's own; **Auto Sync** below does it by itself), the file's chapters when it has
  them, the aspect ratio (the Android TV's Fit, Crop, Stretch, Slight and Cinema Zoom, Fit Height
  and Fit Width, for this video), the playback speed (¼× to 3×, for this video), the sleep timer,
  Night mode, **Amplification** and **Stream info** (the video's and the audio's format, bitrate, buffer and decoder).
  ASS subtitles keep their own styling; only their size follows. The audio and subtitles chosen
  there are kept for the title on this Apple TV, as the Android TV keeps them, and found again in
  the next episode or another release (same language, then the name, channels and codec).
- **The profile's player settings** (**Settings › Playback › Player interface** and
  **Subtitles**, or the website), as the Android TV's:
  - **Subtitle style:** the style starts from the profile's (size, bold, outline, position, text
    and background colour, "Remove hearing-impaired text", and the HDR style that dims subtitles
    on HDR video), drawn as the Android TV's mpv draws it. Changing it in the panel or in Settings saves
    it to the profile, for the Android TV too, or on this Apple TV while it isn't signed in.
    Apple's player takes the size, bold and colours.
  - **Clock:** the time and when the video ends ("Ends at 22:41", at the chosen speed) at the top
    right while the controls show; not for live channels.
  - **Show time remaining:** the end of the bar shows the time left ("-12:34"); otherwise the
    video's length.
  - **Pause overlay:** a while after you pause (the profile's delay), "You're watching" with the
    title's logo, the episode, its plot and the cast cover the video. Any button takes it away.
  - **VoiceOver:** the mpv player says the title, whether it's paused and how far it is, and what
    the remote does. Skip, Up Next, "Are you still watching?" and the other cards are announced as
    they appear, and so is where a skip or scrub lands. The controls and "Prefer this next time?"
    stay up three times as long, at least 15 seconds.
    Everywhere else, what's chosen in a list is said as "Selected": build such rows with
    `TickRow`, `PanelRow`, `ChoiceButton` or `MenuChoice` (`Choices.swift`), not a bare checkmark.
    Text that takes focus only to be scrolled to uses `focusableText()` (`Components.swift`), which
    draws a ring: a plain `focusable()` shows nothing.
    A message that focus isn't on (an error, "Finding stream source", a wrong PIN) uses
    `announced(_:)` (`PlayerVoiceOver.swift`), which says it when it appears or changes;
    `MessageView` already does. Undo after removing from Continue Watching stays 18 seconds with
    VoiceOver, instead of 6.
  - **Parental guide:** as the video starts, IMDb's parents guide for the title (nudity,
    violence, profanity, alcohol and drugs, frightening scenes, each with how much) shows at the
    top left for five seconds. Off unless the profile turns it on.
  - **Loading overlay:** until the first frame, the title's backdrop and logo, and with
    **Show loading status** what the player is doing; turned off, a spinner on black.
  - **Skip silence:** quiet stretches play three times faster until there's sound again.
  - **Adaptive resolution cap:** Apple's player picks no HLS variant above it.

  Apple's player draws its own controls, so the clock, time left, pause overlay, advisory,
  loading screen and skip silence are mpv's only.
- Up opens **Sources & episodes**, as the Android TV's side panels: this video's sources, best
  first by your Stream Selection rules (choosing another plays it from where you are), and a
  show's episodes by season (choosing one starts it as Up Next would). Menu closes it. Under
  the sources, the addons that gave nothing to play say why ("Torrentio · timed out", "failed",
  "torrents only", "no results"), and those still answering say "loading"; Apple's player lists
  them at the end of its Sources menu. A row of chips over the sources (All, then each addon with
  how it answered) shows one addon's sources alone, and **Refresh** asks every addon again; in
  Apple's player they're the filter menu and Refresh at the top of the Sources menu.
- **Queue:** the profile's play queue, shared with the Android TV through the website. Hold
  Select on a Continue Watching card and choose **Add to queue**; the episode autoplay would
  play next joins it at the front by itself, and what starts playing leaves it. In mpv it is a
  third column of the Up panel (hold Select on an entry to move or remove it; Undo puts back
  what was removed, Clear all empties it); Apple's player has a Queue menu. Choosing an entry
  plays it: this show's episode as Up Next would, anything else from its page. While mpv's
  controls show, an **Up next in queue** card over the scrubber names the next entry; Up opens
  the queue on it.
- **Addon subtitles.** Subtitle addons (OpenSubtitles and the like) are asked as the video
  opens, and what they have is listed under the file's own subtitles, your languages first;
  choosing one loads it. Subtitles also turn on by themselves as on the Android TV, from the
  profile's settings on the website (Subtitle language, Second choice, Use forced subtitles,
  Subtitles turn on, List only these languages): the file's track in your language first, else
  an addon's; only forced ones when the audio is already in your language. "Same as the TV" is
  this Apple TV's language. Apple's player doesn't take addon subtitles.
- A click presses the Skip, Up Next or Watch next button while one shows (play/pause still pauses).
- Menu puts away Skip, Up Next or Watch next, closes the panel, then the player.
- **Frame rate and dynamic range.** With Match Content on (Settings › Video and Audio on the
  Apple TV), the TV switches to the video's frame rate and to HDR10, HLG or SDR as the video
  starts, as with Apple's player, and back when the player closes. mpv tone-maps HDR to SDR
  unless **HDR output in mpv (test)** is on (Addons › Playback): then it asks MoltenVK for an
  HDR10 swapchain and sends the video's HDR as is. That needs checking on real TVs (#1543)
  before it becomes the default.

In both players:

- **Settings › Playback** changes the profile's switches for
  what follows, as the Android TV's settings do: Skip intro, what skips automatically, Auto-play
  next episode and its countdown, Are You Still Watching? and after how many episodes, the next
  episode threshold (a percentage or minutes before the end), Post-play recommendations and the
  movie recommendation timing, the Play button's pick and the ready check, Auto stream
  selection, the skip steps and control timings, and the preferred and secondary audio
  language. Its **Player interface**, **Subtitles**, **Streams** (Reuse last link, the next stream
  after a failure, binge groups, preloading the next episode's sources, badges) and **Stream
  ranking** pages have the rest. They are saved in the profile's settings on the website, so the Android TV and the
  phone hub see the change (without a website, on this Apple TV). Night mode and Number of channels are kept on this Apple TV, as each
  Android TV keeps its own. Anime-Skip is still set on another device.
- **Play picks a source itself**, as on the Android TV, unless Auto stream selection is Manual:
  "Finding stream source" shows while the addons answer, up to the profile's wait (3 s unless
  changed; Instant or Unlimited too, and only the allowed addons count), then First source,
  Best match or the first Regex match plays. **Play now** starts the best so far and **Show all
  sources** shows the list; nothing fitting shows the list too, and after a minute it shows
  whatever came. A show's remembered release (Reuse binge group) plays at once, and so does the
  last link with Reuse last link. Leaving a player Play picked goes back to the title's page.
  While Play would pick a source, **Play manually** (in the Continue Watching card's menu, an
  episode's menu and the title page's Play, Continue and next-episode buttons) opens the list
  instead.
- **Prefer this next time?** A source picked from the list, or from the player's Sources, over
  Best match's choice is remembered. Four seconds into playback the player offers what set it
  apart (its release group, audio language, resolution or a smaller file size) for 12 seconds:
  in mpv press Up to choose, in Apple's player each is a button. The choice is saved in the
  profile's Stream Selection rules on the website. Only for a profile signed in to the website.
- **Apple's player** (HLS, MP4 and MOV) has, in its transport bar: **Video quality** for an HLS
  stream with two or more sizes (Auto, under the profile's resolution cap, or a size, which holds
  the player under it; on a slow link it can still drop lower), the **Aspect ratio** (Fit, Crop
  and Stretch always; the zooms and the two fits when its video layer can be scaled), and the
  sleep timer with its Custom lengths. **Go live** shows over a live stream more than 10 seconds
  behind its edge. The audio and subtitles you pick in its menus are kept for the title, as in
  mpv. **Night mode** is in its menu too, on a file it reads itself (MP4, MOV): an audio tap
  runs the Android TV's compressor and limiter on the sound (the numbers from shared
  `AudioDynamics`), only while Night mode is on, so with it off the sound (Atmos included) is
  untouched. Apple's player gives an HLS stream's sound no way in, so while Night mode or a boost
  is on an HLS stream opens in mpv, which does both.
- **Amplification (PCM)**, in both players: the Android TV's volume boost, 0 to 10 dB through a
  limiter (mpv's filters, or Night mode's audio tap). It lasts for what you're watching, the
  episodes after it included, unless **Persist between sessions** keeps it on this Apple TV.
- **Auto Sync** (Settings › Playback › Auto Sync Subtitles, off until turned on, kept on this Apple
  TV) moves an addon's subtitle to match a text subtitle inside the video, as on the Android TV and
  with the desktop's engine (shared `core/player/autosync`). mpv plays the video's own track
  hidden beside the one showing, and what it says is compared as you watch, so the first match
  takes a few minutes of dialogue; a plain shift becomes the delay, anything else a re-timed copy
  of the file. When the one chosen matches nothing, up to eight others in its language are tried. **Tolerance** and
  **Thorough search** are the Android TV's. It needs a text track in the video (an image one, PGS
  or VobSub, has no lines to read) and mpv, which is where addon subtitles play; setting the delay
  yourself ends it.
- **Resume from where?** is asked when a title would resume from a newer position set elsewhere
  (a tracker, a media server, another device) more than two minutes from where this Apple TV
  stopped it, once per title while the app is open, as on the Android TV.
- **Audio language.** The file's audio track in the profile's Preferred audio language (the
  Apple TV's languages, the title's original one from TMDB, or a chosen one), else the
  Secondary one, else the file's default, as on the Android TV: mpv's `alang` and its track
  list, AVPlayer's media selection. Subtitles are only ever chosen by Fetch, never by mpv first.
- **Stalls.** The Android TV's watchdogs: a source that mpv gives up on, that stops loading or
  doesn't start within its limits is left for the next one (with "Try the next stream when one
  fails"); one that stops mid-way, or ends well short of its length, is reopened where it was
  once, then left. Apple's player gives up the same way on what it has buffered.
- **Skip Intro, Recap, Ending and Credits.** The times come from
  [IntroDB](https://introdb.app) for anything with an IMDb id and, for anime, also
  [Anime-Skip](https://anime-skip.com) and [AniSkip](https://aniskip.com), merged as on the
  other apps (IntroDB first). Finding an anime needs this build's Simkl client id
  (`SIMKL_CLIENT_ID`); Anime-Skip also needs it turned on with a client id, set on another device
  and synced through the website. When none of them knows the title, mpv uses the file's
  chapters named like an intro, recap or credits, as the Android TV does. The button hides
  itself after a while and comes back with the controls. The skip settings come from the website: whether the button shows, and what is
  skipped without asking.
- **Skip markers**, as on the Android TV. While an AniSkip marker is on screen, **Report wrong
  marker** tells AniSkip its times are wrong (a downvote) and puts its Skip button away. With an
  IntroDB API key (**Settings › Playback › Skip markers**, kept on this Apple TV in the Keychain,
  with the IntroDB server to use), **Mark intro start** records where an episode's intro starts
  (a movie's end credits), a second press where it ends, and sends it to IntroDB; the title's
  markers are read again next time. It needs an IMDb id for the title. Both are under **Skip
  markers** in mpv's audio and subtitles panel (Down), and in Apple's player's transport bar menu.
  Anime-Skip's timestamps aren't edited here, nor on the Android TV: Anime-Skip has its own
  editor on its website.
- **Up Next.** Near the end of an episode a card shows the next one, when the credits start or
  at the threshold set on the website (a percentage, or minutes before the end). With autoplay
  on, its countdown starts the next episode, from the same release when the addon groups its
  sources (its binge group), else from the best match; Menu keeps watching instead.
- **What to watch next.** As a movie ends (or a show's last aired episode), a card suggests a
  title, from the same place as the title page's More like this (the profile's choice on the
  website: Trakt's or Simkl's related titles, or TMDB's recommendations): none you've watched or marked Not interested, and none
  the profile may not see. It shows when the credits start, after a post-credits scene, or at the
  time set on the website: for a movie, Movie recommendation timing (96% unless changed); for a
  show's last episode, the next episode threshold, as the Up Next card's. Post-play
  recommendations turns it off.
  Select opens the suggestions full screen (they open by themselves when the movie ends): Play
  starts the title from its page, Details opens the page, and Next suggestion steps through up to
  four. Menu on the card keeps watching, and the movie then just ends. With trailers on, the
  suggestion's trailer plays behind it after five seconds, once; Next suggestion stops it.
- **Are you still watching?** After three episodes in a row play on their own (2 to 6, set on
  the website; off there turns it off), the episode plays to its end and then asks: Select plays
  the next one, Menu stops, and the player closes by itself after a minute. A kids profile's cap
  on episodes in a row asks the same way, even with the setting off.
- **Sleep timer**: 15 to 90 minutes, any length from 5 minutes to four hours (**Custom…**, in
  mpv's panel), or the end of what's playing, and it carries on into the
  next episode. It closes the player when it runs out. In Apple's player it is in the
  transport bar's menu, beside **Sources** and a show's **Episodes**, and Skip and Up Next are
  buttons over the video.

If you have [Infuse](https://firecore.com/infuse) or VLC, Fetch can open sources in them too.
Choose in **Addons › Playback › Play sources in**: Ask each time, Fetch, Infuse or VLC. Fetch
can't tell how far you got in another player, so those don't update Continue Watching.
Infuse is also handed the subtitle Fetch would show from your addons (in the profile's
subtitle language) and where you left off, as its link documents (`sub` and `position`). VLC's
link documents neither, so VLC starts from the beginning without them.

## Trailers

A title with a YouTube trailer has a **Trailer** button on its page. As on the Android TV, the
trailers come from TMDB first, in the profile's TMDB language (US English when that has none),
with the profile's TMDB key from the website, then from the addon (Cinemeta lists one for most
films and shows). Turning off Trailers in the profile's TMDB settings leaves only the addon's. If
YouTube can't play the best one, the next is tried. It plays full screen in Apple's player and
closes itself at the end. The trailer comes from YouTube without an account, through YouTube's own Apple clients, as
on the Android TV. A trailer that's age-restricted, blocked in your country, members-only or gone
says so; after YouTube refuses too many requests it rests for a few minutes before trying again.
Settings › Layout › Trailer button on another device (synced through the website) hides it.
Trailers don't count as watched.

The trailer also plays by itself, as on the Android TV: once the page's first button (Continue,
Play, or the Trailer on a show not started) has kept focus for 7 seconds, it plays in place of the
page until you press something (Back or Play/Pause stop it without acting; moving off the button
does too). It plays once per visit to the page. The profile's trailer settings (Settings › Layout
on the website or the Android TV) turn it off, change the delay, or play it behind the page
instead, where it keeps playing as you move about and pauses while the page is scrolled down
(unless that's turned off too); Play/Pause stops it there as well, and one after a movie.

No trailer starts by itself, here, on Home or after a movie, with this Apple TV's **Reduce Motion**
on or its **Auto-Play Video Previews** off (Settings › Accessibility › Motion), or with
**VoiceOver** on, as its sound would talk over it. A title's Trailer button still plays it.

## YouTube

Settings › YouTube signs the profile in to YouTube the way YouTube's own TV app does, as on the
Android TV: scan the QR code, or open youtube.com/activate, and enter the code shown. The sign-in
is kept in the Keychain, one per profile, and refreshed by itself. A **YouTube** tab then shows
**Home**, **Subscriptions**, **History**, **Library** (Watch later, Liked videos and your
playlists) and **Search**; a channel or playlist opens its own page, and **View all** opens all of
a row. An account with several channels picks the one Fetch acts as. Not offered to a kids profile
or one with an age limit; a kids profile whose parent turned YouTube Kids on in its rules gets a
**YouTube Kids** tab instead (no sign-in, no channels, no history).

A video plays full screen in Apple's player through the same stream finding as trailers: from
where this profile stopped it (or further, when YouTube's own progress is ahead), skipping the
parts SponsorBlock users marked (sponsors, self-promotion, reminders to subscribe), and telling
YouTube how far you got so it shows in your history. Settings › YouTube turns SponsorBlock and
Watch history off, leaves Shorts, live streams or watched videos out of the feeds, and turns on a
**YouTube subscriptions** row on Home.

While a video plays, the transport bar (swipe down) has:

- **Captions**: the video's own tracks, YouTube's automatic ones, and translations into your
  subtitle languages. They are drawn over the picture.
- **Like** and **Dislike**, while signed in. Choosing the same one again clears it, and a rating
  YouTube refuses is undone.
- **Subscribe** (or **Subscribed**, to stop) for the video's channel, and **Save to playlist**:
  your playlists, ticked when they hold the video, and a new private, unlisted or public one.
- **About this video**: the description, view count and date, then the comments, with more
  loaded as you scroll.

When a video ends, **Up next** offers YouTube's pick (or the playlist's next video) and related
ones. The pick plays by itself after ten seconds (thirty with VoiceOver, which says what is next);
moving to anything else stops the countdown.
After as many videos in a row as "Are You Still Watching?" is set to, it asks first. **Auto-play
next video** in Settings › YouTube turns the countdown off. A kids profile's screen time counts
YouTube too, and nothing starts once it's used up.

**Video quality** in Settings › YouTube is the most a video plays in (720p to 2160p; 2160p until
changed, where the Android TV starts at 1080p), and **Quality** in the player's transport bar picks a size
for the video playing: Auto, or one of the sizes its HLS stream lists. Apple's player can only be
held under a size, so on a slow link it can still drop lower. YouTube gives some videos as a single
file, which has one size and no Quality menu.

Two more switches there start off, as on the Android TV: **Community titles and thumbnails**
(DeArrow, asked by the start of the video id's hash) and **Show dislike counts** (Return YouTube
Dislike, which is told the videos you play; the counts show beside Like and Dislike).

YouTube Kids has captions, and its own tab's next videos at the end. Captions start off. Once you pick a track, the next video starts
with captions on in that language, as on the Android TV.

Not yet as on the Android TV:

- A queue ("Play next", "Add to queue") and the cards' long-press menu.
- The subtitle style for captions.

## Because you watched

With a TMDB key on the profile (from the website) and TMDB's More like this on in its TMDB
settings, Home has a **Because you watched** row for each of the last two titles finished, as on
the Android TV. Each title says why it's there: another film in the same collection (released
ones, first), the same director or creator, the same writer, or one of the same leads. Titles
in Continue Watching and ones the profile may not see are left out; a row with fewer than three
titles isn't shown.

## Discover

The **Discover** tab browses every catalog of one type at once, as on the Android TV. Movies and
shows come from TMDB when the profile has a TMDB key and TMDB is on in its TMDB settings (on the
website), so **Genre**, **Year**, **Rating** and **Sort** cover the whole catalog. Other types,
or without TMDB, merge the addons' catalogs of the type, a title from each in turn, by **Genre**.
**Hide watched** starts on. With nothing narrowing the grid, a **Trending now** row from the first
popular or trending addon catalog sits over it. Discover opens on the type last browsed, with
that type's filters as you left them, kept on this Apple TV for each profile.

## Stats

Library's **Stats** opens the profile's watch statistics, as on the Android TV and the website's
own stats page: movies and episodes watched, the current and longest streak, badges earned and
the next of each, the last twelve months, top genres, top-rated titles watched, and a year in
review for this year and the five before it. For a profile the Fetch website has they are the
website's; for any other (an Apple TV not signed in, say) they are worked out here from its
watch history (its Trakt, Simkl or MDBList, or what this Apple TV keeps), and the page says so.

## Configure from phone

**Settings › Configure from phone** shows a QR code. Scan it with a phone on the same network and
the phone opens a page served by this Apple TV, while that screen stays open:

- **Addons:** the open profile's addons, each with Remove, and a box to paste an addon link
  (`https://…/manifest.json` or `stremio://…`). The Apple TV asks before it installs one.

An addon with its own configuration page has **Configure** in Addons, as on the Android TV: one
QR code opens that page on a phone, the other this page, where the install link the addon gives
after saving is pasted. Once accepted on the Apple TV it takes the old addon's place. On first run
without a website, the welcome screen's **Not now** shows the same page's QR code for adding
sources from a phone, as the Android TV's first-run sources step.

**Settings › Advanced** holds the Android TV's addon timeout (10 to 60 s, 25 s by default) and
**Don't wait for slow addons** (8 s), which bound how long each addon's sources are waited for,
and **Clear Continue Watching cache** (its TMDB art and the episode lists Next Up uses, read again;
progress stays). Kept on this Apple TV. Catalog and detail requests keep the Apple TV's own 15 s
limit; the Android TV's performance switches aren't here.

**Experience mode**, at the top of that page, is the profile's own from the Android TV (synced, or
kept here without a website; Advanced until it's set). Essential hides the settings for tuning and
changes none of them: Playback becomes the Android TV's Playback basics, Layout, TMDB, MDBList
ratings, Ambient Mode and Advanced keep only their basics, and Details, Anime Skip, Tracking's
sources, Home rows, Home folders, Filter rows, YouTube's settings and moving addons are left out.
Settings' search follows it. Trackers can still be connected and disconnected.

Its **Network tests** run the Android TV's stream speed test on the link last played (kept in
memory while the app runs, never saved): the server's name, the file's average bitrate (its size
over its length, once it has played a little), and what one connection reads from it after a
warm-up, up to 64 MB or 8 seconds (shared `StreamThroughputMeter`). It measures one connection,
as both players here read a file over one; the Android TV's parallel rows measure its own
multi-connection reader, which this Apple TV hasn't got. A result well above the bitrate means
the link isn't what makes playback stall.
- **Back up this Apple TV:** saves a file with every profile's watch progress and watched titles,
  and their synced settings when signed in to your website (and, if you tick it, each profile's addons, whose links can hold account keys).
  It's the Android TV app's backup file, so a backup made on either restores on the other.
  Sign-ins, API keys and PINs aren't in it, and a profile with a PIN is left out unless you type
  its PIN (the main profile's PIN includes them all).
- **Restore a backup:** the main profile restores into this Apple TV's main profile and the others
  into the profile of the same name: their addons are replaced and their watch history is added to
  what's here. Signed in, their settings are replaced on your website; not signed in, this Apple TV
  uses no synced settings, so they aren't restored (sign in, then restore again). Profiles come from your
  website, so one this Apple TV doesn't have is left out, as is one with a PIN. What only an
  Android TV keeps (its library, collections, Home row order) isn't restored here.

The QR code works once: the first phone to open it is let in, and only devices on your local
network can reach the page. To connect another phone, open the screen again. A profile with
parental limits can't make changes from the phone. The page is in English.

## Language

Fetch follows the Apple TV's language (Settings › General › Language), in the Android TV app's
37 languages. Wherever this app says the same thing in English as the Android TV app does
("Play", "Sources", "Skip Intro"…), it uses the Android TV app's translation. Its own wording,
which the Android TV app doesn't have (the sign-in steps, the player's hints, media servers,
"Remove Plex?"), is machine translated and nobody has checked it yet: corrections are welcome
in `tvos/strings/<language>.json`. Messages from addons, servers and services stay as they
come, mostly in English.

## Build it

Needs a Mac with Xcode (with the tvOS SDK), JDK 17 and [XcodeGen](https://github.com/yonaskolb/XcodeGen)
(`brew install xcodegen`).

```bash
tvos/build-ipa.sh
```

It writes `tvos/build/Fetch-<version>-tvos.ipa`, unsigned. Set `TRAKT_CLIENT_ID` (and
`TRAKT_CLIENT_SECRET` if your Trakt app has one) first for Trakt in Settings, and
`SIMKL_CLIENT_ID` for Simkl, `MDBLIST_CLIENT_ID` for the MDBList sign-in and
`ANILIST_CLIENT_ID` for AniList and `MAL_CLIENT_ID` (with `MAL_REDIRECT_URI` for another
callback page) for MyAnimeList, and `IMDB_TAPFRAME_API_BASE_URL` or `IMDB_RATINGS_API_BASE_URL` for
a show's episode Ratings section; CI takes them from the repository secrets. To work on it in Xcode:

```bash
./gradlew -Pfetch.desktopOnly=true :tvos-kit:assembleFetchSharedReleaseXCFramework
```

```bash
tvos/generate.sh && open tvos/Fetch.xcodeproj
```

After that, building in Xcode rebuilds the framework too.

For the Top Shelf extension, set `FETCH_TOP_SHELF=true` before either script. The IPA is then
`Fetch-<version>-tvos-topshelf.ipa`. `FETCH_APP_GROUP` sets the App Group (default
`group.com.fetch.tv`). `tvos/topshelf.yml` holds the extension's target.

Without a Mac, this compiles the app's Kotlin (the kit and the Apple side of `:shared`) on any
host, so a compile error shows up before the macOS CI job finds it. It doesn't link, run the kit's
tests or build the Swift:

```bash
tvos/scripts/check-kotlin.sh
```

The translations are written by `tvos/scripts/make_strings.py`, which `build-ipa.sh` and
`generate.sh` run before XcodeGen; `--report` lists the app's English it found no translation for.
New wording the Android TV app doesn't have goes in `tvos/strings/source.json` (with a note for
translators) and in every language's file there; English built from parts is a key with `%@`
placeholders, shown with `tr("Remove %@?", name)`. `python3 -m unittest discover -s
tvos/scripts/tests` checks every language has every string with the same placeholders.

## How it fits together

- **`kit/`** is the Gradle module `:tvos-kit`, which builds `FetchShared.xcframework`.
  - The framework is static, linked into the app binary.
  - Its Swift API is small on purpose: `FetchKit` with callback functions, and the summary
    types those return. Everything else stays inside `:shared`.
  - `Fetch/FetchKit+Async.swift` turns the callbacks into `async` functions.
- **`project.yml`** is the Xcode project, generated by XcodeGen. `Fetch.xcodeproj` isn't
  checked in.
- **The version** is the Android app's: `versionName` and `versionCode` from
  `app/build.gradle.kts`. `CFBundleShortVersionString` is the numbers alone (`2.0.0` for
  `2.0.0-beta.4`); the full name is in `FetchVersionName`.
- **`scripts/make_icons.py`** draws the layered app icon and the Top Shelf images from
  `assets/brand/`. Run it again when those change.
- **Storage:** the kit keeps each profile's addons and `progress.json` in Application Support
  (the primary profile at the top, others under `profiles/<slot>/`, as on the desktop), and
  the website sign-in and profile tokens in the Keychain (`Keychain.swift`).
- **CI:** `.github/workflows/tvos.yml` runs the shared tests on the tvOS simulator and builds
  the IPA. `release.yml` attaches the IPA to each release.
