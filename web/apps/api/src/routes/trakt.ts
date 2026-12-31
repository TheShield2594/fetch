import { READ_ONLY_TOKEN_RESPONSE } from "../lib/auth.js";
import { ItemType, ListItemType, MetadataType } from "@prisma/client";
import type { FastifyPluginAsync, FastifyReply, FastifyRequest, RouteHandlerMethod } from "fastify";
import { prisma } from "../lib/prisma.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { upsertMetadata } from "../lib/metadata.js";
import { upsertSeriesProgressIfNewer } from "../lib/series-progress.js";
import { getDefaultWatchlist } from "../lib/watchlist.js";
import {
  getTraktClient,
  resetTraktClient,
  pollTraktHistory,
  syncTraktPlayback,
  syncTraktWatchlist,
  computeTokenExpiresAt,
  isTraktConfigured,
  traktNeedsReconnect,
} from "../lib/trakt-client.js";
import { TRAKT_AUTH_BASE } from "../trakt.js";
import {
  importTraktCollection,
  importTraktPersonalLists,
  importTraktRatings,
} from "../lib/trakt-import.js";
import { renderOAuthHtml } from "../lib/html.js";
import { SECRET_CONTEXT, encryptSecret } from "../lib/secret-box.js";
import { OAUTH_STATE_TTL_MS, consumeOAuthState, createOAuthState } from "../lib/trakt-oauth-state.js";
import { traktRedirectUri } from "../lib/trakt-redirect-uri.js";
import { resolveProfile } from "../lib/profile.js";
import type { SeriesProgressCandidate } from "../lib/types.js";
import { requireProfileId } from "../lib/request-profile.js";
import { optionalBody, parsedFields } from "../lib/request-schema.js";

// Tighter than the global 200/min bucket, on the two routes that touch the
// OAuth state table: the callback is unauthenticated by construction (trakt.tv
// redirects a browser to it) and deletes a row per request, and each authorize
// call writes one — so this also bounds how many pending states a single client
// can pile up. Matches the limit PIN verification already uses; completing the
// linking flow takes one request, not ten.
const OAUTH_RATE_LIMIT = { config: { rateLimit: { max: 10, timeWindow: "1 minute" } } };

// The cookie that ties a callback to the browser that started its flow (see
// `lib/trakt-oauth-state.ts`). Scoped to the callback's own path — the only
// request that needs it — and as long-lived as the state it goes with. It is
// set on the authorize response, which the web app fetches with credentials,
// and read on the top-level navigation trakt.tv redirects the browser into,
// which `SameSite=Lax` allows.
const OAUTH_BROWSER_COOKIE = "fetch_trakt_oauth";

const oauthBrowserCookie = (value: string, maxAgeSec: number): string => {
  let path = "/";
  let secure = false;
  try {
    const redirect = new URL(traktRedirectUri());
    path = redirect.pathname;
    secure = redirect.protocol === "https:";
  } catch { /* an unparseable redirect URI fails at Trakt anyway; scope to the whole host */ }
  return `${OAUTH_BROWSER_COOKIE}=${value}; Max-Age=${maxAgeSec}; Path=${path}; HttpOnly; SameSite=Lax${secure ? "; Secure" : ""}`;
};

const readCookie = (header: string | undefined, name: string): string | undefined => {
  for (const part of (header ?? "").split(";")) {
    const separator = part.indexOf("=");
    if (separator !== -1 && part.slice(0, separator).trim() === name) return part.slice(separator + 1).trim();
  }
  return undefined;
};

// A full import walks the entire account and can run for minutes. Two at once
// do the same work twice against the same rows — every write is idempotent, so
// the result is correct either way, but the second run only adds contention and
// Trakt requests. A second click gets told to wait instead. Per account: one
// profile's import doesn't hold up another's.
const importsInProgress = new Set<string>();

/** The same for "Sync now": a second one would only repeat the first's work, and wait for it to do so. */
const pollsInProgress = new Set<string>();

/**
 * Refuses a second run while the profile has one going, and releases the flag
 * however the first ends — a failed import must not lock the route until restart.
 */
const runAlone = async <T>(
  running: Set<string>,
  busyMessage: string,
  request: FastifyRequest,
  reply: FastifyReply,
  work: () => Promise<T>
): Promise<T | FastifyReply> => {
  const owner = requireProfileId(request);
  if (running.has(owner)) return reply.code(409).send({ error: busyMessage });
  running.add(owner);
  try {
    return await work();
  } finally {
    running.delete(owner);
  }
};

const withImportLock =
  (handler: RouteHandlerMethod): RouteHandlerMethod =>
  function (request, reply) {
    return runAlone(importsInProgress, "A Trakt import is already running. Wait for it to finish.", request, reply, async () =>
      handler.call(this, request, reply)
    );
  };

// Each profile connects its own Trakt account, as in the TV app, so every
// route here acts on the requesting profile's. TRAKT_CLIENT_ID names the Fetch
// app to Trakt and is shared; the tokens are not.
//
// Sign-in is the Authorization Code flow with PKCE on auth.trakt.tv, as Trakt's
// API docs now require: no client secret is sent, and the code is only good
// together with the verifier minted alongside the `state`.

// `{ "full": true }` asks for a complete backfill; the body may be left out.
const pollBodySchema = {
  type: "object",
  properties: { full: { type: "boolean" } },
} as const;

const traktRoutes: FastifyPluginAsync = async (app) => {
  app.get("/trakt/status", { preHandler: resolveProfile }, async (request, reply) => {
    const token = await prisma.traktToken.findUnique({ where: { id: requireProfileId(request) } });
    const configured = isTraktConfigured();
    const redirectUri = traktRedirectUri();
    return reply.send({
      connected: !!token,
      configured,
      expiresAt: token?.expiresAt ?? null,
      // Whether Trakt refused the last token refresh. An `expiresAt` in the
      // past alone is not this: the next request renews the token.
      needsReconnect: !!token && traktNeedsReconnect(requireProfileId(request)),
      redirectUri,
    });
  });

  app.get("/trakt/oauth/authorize", { ...OAUTH_RATE_LIMIT, preHandler: resolveProfile }, async (request, reply) => {
    // A GET, but it starts connecting an account: more than reading.
    if (request.auth?.kind === "pat" && request.auth.readOnly) return reply.code(403).send(READ_ONLY_TOKEN_RESPONSE);
    const clientId = process.env.TRAKT_CLIENT_ID;
    const redirectUri = traktRedirectUri();
    if (!clientId) {
      return reply.code(500).send({ error: "TRAKT_CLIENT_ID is not configured" });
    }
    // This route is behind the API token gate, so a `state` minted here proves
    // the flow was started from Fetch itself — the callback below refuses
    // anything else.
    const { state, codeChallenge, browserNonce } = await createOAuthState(requireProfileId(request));
    reply.header("Set-Cookie", oauthBrowserCookie(browserNonce, Math.floor(OAUTH_STATE_TTL_MS / 1000)));
    const url = new URL("/oauth/authorize", TRAKT_AUTH_BASE);
    url.search = new URLSearchParams({
      response_type: "code",
      client_id: clientId,
      redirect_uri: redirectUri,
      state,
      code_challenge: codeChallenge,
      code_challenge_method: "S256",
    }).toString();
    return reply.send({ url: url.toString(), redirectUri });
  });

  type CallbackQuery = { code?: string; state?: string; error?: string; error_description?: string };
  // Declared without rules: every answer here is a page for the browser, never a JSON 400.
  const callbackOptions = {
    ...OAUTH_RATE_LIMIT,
    schema: { querystring: parsedFields("code", "state", "error", "error_description") },
  };
  app.get<{ Querystring: CallbackQuery }>("/trakt/oauth/callback", callbackOptions, async (request, reply) => {
    const { code, state, error: oauthError, error_description: oauthErrorDescription } = request.query;

    if (oauthError) {
      request.log.warn({ error: oauthError, error_description: oauthErrorDescription }, "Trakt OAuth denied");
      return reply
        .code(403)
        .type("text/html")
        .send(
          renderOAuthHtml(
            // Trakt's own description names what went wrong but not what to do
            // about it, so the next step is added here.
            `${(oauthErrorDescription ?? oauthError).trim().replace(/[.!]?$/, ".")} Start again from Settings in Fetch.`,
            "Trakt authorization failed"
          )
        );
    }

    // Checked before the code is looked at, let alone exchanged: an
    // unrecognised state means this callback was not started by this install,
    // and the code it carries belongs to someone else's Trakt account.
    // The profile that started the flow. One deleted while its owner was on
    // trakt.tv has nowhere to keep the tokens.
    // The browser also has to be the one that started the flow: a link sent
    // from one account to another, finished in the second's browser, would
    // otherwise put the second's Trakt tokens on the first's profile.
    const flow = await consumeOAuthState(state, readCookie(request.headers.cookie, OAUTH_BROWSER_COOKIE));
    if (flow) reply.header("Set-Cookie", oauthBrowserCookie("", 0));
    const owner = flow?.owner;
    const ownerGone = !!owner && !(await prisma.profile.findUnique({ where: { id: owner }, select: { id: true } }));
    if (!flow || !owner || ownerGone) {
      request.log.warn("Rejected Trakt OAuth callback with a missing, unknown or expired state");
      return reply
        .code(403)
        .type("text/html")
        .send(
          renderOAuthHtml(
            "This authorization could not be verified — it was not started from this browser on this Fetch install, or it took too long to complete. Start again from Settings.",
            "Trakt authorization failed"
          )
        );
    }

    if (!code) {
      return reply.code(400).send({ error: "Missing authorization code" });
    }

    const clientId = process.env.TRAKT_CLIENT_ID;
    const redirectUri = traktRedirectUri();

    if (!clientId) {
      return reply.code(500).send({ error: "TRAKT_CLIENT_ID is not configured" });
    }

    const tokenExchangeController = new AbortController();
    const tokenExchangeTimeout = setTimeout(() => tokenExchangeController.abort(), 30_000);

    let tokenResponse: Response;
    try {
      tokenResponse = await fetch(new URL("/oauth/token", TRAKT_AUTH_BASE), {
        method: "POST",
        headers: { "Content-Type": "application/json", "User-Agent": "Fetch/1.0" },
        signal: tokenExchangeController.signal,
        body: JSON.stringify({
          code,
          client_id: clientId,
          code_verifier: flow.codeVerifier,
          redirect_uri: redirectUri,
          grant_type: "authorization_code",
        }),
      });
    } catch (err) {
      clearTimeout(tokenExchangeTimeout);
      const detail = tokenExchangeController.signal.aborted
        ? "Trakt token exchange timed out. Please try again."
        : "Could not reach Trakt servers. Please check your network and try again.";
      request.log.error(err, "Trakt token exchange fetch failed");
      return reply.code(502).type("text/html").send(renderOAuthHtml(detail));
    }
    clearTimeout(tokenExchangeTimeout);

    if (!tokenResponse.ok) {
      const body = await tokenResponse.text();
      request.log.error({ status: tokenResponse.status, body }, "Trakt token exchange failed");
      const contentType = tokenResponse.headers.get("content-type") ?? "";
      let detail = "Trakt didn't accept the authorization code. Start again from Settings in Fetch.";
      if (!contentType.includes("json")) {
        detail =
          "Trakt's security service (Cloudflare) blocked this request before it reached Trakt's API. This is usually a temporary block on the server's outbound IP — wait a bit and try again.";
      } else if (tokenResponse.status === 401) {
        detail = "Trakt did not recognise this app. Check TRAKT_CLIENT_ID.";
      } else if (tokenResponse.status === 403) {
        detail = "Trakt redirect URI mismatch. Check TRAKT_REDIRECT_URI matches what is registered in your Trakt app settings.";
      }
      return reply.code(502).type("text/html").send(renderOAuthHtml(detail));
    }

    const tokens = (await tokenResponse.json()) as {
      access_token: string;
      refresh_token: string;
      expires_in?: number;
    };
    const expiresAt = computeTokenExpiresAt(tokens.expires_in);

    const accessToken = encryptSecret(SECRET_CONTEXT.traktAccessToken, tokens.access_token);
    const refreshToken = encryptSecret(SECRET_CONTEXT.traktRefreshToken, tokens.refresh_token);

    await prisma.traktToken.upsert({
      where: { id: owner },
      // A new sign-in, perhaps to another account: what was queued for the
      // old one is dropped rather than sent to this (lib/trakt-outbox.ts).
      update: { accessToken, refreshToken, expiresAt, connectedAt: new Date() },
      create: { id: owner, profileId: owner, accessToken, refreshToken, expiresAt },
    });

    resetTraktClient(owner);

    return reply
      .type("text/html")
      .send(renderOAuthHtml("Your Trakt account is now linked to Fetch.", "Trakt connected"));
  });

  app.post("/trakt/disconnect", { preHandler: resolveProfile }, async (request, reply) => {
    const owner = requireProfileId(request);
    await prisma.$transaction([
      prisma.traktToken.deleteMany({ where: { id: owner } }),
      prisma.traktHistoryOutbox.deleteMany({ where: { profileId: owner } }),
    ]);
    resetTraktClient(owner);
    return reply.send({ disconnected: true });
  });

  // Imports land in the profile that asked for them, from that profile's Trakt.
  app.post(
    "/trakt/import",
    { preHandler: resolveProfile },
    withImportLock(async (request, reply) => {
    let client: Awaited<ReturnType<typeof getTraktClient>>;
    try {
      client = await getTraktClient(requireProfileId(request));
    } catch (error) {
      request.log.error(error, "Trakt client initialization failed");
      return reply.code(500).send({ error: "Trakt integration is not configured" });
    }

    const [watchedMovies, watchedShows, watchlistMovies, watchlistShows] = await Promise.all([
      client.fetchWatchedMovies(request.log),
      client.fetchWatchedShows(request.log),
      client.fetchWatchlistMovies(request.log),
      client.fetchWatchlistShows(request.log),
    ]);

    const imported = {
      movies: 0,
      episodes: 0,
      watchlistMovies: 0,
      watchlistShows: 0,
      historyMovies: 0,
      historyEpisodes: 0,
      ratings: 0,
      collectionMovies: 0,
      collectionShows: 0,
      lists: 0,
      listItems: 0,
      skipped: 0,
    };
    const profileId = requireProfileId(request);
    const watchlist = await getDefaultWatchlist(profileId);

    // The complete play history, every play with its own date — not just the
    // most recent watch of each item, which is all /sync/watched reports. This
    // runs first so the watched-list pass below can tell which items it already
    // covers. It also resets the incremental poll's watermark, so the scheduled
    // poll picks up from this import rather than re-walking the same history.
    const history = await pollTraktHistory(request.log, profileId, { full: true });
    imported.historyMovies = history.importedWatchEvents.movies;
    imported.historyEpisodes = history.importedWatchEvents.episodes;

    // Everything else the account holds: ratings, the collection, and personal
    // lists. Together with the history above this is the whole of what
    // Fetch can hold from Trakt — the point being that one run is enough to
    // stop depending on Trakt, rather than history arriving here and ratings
    // staying over there.
    const [ratings, collection, lists] = await Promise.all([
      importTraktRatings(client, request.log, profileId),
      importTraktCollection(client, request.log, profileId),
      importTraktPersonalLists(client, request.log, profileId),
    ]);
    imported.ratings = ratings.movies + ratings.shows + ratings.seasons + ratings.episodes;
    imported.collectionMovies = collection.movies;
    imported.collectionShows = collection.shows;
    imported.lists = lists.lists;
    imported.listItems = lists.items;
    imported.skipped = ratings.skipped + collection.skipped + lists.skipped;

    for (const entry of watchlistMovies) {
      const imdbId = entry.movie?.ids?.imdb;
      const title = entry.movie?.title?.trim();
      if (!imdbId) continue;

      await prisma.item.upsert({
        where: { type_imdbId: { type: ItemType.movie, imdbId } },
        create: { type: ItemType.movie, imdbId, ...(title ? { title } : {}) },
        update: title ? { title } : {},
      });

      try {
        await prisma.listItem.create({ data: { listId: watchlist.id, type: ListItemType.movie, imdbId } });
        imported.watchlistMovies += 1;
      } catch (error) {
        if (!isUniqueConstraintError(error)) throw error;
      }
    }

    for (const entry of watchlistShows) {
      const imdbId = entry.show?.ids?.imdb;
      const title = entry.show?.title?.trim();
      if (!imdbId) continue;

      await prisma.item.upsert({
        where: { type_imdbId: { type: ItemType.series, imdbId } },
        create: { type: ItemType.series, imdbId, ...(title ? { title } : {}) },
        update: title ? { title } : {},
      });

      try {
        await prisma.listItem.create({ data: { listId: watchlist.id, type: ListItemType.series, imdbId } });
        imported.watchlistShows += 1;
      } catch (error) {
        if (!isUniqueConstraintError(error)) throw error;
      }
    }

    const seriesProgressByImdb = new Map<string, SeriesProgressCandidate>();

    for (const entry of watchedMovies) {
      const imdbId = entry.movie?.ids?.imdb;
      const watchedAt = entry.last_watched_at;
      if (!imdbId || !watchedAt) continue;

      // Gap-fill only. The history import above already wrote one event per
      // play, each with its own date; overwriting one of those rows with this
      // entry's aggregate play count would count the same watches twice.
      const existing = await prisma.watchEvent.findFirst({ where: { profileId, type: "movie", imdbId } });
      if (existing) continue;

      try {
        await prisma.watchEvent.create({
          data: { type: "movie", imdbId, watchedAt: new Date(watchedAt), plays: entry.plays ?? 1, profileId },
        });
      } catch (error) {
        // A concurrent writer filled the same gap — the history pass above, a
        // webhook, another import. Gap-fill only ever wanted the row to exist, so
        // losing the race is success for everything except the count: skip the
        // increment rather than claiming an import that was somebody else's.
        if (!isUniqueConstraintError(error)) throw error;
        continue;
      }
      imported.movies += 1;
    }

    for (const entry of watchedShows) {
      const seriesImdbId = entry.show?.ids?.imdb;
      if (!seriesImdbId) continue;

      for (const season of entry.seasons ?? []) {
        const seasonNumber = season.number;
        if (seasonNumber === undefined) continue;

        for (const ep of season.episodes ?? []) {
          const episodeNumber = ep.number;
          const watchedAt = ep.last_watched_at;
          if (episodeNumber === undefined || !watchedAt) continue;

          // Gap-fill only, for the same reason as the movie pass above.
          const existing = await prisma.watchEvent.findFirst({
            where: { profileId, type: "episode", seriesImdbId, season: seasonNumber, episode: episodeNumber },
          });

          if (!existing) {
            try {
              await prisma.watchEvent.create({
                data: {
                  type: "episode",
                  imdbId: seriesImdbId,
                  seriesImdbId,
                  season: seasonNumber,
                  episode: episodeNumber,
                  watchedAt: new Date(watchedAt),
                  plays: ep.plays ?? 1,
                  profileId,
                },
              });
              imported.episodes += 1;
            } catch (error) {
              // Same race as the movie pass above: the row now exists, which is
              // all gap-fill wanted, so only the count is skipped.
              if (!isUniqueConstraintError(error)) throw error;
            }
          }

          const watchedAtDate = new Date(watchedAt);
          const existingProgress = seriesProgressByImdb.get(seriesImdbId);
          if (
            !existingProgress ||
            watchedAtDate.getTime() > existingProgress.lastWatchedAt.getTime() ||
            (watchedAtDate.getTime() === existingProgress.lastWatchedAt.getTime() &&
              (seasonNumber > existingProgress.lastSeason ||
                (seasonNumber === existingProgress.lastSeason &&
                  episodeNumber > existingProgress.lastEpisode)))
          ) {
            seriesProgressByImdb.set(seriesImdbId, {
              lastSeason: seasonNumber,
              lastEpisode: episodeNumber,
              lastWatchedAt: watchedAtDate,
            });
          }
        }
      }
    }

    for (const [seriesImdbId, progress] of seriesProgressByImdb.entries()) {
      await upsertSeriesProgressIfNewer(profileId, seriesImdbId, progress);
    }

    // Every title this import touched, whatever brought it in. A film that was
    // only rated or only collected has no other reason to be fetched from TMDB,
    // and without this would show as a bare IMDb id.
    const seriesImdbIds = [
      ...new Set([
        ...watchedShows.map((e) => e.show?.ids?.imdb).filter((id): id is string => !!id),
        ...watchlistShows.map((e) => e.show?.ids?.imdb).filter((id): id is string => !!id),
        ...ratings.imdbIds.series,
        ...collection.imdbIds.series,
        ...lists.imdbIds.series,
      ]),
    ];
    const allMovieIds = [
      ...new Set([
        ...watchedMovies.map((e) => e.movie?.ids?.imdb).filter((id): id is string => !!id),
        ...watchlistMovies.map((e) => e.movie?.ids?.imdb).filter((id): id is string => !!id),
        ...ratings.imdbIds.movies,
        ...collection.imdbIds.movies,
        ...lists.imdbIds.movies,
      ]),
    ];

    // Only the titles that have no metadata row yet. Re-running an import used
    // to re-fetch every title in the library from TMDB, and this import widened
    // that set to everything rated, collected or listed — a request per title,
    // for rows that were already there.
    const [knownMovies, knownSeries] = await Promise.all([
      prisma.metadata.findMany({
        where: { type: MetadataType.movie, imdbId: { in: allMovieIds } },
        select: { imdbId: true },
      }),
      prisma.metadata.findMany({
        where: { type: MetadataType.series, imdbId: { in: seriesImdbIds } },
        select: { imdbId: true },
      }),
    ]);
    const knownMovieIds = new Set(knownMovies.map((row) => row.imdbId));
    const knownSeriesIds = new Set(knownSeries.map((row) => row.imdbId));
    const missingMovieIds = allMovieIds.filter((id) => !knownMovieIds.has(id));
    const missingSeriesIds = seriesImdbIds.filter((id) => !knownSeriesIds.has(id));

    void (async () => {
      try {
        const tmdb = await getTmdb();
        for (const id of missingMovieIds) {
          try {
            const payload = await tmdb.findByImdbId(MetadataType.movie, id);
            if (payload) await upsertMetadata(payload);
          } catch (error) {
            request.log.warn({ imdbId: id, error }, "Trakt import: movie metadata backfill failed");
          }
        }
        for (const id of missingSeriesIds) {
          try {
            const payload = await tmdb.findByImdbId(MetadataType.series, id);
            if (payload) await upsertMetadata(payload);
          } catch (error) {
            request.log.warn({ imdbId: id, error }, "Trakt import: series metadata backfill failed");
          }
        }
      } catch (error) {
        request.log.warn(error, "Trakt import: TMDB unavailable for metadata backfill");
      }
    })();

    return reply.code(200).send({ imported });
    })
  );

  // `{ "full": true }` forces a complete history backfill instead of resuming
  // from the last poll — the way to recover history an earlier windowed sync
  // never imported, without disconnecting and reconnecting the account.
  const pollOptions = { ...optionalBody(pollBodySchema), preHandler: resolveProfile };
  app.post<{ Body: { full?: boolean } }>("/trakt/poll", pollOptions, async (request, reply) =>
    runAlone(pollsInProgress, "A Trakt sync is already running. Wait for it to finish.", request, reply, async () => {
      try {
        const { full } = request.body;
        const profileId = requireProfileId(request);
        const history = await pollTraktHistory(request.log, profileId, { full: full === true });
        const watchlist = await syncTraktWatchlist(request.log, profileId);
        // History and watchlist are committed by now; resume points failing to come in is
        // reported beside them rather than turning the whole poll into a 500.
        const playback = await syncTraktPlayback(request.log, profileId).catch((error: unknown) => {
          request.log.error(error, "Trakt playback sync failed");
          return { fetched: 0, resumePoints: 0, removedFromTrakt: 0, error: "Trakt playback sync failed" };
        });
        return reply.code(200).send({ ...history, watchlist, playback });
      } catch (error) {
        request.log.error(error, "Trakt poll failed");
        return reply.code(500).send({ error: "Trakt poll failed" });
      }
    })
  );
};

export default traktRoutes;
