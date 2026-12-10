# Letterboxd import

Settings › Data › "Import from another tracker" takes a Letterboxd export file.
The format is picked first; the file is reviewed before anything is written.
Letterboxd rows carry a film's name and year but no IMDb id, so the API matches
each one on TMDB; rows it can't match are skipped and counted.

## Sub-features

- `lb-formats` combobox `Import format`: `Letterboxd diary (diary.csv)`, `Letterboxd ratings (ratings.csv)`, `Letterboxd watched films (watched.csv, after the diary)`, `Letterboxd watchlist (watchlist.csv)` (plus the IMDb and Simkl formats).
- `lb-review` `Import CSV` → file chooser → alertdialog `Import <file>?` ("<file> holds N rows … it never deletes anything, and entries already here are skipped") with `Import` / `Cancel`.
- `lb-wrong-file` a file whose header isn't the chosen export → alert `Unrecognized Letterboxd export header` (API `400 bad_format`); nothing written.
- `lb-diary` diary.csv → a watch event per row on its `Watched Date`, and its `Rating` as the title's rating. Result line `Imported N watch events, N ratings (N rows skipped)`.
- `lb-reimport` the same file again adds no plays.
- `lb-watchlist` watchlist.csv → the films on the Watchlist (`…, N list items …`).
- `lb-unmatched` a row TMDB can't match counts in `(N rows skipped)`; with no TMDB key every row does.

## How to get to it (user POV)

- Settings › `Data` (`/settings?section=data`), section "Import from another tracker". Letterboxd's own export (Settings › Import & Export on letterboxd.com) gives the CSVs.

## Driving it with web.cjs

Preconditions:

- **A TMDB key.** `TMDB_API_KEY=<key> $F/scripts/fetchctl up "$RUN"`; `fetchctl doctor` shows `info tmdb: {"configured":true,…}`. Without it the journey fails at the diary import and says so.
- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/letterboxd-import.cjs`.
- Parasite (`tt6751668`), Spirited Away (`tt0245429`) and Arrival (`tt2543164`) must not be on the profile yet (checked). The journey writes its CSVs to `<evidence>/letterboxd-import/files/`.

- **Wrong file.** In region `Data`, `Import format` = `Letterboxd diary (diary.csv)`, `Import CSV`, choose an IMDb ratings CSV, `Import` → alert `Unrecognized Letterboxd export header`; API: no play or rating for Parasite.
- **Diary.** diary.csv with Parasite 2019 (★4.5, watched 2024-03-01) and Spirited Away 2001 (★5, rewatch, watched 2024-04-05): review says "holds 2 rows" → `Import` → `Imported 2 watch events, 2 ratings (0 rows skipped)`. API: one play each on those dates (`GET /watch/history?imdbId=`), a rating each (`GET /ratings/movie/<id>`).
- **Again.** The same file: still one play each.
- **Watchlist.** `Letterboxd watchlist (watchlist.csv)` with Arrival 2016 → result mentions `1 list item`; Arrival in `GET /lists/<watchlist>/items`.
- **Proof.** `01-wrong-file-refused`, `02-diary-review`, `03-diary-imported`, `04-watchlist-imported`, the CSVs under `files/`, plus the API reads.

## Gotchas

- **Verified here only up to the TMDB boundary.** On the stock stack (no key) the run proves the wrong-file refusal and the review, then fails as designed with "needs TMDB: both diary rows were skipped…". The diary, re-import and watchlist steps have not been run against real TMDB matches yet; the first run with a key may need its expectations (dates, rating scale, the result wording) adjusted. Treat that run as the journey's first real proof.
- The result line has an icon before the text: match it with an unanchored regex.
- The ratings and watched-films formats (`ratings.csv`, `watched.csv`) are not driven.
- Cleanup (in a `finally`) deletes every play and rating of Parasite and Spirited Away and Arrival's Watchlist entry, which is why the precondition insists they start absent.
- A TMDB key is a secret: pass it in the environment only. It is not written to `run.env` or the evidence.
