# IMDb and Simkl imports

Settings › Data › "Import from another tracker" also takes IMDb's and Simkl's
exports. Both carry IMDb ids, so nothing is looked up on TMDB: these work on the
stock stack. Each format goes to a different place: IMDb ratings to ratings,
the IMDb watchlist to the Watchlist, any other IMDb list to a custom list named
in the form, and Simkl to watch history and ratings.

## Sub-features

- `imdb-ratings` `IMDb ratings export` (`Const,Your Rating,Date Rated,…,Title Type`): each row's 1–10 rating on its `Date Rated`; `TV Series` rows rate the series. A row without a title id (`nm…`) is skipped. Result `Imported 0 watch events, N ratings (N rows skipped)`.
- `imdb-watchlist` `IMDb watchlist export` (`Position,Const,…,Title Type`): films and series onto the Watchlist; episodes, games and podcasts skipped. Result `…, N list items (N rows skipped)`.
- `imdb-list` `IMDb list export, into a list`: a textbox `List name` appears, `Import CSV` stays disabled until it has a name; the review names the list ("for the list “<name>”"); a custom list of that name is made (or reused) with the titles.
- `simkl` `Simkl export` (`Title,Year,Type,WatchedDate,Rating,ImdbId,Season,Episode`, column names matched loosely): a play per row with a `WatchedDate`, episodes as `Season`/`Episode` of the series id, and `Rating` (>0) as a rating. Rows without an IMDb id skipped.
- `import-wrong-file` a file without the columns the format needs → alert: `Unrecognized IMDb list export header: needs Position, Const and Title Type columns` (a ratings export has no `Position`), `Unrecognized IMDb ratings export header` (from the code; not driven), `Simkl export must include an imdb id column`. API `400 bad_format`, nothing written.

## How to get to it (user POV)

- Settings › `Data` (`/settings?section=data`), "Import from another tracker": combobox `Import format`, button `Import CSV`, then the review alertdialog `Import <file>?` → `Import`.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/imdb-simkl-import.cjs`.
- The titles it uses start absent (checked): Oldboy, The Wire (ratings), Moon, Dark (Watchlist), Paddington 2 (list), Before Sunrise, Fargo (Simkl). A `finally` removes what it imported. Its CSVs are kept under `<evidence>/imdb-simkl-import/files/`.

- **IMDb ratings.** Oldboy 8, The Wire 10 (`TV Series`), a person id → review "holds 3 rows" → `Imported 0 watch events, 2 ratings (1 row skipped)`; API `GET /ratings/movie/tt0364569` 8, `/ratings/series/tt0306414` 10.
- **Wrong file.** The same file as `IMDb watchlist export` → the "needs Position, Const and Title Type" alert.
- **IMDb watchlist.** Moon, Dark, a `TV Episode` → `Imported 0 watch events, 0 ratings, 2 list items (1 row skipped)`; both on the Watchlist, the episode not.
- **IMDb list.** `Import CSV` disabled, `List name` = `IMDb picks <stamp>`, enabled; Paddington 2 → review mentions the list → `…, 1 list item (0 rows skipped)`; API: a `custom` list of that name holding `tt4468740`.
- **Simkl.** Before Sunrise (2024-02-02, ★9), Fargo S1E1 (2024-02-03), a row with no id → `Imported 2 watch events, 1 rating (1 row skipped)`; API plays on those dates, Fargo's as season 1 episode 1, Before Sunrise rated 9.
- **Simkl wrong file.** No id column → `Simkl export must include an imdb id column`.
- **Proof.** `01-imdb-ratings-review` … `07-simkl-wrong-file`, the CSVs, plus the API reads.

## Gotchas

- The result line has an icon before its text; match it unanchored (`/Imported .* skipped\)/`), and with `toHaveText` for the exact counts.
- After a refusal, the next pick clears the alert; the journey reads the alert only right after each wrong file.
- Without TMDB the imported titles have no names or posters in lists; the import doesn't need them.
- The "into a list" import reuses an existing custom list of the same name rather than making a second one; the journey's name is run-stamped.
