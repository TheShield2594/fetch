# Sync status (job status)

Settings › "This server (admin)" › "Sync status"
(`/settings?section=job-status`, `components/settings/JobStatusSettings.tsx`,
`MetadataSyncSettings.tsx`): the server's scheduled jobs. The sidebar badge
reads "All healthy" or the trouble. Each job shows "<ms> · <when>" and "Run
<job> now". Failing jobs and jobs that overran are listed first. Under
"Metadata" is "Refresh stalest metadata". API: `GET /settings/job-status`
(`{failures, runs: [{job, at, durationMs, runnable}]}`),
`POST /settings/jobs/:name/run` (409 when it's already running), and
`POST /metadata/refresh-all`.

## Sub-features

- **Run now:** status "Started. It runs with the others in its group." The page
  reads the times again about 5 s later (`REFRESH_AFTER_RUN_MS`). A job already
  running says "Already running."
- **Refresh stalest metadata:** confirm "Refresh stalest metadata" ("Re-fetch
  posters and details…") → "Refresh now" → "Refreshed N of the M stalest items
  (T in library)". Without TMDB the alert reads "Add a TMDB API key in Settings
  to load movie and show details."
- On a fresh stack the jobs are `auth-cleanup` ("Sign-in record cleanup") and
  `ai-recommendations` ("AI recommendations refresh"). Trakt, Simkl, media
  servers and others appear once they are set up.

## How to get to it (user POV)

Settings → "Sync status" (admins only).

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/sync-status.cjs
```

The journey:
- on a stack under 2 minutes old, starts `auth-cleanup` through the API so it
  is listed;
- lists the jobs from the API and the page;
- "Run Sign-in record cleanup now" (by name: the list is ordered by last run).
  The API's `at` for `auth-cleanup` moves on; the page's own reread 5 s later
  carries the new run, and the row shows its "<n> ms · just now";
- runs "Refresh stalest metadata" → "Refresh now". It passes on "Refreshed N of
  the M stalest items (T in library)" or on the missing-TMDB alert, and fails
  on any other alert.

## Gotchas

- Scope "Refresh now" to the confirm (`alertdialog "Refresh stalest metadata"`):
  the page holds another button whose name contains "Refresh now".
- With an empty library (a fresh stack) the refresh works without TMDB and
  reads "Refreshed 0 of the 0 stalest items (0 in library)"; with titles and no
  TMDB key it shows the alert. The text sits after an icon, so match it with
  `/Refreshed \d+ of/`, not an anchored `^Refreshed`.
- A job appears only after its first run, and the scheduler defers the first
  run 2 minutes after start-up (`DEFERRED_FIRST_RUN_MS`). On a younger stack the
  list is empty, so the journey starts `auth-cleanup` itself
  (`POST /settings/jobs/auth-cleanup/run`) before driving the page.
- Not driven: a failing job (red rows and the Settings badge) and a job that
  overran. Both need a job that fails, which needs an outside service such as
  Trakt.
