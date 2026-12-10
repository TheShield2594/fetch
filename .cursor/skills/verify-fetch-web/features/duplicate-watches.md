# Duplicate watches

Settings › Data › "Duplicate watches" finds watches recorded more than once that
the same-day rule can't catch: the same title watched twice within 36 hours (the
same evening dated a day apart by two sources), or a "date unknown" mark beside a
dated watch. Every group starts ticked; the user unticks real rewatches and
merges the rest after a review. Each merged title keeps the watch marked "kept".

## Sub-features

- `dup-find` `Find duplicates` (then `Look again`) → "N possible duplicates. Untick any that were really watched twice." and list `Possible duplicate watches`: one item per group, checkbox `Merge <title>` (ticked), then each watch's date (or `Date unknown`), `· N plays`, `· from Trakt`, and `· kept` on the one that stays. Nothing found → status `No duplicate watches found.`
- `dup-untick` unticking a group changes the button to `Merge N selected` (disabled at 0).
- `dup-review` `Merge N selected` → alertdialog `Merge N duplicates?` ("Each selected title keeps one watch, the one marked “kept”, with the most plays any copy had and any note … can't be undone. Nothing changes on Trakt …") → `Merge` / `Cancel`.
- `dup-merge` `Merge` → status `Merged N duplicates, removing N extra watches.`; merged groups leave the list, unticked ones stay (unticked).
- `dup-kept` afterwards each merged title has exactly one watch, the `keepId` the scan named; an unticked title keeps all its watches.

## How to get to it (user POV)

- Settings › `Data` (`/settings?section=data`), section "Duplicate watches", below the imports.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/duplicate-watches.cjs`.
- Duplicates can't be made through an import (they skip same-day copies and re-imports), so the journey records them with `POST /watch`: Heat (`tt0113277`) 2023-06-10 22:30 and 2023-06-11 20:00; Amélie (`tt0211915`) 2023-07-01 plus `dateUnknown: true`; Up (`tt1049413`) 2023-08-01 and 2023-08-02 (the "real rewatch"). The three must have no plays at the start (checked); a `finally` deletes all their plays.

- **Find.** In region `Data`, `Find duplicates`. In list `Possible duplicate watches`: `Merge <label>` ticked for all three, one `· kept` line each, `Date unknown` on Amélie's. `GET /watch/duplicates` gives each group's `keepId`.
- **Untick and merge.** Untick Up; `Merge 2 selected` → alertdialog `Merge 2 duplicates?` → `Merge` → status `Merged 2 duplicates, removing 2 extra watches.`; Heat gone from the list, Up still there and unticked.
- **Side effects.** `GET /watch/history?imdbId=`: Heat and Amélie one play each, its id the `keepId`; Up two.
- **Look again.** Only Up is offered.
- **Proof.** `01-duplicates-found`, `02-merge-review`, `03-merged`, `04-look-again`, plus the API reads.

## Gotchas

- Rows are labelled by the title's stored name, else its IMDb id. With no TMDB key, a watch's `name` goes to the metadata cache but not to the item the scan reads, so the rows read `tt0113277` etc. The journey takes each label from `GET /watch/duplicates` (`title ?? imdbId`, as the web app does) rather than hard-coding names.
- `Merge 2 duplicates?` and the result counts assume nothing else on the profile is a duplicate; on a stack where other journeys left near-duplicate plays the counts would differ. The `data-export-import` journey's plays are on one day each and don't pair up.
- Two watches 24 hours apart are offered even when they were real rewatches: that is the design (the user unticks them), and why Up is in the set.
- Trakt-sourced copies (`· from Trakt`) need a connected Trakt; not driven here.
