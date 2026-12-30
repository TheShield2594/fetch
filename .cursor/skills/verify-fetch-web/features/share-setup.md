# Share my setup / Import setup

Hand a friend or relative this profile's addons, Home folder rows and TV
settings as one link (and a short code to read out), valid for 7 days. They
open it on their own Fetch website, even another server, pick what to keep,
and add it to one of their profiles. Watch history, lists, addon addresses and
API keys are never shared. Pages: `pages/ShareSetupPage.tsx`,
`pages/ImportSetupPage.tsx`, public page `pages/SharedSetupPage.tsx`
(`/shared/setup/<code>`). API: `GET /profiles/<id>/setup-shares/candidates`,
`POST /profiles/<id>/setup-shares`, `GET`/`DELETE /setup-shares[/<id>]`
(the last two only with the browser session: the API token gets `session_required`).

## Sub-features

- **Make a link** (`/share-setup`, section "Make a link"): "Share the setup of"
  (shown only with more than one profile; PIN profiles disabled), "Addons to
  share" checkboxes (an addon carrying your personal key shows "Has your personal
  key. Whoever you send the link to would use your account."; the profile's own
  Fetch addon, which is its lists and history, isn't offered; a turned-off one "Turned off on your TVs"), "Home
  folders to share" (`"<row>, N folder(s)"`; folders that fill from your own lists
  are left out), "Include my TV settings", "Shared as" (hint "They see “X shared
  their Fetch setup with you”."), "Make link". Nothing picked: "Pick at least one
  addon or Home folder row, or share your TV settings."
- **Link ready** (role `status` "Your link is ready"): textbox "Link to your
  setup", "Or read them the code: XXXX-XXXX-XXXX", "It works on any Fetch website for 7 days, until …".
- **Your open links**: list "Open links", each row "<label> · N addon(s) · N folder
  row(s) · TV settings included|No TV settings · Until …", "Copy link", "Stop
  sharing" → alertdialog "Stop sharing <label>?" ("The link stops working at
  once. Anyone who already added your setup keeps what they added.") → "Stop
  sharing" → "No links are open." when none are left.
- **Public page** (`/shared/setup/<code>`, signed out): "<label> shared their
  Fetch setup with you", asks for your Fetch website's address.
- **Import setup** (`/import-setup`): "Link or code" → "Open" (empty: "Paste the
  link they sent you, or type its code."); "<label>'s setup", "Shared on this
  website · the link works until …"; "Add to" profile select; "Addons" checkboxes
  (already installed ones disabled); "Home folders" (only onto the profile open
  in the browser: "Home folders go on the profile open on this website. To add
  these to X, switch to X first."); "Use their TV settings" (off by default;
  "This replaces X's TV settings: theme, subtitles, playback…"); "Add" → "Added 1
  addon and their settings to X. Your TVs pick it up in a few seconds." A stopped
  or expired link: "That link isn't one, or it was turned off or has run out."

## How to get to it (user POV)

TV page → "Share my setup" (`/share-setup`); the person receiving it opens the
link, or TV page → "Import setup" (`/import-setup`) and pastes it.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/share-setup.cjs
```

Preconditions made through the API on Default (which must be the only profile,
with no addons on its TV and no open links): a stand-in addon "Verify Addon"
served by the journey on `127.0.0.1` (as in `tv-addons.cjs`), this server's own
Fetch addon (which must not be offered), Skip forward 60 s in TV settings, a
folder row "Studios to share" with one TMDB-network folder, and a profile "Guest".
The journey: nothing-picked refusal; picks the stand-in addon, the row and the
TV settings, "Shared as" "Verify household" → link ready, open-links row; opens
the link signed out (public page); Import setup → "Add to" Guest (folder-row
note), ticks "Use their TV settings" → Add; checks Guest's addons and
`settings/tv` over the API; stops the link in the UI; the link is refused; Guest
keeps the addon. Cleanup stops any open link in the UI, deletes Guest, removes
Default's addons and restores its settings and collections. TMDB is not needed.

### Into a profile with a PIN

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/import-setup-pin.cjs
```

`import-setup-pin.cjs` needs Default to be the only profile, with no addons on
its TV and no open links. Through the API it adds the stand-in addon, Skip
forward 30 s, a folder row "Shows for Locked", and a profile "Locked" with PIN
2468. Then it:
- shares from Default. "Share the setup of" offers "Locked (has a PIN)",
  disabled;
- opens the link on Import setup as Default. "Add to" offers "Locked (has a
  PIN)", disabled, with "To add to a profile with a PIN, open that profile on
  this website first.";
- switches to Locked through "Switch profile": wrong PIN 9999 gives "Incorrect
  PIN.", then 2468 and "Unlock";
- opens the link again. "Add to" is now Locked and enabled, and as the open
  profile it takes the folder row too;
- adds everything. The done message is "Added 1 addon and their settings to
  Locked. Added 1 Home folder row to Locked. …";
- reads Locked's addons, `settings/tv` and collections with the profile's own
  token, from `POST /profiles/<id>/verify {pin}` sent as `x-profile-id` plus
  `x-profile-token`.

Cleanup switches back to Default, stops the link, deletes Locked (`DELETE
/profiles/<id>` with `{ currentPin }`) and restores Default.

### Into a profile that uses the primary profile's addons

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/import-setup-shared-addons.cjs
```

`import-setup-shared-addons.cjs` needs Default to be the only profile, with no
addons. Through the API it creates profiles "Friend" (with its own stand-in
addon and Skip forward 20 s) and "Guest". Then it:
- turns Guest's setting on in the UI: Settings › Profiles › "Edit Guest"
  (dialog) › TV addons › switch "Use the primary profile's addons" → "Save
  changes". The API shows `usesPrimaryAddons true`. The primary profile is the
  account's oldest; its own sheet has no switch, only a note;
- shares Friend's setup ("Share the setup of" = Friend);
- on Import setup, with "Add to" Guest, gets "These go on Default's addons,
  which Guest uses.". Add then says "Added 1 addon to Default, which Guest
  uses, and their settings to Guest.";
- checks over the API: Default has the addon, Guest's own addon list stays
  empty, and Guest has the setting.

Cleanup stops the link, deletes both profiles and removes Default's addon.
Not driven: the primary profile having a PIN ("Guest uses Default's addons,
which has a PIN. To add these, open …").

### As a member account

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/import-setup-member.cjs
```

What this server fetches for an account depends on who it is
(`outboundScopeForOwner`, `lib/integration-owner.ts`): the admin's requests
may reach private and loopback addresses, a member's only public ones.
`import-setup-member.cjs` shows both sides on one stack.

Preconditions, made through the API: a member (invite + register), the stand-in
addon, Skip forward 50 s and a folder row on the admin's Default, and a stand-in
"website" on 127.0.0.1 that answers every path with other JSON. Then:
- the admin shares the addon, the row and the settings;
- the admin opens `<stand-in>/shared/setup/ABCD-EFGH-JKMN` (the placeholder
  code) and gets "That website answered, but not with a shared setup.";
- the member opens the same link and gets "That address isn't one this server
  may fetch.". The journey counts the stand-in's requests: 1 from the admin's
  server, 0 from the member's;
- the member opens the admin's real link ("Shared on this website": it is
  read from this server's own database, so nothing is fetched) and adds
  everything. The message is "Added their settings to <member>. Added 1 Home
  folder row to <member>. … Verify Addon couldn't be added: the addon may be
  down, or this server can't reach it.", because adding the addon fetches its
  loopback manifest under the member's scope;
- the member's profile is read back with the member's own session
  (`m.request.get("/api/profiles/<id>/…")` with `X-Fetch-Client: web` and
  `x-profile-id`): no addons, the setting, the row.

Cleanup stops the link, deletes the member account and restores the admin's
Default.

### From another Fetch website (two stacks)

```bash
A=$($F/scripts/fetchctl up a$RANDOM); $F/scripts/fetchctl seed "$A"; node $F/scripts/web.cjs "$A" signin
B=$($F/scripts/fetchctl up b$RANDOM); $F/scripts/fetchctl seed "$B"; node $F/scripts/web.cjs "$B" signin
OTHER_RUN=$A node $F/scripts/web.cjs "$B" run $F/journeys/import-setup-remote.cjs
```

`import-setup-remote.cjs` treats `OTHER_RUN` as the friend's website. It reads
that run's `run.env` and its saved browser sign-in, and shares from A's own
`/share-setup` page: the stand-in addon, a folder row "Friend's studios" and
Skip forward 45 s. The link is `<A website>/shared/setup/<code>?api=<A website>/api`.
On B's `/import-setup` it then:
- opens two bad links first: one on a closed port ("That website didn't
  answer. Check the link, or try again later.") and one whose `?api=` points
  at a stand-in that answers other JSON ("That website answered, but not with
  a shared setup.");
- opens the real link: "Shared from another Fetch website";
- adds the addon, the folder row and the TV settings to Default, the profile
  open in the browser, so the row can go too. The done message is "Added 1
  addon and their settings to Default. Added 1 Home folder row to Default. …".
  B's API is checked for the addon, the setting and the row;
- has A stop sharing, then sees the link refused on B, with what was added
  kept.

Cleanup restores both Defaults. Swap the roles (`OTHER_RUN=$B … run on $A`)
for a second pass. Both Defaults must be the only profile, with no addons.

## Gotchas

- The link and its code are secrets. The journey blanks the textbox and the
  `.font-mono` code before the proof and never writes them to `step()`. The
  `XXXX-XXXX-XXXX`-shaped text left in the import proofs is the input's static
  placeholder `ABCD-EFGH-JKMN`.
- Stopping a link needs the browser session (`DELETE /setup-shares/<id>` refuses
  the API token), so cleanup clicks through "Stop sharing". Wait for the "Open
  links" buttons before counting them: right after `goto` the list is still
  "Loading…" and an early `.all()` returns nothing, which left links open
  across failed runs. A leftover link makes the next run's precondition fail.
- "Use their TV settings" starts unticked; without it, Add brings only the
  addons ("Added 1 addon to Guest.").
- Home folders can't be added to another profile from Import setup; driving
  that needs switching the website to the target profile first (not mapped).
- A PIN keeps the plain API token out of that profile's data: `GET
  /profiles/<id>/addons` answers `401 profile_verification_required`. Read it
  with a profile token from `/profiles/<id>/verify`. That route allows 10 calls
  a minute, and the PIN entries in the UI count too. Verify once per run and
  reuse the token. The first version verified on every read, and two quick runs
  used up the limit. The reads came back empty, then `profiles` couldn't unlock
  and `kids-no-pin-warning` failed half-way, leaving PIN 1357 on Default. Leave
  a minute between PIN-heavy journeys (`import-setup-pin`, `profiles`,
  `kids-no-pin-warning`, `kids-profiles`).
- On one stack every link is "from this website" only by accident of
  configuration. `here` in `POST /setup-shares/open` means the link's `?api=`
  equals this server's `FETCH_API_PUBLIC`, which `fetchctl` derives from
  `FETCH_PUBLIC_URL`. A second stack has a different port, so its links take
  the remote path. That path is this server calling the other one's
  `GET /shared/setups/<code>` through `guardedFetch`.
- That server-to-server call reaches the other stack's 127.0.0.1 only
  because both accounts are their server's admin (loopback is allowed for the
  admin, `lib/ssrf.ts`). A member account gets "That address isn't one this
  server may fetch." (`import-setup-member.cjs`).
- The bad links are opened before the real one, because a wrong code counts
  toward the account's lockout. Only a 404 (an unknown or stopped code)
  counts. Unreachable and wrong-answer links do not.
