# Ask a helper (help someone's TV)

Someone at a TV presses Get help (Settings › Check everything) and reads out a
six-character code. A person signed in to this website (any account) types it
in and, for an hour at most, sees the TV's Check everything report and changes
that one profile's addons and TV settings. Stop on the TV, the helper's
"Leave", or the hour ends it. Pages: `pages/HelpPage.tsx` (`/help`) and
`pages/HelpSessionPage.tsx` (`/help/<session id>`), components in
`components/help/`. API: TV side `POST/GET/DELETE /devices/me/help` and
`PUT /devices/me/help/report` (device token); helper side `POST /help/join`,
`GET/DELETE /help/sessions/<id>` (browser session). Server:
`routes/help.ts`, `lib/help-session.ts`. The helper's access to the profile
comes from `findHelpGrant` in the existing profile routes.

## Sub-features

- **Join** (`/help`, heading "Help someone's TV"): textbox "Code on the TV"
  (spaces, dashes and lower case are fine) → "Start helping". A wrong code
  gives "That code is wrong or has expired. Ask for the code on the TV again."
  Five wrong codes lock the account out for a while.
- **Session page:** heading "Helping <TV> · <profile>", "N minutes left. Changes
  reach the TV within a few seconds.", button "Leave". Then:
  - region "Check everything": "Last updated … · Fetch <version> on the TV",
    and list "What the TV checked" with items "Good: …" / "Needs a look: …";
  - region "Addons": list "<profile>'s addons". An addon the report marks as
    failing shows "Not answering — turn it off" and a button "Turn <name>
    off"; every addon has the switch "<name> on";
  - region "Settings": combobox "Which settings" (the TV settings pages) and
    the same form as TV › TV settings, with "Save settings";
  - region "Copy my setup": combobox "Copy from" (the helper's own profiles) →
    "Copy my setup" → inline confirm "Replace <profile>'s setup?" → "Replace
    their setup". It replaces every addon and TV setting.
- **End:** "Leave" → "Stop helping?" → "Stop helping" gives "You stopped helping
  <TV>.". The TV's Stop gives "<TV> ended help. Ask them to press Get help again
  if there's more to fix." The hour running out gives "The hour is up: …".
  The page asks again every 10 s.
- **Entry:** TV page › region "Help someone else's TV" › link "Type a code".

## How to get to it (user POV)

Sidebar "TV" → "Help someone else's TV" → "Type a code", or `/help` directly.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/help-session.cjs
```

There is no real TV, so the journey plays the TV over HTTP. It pairs one to
the admin (`POST /devices/pair/start` → `POST /devices/pair/confirm` with the
API token → `GET /devices/pair/poll` with `x-pairing-secret` → a device token).
`GET /devices/me/profiles` puts Default in slot 1. Pairing through the website
is `tv-pairing.cjs`.

Preconditions, made through the API: the stand-in addon on Default, the paired
TV, and a member who signs in as the helper in a fresh browser. The journey:
- checks the helper's reach first: the helper's own `/api/profiles/<Default>/settings/tv`
  is 404;
- the TV starts help with a report (two rows, the addon "failing");
- the helper follows TV › "Type a code", tries a wrong code (refused), then the
  right one, typed in lower case with a space;
- checks the page: the heading, the report, and the TV's
  `GET /devices/me/help` naming the helper. The helper's reach is now 200;
- turns the addon off with "Turn Verify Addon off" (API `enabled false`);
- turns off "Try the next stream when one fails" in Settings → "Save settings"
  (API `false`);
- has the TV send a new report through `PUT /devices/me/help/report`, which the
  page shows within a poll;
- sets Skip forward 90 s on the member's own profile, through the member's own
  session, then "Copy my setup" from that profile. Default gets 90 s and no
  addons, since the helper has none;
- "Leave" → "You stopped helping Living room TV."; the TV's GET shows `session
  null`, and the reach is 404 again;
- starts a second session and the TV stops it (`DELETE /devices/me/help`),
  which gives "Living room TV ended help. …". The reach is 404.

Cleanup removes the TV and the member, and restores Default's addons and
settings.

## Gotchas

- `/devices/me/help` is the TV's own route (device token). The report update
  is `PUT /devices/me/help/report`, not a PUT on `/devices/me/help` (404).
- Send a `content-type: application/json` only with a body. Fastify answers 400
  to a DELETE that carries the header and no body, and the session then stays
  open.
- The TV must have asked for `GET /devices/me/profiles` before starting help,
  or slot 1 is empty ("That profile isn't on the website yet", 404).
- The report list's items join title and detail with no space in
  `textContent`, so compare with whitespace removed.
- The page asks the server every 10 s (`HELP_POLL_MS`). Allow 20 s or more for a
  TV-side change to show.
- The help code and the pairing code are secrets for as long as they live. The
  journey never writes them to `step()`, and blanks a code-shaped textbox
  before a proof.
- The run's own failure proof is of the admin's page, so the journey takes the
  helper's page itself ("helper-at-failure").
- Not driven: the hour running out, the five-wrong-codes lockout, a PIN on the
  helped profile (the TV must send that profile's token).
