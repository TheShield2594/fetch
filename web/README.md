# Fetch website

The Fetch account server: the self-hosted server and web app that keep your
watchlist, watch history and settings (with profiles, addons, lists and Home
rows) for the [Android TV app](../README.md) and the desktop app, and a place
to find what to watch next: Discover, Search, the Calendar of upcoming
episodes and Stats are part of the website, not extras (a decision recorded in
[docs/FETCH_PRODUCT_AUDIT.md](../docs/FETCH_PRODUCT_AUDIT.md), #535). AI
recommendations, left over from its start as a standalone tracker, are off by
default: turn them on by saving a provider in Settings › AI recommendations
(search Settings for "AI"). The same provider can also arrange a profile's Home rows from a
request in plain words (proposing new smart-list rows when none fits), suggest
the TV's display settings the same way, and find cover artwork for Home folders;
all only suggest, and nothing is made or saved until you confirm it. A separate
image-generation provider, saved in the same place, can make original covers
for Home folders, and any folder can take an uploaded cover; both are kept on
your server.

This was a separate project called Cataloggy until it moved into the Fetch
repository. Its environment variables (`FETCH_*`), addon ID, catalog IDs,
Postgres database name and browser storage keys have all been renamed to
match, so a `.env` written for Cataloggy needs its `CATALOGGY_*` variables
renamed to `FETCH_*`. See
[docs/ECOSYSTEM.md](../docs/ECOSYSTEM.md) for how the website and the TV app
fit together.

Self-host it on your home server, open it on your phone or computer, and keep track of your shows and movies the way you actually want to. On the TV, a Stremio add-on puts your catalogs in front of the remote.

## Why you might like it

- **One shelf for everything** — shows and films in one grid, with whatever you're part-way through at the top
- **Something to watch next** — trending, recommendations and upcoming episodes have their own pages, a tab away from your shelf
- **Works with the tools you already use** — pairs with Stremio, Plex, Jellyfin, Emby, Trakt, and Stremio/Omni add-ons
- **No account you can't walk away from** — watch history comes straight from Fetch's own apps, Plex, Jellyfin or Emby, and every third-party service is optional and replaceable
- **Yours, not the cloud's** — runs on your own hardware, your data stays on your network
- **Phone friendly** — installs as an app on your phone (PWA; needs an HTTPS address, see [Install as a PWA](#install-as-a-pwa))
- **Works with your TV** — a Stremio add-on puts your catalogs on Apple TV (via Omni) and Android TV

## Getting Started

The fastest way to try Fetch is with Docker Compose — see [Docker Compose install](#docker-compose-install-recommended) below. If you'd rather poke around the code first, jump to [Local development without Docker](#local-development-without-docker).

---

## For the technically curious

The rest of this README covers setup, configuration, and the moving parts under the hood. Two companion docs go deeper:

- **[Troubleshooting](docs/troubleshooting.md)** — what the startup errors mean, why the page loads on the server but not your phone, and why watch history isn't showing up.
- **[API reference](docs/api.md)** — every endpoint, for scripting against Fetch or building your own client.

Fetch is a Node.js monorepo set up with `pnpm` workspaces.

### Structure

```text
web/
  apps/
    api/        # Fastify API + Prisma
    addon/      # Stremio/Omni addon service
    web/        # React + Vite PWA frontend
  packages/
    shared/     # shared types/utilities
    migrate/    # Prisma CLI only, for the migration image
  docker-compose.yml
  README.md
```

### Requirements

- Node.js 22.19+ (the Docker images and CI run Node 26)
- pnpm 11+ (`corepack enable` picks up the pinned version automatically)
- Docker + Docker Compose

## Docker Compose install (recommended)

1. Copy `.env.example` to `.env` next to `docker-compose.yml` and fill in real values:

   ```bash
   cp .env.example .env
   ```

   - **Required:** `API_TOKEN` and `POSTGRES_PASSWORD` — `docker compose up` will refuse to start without them. Generate a token with `openssl rand -hex 32`; the API refuses to start in production with one shorter than 32 characters, since signing keys are derived from it. **Recommended:** `FETCH_SECRET_KEY`, generated the same way, so stored credentials are encrypted under a key of their own rather than `API_TOKEN`. Changing either later has a cost — see [Secrets at rest](#secrets-at-rest).
   - **Required, after the first start:** `FETCH_ADDON_KEY`, the add-on service's own credential, derived from `API_TOKEN` — see step 2.
   - **Recommended:** `FETCH_PUBLIC_URL` — the address you open the website at: `http://LAN-IP:7002` on a plain LAN install, or `https://fetch.example.com` behind a [reverse proxy](#reverse-proxy-setup). Every other public URL (the API's, the add-on's, the allowed origins, the Trakt redirect) is derived from it, and each service logs what it derived when it starts. The website itself works without it — the `web` container answers `/api` and `/addon` on its own address and passes them to the API and add-on, so the page needs no other origin — but invite links, QR codes, Stremio's "Configure" link, notification links and the Trakt redirect are built from it. Nothing defaults to an example address any more; a service warns at startup if any URL still names `192.168.1.25`, the example address these docs use.
   - **Optional integrations:** `TMDB_API_KEY`, `TRAKT_CLIENT_ID` (in `api` service). Trakt needs only the app's Client ID: sign-in uses PKCE, so there is no Client Secret to set. `TMDB_API_KEY` can also be set from the app instead: the setup wizard asks for it, and **Settings → TMDB Metadata** changes it later. A key saved there takes precedence over this variable. When the variable is the key in use (none is saved in Settings), that Settings section is left out, since there is nothing to enter.
   - **Optional:** `SENTRY_DSN` — reports unhandled errors from the `api`, `addon`, and `web` services to a Sentry project (or compatible service). Leave unset to disable; no error data leaves your server by default.
   - **Optional:** `CSP_CONNECT_SRC_EXTRA` (in `web` service) — comma-separated extra origins the browser may connect to, on top of `VITE_API_BASE`, `VITE_ADDON_BASE` and `SENTRY_DSN`, which the web server's `Content-Security-Policy` already allows. Only needed if some browsers reach the API at a different address than `VITE_API_BASE` — e.g. one set per-browser under Settings → "API base URL", or a domain used alongside the LAN IP.

   **How the public URLs are derived from `FETCH_PUBLIC_URL`:**

   | `FETCH_PUBLIC_URL` | API | Add-on | Allowed origins |
   | --- | --- | --- | --- |
   | `http://LAN-IP:7002` (on port 7002) | `http://LAN-IP:7000` | `http://LAN-IP:7001` | the website, plus `localhost:7002` / `127.0.0.1:7002` |
   | anything else, e.g. `https://fetch.example.com` | `https://fetch.example.com/api` | `https://fetch.example.com/addon` | the website |

   Each variable below still overrides its own value; the rest stay derived. An overridden `FETCH_API_PUBLIC` or `ADDON_PUBLIC_BASE` is also what the web page uses, so the two sides can't disagree. Upgrading with the old variables already in `.env` changes nothing: explicit values win.

   **Internal vs. public URLs:** the `api` and `addon` services distinguish between the URL used for service-to-service traffic inside the Docker network and the URL your browser/Apple TV/Omni actually reach:

   - `FETCH_API_BASE` (addon service) — internal URL the addon uses to call the API (e.g. `http://api:7000`). Only needs to change if you rename the `api` service or run it elsewhere.
   - `FETCH_API_PUBLIC` (api service) — externally reachable URL for the API, used to build the Trakt OAuth redirect URI. Set this to the LAN IP or domain you actually use to reach the API.
   - `ADDON_PUBLIC_BASE` (addon service) — externally reachable URL for the addon, used when generating manifest/catalog URLs for clients like Apple TV.
   - `FETCH_WEB_PUBLIC` (api and addon services) — externally reachable URL for the web UI, used to build the "Configure" link Stremio shows on the addon's manifest (it redirects to the Settings page), and the link a notification channel gives you to tap.
   - `VITE_API_BASE` / `VITE_ADDON_BASE` (web service) — the API and addon URLs the browser uses. They follow `FETCH_API_PUBLIC` / `ADDON_PUBLIC_BASE`; set them only to make them differ. With nothing configured at all, the page uses `/api` and `/addon` on the address it was opened at, in every layout: behind a reverse proxy those are the proxy's routes, and on the plain LAN layout (`http://LAN-IP:7002`) the `web` container answers them itself and passes them to the `api` and `addon` services (`FETCH_API_UPSTREAM` and `FETCH_ADDON_UPSTREAM`, `http://api:7000` and `http://addon:7001` by default). That is same-origin, so the page's Content-Security-Policy needs nothing beyond `'self'`.

2. Start everything:

   ```bash
   docker compose up -d
   ```

   Then give the add-on its key. The add-on service doesn't get `API_TOKEN` (see [The add-on's key](#the-add-ons-key)), so it won't start until `FETCH_ADDON_KEY` is set; ask the API for it, put it in `.env`, and start the add-on:

   ```bash
   docker compose exec api fetch addon-key   # prints fak1_…
   # in .env:  FETCH_ADDON_KEY=fak1_…
   docker compose up -d addon
   ```

   **Pinning the version you run.** All four app images (`api`, `addon`, `web`, `migrate`) take their tag from `FETCH_IMAGE_TAG` in your `.env`. Unset, it means `latest`, which always follows the most recent build from `main`: `docker compose pull` can move you onto an untested build, and there's no earlier version to fall back to. Once the stack works, pin it — every build is also published as `sha-<short-sha>`, and tagged releases as `vX.Y.Z`:

   ```bash
   # in .env, next to docker-compose.yml
   FETCH_IMAGE_TAG=v0.1.0
   ```

   ```bash
   docker compose pull && docker compose up -d
   ```

   Rolling back is the same two commands with the previous tag. Released versions are listed under
   [Releases](https://github.com/TheShield2594/fetch/releases), each with its changelog section;
   `sha-` tags for individual builds are in the
   [package listing](https://github.com/TheShield2594?tab=packages&repo_name=fetch).
   Keep all four images on one tag — the `migrate` image applies the schema the `api` image expects — which is why it's a single setting. The Postgres image and the Node base image the app images are built from are pinned by digest in the repo, so a rebuild uses the exact image the stack was tested against; Dependabot proposes those bumps weekly.

   **ARM (Raspberry Pi 4/5, ARM NAS boxes).** Every image is published for `linux/amd64` and `linux/arm64`; Docker picks the right one, so the same compose file works on both. 32-bit ARM (`armv7`, older Pis on a 32-bit OS) isn't built: run a 64-bit OS.

   **Checking an image.** A tag only moves to `latest` or `vX.Y.Z` after a Trivy scan finds no fixable critical vulnerability in it. Each image is signed with [cosign](https://docs.sigstore.dev/) by the GitHub Actions run that built it, and carries an SBOM and a SLSA provenance attestation:

   ```sh
   cosign verify ghcr.io/theshield2594/fetch-api:latest \
     --certificate-identity-regexp '^https://github.com/TheShield2594/fetch/' \
     --certificate-oidc-issuer https://token.actions.githubusercontent.com
   docker buildx imagetools inspect ghcr.io/theshield2594/fetch-api:latest --format '{{ json .SBOM }}'
   ```

3. Run the smoke checks:

   ```bash
   pnpm smoke
   ```

   This validates the API health endpoints, picks the first profile without a PIN from `/profiles` (sent as `x-profile-id` on the profile-scoped checks), fetches the add-on's manifest at that profile's signed URL from `/addon/config` and verifies a catalog response contains a `metas` array, and checks `/trakt/status` (and, when `TRAKT_CLIENT_ID` is set, that the API reports Trakt as configured).

   The authenticated checks need the same `API_TOKEN` the stack is running with, so the script reads `.env` from `web/` — the file Compose already uses — rather than expecting you to export it. Anything set in your shell takes precedence, which is how you point it at another host: `API_BASE=http://nas.lan:7000 ADDON_BASE=http://nas.lan:7001 pnpm smoke`.

4. Create your account: open the web app (`http://LAN-IP:7002`, or your domain), paste `API_TOKEN` and choose a username and password. That first account is the admin, and everything already in Fetch becomes yours. From then on you sign in with the username and password; the API token stays in `.env`. To add someone else, see [Accounts and invites](#accounts-and-invites).

## Local development without Docker

1. Install dependencies from `web/` (every `pnpm` command in this README runs there):

   ```bash
   pnpm install
   ```

2. Start local dev services:

   ```bash
   pnpm dev
   ```

## Services

- API: http://localhost:7000/health
- Addon: http://localhost:7001/manifest.json
- Web: http://localhost:7002
- Postgres: `localhost:5432` (user `postgres` by default, db `fetch`, password from `POSTGRES_PASSWORD` in your `.env`)

## Health checks and metrics

The API answers two probes, neither of which needs the API token — probes carry
no credentials:

- **`/health`** — liveness. Answers from the process alone and depends on
  nothing, so it keeps returning 200 during a database outage. Restarting the
  container is the wrong response to Postgres being down, and this is the probe
  that says so.
- **`/health/ready`** — readiness. Runs a `SELECT 1` with a two-second deadline
  and answers `503` if the database does not come back, which also catches a
  connection pool that has been drained by a stuck query. This is what the
  `api` container's Docker healthcheck uses, so an API that cannot reach its
  database is marked unhealthy rather than kept in the rotation, and it is what
  a reverse proxy should drain on. The failing body says only that the database
  did not answer; the error itself goes to the logs and to `/metrics`.

`GET /metrics` (this one **does** need the API token) reports, as JSON:

```bash
curl -H "Authorization: Bearer $API_TOKEN" http://localhost:7000/metrics
```

- `uptimeSeconds` and `memory` — the counters below are per-process and reset
  when the container restarts, so they only mean something read next to these.
- `requests` — total, a breakdown by status class, and per-route counts with
  total/max/average duration and how many answered 5xx. Routes are counted by
  their template (`GET /meta/:type/:id`), not by URL.
- `upstream` — the same counts and timings per outbound host (TMDB, Trakt,
  Simkl, MDBList, your AI provider, your notification channels),
  which is what makes "which integration is slow or failing today" answerable.
  Hostnames only — several of these APIs take their key in the query string.
- `database` — the same probe `/health/ready` runs, with its error when it fails.
- `jobs` — the last run of every scheduled background job: status, error,
  duration, and whether it overran its own interval. These are the rows behind
  **Settings → Sync Status**, and they are read from the database, so they come
  back `null` (with `jobsError` set) when it is down while the counters still
  answer.


## Use on Your Local Network (Phone + Apple TV)

### Find your LAN IP (brief)

Your LAN IP is your computer's local network address (usually like `192.168.x.x` or `10.0.x.x`).

- **macOS:** System Settings → Network → select active connection → look for **IP Address**
- **Windows:** Command Prompt → `ipconfig` → look for **IPv4 Address**
- **Linux:** Terminal → `hostname -I`

### Open Fetch on your phone

On your phone (connected to the same Wi-Fi), open:

```text
http://LAN-IP:7002
```

Example:

```text
http://192.168.1.25:7002
```

### Install as a PWA

> **Needs HTTPS.** Browsers only give a site the app-like abilities — installing,
> the offline cache, push notifications — over `https://` or on `localhost`. A
> plain `http://192.168.x.x:7002` address is neither, so on the LAN URL above:
> Chrome shows no install prompt and Fetch's own Install button stays
> hidden, nothing is cached for offline use, and push notifications report as
> unsupported. iOS Safari is a partial exception — **Add to Home Screen** still
> gives you a full-screen icon, but with no offline and no push behind it.
>
> Everything else works fine over the LAN URL; it's only these that need a
> secure origin. To get them, put Fetch behind a proxy with a certificate —
> see [Reverse proxy setup](#reverse-proxy-setup) — and install from
> the `https://` address instead. If you'd rather not, **Settings →
> Notifications** has channels (ntfy, Gotify, Discord, Apprise, or any webhook) that
> deliver the same alerts over plain http.

Once you're on an `https://` address:

- **iOS Safari:** **Share** → **Add to Home Screen**
- **Android Chrome:** **⋮ menu** → **Add to Home screen** (Chrome may also show an automatic "Install app" banner)

### Install Omni add-on on Apple TV

Use this add-on URL in Omni:

```text
http://LAN-IP:7001/manifest.json
```

> **Important:** Apple TV cannot use `localhost` URLs. The add-on URL must be reachable on your LAN from Apple TV.

### Install the add-on on Android / Android TV

Fetch's add-on service speaks the standard Stremio add-on protocol, so it works with the [Stremio app](https://www.stremio.com/downloads) on both Android phones/tablets and Android TV:

1. Install **Stremio** from the Play Store (or sideload the APK on Android TV devices without Play Store access).
2. Open Stremio → **Add-ons** → search icon / **"Community Add-ons"** → paste the add-on URL:

   ```text
   http://LAN-IP:7001/manifest.json
   ```

3. Confirm installation. Fetch's catalogs and metadata now appear inside Stremio's **Board**/**Discover** views.

> **Important:** Android TV cannot use `localhost` URLs either — use your LAN IP (or your public domain, if set up as in [Reverse proxy setup](#reverse-proxy-setup)) so the URL is reachable from the TV.

The Stremio app is the way to use Fetch on a TV. The web app is built for touch and pointer input: it has no D-pad/arrow-key focus navigation and no 10-foot layout, so while it will load in an Android TV browser, driving it with a remote is painful. Apple TV has no web browser at all, so Omni plus the add-on is the only route there.

### Signing in a TV: a code, no address

On the TV (setup wizard, or **Settings → Account → Fetch website**) Fetch shows a code and a QR code straight away. Open your Fetch website on any phone or computer, go to **TV** (in the sidebar, or under More on a phone) and type the code and your password, or scan the QR code with your phone and type the password there. The TV signs in on its own a few seconds later. It doesn't matter where the website runs (your LAN, a VPS, behind a domain): nobody types its address on the TV.

That works through the **pairing hub at `watchfetch.tv`**, the way a TV signs in to a hosted service:

1. The TV asks the hub for a code. It makes up a secret and sends the hub only its hash. It shows the code with four characters of its own at the end, which the hub never sees.
2. Your website, when you confirm the code, tells the hub where its API is (the address your browser used to reach it) and stores an already-confirmed pairing for that hash, with a hash of the last four characters.
3. The hub passes the address to the TV, which shows it and asks before going on. The TV then collects its own sign-in from your website with the secret and the four characters. The hub never has either, so it couldn't sign itself in instead of the TV.

A TV or desktop app from before the four characters shows eight. The website asks you to say so before it lets it in; update the app to have the check.

The QR code opens `watchfetch.tv/link`, which asks once for your website's address (remembered in that browser) and opens your website's confirm page with the code filled in.

| Setting (api) | What it does |
| --- | --- |
| `FETCH_PAIRING_HUB_URL` | The hub this website claims codes through. Default `https://watchfetch.tv/api`; `off` turns it off, leaving the LAN list and typed addresses below. |
| `FETCH_PAIRING_HUB_SERVE` | `true` only on the install that *is* the hub. It serves `/hub/pair/*` and keeps codes in memory, deleting each within about twelve minutes (a ten-minute code, a minute's grace after a late confirm, a sweep each minute). |
| `FETCH_PAIRING_HUB_LINK_BASE` | On the hub: the website address its QR codes open (`<base>/link`). Defaults to `FETCH_WEB_PUBLIC`. |

When your website confirms a hub code, it hands the TV the API address the confirming browser used. If that was `localhost`, it uses `FETCH_API_PUBLIC` instead, so confirm from a phone or another computer, or set `FETCH_API_PUBLIC`.

### Finding the server from the TV

If the hub can't be reached, or you'd rather not use it (**Enter the address instead** on the TV), the TV falls back to the older ways. The Fetch TV app's setup wizard (and **Settings → Account → Fetch website**) lists Fetch servers it finds on your network, so pairing the TV is a matter of picking one and confirming the code. The `mdns` service in `docker-compose.yml` is what makes it findable: it announces `_fetch._tcp` over multicast DNS with `FETCH_API_PUBLIC` and `FETCH_WEB_PUBLIC` in the TXT record, and answers on the host's LAN address. The TV pairs against `FETCH_API_PUBLIC` when that answers and falls back to the host's LAN address and the api port when it doesn't.

Away from home, or wherever multicast doesn't reach, type **the address you open the website at** on the TV or desktop app, such as `fetch.example.com` or `192.168.1.25:7002`. You don't need the API's address or port. The `web` container writes `fetch-server.json` at start with the API base from `VITE_API_BASE`, and the apps read it, then try `<website>/api` and the same host on port 7000 if that address doesn't answer from where they are. On the TV, the address step also has a QR code, so you can type the address on your phone. The phone then opens the website's confirm page with the TV's code already filled in.

- **It runs on the host network.** Multicast doesn't cross Docker's default bridge network, so only this small service (no database, no secrets) uses `network_mode: host`; the api stays on the bridge. Docker Desktop on macOS and Windows doesn't give containers the host network, so there the service starts but the TV won't hear it.
- **The name and port.** The TV shows `FETCH_MDNS_NAME` (default `Fetch (<host name>)`). `FETCH_MDNS_PORT` is the host port the api is published on, `7000` unless you changed the `ports:` mapping.
- **Without Docker,** set `FETCH_MDNS=true` on the API and it announces itself.
- **A host already running Avahi** usually shares UDP 5353 fine. If the `mdns` log says it couldn't listen on 5353, remove the service and let Avahi announce Fetch instead, with `/etc/avahi/services/fetch.service`:

  ```xml
  <?xml version="1.0" standalone="no"?>
  <!DOCTYPE service-group SYSTEM "avahi-service.dtd">
  <service-group>
    <name replace-wildcards="yes">Fetch (%h)</name>
    <service>
      <type>_fetch._tcp</type>
      <port>7000</port>
      <txt-record>v=1</txt-record>
      <txt-record>api=http://LAN-IP:7000</txt-record>
      <txt-record>web=http://LAN-IP:7002</txt-record>
    </service>
  </service-group>
  ```

- **When the TV can't see it** (the TV on another subnet or VLAN, or a router that filters multicast), choose **Enter the address** on the TV and type the API's address, `http://LAN-IP:7000` — or your domain, if you set up one address for everything as in [Reverse proxy setup](#reverse-proxy-setup).

### Watch state and lists on the Fetch TV app

Once the TV is paired, the website is one of its tracking sources, next to Trakt, Simkl and MDBList:

- **From the TV, always.** Plays, pauses and stops are scrobbled to the website, and marking something watched or unwatched on the TV does the same here, so the website shows what the TV played within a minute. Resume points keep the exact second the TV stopped at.
- **To the TV, when chosen.** On the TV, **Settings → Tracking → Watch Progress** and **Library Source** each offer **Fetch website**. With watch progress set to it, Continue Watching, Next Up and watched badges come from the website's resume points and history; with the library set to it, the TV's Library shows the profile's lists here, and lists can be made, renamed, deleted and filled from either side. The TV checks for changes every minute while it shows them.
- **Titles without an IMDb id travel too.** A title is keyed by its IMDb id when it has one, so nothing already on the website changes; anime and TMDB-only titles go under the id the TV knows them by, `tmdb:603`, `kitsu:1376`, `mal:1`, `anilist:1`, `anidb:1` (or `tvdb:`, `trakt:`, `simkl:`). The website fetches a `tmdb:` title's details from TMDB as usual; for an anime id it keeps the name and poster the TV sent. Only a title with none of these ids stays on the TV. Trakt, Simkl and MDBList are sent whichever of those ids they understand, so an anime title known only by Kitsu reaches Simkl but not Trakt.

A list also becomes a Home row on any Stremio-compatible app, the Fetch TV app included, by installing the add-on from **Settings → Stremio Addon** as above; on the Fetch TV app paste it under **Addons**. A paired TV doesn't need to: its collections can use website lists as rows directly.

### Profiles and the add-on URL

Stremio and Omni have no way to say *who* is watching — the installed URL is the only thing that distinguishes one installation from another. Fetch therefore binds a profile to the URL itself:

```text
http://LAN-IP:7001/u/PROFILE-ID/PROFILE-KEY/manifest.json
```

`PROFILE-KEY` is a 64-character key derived from `API_TOKEN`, one per profile, so knowing a profile's ID is not enough to read its lists. Behind a reverse proxy (see the Nginx section below), the `/u/…` part sits after the proxy path, not before it:

```text
https://fetch.example.com/addon/u/PROFILE-ID/PROFILE-KEY/manifest.json
```

Rather than assembling either by hand, use **Settings → Stremio Addon** — it always shows the correct, ready-to-paste URL for the profile you're currently using. To install for someone else: switch to their profile, come back, and copy the URL again. Catalogs, "Mark Watched", and scrobbles from that installation all belong to that profile.

Older URL forms keep working while your install has a single account: `/p/PROFILE-ID/manifest.json` names a profile without a key, and the prefix-less `/manifest.json` resolves to your oldest profile. Neither proves the caller may see that profile, so the add-on stops answering them as soon as a second account exists (`ADDON_REQUIRE_SIGNED_URLS=auto`, the default). Once the add-on is reachable from outside your home, set `ADDON_REQUIRE_SIGNED_URLS=true` in `.env` so it answers only the signed `/u/` URLs even with one account; `false` keeps the old forms working regardless. Whenever they are refused, each person reinstalls from **Settings → Stremio Addon**. Rotating `API_TOKEN` changes every key, so reinstall after that too. A single profile's URL that got out can be replaced on its own from the same page (**Change this profile's addon URL**), which leaves every other profile's URL alone.

### Signing in to Plex, Jellyfin and Emby

Besides webhooks, a profile can sign in to its media servers under **Settings → Media Servers**, as on the TV: **Sign in to Plex** shows a code to enter at [plex.tv/link](https://plex.tv/link) and adds every server on that Plex account the website can reach; Jellyfin and Emby take the server's address and a user name and password (the password is sent to the server once and not kept).

- **Import watch progress** (on by default, per server, as on the TV): what you watched on the server comes in as plays, dated as the server recorded them, and where you stopped comes in as resume points, which only ever move forward. A sync runs every `MEDIA_SERVER_SYNC_INTERVAL_SEC` (hourly by default) and from the server's row in Settings.
- **Out to the server:** a play recorded in Fetch is marked played on each of the profile's servers that has the title.
- **Reachability:** the website connects to the server itself. The admin account's profiles may use a server on your home network; anyone else's must be reachable at a public address (for Plex, turn on Remote Access).

### Profiles and the media-server webhooks

Each account has its own webhook link. Under **Settings → Plex, Jellyfin & Emby Webhooks**, **Make a webhook link** shows a URL for each server, with that account's key in place of `WEBHOOK_SECRET`:

```text
https://fetch.example.com/api/webhooks/plex?token=fwh_…
```

Plays sent with it land only in that account's profiles, so a friend can point their own Plex at Fetch without their watching showing up in yours. The key is shown once; making a new one stops the old one working. `WEBHOOK_ALLOWED_IPS` doesn't apply to account keys, because a friend's server isn't on your network; the key is the credential.

`WEBHOOK_SECRET` keeps working, and acts for the admin account: with it, plays go to the admin's profiles only.

Plex, Jellyfin and Emby don't send Fetch's profile header either, so within the account, a scrobble's profile is worked out from the webhook itself:

1. **A profile pinned to the URL.** Add `profile=<profile-id>` to the webhook URL you configure in Plex, Jellyfin or Emby, alongside the secret:

   ```text
   http://LAN-IP:7000/webhooks/plex?token=WEBHOOK_SECRET&profile=PROFILE-ID
   ```

   All three let you set the target URL per user, so this is the reliable option for a shared server. An unknown or malformed profile ID, or one from another account, is rejected rather than quietly redirected.

   On Jellyfin, send the secret as an `x-webhook-secret` header instead and leave only `profile` in the URL — see [Webhook secret placement](#webhook-secret-placement) below.
2. **The media-server account name.** With no `profile` parameter, the Plex account title (or the Jellyfin/Emby username) is matched against the account's profile names, ignoring case — so a Plex user named `Sam` scrobbles into the Fetch profile named `Sam` with nothing to configure.
3. **The account's oldest profile**, if neither applies. This is what single-profile installs get, and what every webhook did before profiles were taken into account.

## Where watch history comes from

Fetch records what you've watched from whichever of these you set up — none is required, and they can run side by side:

| Source | How it reaches Fetch |
| --- | --- |
| **Plex** | Webhook, as it happens |
| **Jellyfin** | Webhook, as it happens |
| **Emby** | Webhook, as it happens |
| **The web app** | Marking watched by hand, check-ins, the scrobble API |
| **Trakt** | Optional — see [Trakt is optional](#trakt-is-optional) |
| **Other trackers** | One-off imports from a Stremio account and from Letterboxd, IMDb and Simkl exports — see [Export / import your data](#export--import-your-data) |

### Simkl

Each profile can connect its own Simkl account under **Settings → Simkl**, the way the TV does: **Connect Simkl** shows a code to enter at [simkl.com/pin](https://simkl.com/pin), and the page connects as soon as you have. The server needs `SIMKL_CLIENT_ID` from an app registered at [simkl.com/settings/developer](https://simkl.com/settings/developer).

- **Into Fetch:** the Simkl library comes in on a schedule (`SIMKL_POLL_INTERVAL_SEC`, every 15 minutes by default): completed films and every watched episode, each dated as Simkl recorded it, and the plan-to-watch list onto the watchlist. The first sync reads everything; later ones ask only for what changed. **Sync now** runs it on demand. A play already in Fetch from another source on the same day isn't added twice.
- **Out to Simkl:** plays recorded in Fetch (by hand, from a webhook, from a scrobble), watchlist adds, and live scrobbles (start, pause, stop). A Simkl that is down never fails or delays any of them.
- The website's Simkl sign-in is separate from the TV's; both record into the same Fetch history.

### MDBList

Each profile can also connect its own MDBList account under **Settings → MDBList**, with the code-on-mdblist.com sign-in the TV uses. The server needs `MDBLIST_CLIENT_ID`, the OAuth client id of an app registered with MDBList.

- **Into Fetch:** watched history and the MDBList watchlist, on a schedule (`MDBLIST_POLL_INTERVAL_SEC`, every 30 minutes by default). A pass first asks MDBList whether anything changed, and stops there if not.
- **Out to MDBList:** plays recorded in Fetch, watchlist adds and live scrobbles, best-effort, as with Simkl.
- Tokens refresh on their own; one MDBList has revoked drops the connection, and Settings asks you to connect again.

### Linked lists (Trakt, MDBList and TMDB)

A custom list can be linked to one of the profile's own lists on Trakt or MDBList (**Lists → Link to Trakt, MDBList or TMDB**), either an existing one or a new one named after it. The first sync merges both; after that, adds and removes made in Fetch are sent straight out, and changes made on the service come in on the scheduled Trakt poll or MDBList sync, which also retries anything that didn't get through. Renaming the Fetch list renames the linked one.

Deleting is careful, as with `TRAKT_WATCHLIST_MIRROR_DELETES`: deleting the Fetch list only drops the link, a list deleted on the service leaves the Fetch list and everything in it alone (the link shows as broken until you unlink or relink it), and a side that has gone entirely empty since the last sync is treated as a fault rather than a reason to empty the other. Unlinking leaves both lists as they are.

A list can also take its titles from a **public TMDB list**, pasted as its `themoviedb.org/list/…` link or its number. That link is read-only: it uses the server's TMDB key (there is no TMDB sign-in), titles added or removed on TMDB are added or removed here on the next sync (on the MDBList interval, `MDBLIST_POLL_INTERVAL_SEC`, or **Sync now**), and nothing is ever sent to TMDB. Titles you add here stay; titles you remove here stay removed.

### Smart lists

A **smart list** fills itself from TMDB Discover filters instead of by hand (**Lists → New list → Smart list**): films or shows, a sort, and the same filters as a Home folder's Discover row (genres, years, rating, language, studios, keywords, streaming services and the rest), with a preview of the first titles while you choose. It holds the first 100 titles TMDB gives, in TMDB's order, and refreshes them once a day, when the list is next opened anywhere. Its titles can't be added, removed or arranged by hand; edit the rules instead. **Freeze as a list** keeps a copy of its titles as they are now, as an ordinary list.

A smart list shows up on the TV and as a Stremio catalog like any other list, but it is never offered as a place to add titles, it can't be shared or linked to another service, and its titles don't count as in your library on the Shelf. Exporting it and importing that file back gives an ordinary list.

### Trakt is optional

Trakt is supported but is not a system of record, and nothing depends on it. Each Fetch profile connects its own Trakt account, as on the TV; a play is sent to the Trakt account of the profile it is in, and the scheduled poll runs once per connected profile, into that profile. The website's connection is separate from the TV's: each signs in on its own, and both record into the same Fetch history.

- **Metadata** comes from TMDB, never Trakt.
- **Importing** from Trakt is a one-time action (**Settings → Trakt Integration → Run Full Import**) and keeps working whether or not you leave the ongoing poll on. One run pulls everything Fetch can hold from a Trakt account, so it's enough to stop depending on Trakt afterwards:
  - **Watch history** — every play, however far back, each dated as Trakt recorded it, so History and per-year stats go back as far as your account does.
  - **Ratings** — movies, shows, seasons and individual episodes, all of them. Fetch shows your ratings as five stars in half-star steps and stores them out of ten, which is the same ten values: an imported 9 stays a 9 rather than collapsing into a 10. Season and episode ratings live on the seasons list in a show's detail panel, alongside the show's own rating.
  - **Watchlist**, **collection** (into the Collection list) and **personal lists** (each becoming a custom list of the same name — a list already here under that name is filled rather than duplicated, so re-running is safe).

  Anything Trakt knows only by its own or TMDB's id is skipped and counted, never guessed at. On a large library the import can take several minutes; afterwards the scheduled poll only fetches what is new. `TRAKT_BACKFILL_MAX_PAGES` caps how far back a single import walks: 100 plays per page, default `500` pages (50,000 plays), hard ceiling `1000` pages (100,000 plays) — a larger value is clamped to that, and a value that isn't a positive whole number falls back to the default.
- **Ongoing polling** (`TRAKT_POLL_INTERVAL_SEC`) is off-switchable: set it to `0`.
- **Resume points** come in with each poll too. Something paused in another Trakt app (or on the TV) shows up in Continue Watching here, unless Fetch already holds a later pause of it or it has been watched since. A title finished in Fetch has its Trakt resume point removed on the next poll, as the TV does, so Trakt's own apps stop offering to resume it.
- **The watchlist is a two-way sync.** A title added or removed on either side is added or removed on the other at the next poll. A Trakt watchlist that has gone entirely empty is treated as a fault and never mirrored, so a broken or discontinued Trakt cannot empty yours; `TRAKT_WATCHLIST_MIRROR_DELETES=false` makes Trakt add-only, so nothing leaves your watchlist on its say-so.
- **Watched titles leave the watchlist**, whether or not Trakt is connected: a film when it is played, a show when its last episode is. `WATCHLIST_REMOVE_WATCHED=false` keeps them listed.
- **Scrobbles and watchlist changes still push out to Trakt** when it's connected. That direction is a mirror: if Trakt stops answering, the pushes fail quietly and nothing local is affected.

Everything Fetch knows can be exported as a single JSON file (lists, watch history, series progress, ratings) — see [Export / import your data](#export--import-your-data).

## Notifications

Fetch can tell you when the next episode of something you're watching airs.
Two ways to receive that, set up under **Settings → Notifications**:

- **Browser push** — needs no other software, but has prerequisites a LAN
  install often can't meet: browsers refuse service-worker push over plain
  http, so `http://192.168.1.25:7002` won't do, and on iOS the site has to be
  added to the home screen first.
- **A notification channel** — one HTTP POST to something you already run, so
  none of the above applies:
  - **ntfy** — paste the full topic URL (`https://ntfy.sh/my-topic`, or your own
    server). A token is only needed for a protected topic.
  - **Gotify** — your server's URL plus an application token.
  - **Discord** — a channel webhook URL.
  - **Webhook** — any URL, which receives a JSON POST (`event`, `title`,
    `message`, `url`, and the episode's details) — enough for Home Assistant,
    Slack, n8n or a script of your own.

Channels belong to a profile, so a household can point each one somewhere
different, and a profile can have several. **Send a test notification** on a
saved channel POSTs for real and reports what came back, rather than leaving you
to find out at the next episode. Set `FETCH_WEB_PUBLIC` if you want the
notifications to link back into the app.

A channel URL is checked the same way the AI provider endpoint is: http(s)
only, never the cloud-metadata/link-local range, by DNS result as well as by
name, and re-checked immediately before each send. LAN and loopback addresses
are allowed, since that is the point. A channel that starts failing shows up
under **Settings → Sync Status**.

## Accounts and invites

Fetch is invite-only. There is no public sign-up page: the first account (created with `API_TOKEN`, see step 4 of the install) is the admin, and the admin invites everyone else.

- **Inviting someone:** **Settings → Invites & Accounts → Create invite link**. Send them the link. It works once and expires after 7 days, and it is shown only when it is made. Lost it? Revoke it and make another. Links are built from `FETCH_WEB_PUBLIC`, so set that to the address people actually open (your domain).
- **What they get:** their own account and profile, with their own lists, watch history and ratings. They can make more profiles inside their account. Nobody else's profiles are visible to them, and theirs aren't visible to you in the app either.
- **What stays shared:** the server's own setup is the admin's to change and applies to everyone: the TMDB, OMDb and RPDB keys and the metadata language (titles are fetched once and shared, so they are in one language). The one key they could read is RPDB's: it is part of every RPDB poster's address, so anyone signed in sees it in the posters their browser loads. Other accounts don't see those sections in Settings.
- **Their own preferences and AI:** each account has its own streaming region and spoiler protection, and can connect its own AI provider for recommendations, with its own API key. What a kids profile watches and rates is never sent to it. Only the admin's AI provider and notification channels may point at an address on your home network; everyone else's must be a public service, so an account can't make your server send requests into your LAN.
- **Their own connections:** each profile connects its own Trakt account under **Settings → Integrations & Data**, as on the TV, and each account makes its own Plex/Jellyfin/Emby webhook link. What those bring in lands in that profile, and what they watch goes to their own Trakt, never yours. The Trakt app itself (`TRAKT_CLIENT_ID`) is the server's and is shared; each person signs in to their own Trakt account through it. A connection made before connections were per profile moved to its account's first profile.
- **Signing out, passwords:** **Settings → Account**. Changing your password signs out your other devices. A sign-in lasts 30 days from when it was last used. Five wrong passwords lock the account for a few minutes, longer each time.
- **Removing someone:** **Settings → Invites & Accounts** deletes their account and everything in it.
- **Locked out of the admin account:** `API_TOKEN` still works against the API directly (see [docs/api.md](docs/api.md)), for example to make an invite for a new account.
- **Scripts and integrations:** **Settings → Access tokens** makes a named token for something like Home Assistant, so it needs neither your password nor `API_TOKEN`. It can be read-only and given an expiry, and is revoked on its own. Making one takes your password (see [docs/api.md](docs/api.md#authentication)).

### Single sign-on

If your household already signs in through an OpenID Connect provider (Authelia, Authentik, Pocket-ID, Keycloak, Kanidm…), the sign-in screen can offer **Sign in with *provider***. It is off unless you set it up, and it is a second way into accounts that already exist, never a way to make one: accounts stay invite-only.

1. Register Fetch with the provider as an OpenID Connect client, with the redirect URI `<API public URL>/auth/oidc/callback` — `https://fetch.example.com/api/auth/oidc/callback` behind a single-domain proxy, `http://LAN-IP:7000/auth/oidc/callback` on a plain LAN install. A confidential client with a secret is the usual choice; a public client with no secret works too, because Fetch always uses PKCE. The ID token has to be signed with an asymmetric key (RS256, ES256, EdDSA…): in Authentik, choose a signing key for the provider.
2. Set `OIDC_ISSUER` (the provider's issuer URL, exactly as its `/.well-known/openid-configuration` states it), `OIDC_CLIENT_ID` and, for a confidential client, `OIDC_CLIENT_SECRET` in `.env`. `OIDC_PROVIDER_NAME` is the name on the button. `FETCH_PUBLIC_URL` has to be set, since the callback and the way back to the website are built from it; `OIDC_REDIRECT_URI` overrides the callback. Restart the API: it logs `Single sign-on is on` with the callback it uses, or why it stayed off.
3. Each person signs in with their password once and links their provider account under **Settings → Single sign-on**, entering their password again. From then on either way of signing in works.

How it is kept safe: a provider account reaches only the Fetch account that linked it, and nothing is matched by name or email, so whoever controls a name at the provider can't claim the Fetch account of the same name. Each sign-in is bound to the browser that started it (`state`, a cookie and a `nonce`), and the ID token's signature, issuer, audience and expiry are checked. An account with two-factor sign-in on is still asked for its code after the provider. Unlinking is in the same place, takes your password, and signs out the other browsers that signed in through the provider; deleting an account removes its link.

## Reverse proxy setup

Behind a reverse proxy, everything lives on one address: the website at `/`, the API at `/api/` and the add-on at `/addon/`. Set that one address in `.env` and the rest follows:

```bash
FETCH_PUBLIC_URL=https://fetch.example.com
TRUST_PROXY=web,npm                 # the web service, and your proxy's container; see below
ADDON_REQUIRE_SIGNED_URLS=true     # before the add-on faces the internet
```

Every proxy needs the same three routes. The services strip the `/api` and `/addon` prefixes themselves (and answer without them too), so forward the path unchanged:

| Path | Service | Port |
| --- | --- | --- |
| `/api/` | `api` | 7000 |
| `/addon/` | `addon` | 7001 |
| everything else | `web` | 7002 |

The sections below show that layout in Nginx Proxy Manager, Caddy and Traefik, and how to reach Fetch through Tailscale or a Cloudflare Tunnel without opening a port.

Sending everything to `web` on port 7002 also works, since the `web` container passes `/api` and `/addon` on to the other two itself; the three routes above save that extra hop. Either way, set `TRUST_PROXY` as described below, so the api and add-on know your proxy as well as the `web` container.

### Nginx Proxy Manager

Configure Nginx Proxy Manager with one Proxy Host for your domain (for example, `fetch.example.com`):

- **Proxy Host target:** web service on port `7002`
- **Advanced locations:**
  - `/api/` → port `7000`
  - `/addon/` → port `7001`, **with `ADDON_REQUIRE_SIGNED_URLS=true` in `.env`**. Stremio can't send a login, so the add-on's install URL carries a per-profile key instead, and that setting makes the add-on refuse every URL without one. Without it, anyone who can reach the add-on can read the oldest profile's lists, or any profile's whose ID they know. See [Security](#security).

Then point Fetch at that one address in `.env`, so the site and the API share an origin: `FETCH_PUBLIC_URL=https://fetch.example.com`. That sets the API to `https://fetch.example.com/api`, the add-on to `https://fetch.example.com/addon`, and the allowed origin to `https://fetch.example.com`.

With one address for everything, the TV only needs that one URL too: type `fetch.example.com` and it finds the API at `/api`. The `mdns` service also announces `FETCH_API_PUBLIC` (here `https://fetch.example.com/api`) on the LAN.

`FETCH_WEB_PUBLIC` is also what invite links are built from. With Trakt, the redirect URI becomes `https://fetch.example.com/api/trakt/oauth/callback`. At home, open the same domain rather than the LAN IP: the site signs in with a cookie set by the API, and a browser on `http://LAN-IP:7002` won't send a cookie to `https://fetch.example.com/api`, so that combination keeps returning to the sign-in screen (see [Security](#security), "Where the cookie works"). The plain LAN install — site and API both at the LAN IP — still works on its own.

There is nothing to set on the `web` service for the domain itself. The web container's server (`apps/web/scripts/server.mjs`) answers whatever `Host` it is given and has no allowlist to configure — so restricting which hostnames reach Fetch is the proxy's job, and Nginx Proxy Manager already does it: it forwards only the domains you have configured as Proxy Hosts. If you want everything else refused rather than falling through to whichever host happens to be first, add a default/catch-all Proxy Host that returns a 404.

Also set `TRUST_PROXY` to the address the `api` container sees Nginx Proxy Manager connect from — its address on the Docker network, not its LAN address. The simplest is its container name, when it is on the same Docker network: `TRUST_PROXY=web,npm`. A range such as `172.16.0.0/12` works too, but it also covers the gateway Docker passes direct connections on from, so anyone who can reach ports 7000–7002 directly could then choose their own address and get round the limits on wrong passwords. With a range, publish those ports on `127.0.0.1` only, or block them in the firewall. Unset, only the `web` container is trusted (`TRUST_PROXY=web`), so a list of your own that doesn't cover it should include it: `TRUST_PROXY=web,10.0.5.2`. Without your proxy in it the api and addon ignore the `X-Forwarded-For` header the proxy sends, so every request looks like it came from the proxy itself: one shared per-address rate-limit budget and one count of wrong passwords for the whole household, and `WEBHOOK_ALLOWED_IPS` can never match. The add-on service reads the same variable: its keyless URLs share one 300/min budget per client address (a signed `/u/` install URL gets its own budget whatever the address), so behind a proxy without `TRUST_PROXY` every Stremio client on an older URL shares one.

Name the proxy rather than setting `TRUST_PROXY=true`. `true` trusts the whole forwarded chain, and Nginx's `$proxy_add_x_forwarded_for` *appends* to the `X-Forwarded-For` a client sent rather than replacing it — so a client that sends its own header picks its own `request.ip`, which is enough to sidestep the rate limit and to satisfy `WEBHOOK_ALLOWED_IPS` with a Plex server's address it doesn't have. Naming the proxy bounds the trust to the hop you control, which is also why only the `web` container is trusted by default.

The `/api/` and `/addon/` prefixes above are stripped by the services themselves, which expect exactly those two by default. If your proxy mounts them somewhere else, set `API_PROXY_PATH_PREFIXES` / `ADDON_PROXY_PATH_PREFIXES` to match — they are separate variables because the two services need different values, and because giving the api `/addon` would strip the prefix off its own built-in Stremio manifest routes.

`FETCH_PUBLIC_URL` already puts the add-on at `https://fetch.example.com/addon`; install it in Stremio or Omni from the URL **Settings → Stremio Addon** shows, which has this shape:

```text
https://fetch.example.com/addon/u/PROFILE-ID/PROFILE-KEY/manifest.json
```

See [Profiles and the add-on URL](#profiles-and-the-add-on-url) for why the profile and its key are part of the URL. The same signed URL works from anywhere, at home or not, so there is no separate LAN install to keep.

LAN URLs stay available too, such as `http://LAN-IP:7002` for the site and `http://LAN-IP:7001/u/PROFILE-ID/PROFILE-KEY/manifest.json` for the add-on.

### Caddy

Caddy gets a certificate for the domain by itself. If it runs in Docker, put it on the stack's `fetch` network and use the service names; on the host, use `localhost:7000` and so on.

```caddyfile
fetch.example.com {
	handle /api/* {
		reverse_proxy api:7000
	}
	handle /addon/* {
		reverse_proxy addon:7001
	}
	handle {
		reverse_proxy web:7002
	}
}
```

`handle` passes the path on unchanged; `handle_path` would strip the prefix, which also works, since the services answer with or without it. `TRUST_PROXY` is Caddy's address on the Docker network (its container name, `TRUST_PROXY=web,caddy`, or a range with the ports published on `127.0.0.1` only).

### Traefik

With Traefik watching Docker, add labels in a `docker-compose.override.yml` next to `docker-compose.yml`, so updating the main file doesn't lose them. This assumes an entry point named `websecure` and a certificate resolver named `le`; use your own names.

```yaml
services:
  api:
    labels:
      - traefik.enable=true
      - traefik.http.routers.fetch-api.rule=Host(`fetch.example.com`) && PathPrefix(`/api`)
      - traefik.http.routers.fetch-api.entrypoints=websecure
      - traefik.http.routers.fetch-api.tls.certresolver=le
      - traefik.http.services.fetch-api.loadbalancer.server.port=7000
  addon:
    labels:
      - traefik.enable=true
      - traefik.http.routers.fetch-addon.rule=Host(`fetch.example.com`) && PathPrefix(`/addon`)
      - traefik.http.routers.fetch-addon.entrypoints=websecure
      - traefik.http.routers.fetch-addon.tls.certresolver=le
      - traefik.http.services.fetch-addon.loadbalancer.server.port=7001
  web:
    labels:
      - traefik.enable=true
      - traefik.http.routers.fetch-web.rule=Host(`fetch.example.com`)
      - traefik.http.routers.fetch-web.entrypoints=websecure
      - traefik.http.routers.fetch-web.tls.certresolver=le
      - traefik.http.services.fetch-web.loadbalancer.server.port=7002
```

Traefik must share a Docker network with these services: attach it to the stack's `fetch` network, or add Traefik's network to the three services. A service on two networks leaves Traefik to pick one, possibly the one it can't reach, so name the shared network with a `traefik.docker.network=<network name>` label on each service (or the provider's `network` option); use the name `docker network ls` shows, which Compose prefixes with the project name (e.g. `fetch_fetch`). No `StripPrefix` middleware is needed; the services strip the prefix themselves. Traefik prefers the longer rule, so `/api` and `/addon` win over the website's catch-all without priorities.

### Tailscale

To reach Fetch from your own devices without exposing it to the internet, run [Tailscale Serve](https://tailscale.com/kb/1312/serve) on the server. It gives the machine an HTTPS name on your tailnet, such as `https://nas.your-tailnet.ts.net`:

```bash
tailscale serve --bg --set-path /api http://127.0.0.1:7000
tailscale serve --bg --set-path /addon http://127.0.0.1:7001
tailscale serve --bg http://127.0.0.1:7002
```

The api and add-on answer with or without their prefix, so it doesn't matter that `--set-path` strips it. Then set `FETCH_PUBLIC_URL=https://nas.your-tailnet.ts.net`, and `TRUST_PROXY=172.16.0.0/12`: Tailscale connects from the host itself, but Docker hands a connection to a published port on to the container from its bridge gateway (an address such as `172.18.0.1`), not from `127.0.0.1`. That gateway also passes on everyone who connects to ports 7000–7002 directly, and with it trusted they can choose the address Fetch counts their wrong passwords under, so publish the ports on loopback as below unless you trust everyone who can reach them.

Serve only adds the tailnet address: compose still publishes ports 7000–7002 on every interface of the host, which your LAN (and your TVs) use. On a host reachable from the internet, block those ports in its firewall, or publish them on loopback only (`127.0.0.1:7000:7000`, and the same for 7001 and 7002) so that only Tailscale reaches Fetch — a TV then has to be on the tailnet too. Use [Funnel](https://tailscale.com/kb/1223/funnel) instead of Serve only if something outside it needs to, and set `ADDON_REQUIRE_SIGNED_URLS=true` first.

### Cloudflare Tunnel

A [Cloudflare Tunnel](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/) publishes Fetch on your domain without opening a port on the router. Run `cloudflared` as one more service on the stack's `fetch` network, and give the tunnel three public hostname routes for the same hostname, in this order:

| Path | Service |
| --- | --- |
| `api/*` | `http://api:7000` |
| `addon/*` | `http://addon:7001` |
| *(empty)* | `http://web:7002` |

```yaml
# docker-compose.override.yml
services:
  cloudflared:
    image: cloudflare/cloudflared:latest
    command: tunnel run
    environment:
      TUNNEL_TOKEN: ${CLOUDFLARE_TUNNEL_TOKEN}
    restart: unless-stopped
    networks:
      - fetch
```

Then set `FETCH_PUBLIC_URL=https://fetch.example.com`, `TRUST_PROXY=web,cloudflared` (cloudflared's name on the Docker network), and `ADDON_REQUIRE_SIGNED_URLS=true`, since the add-on now faces the internet. Pin the `cloudflared` image to a version once it works, as with the Fetch images.

## Backup & Restore

Fetch stores everything in the Postgres database run by the `db` service in `docker-compose.yml`. Two helper scripts wrap `pg_dump`/`psql` for simple backup and restore:

```bash
# Back up the database to backups/fetch-<timestamp>.sql.gz
./scripts/backup.sh

# Restore from a backup file (prompts for confirmation; overwrites current data)
./scripts/restore.sh backups/fetch-20260101-120000.sql.gz
```

Both scripts run against the `db` service via `docker compose exec`, so Docker Compose must already be up. They read `POSTGRES_USER`/`POSTGRES_DB` from the environment, then from the `.env` next to `docker-compose.yml` (same defaults as `docker-compose.yml`: `postgres`/`fetch`), and `backup.sh` writes into `BACKUP_DIR` (defaults to `./backups`).

`backup.sh` deletes the file again if the dump fails or is cut short, so every file it leaves is a complete dump. `restore.sh` refuses a file that isn't one, stops the `api`, `addon`, `mdns` and `web` services that are running, replaces the whole database in a single transaction (if any statement fails, the database is left exactly as it was), and starts those services again. It works on a database a failed migration left half-changed.

To schedule automatic backups, add a cron entry that runs `backup.sh` on a schedule, e.g. nightly at 3am:

```cron
0 3 * * * cd /path/to/fetch/web && ./scripts/backup.sh >> backups/backup.log 2>&1
```

A dump is a complete copy of your database — every profile's watch history and lists, plus the credentials Fetch holds for the services you connected. Those credentials are [encrypted at rest](#secrets-at-rest) with a key derived from `API_TOKEN`, so a dump on its own doesn't hand them over; everything else in it is your viewing history in the clear. Treat the file like a password:

- `backup.sh` runs under `umask 077` and `chmod`s `$BACKUP_DIR` to `700` and each dump to `600`, so other local users on the host can't read them. Point `BACKUP_DIR` at a directory that only you own.
- `backups/` and `*.sql.gz` are git-ignored, so a `git add -A` from the repo root can't sweep a dump into git history. If you move backups elsewhere within the repo, keep them ignored.
- Backups you copy off the host (to a NAS, cloud storage, another machine) leave that protection behind — encrypt them, or store them somewhere with equivalent access control.

A step-by-step walkthrough of both scripts — what each does, in which order, what it checks before touching the database, and how to read back how a backup or restore went — is in [docs/backup-restore.md](docs/backup-restore.md).

### Export / import your data

In addition to full database backups, Settings → Data lets you export your lists, watch history, series progress, and ratings as a single JSON file, and re-import it later (e.g. after a fresh install, or to migrate to a new instance). The API also accepts CSV watch-history imports (columns: `imdbId`, `type`, `watchedAt`, with optional `season`/`episode`) for importing history exported from other tools.

Settings → Data also supports importing directly from other trackers' CSV exports via `POST /import/external`:

- **Letterboxd** (the files in its export zip): `letterboxd-diary` (dated viewings and their ratings), `letterboxd-ratings`, `letterboxd-watched` (films marked watched; only those with no play here yet, since the diary already holds the dated ones) and `letterboxd-watchlist` (into the watchlist). Import the diary **before** `watched.csv`: a film `watched.csv` brings in first gets a play dated when it was marked, and the diary's dated viewing of it is then added as a second play.
- **IMDb**: `imdb-ratings`, `imdb-watchlist` (into the watchlist) and `imdb-list` (into the custom list named by `listName`, created when there is none; importing again fills it rather than making another).
- **Simkl**: `simkl`.

Letterboxd exports don't include IMDb IDs, so titles are resolved against TMDB on a best-effort basis; unmatched rows are skipped and reported in the import summary. A file that isn't the export the format names gets a `400` saying so, with two exceptions, pairs of exports that have the same columns, so picking the wrong one of the pair can't be caught and brings its titles in the other way: Letterboxd's `watched.csv` and `watchlist.csv` (plays instead of watchlist entries, or the reverse), and an IMDb watchlist and an IMDb list (the watchlist instead of the named list, or the reverse).

Settings → Data → **Import from a Stremio account** brings a Stremio library's history into the profile, as the TV's Settings → Tracking does. The page shows Stremio's link code; approve it at the link on any device signed in to Stremio, and the server reads the library once (`api.strem.io`, through `link.stremio.com` for the code) and signs that session out. It imports watched films, the watched episodes of each series and resume points. Stremio keeps watched episodes as one bit per episode in its own episode order, so the server reads each series' episode list from Cinemeta (`v3-cinemeta.strem.io`), the catalog a Stremio library's IMDb ids come from, sending the series' IMDb id. Plays Stremio keeps no date for are only added when the profile has no play of that title or episode; resume points only move forward, and one for something watched since is skipped. Titles without an IMDb id (addon-only catalogs, channels) are skipped and counted. Nothing about the Stremio account is stored.

Imports are sent as a single request body, capped at `MAX_BODY_SIZE_MB` (32 MB by default — roughly 200k watch events). A larger file is rejected with a 413 that names the limit; raise the variable and restart the API to accept it.

### Updating safely / if a migration fails

The `migrate` container runs `prisma migrate deploy` and exits, applying any new database migrations that shipped since your last update. The `api` container waits for it to finish before starting, so every update applies its migrations before anything serves traffic. This is usually seamless, but two things are worth knowing before you run `docker compose pull && docker compose up -d` on a long-unattended instance:

- **Back up first.** Run `./scripts/backup.sh` before pulling a new image. Prisma migrations aren't automatically reversible, so a backup taken right before updating is your fastest way back to a known-good state if something goes wrong.
- **If `prisma migrate deploy` fails**, the `migrate` container exits non-zero and `docker compose ps` will show `api` as never having started rather than serving traffic — check `docker compose logs migrate` for the failing migration. To recover:
  1. Restore the database from the backup you took before updating (`./scripts/restore.sh <backup-file>`) — rolling back the image alone won't undo a partially-applied migration.
  2. Roll back to the previous working image tag (see "Docker Compose install" above for pinning by `sha-<short-sha>` or a semver tag) and start it against the restored database. The `migrate` image is tagged in lockstep with `api`, so roll both back together.

If you don't have a recent backup when this happens, don't guess at manually editing the `_prisma_migrations` table — that's how partial-migration failures turn into data loss. Open an issue with the failing migration name and the error from `docker compose logs migrate` instead.

## Security

Fetch is designed for self-hosting on a trusted local network (LAN), not for direct exposure to the internet. Found something outside that model? Report it privately — [SECURITY.md](SECURITY.md) covers where, which versions get fixes, and what is in scope. Known limitations:

- People sign in with a username and password. `API_TOKEN` is not used for everyday sign-in; it reaches a browser only once, when the admin pastes it into the first-run setup wizard to create the admin account (over plain HTTP that request is cleartext — see "Plain HTTP" in [SECURITY.md](SECURITY.md)). The session is an `HttpOnly` cookie the page's JavaScript cannot read, and so is the access token a PIN-protected profile gets once its PIN is entered — nothing secret is kept in `localStorage`. A session can only reach its own account's profiles, and only the admin's can change install-wide settings. Session tokens and invite codes are stored only as SHA-256 hashes, and passwords with scrypt. Script injected into the page (e.g. via an XSS vulnerability in a dependency) can no longer carry the session away, though it could still act through it while the page is open, which is what the rest of this bullet and the next are about. The web client sends a restrictive `Content-Security-Policy` (no framing, and no inline script beyond the one the page itself ships, which is allowed by the SHA-256 hash of its exact contents rather than by `'unsafe-inline'`); the API sends `default-src 'none'` with `frame-ancestors 'none'`, since apart from the Trakt OAuth landing page (inline styles only) it serves no HTML. Both also send `X-Content-Type-Options`/`X-Frame-Options`/`Referrer-Policy` headers to reduce the impact of a dependency-introduced XSS bug.
- **The session cookie.** `fetch_session` (and `fetch_profile` for a PIN profile) is `HttpOnly`, `SameSite=Lax`, `Path=/` and host-only. Over HTTPS — detected from the connection, the proxy's `X-Forwarded-Proto`, or an `https://` page origin — it is also `Secure` and carries the `__Host-` prefix; over plain HTTP on the LAN it can't be `Secure`, or the browser would drop it. Signing out deletes the session on the server and expires the cookies. The TV, the add-on service and scripts keep using `Authorization: Bearer` tokens, which always take precedence over a cookie.
- **CSRF.** Because a browser attaches cookies by itself, every cookie-authenticated write (`POST`/`PUT`/`PATCH`/`DELETE`) must carry the `X-Fetch-Client: web` header the website sends, and come from the website's origin (`FETCH_ALLOWED_ORIGINS`, `FETCH_WEB_PUBLIC`, or the API's own host); anything else gets `403 csrf_rejected`. A cross-site page cannot add that header without a CORS preflight, which the API only answers for the origins you list. CORS allows credentials only for those exact origins, never `*`. Requests with a bearer token are not cookie-authenticated and aren't affected.
- **Where the cookie works.** The browser only sends the cookie when the page and the API are on the same *site*. Every documented layout is: the default, where the page calls `/api` on the address it was opened at (the same origin, whether that is `http://LAN-IP:7002` or a domain); the LAN install with `FETCH_PUBLIC_URL` on port 7002 (`http://LAN-IP:7002` for the site, `http://LAN-IP:7000` for the API — a different port is still the same site); and one domain behind a reverse proxy (`https://fetch.example.com` and `https://fetch.example.com/api`). What does not work is opening the site at one address while it calls the API at another — the site at `http://LAN-IP:7002` with `VITE_API_BASE=https://fetch.example.com/api`, or a per-browser API base in Settings that points at a different host: the sign-in succeeds but the cookie is never sent back, so the app returns to the sign-in screen. Open the site at the same host its API base names (at home, the domain rather than the LAN IP, or use the LAN address for both). Cookies are per host, so signing in at the LAN IP and at the domain are two separate sign-ins. Cookies also ignore ports, so on the LAN the browser sends them to the web (`:7002`) and add-on (`:7001`) containers too; neither reads them.
- That CSP's `connect-src` names only the origins this deployment actually talks to — `'self'`, plus `VITE_API_BASE` and `VITE_ADDON_BASE` when they name another origin (unset, the page uses `/api` and `/addon` on its own, which `'self'` covers), (if set) the `SENTRY_DSN` host, and the artwork CDNs the service worker caches posters from — rather than allowing every host, so script injected into the page cannot post what it reads through your session to an arbitrary server. `img-src` names the same artwork CDNs (plus `'self'`, `data:`, and `VITE_API_BASE` when it names another origin, for the Home folder covers the API keeps) for the same reason: an `<img>` is a request too, and pointing one at `https://attacker.example/?d=<data>` would carry data out just as well as a `fetch` would, so leaving that directive open to every host would have undone the rest. `form-action 'self'` closes the third route out — `default-src` does not cover it, so without it injected markup could auto-submit a form off-origin. The header is rendered from `apps/web/serve.template.json` when the `web` container starts, since those origins are only known then. If some browser needs to reach an origin the container doesn't know about (most likely a per-browser API base set in Settings), add it to `CSP_CONNECT_SRC_EXTRA` — otherwise the browser will block the request. `style-src` still allows `'unsafe-inline'`, which the app's inline React styles require; style injection is far lower-risk than script injection, so that one is an accepted weakening.
- The Stremio add-on protocol sends no credentials, so the API's built-in catalog manifest (`/addon/stremio/...`) cannot sit behind `API_TOKEN`. It is instead gated by an unguessable per-profile secret in the URL path (`/addon/stremio/<secret>/manifest.json`), derived from `API_TOKEN` and served to that profile from `GET /addon/config`; requests without a valid secret get the token check like any other route, and the secret decides which profile's lists are served, so one add-on URL cannot read another profile's library. Rotating `API_TOKEN` invalidates every add-on URL — reinstall from Settings afterwards.
- The separate add-on service (port `7001`, the full-featured one Settings links to) can't take a login either, so Settings gives it the same kind of per-profile key in the path: `/u/<profileId>/<key>/`. With `ADDON_REQUIRE_SIGNED_URLS=true` it serves nothing else, and a wrong key gets a 404. Under the default `auto` it also answers the older keyless `/p/<profileId>/` and prefix-less URLs while the install has one account, and refuses them once there is a second (if the API can't be asked, it refuses). Those URLs let anyone who can reach the port read the profile named in the URL (or the oldest profile), so set `true` before the port leaves your LAN. Its one write endpoint, scrobble, is separately protected: it takes a bearer token derived from `API_TOKEN`, which the service never emits. The service itself never holds `API_TOKEN` — see [The add-on's key](#the-add-ons-key).
- Linking a Trakt account is CSRF-protected: `GET /trakt/oauth/authorize` (which requires the API token) mints a single-use `state` that expires in 10 minutes, and the callback rejects anything else — so a link someone else sends you cannot silently bind your install to their Trakt account. Sign-in is the Authorization Code flow with PKCE on `auth.trakt.tv`: the code Trakt returns is only exchangeable with a one-time verifier that never leaves the server, and no Client Secret is used.
- **The website's port is also the API's and the add-on's.** The `web` container passes `/api/…` and `/addon/…` to the `api` and `addon` services, so whoever can reach port 7002 can reach both of them too, exactly as if they could reach ports 7000 and 7001. Forwarding only 7002 through a router does not keep the API or the add-on private. The `web` container appends the browser's address to `X-Forwarded-For`, and the API and add-on believe it from that container alone unless you set `TRUST_PROXY` (see [Reverse proxy setup](#reverse-proxy-setup)), so the per-address rate limit (below) and the sign-in lockout count each browser on its own. Docker Desktop hides browsers' addresses from its containers, so there they still count as one.
- If you do expose Fetch beyond your LAN, put it behind a reverse proxy with TLS (e.g. Nginx Proxy Manager, see [Reverse proxy setup](#reverse-proxy-setup)), set `ADDON_REQUIRE_SIGNED_URLS=true` before proxying the add-on service, and use account webhook links rather than `WEBHOOK_SECRET` for any media server outside your LAN.
- All API routes are rate-limited globally (200 req/min/IP), with tighter per-route limits on sensitive endpoints: PIN verification (`POST /profiles/:id/verify`, 10/min/IP), the Trakt OAuth authorize/callback routes (10/min/IP), the Plex/Jellyfin/Emby webhooks (60/min/IP) and the built-in Stremio manifest/catalog routes (240/min/IP — they answer unauthenticated callers, but a Stremio home screen fetches one request per catalog, so the budget covers several refreshes a minute rather than a single request). The add-on service itself allows 300 req/min per signed install URL, or per client address for the keyless URLs; one Stremio home screen asks for every catalog at once, and only list catalogs take part in search. Calls from the Stremio addon service get their own 1000 req/min bucket rather than sharing the browser's — every Stremio client reaches the API from that one container's IP. The addon identifies itself with a token derived from `API_TOKEN` (never the raw token), carried in `FETCH_ADDON_KEY`, so no browser credential can draw on the addon's budget. The limiter's counters are in-memory and per-process, so they assume the documented single-`api`-container deployment; running multiple API replicas would give each its own independent budget.
- The media-server webhook endpoints (`/webhooks/plex`, `/webhooks/jellyfin`, `/webhooks/emby`) authenticate with a secret sent as a query param or header: either an account's own webhook key (`fwh_…`, made under Settings, stored only as a hash, and limited to that account's profiles) or the shared `WEBHOOK_SECRET`, which acts for the admin account. None of the three servers sign their outgoing webhooks, so this is the strongest verification available. Account keys are meant to be used from outside your network, for a friend's own media server. Treat `WEBHOOK_SECRET` like a password and keep it on your LAN, where your own media servers run. If you must route them through a reverse proxy, set `WEBHOOK_ALLOWED_IPS` to a comma-separated allowlist of your media servers' IPs (requires `TRUST_PROXY` to be configured correctly) as a second layer of defense. Where you put the secret matters — see [Webhook secret placement](#webhook-secret-placement).
- Container logs are capped at 10MB × 3 files per service (`docker-compose.yml`'s `x-logging` block) so they can't grow unbounded on the host over a long-running, unattended deployment.

### The add-on's key

The add-on service is the part of Fetch you may put on the internet (with `ADDON_REQUIRE_SIGNED_URLS=true`), so it is given as little as possible. It does not get `API_TOKEN` — the operator's credential, which reaches every account, and the root every stored secret is encrypted under. It gets `FETCH_ADDON_KEY` instead, which `docker compose exec api fetch addon-key` prints. That key holds two values derived from `API_TOKEN` with HMAC-SHA256, neither of which yields it:

- the add-on's **service token**, which the API accepts on the handful of routes the add-on calls — reading the profiles, lists, catalogs, metadata and preferences its install URLs serve, checking a signed URL's key, and forwarding scrobbles — and refuses everywhere else with `403`. It is never the admin, and can't change a setting, a profile, a list or an account;
- the **scrobble token** media players send to the add-on's `/scrobble` route, the same value as before.

The add-on can't derive a profile's Stremio key either: it asks the API whether the key in a signed `/u/…` URL is current. So someone who took over the add-on container could read what the add-on can read while they held it, and record scrobbles, but could not sign in as anyone, change anything else, mint add-on URLs, or decrypt the credentials in the database. Every add-on URL people have installed keeps working: the keys are derived exactly as before.

**Upgrading from a version that passed `API_TOKEN` to the add-on:** update `docker-compose.yml` and bring the API onto the new image first (`docker compose pull && docker compose up -d api`), since the `addon-key` command is new in it; then run `docker compose exec api fetch addon-key`, add the result to `.env` as `FETCH_ADDON_KEY`, and `docker compose up -d`. Until you do, an add-on still given `FETCH_API_TOKEN` keeps working and logs a deprecation warning at startup; it already sends the API only the service token, but it still holds the root token, which is what this change exists to take away. If you keep your own compose file, remove `FETCH_API_TOKEN` from the `addon` service once `FETCH_ADDON_KEY` is set.

### Secrets at rest

Every credential Fetch stores on your behalf is encrypted in the database with AES-256-GCM:

| What | Where it lives |
| --- | --- |
| Trakt access + refresh tokens | `TraktToken` |
| ntfy / Gotify / webhook tokens | `NotificationChannel.token` |
| Notification channel URLs (a Discord or generic webhook URL is its own secret, as is an ntfy topic) | `NotificationChannel.url` |
| Stremio add-on manifest URLs, which often carry a debrid or account key in the path | `ProfileAddon.manifestUrl` |
| Those add-ons' logo addresses, which can carry the same key | `ProfileAddon.logo` |
| A profile's synced TV settings, which can hold live TV guide logins and poster service keys | `ProfileDocument` (`tv-settings`) |
| A profile's Home folders, which can hold add-on addresses | `ProfileCollections` |
| A Simkl or Plex sign-in code while it is waiting to be confirmed | `KV` |
| The API keys a profile's paired devices share (a TMDB, MDBList, Anime-Skip or IntroDB key typed into the desktop app) | `ProfileDocument` (`provider-keys`) |
| A profile's own connections: Simkl, MDBList, Plex, Jellyfin and Emby sign-ins | `ProfileConnection.credentials` |
| TMDB, OMDB and RPDB API keys | `KV` |
| AI provider config, including its `Authorization` header (one per account) | `KV` |
| VAPID private key (web push) | `KV` |
| Two-factor sign-in secrets | `Account.totpSecret`, `Account.totpPendingSecret` |

Notification channel URLs are also write-only: Settings shows them masked (`https://ntfy.sh/…`). An add-on's manifest URL is still sent in full to its own profile's website and TV, which need it to run the add-on. A keyed hash of the manifest URL (`ProfileAddon.manifestUrlKey`) is stored beside it so one profile can't install the same add-on twice; it reveals only whether two rows hold the same URL.

**Not encrypted:** web-push subscriptions (`PushSubscription.endpoint`, `p256dh` and `auth`). `p256dh` is a public key, and sending to a subscription also needs the VAPID private key above, so a dump alone can't push to anyone's browser.

The key is derived with HKDF-SHA256 from `FETCH_SECRET_KEY`, or from `API_TOKEN` when that is unset (every install from before `FETCH_SECRET_KEY` existed, so upgrading needs nothing). Each value is also bound to the column it lives in, so a ciphertext lifted out of one row and pasted into another fails to decrypt rather than being accepted somewhere it doesn't belong.

**Set `FETCH_SECRET_KEY`.** `API_TOKEN` is also the admin bearer token, and copies of it end up in scripts. With the encryption key under the same value, a leaked script token can't be rotated without losing every stored credential. With its own key, it can. On a new install, set `FETCH_SECRET_KEY` (`openssl rand -hex 32`) before the first start. On an existing one, move onto it with `fetch rotate-key` as below; just adding it to `.env` makes every stored credential unreadable. The API refuses to start in production with a `FETCH_SECRET_KEY` shorter than 32 characters, or one equal to `API_TOKEN`.

**What this protects against:** a copy of the database — a `pg_dump` on a NAS, the `pgdata` volume, an old backup. Without the key, none of the credentials in it can be read.

**What it does not protect against:** anyone who can already run code as the API container or read its environment. The process needs the key to serve a single request, so it necessarily holds it. Encryption at rest raises the cost of a stolen file, not of a compromised host.

Rows written before this shipped are read back unchanged and encrypted in place on the next start, so upgrading needs nothing from you. Going back is different: a version from before a row in this table was encrypted can't read it, so take a [database backup](#backup--restore) before upgrading if you might return to the older version. A deployment running without `API_TOKEN` or `FETCH_SECRET_KEY` at all (development only — production refuses to start without one) keeps writing plaintext, and logs a warning saying so.

#### Rotating the encryption key

`fetch rotate-key` decrypts every stored credential with the old key and encrypts it with the new one, in one database transaction. If any value can't be opened with `--old` (the wrong key, or a credential that was already unreadable), it changes nothing and lists what stopped it. Stop the API first, so nothing is saved under the old key while the rotation runs:

```sh
docker compose stop api
NEW_KEY=$(openssl rand -hex 32)
# --old is the current key: FETCH_SECRET_KEY if set, otherwise API_TOKEN.
docker compose run --rm api fetch rotate-key --old "<current key>" --new "$NEW_KEY"
# Set FETCH_SECRET_KEY=$NEW_KEY in .env, then:
docker compose up -d
```

The keys are passed on the command line, so they land in your shell history; clear it afterwards if that matters on your host. Moving from `API_TOKEN` onto a new `FETCH_SECRET_KEY` is the same command with `--old` set to `API_TOKEN`. It leaves `API_TOKEN`, add-on URLs and profile unlocks as they are.

**Changing the key any other way invalidates every stored credential.** Nothing is lost that can't be re-entered, but it is re-entry, not a restart:

1. On the next start the API logs an error naming each credential it can no longer decrypt.
2. Reconnect Trakt, and re-enter the API keys and notification tokens, from Settings.
3. TV settings and Home folders answer an error instead of loading, so that no TV takes them for deleted. Put the old key back, or run `docker compose exec api fetch forget-unreadable` to delete the ones that can't be read; a TV or computer that still has its own copy saves it again on its next sync.
4. Web push is the exception worth planning around: the VAPID keypair identifies this server to every browser that ever subscribed, so it cannot be regenerated without silently unsubscribing all of them. Rather than do that quietly, the API refuses to send push at all and says why. Restore the old key if you have it; otherwise delete the `push:vapidKeys` row and have each browser re-subscribe.

#### Rotating `API_TOKEN`

With `FETCH_SECRET_KEY` set, stored credentials don't depend on `API_TOKEN`. Without it, rotate the encryption key onto `FETCH_SECRET_KEY` first (above), or every stored credential becomes unreadable. Either way, `API_TOKEN` is still the root of other keys, so plan a rotation as a maintenance task, not a config edit. A new `API_TOKEN` means:

- every profile unlock (a PIN-protected profile has to be unlocked again);
- every add-on URL, the built-in Stremio catalog and the separate add-on service alike — reinstall each from Settings (one profile's URL can be replaced on its own, without rotating anything: Settings → Stremio addon → Change this profile's addon URL);
- `FETCH_ADDON_KEY`, which is derived from it: run `docker compose exec api fetch addon-key` again, put the new value in `.env`, and `docker compose up -d addon` (the scrobble token media players send to the add-on changes with it);
- scripts and anything else holding the old token as a bearer;
- without `FETCH_SECRET_KEY` only: every stored credential above is unreadable until re-entered (a notification channel whose URL can't be read says so in Settings: remove it and add it again; an add-on whose URL can't be read drops out of the list until it is reinstalled or the TV next syncs), and every account's two-factor sign-in secret, so those accounts sign in with a recovery code, then turn two-factor off and on again (or run `fetch reset-2fa <username>`).

### Webhook secret placement

`WEBHOOK_SECRET` can travel two ways, and they are not equally safe:

| Form | Use it when | Why |
| --- | --- | --- |
| `x-webhook-secret` header | Your media server can set custom headers — **Jellyfin can** | Headers are not part of the URL, so nothing logs them |
| `?token=` query parameter | Your media server cannot — **Plex cannot** | The URL is written to every access log on the way in |

Anything in a query string ends up in access logs in plaintext, and those logs are kept far longer than the request. Fetch redacts `token` from its own logs (`?token=REDACTED`), but a reverse proxy in front of it keeps its own copy that Fetch cannot reach. **Prefer the header wherever the sender supports it.** If both are sent, the header is what's checked; the API also logs a one-time warning per process when a webhook authenticates via the query string.

Jellyfin's Webhook plugin has a *Headers* section — add `x-webhook-secret` with your secret there and drop `token` from the URL:

```text
http://LAN-IP:7000/webhooks/jellyfin?profile=PROFILE-ID
```

Plex has no such field, so `?token=WEBHOOK_SECRET` is the only form it can send. If your proxy logs concern you, either keep the Plex webhook off the proxy entirely (point it straight at the API on your LAN) or configure the proxy to strip query strings from its access log format.

Emby posts JSON to whatever URL you give it, and takes the secret either way:

```text
http://LAN-IP:7000/webhooks/emby?token=WEBHOOK_SECRET&profile=PROFILE-ID
```

If your Emby build's webhook settings offer a custom-headers field, move the secret into `x-webhook-secret` and drop `token` from the URL, the same as on Jellyfin. Emby sends a watch when it reports `playback.stop`; its other events (`playback.start`, `item.markplayed`, the library ones) are answered `200 ignored` and recorded as nothing. An item Emby holds no IMDb id for — the usual case is a series scraped from TVDB alone — is answered `200 skipped` with `no_imdb_id`, because IMDb ids are what Fetch keys history by.

## Useful Commands

- Run apps in dev mode from root:

  ```bash
  pnpm dev
  ```

- Run builds:

  ```bash
  pnpm build
  ```

- Run typechecks:

  ```bash
  pnpm typecheck
  ```

- Push Prisma schema to DB (API package):

  ```bash
  pnpm --filter @fetch/api prisma:push
  ```

## Contributing

Want to contribute? See [CONTRIBUTING.md](CONTRIBUTING.md) for dev setup, checks to run before opening a PR, and how to report bugs. Notable changes are tracked in [CHANGELOG.md](CHANGELOG.md).

Before filing a bug, it's worth checking [docs/troubleshooting.md](docs/troubleshooting.md) — most reports turn out to be a public URL still pointing at `localhost`.

## Author

Created and maintained by [TheShield2594](https://github.com/TheShield2594).

## License

Like the rest of Fetch, the website is licensed under the
[GNU General Public License v3.0](../LICENSE). Versions published as Cataloggy
before the move were MIT-licensed, and stay available under those terms.
