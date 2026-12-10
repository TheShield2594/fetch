# Stremio addon

Each profile has a private Stremio addon URL, shown in Settings › Stremio addon.
Stremio (or Omni) installs it and reads catalogs from the addon service; the
same section chooses which catalogs appear, including one pair per custom list.

## Sub-features

- `addon-url` shows the profile's signed manifest URL (`/addon/u/<profileId>/<key>/manifest.json`), with copy and open buttons.
- `addon-manifest` answers that URL with a Stremio manifest (`id: com.fetch.addon`) through the website's `/addon` proxy.
- `addon-list-catalogs` ticking a list under `My lists` adds `movie` and `series` catalogs for it; they answer with `metas`.
- `addon-builtin-catalogs` checkboxes for Trending/Popular/Recommended/provider catalogs (their content needs TMDB).
- `addon-rotate` `Change this profile's addon URL` replaces the key; the old URL then answers 404 (not in the journey).

## How to get to it (user POV)

- Settings sidebar `Feeds & tokens` → `Stremio addon` (`/settings?section=addon`).
- From Stremio: paste the manifest URL into Add-ons → Install from URL (here: an HTTP GET does what Stremio does).

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done. `node $F/scripts/web.cjs <RUN> run $F/journeys/stremio-addon.cjs`.
- A custom list exists; the journey makes `Addon list <suffix>` with `api("POST", "/lists")` (list creation itself is proven by `lists.md`).

- **URL.** Open `/settings?section=addon`; region `Stremio addon` shows a `code` element with the manifest URL.
- **Manifest.** GET that URL (rewritten onto the run's `BASE_URL`) → `200`, `id: "com.fetch.addon"`, a `catalogs` array without the new list.
- **Tick list.** Check checkbox `Addon list <suffix>` (saves automatically). After reload it is still checked.
- **Catalogs.** Poll the manifest (up to 90 s) until it has `movie:fetch-<listId>-movie` and `series:fetch-<listId>-series`. GET `catalog/movie/fetch-<listId>-movie.json` → `200` with `metas: []`.
- **Proof.** `01-addon-section`, `02-list-ticked-after-reload`, and the manifest/catalog answers in the journal.

## Gotchas

- The addon service caches manifests (~60 s, the page says so); poll, don't assert once.
- The manifest URL is a secret per profile; the journal records it with the key replaced by `<key>`.
- The built-in catalogs (Trending, Popular, …) are listed in the manifest but need TMDB to return anything; don't use them as proof.
- The addon only starts with `FETCH_ADDON_KEY`; `fetchctl up` derives it with `tsx src/cli.ts addon-key`. A `403 addon_scope` in `logs/addon.log` means the key and the API's `API_TOKEN` disagree.
- The manifest URL holds the profile's signed key, and Settings shows it as text and a link: the journey masks the key in the page before each proof (`shot()`). Keep that for any new proof here.
