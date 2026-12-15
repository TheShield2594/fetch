# Fetch website verification map

The maintained source for verifying user-facing behaviour of the Fetch website
(`web/`). Read this index before driving the app, then use the matching feature
file as the recipe. The harness is `scripts/fetchctl` + `scripts/web.cjs` from
`../SKILL.md`; each feature has a ready journey in `../journeys/`.

## Baseline preconditions

- A run started by `fetchctl up` in this session, and `fetchctl doctor <RUN>` all `ok`.
- **Fresh** baseline (only `first-run.md`): no `seed`; `/auth/status` says `setupRequired: true`.
- **Seeded** baseline (everything else): `fetchctl seed <RUN>` (admin `verify` /
  `verify-pass-123`), then `web.cjs <RUN> signin`. The account has one profile,
  `Default`, with an empty Watchlist; there are no titles anywhere.
- No TMDB key and no outbound integrations. Anything that needs titles,
  artwork or search results is out of reach (see below).

## Driving conventions

- Run a journey with `node $F/scripts/web.cjs <RUN> run $F/journeys/<feature>.cjs [--fresh]`.
- Prefer roles and accessible names: page `heading` level 1, Settings `region`s,
  named `dialog`s, buttons by text. Settings sections open at `/settings?section=<id>`.
- Destructive actions confirm inline (an `alert` or a named `group` holding a
  second button with the same name), not in a dialog.
- Names a journey creates carry a random suffix, so journeys can be re-run on
  the same stack without colliding.
- Preconditions that another feature already proves through the UI may be set up
  with `api()`; the feature being verified is always driven in the browser.

## Proof and skip reporting

- Each journey writes `journal.md`, before/after `proof()` pairs and its API
  checks to `.verify-evidence/<RUN>/<journey>/`.
- A feature is verified only through the entry point that was driven. If you
  drove one of several entry points listed in a feature file, say which.
- Report a precondition the stack can't meet (a TMDB key, a real TV, a Trakt
  account) as **not verified: <reason>**. Never weaken a journey to make it pass.

## Features

- [First-run setup](./first-run.md): the wizard on an empty install — admin account, first profile, skippable TMDB/history/TV steps.
- [Sign in and out](./sign-in.md): password sign-in, wrong-password error, profile picker, session persistence, sign-out.
- [Lists](./lists.md): create a custom list, read-only share link opened signed out, delete.
- [Access tokens](./access-tokens.md): make a read-only personal access token, use it against the API, revoke it.
- [Stremio addon](./stremio-addon.md): the profile's manifest URL, and a list ticked under "My lists" appearing as addon catalogs.
- [Profiles](./profiles.md): add a PIN-protected profile, switch to it (wrong then right PIN), switch back, delete it.
- [Revoke an invite](./invites-revoke.md): cancel then confirm revoking an open invite; the link and its code are refused afterwards.
- [Temporary password](./temporary-password.md): the admin gives a member a temporary password; the member is signed out, must choose a new one at sign-in, and only the new one works after.
- [Hand over admin](./admin-handover.md): the admin makes a member the admin; the old admin loses Invites & accounts, the new one gains it and hands it back.
- [Tags](./tags.md): tag titles from their panel, remove one, then in Settings › Tags see counts, a rename refused for a taken name, rename, open the Shelf narrowed to a tag, delete.
- [Letterboxd import](./letterboxd-import.md): wrong file refused, diary.csv into history and ratings, re-import adds nothing, watchlist.csv onto the Watchlist. **Needs a TMDB key**; without one it fails at the diary step by design.
- [IMDb and Simkl imports](./imdb-simkl-import.md): IMDb ratings, watchlist and a list into a named custom list; Simkl into history and ratings; skipped rows counted; wrong files refused. Works without TMDB.
- [Duplicate watches](./duplicate-watches.md): find near-duplicate plays, untick a real rewatch, merge the rest after a review; each title keeps the watch marked "kept".
- [Appearance](./appearance.md): theme saved to the profile and following to a second browser; text size, contrast, motion, week start and language per browser; back to defaults.
- [Account: password and 2FA](./account-security.md): change password (wrong current refused, other browsers signed out); turn on two-factor with a computed code; sign in with a code and with a recovery code; turn it off.
- [Account: username, sessions, activity, delete](./account-manage.md): change username (old name refused), sign one browser out and then everywhere else, Recent activity entries, delete a member's account (wrong password first); the admin's account can't be deleted.
- [History](./history.md): five seeded watches; Films/Episodes, the title filter, Jump to a month, a note, a new date, delete with Undo, Select + bulk delete; each checked in /watch/history.
- [Stats](./stats.md): three seeded watches on three days in a row; the year's review, Most watched, the day chart, All time figures and streaks, a milestone, a month bar into History.
- [Profile page](./profile-page.md): /profile from the profile menu; Watched and Lists counts against seeds, Edit profile rename, Export download checked, Switch profile.
- [TV setup wizard](./tv-setup.md): /tv/setup's four steps with a stand-in TV and addon: pair and the sync tick, add an addon, a device TMDB key the TV reads back, a theme; Finish.
- [Sync status](./sync-status.md): the admin's job list, "Run now" on "Sign-in record cleanup" moving its time in the API and on the page, and "Refresh stalest metadata" (on an empty library "Refreshed 0 of the 0…"; with titles and no TMDB key, the TMDB message).
- [Calendar feed](./calendar-feed.md): turn on, read the .ics signed out, Replace (old address 404), Turn off (404).
- [Language & region, About](./language-region.md): language and region through their filters, Discover services, Spoiler Protection (API), "Ask when I watched" (this browser), kept after a reload; About's version against /version.
- [Notifications](./notifications.md): Webhook and ntfy channels to a stand-in server (test arrives, with the token), a failing test, Disable, server alerts, Remove; a member refused a loopback address.
- [Media servers](./media-servers.md): Jellyfin sign-in to a stand-in server (wrong password refused, token never sent back), libraries offered, sync bringing in a dated film, episode and resume point (a second sync nothing), a Fetch play marked played there, a library left out, Remove signing out there.
- [AI recommendations](./ai-recommendations.md): a Custom provider on a stand-in chat-completions server: Test (key and model arrive), Save (key never sent back), test with the saved key, the refresh's request, Remove.
- [TV pairing](./tv-pairing.md): a stand-in TV (the device API) is signed in on /pair (a short code, an unknown code, the real one typed loosely), polls to approved, shows up in "Your TVs" before and after its sync report; Rename, Revoke, a second TV from the TV page's form, "Sign out all devices"; each token checked at 401; Recent activity.
- [Ask a helper](./help-session.md): a member helps the admin's TV (a stand-in TV speaking the device API): wrong then right code, the TV's report and its update, turn off a failing addon, save a setting, Copy my setup, Leave, and the TV's Stop; the helper's reach over /api before, during and after.
- [TV › Home folders](./home-folders.md): build a folder row (settings, two folders, own-list and TMDB network sources), save, move/remove/Undo/Discard; share as a link, delete, import it back; stop the link.
- [TV › Home rows](./home-rows.md): rename, hide, move, pin and hero-tick catalog rows (from this stack's own Fetch addon, installed on the TV via API), save to the layout and TV settings, reload, Discard, Reset name.
- [TV › Addons](./tv-addons.md): this server's addon and a stand-in third-party addon (served by the journey on loopback); bad addresses and a duplicate refused; reorder, turn off, replace the address, reload the manifest, remove with confirmation.
- [TV › TV settings](./tv-settings.md): the six settings pages (one schema-driven form); Playback driven: a switch, number, choice and multi-pick, per-field reset, the auto-play pattern check blocking Save, save, reload, Discard, reset the page. The other five (`tv-settings-pages.cjs`): palette and colour fields, text, fields shown by others, Settings mode opening advanced settings, the Streams ranking editor, each saved and checked over the API.
- [Share my setup / Import setup](./share-setup.md): share an addon, a Home folder row and TV settings as a 7-day link (personal-key warning, nothing-picked refusal, "Shared as"); its public page; import into another profile (addon + settings; folders only on the open profile); stop sharing, link refused, imports kept. Also from another Fetch website (`import-setup-remote.cjs`, two stacks via `OTHER_RUN`): unreachable and wrong-answer links refused, "Shared from another Fetch website", addon + folder row + settings added, link stopped there and refused here. Into a PIN profile (`import-setup-pin.cjs`): offered but locked until that profile is opened with its PIN, then addon + folder row + settings added, read back with its profile token. As a member (`import-setup-member.cjs`): a loopback "website" refused for the member where the admin's server asks it; the admin's link imports settings + folder row, the loopback addon refused. Into a profile using the primary profile's addons (`import-setup-shared-addons.cjs`): the switch set in its profile sheet, the addon goes to Default, the settings to Guest.
- [Kids profiles](./kids-profiles.md): kids profile with TV rating limit and kids rules saved, grown-up pages refused with "Ask a grown-up", switch back, delete.
- [Kids profile no-PIN warning](./kids-no-pin-warning.md): the warning on Settings › Profiles, setting the grown-up's PIN from it, the kid then meeting a PIN prompt; restores the baseline.
- [Data export and import](./data-export-import.md): CSV history import, JSON export download, clear history, restore from the export, re-import writes nothing.
- [Invites and accounts](./invites.md): admin invite link, signed-out sign-up through it, used link refused, admin removes the member.

## Out of scope for this skill

Decided in #1433. Each stays unverified here, with the reason; report it as
**not verified: <reason>**.

- **Needs a TMDB key** (and network to `api.themoviedb.org`): Search, Discover,
  Calendar and the calendar feed's events, title pages and adding titles to
  lists from them, smart lists, posters and artwork, Stats' hours and genres,
  Letterboxd `ratings.csv` and `watched.csv`, and episode alerts and AI picks
  as cards. The stack runs keyless by design, so a run makes no outbound calls
  and needs no secret; titles come only from TMDB, and a stand-in for it is not
  allowed (its address is not one the user types). `TMDB_API_KEY=<key> fetchctl
  up` passes a key for one run (`letterboxd-import` uses it); a journey for any
  of these may be added on that basis, and then moves to the list above.
- **Trakt, Simkl and MDBList sign-in:** each signs in through the service's own
  OAuth or API at a fixed address, with an app registered there. There is no
  address to type, so no stand-in, and a real account can't be used from an
  unattended run.
- **Plex sign-in:** a code entered at plex.tv/link (fixed address). Jellyfin and
  Emby are covered by `media-servers`.
- **Single sign-on:** needs an OpenID provider with this stack registered as a
  client and its redirect URL; the provider's address is set by the admin's
  environment, not typed in the app.
- **The pairing hub:** the run starts with `FETCH_PAIRING_HUB_URL=off` so it
  makes no outbound calls; a hub code needs the public hub. Direct pairing is
  covered by `tv-pairing` and `tv-setup`.
- **Browser push:** needs https and a service worker; the stack serves http.
