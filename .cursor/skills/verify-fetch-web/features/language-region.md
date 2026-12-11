# Language & region, and About

Settings › "Metadata" › "Language & region" (`/settings?section=preferences`,
`components/settings/PreferencesSettings.tsx`): saves each control as it changes
(the "Saved" status, `AutoSaveStatus`). API: `GET|POST /settings/preferences`
(`{language, region, spoilerProtection, streamingProviders, availableProviders}`).
Settings › "About" (`/settings?section=about`): "Fetch v<version>", the same as
`GET /version`'s `server`.

## Sub-features

- **Metadata language:** combobox "Metadata language", searchbox "Filter
  languages". It is the server's, so only the admin changes it.
- **Streaming region:** combobox "Streaming region", searchbox "Filter
  regions". It is the account's.
- **Show on Discover:** group "Show on Discover", a checkbox per service
  (Netflix, Amazon Prime Video, Disney+, Apple TV+, Hulu, Max, Paramount+, …),
  up to a limit ("Up to N. Untick one to choose another.").
- **Spoiler Protection:** a switch; hides series descriptions in Stremio for
  unfinished shows.
- **Ask when I watched:** a switch kept in this browser only (localStorage
  `fetch:skipWatchDate`). Off means Mark watched logs "now" with Undo and Change
  date.

## How to get to it (user POV)

Settings → Language & region; Settings → About.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/language-region.cjs
```

The journey:
- filters languages ("german") and picks de-DE, then filters regions and picks
  DE;
- ticks Netflix and Max, and turns Spoiler Protection on. Each is checked in the
  API;
- flips "Ask when I watched", which shows up in localStorage, not the API;
- reloads: all kept;
- checks About against `/version`.

Cleanup posts the old preferences back and flips the switch back.

## Gotchas

- A language filter keeps the current choice in the list (filtering "german"
  leaves "English (US) (en-US)" too), so select by value (`de-DE`), not by
  position.
- Saves are asynchronous. Poll the API (`expect.poll`) rather than reading it
  straight after the click.
- What these change (TMDB's language, Discover's provider rows, Stremio
  descriptions) needs TMDB, and is not driven.
