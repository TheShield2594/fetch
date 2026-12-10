# Tags

A profile's own labels for titles. A tag is made by typing it on a title's
details panel; Settings › Tags lists every tag with how many titles carry it,
renames it in place, deletes it after a review, and links each one to the Shelf
narrowed to its titles.

## Sub-features

- `tag-add` in a title's dialog (`Open details for <title>`), heading `Tags`, combobox `Add tag` (placeholder `Add tag…`): a name and Enter adds the pill `Remove tag <name>` and clears the box. A new name makes the tag; a known one is suggested from a datalist.
- `tag-remove` `Remove tag <name>` on the pill takes it off that title. The tag itself stays (`0 titles` in Settings).
- `tags-list` Settings › `Tags` (`/settings?section=tags`): one row per tag, a link with the tag's name and `N title(s)` under it; `No tags yet. …` when there are none.
- `tag-rename` `Rename <name>` swaps the row for textbox `New name for <name>` (focused), `Save`, `Cancel` (or Escape). A name another tag has → alert `There's already a tag called “<name>”.` (API `409`), nothing changed.
- `tag-filter` the tag's link opens `/?tag=<id>`: the Shelf's Library shows only titles carrying it, with chip `<name>` and its button `Stop showing only <name>`, which clears the filter.
- `tag-delete` `Delete <name>` → alertdialog `Delete <name>?` ("N title(s) will lose it. The titles themselves stay where they are." or "No titles carry it.") → `Delete`. The titles stay on their lists.

## How to get to it (user POV)

- Shelf (or any title card) → `Open details` → the panel's `Your tracking` region → `Tags`.
- Settings › `Tags` (in "This profile"), and from there each tag's link to the Shelf.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/tags.cjs`.
- Titles: adding them in the UI needs TMDB, so the journey puts "The Godfather" (`tt0068646`) and "The Shawshank Redemption" (`tt0111161`) on the Watchlist with `POST /lists/<watchlist>/items {type, imdbId, title}`. It removes them, and its tags, at the end in a `finally`.

- **Add.** `/`, `Open details for The Godfather` (`.last()`: the Watchlist row and the Library grid both have one) → dialog `The Godfather` → `Add tag` = tag A, Enter → `Remove tag A`. API `GET /tags?type=movie&imdbId=tt0068646` has A.
- **Add and remove.** The Shawshank Redemption: add B and C, then `Remove tag C`. API: B, not C.
- **List.** `/settings?section=tags`, region `Tags`: A `1 title`, B `1 title`, C `0 titles`.
- **Clash.** `Rename B` → `New name for B` = A → `Save` → the "already a tag called" alert; `Cancel`.
- **Rename.** `Rename A` → A′ → `Save`; the row reads A′; API shows A′ on The Godfather.
- **Filter.** Click the A′ link → URL `/?tag=<uuid>`, chip `Stop showing only A′`, The Godfather's card, no Shawshank card. Click the chip button → no `tag=`, Shawshank back.
- **Delete.** `Delete A′` → alertdialog `Delete A′?` with "1 title will lose it…" → `Delete`. API `/tags` without A′; The Godfather still in `GET /lists/<watchlist>/items`.
- **Proof.** `01-godfather-tagged`, `02-shawshank-tagged`, `03-tags-listed`, `04-rename-clash`, `05-shelf-narrowed`, `06-delete-review`, `07-tag-deleted`, plus the API reads.

## Gotchas

- No TMDB key: the panel opens with the name the title was added under and no poster; `/api/meta/movie/<id>/bundle` answers `503`, and `/api/ratings/movie/<id>` answers `404` for an unrated title. Both are expected in `console.log`, as is the `409` from the clash step.
- The tags API is per profile and the journey calls it without `x-profile-id`, so it relies on Default being the only profile, as the other API-checking journeys do.
- Tag names are unique per profile, case as typed; the journey suffixes its names with a run stamp so repeat runs don't meet old tags.
- Episode tags don't show on the Shelf filter (no card for an episode); only films and shows are driven here.
