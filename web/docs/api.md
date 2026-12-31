# API reference

The Fetch API is a Fastify service on port `7000`. Everything the web UI
does goes through it, so anything here is fair game for a script, a shortcut, a
Home Assistant automation, or your own client.

This is a reference for the endpoints as they behave today. It is not a
stability promise — Fetch is a self-hosted app with one supported client, and
routes do change between versions. Pin `FETCH_IMAGE_TAG` if you build
something on top of it, and check `GET /version` (below): its `apiVersion` goes
up whenever a route the TV app uses changes incompatibly. Which TV app versions
work with which server versions is in [compatibility.md](compatibility.md).

- [Authentication](#authentication)
- [Profiles](#profiles)
- [Conventions](#conventions)
- [Endpoints](#endpoints)
  - [Health and metrics](#health-and-metrics)
  - [Search and metadata](#search-and-metadata)
  - [Discovery](#discovery)
  - [Watch history](#watch-history)
  - [Series progress](#series-progress)
  - [Check-in and scrobbling](#check-in-and-scrobbling)
  - [Playback progress (resume points)](#playback-progress-resume-points)
  - [Ratings](#ratings)
  - [Lists](#lists)
  - [Tags](#tags)
  - [Calendar](#calendar)
  - [Profiles API](#profiles-api)
  - [Devices](#devices)
  - [Collections](#collections)
  - [Settings and API keys](#settings-and-api-keys)
  - [AI recommendations](#ai-recommendations)
  - [Trakt](#trakt)
  - [Stremio add-on](#stremio-add-on)
  - [Push notifications](#push-notifications)
  - [Notification channels](#notification-channels)
  - [Export and import](#export-and-import)
  - [Webhooks](#webhooks)

## Authentication

Every endpoint needs a bearer token, which is one of four things:

- **A session token**, from signing in (`POST /auth/login`, `/auth/register`
  or `/auth/bootstrap`). A session only ever sees its own account's profiles.
  Session tokens start with `fs1_` and last 30 days, renewed as they are used,
  and never more than 90 days from sign-in. The web app gets its session as a
  cookie rather than a token — see
  [The website's session cookie](#the-websites-session-cookie).
- **A personal access token**, made in **Settings → Access tokens** (or `POST
  /auth/tokens`) for a script or an integration such as Home Assistant. It
  starts with `fpat_`, acts as the account that made it on that account's
  profiles only, and lasts until it expires or is revoked. It is never the
  admin and can't manage the account itself: the password, sign-ins, single
  sign-on, TVs (`403 owner_token_required`) and other tokens stay with a
  signed-in session.
  A read-only token may only send `GET` (and `HEAD`) requests; anything else is
  `403` (`code: "read_only_token"`). Only the token's SHA-256 is stored, it is
  shown once when it is made, and Settings lists when each was last used. It
  is held to the same rate limits as a session. Prefer one of these to
  `API_TOKEN` for anything that isn't the operator:

  ```bash
  curl -H "Authorization: Bearer fpat_…" http://192.168.1.25:7000/watch/stats
  ```
- **A paired device's token** (see [Devices](#devices)), which a TV gets by
  pairing instead of being given `API_TOKEN`.
- **`API_TOKEN`**, the server's own token. This is the operator: scripts and
  creating the first account. It sees every account's profiles.

The add-on service is the one caller that sends no bearer: it sends its service
token in `x-fetch-service-token` (from `FETCH_ADDON_KEY`, which
`fetch addon-key` prints). That is accepted only on the routes the add-on calls
— the reads behind its manifest, catalogs and title pages, `GET
/profiles/:id/addon-url/verify` and `POST /scrobble/start|pause|stop` — and is
refused with `403` (`code: "addon_scope"`) on every other route. It sees every
account's profiles, like `API_TOKEN`, but is never the admin.

```bash
curl -H "Authorization: Bearer $API_TOKEN" http://192.168.1.25:7000/watch/stats
```

`GET /openapi.json` (`/api/openapi.json` behind the single-domain proxy) is an
OpenAPI 3 description of every route, generated from the routes themselves and
behind the same sign-in as everything else. Routes that declare a request
schema are described in full; the rest are listed by method, path and path
parameters, and this page is where their bodies and answers are written out.

### Single sign-on

With an OpenID Connect provider configured (README, "Single sign-on"), the
website can also sign in with it. That gives a browser the same session cookie
a password does; there is no separate token, and scripts keep using access
tokens. A provider account signs in only to the Fetch account that linked it
from Settings, with its password; nothing is matched by name. An account with
two-factor sign-in on is still asked for its code. The routes are under
[Sign-in and accounts](#sign-in-and-accounts).

A missing, wrong or expired token gets `401` with a `WWW-Authenticate: Bearer`
header. That header is how the web client tells "you are signed out" apart from
other 401s (an incorrect profile PIN, for instance), so keep it in mind if you
write your own client.

A device belongs to the account that confirmed its pairing code (the admin's,
when confirmed with `API_TOKEN`), and its token sees only that account's
profiles, the same way a signed-in session does. It is never the admin, and it
can't pair or revoke devices (`403 owner_token_required`). Once a device is
revoked, or its account deleted, its token gets the same `401` with
`WWW-Authenticate: Bearer`, which is how a TV knows it was signed out.

These paths are exempt, because they cannot carry a bearer token by construction:

| Path | Why it is exempt | What guards it instead |
| --- | --- | --- |
| `GET /auth/status`, `POST /auth/login`, `POST /auth/register` | They are how a browser gets a token | A password, or a single-use invite code; 10/minute |
| `GET /health` | Liveness probe | Nothing — it reports no data |
| `GET /health/ready` | Readiness probe (the container healthcheck) | Nothing — it reports only whether the database answered, never why |
| `/addon/stremio/<secret>/*` | Stremio sends no credentials | The unguessable per-profile secret in the path. The same routes without a secret need a token. |
| `/trakt/oauth/callback` | Browser redirect from trakt.tv | The `state` value that started the flow |
| `POST /auth/oidc/login`, `GET /auth/oidc/callback` | Single sign-on starts before there is a session, and the provider redirects the browser back | A single-use `state` bound to the starting browser by a cookie, PKCE, and an ID token checked for its signature, issuer, audience, expiry and `nonce`; 10/minute |
| `/webhooks/*` | Plex, Jellyfin and Emby post directly | An account's webhook key, or `WEBHOOK_SECRET` plus optional `WEBHOOK_ALLOWED_IPS` |
| `GET /calendar/feed/<profileId>/<key>/calendar.ics` | A calendar app can't sign in | A key derived from `API_TOKEN`, the profile and a per-profile counter. Off until the profile turns the feed on; replacing or turning it off retires the address. 30/minute. |
| `GET /shared/lists/<listId>/<key>` | A shared list is for someone with no account | The same kind of derived key, per list. Only while the list is shared. 60/minute. |
| `POST /devices/pair/start` | A TV has no credential yet | A code someone signed in must confirm; rate-limited, and capped at 3 pending per client address and 200 overall |
| `GET /devices/pair/poll` | As above | The poll secret `start` returned, in `x-pairing-secret` |

### The website's session cookie

The web app never sees its session token. A sign-in request that carries
`X-Fetch-Client: web` is answered with the session in an `HttpOnly` cookie and
`{ account, sessionId }` in the body, with no `token`; any other caller gets
`{ token, account, sessionId }` as before. `POST /profiles/:id/verify` works the
same way: with `X-Fetch-Client: web` the profile token arrives as a cookie
instead of `profileToken` in the body.

| Cookie | Holds | Lifetime |
| --- | --- | --- |
| `fetch_session` | The session token | 30 days, re-issued when the session is renewed (at most hourly) |
| `fetch_profile` | A PIN-protected profile's access token | 12 hours, like the token itself |

Both are `HttpOnly; SameSite=Lax; Path=/` and host-only. When the request came
in over HTTPS — the socket, `X-Forwarded-Proto: https` from a proxy, or an
`https://` `Origin` — they are also `Secure` and named with the `__Host-` prefix
(`__Host-fetch_session`, `__Host-fetch_profile`); over plain HTTP, the LAN
install, they are not, or the browser would drop them.

How the API picks the credential:

- An `Authorization: Bearer` header always wins, so a TV, the add-on service
  and scripts are unaffected by any cookie. A cookie only ever carries a
  session — never `API_TOKEN` or a device token.
- With no header, the session cookie is used. A cookie whose session is gone
  gets the usual `401` + `WWW-Authenticate: Bearer`, and the cookies are
  expired on the same response.
- The profile token comes from `x-profile-token` when that is sent, otherwise
  from the `fetch_profile` cookie.
- A session whose account must choose a new password gets `403
  { code: "password_change_required" }` on everything but `GET /auth/me`,
  `POST /auth/password`, `POST /auth/logout` and `POST /auth/session`, whether
  it arrived as a cookie or a bearer token.

**CSRF.** A cookie-authenticated `POST`, `PUT`, `PATCH` or `DELETE` must carry
`X-Fetch-Client: web`, and, when the browser sends an `Origin` (every current
one does on these), that origin must be the website's: one listed in
`FETCH_ALLOWED_ORIGINS`, `FETCH_WEB_PUBLIC`'s origin, or the API's own host (the
same-origin proxy layout). Anything else gets `403 { code: "csrf_rejected" }`.
A cross-site page can make a browser send the cookie, but it cannot add a
custom header without a CORS preflight, and the preflight only succeeds for an
allowed origin. Reads (`GET`, `HEAD`) and bearer-authenticated requests are not
checked.

**CORS.** For an origin in `FETCH_ALLOWED_ORIGINS` the API answers with
`Access-Control-Allow-Credentials: true` and that exact origin — never `*` —
and allows the `X-Fetch-Client` and `X-Fetch-Session` headers. `X-Fetch-Session`
is the session's id (not a secret), which the web app sends so its service
worker can keep each sign-in's offline cache apart without reading the token.

| Method | Path | Notes |
| --- | --- | --- |
| `POST` | `/auth/session` | A signed-in session sent as a bearer token → the same session as a cookie, plus `{ account, sessionId }`. The session is not re-issued. If `x-profile-id` and a still-valid `x-profile-token` come with it, the profile cookie is set too. This is how a browser that kept its token in `localStorage` before the cookie moves over without signing in again. `400` for `API_TOKEN` or a device token. |

### Accounts

Accounts are invite-only. The first account is created with `API_TOKEN` and is
the **admin**; everyone else redeems an invite link the admin made. Each account
owns its profiles, and through them its lists, history, ratings and
Trakt connection (one per profile, as on the TV), and has its own
media-server webhook key, AI provider, streaming region and spoiler
protection.

Settings that belong to the whole install are shared by every account and can
only be changed by the admin; anyone else gets `403` with
`code: "admin_required"`. That covers the TMDB, OMDb and RPDB keys, the
metadata language, the metadata refresh, `/settings/job-status`, `/settings/jobs/:name/run` and `/metrics`.
`API_TOKEN` counts as the admin.

## Profiles

Most endpoints act on one profile's data. The profile comes from the
`x-profile-id` header:

```bash
curl -H "Authorization: Bearer $TOKEN" \
     -H "x-profile-id: 3f1c…" \
     http://192.168.1.25:7000/lists
```

Omit it and the only profile is used, when there is exactly one (in the
caller's account, for a session); with two or more it is a `400`. A malformed
value is a `400`, not a silent fallback — a typo'd profile id should not
quietly write to someone else's history.

Profiles protected by a PIN also need `x-profile-token`, which
`POST /profiles/:id/verify` returns (the website gets it as the
`fetch_profile` cookie instead).

Anything scoped to a profile only ever sees that profile's rows. Asking for
another profile's list returns `404`, not `403` — the lookup is scoped, so the
row genuinely is not found. Another account's profile is a `404` the same way.

## Conventions

- **Errors** are always `{ "error": "<human-readable message>" }`. Some also
  carry a `code` (`body_too_large`, `too_many_rows`) for cases where the fix is
  a specific config change. A failure nothing expected is a `5xx` with
  `code: "internal_error"` and a `requestId`: the details are in the API's log
  under that id, never in the answer.
- **Rate limits** are 600 requests/minute per signed-in browser, paired device
  or access token (keyed on the credential once it has authenticated), 300/minute
  per IP for everything else, and 1000/minute for the add-on
  service, which authenticates with a derived service token. Credential-taking
  routes (sign-in, sign-up, password changes, profile PIN verification, the
  Trakt OAuth pair) are
  limited to 10/minute per IP on top of that, whatever credential they carry.
- **Types** are `movie` and `series` almost everywhere. Watch events use `movie`
  and `episode`; tags additionally accept `episode`.
- **IDs** are IMDb ids (`tt0111161`) for films and shows, or for a title
  with no IMDb id a prefixed one: `tmdb:603`, `kitsu:1376`, `mal:1`,
  `anilist:1`, `anidb:1`, `tvdb:`, `trakt:` or `simkl:` and digits. The
  field is still called `imdbId`. `POST /watch`, `POST /scrobble/start`,
  `PUT /playback` and `POST /lists/:id/items` reject any other id with a
  `400`, and take an optional `name` and `poster` (`title` for a list item)
  that are kept for a title TMDB can't look up. UUIDs are used for
  Fetch's own rows (lists, profiles, tags, watch events). Those are
  uuid columns, so a malformed id is a `400` before any query runs rather than
  an empty result.
- **Validation** rejects a request before it reaches the database, either way it
  is written: a route's JSON Schema (`lib/request-schema.ts`, which is also what
  phrases the message) runs before its handler is entered, and a route with
  explicit checks makes them first thing inside the handler. Either way the
  answer is a `400` naming the field. Types are taken as sent — a number where a
  string belongs is rejected, not coerced.
- **Caching**: `GET` responses carry an ETag. Send `If-None-Match` and you get a
  `304` with no body. Responses over 1 KB are compressed (`br`, `gzip`,
  `deflate`).
- **Body size** is capped by `MAX_BODY_SIZE_MB` (default 32, allowed range
  1–1024). This is the whole request body, so restoring a large backup is the
  case that hits it; the `413` says so. Row counts are a separate, per-route
  limit — see [Export and import](#export-and-import).

## Endpoints

### Health and metrics

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/version` | The compatibility handshake: `{ server, apiVersion, minTvApp, features }`. `server` is this build's version, `apiVersion` an integer raised on any breaking change to a route the TV calls, `minTvApp` the oldest TV app this server serves, and `features` the optional route groups it has. No auth, no database. Every response from the API also carries `X-Fetch-Server-Version`. |
| `GET` | `/health` | Liveness: `{ status, service, version }`. No auth, and no database — it keeps answering 200 during an outage, because restarting the container would not fix one. |
| `GET` | `/health/ready` | Readiness: `SELECT 1` with a two-second deadline. `200` with `{ status, service, database: { ok, latencyMs } }`, or `503` when the database does not answer — which is also what an exhausted connection pool looks like. No auth; the failing body says only that the database did not answer, never why. This is what the `api` container's Docker healthcheck uses. |
| `GET` | `/metrics` | Needs the token. Per-process counters as JSON: `uptimeSeconds`, `memory`, `requests` (total, by status class, and per route template with count/failures/total/max/average duration), `upstream` (the same per outbound hostname), `database` (the readiness probe, with its error), and `jobs` — the last run of every scheduled background job, the same rows Settings → Sync Status shows. Counters reset when the process does. `jobs` is `null` with `jobsError` set when the database is down, so the rest still answers. |

### Search and metadata

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/search?q=&type=` | `type` is `movie`, `series` or `all` (default). `query` works as an alias for `q`. Max 20 results, best title match first, each flagged with `inWatchlist` / `inCollection` / `lists`. `q` also takes an IMDb id (`tt0110912`) or a themoviedb.org link, which resolve to that one title. A query matching no title is retried as a person, and answers with what they are known for. |
| `GET` | `/search/browse?type=&q=&genre=&yearMin=&yearMax=&ratingMin=&provider=&language=&runtimeMin=&runtimeMax=&certification=&sort=&page=` | One page of Search with its filters applied by TMDB, for one `type` (`movie` or `series`): `{ results, page, nextPage, matchedPeople }`, results flagged like `/search`'s. `matchedPeople` (`[{ id, name, photo }]`, TMDB person ids for `/person/:tmdbId`) names the people whose known-for titles a query fell back to when it matched no title itself; it is empty otherwise, including on later pages and without `q`. `GET /search` has no such field: it stays a bare array. Without `q` it is a TMDB discover over the filters; `provider`, `runtimeMin`/`runtimeMax` and `certification` apply only then. `certification` is a film age rating in the account's region, read as "up to" (`certification.lte`), and applies to films only; `400` when the region has no such rating. |
| `GET` | `/search/certifications` | `{ region, certifications: [{ certification, meaning, order }] }`: the film age ratings of the account's region, least restrictive first; empty when TMDB has none for it. Kept for 24 hours per region. `502` when TMDB doesn't answer. |
| `GET` | `/meta/:type/:imdbId` | Full metadata for one title. |
| `GET` | `/meta/:type/:imdbId/bundle` | Everything the detail panel needs — meta, cast, providers, recommendations, seasons, dropped state — in one round trip. A series also carries `specials: { episodeCount } \| null`, TMDB's season 0, which is never one of `seasons`. Optional sections degrade to empty rather than failing the response. |
| `GET` | `/meta/:type/:imdbId/cast` | **Deprecated**: the cast and director are in the title detail response, `GET /meta/:type/:imdbId/bundle`. |
| `GET` | `/meta/:type/:imdbId/providers` | Where to stream it, for the configured region. |
| `GET` | `/meta/series/:imdbId/seasons` | Season list. |
| `GET` | `/meta/series/:imdbId/season/:seasonNumber/episodes` | Episodes for one season, each `{ episodeNumber, name, airDate, still, runtime, overview }`; `seasonNumber` must be 0 or more; 0 is the specials. Fetched on demand as a season is expanded. |
| `GET` | `/person/:tmdbId` | `{ person: { id, name, photo, biography, birthday, deathday, knownForDepartment, films, shows } }` for a cast member's `id` (cast entries carry it). `films` and `shows` are `[{ imdbId, type, name, year, poster, character, job }]`, newest first: cast roles plus director, writer and creator credits, one per title, leaving out titles TMDB knows no IMDb id for. A non-numeric id is a `400`, an unknown person a `404`. Cached for a day. |
| `POST` | `/metadata/sync` | `{ imdbId, type }` — refresh one title from TMDB. |
| `POST` | `/metadata/refresh-all?limit=` | Re-fetch stored metadata in batches of 5. `limit` defaults to 50, caps at 500. |
| `GET` | `/genres` | Every genre present in your stored metadata. |

### Discovery

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/trending?type=&window=` | `window` is `day` or `week` (default). |
| `GET` | `/popular?type=` | |
| `GET` | `/streaming?provider=&type=&region=` | Provider key, one of the nine listed under [Deprecated routes](#deprecated-routes). `region` falls back to the stored setting. |
| `GET` | `/streaming/providers` | **Deprecated**, no replacement: the nine supported provider keys, with their TMDB ids, are listed under [Deprecated routes](#deprecated-routes). |
| `GET` | `/anime?type=` | Anime discovery, `series` by default. |
| `GET` | `/recommendations?imdbId=&type=` | Similar titles to one title. |
| `GET` | `/recommendations/personal?type=&limit=` | Seeded from your recent watches. Uses the AI provider when one is configured, TMDB otherwise. `limit` caps at 40. |

Discovery responses are cached in memory and returned as Stremio meta previews
(`{ id, type, name, poster, year, description, genres, rating }`).

### Watch history

| Method | Path | Notes |
| --- | --- | --- |
| `POST` | `/watch` | Record a watch. `{ type: "movie" \| "episode", imdbId, seriesImdbId?, season?, episode?, watchedAt?, dateUnknown?, note?, replay? }`. `note` is capped at 2,000 characters. `replay: true` says the client is sending again a play it couldn't confirm (the TV's outbox): when a dated play of the same title lies within 15 minutes of `watchedAt`, that play is answered (`200`) and nothing is counted again. |
| `GET` | `/watch/history?limit=&offset=&imdbId=&type=&q=&genre=&before=` | `limit` is 1–200, default 50. `type` is `movie` or `episode`; anything else is a `400` rather than a silently unfiltered page. `q` filters by title — a film's name, or the name of the show an episode belongs to — and is capped at 100 characters. `genre` keeps the titles of one genre in the taxonomy Stats counts genres in, so `Science Fiction` also finds a show filed under `Sci-Fi & Fantasy`; capped at 50 characters. `before` is an ISO 8601 instant: only watches before it are returned, and `offset` counts from there, which is how a client opens the list at a given month. Filtering happens server-side so it searches every row, not just the loaded page. Each row carries `name`, `poster` and `runtime` (minutes) from the title's metadata, the profile's own `rating` of the film or episode, and for an episode the `seriesRating` of its show. `rewatch` is true when the profile has an earlier play of the same film or episode (a "date unknown" play counts as the earliest), worked out in one query per page. |
| `GET` | `/watch/history/months?tz=&type=` | `{ months: [{ month: "YYYY-MM", events }] }`, newest first: the months that have any dated history in them, for a "jump to" menu. `tz` is an IANA time zone name (default `UTC`) that months are cut in; an unknown one is a `400`. |
| `PATCH` | `/watch/:eventId` | Any of `{ note, watchedAt, dateUnknown }`; only what is sent changes, and a body with none of them is a `400`. `note` sets or clears the note (`null`, or a blank string, clears it), capped at 2,000 characters like `POST /watch`. `watchedAt` (ISO 8601, not in the future) moves the watch and `dateUnknown` marks its date unknown or known; `dateUnknown: true` alone leaves `watchedAt` as it is. Moving an episode redoes its show's progress. The change is local: a play from Trakt keeps its Trakt id and Trakt is not told. `409` when the title already has a watch on the new day. |
| `DELETE` | `/watch/:eventId` | Deleting an episode rewinds series progress to the next-latest episode watched, or clears the progress row when none is left. |
| `GET` | `/watch/state` | Everything the profile has watched, once per title with its latest watch: `{ movies: [{ imdbId, watchedAt, name, poster }], episodes: [{ imdbId, season, episode, watchedAt, name, poster }], dropped }`, episodes under their series id with the series' name and poster. `dropped` lists the watched shows hidden from Continue Watching (`POST /show/:imdbId/drop`). What a TV reads to badge posters and work out Next Up, in one request. |
| `GET` | `/watch/titles` | Every title the profile has watched, as bare ids: `{ movies: [imdbId], series: [seriesImdbId] }`. Episodes count under their series, and a series with a progress row counts even with no watch event behind it. What Discover filters its lead and trending rails by. |
| `GET` | `/watch/duplicates` | Watches that look like one watch recorded more than once: plays of the same title (and episode) within 36 hours of each other, or a "date unknown" mark next to a dated play. `{ groups: [{ type, imdbId, season, episode, title, keepId, events: [{ id, watchedAt, dateUnknown, plays, note, fromTrakt }] }], truncated }`, newest first, at most 500 groups. Same-day copies never appear: the database already refuses them. Suggestions only; nothing changes until a merge. |
| `POST` | `/watch/duplicates/merge` | Body `{ groups: [[eventId, eventId, …], …] }`. Folds each group into one watch, in one transaction: the row kept is the dated one with a Trakt id if there is one, otherwise the earliest; its play count becomes the group's largest (not the sum, since these are copies of one watch), it keeps its note or takes the group's first, and a Trakt id moves onto it so the next Trakt poll doesn't import the play again. Series progress is recomputed. Returns `{ merged, removed }`. `409` when an id isn't this profile's, a group spans two titles, or a group holds two different Trakt plays. |
| `DELETE` | `/watch/movie/:imdbId` | Unmarks a film: removes every play of it. `204`. Episodes are unmarked under [Series progress](#series-progress). |
| `GET` | `/watch/stats` | Headline counts. |
| `GET` | `/watch/stats/detailed` | Genres, runtime, patterns over time. `topNetworks: [{ network, shows, episodes }]` is the watched shows' networks, most episode plays first, at most ten; `networkCoverage: { known, total }` counts the watched shows with a known network out of all of them, since a network is only filled in once a show's details have been fetched. |
| `GET` | `/watch/stats/pattern?tz=` | When the profile watches: `{ weekdays: number[7], hours: number[24], timeZone }`, plays per weekday (Monday first) and per hour of day in `tz` (an IANA zone name). A missing or unknown `tz` falls back to UTC, and `timeZone` says which zone was used. Watches with no known date are left out. |
| `GET` | `/watch/stats/year/:year` | Year in Review. |

### Series progress

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/series/progress` | Every show in flight. |
| `GET` | `/series/progress/:imdbId` | One show. |
| `GET` | `/series/:imdbId/watched-episodes` | |
| `POST` | `/series/:imdbId/watch-next` | Mark the next unwatched episode. Optional body `{ watchedAt?, dateUnknown? }`; now when omitted |
| `POST` | `/series/:imdbId/season/:seasonNumber/episode/:episodeNumber/watch` | Optional body `{ watchedAt?, dateUnknown? }`; now when omitted. Season 0 logs a special, which never moves series progress and counts toward no Stats. |
| `DELETE` | `/series/:imdbId/season/:seasonNumber/episode/:episodeNumber/watch` | |
| `POST` | `/series/:imdbId/season/:seasonNumber/watch-all` | Body `{ episodeNumbers, watchedAt?, dateUnknown?, watchedAtByEpisode? }`; `watchedAtByEpisode` maps an episode number to its own time. Episodes already watched are skipped. Answers `{ marked, total, markedEpisodes }`, `markedEpisodes` being the episode numbers this call added, so an Undo can remove exactly those. At most 5,000 episodes a request. |
| `DELETE` | `/series/:imdbId/season/:seasonNumber/watched` | Unmarks a whole season: removes every play of its episodes for the profile, and moves series progress back to the latest episode play left (or clears it). `seasonNumber` must be a positive integer, else `400`. Answers `{ removed: [{ episode, watchedAt, dateUnknown, plays, note }] }`, every play it deleted, so an Undo can log them again; `removed` is empty when nothing of the season was watched. |
| `GET` | `/show/:imdbId/dropped` | |
| `POST` | `/show/:imdbId/drop` | Hide a show from Continue Watching without deleting its history. |
| `DELETE` | `/show/:imdbId/drop` | Un-drop. |

### Check-in and scrobbling

Check-ins are manual ("I'm watching this now"); scrobble sessions are what the
Plex and Jellyfin webhooks drive.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/checkin` | The current check-in, if any. |
| `POST` | `/checkin` | `{ type, imdbId, name, poster?, seriesImdbId?, season?, episode?, runtime? }`. `runtime` is in **minutes** (1–1440), and sets an expiry that far ahead so an abandoned check-in clears itself. `name` is capped at 300 characters and `poster` at 2,048. |
| `DELETE` | `/checkin?log=` | Clears the check-in. `?log=true` records a watch event from it first — that is the "finished watching" action, where the bare call is "cancel". A failure to record still clears the check-in. |
| `GET` | `/scrobble/now-playing` | |
| `POST` | `/scrobble/start` \| `/scrobble/pause` \| `/scrobble/stop` | `{ type, imdbId, seriesImdbId?, season?, episode?, progress?, positionSeconds?, durationSeconds? }` (`pause` and `stop` find the session by `imdbId`/`season`/`episode`). `progress` is a 0–100 percentage; without one it is worked out from `positionSeconds / durationSeconds`. A `stop` at 80% or more records a watch, once: a stop that finds its session already closed by another stop records nothing, and a finished stop with no session open, when the title already has a watch within 15 minutes, answers that watch rather than counting a second play. A finished stop with no session at all (its `start` was lost) is recorded when it carries `type`, and `season`/`episode` for an episode. A `pause`, or a `stop` short of 80%, saves a [resume point](#playback-progress-resume-points) once playback is past 1%. Stale sessions are swept periodically. |

### Playback progress (resume points)

Where a profile stopped part-way through a film or an episode, so a player can
offer "resume from 42:10" — the same idea as Trakt's `/sync/playback`. There is
one resume point per title: saving again moves it, and recording a watch of the
title (from any source — `POST /watch`, a scrobble `stop` past 80%, a webhook,
Stremio) clears it. A watch dated *before* the resume point was saved, such as
a history import, leaves it alone.

Episodes are stored against the **series** id plus `season` and `episode`, the
way watch history stores them. A player can send the episode's own IMDb id as
long as it sends `seriesImdbId` beside it.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/playback?type=&limit=` | Every resume point, most recently paused first, each with the title's `name` and `poster`. `type` is `movie` or `episode`; `limit` is 1–200, default 50. This is the "Continue Watching" row. |
| `GET` | `/playback/:imdbId?season=&episode=` | One title's resume point, or `{ playback: null }`. Pass `season` and `episode` together for an episode (`:imdbId` is the series). Ask before starting playback to decide where to seek. |
| `PUT` | `/playback` | `{ type, imdbId, seriesImdbId?, season?, episode?, progress?, positionSeconds?, durationSeconds? }` — save where playback is now. Needs `progress` (0–100), or `positionSeconds` with `durationSeconds` (whole seconds, up to 12 hours), from which `progress` is worked out. An explicit `progress` wins over the seconds. Episodes need `season` and `episode`. This never records a watch: use `POST /watch` or `/scrobble/stop` for that. A position at 80% or more within 15 minutes of a watch of the same title is the tail of that finish (a save queued behind the stop): it is not saved, and the answer is `{ playback: null }`. |
| `DELETE` | `/playback/:id` | Remove a resume point by its `id` from the list ("remove from Continue Watching"). `204`, or `404` when it is not this profile's. |

A resume point looks like:

```json
{
  "id": "6f0c…",
  "type": "episode",
  "imdbId": "tt0903747",
  "season": 2,
  "episode": 7,
  "progress": 39.9,
  "positionSeconds": 1130,
  "durationSeconds": 2832,
  "pausedAt": "2026-10-20T20:15:00.000Z",
  "name": "Breaking Bad",
  "poster": "https://image.tmdb.org/…"
}
```

`name` and `poster` are only on the list. `positionSeconds` is
`null` when the latest save reported only a percentage; a save that reports no
position at all keeps the stored seconds. `durationSeconds` is kept until a
save reports a new one.

#### Wiring a player to it

A TV or mobile player needs four calls. The scrobble routes do the bookkeeping,
so a player that uses them never has to call `PUT /playback` itself:

1. **Opening a title** — `GET /playback/:imdbId` (with `season`/`episode` for
   an episode). If it returns a resume point, offer to resume from
   `positionSeconds` (or `progress`% of the runtime).
2. **Playback starts or resumes** — `POST /scrobble/start` with the current
   position.
3. **Paused, or backed out of** — `POST /scrobble/pause` or
   `POST /scrobble/stop` with the position. Short of 80%, that saves the resume
   point; at 80% or more, `stop` marks the title watched and clears it.
4. **The "Continue Watching" row** — `GET /playback`.

If the app might be killed without getting to send a `pause` or `stop` — a TV
switched off at the wall — also send `PUT /playback` every 30 seconds or so
while playing, so the resume point is never more than one heartbeat stale.
Marking a title watched without playing it is still `POST /watch`.

```bash
# Started watching from the beginning
curl -X POST -H "Authorization: Bearer $API_TOKEN" -H "Content-Type: application/json" \
     -d '{"type":"episode","imdbId":"tt0903747","season":2,"episode":7,"positionSeconds":0,"durationSeconds":2832}' \
     http://192.168.1.25:7000/scrobble/start

# Paused at 18:50 of a 47:12 episode
curl -X POST -H "Authorization: Bearer $API_TOKEN" -H "Content-Type: application/json" \
     -d '{"type":"episode","imdbId":"tt0903747","season":2,"episode":7,"positionSeconds":1130,"durationSeconds":2832}' \
     http://192.168.1.25:7000/scrobble/pause

# Later, on another device: where was I?
curl -H "Authorization: Bearer $API_TOKEN" \
     "http://192.168.1.25:7000/playback/tt0903747?season=2&episode=7"
```

Resume points are per profile, like everything else: send `x-profile-id` (and
`x-profile-token` for a PIN-protected profile).

### Ratings

Five stars, stored as 1–10 so half-stars survive a round trip.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/ratings?type=&limit=&imdbId=` | `limit` is 1–200, default 50. Filtering by `imdbId` drops the limit (up to 20,000, more than any show has), so a show's episode ratings come back whole rather than truncated to the most recent. |
| `POST` | `/ratings` | `{ imdbId, type, rating, season?, episode?, note? }`. `type` is `movie`, `series`, `season` or `episode`. `note` is at most 2,000 characters. |
| `GET` | `/ratings/:type/:imdbId?season=&episode=` | |
| `DELETE` | `/ratings/:type/:imdbId?season=&episode=` | |

Seasons are their own rating type rather than a series row carrying a season
number — otherwise a Specials (season 0) rating would overwrite the show's own.

### Lists

Four kinds: `watchlist`, `collection`, `custom`, `smart`. A default watchlist and
collection are created on first start; the watchlist is the one that mirrors to
Trakt.

A `smart` list fills itself from saved TMDB Discover rules, `rules: { mediaType:
"MOVIE" | "TV", sortBy?, filters? }` (`filters` takes the keys a Home folder's
Discover source does: `withGenres`, `releaseDateGte`, `voteAverageGte`,
`withWatchProviders` and the rest; unknown keys are dropped, a known key of the
wrong type is a `400`). The server resolves the rules into the list's items:
TMDB's first 100 results, in TMDB's order as the list's manual order, replaced
when the rules change and otherwise at most once a day, on the first read of its
items after that. A failed refresh keeps the previous titles, and reads then
serve them as they are for 15 minutes before trying TMDB again (a change of the
rules is resolved at once all the same), so a list TMDB can't refresh can be
older than a day. A title whose IMDb lookup fails fails the refresh rather than
leaving the list. Every item write
(single and bulk add and remove, both deletes, `PUT /lists/:id/order`) answers
`409 { error: "Smart lists fill themselves; edit the rules instead" }`, and a
smart list can't be shared or linked (`409`). `GET /lists/items` leaves smart
lists out.

**Collaborative lists** (#1016). A custom list can be shared with other
profiles in the owner's account, each to `view` it or to `edit` it. Edit means
adding, removing and arranging titles (single and bulk add and remove, both
deletes, `PUT /lists/:id/order`); view means `GET /lists/:listId/items` only.
Everything else about the list is the owner's alone: `PATCH`, `DELETE`, its
art (`GET /lists/:id/art`), `GET /lists/:id/uses`, linking (`PUT`/`DELETE
/lists/:id/link`, `POST /lists/:id/link/sync`), its public link (`POST`/`DELETE
/lists/:id/share`) and its members. A collaborator gets `403` where their role
isn't enough; a profile the list isn't shared with gets `404`, as before. Any
collaborator can duplicate the list into one of their own. A share only counts
while both profiles are in the same account and neither is a kids profile, so a
kids profile neither shares nor receives. A collaborator's add or remove on a
linked list is pushed through the owner's link, as the owner's are. Shared
lists are not in the collaborator's `GET /lists`, `GET /lists/items`, Stremio
catalogs, TV Home folders or export: only `GET /lists/shared` lists them.
Deleting the owner's profile deletes the list and its shares.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/lists/shared` | The lists other profiles in the account share with this one: `{ lists: [{ id, name, description, kind, sortMode, ranked, createdAt, itemCount, covers, coverUrl, backdropUrl, role, owner: { profileId, name } }] }`, oldest share first. `?fields=summary` leaves `covers` empty. Always empty for a kids profile. |
| `DELETE` | `/lists/:id/membership` | Leaves a list shared with this profile. `204`; `404` when it isn't shared with it. |
| `GET` | `/lists/:id/members` | Owner only. `{ members: [{ profileId, name, role, createdAt }], available: [{ profileId, name }] }`: who it is shared with, and the other non-kids profiles in the account it could be. Both empty for a list that can't be shared. |
| `PUT` | `/lists/:id/members/:profileId` | Owner only. `{ role: "view" \| "edit" }`: shares the list with the profile, or changes its role: `{ member }`. `409` for a list that isn't custom, `403` from a kids profile, `400` for the owner itself, a kids profile or a bad role, `404` for a profile not in the owner's account. |
| `DELETE` | `/lists/:id/members/:profileId` | Owner only. Stops sharing with the profile. `204`; `404` when it wasn't shared with it. |
| `GET` | `/lists` | Each list with its item count, its `sortMode` and its `position` among the profile's lists (`null` until arranged); a smart list also has `rules` and `rulesResolvedAt`. In that order: arranged lists first, then the rest (the watchlist, the collection and any list never arranged) oldest first. |
| `PUT` | `/lists/order` | `{ ids }`: the profile's custom and smart list ids in the order they should appear; any left out goes after them, unarranged. `400`, changing nothing, for an id that isn't one of this profile's custom or smart lists. `204`. |
| `POST` | `/lists` | `{ name, kind, description?, rules? }`. `400` for a kind that isn't one of the four; `409` for `watchlist` or `collection`, which are per-profile singletons the app creates for you — only `custom` and `smart` can be created here. `smart` needs `rules` (`400` without valid ones, `503 tmdb_not_configured` with no TMDB key) and is resolved before the `201`; `rules` on any other kind is a `400`. A profile holds 500 lists; past that this, a duplicate and a copy of a shared list answer `409` with `code: "too_many_lists"`. 30 a minute, as are `PATCH` and duplicate. |
| `PATCH` | `/lists/:id` | Any of `{ name, description, sortMode, coverUrl, backdropUrl, rules }`. `rules` is for smart lists only (`409` on another kind) and re-resolves the list before answering. Renaming a default list is allowed — both defaults are looked up by kind, not by name. `sortMode` is one of `manual` ("My order", the default), `added`, `name`, `year`, `rating`: how the list is served everywhere it is read — `GET /lists/:listId/items`, the TV's list row, the list's Stremio catalog, Home-folder rows and the shared page. `coverUrl` and `backdropUrl` are the list's chosen art: an https URL that is the `poster` (for the cover) or the `background` (for the backdrop) of a title in the list, else `400`; `null` goes back to automatic. A chosen title that later leaves the list keeps its art there until it is reset. `GET /lists` and the shared list return both, `null` when automatic. |
| `GET` | `/lists/:id/art` | What the cover and backdrop can be: `{ posters: [{ url, name }], backdrops: [{ url, name }] }`, the list's titles' https posters and backgrounds in its manual order, once each, at most 48 of each. |
| `POST` | `/lists/:id/share` | Shares the list read-only, or replaces its link (the old one stops working): `{ sharePath }`, the path of `GET /shared/lists/…` below. `GET /lists` reports it as `sharePath` on each list, `null` while unshared. `403 owner_token_required` for an access token, a TV or the addon service, to which `sharePath` is always `null`: a link would outlive them. |
| `DELETE` | `/lists/:id/share` | Stops sharing. `204`. |
| `GET` | `/shared/lists/:listId/:key` | A shared list, with no bearer token: `{ list: { name, description, itemCount, coverUrl, backdropUrl }, items: [{ type, imdbId, name, year, poster, genres, rating }] }`, in the list's own sort (`sortMode`), at most 1000 titles. Nothing about whose list it is. `404` for a wrong or retired key, or a list that isn't shared. The website's page for it is `/shared/list/:listId/:key`. |
| `GET` | `/lists/link-targets/:provider` | The profile's own lists on `trakt` or `mdblist`, to link one: `{ lists: [{ id, name, itemCount }] }`. `409` while the service isn't connected. Always empty for `tmdb`, which has no "your lists". |
| `PUT` | `/lists/:id/link` | `{ provider, remoteId }`: links a custom list and runs the first sync (a merge). `remoteId` is a list id, or `"new"` to create one named after the list (Trakt and MDBList). For `tmdb` it is a public list's `themoviedb.org/list/<id>` link or number: read-only, pulled one way on the MDBList interval with the server's TMDB key, never written to (`400` for anything else, `404` for a missing or private list, `409` with no TMDB key). `409` for any list that isn't custom. Answers `{ link, sync }`. |
| `DELETE` | `/lists/:id/link` | Forgets the link; both lists are kept as they are. `204`. |
| `POST` | `/lists/:id/link/sync` | Syncs now: `{ link, sync }`. |
| `DELETE` | `/lists/:id` | `409` for the default watchlist or collection — items cascade off the list, so deleting one takes its contents with it. The default is the oldest row of its kind, so a duplicate left by an older version is still deletable. |
| `GET` | `/lists/:listId/items` | Items with metadata joined, in the list's `sortMode`; anything still missing metadata falls back to the title captured when it was added, and a backfill is queued. Each sort ends in the arranged order and then the row's key, so `?limit=` and `?cursor=` page it with nothing repeated or skipped. |
| `POST` | `/lists/:listId/items` | `{ type, imdbId, title? }`. `409` if already present. |
| `PUT` | `/lists/:id/order` | The list's manual order, edit access needed. `{ items: [{ type, imdbId }] }` (at most 5,000, no repeats): the titles in order, at positions 0..n-1; any left out goes back to unarranged, after them. `400` for a title not in the list. With `from` (a non-negative index), `items` is instead the stretch of the current order starting there, rearranged, and the rest stays put; `409` if that stretch no longer holds those titles. With `expected` (#1394), the `listOrderFingerprint` (`@fetch/shared/list-order`) of the order the request was based on (the whole order, or with `from` the stretch before the move): `409`, changing nothing, if the list's order isn't that any more. With `append: true` (#1394; not with `from` or `expected`), the named titles that are still unarranged go after the arranged ones, in the order given; a named title that already has a place keeps it, one no longer in the list is skipped, and the list's other unarranged titles stay unarranged. `204`. |
| `DELETE` | `/lists/:listId/items/:type/:imdbId` | |
| `DELETE` | `/lists/:listId/items/:imdbId?type=` | **Deprecated**: use `DELETE /lists/:listId/items/:type/:imdbId`. Infers the type when only one item matches; `400` asking for `?type=` when a movie and a series share the id. |
| `GET` | `/items/:imdbId/lists?type=&include=` | Which of your lists hold this title. `include=shared` adds the lists shared with you that hold it, each with `shared: true`. |

### Tags

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/tags` | All tags with counts. |
| `GET` | `/tags?type=&imdbId=` | Tags on one item. Both params or neither. |
| `POST` | `/tags` | `{ name }`, max 50 chars. Returns the existing tag if the name is taken. |
| `PATCH` | `/tags/:tagId` | `{ name }`: renames the tag. Trimmed, 1–50 chars. `404` if the tag isn't the profile's; `409` if another of the profile's tags already has the name. Returns `{ tag }`. |
| `DELETE` | `/tags/:tagId` | Deleting a tag that doesn't exist is a no-op, not a `404`. |
| `GET` | `/tags/:tagId/items` | `{ items: [{ type, imdbId }] }`: every title carrying the tag, episodes included. `404` if the tag isn't the profile's. |
| `POST` | `/tags/assign` | `{ tagName, type, imdbId }`. Creates the tag if needed; idempotent. |
| `DELETE` | `/tags/assign` | `{ tagId, type, imdbId }`. |

### Calendar

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/calendar?days=` | Upcoming episodes for shows you follow. `days` is 1–90, default 30. Respects the spoiler-protection setting. |
| `GET` | `/calendar/feed` | `{ enabled, path }`: whether the profile's iCal feed is on, and the feed's path when it is (`null` for an access token or a TV, which the address would outlive). |
| `POST` | `/calendar/feed` | Turns the feed on, or replaces its address (the old one stops working). Answers like `GET`. `403 owner_token_required` for an access token or a TV. |
| `DELETE` | `/calendar/feed` | Turns the feed off. `204`. |
| `GET` | `/calendar/feed/:profileId/:key/calendar.ics` | The feed itself, `text/calendar`, with no bearer token: the key in the path is the credential. The fortnight just gone and the next 90 days of what `/calendar` shows; an entry with a known air time is a timed event, the rest are all-day. `404` for a wrong or retired key. |

### Profiles API

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/profiles` | Every profile with its appearance, sharing and parental settings (see below). |
| `POST` | `/profiles` | `{ name, pin?, …settings }`. A PIN is 4–8 digits (`PATCH /profiles/:id` too); unlocking still accepts a PIN set before that rule. Takes parental authority (below), so a kids profile can't add an unrestricted one. A name is at most 80 characters, and an account has at most 200 profiles (`409 too_many_profiles`). |
| `PATCH` | `/profiles/:id` | `{ name?, pin?, currentPin?, …settings }`. Changing or clearing an existing PIN also needs `currentPin`; `pin: null` removes it. Setting or changing one also stops the profile's Stremio addon address and calendar feed, which open without a PIN. Any other change to a PIN-protected profile needs its profile token (`x-profile-token`) or `currentPin` — `401 profile_pin_required` without either. A *first* PIN has nothing to prove, so it is instead only accepted for the profile the caller is acting as (`x-profile-id` with that profile's token, or the only profile on a single-profile install) — `403 profile_not_active` otherwise. Loosening parental limits (kids mode off, a higher or no `maxRating`, `allowUnrated` on) takes parental authority — `403 parental_authority_required` otherwise; tightening never does. See below. |
| `GET` | `/profiles/:id/summary` | Counts of what deleting the profile takes with it: `watchEvents`, `lists`, `listItems`, `playbackProgress`, `ratings`, `collections`. A PIN-protected profile needs its profile token (`401 profile_pin_required` otherwise). |
| `DELETE` | `/profiles/:id` | Deletes the profile and everything it owns — history, lists, resume points, ratings, collections — and its slot on every paired TV. A PIN-protected profile needs `currentPin` unless the caller's profile token is for it. |
| `POST` | `/profiles/:id/verify` | `{ pin }` → a profile token for `x-profile-token` (with `X-Fetch-Client: web`, the `fetch_profile` cookie instead). `401` on a wrong PIN, `429` after five from the same browser, TV or token, or fifteen for the profile from everyone — separate from the global rate limit. |
| `POST` | `/profiles/lock` | Expires the website's `fetch_profile` cookie, so the profile in use needs its PIN again; nothing else is signed out. `204`. A TV just forgets its `x-profile-token`. |
| `POST` | `/profiles/:id/clear-pin` | `{ password }` → `{ profile }`. Removes a forgotten PIN. Only the admin, signed in, on a profile in their own account (`403 admin_required` otherwise, `404` for another account's profile), with the account password asked again (`401 password_incorrect`). |
| `POST` | `/profiles/:id/addon-url/rotate` | `{ currentPin? }` → `{ stremioManifestPath, stremioManifestUrl, stremioProfileKey }`. Replaces the profile's Stremio addon key, so the URL it had answers `404` (from the API and the addon service) from now on; other profiles' URLs are unchanged. A PIN-protected profile needs its profile token or `currentPin`. `403 owner_token_required` for an access token or a TV. Records `addon_url_rotated`. |
| `GET` | `/profiles/:id/addon-url/verify` | The addon service only (service token), `404` to anything else. Takes a signed `/u/` URL's key in the `x-fetch-stremio-profile-key` header and answers `{ generation }` if it is the profile's current key, `404` if it isn't (or the profile doesn't exist). The add-on holds no `API_TOKEN`, so this is how it checks a key. |
| `GET` | `/profiles/:id/addon-url/generation` | The addon service only (service token), `404` to anything else. `{ generation }`: which generation of the profile's key is current. Used by add-on images from before `FETCH_ADDON_KEY`, which checked keys themselves. |

The settings mirror what the TV keeps per profile, so a profile edited here reads
the same on every paired TV. All are optional on write; `null` clears the
nullable ones.

| Field | Type | Notes |
| --- | --- | --- |
| `avatarColorHex` | string \| null | `#RRGGBB` or `#RRGGBBAA`. |
| `avatarId` | string \| null | A built-in avatar is `fetch:<name>` (`fetch:fox`, `fetch:robot`, …), the same ids the TV ships. |
| `profileBackgroundId` | string \| null | |
| `usesPrimaryAddons` | boolean | Use the primary profile's addons instead of its own. |
| `usesPrimaryPlugins` | boolean | Kept for the TV's sync schema. |
| `parental.isKidsProfile` | boolean | Switching it on without a `maxRating` applies the kids preset: `PARENTAL_GUIDANCE`, unrated hidden. |
| `parental.maxRating` | string \| null | One of `ALL_AGES`, `OLDER_KIDS`, `PARENTAL_GUIDANCE`, `TEENS`, `MATURE`, `ADULTS_ONLY`; `null` is unrestricted. Movie and TV ratings share the ladder. |
| `parental.allowUnrated` | boolean | Whether titles with no rating pass a limit. |

Responses also carry `hasPin`, `createdAt` and `updatedAt`. The parental fields
are accepted flat as well as under `parental`.

**Parental authority.** Loosening a profile's parental limits, and adding a
profile, is a grown-up's call. `API_TOKEN` has it. Otherwise the request must be
acting as a profile of the account (`x-profile-id`, or the only profile) that is
not a kids profile, with that profile's token if it has a PIN. A request that
names no usable profile has it only while the account has no kids profile. A
PIN on the grown-ups' profiles is what makes this a boundary: a child can switch
to an unlocked one anyway.

### Devices

A TV signs in by pairing rather than by being given `API_TOKEN`, so each one has
its own token that can be revoked on its own.

1. The TV calls `POST /devices/pair/start` with `{ name? }` and gets
   `{ code, pollSecret, expiresAt, intervalSec, confirmUrl }`. `code` looks like
   `ABCD-EFGH` and lives for five minutes. `confirmUrl` is the website's
   `/pair?code=…` page for a QR code, built from `FETCH_WEB_PUBLIC`, and
   `null` when that isn't set.
2. Someone signed in to the website confirms it: `POST /devices/pair/confirm`
   with `{ code, name?, currentPassword }`. The password is the account's own,
   since the TV stays signed in after this browser doesn't: `422
   password_required` without it, `401 password_incorrect` for a wrong one, which
   counts towards the sign-in lockout (`429`). `API_TOKEN` needs none. Case, spaces and the dash don't matter. A wrong or
   expired code is `404`, one already confirmed `409`. A code that isn't this
   website's own is tried at the pairing hub, as below.
3. Meanwhile the TV polls `GET /devices/pair/poll` with `x-pairing-secret:
   <pollSecret>` every `intervalSec`: `202 { status: "pending" }` until then,
   `200 { status: "approved", token, device }` once, and `404 { status:
   "expired" }` after. The token is shown that one time and stored only as a hash.

**A code from the pairing hub** works on any website. The TV gets it from the hub
(`POST /hub/pair/start` with `{ name, handoffHash }`, the SHA-256 of a secret it
keeps) and shows it with four characters of its own after it: `ABCD-EFGH-JKMN`.
The hub, its page and the QR code only ever have the first eight. That way a hub
that lies can't collect the TV's sign-in for itself:

- `POST /devices/pair/confirm` takes all twelve, claims the first eight at the hub
  and keeps a hash of the last four with the pairing. It answers `{ deviceName,
  acceptAddress }`, the API address the TV will show. Eight characters that have to
  go to the hub are `422 pairing_check_needed`; `shortCode: true` says the device
  shows no more than those, as an app from before this does.
- The TV shows the address the hub gave it and sends nothing there until someone
  at the TV accepts it.
- It then polls `GET /devices/pair/poll` with its secret as `x-pairing-secret` and
  its four characters as `x-pairing-check`. Wrong or missing ones use the pairing
  up: `404`, and the code has to be started again.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/devices` | The caller's account's paired devices (every one, for `API_TOKEN`): `id`, `name`, `createdAt`, `lastSeenAt`, and from the TV's last sync report `appVersion`, `flavor`, `lastSyncAt`, `lastSyncOk`, `lastSyncError`; `profiles` (`[{ id, name, slot }]`, the profiles on it) and `currentProfile` (`{ id, name }` or null, the profile it last reported using). Not with a device token. |
| `DELETE` | `/devices` | Signs out every device of the caller's account (every one, for `API_TOKEN`), and drops pairings not finished yet → `{ count }`. Not with a device token. |
| `PATCH` | `/devices/:id` | `{ name }`. Only your own account's devices (`404` otherwise). Not with a device token. |
| `DELETE` | `/devices/:id` | Revokes the device; its next request is `401`. Only your own account's devices. Not with a device token. |
| `GET` | `/devices/me` | The calling device. Device token only. |
| `GET` | `/devices/me/profiles` | Every profile of the device's account with the `slot` (1–6) it occupies on this device, plus `isPrimary` for slot 1. Slots are assigned on first sight and kept; when slot 1 is empty the oldest profile moves into it. Device token only. |
| `PUT` | `/devices/me/profiles/:slot` | `{ name?, …settings }`. Updates the profile in that slot, or creates one there (`201`, `name` required). Never takes a PIN: PINs are set on the website and checked with `POST /profiles/:id/verify`. The checks are the profile routes': name the profile in use on the device with `x-profile-id` (and `x-profile-token` if it has a PIN). A parental limit the request has no authority to loosen is left as stored (the rest of the update still applies); a PIN-protected profile is left unchanged unless the request carries that profile's token, as `x-target-profile-token` (or as `x-profile-token` when it is the profile in use); either way the answer carries what was stored. Creating a profile needs the authority `POST /profiles` does, else `403 parental_authority_required`. Device token only. |
| `PUT` | `/devices/me/report` | `{ ok, appVersion?, flavor?, error? }`, sent by the TV after every sync: its build, and whether the sync worked. With `x-profile-id`, that profile is recorded as the one the TV is using. `GET /sync/overview` and `GET /devices` show it. An `error` is kept to 500 characters and cleared by the next `ok: true`. The admin is alerted when a TV starts failing, at most once in six hours for each TV. Device token only. |

### Collections

A profile's collections — what the TV and the website call Home folders: custom
Home rows ("folder rows") and the folders inside them — stored as the TV writes
them, so one made on the TV comes back unchanged. Profile-scoped like every other
per-profile route.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/collections` | `{ collections, updatedAt, version }`, with the version as the `ETag`. An empty list, `null` and version `0` when there are none yet. |
| `PUT` | `/collections` | `{ collections }` replaces the whole list and answers `{ collections, updatedAt, version }`. With `If-Match` naming the version last read (`"0"` for none), a list changed elsewhere in the meantime is `412 version_conflict` carrying the current `collections`, `updatedAt` and `version`; merge and send again. Without it the save overwrites whatever is stored. `baseUpdatedAt` in the body (the `updatedAt` last read) is the older form of the same check and answers `409 collections_conflict`. |
| `GET` | `/collections/tmdb-search?kind=&q=` | `{ results: [{ id, name, image, detail }] }`, up to 12 TMDB people (`kind=person`), companies (`company`), film collections (`collection`) or keywords (`keyword`, no `image`) by name, for picking a TMDB source without its numeric id. Needs a TMDB key (`409 tmdb_not_configured`). |
| `GET` | `/collections/watch-providers?type=movie\|tv` | `{ region, providers: [{ id, name, logo }] }`, every streaming service TMDB lists for the account's region, in TMDB's display order for it, for a Discover source's `withWatchProviders`/`withoutWatchProviders` (saved with `watchRegion` set to `region`). Kept for 24 hours per type and region. Needs a TMDB key (`503 tmdb_not_configured`); `502` when TMDB doesn't answer. |
| `POST` | `/collections/preview` | `{ source }` → `{ metas }`, the first 20 titles a source yields. TMDB needs a key (`409 tmdb_not_configured`), Trakt a connection (`409 trakt_not_connected`). Addon catalogs are `422 preview_in_browser`: the website fetches those from the addon directly, at the source's `addonUrl`. |

Collections and the TV settings are stored encrypted. If the server's encryption
key has changed since, reading or saving over them is `503 document_unreadable`
rather than an empty answer, which a TV would take for "all removed"; see
[troubleshooting](troubleshooting.md#stored-credentials-cant-be-decrypted).

Each collection is `{ id, title, backdropImageUrl?, pinToTop?, viewMode?, showAllTab?, folders }`,
`viewMode` one of `TABBED_GRID`, `ROWS`, `FOLLOW_LAYOUT`. Each folder is `{ id,
title, coverImageUrl?, coverEmoji?, tileShape?, hideTitle?, sources }`. A source
is tagged by `provider`:

| `provider` | Fields |
| --- | --- |
| `addon` | `addonId`, `type`, `catalogId`, `genre?`, `addonUrl?`. The TV uses its installed addon with that id, and loads the catalog from `addonUrl` (http(s) only) when it has none. |
| `tmdb` | `tmdbSourceType` (`LIST`, `COLLECTION`, `COMPANY`, `NETWORK`, `DISCOVER`, `PERSON`, `DIRECTOR`), `tmdbId` (all but `DISCOVER`), `title`, `mediaType` (`MOVIE`/`TV`), `sortBy`, `filters` (the TV's `TmdbCollectionFilters`: `withGenres`, `releaseDateGte`, `voteAverageGte`, `year`, …). |
| `trakt` | `traktListId`, `title`, `mediaType`, `sortBy`, `sortHow`. |
| `fetch` | `listId` — one of this profile's lists on the website — `title`, `mediaType?`. Lets a list made here become a row on the TV without Trakt. |

Fields the API doesn't know are kept as sent.
### What a TV syncs, per profile

The resources a TV pointed at this server syncs: its addons, its Home row order
and its settings. A paired TV syncs all three for its active profile on start,
on returning to the foreground and on a profile switch, and pushes a change
made on it shortly after. The profile is named in the path rather than by `x-profile-id`,
because the profile being arranged is the subject of the request; a
PIN-protected one still needs its own `x-profile-token` (`401
profile_verification_required` otherwise), whoever is asking.

**Addons.** A manifest URL can carry the addon's own credentials (a debrid key
in the path, a token in the query), so the API logs only its host and never
repeats it in an error. Manifests are fetched under the profile's account
outbound policy: http(s) only, private or loopback hosts only for the admin's
profiles, never the cloud-metadata range, checked by DNS with the connection
pinned to the checked addresses, redirects refused. `stremio://` URLs are read
as `https://`.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/profiles/:id/addons` | `{ addons, updatedAt }`, in order. `updatedAt` is when the list last changed from anywhere, and `null` until it first does — how a TV pairing for the first time knows to send its own addons rather than adopt an empty list. Each has its `manifestUrl`, `enabled`, the manifest's `addonId`, `name`, `version`, `logo`, `types`, `resources`, `catalogs`, `configurable` and `configureUrl`. `reachable: false` means the manifest has never been readable: the addon is kept and named by its host, but its catalogs are unknown. |
| `POST` | `/profiles/:id/addons` | `{ manifestUrl, manifest? }`. Fetches and validates the manifest and installs the addon at the end. The fetch is held to the profile's account's outbound policy (only the admin's profiles may reach a private or loopback address), pinned to the checked addresses, and never follows a redirect. `400 manifest_invalid` with a reason when it fails; the reason is one of three — the address is refused, the addon didn't answer, or it answered without a manifest — never a status code (the detail goes to the server log), `409` when it is already installed. `manifest` is a fallback used only when the server can't reach the address itself (the website's own addon on a public URL the API container can't resolve); it is validated the same way. 100 addons per profile. |
| `PATCH` | `/profiles/:id/addons/:addonId` | `{ enabled?, manifestUrl?, manifest? }`. A new `manifestUrl` (what an addon's configure page hands back) is fetched and validated like an add. |
| `POST` | `/profiles/:id/addons/:addonId/refresh` | Fetches the manifest again. `502 manifest_unreachable` with a reason when it can't. |
| `DELETE` | `/profiles/:id/addons/:addonId` | Also drops the addon's rows from the stored Home layout. |
| `PUT` | `/profiles/:id/addons/order` | `{ ids }`: every installed addon's id, once each, in the new order. |
| `PUT` | `/profiles/:id/addons` | `{ addons: [{ manifestUrl, enabled?, name?, manifest? }] }`, the whole list in order — the TV's sync. An installed addon can be named by `id` instead of `manifestUrl`. Installed addons keep their cached manifest; new ones are fetched, and one that can't be read is still kept, named by `name` or its host, so a TV's list survives the round trip. Addons not in the list are removed. |

To a helper (Ask a helper) every answer here has `manifestUrl`, `configureUrl` and `logo` as `null`, since an addon's address can hold a key that outlives the session; `host` and `ownAddon` (Fetch's own addon for that profile) say what it is. An address a helper sends is fetched from the private network only if both accounts may reach it. `/profiles/:id/collections` answers a helper `403 help_session`.

**Versioned documents.** TV settings and the Home layout are each one JSON
document per profile, read with a `version` (also the `ETag`) and replaced whole
by a `PUT` that sends `If-Match: "<version>"` — `"0"` when there is none yet. A
stale version gets `412 version_conflict` with the current `version`, so a TV
and a browser can't overwrite each other; re-read, merge and retry. A missing
`If-Match` is `428 if_match_required`.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/profiles/:id/settings/tv` | `{ settings, version, updatedAt }`. `settings` is `{}` at version 0. With `If-None-Match` naming the stored version it answers `304` with no body, which is how a TV in the foreground checks for a change made on the website. A helper (Ask a helper) isn't sent the settings with an address in their name or value, such as Live TV guide links and favourites, since it can hold a key or a login. |
| `PUT` | `/profiles/:id/settings/tv` | `{ settings }`, with `If-Match`. An opaque JSON object of at most 768 KB (room for three imported badge packs): the API checks its size and shape and never reads it, because the TV app owns the schema (today `{ version, features: { <feature>: { <key>: { type, value } } } }`, as `ProfileSettingsSyncService` writes it). Device-only settings are never in it. A helper's save keeps the settings they weren't sent, unless it holds its own value for one. |
| `GET` | `/profiles/:id/home-layout` | `{ rows, version, updatedAt }`. `rows` is the full order: what was arranged, then every row the profile's addons and lists provide that hasn't been placed yet (visible), minus rows whose addon or list is gone. Each row has `key`, `title` (a name given on the website or a device, else the row's own), `defaultTitle` (the name its catalog, list or folder gives it; null when this server can't resolve the row), `hidden`, `source` (`addon`, `list`, `collection`, `builtin` or `other`), `addonName`, `type` and `available` (false for a row whose catalog this server can't currently read; it is kept). A row nobody has arranged yet also has `placed: false`. The TV's own rows (`builtin:live_now`, `builtin:watchlist`, `builtin:new_episodes`) are listed at the top, under Continue Watching, until they are arranged. |
| `PUT` | `/profiles/:id/home-layout` | `{ rows: [{ key, hidden?, title? }] }`, with `If-Match`, at most 500 rows. Keys are `addon:<addonId>:<type>:<catalogId>` (each part URI-encoded), `list:<listId>`, `collection:<collectionId>` (one of the profile's `/collections`, URI-encoded), `builtin:<name>` (`continue_watching`, `live_now`, `watchlist` or `new_episodes`), or any other `prefix:value` the TV owns, which is kept as sent. A `title` is a rename: one equal to the row's own name isn't stored, so a later rename of the catalog or list shows through. A collection row is dropped once the collection is deleted, and kept while the profile has no collections stored here. A row left out isn't hidden: it goes back to unplaced and reappears at the end. One of the TV's own rows sent shown, just where it is listed by default, and never stored before stays unplaced, so a TV with its own place for it can still say so. |
| `GET` | `/profiles/:id/provider-keys` | `{ keys, readable, version, updatedAt }`. **Paired devices only** (`403 device_required` for a browser session, a personal access token or `API_TOKEN`). `keys` maps a device's own names (`tmdb_api_key`, `mdblist_api_key`, `animeskip_client_id`, `introdb_api_key`) to the API keys typed into one of the profile's devices (a TV or a computer), so its other devices have them. Stored encrypted ([secrets at rest](../README.md#secrets-at-rest)) and never used by the server. `readable: false` with empty `keys` means the stored keys can't be decrypted (the encryption key changed): a device treats that as "save mine again", not "all removed". |
| `PUT` | `/profiles/:id/provider-keys` | `{ keys }`, with `If-Match`. Paired devices only. Replaces the whole map: at most 32 names of lowercase letters, digits, `_`, `.` and `-`, each a non-empty string of at most 4096 characters. Leave a name out to remove it, and send back the names you don't know. |
| `PATCH` | `/profiles/:id/provider-keys` | The website's way to put a key in, write-only: `{ set?: { name: key }, remove?: [name] }`, applied to what is stored now (no `If-Match`). A browser session or a paired device; `403 session_required` for a personal access token or `API_TOKEN`. Answers `{ names, readable, version, updatedAt }`, never a key. `409 provider_keys_unreadable` when the stored keys can't be decrypted, rather than writing over them. The devices pick the key up on their next sync, unless one changed that key itself since. |
| `GET` | `/profiles/:id/provider-keys/names` | `{ names, readable, version, updatedAt }`: which keys are set, by name. A browser session or a paired device. |

**Overview.**

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/sync/overview` | `devices`: every paired TV with `lastSeenAt` and what it last reported — `appVersion`, `flavor`, `lastSyncAt`, `lastSyncOk`, `lastSyncError` (all `null` until its first report); left out when a device asks. Every profile with counts of `addons`, `enabledAddons`, `lists`, `resumePoints` and `watchedItems`, and when its TV settings and Home layout last changed; plus `server.database` (the `/health/ready` probe) and `server.jobs` (the last run of each scheduled job). Counts only, so locked profiles are included, as `GET /profiles` lists their names. |

### Sign-in and accounts

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/auth/status` | Public. `{ setupRequired, sso }`: `setupRequired` is true until the admin account exists; `sso` is `{ providerName }` when single sign-on is set up, otherwise null. Called with `API_TOKEN`, it also returns `multipleAccounts`, which the add-on service uses to decide whether keyless add-on URLs are safe. |
| `POST` | `/auth/bootstrap` | `API_TOKEN` only. `{ username, password }` → `{ token, account, sessionId }` (the website: a cookie and `{ account, sessionId }`). Creates the admin, which takes every profile that existed before accounts. `409` once an account exists. |
| `POST` | `/auth/login` | Public. `{ username, password }` → `{ token, account, sessionId }` (the website: a cookie and `{ account, sessionId }`). `401` for a wrong password or an unknown name alike; `429 { retryAfterSec }` after repeated failures, with the same escalating lockout as profile PINs. For an account with two-factor sign-in on, a right password answers `{ totpRequired: true, challenge }` instead, and no session. |
| `POST` | `/auth/login/totp` | Public. `{ challenge, code }` or `{ challenge, recoveryCode }` → what `/auth/login` answers on success. `challenge` is good for five minutes and only while the password and two-factor setup are unchanged (`401 totp_challenge_invalid` otherwise: sign in again). `401 totp_incorrect` for a wrong code, a code already used, or a used recovery code; five wrong codes from one address, or ten for one account from anywhere, lock the step for a while (`429`). |
| `GET` | `/auth/totp` | `{ enabled, enabledAt, recoveryCodesLeft }`. Session only. |
| `POST` | `/auth/totp/setup` | `{ currentPassword }` → `{ secret, uri }`: a new secret (base32) and its `otpauth://` URI for a QR code. Two-factor stays off until `/auth/totp/enable`. `409 totp_already_enabled` when it is on. Session only. |
| `POST` | `/auth/totp/enable` | `{ code }` → `{ recoveryCodes }`. A code from the new secret turns two-factor on. The ten recovery codes are shown only here; only their hashes are stored. A setup not finished within 15 minutes, or before the password changes, has to be started again. `400 totp_incorrect`, `400 totp_setup_missing`. Session only. |
| `POST` | `/auth/totp/disable` | `{ currentPassword, code }` (or `recoveryCode`). Turns two-factor off. `204`. Session only. |
| `POST` | `/auth/totp/recovery-codes` | `{ currentPassword, code }` (or `recoveryCode`) → `{ recoveryCodes }`. Replaces the recovery codes. Session only. |
| `POST` | `/auth/logout` | Ends this session and expires the website's cookies. `204`. |
| `GET` | `/auth/me` | `{ account: { id, username, isAdmin, mustChangePassword, totpEnabled } \| null, isAdmin, sessionId }`. `account` and `sessionId` are null for `API_TOKEN`. `mustChangePassword` is true while the account signs in with a password someone else set. |
| `PATCH` | `/auth/me` | `{ username, currentPassword }` → `{ account }`. `401 password_incorrect`, `409` for a taken name. |
| `DELETE` | `/auth/me` | `{ currentPassword }`. Deletes the signed-in account and everything its profiles own. The admin can't (`400 admin_cannot_delete`): hand admin on first. Expires the website's cookies. |
| `POST` | `/auth/password` | `{ currentPassword, newPassword, signOutTvs?, revokeAccessTokens?, replaceLinks? }`. Signs out every other session, and with `signOutTvs: true` every paired device. Deletes the account's access tokens unless `revokeAccessTokens: false`. `replaceLinks: true` stops every address that works without signing in: the profiles' addon and calendar addresses, shared list and setup links, the webhook key and unused invites. A single sign-on link stays (`DELETE /auth/oidc/link` ends it). Clears `mustChangePassword`; only a session signed in with that temporary password may leave `currentPassword` out. `409 sign_in_changed` when the password changed in the meantime. `204`. |
| `GET` | `/auth/tokens` | The account's personal access tokens: `{ tokens: [{ id, name, readOnly, createdAt, lastUsedAt, expiresAt }] }`. Never the tokens themselves. Session only, as are the two below. |
| `POST` | `/auth/tokens` | `{ name, currentPassword, readOnly?, expiresInDays? }` → `201 { token, accessToken }`. `name` is up to 60 characters; `expiresInDays` is 1 to 3650, or left out for a token that doesn't expire. `token` is in this response only. The password is the account's own: `422 password_required` without it, `401 password_incorrect` for a wrong one, which counts towards the sign-in lockout. At most 25 per account (`409 access_token_limit`). |
| `DELETE` | `/auth/tokens/:id` | Revokes one of the account's tokens. `204`; it stops working at once. |
| `GET` | `/auth/oidc` | `{ enabled, providerName, linked }`; `linked` is `{ label, createdAt, lastUsedAt }` for the provider account this account linked, or null. Session only, as are the two below. |
| `POST` | `/auth/oidc/link` | `{ currentPassword }` → `{ url }`: the provider's sign-in page, for the browser to go to. On the way back the provider account is linked to this one, replacing any linked before (and signing out the browsers that one signed in); one already linked to another account comes back as `#sso-error=taken` instead. `401 password_incorrect`; `404 sso_off`; `502 sso_unreachable`. |
| `DELETE` | `/auth/oidc/link` | `{ currentPassword }`. Unlinks the provider account and signs out the browsers it signed in, but not the one asking. `204`, `422 password_required`, `401 password_incorrect`, or `404` when none is linked. |
| `POST` | `/auth/oidc/login` | Public. → `{ url }`: the provider's sign-in page, with a cookie that ties the flow to this browser. `404 sso_off` when single sign-on isn't set up. |
| `GET` | `/auth/oidc/callback` | Public; where the provider sends the browser back. Always a `302` to the website: `#sso=signed-in` with the session cookie set, `#sso-totp=<challenge>` for an account with two-factor on (finish with `POST /auth/login/totp`), `#sso=linked` after linking, or `#sso-error=` one of `not_linked`, `taken`, `denied`, `failed`, `expired`, `account_gone`, `password_reset` (the account has a temporary password: sign in with that first). |
| `GET` | `/auth/sessions` | Where the account is signed in: `{ sessions: [...] }`, browsers (`kind: "browser"`, `id`, `current`, `userAgent`, `ipAddress`, `createdAt`, `lastUsedAt`, `expiresAt`) then TVs (`kind: "tv"`, `id`, `name`, `appVersion`, `createdAt`, `lastUsedAt`). Session only. |
| `DELETE` | `/auth/sessions/:id` | Ends one of the account's browser sessions. A TV is ended with `DELETE /devices/:id`. Session only. Ending this browser's own session also expires its cookies. |
| `POST` | `/auth/sessions/revoke-others` | `{ includeTvs?, revokeAccessTokens?, replaceLinks? }` → `{ browsers, tvs, accessTokens }`. Ends every other browser session, and every TV with `includeTvs: true`. Deletes the account's access tokens unless `revokeAccessTokens: false`. `replaceLinks` as for a password change. The calling session stays. Session only. |
| `GET` | `/auth/activity` | `{ events: [{ id, kind, detail, ipAddress, userAgent, createdAt }], more }`, newest first, at most 50, kept 90 days. `more` says there are older ones: `?before=<id>` with the last event's id returns the next page. `kind` is one of `sign_in`, `sign_in_failed`, `password_changed`, `password_reset`, `pin_changed`, `pin_removed`, `pin_cleared`, `pin_locked`, `tv_paired`, `tv_signed_out`, `session_revoked`, `signed_out_everywhere`, `username_changed`, `admin_granted`, `admin_transferred`, `addon_url_rotated`, `totp_enabled`, `totp_disabled`, `totp_failed`, `recovery_code_used`, `access_token_created`, `access_token_revoked`, `sso_linked`, `sso_unlinked`, `password_check_failed` (a wrong password typed while signed in), `recovery_codes_replaced`, `webhook_key_created`, `webhook_key_removed`, `notification_channel_added`, `notification_channel_changed` (a new address). A sign-in through single sign-on is `sign_in` with `detail: "Single sign-on"`. Session only. |
| `POST` | `/auth/invites` | Admin. `{ expiresInDays? }` (1–30, default 7) → `{ invite: { id, code, expiresAt }, url }`. The code is shown only here; only its hash is stored. `url` is built from `FETCH_WEB_PUBLIC`, or null when that is unset. An invite works only while the account that made it is the admin. |
| `GET` | `/auth/invites` | Admin. `{ invites: [{ id, createdAt, expiresAt, usedAt, usedBy }] }`. |
| `DELETE` | `/auth/invites/:id` | Admin. Revokes an invite. |
| `POST` | `/auth/register` | Public. `{ inviteCode, username, password }` → `{ token, account, sessionId }` (the website: a cookie and `{ account, sessionId }`). Creates the account and a first profile named after it. `400 invite_invalid` for a used, expired or unknown code; `409` for a taken name, which leaves the invite usable. |
| `GET` | `/auth/accounts` | Admin. `{ accounts: [{ id, username, isAdmin, mustChangePassword, totpEnabled, createdAt, profileCount }] }`. |
| `DELETE` | `/auth/accounts/:id` | Admin. `{ adminPassword }`. Deletes the account and everything its profiles own. `adminPassword` as for a temporary password. The admin account can't be deleted. |
| `POST` | `/auth/accounts/:id/password` | Admin. `{ newPassword, adminPassword }`. Gives a member a temporary password: they are signed out of every browser (not their TVs), their access tokens, single sign-on link and unfinished TV pairings are removed, the profiles' addon and calendar addresses, shared list and setup links, the webhook key and unused invites stop working, and `mustChangePassword` is set until they choose their own. `adminPassword` is the admin's own, asked again (`401 password_incorrect`), with a `code` or `recoveryCode` beside it when the admin has two-factor on (`401 totp_required`, `401 totp_incorrect`); `API_TOKEN` needs neither. Not for the caller's own account. |
| `POST` | `/auth/accounts/:id/totp/remove` | Admin. `{ adminPassword }`. Turns off a member's two-factor sign-in, for a lost authenticator and lost recovery codes. `adminPassword` as for a temporary password. Not for the caller's own account. `204`. |
| `POST` | `/auth/accounts/:id/make-admin` | Admin. `{ adminPassword }`. Hands the admin role to that account; there is one admin, so the caller stops being it, and the invites it made that nobody has used are deleted. |

Usernames are 3–32 characters of letters, numbers, `.`, `-` and `_`, and are
case-insensitive. Passwords are 8–256 characters, hashed with scrypt. Routes
that ask for a password again count wrong ones towards the same lockout as
signing in from that address (for IPv6, from the same /64 network).

A forgotten admin password, a PIN nobody can enter or a lost authenticator is
reset on the server with the `fetch` command; see
[troubleshooting](troubleshooting.md#forgotten-password-or-pin).

Two-factor codes are the standard TOTP kind (RFC 6238: SHA-1, six digits, 30
seconds, one step of clock drift either way), so any authenticator app reads
them. The secret is encrypted at rest under a key derived from `API_TOKEN`, so
rotating `API_TOKEN` leaves accounts with two-factor on able to sign in only
with a recovery code until it is turned off and on again (the API names them in
its startup error).

`GET /profiles` lists the caller's own profiles (every profile, for
`API_TOKEN`), and a new profile belongs to the caller's account. An account
can't delete its last profile.

### Settings and API keys

Keys saved here take precedence over the matching environment variable, so a
rotated key doesn't mean editing `.env` and restarting.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/settings/preferences` | Language, region, spoiler protection, `streamingProviders` (the services Discover gives an "On <service>" rail, `[]` until chosen), and the provider catalogue (`availableProviders`). Region, spoiler protection and `streamingProviders` are the caller's account's (an account that never set one gets the install's value); the language is the install's. With `API_TOKEN` (the add-on service), "the caller's account" is the account of the profile named by `x-profile-id`, or the admin's when none is named — the same for the region behind `/meta/:type/:imdbId/providers`, `/streaming` and the calendar's spoiler protection. |
| `POST` | `/settings/preferences` | `{ language?, region?, spoilerProtection?, streamingProviders? }`. Language is `en` or `en-US` shaped; region is two letters. Both are normalized. `streamingProviders` is a list of `availableProviders` keys, at most 3 after duplicates are dropped; an unknown key or a fourth service is a 400 and saves nothing from the post. Region, spoiler protection and `streamingProviders` are saved for the caller's account; changing the language takes the admin (`403 admin_required` otherwise, though sending the current one back is accepted). Clears the discovery cache. |
| `GET` | `/settings/job-status` | Background jobs that are currently failing — the Trakt poll, episode notifications, AI refresh. Otherwise these are only visible in the logs. Each entry in `runs` carries `runnable`: the job is scheduled on this server. |
| `POST` | `/settings/jobs/:name/run` | Starts the job's scheduled tick now, in the background; the other jobs in that tick run too (the Trakt poll runs all four Trakt jobs). `202 { status: "started" }`, `409 { status: "running" }` while that tick is already running (no second run starts), `404` for a job not scheduled on this server. Admin only; rate-limited. |
| `GET` | `/tmdb/status` | `{ configured, source }` where source is `db`, `env` or `none`. |
| `POST` | `/tmdb/key` | Validated against TMDB before saving, so a typo can't overwrite a working key. |
| `DELETE` | `/tmdb/key` | Reports the env fallback that remains, if any. |
| `GET` | `/omdb/status` | `{ configured }`. |
| `POST` | `/omdb/key` | Validated against OMDb before saving; its own error text is passed through. Posting an empty key deletes the stored one and returns `{ configured: false }`. |
| `DELETE` | `/omdb/key` | |
| `GET` | `/rpdb/status` | `{ configured, hasKey }`. |
| `POST` | `/rpdb/key` | Not validated on save — RPDB has no cheap check, so a bad key shows up as missing posters rather than an error here. Posting an empty key deletes the stored one. |
| `DELETE` | `/rpdb/key` | |
| `GET` | `/rpdb/config` | Used by the add-on service, which needs the key to build poster URLs itself. There is no per-title poster endpoint: everywhere else the API substitutes RPDB posters into the metadata it already returns. An RPDB poster's address contains the key, so any signed-in account can read it from there; answers to the add-on service, and add-on addresses without a key of their own, use plain posters. This is the one route that hands a stored third-party key back out, so it takes the add-on's service token and 404s for anything else — a browser holds `API_TOKEN` too. `/rpdb/status` is what Settings reads. |

### AI recommendations

Any OpenAI-compatible chat-completions endpoint, including a local one.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/ai/config` | The caller's account's provider. Header values are redacted but for a few that never hold a key, as are values in the URL's query and any name and password in it; sending them back redacted keeps the stored ones. Includes `lastGeneratedAt`. |
| `POST` | `/ai/config` | `{ config: { url, headers, payload: { model, max_tokens? } } }`, saved for the caller's account and used for its profiles' recommendations. `max_tokens` below 2048 is clamped up — under that, responses truncate mid-JSON. Only the admin's URL may be a private-network or loopback address; anyone else's must be public (400 otherwise). The same rule applies to notification channel URLs. When a profile other than a kids one has a PIN, the request must come from such a profile, opened with its PIN (`403 pin_profile_required`): the provider is sent every profile's watch history. |
| `DELETE` | `/ai/config` | The same PIN rule as saving. |
| `POST` | `/ai/test` | Sends one trivial prompt. On failure returns `{ success: false, outcome, error }`, where `outcome` is one of `blocked` / `misconfigured` / `unreachable` / `rejected` / `failed` — never the status code, the socket error or the upstream body, so it can't be used as an SSRF probe. Redirects are not followed; the detail is in the server log. Only the config's `model` is used from its `payload`. 10 a minute. |
| `GET` | `/recommendations/ai?type=&limit=` | With reasons per title. Falls back to TMDB seeds when no provider is configured. `limit` caps at 20. |
| `POST` | `/recommendations/ai/refresh` | Drops the cached set; the next request regenerates. 10 a minute. |

URLs are checked twice: syntactically on save, and against DNS immediately
before each outbound request — records can change after a config is saved.

### Home folder covers (#1647)

Covers the website keeps for Home folders: uploaded, or made by the account's
image-generation provider (an OpenAI-style `images/generations` endpoint, set
up beside the AI provider and reached under the same outbound rules). Each is
cropped to its tile (poster 400×600, landscape 800×450, square 512×512),
re-encoded as JPEG and stored in Postgres; the provider's own links are never
kept. A new cover is a choice: it is kept once a save of the profile's folders
points at it, and removed after a day otherwise. A kept cover no folder uses
any more is removed after 7 days.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/images/covers/<id>.jpg` | The cover, without a sign-in (the TV loads it like TMDB artwork; the random id keeps it private). `Cache-Control: public, max-age=31536000, immutable`. |
| `POST` | `/profiles/:id/collections/cover-images` | `{ data, shape }`: the image as base64 (a `data:` URL's prefix is allowed), at most 10 MB, and `POSTER`/`LANDSCAPE`/`SQUARE` → `201 { id, path }`. Not an image, or one too long and thin for its tile: `400 invalid_image`. |
| `POST` | `/profiles/:id/collections/cover-images/generate` | `{ title, shape, rowTitle? }` → `{ covers: [{ id, path }], remainingToday }`: 2 images, each billed to the account, at most 20 an account a UTC day (`429 image_quota`). No provider: `409 image_generation_not_configured`; the provider failed: `502 image_generation_failed`. Refused to someone helping from another account. |
| `GET` | `/ai/image-config` | `{ configured, config, imagesPerRequest, dailyLimit }`, headers redacted. |
| `POST` | `/ai/image-config` | `{ config: { url, headers, payload: { model, quality?, size? } } }`, saved for the caller's account. `prompt` and `n` are set per request and dropped. A redacted key is kept only for the address it was saved for. |
| `DELETE` | `/ai/image-config` | |

### Trakt

Each profile has its own Trakt connection; these routes act on the requesting
profile's (`x-profile-id`). The OAuth `state` records which profile started the
flow, so the callback, which has no session, stores the tokens under that
profile, and refuses them if the profile was deleted in the meantime.

Sign-in follows Trakt's current API: the Authorization Code flow with PKCE
(`S256`) on `auth.trakt.tv`, with no Client Secret. The verifier is kept beside
the `state` and sent only at the code exchange; refreshes send the client id
and the single-use refresh token.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/trakt/status` | |
| `GET` | `/trakt/oauth/authorize` | Starts the flow. Not with a read-only access token. |
| `GET` | `/trakt/oauth/callback` | The redirect target. No bearer token; bound to the flow by `state`. |
| `POST` | `/trakt/import` | One-time history import. `409` if an import is already running. |
| `POST` | `/trakt/poll` | Run the scheduled poll now; `409` while the profile's last one is still running. History, watchlist, then resume points from Trakt's `/sync/playback`. The response adds `playback: { fetched, resumePoints, removedFromTrakt }`, with an `error` in it when only that step failed. `truncated` says the page cap cut this run's history read short. `backlog` says history an incremental poll or a backdated-play check didn't reach is still waiting, and later polls carry on through it. A full import (`fullBackfill: true`) cut short answers `truncated: true` with `backlog: false`: later polls don't carry it on, and only a higher `TRAKT_BACKFILL_MAX_PAGES` reaches the rest. |
| `POST` | `/trakt/disconnect` | |

### Simkl

Each profile has its own Simkl connection; every route acts on the requesting
profile's. Sign-in is Simkl's PIN flow. 409 `simkl_not_configured` when the
server has no `SIMKL_CLIENT_ID`.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/simkl/status` | `{ configured, connected, username, lastSyncedAt, pending }`; `pending` is the code being waited on, if any. |
| `POST` | `/simkl/pin` | Starts a sign-in: `{ userCode, verificationUrl, expiresAt, interval }`. The person enters `userCode` at `verificationUrl`. |
| `POST` | `/simkl/pin/poll` | Checks once: `{ result: "pending" \| "connected" \| "expired" \| "none", status }`. Call it every `interval` seconds. |
| `POST` | `/simkl/sync` | `{ full? }`. Reads the Simkl library (only what changed since the last sync unless `full`) into the profile: `{ movies, episodes, watchlist, skipped, full }`. 401 when Simkl has rejected the sign-in. |
| `POST` | `/simkl/disconnect` | Forgets the sign-in. Simkl tokens don't expire and have no revoke call. |

Plays recorded in Fetch, watchlist adds and scrobbles are sent to the profile's
Simkl as they happen, best-effort.

### MDBList

The same shape as Simkl, with MDBList's OAuth device flow (write scope). 409
`mdblist_not_configured` without `MDBLIST_CLIENT_ID`.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/mdblist/status` | `{ configured, connected, username, lastSyncedAt, pending }`. `pending` is `null` for a read-only access token. |
| `POST` | `/mdblist/device` | Starts a sign-in: `{ userCode, verificationUrl, verificationUrlComplete, expiresAt, interval }`. The sign-in page is always https://mdblist.com. The device code itself stays on the server. |
| `POST` | `/mdblist/device/poll` | `{ result: "pending" \| "connected" \| "expired" \| "denied" \| "none", status }`. |
| `POST` | `/mdblist/sync` | `{ full? }`. Reads watched history and the watchlist into the profile, unless MDBList's last activities show no change (`unchanged: true`). 401 when MDBList revoked the sign-in. One started while another runs answers with that one. 10 a minute. |
| `POST` | `/mdblist/disconnect` | Revokes the token with MDBList, then forgets it. |

### Media servers

A profile's Plex, Jellyfin and Emby sign-ins; every route acts on the
requesting profile's. Addresses are checked like an AI provider's, under the
account's scope: only the admin's profiles may reach a private-network server
(`422 server_blocked` otherwise).

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/media-servers` | `{ providers, servers: [{ id, provider, serverName, address, userName, importWatchState, lastSyncedAt, libraries, connectedAt }], plexLink }`. `plexLink` is `null` for a read-only access token. `libraries` is the server's film, series and mixed libraries, `[{ id, name, kind: "movies" \| "shows" \| "mixed", selected }]`, listed at sign-in and on each sync; `null` until the server has listed them, when every library is read. |
| `POST` | `/media-servers/plex/link` | Starts a Plex sign-in: `{ code, linkUrl, expiresAt, interval }`; the code is entered at plex.tv/link. |
| `POST` | `/media-servers/plex/link/poll` | `{ result: "pending" \| "connected" \| "expired" \| "none", servers }`. On `connected`, each server on the account (Plex Media Server 1.30+) that answers at an allowed address is saved. |
| `POST` | `/media-servers/:provider/sign-in` | `jellyfin` or `emby`: `{ address, username, password }` (Jellyfin 10.9+, Emby 4.7+). 201 `{ serverName, userName }`; 401 `server_auth` on a wrong password. |
| `PATCH` | `/media-servers/:id` | `{ importWatchState?, selectedLibraries? }`. `selectedLibraries` is the ids of the libraries a sync reads; the others listed are skipped, and one the server adds later is read until it is turned off. At most 500 ids, the most libraries kept per server. A library newly read (turned on, or new on the server) is read in full on the next sync, older plays included. 409 if the libraries haven't been listed yet. |
| `POST` | `/media-servers/:id/libraries/refresh` | Asks the server for its libraries again, keeping what was chosen; returns the server. |
| `POST` | `/media-servers/:id/sync` | Reads the server now: `{ movies, episodes, resumePoints, skipped }`. One started while that server is being read answers with that read. A sync reads at most 200,000 items, 1 GB and 30 minutes; `429` with `code: "busy"` as for an import below, counted apart. |
| `DELETE` | `/media-servers/:id` | Signs out (Jellyfin and Emby) and forgets the sign-in. |

### Stremio add-on

These serve Stremio clients directly, at per-profile URLs: the `:secret` in the
path is both the credential and the profile selector.

| Method | Path |
| --- | --- |
| `GET` | `/addon/stremio/:secret/manifest.json` |
| `GET` | `/addon/stremio/:secret/catalog/:type/:id.json` |
| `GET` | `/addon/stremio/:secret/configure` |
| `GET`/`POST` | `/addon/config` |

`GET /addon/config` answers for the calling profile and also returns
`stremioManifestPath`/`stremioManifestUrl` (the API's own catalog addon) and
`stremioProfileKey`, the same per-profile key, which the website puts in the
addon service's install URL: `<ADDON_PUBLIC_BASE>/u/<profileId>/<key>/manifest.json`.
The three are `null` for an access token, a TV and the addon service.
With `ADDON_REQUIRE_SIGNED_URLS=true` that is the only URL form the addon
service serves; under the default `auto` it is the only one once a second
account exists, which the addon learns from `GET /auth/status` (called with
`API_TOKEN`, it adds `multipleAccounts`).

Each profile's key also depends on its key generation, which **Change this
profile's addon URL** in Settings (`POST /profiles/:id/addon-url/rotate`) moves
on: the old URL then answers `404` from the API and the addon service alike,
and other profiles' URLs are unchanged. A profile that has never been changed is
at generation 0, which derives the same key as before generations existed, so
installed URLs kept working through the upgrade. Rotating `API_TOKEN` still
changes every profile's key.

A custom list's catalog, or the watchlist's (a Home folder can be filled from either), is also served as plain JSON at
`/stremio/list/:listId?type=&limit=&profileId=`, which the TV and desktop apps
read. Without `profileId` the profile comes from `x-profile-id`, as on other
routes, and with neither, the default (oldest) profile.

### Push notifications

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/push/public-key` | VAPID public key. |
| `POST` | `/push/subscribe` | `{ endpoint, keys: { p256dh, auth } }`. The endpoint must resolve to a real push service over https — including its DNS result — so a stolen API token can't turn the notification job into an SSRF proxy. Not for an access token or a TV (`403 session_required`). It ends when the browser's sign-in is signed out or revoked, or the password is reset. A profile keeps its newest 20. |
| `POST` | `/push/unsubscribe` | `{ endpoint }`. |
| `POST` | `/push/test` | `{ endpoint }` → `{ sent: true }` after sending one test notification to that subscription only. `404` when no subscription has that endpoint or it belongs to another profile. A push service that answers 404/410 has dropped it: the subscription is deleted and the answer is `{ sent: false, expired: true }`. Any other push-service failure is a `502`. Rate-limited. |
| `POST` | `/push/status` | `{ endpoint }` → `{ registered, thisProfile, profileName }`: whether the server holds this browser's subscription, and which profile its alerts go to. A subscription is the browser's, one per browser, and `/push/subscribe` from another profile moves it. `profileName` is `null` for a profile of another account. |

### Notification channels

Non-push notification targets, scoped to the calling profile: `ntfy`, `gotify`,
`discord`, `webhook` and `apprise` (an [Apprise API](https://github.com/caronc/apprise-api)
server, and through it email, Telegram, Matrix and the rest of what Apprise
speaks). Unlike a push endpoint, these may point at a LAN or
loopback address — reaching a self-hosted ntfy is the point — so the URL is held
to the same rules as the AI provider endpoint instead: http(s) only, never the
cloud-metadata/link-local range, checked by DNS as well as by name, and
re-resolved immediately before each send. Redirects are refused, not followed.

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/notifications/channels` | The profile's channels. The stored token is never returned — only `hasToken` — and `url` is masked (`https://ntfy.sh/…`), since for a webhook the URL is the secret. `urlReadable` is `false` when the URL was encrypted under a previous `API_TOKEN`. |
| `POST` | `/notifications/channels` | `{ kind, url, name?, token?, enabled?, adminAlerts? }`. An ntfy URL must include its topic; Gotify requires a token; an Apprise URL is the server's `/notify/<key>`, or the bare `/notify` with the Apprise service URLs as `token`. Ten channels per profile. `adminAlerts: true` also sends the channel the server's own alerts, and only the admin may set it (`403 admin_required`). |
| `PATCH` | `/notifications/channels/:id` | `{ name?, url?, token?, enabled?, adminAlerts? }`. Omitting `url` or `token` keeps the stored one; `""` clears the token. A stored token isn't sent to another server: a `url` on a different one needs `token` too (`400 channel_token_required`). A new `url` from anyone but the admin turns `adminAlerts` off. |
| `DELETE` | `/notifications/channels/:id` | |
| `POST` | `/notifications/channels/:id/test` | Sends a real test notification. Returns `{ success }`, or `{ success: false, outcome, error }` with the same collapsed `outcome` set as `/ai/test` — an upstream failure is a result, not a `500`, and neither the status code nor the socket error is echoed back. |

Two kinds of event are sent. `upcoming-episode` goes to every enabled channel
of the profile. The server's own alerts go to the enabled channels the admin
marked `adminAlerts`, on an admin account's profiles: `job-failing` when a
background job has failed three runs in a row (once, not on every failure
after), `job-recovered` when it next succeeds, `tv-sync-failing` when a TV
that was syncing reports a failed sync, `credentials-unreadable` when the
startup sweep finds stored credentials the current `API_TOKEN` can't decrypt
(sent on each start until they are fixed; a channel whose own URL is among them
can't carry it, so the startup log stays the record), and
`trakt-reconnect-needed` when Trakt refuses to renew a profile's sign-in (once,
until it refreshes again or the profile reconnects). A generic webhook receives
the event name in `event`.

A generic `webhook` receives `{ event, title, message, url, data }`; for an
upcoming episode, `data` carries `seriesImdbId`, `seriesName`, `season`,
`episode` and `episodeName`. Links (`url`, and the tap target on ntfy, Gotify
and Discord) are only included when `FETCH_WEB_PUBLIC` tells the API where
the web UI lives.

### Export and import

| Method | Path | Notes |
| --- | --- | --- |
| `GET` | `/export` | This route and the imports and account export below run two at a time per account and four for the server; past that they answer `429` with `code: "busy"` and `Retry-After`. The profile's data as JSON (`version: 2`): lists with their description and items (each with its `position` in the list's manual order, `null` when never arranged), watch events, series progress, ratings, resume points (`playback`), collections (without their sources' `addonUrl`), tags (`tags`), dropped shows (`droppedShows`), the TV settings document (`tvSettings`, less any credential key and any setting that holds an address) and the arranged Home rows (`homeLayout`), and the profile's appearance and parental settings (`profile.settings`). The profile's addons are not included, because a manifest URL often carries an account key; nor are paired devices: they belong to the install, not a profile, and a restored server pairs its TVs again. `unreadable` (`["tvSettings", "collections"]`) names what was left out because the encryption key changed since it was saved. |
| `POST` | `/import` | Restores an `/export` payload. The body's `version` must be `1` or `2`; anything else is a `400` rather than a partial restore. Every write runs in one transaction: an import that fails partway writes nothing and answers `500` with `code: "import_failed"`. A new list gets the file's description and order; an existing list gains a description only if it has none, and keeps its own order when it has been arranged (the file's titles then join it unarranged). Tags merge by name, dropped shows are added, and the TV settings and Home layout are restored only onto a profile that has none yet (the summary's `tvSettings` and `homeLayout` say whether they were); a Home row for a list follows the list to its restored id. Resume points only move forward: one is skipped when the profile already has a newer pause for that title, or a watch of it at or after the pause, so restoring an old backup can't bring back something finished since. The summary's `playback` count is the points actually written. A file from before resume points were exported has no `playback` and imports fine. Profile settings are restored as exported, except that a request without parental authority (see `PATCH /profiles/:id`) cannot use them to lift the profile's parental limits: those fields are left out, a tightening still applies, and the summary's `parentalLimitsSkipped` names what was skipped. Collections are added when the profile doesn't already have one with the same id, and a website-list source is pointed at the list it was restored into. |
| `POST` | `/data/clear` | `{ history?, ratings? }`, at least one `true` → `{ cleared: { watchEvents, seriesProgress, playbackProgress, ratings } }`. Clears the profile's watch history (with its series progress, resume points and check-in) and/or its ratings. Lists and settings stay. A connected tracker may bring history back on its next sync. |
| `GET` | `/export/account` | Every profile of the caller's account this request can open, one `/export` payload each: `{ kind: "account", version: 2, exportedAt, profiles: [...], skipped: [{ name }] }`. A PIN profile whose PIN wasn't entered here (no profile token for it) is not exported and is named under `skipped`; each profile's PIN is checked in the same repeatable-read snapshot its backup is read from. Each entry's `profile.settings` also carries the profile's `kidsRules` (as `GET /profiles` shows them) when it has any, which `/export` leaves out. `API_TOKEN` exports the admin's account. |
| `POST` | `/import/account/preview` | The review step of an account import; writes nothing. The body is an account file, or a single-profile `/export` file read as one entry. Answers `{ kind: "account" \| "profile", entries, skipped, canCreateProfiles, maxEntriesPerImport, profiles }`: each entry is `{ index, name, isKidsProfile, match, blocked }`, where `match` is the account's one profile of the same name (case-insensitive) or `null` when one will be created, and `blocked` is `null` or why it can't go there: `kids_target` (a kids profile only takes a kids profile's entry), `pin_locked` (that profile's PIN wasn't entered), `parental_authority` (a new profile needs a grown-up, as on `POST /profiles`), `ambiguous` (more than one profile has the name, or another entry of the file matches the same profile; the person picks) or `unreadable` (with `error`; this includes profile settings that don't validate). `isKidsProfile` is read from the same validated settings a created profile gets. `profiles` lists the account's profiles (`id`, `name`, `isKidsProfile`, `locked`) for choosing another target. An account file holds at most 1000 profiles (`413`); `maxEntriesPerImport` (50) is how many `POST /import/account` takes at a time. |
| `POST` | `/import/account` | `{ file, mapping: [{ entryIndex, targetProfileId, importKey? }] }`, where `targetProfileId` is a profile of the account or `"new"`, at most 50 entries a request (`413`, `code: "too_many_entries"`; a larger file goes in batches). `importKey` (8–64 of `A-Za-z0-9_-`, one per entry) is the client's name for the entry, kept across retries: an entry already imported under it in this account (within a day) is not written again but answered with that import's row plus `alreadyImported: true`, and a retry sent while the first is still running waits for it. Every entry is read and every target checked before anything is written: an unreadable or oversized entry answers as `POST /import` would, with its `entryIndex`; a kids target for a grown-up's entry is a `409` with `code: "kids_target"`, a PIN profile not unlocked here a `403` with `code: "pin_locked"`, a profile outside the account a `404`, and creating a profile without parental authority a `403`. Each entry is then merged as `POST /import` merges (nothing is deleted), in a transaction of its own: a `"new"` target is created there under `POST /profiles`' rules, with the entry's name, appearance, kids flag, parental limits and kids rules (never a PIN). The profile settings are otherwise left alone: a profile merged into keeps its own. An existing target is locked and checked again in its transaction; one that has since gained a PIN, become a kids profile or left the account fails with that `code`. Answers `{ status: "imported", profiles: [...] }`, one row per entry: `{ entryIndex, name, status: "imported", profileId, profileName, created, summary }` or `{ entryIndex, name, status: "failed", error, code }`. Entries not in `mapping` are skipped. |
| `POST` | `/import/csv` | Header must include `imdbId,type,watchedAt`; `season,episode` optional. At most 200,000 rows (`413`, `code: "too_many_rows"`). |
| `POST` | `/import/stremio/link` | Starts importing a Stremio account into the profile: `{ state: "waiting", code, link, expiresAt }`. The code is approved at `link`. `502` when Stremio can't be reached. |
| `POST` | `/import/stremio/link/poll` | Where it stands: `{ state }`, one of `idle`, `waiting` (with `code`, `link`, `expiresAt`), `importing`, `done` (with `summary: { movies, episodes, resumePoints, skipped, unreadable }`), `expired` or `failed` (with `error`). While waiting, asks Stremio once whether the code was approved and, when it was, starts the import in the background. The account is read once and signed out. |
| `POST` | `/import/stremio/link/cancel` | Drops a waiting code or a finished result; an import already running finishes. |
| `POST` | `/import/external` | `{ format, csv, listName? }` where format is `letterboxd-diary`, `letterboxd-ratings`, `letterboxd-watched`, `letterboxd-watchlist`, `imdb-ratings`, `imdb-watchlist`, `imdb-list` (needs `listName`), or `simkl` → `{ status, format, summary: { imported, ratingsImported, listed, skipped } }`. A file whose header isn't that export's is a `400` with `code: "bad_format"`. |

Letterboxd exports carry no IMDb ids, so each unique title costs a TMDB search.
Those two formats are capped at 10,000 rows; the id-carrying formats allow
200,000 per collection. Over the cap is a `413` with
`code: "too_many_rows"` — a row limit, not a byte limit, so raising
`MAX_BODY_SIZE_MB` does not affect it.

### Webhooks

No bearer token. Authenticated by an account's webhook key (`fwh_…`, see
`/auth/webhook-key` below) or by `WEBHOOK_SECRET`, in the `x-webhook-secret`
header where the sender supports one and in the `token` query parameter where it
doesn't (Plex). A key limits the play to its account's profiles, and
`WEBHOOK_SECRET` to the admin account's: `profile=<id>` naming a profile outside
that account is a 404, and the account-name match only looks inside it. Prefer
the header: Fetch redacts `token` from its own application logs
(`?token=REDACTED`), but a reverse proxy or any other hop in front of it keeps
its own access log, and that copy still carries the query string. The answer is
`{ status }` and says nothing about the profile or the title.

| Method | Path |
| --- | --- |
| `POST` | `/webhooks/plex` |
| `POST` | `/webhooks/jellyfin` |
| `POST` | `/webhooks/emby` |

| `GET` | `/auth/webhook-key` |
| `POST` | `/auth/webhook-key` |
| `DELETE` | `/auth/webhook-key` |

The `/auth/webhook-key` routes take a signed-in session (400 otherwise) and
manage that account's key: `GET` returns `{ configured, createdAt, lastUsedAt }`
(`lastUsedAt` is when a media server last reached a webhook with the key, kept
to the minute, and `null` until one has; a new key starts at `null`), `POST`
takes `{ currentPassword }`, makes a key and returns `{ key, createdAt }` with a
201, replacing any earlier key (`422 password_required`, `401
password_incorrect`), and `DELETE` removes it (204). The key is stored as a SHA-256 hash, so
`POST` is the only time it is returned.

Set `WEBHOOK_ALLOWED_IPS` to also restrict `WEBHOOK_SECRET` by source address;
it doesn't apply to account keys. See the
[webhook secret placement](../README.md#webhook-secret-placement) section of the
README for which field each server can actually send.

## Deprecated routes

These routes still work, but they answer with a `Deprecation: true` header (and a `Link`
to this section), and they will be removed in a future major version of the API. Nothing
in this repository calls them any more; the replacement, where there is one, is listed
with the route.

- `GET /meta/:type/:imdbId/cast` — the cast and director are part of the title detail
  response, `GET /meta/:type/:imdbId/bundle`.
- `GET /streaming/providers` — no replacement. The nine provider keys, with their TMDB
  ids: `netflix` (8), `amazon` (9), `disney` (337), `apple` (350), `hulu` (15), `max`
  (1899), `paramount` (531), `peacock` (386), `crunchyroll` (283).
- `DELETE /lists/:listId/items/:imdbId?type=` — use
  `DELETE /lists/:listId/items/:type/:imdbId`, which says the type instead of inferring it.
