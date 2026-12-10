# TV › Addons

The Stremio addons a profile's TV uses, top to bottom in the order the TV lists
them: where it finds streams and the catalogs its Home rows come from. Each
change is saved at once (no Save button) and reaches the TV on its next sync.
The server fetches each addon's manifest when it is added, replaced or reloaded.

## Sub-features

- `list` list `Installed addons`: per addon `Reorder <name>` / `Move <name> up|down|to…`, logo, name, `v<version>`, `<host> · <resources> · N catalogs`, `Couldn't read manifest` when unreachable, switch `<name> enabled`, `Configure <name>` (link, configurable addons only), `Reconfigure <name>` or `Replace <name>'s address`, `Reload <name>'s manifest`, `Remove <name>`. Empty: `No addons yet. Add one by its manifest address below.`
- `add` textbox `Manifest address` → `Add addon` (disabled while empty). `stremio://` links work too. Refusals (alert): `That isn't an addon manifest address. It should start with https:// (or stremio://) and end in /manifest.json.`, `The address answered, but not with a Stremio addon manifest…`, `That address isn't one this server may fetch.` (outbound guard), `That addon is already installed on this profile.` (same address, 409), `A profile can have at most N addons.`
- `add-own` `Add this server's addon`: installs this server's Fetch addon with the profile's signed URL (`/addon/u/<profileId>/<key>/manifest.json`); hidden once installed.
- `toggle` switch `<name> enabled`: saved at once (`PATCH …/addons/<id> {enabled}`), the row dims.
- `reorder` arrows or drag, saved at once (`PUT …/addons/order`); put back if the save fails.
- `replace` `Replace <name>'s address` (or `Reconfigure <name>`, which also opens the addon's configure page) → textbox `Paste the new install link` → `Update address` → toast `<name> was updated`; place and enabled state kept.
- `reload` `Reload <name>'s manifest`: fetched again (`POST …/refresh`), version and catalogs updated.
- `remove` `Remove <name>` → inline alertdialog `Remove <name>?` (`…To get it back, you'd install it again from that page.`) → `Remove addon` or `Cancel`.

## How to get to it (user POV)

- Sidebar `TV` → the `Addons` tile (`/tv?section=tv-addons`). For the profile picked on the TV page.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default), no addons on Default's TV yet (the journey refuses otherwise). `node $F/scripts/web.cjs <RUN> run $F/journeys/tv-addons.cjs`.
- A third-party addon: the journey starts a tiny manifest server on `127.0.0.1:<random>` serving `Verify Addon` at `/v1/manifest.json` (v1.0.0, 1 catalog) and `/v2/manifest.json` (v2.0.0, 2 catalogs, then 3). Addons are outside Fetch, so this stands at the real boundary; the server reaches it because the admin's profiles may add loopback addresses.

Steps (`journeys/tv-addons.cjs`):

- `Add this server's addon` → `Fetch v0.3.0 <host> · catalog, meta · 10 catalogs`; the button goes.
- Refused: `<base>/v1/` (not a manifest address), `<base>/missing/manifest.json` (404 → not a manifest), `https://addon.invalid/manifest.json` (may not fetch).
- `Manifest address` = `<base>/v1/manifest.json` → `Add addon` → `Verify Addon v1.0.0 … · catalog · 1 catalog`; the same again → `That addon is already installed on this profile.`
- `Move Verify Addon up`; `Verify Addon enabled` off. `GET /profiles/<id>/addons`: `0. Verify Addon enabled false; 1. Fetch`. Reload keeps both.
- `Replace Verify Addon's address` → `/v2/manifest.json` → `Update address` → toast, `v2.0.0`, `2 catalogs`; the API keeps position 0 and enabled false.
- The stand-in now offers 3 catalogs → `Reload Verify Addon's manifest` → `3 catalogs` (API too).
- `Remove Verify Addon` → `Cancel` keeps it → again → `Remove addon`; `Remove Fetch` likewise → empty state, `Add this server's addon` back, API empty.
- Cleanup: `DELETE` any addon left; the stand-in server is closed.

## Gotchas

- **Secret in the page.** The Fetch addon's `Configure Fetch` link (and its manifest URL elsewhere) carries the profile's signed key; anyone with it can read the addon. The journey's `shot()` masks `/addon/u/<id>/<key>/` before each proof (`stremio-addon.cjs` does the same for Settings › Stremio addon).
- The on/off switch flips only when the server answers, and is disabled while a move is saving: `check()`/`uncheck()` fail with "did not change its state". Wait for it to be enabled, `click()`, then assert.
- The duplicate check is on the address, not the addon id: the same manifest under `localhost` instead of `127.0.0.1` installs a second copy.
- A member's profiles may only add public addresses (`lib/ssrf.ts`), so a loopback stand-in works only on the admin's profiles.
- `console.log` has three `400`s and a `409`: the refused addresses, deliberately.
- Not driven: drag reorder, `Move … to…`, `stremio://` links, a configurable addon's `Configure`/`Reconfigure` (opens the addon's page in a new tab), the per-profile limit, `Couldn't read manifest`, another profile picked on the TV page.
