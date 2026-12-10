# Data export and import

Settings › Data backs up and restores a profile. A user downloads a JSON export
of the profile (lists with their titles, watch history, series progress,
ratings, resume points, tags, settings), imports watch history from a CSV file,
clears history, and restores from an export. Every import shows what the file
holds and asks before writing, and never deletes anything.

## Sub-features

- `data-export` downloads `fetch-export-<profile>-<date>.json` (`version: 2`) for the current profile.
- `data-export-all` `Export all profiles` downloads one file for every profile this browser can open (not in the journey).
- `data-import-csv` imports watch history from `imdbId,type,season,episode,watchedAt` after an `Import <file>?` preview.
- `data-import-json` restores a JSON export (one profile's or all profiles') after an `Import <file>?` preview; `Choose another profile for it` picks the target.
- `data-import-idempotent` importing the same file again writes nothing new.
- `data-clear-history` clears the profile's watch history after an alertdialog; lists stay.
- `data-clear-ratings`, `data-duplicates` (`Find duplicates`), `data-import-external` (Letterboxd/IMDb/Simkl CSV), `data-import-stremio` exist but are not in the journey.

## How to get to it (user POV)

- Settings sidebar `This profile` → `Data` (`/settings?section=data`); it acts on the profile in use.
- Buttons in region `Data`: `Download export`, `Export all profiles`, `Import JSON export`, `Import CSV history`, `Import CSV` (with combobox `Import format`), `Import from Stremio`, `Find duplicates`, `Clear watch history`, `Clear ratings`.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done, as `Default`. `node $F/scripts/web.cjs <RUN> run $F/journeys/data-export-import.cjs`.
- A custom list `Backup <suffix>` holding `tt0111161`, made with `api()` (adding titles in the UI needs TMDB).
- The journey writes its input CSV and saves the downloaded export into its evidence folder, under `files/`.

- **CSV import.** Click `Import CSV history`, give the file chooser `history.csv` (one row: `tt0111161,movie,,,<random day>`). Alertdialog `Import history.csv?` reads `holds 1 row of watch history`; click `Import` (exact). Text `Imported 1 watch events (0 rows skipped)`. API `/watch/history?imdbId=tt0111161` has the watch.
- **Export.** Click `Download export`; Playwright's `download` event gives `fetch-export-default-<date>.json`. The file has `version: 2`, the list with `tt0111161`, and the watch.
- **Wipe.** Delete the list via API. Click `Clear watch history`; in alertdialog `Clear Default's watch history?` click `Clear watch history`. API history is empty.
- **Restore.** Click `Import JSON export`, give it the downloaded file. Alertdialog `Import <file>?` reads `holds N lists (M titles)…`; click `Import`. Text `Imported N watch events, M list items, …` with both ≥ 1. API: the list is back with `tt0111161`, the watch is back.
- **Import again.** Same file, `Import`. Text shows `0 list items`; API history row count and the watch's `plays` (1) are unchanged.
- **Proof.** `01-csv-preview`, `02-csv-imported`, `03-wiped`, `04-json-preview`, `05-json-restored`, `06-json-reimport`, the export file itself, and the API reads in the journal.

## Gotchas

- The import message's watch-event count is the number of readable events in the file, not rows written (`summary.watchEvents` in `web/apps/api/src/routes/export.ts`): re-importing a file says `Imported N watch events` (N = the events in the file) while writing none. `list items` is rows written. Prove "nothing duplicated" from `/watch/history`, not from the message.
- The result text sits after an icon inside the paragraph; don't anchor a regex with `^`.
- Imports skip a watch the profile already has on the same day. The journey picks a random day so re-runs on one stack still import their CSV row.
- The file chooser opens from the button; set files through Playwright's `filechooser` event, not by finding an `<input type=file>`.
- `Clear watch history` can't be undone, and a connected Trakt/Simkl may bring history back; on this stack none is connected.
- A JSON import also restores the file's profile settings (appearance, parental limits) onto the target profile.
