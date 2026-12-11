# Profile page

`/profile` (`pages/ProfilePage.tsx`): the profile in use, at a glance. Heading
= its name, "Primary"/"Kids" chips, "Edit profile" (the same dialog as Settings ›
Profiles, "Edit <name>"), "Switch profile" (the "Who's watching?" picker). Then:
- region "Watched": Films, Episodes, "Hours in <year>", Ratings, and "All stats";
- region "Lists": each list with its count, and "Open lists";
- region "Connected services": Trakt, Simkl, MDBList, Media servers, with their
  status;
- region "Notifications and data": "Notifications for <name>", and "Export
  <name>'s data" (the same JSON as Settings › Data).

## Sub-features

- The counts come from `/watch/stats` and the lists from `/lists`.
- Edit profile → "Save changes" renames everywhere: the heading, the sidebar,
  and `GET /profiles`.
- The export downloads `fetch-export-<name>-<date>.json` with the keys
  `version, exportedAt, profile, collections, lists, watchEvents,
  seriesProgress, ratings, playback, tags`.

## How to get to it (user POV)

The profile menu (sidebar foot, "Profile menu, <name>") → its first entry,
"<name> Your profile". Or the command palette's "Go to your profile".

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/profile-page.cjs
```

The journey:
- seeds a film and an episode (`kitsu:` ids) and a Watchlist title;
- opens the page from the profile menu;
- checks Films 1, Episodes 1, "Watchlist 1 title";
- renames Default through Edit profile (the API agrees);
- downloads the export and checks that both watches are in it;
- opens Switch profile.

Cleanup renames it back and removes the seeds.

## Gotchas

- The profile menu is a `dialog` named "Profile menu", not a `menu`. Its link to
  the page is named "<initials> <name> Your profile".
- Remove a list title with `DELETE /lists/:listId/items/:type/:imdbId`. There is
  no item-id route.
- "Watched" counts go through the stats cache, so they are right on a fresh
  page load and not instantly after a change made in another tab.
