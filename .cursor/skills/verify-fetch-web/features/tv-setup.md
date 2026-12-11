# TV setup wizard

`/tv/setup` (`pages/TvSetupPage.tsx`): "Set up your TV or computer". It has the
same four steps as a device's first run, each skippable, with the navigation
"Setup steps" (Pair, Sources, Metadata, Experience → `?step=pair|sources|metadata|experience`),
"Back", "Skip this step" / "Skip and finish", and "Next" / "Finish" (→ `/tv`).
Each step is a region:
- "Pair your TV or computer" (Step 1 of 4): the pairing form (as on `/pair`) and
  "Your devices", whose new rows show "Seen just now, syncing…" → "Seen and
  synced just now". The page asks again by itself.
- "Sources" (Step 2): the addon list ("Manifest address", "Add addon", "Add this
  server's addon") and the media-server sign-ins (Plex button; Jellyfin/Emby
  forms).
- "Metadata and accounts" (Step 3): list "Device API keys": TMDB, MDBList,
  Anime-Skip, IntroDB. Each is a password box with "Save" → status "Set" and
  "Remove the <key>". These are stored for the devices only
  (`/profiles/:id/provider-keys`), not the website's own TMDB key.
- "Experience and look" (Step 4): the TV's Appearance settings ("Settings mode",
  "Colour theme", "Accessibility", "Save settings") and "Home rows, top to
  bottom" with "Reorder or hide rows".

## Sub-features

As above. Everything here also lives on the TV page's own sections (TV settings,
Addons, Home rows). The device keys are found only here and in Settings › TMDB.

## How to get to it (user POV)

TV page → "Set up your TV or computer" → "Start setup"; or "Set it up step by
step" after signing a TV in on `/pair`.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/tv-setup.cjs
```

With a stand-in TV and a stand-in addon on loopback, the journey:
- pairs the TV in step 1 and waits for its tick after the TV's sync report;
- adds the addon in Sources (the API and the TV's own GET both list it);
- saves a made-up device TMDB key in Metadata. The TV reads it back with its own
  token from `GET /profiles/<id>/provider-keys`;
- sets Theme Ocean in Experience (the API has `selected_theme OCEAN`);
- "Finish" → `/tv`.

Cleanup removes the TV, the addon and the key, and restores the TV settings.

## Gotchas

- The device keys answer only a browser session or a device: the API token gets
  "Only the website or a paired TV or computer can change these keys"
  (`session_required`). Read and remove them with `page.request` (the signed-in
  session, headers `X-Fetch-Client: web`, `x-profile-id`) or the TV's token.
  Remove with `PATCH /profiles/<id>/provider-keys {remove: ["tmdb_api_key"]}`.
- The key and the pairing code are blanked in the page before every proof.
- "Finish" needs `exact: true`: "Skip and finish" also matches.
- The journey needs no device and no addon on Default to start with.
