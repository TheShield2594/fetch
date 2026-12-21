# TV › Home folders

Rows of tiles of a person's own making on the TV's Home screen: a *folder row*
(e.g. "Studios") holds *folders* (tiles), each filled from one or more sources
(one of your lists, TMDB, a Trakt list, an addon catalog). Edited on the website
as a draft and saved as one document per profile (`GET`/`PUT /collections`, with
`If-Match` versioning); paired TVs pick it up on their next sync. Rows can be
shared as a link or file and imported from a link, a file or pasted JSON
(including Nuvio exports).

## Sub-features

- `rows` toolbar `Home folders` › `New folder row`: a row titled `New folder row` with one folder `New folder` already in it. Row header button `<title> N folders · opens as <tabs|rows|like Home>[ · pinned to the top]`; `Reorder <row>`, `Move <row> up/down`.
- `row-settings` `Settings for <row>` → group `Settings for <row>`: textbox `Folder row title`, group `Layout on the TV` (`Tabs` / `Rows` / `Like Home`, aria-pressed), switches `Pin to the top of Home`, `Show an “All” tab`, textbox `Backdrop image`, `Delete row` (toast `Deleted <row>` with `Undo`), `Close row settings`.
- `folders` list `Folders in <row>`: tile buttons `<folder>, in <row>. N source(s)|No sources. Alt and the arrow keys move it.` (aria-pressed when open), and `Folder` to add one. Drag (mouse) or Alt+arrows (keyboard) move tiles, also between rows.
- `folder-editor` group `Editing folder <folder>`: `Emoji for <folder>`, `Folder title`, group `Tiles in <folder>` (`Poster` / `Wide` / `Square`), combobox `In row`, `Move <folder> left/right` with `i of n`, `Remove folder <folder>` (toast `Removed <folder>` + `Undo`), `Close folder`, list `Sources in <folder>` with `Remove <source>` / `Edit <source>` (Discover only), Artwork (details).
- `sources` `Add source` → group `Source`: `Your list` (combobox `List`: Watchlist and your custom lists, `Show` films/shows), `TMDB` (combobox `From`: `Discover (filters)`, `TMDB list`, `Film collection`, `Studio / company`, `TV network` (combobox `Network`, e.g. Netflix id 213), `Actor`, `Director`), `Trakt` (`Trakt list id`), `Addon` (`Addon manifest URL` → `Load` → `Catalog from <addon>`); `Add source`, `Preview`, `Cancel`.
- `save` sticky bar: status `Saved` / `Unsaved changes`, `Discard`, `Save` → toast `Home folders saved`. A save over a newer TV save shows a conflict notice (`These Home folders were …`). Leaving with unsaved changes asks first.
- `share` toolbar `Share` (disabled with nothing saved) → region `Share Home folders`: checkboxes in `Folder rows to share`, notes (sources from your own lists are private and left out, with any folder they leave empty; addon addresses may carry keys), `Create link` → textboxes `Share link` and `TV import address`, the twelve-character code, `Make another`; `Download file`, `Copy JSON`. Links last a week; stopped on `/share-setup` (`Open links` › `Stop sharing` → alertdialog `Stop sharing <label>?` → `Stop sharing`; then `No links are open.`).
- `import` toolbar `Import` → region `Import Home folders`, group `Import from` (`File` / `Paste` / `Link`): `Link or code` → `Open` → list `Folder rows to import` (checkboxes), group `How to import` (`Add to mine` / `Replace mine`), `Import N row(s)`; nothing is stored until Save. A stopped or unknown link: alert `That link isn't one, or it was turned off or has run out.`.
- `assistant` region `Build folders with AI` (only with an AI provider saved; otherwise a line linking `Settings › AI recommendations`): textbox `Describe the folders you want`, group `Ideas` (`Genres`, `My streaming services`, `Decades`, `Moods` fill the textbox), `Build folders`, `Suggest some`, checkbox `Find covers too` (on: after the build, `POST …/collections/cover-suggestions` per row, at most 12 folders a call, fills covers of the new folders; status `Found covers for N of M new folders.`) → `POST /profiles/<id>/collections/assistant` → the new rows and folders land as an unsaved edit, list `What was made` (`New row “…”` / `Added to “…”`, each folder with what it holds), a `Home rows` link, `Undo suggestion` while nothing else changed. Folders are TMDB Discover sources (streaming services as `withWatchProviders` + `watchRegion`, studios as `withCompanies`, TV networks as `withNetworks`, shows only). More ideas: `From what I watch`, `Studios`, `TV networks`, `Tidy my folders`; a tidy-up's renames, merges and removals are listed as `What was changed`. Needs a real AI provider: not driven.
- `for-other` on the TV page a different profile can be picked; the section then edits that profile's document (`/profiles/<id>/collections`, `Folders here can use <name>'s own lists, not yours.`). Not driven.

## How to get to it (user POV)

- Sidebar `TV` → the `Home folders` tile (`/tv?section=home-folders`); also the command palette's `Go to Home folders`. Applies to the active profile.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). Default has no folder rows (the journey refuses to start otherwise). `node $F/scripts/web.cjs <RUN> run $F/journeys/home-folders.cjs`.

Steps (`journeys/home-folders.cjs`):

- **Build.** `New folder row`; in `Settings for New folder row` rename to `Weekend picks`, `Layout on the TV` › `Rows`, `Pin to the top of Home` on. Open the `New folder` tile → `From my watchlist`, `Wide`, source `Your list` › Watchlist. `Folder` → `Netflix shows`, source `TMDB` › `TV network` › Netflix. Row header reads `2 folders · opens as rows · pinned to the top`.
- **Save.** `Save` → `Saved` + toast. `GET /collections` (version 1): `viewMode ROWS`, `pinToTop true`, folders `From my watchlist [LANDSCAPE] ← fetch "Watchlist"`, `Netflix shows ← tmdb/NETWORK 213`. Reload keeps it.
- **Edit.** `Move From my watchlist right` → `2 of 2`, Save, the API order flips. `Remove folder` → `Undo` restores it; remove again → `Discard` → back to `Saved`, the API unchanged.
- **Share and import.** `Share`: the note `1 source reads from your own lists, which only you can see. It's left out, with any folder left empty.` → `Create link` (link and code masked in proof). `Delete row`, Save → `No folder rows yet`. `Import` › `Link` › the link › `Open` → `Folder rows to import` lists `Weekend picks` → `Import 1 row` → Save: the row comes back with `Netflix shows` only, still Rows and pinned.
- **Stop the link.** `/share-setup` › `Stop sharing` (each open link) → `No links are open.`; importing the same link now → `That link isn't one, or it was turned off or has run out.`.
- Cleanup: any rows left are cleared with `PUT /collections` (`If-Match: "<version>"`), and any open link is stopped on `/share-setup`.

## Gotchas

- A new row is not empty: it comes with a `New folder` tile, and new folders are all named `New folder` until renamed: re-find the editor by its new name (`Editing folder <title>`) after typing.
- **Own-list sources don't travel.** A share drops `Your list` sources (they're private) and any folder left without sources; a row filled only from your lists isn't offered at all (`Only your own lists fill it…`). So the round trip returns one folder, not two: that is the design, not a bug.
- `/setup-shares` wants the browser's session; the API token gets `session_required`. Stop links in the UI (the journey's `stopShares()`), or a failed run leaves them open for a week. Opening a wrong or stopped link counts toward `Too many wrong links. Wait a few minutes…`.
- `PUT /collections` needs `If-Match: "<version>"` from the last `GET` (412 otherwise); `api()` sends no extra headers, so the cleanup uses `fetch`.
- **No TMDB key.** Adding a TMDB source works offline; the folder editor's live preview (`POST /api/collections/preview`) and the Discover filters' providers (`/api/collections/watch-providers`) answer 503. Expected in `console.log`, with a 404 from opening the stopped link. With a key, `Preview` shows real titles; not verified here.
- Not driven: drag and drop and Alt+arrow moves (only the editor's `Move … right` button is), moving between rows, File/Paste import, Download file, Copy JSON, or the conflict notice.
