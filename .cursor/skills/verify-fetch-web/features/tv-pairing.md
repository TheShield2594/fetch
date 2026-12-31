# TV pairing (signing a TV or computer in)

A TV (or the desktop app) shows a code: twelve characters for one from the pairing
hub (the last four are the TV's own), eight for one this website made. Typed on the website,
it signs that device in with a token of its own. The device then appears in
TV › "Your TVs", where it can be renamed or signed out, alone or with every
other one. Pages: `/pair` (`pages/PairPage.tsx`, where a TV's QR code lands) and
the TV page's "Your TVs" (`components/settings/DevicesSettings.tsx`, whose
`PairingCodeForm` both pages share; `CheckInStatus.tsx` for a new device's first
minutes). API: `routes/devices.ts` (`/devices/pair/start|confirm|poll`,
`GET /devices`, `PATCH|DELETE /devices/:id`, `DELETE /devices`, `GET
/devices/me`), the sync report `PUT /devices/me/report` in
`routes/sync-overview.ts`.

## Sub-features

- **/pair** (heading "Sign in a TV"): textbox "Code on the device" (upper-cases
  and puts the dash back as you type), "Name (optional)", "Your password",
  button "Sign in device". No password gives "Type your password."; a wrong one
  "That password is incorrect.", counted towards the sign-in lockout. Too short gives "The code has 12 characters (8 on some devices); this
  has N.". Signed in gives the status "<name> is signed in." and links "Set it up step by step"
  (`/tv/setup`) and "Go to TV".
- **A code this server doesn't know** is tried through the pairing hub. From a
  page opened at a loopback address that is refused before the hub is asked:
  "This website was opened at localhost, which the TV can't reach. …". Elsewhere:
  "That code is wrong or has expired. Check the TV or computer for the current
  one."
- **Eight characters of a hub code**: "The code on the device has four more
  characters. Add them to the end." with a button "It shows only these eight" for
  an older app. All twelve confirm the code and show "One more step on <name>" with
  the address the TV should show.
- **Your TVs** (TV page, region "Your TVs"): list "Signed-in devices". Each row
  shows the name, "Last seen … · paired …", the sync line ("Hasn't synced yet",
  "Synced …", "Last sync failed …"), the build ("v9.9.9 · sideload") and
  profiles. Buttons "Rename <name>" (textbox "New name for <name>", "Save
  name" / "Cancel renaming") and "Revoke <name>" (inline confirm "Sign out
  <name>?" → "Sign out"). With none: "No TV or computer is signed in yet" and
  the pairing form. With some: "Sign in another TV or computer" and the form.
  With two or more: "Sign out all devices" (confirm "Sign out all devices?",
  "Sign out all N TVs and computers? …" → "Sign out all devices").
- **Right after pairing**, the new row watches the device check in ("Waiting for
  it to check in…" → "Seen and synced") for up to five minutes.
- **Recent activity** (Settings › Account) gets "TV signed in · <name>" for each.

## How to get to it (user POV)

On the TV: Settings → Account → Fetch website shows the code, and a QR code
that opens `/pair?code=…` on a phone. On the website: `/pair`, or sidebar "TV"
→ "Your TVs".

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/tv-pairing.cjs
```

No real TV is needed. The TV's side is plain HTTP, which the journey sends
itself:
- `POST /devices/pair/start {name}` → 201 `{code, confirmUrl, pollSecret}`;
- `GET /devices/pair/poll` with header `x-pairing-secret` → 202 `pending`, then,
  once confirmed, `{status: "approved", token, device}`. The next poll is 404;
- `GET /devices/me` with `Authorization: Bearer <token>` → 200, or 401 once
  signed out;
- `PUT /devices/me/report {ok, appVersion, flavor}` → 204 (what the TV sends
  after a sync).

The journey:
- refuses to start if a device is already signed in;
- on /pair: a short code (the length message), then an unknown one (the
  loopback message, the TV's pairing untouched). Then the TV's code in lower
  case without the dash (the box shows it as `XXXX-XXXX`), a name → "Bedroom …
  is signed in.";
- the TV's poll → approved under the website's name, and its token works. A
  second poll is 404;
- Your TVs: "Hasn't synced yet", then, after the TV's report, "Synced just now"
  and "v9.9.9 · sideload";
- Rename (the API shows the new name);
- Revoke → confirm → the empty state, and the TV's token → 401;
- a second TV from the TV page's own form, and a third through
  `POST /devices/pair/confirm`. "Sign out all devices" → confirm ("Sign out all 2
  TVs and computers?") → both tokens 401, `GET /devices` empty;
- Recent activity: "TV signed in · <name>" for all three.

Cleanup deletes any device left.

## Gotchas

- The pairing code is a secret while it lives: the journey never writes it to
  `step()`, and blanks a code-shaped textbox before every proof. Don't use
  `/pair?code=…`, which puts the code in the URL that the journal records.
- An unknown code from a page at 127.0.0.1 gives the loopback message, not "wrong
  or has expired". The hub is never asked, so nothing leaves the machine. To see
  the other message, set `FETCH_API_PUBLIC` to a non-loopback address (that would
  send the code to the hub).
- `POST /devices/pair/start` allows 10 a minute and a few pending per address,
  `/devices/pair/confirm` 10 a minute. Runs close together can meet the 429.
- A token is handed out once: a second poll with the same secret is 404
  ("expired"), not the same token again.
- The help journey also pairs a stand-in TV, and so does a failed run of either.
  If the precondition finds a device, delete it (`DELETE /devices/<id>` with the
  API token) and run again.
- Not driven: the QR code's `/pair?code=` link (the code in the URL), a code that
  expires (10 minutes), the pairing hub, a TV's failing sync ("Last sync
  failed"), the too-old warning, and the desktop app's "computer" rows.
