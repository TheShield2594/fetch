# Stats

`/stats` (`pages/StatsPage.tsx`): figures built from the watch history. API:
`GET /watch/stats` and the `/watch/stats/*` routes.

## Sub-features

- Region "<year> in review": combobox "Year in review: year", "N films and N
  episodes.", "Busiest in <month>" (a link to `/history?month=`), and "Most
  watched", with buttons "Open details for <title>".
- Region "Last 12 months": a bar per month, each a link "<Month> <year>: N
  episodes, N films. Open in History" → `/history?month=YYYY-MM`.
- Region "When you watch": list "Plays by day of the week" (images "<Day>: N
  plays") and "By hour of the day", in UTC.
- Region "All time": Films, Episodes, Plays, "Last 7 days", "Hours watched",
  "Current streak", "Longest streak". Then Milestones ("3-day streak", "10 films 2
  of 10", …).
- With no watches: "Nothing watched yet".

## How to get to it (user POV)

Sidebar "Stats"; /profile › "All stats".

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/stats.cjs
```

The journey:
- seeds three watches on three UTC days in a row, ending a minute ago (two films,
  one episode, `kitsu:` ids);
- checks the review line, Most watched, and the day chart adding up to 3;
- checks All time: 2, 1, 3, "3 plays", "3 days", "3 days", and the "3-day streak"
  milestone;
- checks the API (`totalMovies 2`, `totalEpisodes 1`, `totalPlays 3`,
  `playsThisWeek 3`);
- follows this month's bar to History.

Cleanup deletes the watches.

## Gotchas

- Without TMDB, "Hours watched" stays 0 (runtimes come from TMDB). Genres,
  networks and posters don't show either.
- The figures are date-relative, so the seeds are too. On the 1st or 2nd of a
  month (UTC) the seeds cross into the month before (on 1–2 January, the year
  before), and neither year's review nor one month bar holds all three. The
  journey stops with a precondition failure then: run it on another day.
- `innerText` of a figure has a newline between number and unit ("3\nplays").
  Normalise whitespace.
