# History

`/history` (`pages/HistoryPage.tsx`, grouping in `history-groups.ts`, paging in
`history-paging.ts`): every watch, newest first, in day sections. A show's
episodes on one day fold into one row. API: `GET /watch/history`
(`q`, `type`, `month`, paging), `PATCH /watch/:eventId` (date, note),
`DELETE /watch/:eventId`, `POST /watch/delete` (several), and `POST /watch` (Undo
makes the watch again, with a new id).

## Sub-features

- **Filters:** group "Show films, episodes or both" (All / Films / Episodes);
  searchbox "Filter history by title" ("Clear the title filter"); combobox "Jump
  to a month" ("Latest", then "December (3)"…). All three are asked of the
  server and go in the URL (`?q=`, `?month=2026-10`).
- **Per watch:** "Open details for <label>", "Edit date of <label>" (group "Date
  of <label>": "When you watched <label>" `datetime-local`, "Date unknown",
  "Save date" → toast "Date changed"), "Add note to <label>" / "Edit note on
  <label>" (placeholder "What did you think?", "Save note" → toast "Note saved"),
  "Delete watch of <label>" (toast "Removed <name> from history" with "Undo").
  `<label>` is the name, plus `S1E2` for an episode.
- **A run of episodes:** "Show the N episodes of <show>" opens the list "Episodes
  of <show>".
- **Select:** the "Select" button (`aria-pressed`) shows toolbar "Selected
  watches" ("Select watches" / "N selected", "Select all loaded" / "Deselect
  all", "Delete", "Cancel") and a checkbox "Select <label>" on each watch. Delete
  → toast "Removed N watches" with Undo.

## How to get to it (user POV)

Sidebar "History".

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/history.cjs
```

The journey:
- seeds five watches through `POST /watch`: Heat (5 Oct 2026), Amélie (2 Nov),
  and Breaking Bad S1E1–E3 (1 Dec), all with `kitsu:` ids;
- checks the page lists the three;
- Films hides the show, Episodes hides the films;
- "heat" in the filter leaves Heat only;
- "October (1)" starts at October;
- adds a note to Heat (in the API);
- moves Heat to 2026-09-15 21:30 local time (the API has the browser's reading
  of it, `2026-09-15T21:30:00.000Z` in a UTC browser);
- deletes Amélie (gone from the API), then Undo (back with its date);
- in Select, opens the run, ticks S1E1 and S1E2 → "2 selected" → Delete. The API
  keeps S1E3 only.

Cleanup deletes every watch.

## Gotchas

- Without TMDB, a row's name comes from the watch, and the API keeps a sent name
  only for prefixed ids (`kitsu:…`, `tmdb:…`). A `tt…` id is named by TMDB, so
  offline it shows as the bare id, and its buttons read "… this watch". Seed with
  `kitsu:` ids. The metadata row that holds the name stays after cleanup. That
  is harmless.
- The date field is `datetime-local` in the browser's zone (UTC in this
  container); the API stores UTC. The journey works out the expected instant in
  the browser, so it holds in any zone.
- The day headings ("Monday, October 5") use the browser's locale and zone.
- The journey needs Default's history empty, as the import journeys leave it.
- Not driven: "Open details" (a title page, needs TMDB), "Date unknown",
  "Load more" paging (needs more than a page of watches), Undo after a bulk
  delete.
