# TV › Home rows

Which rows the TV's Home screen shows and in what order: the built-in Continue
Watching, your lists, Home folders, and every catalog of the TV's addons. Rows
can be hidden, moved, and (catalog rows only) renamed; catalog rows can also be
pinned above the rest and ticked to feed the hero. All of it is saved with one
`Save layout`, into two documents: the Home layout (order, hidden, names) and the
TV settings (pins and hero catalogs). Per profile; paired TVs pick it up on sync.

## Sub-features

- `list` region `Home rows`, intro `… N of M shown.`, list `Home rows`: one item per row with `Reorder <row>` (drag), `Move <row> up` / `down`, `Move <row> to…`, the title, where it comes from (`Built into the TV`, `Your list on this website`, `Home folders`, `<addon> · Films|Shows`, `Made on the TV`), `Not reachable from here` for an addon the server can't reach, and switch `Show <row> on Home`.
- `rename` catalog rows only: `Rename <row>` → textbox `New name for <default title>` (focused, max 80; Enter applies, Esc cancels) → the line gains `· Was “<default>”`; `Give <row> back its own name` (`Reset name`).
- `pin` catalog rows (and Home folder rows): switch `Pin <row> to the top` → `· Pinned i of n`, in pin order. Stored in TV settings `layout_settings.pinned_home_catalog_keys` as a JSON array of TV catalog keys (`<addonId>_<type>_<catalogId>`, `collection_<id>`).
- `hero` addon catalog rows: checkbox `Use <row> in the hero` → `layout_settings.hero_catalog_keys`.
- `save` `Save layout` (disabled until something changed) → `Saved. The TV picks this up within a minute while this profile is open in Fetch.`; `Discard changes` (only while dirty); a conflict notice when the TV saved in between (`This layout was …` / `These TV settings were …`); device apply status below.
- `assistant` region `Arrange with AI` (only with an AI provider saved): textbox `Describe the Home screen you want`, `Arrange`, `Improve it for me` → `POST /profiles/<id>/home-layout/assistant` with the rows and, when the TV settings loaded, `pinned`/`hero` as row keys. The answer can reorder, hide, rename, propose new rows (`Will create`), and set pins and hero rows, all as an unsaved edit; `Undo suggestion` puts back rows, pins and hero. Needs a real AI provider: not driven.
- Rows from addons and lists not arranged yet sit at the end until placed.

## How to get to it (user POV)

- Sidebar `TV` → the `Home rows` tile (`/tv?section=tv-home`). Applies to the profile picked on the TV page (the active one by default).

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/home-rows.cjs`.
- A fresh profile has only `Continue Watching`, `Watchlist` and `Collection`, none of them catalog rows, so nothing to rename, pin or put in the hero. The journey installs **this stack's own Fetch addon** on Default's TV with `POST /profiles/<id>/addons {manifestUrl}`, the manifest being `<BASE_URL>/addon/u/<profileId>/<stremioProfileKey>/manifest.json` (`GET /addon/config` gives the key). The server fetches it over loopback, which only the admin's profiles may do. That adds 10 catalog rows (`Watchlist`/`Collection` Films and Shows, `Trending Movies`, `Popular Series`, …). Adding an addon in the UI is the TV › Addons section, not mapped yet.

Steps (`journeys/home-rows.cjs`):

- **Edit.** `Rename Trending Movies` → `Hot films` + Enter (`· Was “Trending Movies”`); `Show Popular Series on Home` off (`N-1 of N shown.`); `Move Popular Movies up`; `Pin Popular Movies to the top` (`Pinned 1 of 1`); `Use Hot films in the hero` ticked.
- **Save.** `Save layout` → the saved line. `GET /profiles/<id>/home-layout`: the row `Hot films` with `defaultTitle "Trending Movies"`, `Popular Series` `hidden: true`, the new order. `GET /profiles/<id>/settings/tv`: pinned `["com.fetch.addon_movie_fetch-popular-movie"]`, hero `["com.fetch.addon_movie_fetch-trending-movie"]`.
- **Reload** keeps the name, hidden row, order, pin and hero tick.
- **Discard.** Turn `Popular Series` back on → `Discard changes` → hidden again, `Save layout` disabled, the layout version unchanged.
- **Reset name.** `Give Hot films back its own name` → `Save layout` → the API title is `Trending Movies` again.
- Cleanup: `PUT` the layout back to the rows it had (without the addon's) and the TV settings back to what they were (both with `If-Match: "<version>"`), and `DELETE /profiles/<id>/addons/<id>`.

## Gotchas

- Rows are found by their `Show <row> on Home` switch: titles repeat (`Watchlist` is both a list row and two addon catalog rows). Use rows with unique titles (`Trending Movies`, `Popular Movies`, `Popular Series`).
- A layout can't be deleted, only replaced: after a run the profile has a stored layout (version ≥ 1) with its list rows placed, instead of none. Order of the first rows can differ between a first and a later run; the journey reads the order rather than assuming it.
- Pins and hero keys live in the TV settings document, nested under `layout_settings` as JSON-array *strings*; read them with a search for the key, not at the top level.
- Both `PUT`s need `If-Match: "<version>"`; `api()` can't send it, so the journey uses `fetch`.
- The catalog rows' content needs TMDB, but nothing here loads it: the page shows no 5xx. Only the admin account's profiles may add an addon on a loopback or private address (`lib/ssrf.ts`); a member's would be refused, so this runs on the admin's Default.
- Not driven: drag reorder and `Move <row> to…`, `Not reachable from here`, the conflict notices, another profile picked on the TV page.
