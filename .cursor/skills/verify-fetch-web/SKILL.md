---
name: verify-fetch-web
description: Launch a disposable Fetch website stack (web/ — Postgres + Fastify API + Stremio addon service + React/Vite web app) and drive it in a real browser with Playwright to prove a website feature works, capturing ARIA snapshots, screenshots and API-side checks. Use when a change touches web/apps/web, web/apps/api or web/apps/addon and you need evidence from the running app rather than unit tests. Not for the Android TV app (app/) or the desktop app (desktop/).
---

# Verify the Fetch website

The repo's primary product is the Android TV app (`app/`), which needs an Android
device or emulator; this skill does not cover it. What it covers is the **Fetch
website** in `web/`: the self-hosted server people open in a browser (sign-in,
Shelf, Lists, Settings, the Stremio addon). It is the surface an agent can launch
and drive from a plain Linux box.

Everything lives in this directory:

| Path | What it is |
| --- | --- |
| `scripts/fetchctl` | Launch / doctor / seed / tear down one isolated stack (bash). |
| `scripts/web.cjs` | Playwright driver: sign in, screenshot a page, run a journey, record proof. |
| `journeys/*.cjs` | One ready-to-run journey per mapped feature. |
| `features/` | The feature map: what each feature is, how a user reaches it, what proves it. Read `features/README.md` before driving. |

All commands below run from the repo root. `F=.cursor/skills/verify-fetch-web`.

## Requirements

- Node 22.19+ and `pnpm` on `PATH` (`corepack enable`). `fetchctl up` runs
  `pnpm install --frozen-lockfile` in `web/` if `web/node_modules` is missing.
- Postgres server binaries (`initdb`, `pg_ctl`) — found under
  `/usr/lib/postgresql/*/bin`, or set `PG_BIN`. Docker is **not** used: the
  stack runs from source, so it tests the checkout, not a published image.
  As root, Postgres is run as the `postgres` user.
- `psql`, `curl`, `openssl`, `setsid`, `pgrep`.
- Playwright with Chromium, resolvable by `require("playwright")` (it is not a
  dependency of `web/`). If missing: `npm i -g playwright && npx playwright install chromium`.

## Launch

```bash
F=.cursor/skills/verify-fetch-web
RUN=$($F/scripts/fetchctl up)        # or: $F/scripts/fetchctl up my-run-id
$F/scripts/fetchctl seed "$RUN"       # creates the admin account verify / verify-pass-123
node $F/scripts/web.cjs "$RUN" signin # signs in through /signin, saves the browser session
```

`up` takes ~20 s warm (first `pnpm install` adds ~15 s). It:

1. builds `@fetch/shared` and generates the Prisma client;
2. `initdb`s a throwaway Postgres in `/tmp/fetch-verify/<RUN>/pg` on a free port;
3. applies every migration with `prisma migrate deploy` (what the `migrate` container runs);
4. starts `api` (`tsx src/index.ts`), derives `FETCH_ADDON_KEY` with the
   `fetch addon-key` CLI, starts `addon`, then the Vite dev server for `web` —
   each on a free port, each in its own process group;
5. returns only when **usable**: API `/health/ready` reports the database ok, the
   addon answers `/health`, and the page is served *and* its same-origin
   `/api` proxy reaches this run's API. It prints the `RUN` id on stdout and
   `ready: <url>` on stderr; on timeout it names the log to read.

The API runs with `FETCH_PAIRING_HUB_URL=off` and
`NOTIFICATION_CHECK_INTERVAL_SEC=0`, and with no TMDB/Trakt/Simkl/MDBList keys,
so it makes no outbound calls on its own. The one exception, for journeys that
need TMDB (`letterboxd-import`): `TMDB_API_KEY=<key> $F/scripts/fetchctl up`
passes the key to the API, which then calls `api.themoviedb.org` (reachable from
this sandbox). `doctor` prints an `info tmdb:` line saying whether a key is set.

**Seeded vs fresh.** Right after `up` the install is empty
(`/auth/status` → `setupRequired: true`) and the browser lands in the first-run
wizard — that state is what `journeys/first-run.cjs` needs, so skip `seed` for
it. Every other journey needs `seed` + `signin`. The fresh database already has
one profile, `Default`, and a Watchlist; there are no titles (adding titles needs
TMDB, see the map's baseline).

Run values (ports, URLs, `API_TOKEN`, admin credentials, evidence dir) are in
`/tmp/fetch-verify/<RUN>/run.env`; print them with `$F/scripts/fetchctl env "$RUN"`.

**Isolation.** Every run gets its own ports, Postgres data dir, browser session
and Vite cache/lock (a per-run config wrapper; without it Vite refuses a second
dev server for `web/apps/web`). Two runs side by side were tested and work; `import-setup-remote.cjs` relies on it (`OTHER_RUN=<run A> web.cjs <run B> run …`, the other run's sign-in read from its run dir).
A run uses none of the default ports 7000–7002 or 5432, so it should also sit
beside someone's own `pnpm dev` (not tested). Never
point `web.cjs` at a stack `fetchctl` did not start.

## Doctor

Read-only; run it first whenever anything looks off, and before trusting a result:

```bash
$F/scripts/fetchctl doctor "$RUN"     # exit 0 = every line "ok"
```

It checks each process group this run started is alive, Postgres answers on
the run's port, API `/health/ready` reports `database.ok`, the addon reports
`service: addon`, the web page is Fetch's, `/api/auth/status` through the web
proxy reaches *this* run's API, and `API_TOKEN` is accepted. It then prints the
setup state (`setupRequired`), the API's version and the checkout commit the run
was started from versus the current one — if they differ, or the run's commit
ends in `-dirty` and you have edited `web/` since, the `api`/`addon` servers are
running old code (they are not `--watch`ed): `down` and `up` again. The Vite web
server does hot-reload `web/apps/web/src`.

Logs: `$F/scripts/fetchctl logs "$RUN" api|addon|web|pg [lines]`.

## Drive

`web.cjs` drives Chromium against the run's website (1280×860; set
`FETCH_VERIFY_DSF=2` for screenshots a person will look at):

```bash
node $F/scripts/web.cjs "$RUN" signin                   # sign in as verify → "Default" profile
node $F/scripts/web.cjs "$RUN" shot /lists lists-page   # open signed in, save aria + png
node $F/scripts/web.cjs "$RUN" run $F/journeys/lists.cjs        # a mapped journey, signed in
node $F/scripts/web.cjs "$RUN" run $F/journeys/sign-in.cjs --fresh   # signed out, empty browser
```

Exit code 0 and a last journal line `RESULT: PASS` mean the journey's assertions
held; on failure it saves a `NN-failure` snapshot and screenshot and exits 1.

A journey is a CommonJS module:

```js
module.exports = async ({ page, ctx, env, proof, api, step, expect, outDir }) => {
  step('open /lists; click "New list"');                      // journal line: what the user did
  await page.goto("/lists");                                  // relative to the run's BASE_URL
  await page.getByRole("button", { name: "New list" }).click();
  await expect(page.getByRole("dialog", { name: "New list" })).toBeVisible();
  await proof("new-list-dialog");                             // NN-new-list-dialog.aria.txt + .png
  const lists = await api("GET", "/lists");                   // side effect, read with API_TOKEN
};
```

- `page` starts signed in (the session `signin` saved) unless `--fresh`.
  Only `signin` writes that session; journeys never replace it.
- `api(method, path, body?, token?)` calls the run's API directly with
  `API_TOKEN` (or the token you pass). Use it to **read** side effects and to set
  up preconditions another journey already proves through the UI — never to do
  the thing being verified. It returns `{status, body}` and never throws, so a
  429 or 500 looks like an empty answer.
- `must(method, path, body?, token?)` is `api()` that throws unless the answer
  is 2xx. Use it for preconditions, readbacks and cleanup, so a failed call
  fails the run instead of passing as "nothing there" or "cleaned up".
- `tidy(label, async () => …)` runs one cleanup operation in a `finally`. A
  throw inside it is logged as "cleanup FAILED" and the next operation still
  runs; the run then ends FAIL ("cleanup incomplete") without hiding the
  journey's own error. Use `must()` inside it.
- `proof(name, otherPage?)` snapshots any page, e.g. a second signed-out context.
- `env` holds the `run.env` values (`BASE_URL`, `API_URL`, `ADMIN_USER`, …);
  `outDir` is this invocation's evidence folder, for files a journey keeps
  (inputs it wrote, downloads it captured).

Handles: the website is well labelled. Use `getByRole` with accessible names —
headings (`level: 1` names the page: "Shelf", "Lists", "Settings"), regions
(`Settings` sections are regions named after the section: "Access tokens",
"Stremio addon", "Profiles"), dialogs ("New list", "Profile"), and buttons by
text. Settings sections open directly at `/settings?section=<id>` (ids are in
the sidebar links: `access-tokens`, `addon`, `profile`, `invites`, …). Two
patterns trip people up: destructive actions confirm **inline** (an `alert` or
a `group` like "Sign out?" with a second button of the same name), not in a
dialog; and after sign-in a "Who's watching?" profile picker appears before the
Shelf. To discover handles on a page not in the map, run
`node $F/scripts/web.cjs "$RUN" shot <path> probe` and read the `.aria.txt`.

**Many journeys in a row.** Every journey shares the one signed-in session, and
the API allows a signed-in browser 600 requests a minute
(`web/apps/api/src/index.ts`). Twenty journeys back to back can spend
that, and the next page shows "Slow down — too many requests in a short time"
and fails. Leave a pause between journeys, or rerun
a journey that failed that way on its own after a minute.

## Evidence

Proof goes to `<repo>/.verify-evidence/<RUN>/` (gitignored), one directory per
invocation (`lists/`, `lists-2/` on a re-run — nothing is overwritten):

- `journal.md` — run id, checkout commit, timestamp, each user action, each API
  check with its answer, and `RESULT: PASS|FAIL`.
- `NN-<name>.aria.txt` (first line is the URL) and `NN-<name>.png` per `proof()`.
- `console.log` — browser console errors/warnings, failed requests, HTTP 5xx (only
  present if there were any; read it — a passing journey with 5xx is suspect).
  Expected on this stack: `503` from `/api/trending…` and `/api/meta/…/bundle`
  (no TMDB key); `404` from `/api/ratings/<type>/<id>` when a title panel opens on
  an unrated title; and deliberate failures: `401`s from the wrong password in
  `sign-in`, the wrong PIN in `profiles` and `import-setup-pin`, the used invite in `invites`, the reload
  onto a newly PIN-protected profile in `kids-no-pin-warning`, and the `409` from
  the rename clash in `tags`, the `400` from the wrong file in `letterboxd-import`
  and the two in `imdb-simkl-import`; in `home-folders`, `503`s from
  `/api/collections/preview` and `…/watch-providers` (no TMDB key) and a `404` from opening the stopped link. In `tv-addons`, three `400`s and a `409` from
  the refused addresses. In `media-servers`, one `401` from the wrong
  Jellyfin password. Journeys that drive their own contexts
  (`account-security`) record nothing here. Anything else deserves a look.
- `logs/` — copies of the api/addon/web/pg/build/migrate logs, written by `down`.

Proof standards:

- Drive the real user path in the browser. `api()` is for reading the result and
  for preconditions, not for performing the feature.
- Capture the action and the resulting state (a `proof()` before and after), not
  only the final screen.
- Verify side effects a second way: the stored row via the API, a reload, a
  signed-out second browser, the addon service's HTTP answer, a token that stops
  working. Each journey in `journeys/` does at least one.
- No mocks inside the app: the API, database and web app are the real ones, and
  external providers (TMDB, Trakt, Plex…) are simply unconfigured. Features
  that need them are listed as unverifiable in `features/README.md`: report
  them as not verified, do not fake them.
- The one exception is a URL the user types into the app: a webhook or ntfy
  target, an OpenAI-compatible AI endpoint, an addon. The app calls whatever
  address it is given, so a local stand-in server at that address exercises
  the app's real outbound code. The stand-in proves the app's side (the request
  it sends, how it shows the answer), never the outside service's; say so in
  the step text and the feature doc. The TV client in `tv-pairing.cjs` is the
  same: it speaks the HTTP the TV app speaks.
- Do not record secrets in proof. `access-tokens.cjs` masks the token before its
  screenshot; follow that pattern for anything similar. The `.aria.txt` snapshot
  records textbox values, password fields included, so a proof taken while a
  password is typed must mask the field first (`temporary-password.cjs` does);
  2FA keys, QR codes and recovery codes too (`account-security.cjs` `mask()`).
  The Stremio addon URL (`/addon/u/<profileId>/<key>/…`) is a secret too: mask the key
  (`stremio-addon.cjs`, `tv-addons.cjs` `shot()`). So are setup-share links and their
  codes (`XXXX-XXXX-XXXX`): anyone with one can add the shared setup; `share-setup.cjs`
  and `home-folders.cjs` blank the link field and the code before any proof, and never
  `step()` them.

## Cleanup

```bash
$F/scripts/fetchctl down "$RUN"
```

Sends TERM then KILL to exactly the process groups this run recorded (never by
process name), stops its Postgres with `pg_ctl`, copies logs into the evidence
dir, and deletes `/tmp/fetch-verify/<RUN>`. Evidence in
`.verify-evidence/<RUN>/` is kept. `fetchctl list` shows runs still up. Run
`down` after failed attempts too, so they don't strand ports and processes.
