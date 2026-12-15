# Media servers (Jellyfin sign-in)

Settings › "Connected apps" › "Media servers" (`/settings?section=media-servers`,
`components/settings/MediaServersSettings.tsx`): a profile's own Plex, Jellyfin
and Emby sign-ins. What the profile watched on a server comes into Fetch (plays
and resume points), and a play recorded in Fetch is marked played there. API:
`GET /media-servers`, `POST /media-servers/:provider/sign-in`,
`PATCH|DELETE /media-servers/:id`, `POST /media-servers/:id/sync`,
`POST /media-servers/:id/libraries/refresh`; the server side is
`api/src/lib/media-servers.ts`.

## Sub-features

- **Sign in (Jellyfin, Emby):** the form "Sign in to Jellyfin" with the textboxes
  "Jellyfin server address", "Jellyfin user name" and "Jellyfin password", then
  "Sign in to Jellyfin". A refused password shows the alert "The server refused
  the sign-in". The password box is emptied after a sign-in.
- **The signed-in server** (list "Signed-in servers", one item per server,
  labelled "<server name> (Jellyfin)"):
  - "Signed in as <user> · Not synced yet", then "Synced <time>";
  - "Sync <label>": status "Brought in 1 film, 1 episode, 1 to resume." or
    "Nothing new on the server.";
  - "Import watch progress (what you watched there, and where you stopped)";
  - "Libraries to read": a checkbox per film, series or mixed library (music and
    other kinds are left out), and "Check the server for libraries";
  - "Remove <label>" → inline confirm "Remove <label>?" → signs out on the server
    (`POST /Sessions/Logout`) and forgets the sign-in. Imported plays stay.
- **Marked played there:** a play recorded in Fetch for a title the last sync
  indexed is sent as `POST /UserPlayedItems/<item>?userId=<user>` (Jellyfin).
- **Reach:** only the admin's profiles may use a private or loopback address.

## How to get to it (user POV)

Settings → Media servers; also step "Plex, Jellyfin or Emby" of the setup
wizard, and the TV setup page.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/media-servers.cjs
```

The address is one the user types, so a stand-in Jellyfin on 127.0.0.1 plays the
server (see "Stand-ins" in `../SKILL.md`). It answers `/System/Info/Public`
(Jellyfin 10.10), `/Users/AuthenticateByName` (one user, a made-up password),
`/UserViews` (Films, Shows, Music), `/Items` (three films and one series'
episode, with IMDb ids and the user's play data), `/UserPlayedItems/<id>` and
`/Sessions/Logout`, and records every request. It proves the app's side only,
never a real Jellyfin's. As the admin, the journey:

- signs in with a wrong password (refused, nothing saved), then the right one:
  the server, the user and Films and Shows ticked (Music not offered), and the
  sidebar's "Media servers" status reads "1 server" without a reload; the
  server's token is not in `GET /media-servers`;
- syncs: one dated film and one dated episode in `/watch/history`, one resume
  point in `/playback`, and the films and episodes read with the token; a second
  sync brings in nothing;
- records a play through the API (marking a title watched on the website needs
  its TMDB title page) and checks the stand-in got `POST /UserPlayedItems/…`
  with the user's id and token;
- unticks Shows (saved in the API, kept after a reload);
- removes the server: the stand-in gets the sign-out, the API lists none.

Cleanup removes any sign-in left, the watches and the resume point.

## Not driven

- **Plex:** signs in with a code entered at plex.tv/link, an address the user
  doesn't type, so no stand-in may play it.
- **Emby:** the same form as Jellyfin, under `/emby` and with
  `X-Emby-Authorization`; not driven separately.
- A member's profile refused a private address: the API's own tests cover it.

## Gotchas

- The library checkboxes follow the saved list, so `uncheck()` fails ("did not
  change its state"). Click and wait for `not.toBeChecked`.
- The wrong-password step leaves one expected `401` in `console.log`.
- The section's state in the sidebar and header ("1 server · …") follows a
  sign-in, sync or removal without a reload; before 2.0.0-beta.4 it kept saying
  "Not set up" until the page was reloaded.
