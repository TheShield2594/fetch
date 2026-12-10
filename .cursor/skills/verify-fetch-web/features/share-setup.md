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
  share" checkboxes (an addon carrying your personal key, such as this server's
  own Fetch addon, shows "Has your personal key. Whoever you send the link to
  would use your account."; a turned-off one "Turned off on your TVs"), "Home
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
Fetch addon (for the personal-key warning), Skip forward 60 s in TV settings, a
folder row "Studios to share" with one TMDB-network folder, and a profile "Guest".
The journey: nothing-picked refusal; picks the stand-in addon, the row and the
TV settings, "Shared as" "Verify household" → link ready, open-links row; opens
the link signed out (public page); Import setup → "Add to" Guest (folder-row
note), ticks "Use their TV settings" → Add; checks Guest's addons and
`settings/tv` over the API; stops the link in the UI; the link is refused; Guest
keeps the addon. Cleanup stops any open link in the UI, deletes Guest, removes
Default's addons and restores its settings and collections. TMDB is not needed.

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
- The link's origin is this stack's; opening it as if from another Fetch
  website (the "Shared from another website" path) is not mapped.
