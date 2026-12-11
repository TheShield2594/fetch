# Calendar feed

Settings › "Feeds & tokens" › "Calendar feed" (`/settings?section=calendar-feed`,
`components/settings/CalendarFeedSettings.tsx`): an iCalendar address for this
profile, for a phone or computer calendar to subscribe to. It holds upcoming
episodes of shows in progress or on the Watchlist, and Watchlist films' release
dates. API (`routes/calendar-feed.ts`): `GET|POST|DELETE /calendar/feed`, and
the feed itself `GET /calendar/feed/:profileId/:key/calendar.ics`, which takes
no sign-in: the key is the secret.

## Sub-features

- "Turn on the calendar feed" → textbox "Calendar feed address" (read-only) with
  "Copy calendar feed address", and the buttons "Replace address" and "Turn off".
- "Replace address" → confirm "Replace the calendar feed address?" → "Replace
  address": a new key. The old address answers 404.
- "Turn off" → confirm "Turn off the calendar feed?" → "Turn off": the address
  answers 404, and turning it on again makes a new one.
- The feed answers `text/calendar; charset=utf-8`, starting `BEGIN:VCALENDAR`.

## How to get to it (user POV)

Settings → Calendar feed.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/calendar-feed.cjs
```

The journey:
- turns the feed on and reads the address signed out: 200 `text/calendar`, 0
  events offline;
- Replace: a new address, the old one 404, the new one 200;
- Turn off: the last one 404, `/calendar/feed` `{enabled: false, path: null}`.

Cleanup turns the feed off if a step failed.

## Gotchas

- The address is a credential: anyone with it reads the feed. The journey never
  prints it, and blanks the textbox before every proof and before the run's own
  failure proof.
- Offline the calendar is empty. Events come from TMDB air and release dates, so
  checking an event needs a TMDB key and a show on the Watchlist.
