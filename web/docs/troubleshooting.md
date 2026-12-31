# Troubleshooting

Things that go wrong when self-hosting Fetch, and what they actually mean.
Most are configuration rather than bugs — if something here doesn't match what
you're seeing, [open an issue](https://github.com/TheShield2594/fetch/issues).

Two things to check before anything else:

```bash
docker compose ps          # is everything actually up?
docker compose logs api    # the API logs the reason it refused to start
pnpm smoke                 # end-to-end check of the health and catalog endpoints
```

- [Startup](#startup)
- [Nothing loads in the browser](#nothing-loads-in-the-browser)
- [Installing as an app, offline and push](#installing-as-an-app-offline-and-push)
- [Posters and metadata are missing](#posters-and-metadata-are-missing)
- [Watch history isn't appearing](#watch-history-isnt-appearing)
- [The Stremio add-on](#the-stremio-add-on)
- [Trakt](#trakt)
- [Import and export](#import-and-export)
- [Notifications](#notifications)
- [Scheduled job intervals](#scheduled-job-intervals)
- [AI recommendations](#ai-recommendations)
- [Database and migrations](#database-and-migrations)
- [Still stuck](#still-stuck)

## Startup

### "Refusing to start in production due to configuration problems"

The API checks these things before it will start in production, and names the
ones that failed:

| Message | Fix |
| --- | --- |
| `API_TOKEN is not set` | `openssl rand -hex 32` into `.env` |
| `API_TOKEN is set to the development default "dev-token"` | As above — `dev-token` is fine locally, never in production |
| `DATABASE_URL is not set` | Set it, or let compose build it from `POSTGRES_PASSWORD` |
| `DATABASE_URL uses the development default Postgres password` | Change `POSTGRES_PASSWORD` from `postgres` |
| `FETCH_SECRET_KEY is shorter than 32 characters` / `is the same as API_TOKEN` | Generate it with `openssl rand -hex 32`. On an install that already has stored credentials, move them onto the new key with `fetch rotate-key` ([below](#stored-credentials-cant-be-decrypted)) |

This is deliberate. The first four leave the API reachable by anyone who can route to
it, and every one of them is easy to leave behind after a local trial run.

### "WEBHOOK_SECRET not set — webhook endpoints will reject all requests"

A warning, not a failure. Everything else works; only the Plex and Jellyfin
webhooks are disabled. Set `WEBHOOK_SECRET` if you use them.

### The `api` container restarts in a loop

It waits on `migrate` completing and Postgres being healthy. Check those first:

```bash
docker compose logs migrate
docker compose logs db
```

A failed migration is the usual cause — see
[Database and migrations](#database-and-migrations).

### The `addon` container restarts in a loop

`docker compose logs addon` says why. Since the add-on stopped being given
`API_TOKEN`, it needs `FETCH_ADDON_KEY` in `.env` and refuses to start without
one (or with one that isn't a `fak1_…` key):

```bash
docker compose pull && docker compose up -d api   # the addon-key command is new in this API image
docker compose exec api fetch addon-key           # paste the output into .env as FETCH_ADDON_KEY
docker compose up -d addon
```

The key is derived from `API_TOKEN`, so after rotating that token, run it
again. See [The add-on's key](../README.md#the-add-ons-key).

A warning that `FETCH_API_TOKEN is deprecated` means the add-on is still
configured the old way. It works, but the add-on container holds the server's
root token; set `FETCH_ADDON_KEY` as above and take `FETCH_API_TOKEN` out of
the `addon` service.

### Stored credentials can't be decrypted

The API logs `stored credential(s) cannot be decrypted` and names them: the key
they were encrypted under (`FETCH_SECRET_KEY`, or `API_TOKEN` when that is
unset) has changed. Put the old value back in `.env` and `docker compose up -d`.
To change the key without losing them, rotate it instead:

```bash
docker compose stop api
docker compose run --rm api fetch rotate-key --old "<current key>" --new "$(openssl rand -hex 32)"
# then set FETCH_SECRET_KEY to the --new value in .env
docker compose up -d
```

It re-encrypts everything in one transaction, or changes nothing and lists the
credentials it couldn't open. README.md, "Secrets at rest", has the details.

A TV or the website saying **"can't be read since the server's encryption key
changed"** (`document_unreadable`) is the same thing for a profile's TV settings
or Home folders. If the old key is gone for good, delete the ones that can't be
read, and a TV or computer that still has its own copy saves it again:

```bash
docker compose exec api fetch forget-unreadable
```

### Compose refuses to start at all

`API_TOKEN` and `POSTGRES_PASSWORD` are required and have no defaults. Compose
fails rather than silently starting an unauthenticated stack.

## Nothing loads in the browser

### Works on the server, not from your phone

The most common setup problem. `localhost` in the URLs means "this device", so a
phone loading the page tries to reach *itself*.

With none of the URLs below set, the page doesn't have this problem: it calls
`/api` and `/addon` on the address it was opened at, and the `web` container
passes them on to the API and add-on. So the quickest fix is often to *remove*
a stale `localhost` or example value from `VITE_API_BASE`, `VITE_ADDON_BASE`,
`FETCH_API_PUBLIC` or `ADDON_PUBLIC_BASE`, and set `FETCH_PUBLIC_URL` (which
the links the API builds need) instead. If you do set them one by one, each
has to be the address the client actually uses:

Every public URL in `.env` has to be the LAN IP (or domain) the client actually
uses:

```
FETCH_API_PUBLIC=http://192.168.1.25:7000
FETCH_WEB_PUBLIC=http://192.168.1.25:7002
ADDON_PUBLIC_BASE=http://192.168.1.25:7001
VITE_API_BASE=http://192.168.1.25:7000
VITE_ADDON_BASE=http://192.168.1.25:7001
FETCH_ALLOWED_ORIGINS=http://192.168.1.25:7002
```

None of them need a rebuild. `api` and `addon` read theirs at startup, and the
`web` container writes `VITE_API_BASE`/`VITE_ADDON_BASE` into `dist/config.js`
when it starts — the page prefers that over whatever was baked into the bundle.
So one command applies all six, recreating whichever containers now have a
different environment:

```bash
docker compose up -d
```

The internal ones (`FETCH_API_BASE`, pointing at `http://api:7000`) stay as
they are — that's service-to-service traffic inside the Docker network, and it
doesn't go via your LAN.

### 502 from /api or /addon

The `web` container answered, but couldn't reach the `api` or `addon` service
it passes those paths to. `docker compose ps` shows which one isn't running —
the add-on refuses to start without `FETCH_ADDON_KEY`, for instance, and
`docker compose logs web` names the address it tried. If you renamed either
service or run it elsewhere, set `FETCH_API_UPSTREAM` / `FETCH_ADDON_UPSTREAM`
on the `web` service.

### Blocked by CORS

The browser's origin has to be in `FETCH_ALLOWED_ORIGINS`. Scheme, host and
port all have to match — `http://192.168.1.25:7002` and
`http://fetch.local` are two different origins, so list both if you use
both.

### Blank page behind a reverse proxy

The page itself is static and the web container does not filter by hostname, so
a blank page means the app loaded and then could not reach the API. Check the
browser console for which of the two it is:

- A **Content-Security-Policy** violation — the API is reachable at a different
  address than `VITE_API_BASE`, a per-browser override under Settings, say. Add
  that origin to `CSP_CONNECT_SRC_EXTRA` on the `web` service.
- A **CORS** error — add the origin the browser is using to
  `FETCH_ALLOWED_ORIGINS` on the `api` service, domain included, not just
  the LAN IP.

### 401 on every request

The browser's stored API token doesn't match `API_TOKEN`. Re-enter it in
Settings. A bearer-token failure carries a `WWW-Authenticate: Bearer` header,
which is how the client distinguishes it from other 401s such as a wrong
profile PIN.

### Forgotten password or PIN

**A member forgot their password.** The admin opens Settings → Invites &
accounts, picks **Set temporary password** on that account, and passes the
password on. The member is signed out of every browser and asked to choose a
new password when they next sign in. Their access tokens are deleted and their
single sign-on link is removed; they can make and link new ones.

**The admin forgot their password**, or there is no admin who can sign in. Reset
it from the server, where the API container runs:

```bash
docker compose exec api fetch reset-password <username>
```

It prints a temporary password, signs the account out of every browser, deletes
its access tokens, unlinks single sign-on and asks for a new password at the
next sign-in; until then that sign-in can do nothing else. It also stops every
address that works without signing in: Stremio addon and calendar addresses,
shared list and setup links, the media server webhook key and unused invites.
Make new ones in Settings and put them where you used the old ones, a TV
running this server's own addon included.

Paired TVs keep working. If someone else may have used the account, sign them
out from Settings → Account → Where you're signed in (or TV → Sign out all
devices).

Add `--password '<new password>'` to choose
it yourself. `docker compose exec api fetch accounts` lists the accounts and
their profiles if you're not sure of a username.

**Changing your own password** (Settings → Account) signs out your other
browsers and deletes your access tokens, unless you untick that. Tick **Also stop
my old links** if someone else may have copied one. It keeps single
sign-on linked: unlink it in Settings → Single sign-on if someone else may have
linked theirs.

**A profile's PIN is forgotten.** The admin can clear it on a profile in their
own account: Settings → Profile, open **Change PIN** on that profile, then
**Forgot the PIN?**, and enter the account password. For any profile, from the
server:

```bash
docker compose exec api fetch clear-pin "Kids Room"
```

Give the profile's name, in quotes if it has a space (the command refuses a name
split into two words rather than guessing), or its id. Add `--account <username>`
when two accounts have a profile of that name. The
profile is then open to anyone using that account until a new PIN is set.

**A phone with the authenticator app is lost.** Sign in with one of the
recovery codes saved when two-factor sign-in was turned on (**Lost your phone?
Use a recovery code** on the code screen); each works once. Then turn
two-factor off and on again in Settings → Account to set up the new phone, or
make new recovery codes there. With no recovery codes left, the admin can turn
it off for a member: Settings → Invites & accounts → **Turn off two-factor** on
their account, with the admin's own password (and a code, if the admin has
two-factor on). For any account, the admin's
included, from the server:

```bash
docker compose exec api fetch reset-2fa <username>
```

The account then signs in with its password alone until two-factor is turned on
again. Changing the encryption key (`FETCH_SECRET_KEY`, or `API_TOKEN` without
one) other than with `fetch rotate-key` has the same effect as losing the phone,
since the secret is encrypted under it: recovery codes still work, and so does
this command.

**A Stremio addon URL got out.** Anyone holding a profile's addon URL can read
that profile's lists in Stremio. Setting or changing the profile's PIN stops it,
as does a password reset. Otherwise, replace it from Settings → Stremio addon →
**Change this profile's addon URL** while using that profile: the old URL stops
working at once, and Stremio needs the new one installed to keep syncing. Other
profiles' URLs are unchanged.

**The admin's account should be someone else's.** The admin hands the role on
from Settings → Invites & accounts → **Make admin**; there is one admin at a time.

Each of these is recorded in the account's Settings → Account → Recent activity.

### "Too many requests"

Each signed-in browser (and each paired TV or access token) gets 600
requests/minute of its own; anything not yet signed in shares 300/minute per IP.
The app says "Slow down — too many requests…" when it hits either. Behind a
reverse proxy of your own without `TRUST_PROXY` set correctly, every client
looks like the proxy, so the per-IP budget is shared by the whole household, and
so is the lockout after five wrong passwords — that's the usual cause of either
appearing out of nowhere. The `web` container is trusted without setting
anything; if you set `TRUST_PROXY` yourself, keep `web` (or its network) in it.

## Installing as an app, offline and push

Almost always one cause: **the page isn't a secure context**. Browsers only hand
out service workers, `Notification` and `PushManager` to `https://` origins and
to `localhost`/`127.0.0.1`. A LAN IP is neither, so on the
`http://192.168.x.x:7002` address the README quickstart hands out, the whole PWA
layer is switched off — not just notifications. Open the console: Fetch logs
a warning naming this when service-worker registration fails.

What that looks like:

- **No install prompt, and Fetch's own Install button never appears** —
  Chrome fires `beforeinstallprompt` only on an installable (secure) origin, and
  the button is bound to that event.
- **Nothing works offline, and posters aren't cached** — there is no service
  worker, so there is no cache. The offline banner says as much on these
  addresses rather than promising saved data.
- **Push reports as unsupported** — see the entry under
  [Notifications](#notifications).
- **iOS is the confusing exception** — Safari's **Add to Home Screen** honours
  `display: standalone` over plain http, so you get a full-screen icon with no
  offline and no push behind it. The install worked; the capabilities it implies
  never arrived.

The fix is an `https://` address: put Fetch behind a reverse proxy with a
certificate — see [Reverse proxy
setup](../README.md#reverse-proxy-setup) — and install from there. Testing
on the machine running Docker, `http://localhost:7002` is exempt and everything
works, which is why this only shows up once you open it on a phone.

If HTTPS isn't worth it for your setup, nothing else in Fetch is affected:
the LAN URL is fully functional, and **Settings → Notifications** channels
deliver episode alerts over plain http.

## Posters and metadata are missing

Fetch needs a TMDB API key for essentially all metadata. Without one, search
returns `500` with "TMDB integration is not configured".

Set `TMDB_API_KEY` in `.env`, or save a key in **Settings → TMDB Metadata**
(the setup wizard also asks). A saved key takes precedence over `TMDB_API_KEY`,
and is validated against TMDB first, so a typo can't overwrite a working one.
When the environment key is the one in use, the Settings section is left out;
change the key in `.env` and restart.

- **Some titles have no poster** — TMDB has no image for them. Adding an RPDB
  key gives rating-badge posters instead.
- **Metadata is stale** — `POST /metadata/refresh-all` re-fetches in batches. It
  is rate-limit friendly by design and caps at 500 titles per call.
- **A title you can find on themoviedb.org doesn't come up in search** — first
  try pasting its IMDb id (`tt0110912`) or its themoviedb.org link into the
  search box; both resolve straight to that title. If that comes back empty
  too, the title is one TMDB has no IMDb id for. Fetch keys everything —
  lists, ratings, watch history, the Stremio add-on — by IMDb id, so a title
  without one is a title it cannot store, and search leaves it out rather than
  offering something that can't be added. TMDB takes corrections: adding the
  IMDb id on the title's *Edit → External IDs* page makes it findable here
  within a few hours, or immediately after a restart.
- **Posters don't load offline** — on an `https://` (or `localhost`) address the
  service worker caches them as they're first fetched, so a title you've never
  opened online won't be there. On a plain `http://LAN-IP` address none of them
  are cached at all — see [Installing as an app, offline and
  push](#installing-as-an-app-offline-and-push).

## Watch history isn't appearing

Fetch doesn't play anything, so history has to come from somewhere else.
Check which source you expect:

### Plex / Jellyfin webhooks

1. `WEBHOOK_SECRET` must be set (the API warns at startup if it isn't).
2. The webhook URL must be reachable from the media server — the LAN IP, not
   `localhost`.
3. Plex can't send custom headers, so its secret goes in a query parameter.
   Jellyfin can use a header. See
   [webhook secret placement](../README.md#webhook-secret-placement).
4. If you set `WEBHOOK_ALLOWED_IPS`, `TRUST_PROXY` has to be right or every
   request appears to come from the proxy.

Query-parameter secrets are redacted from the logs, so you won't see the token
echoed back when debugging — that's deliberate, not a truncated log line.

### A show won't leave Continue Watching

Drop it: `POST /show/:imdbId/drop`, or the control in the detail panel. This
hides it without deleting history, and `DELETE` on the same path undoes it.

## The Stremio add-on

- **Manifest won't install** — `ADDON_PUBLIC_BASE` has to be the address the
  *client* can reach, not the internal one. An Apple TV cannot resolve
  `http://addon:7001`.
- **Catalogs are empty** — they're per-profile. Check you installed the URL for
  the profile whose data you expect; each profile has its own secret path.
- **"Configure" goes nowhere** — that link is built from
  `FETCH_WEB_PUBLIC`.
- **Add-on can't reach the API** — that one *is* internal:
  `FETCH_API_BASE=http://api:7000`. Only change it if you renamed the
  service.
- **Every catalog is empty and the add-on logs `401`s or `403`s from the API** — its
  `FETCH_ADDON_KEY` was derived from a different `API_TOKEN` (a `401`), or the
  add-on and API images are on different versions (a `403`: keep them on one
  `FETCH_IMAGE_TAG`). Run `docker compose exec api fetch addon-key` again.

## Trakt

- **OAuth fails** — the redirect URI registered on trakt.tv has to match exactly
  what Fetch builds from `FETCH_API_PUBLIC`. A trailing slash counts as
  a mismatch.
- **"Trakt credentials not configured"** — only `TRAKT_CLIENT_ID` is needed.
  Trakt deprecated the Client Secret for sign-in, so `TRAKT_CLIENT_SECRET` is no
  longer read and can be removed from `.env`.
- **Trakt stopped syncing with `invalid_grant` / `session not found` in the
  logs** — Trakt no longer accepts refresh tokens issued before its sign-in
  moved to `auth.trakt.tv`. Reconnect once from **Settings → Trakt**.
- **The callback 400s** — the `state` value expired or didn't match. Start the
  flow again; it's bound to the browser session that began it.
- **History isn't syncing** — `TRAKT_POLL_INTERVAL_SEC=0` disables the scheduled
  poll. `POST /trakt/poll` runs it once, on demand.
- **A title removed on Trakt is still on the watchlist here** — removals come
  in on the scheduled poll, so allow one `TRAKT_POLL_INTERVAL_SEC`. If it never
  goes, check that `TRAKT_WATCHLIST_MIRROR_DELETES` isn't set to `false` in
  `.env`, which makes Trakt add-only. A Trakt watchlist that has gone entirely
  empty is deliberately not mirrored.
- **A sync failed and you didn't notice** — **Settings → Sync Status**
  surfaces failing scheduled jobs, which otherwise only appear in the logs.

## Import and export

- **413 with `code: "body_too_large"`** — the request body outgrew
  `MAX_BODY_SIZE_MB` (default 32, allowed range 1–1024). A large backup restore
  is the usual cause. Raise it and restart the API.
- **413 with `code: "too_many_rows"`** — a different limit, counted in rows
  rather than bytes, so raising `MAX_BODY_SIZE_MB` won't help. Letterboxd
  formats cap at 10,000 rows because each unique title costs a TMDB search; the
  id-carrying formats (`imdb-ratings`, `simkl`, native JSON) cap at 200,000 per
  collection. Split the file.
- **Live TV guides, custom posters or a Home folder's addon are missing after an
  import** — an exported file leaves out addresses, since they can hold a login
  or a key. Set the guide and poster links again, and install the addon; a Home
  folder finds it by itself. A database backup (`backup.sh`) keeps everything.
- **Letterboxd rows are skipped** — those exports carry no IMDb ids, so titles
  are resolved against TMDB by name and year. Ambiguous or obscure titles won't
  match. Rows that do match are still imported; the response summary counts both.
- **"Unrecognized IMDb ratings export header"** — the file has to be IMDb's own
  export, which has a `Const` column. A spreadsheet re-save can drop it.

## Notifications

- **Nothing arrives over push** — push needs VAPID keys and https (or
  localhost); browsers refuse service-worker push over plain http on a LAN IP.
  This is a browser rule, not something Fetch can work around, and it takes
  installing and offline down with it — see [Installing as an app, offline and
  push](#installing-as-an-app-offline-and-push) for the full picture. On a plain
  `http://192.168.x.x` deployment, add a notification channel instead
  (**Settings → Notifications**): ntfy, Gotify, a Discord webhook, or any URL
  that takes a JSON POST.
- **A channel is rejected on save** — its URL has to be http(s), and must not
  point at the cloud-metadata/link-local range, by name or by DNS result. A LAN
  or loopback address is fine: that check is about `169.254.169.254`, not about
  your own network. An ntfy URL also has to include the topic
  (`https://ntfy.sh/my-topic`, not `https://ntfy.sh`), and Gotify needs an
  application token.
- **A channel saves but nothing arrives** — use **Send a test notification** on
  the channel; it POSTs for real. It answers with one of five verdicts rather
  than a status code:
  - *reached it, but it did not accept the request* — usually a token the other
    server rejected or, on ntfy, a topic typo.
  - *could not reach that address* — usually an address that is reachable from
    your desk but not from inside the `api` container.
  - *not an address Fetch will send to* — the URL, or what its hostname
    resolves to, is in the blocked cloud-metadata/link-local range.
  - *the stored token could not be decrypted* — `API_TOKEN` changed after the
    channel was saved; re-enter the token here.
  - *the test could not be completed* — something failed before the send; the
    log says what.

  The status code and the socket error are in `docker compose logs api`. They
  stay server-side because a channel may point anywhere on your LAN, and
  echoing them back would make the test button a port scanner for anyone
  holding the API token.
- **Notifications have no link to tap** — set `FETCH_WEB_PUBLIC` to the
  externally reachable URL of the web UI. Without it the API doesn't know its
  own address, so it sends the notification without a link rather than a broken
  one.
- **A failing channel** is recorded like any other background job failure and
  shows up under **Settings → Sync Status**.
- **Subscribing returns 400** — the endpoint must be a real push service over
  https, and it's checked by DNS as well as by name. That check exists so a
  stolen API token can't point the notification job at an internal address.
- **Nothing on iOS** — the site has to be added to the home screen first. Safari
  doesn't deliver push to a tab: in one, the notification APIs aren't merely
  refused, they're absent, which is why **Settings → Notifications** used to
  call it unsupported. Tap **Share** → **Add to Home Screen**, open Fetch
  from the icon, and enable notifications from there. Needs iOS 16.4 or later;
  on anything older, use a notification channel instead.
- **The Enable button does nothing** — permission has already been denied for
  this site, and a browser answers a second request instantly without showing a
  prompt. Settings says so and stops offering the button; to undo it, allow
  notifications in the browser's own site settings (behind the padlock or ⓘ in
  the address bar; on Android Chrome, **⋮ → Settings → Site settings**) and
  reload.
- **Set `NOTIFICATION_CHECK_INTERVAL_SEC=0`** and the episode check is disabled
  entirely; the API logs this at startup.

## Scheduled job intervals

If an interval variable (`TRAKT_POLL_INTERVAL_SEC`, `SIMKL_POLL_INTERVAL_SEC`,
`MDBLIST_POLL_INTERVAL_SEC`, `MEDIA_SERVER_SYNC_INTERVAL_SEC`,
`AI_REFRESH_INTERVAL_SEC`, `NOTIFICATION_CHECK_INTERVAL_SEC`) is out of range
the API refuses to start and says so — timer delays are a 32-bit value
underneath, and a too-large one fires immediately instead of waiting, hammering
the job in a loop. A value that isn't a number (`5min`, say) is a startup error
naming the variable, where it used to disable that job silently while the log
claimed it had been "set to 0". Blank counts as unset, so the default applies;
`0` is still the way to turn a job off.

## AI recommendations

Optional. Without a provider configured, recommendations fall back to TMDB's
own similar-titles data.

- **Test fails without saying why** — that's on purpose. The endpoint may point
  at your LAN, so it answers with a verdict and not with the status code, the
  socket error or the provider's response body, any of which would let anyone
  holding the API token map your network one test at a time. The verdicts are
  the same five the notification-channel test uses (above): *could not reach
  that address*, *reached it, but it did not accept the request* — which also
  covers a 200 that isn't a usable completions response, so a service that
  isn't an LLM reads the same as one that refused — plus the blocked-address,
  invalid-config and could-not-complete cases. The detail is in
  `docker compose logs api`, and in the provider's own logs.
- **"url resolves to an address that is not an allowed outbound target"** — the
  hostname resolves somewhere blocked (cloud metadata, link-local). A LAN LLM on
  a normal private address is fine.
- **Recommendations are truncated or empty** — `max_tokens` was too low. Values
  under 2048 are clamped up automatically, since below that the model reliably
  truncates its JSON mid-response.
- **Results feel stale** — they're cached and refreshed daily.
  `POST /recommendations/ai/refresh` drops the cache.

## Database and migrations

### A migration failed

```bash
docker compose logs migrate
```

Restore from a backup and retry, rather than editing the schema by hand:

```bash
./scripts/restore.sh backups/fetch-<timestamp>.sql.gz
```

Take a backup before every update — `./scripts/backup.sh`. See
[Updating safely](../README.md#updating-safely--if-a-migration-fails).
What to check before, during and after a restore lives in
[backup-restore.md](backup-restore.md).

### Images are on mismatched versions

Keep all four (`api`, `addon`, `web`, `migrate`) on one `FETCH_IMAGE_TAG`.
The `migrate` image applies the schema the `api` image expects; mixing them is
how you get a running API against a schema it doesn't understand.

Unset, the tag means `latest`, which follows the most recent build of `main` —
`docker compose pull` can move you onto an untested build with nothing to fall
back to. Pin it:

```
FETCH_IMAGE_TAG=v0.1.0
```

Rolling back is the same two commands with the previous tag.

Rolling the images back does not roll the database back. An API started on a
database that a newer image has already migrated refuses to start, with the
names of the migrations it doesn't know in its log: put `FETCH_IMAGE_TAG` back
to the newer version, or restore the backup taken before the upgrade. If you
know the newer migrations are harmless to the older code,
`FETCH_ALLOW_SCHEMA_MISMATCH=true` starts it anyway. Migrations the image has
and the database doesn't are only a warning, since the `migrate` service may
still be applying them.

### The TV says to update the app, or to update the server

The TV and the server check each other's version when the TV syncs
([compatibility.md](compatibility.md)):

- **"Update Fetch on this TV"** — the server is newer than the TV app supports.
  Update the app on the TV (its "Check for updates" setting). The TVs page
  on the website flags the TVs that need it.
- **"Update your Fetch server"** — the TV app needs routes this server doesn't
  have yet. Pull the newer images (`docker compose pull && docker compose up -d`).

### Resetting everything

Destroys all data:

```bash
docker compose down -v
docker compose up -d
```

## Still stuck

Useful things to gather first:

```bash
docker compose ps
docker compose logs --tail=100 api
curl -sS -H "Authorization: Bearer $API_TOKEN" http://localhost:7000/health
pnpm smoke
```

Also worth a look: **Settings → Sync Status**, which surfaces scheduled jobs
that are currently failing. If you've set `SENTRY_DSN`, unhandled errors are
there too — it's off by default, and no error data leaves your server without it.

When opening an issue, include the logs above, your Fetch version
(`FETCH_IMAGE_TAG`), and a redacted `.env` — please strip `API_TOKEN`,
`POSTGRES_PASSWORD`, `WEBHOOK_SECRET`, and every API key before posting.
