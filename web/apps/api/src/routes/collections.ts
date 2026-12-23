import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { noteCoverReferences } from "../lib/cover-images.js";
import { MetadataType, Prisma } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { refuseHelpGrant, resolveProfile, resolveProfileParam } from "../lib/profile.js";
import { validateCollections, validateSource } from "../lib/collections.js";
import { fillListNames } from "../lib/list-sources.js";
import { etagFor, parseIfMatch } from "../lib/profile-document.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { ensureFresh } from "../lib/smart-lists.js";
import { getTraktClient, isTraktConnected } from "../lib/trakt-client.js";
import { buildMetasFromIds, getCustomListMetas } from "../lib/stremio-helpers.js";
import { TMDB_ENTITY_KINDS, type TmdbCollectionSourceQuery, type TmdbEntityKind } from "../tmdb.js";
import type { StremioMetaPreview } from "../lib/types.js";
import { outboundScopeForProfile, ownerForRequest } from "../lib/integration-owner.js";
import { getRegionSetting } from "../lib/settings.js";
import { regionWatchProvidersCache } from "../lib/cache.js";
import { fetchManifest, manifestUrlForLog, normalizeManifestUrl } from "../lib/addon-manifest.js";
import { addonBase, fetchAddonCatalog } from "../lib/addon-catalog.js";
import { badgePackUrlForLog, fetchBadgePack, normalizeBadgePackUrl } from "../lib/badge-pack.js";
import { fetchHomeFoldersFile, homeFoldersUrlForLog, normalizeHomeFoldersUrl } from "../lib/home-folders-file.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireProfileId } from "../lib/request-profile.js";
import { optionalBody } from "../lib/request-schema.js";

const PREVIEW_LIMIT = 20;

type PreviewSource = Record<string, unknown> & { provider?: string };

const stremioTypeOf = (mediaType: unknown): "movie" | "series" =>
  typeof mediaType === "string" && mediaType.toUpperCase() === "TV" ? "series" : "movie";

/**
 * Stores `collections` as the version after `expected`, but only while
 * `expected` is still the one stored. Returns the new version, or null when it
 * isn't. One statement either way — a conditional update, or an insert the
 * primary key refuses a second time — as `writeProfileDocument` does it.
 */
const writeCollectionsAtVersion = async (
  profileId: string,
  collections: Prisma.InputJsonValue,
  expected: number,
  updatedAt: Date
): Promise<number | null> => {
  if (expected === 0) {
    try {
      await prisma.profileCollections.create({ data: { profileId, collections, updatedAt, version: 1 } });
      return 1;
    } catch (error) {
      if (isUniqueConstraintError(error)) return null;
      throw error;
    }
  }
  const { count } = await prisma.profileCollections.updateMany({
    where: { profileId, version: expected },
    data: { collections, updatedAt, version: expected + 1 },
  });
  return count === 1 ? expected + 1 : null;
};

/**
 * `writeCollectionsAtVersion` for the older `baseUpdatedAt` guard: stores
 * `collections` only while `base` is still the stored `updatedAt` (null: while
 * nothing is stored). Returns the new version, or null when `base` is stale.
 */
const writeCollectionsAtStamp = async (
  profileId: string,
  collections: Prisma.InputJsonValue,
  base: Date | null,
  updatedAt: Date
): Promise<number | null> => {
  if (base === null) {
    try {
      await prisma.profileCollections.create({ data: { profileId, collections, updatedAt, version: 1 } });
      return 1;
    } catch (error) {
      if (isUniqueConstraintError(error)) return null;
      throw error;
    }
  }
  try {
    const row = await prisma.profileCollections.update({
      where: { profileId, updatedAt: base },
      data: { collections, updatedAt, version: { increment: 1 } },
      select: { version: true },
    });
    return row.version;
  } catch (error) {
    if (error instanceof Prisma.PrismaClientKnownRequestError && error.code === "P2025") return null;
    throw error;
  }
};

/**
 * The Home folders document's read and save, for whichever profile the request
 * resolved: the one in `x-profile-id` (`/collections`, as the TV asks), or the
 * one in the path (`/profiles/:id/collections`, so a grown-up on the website
 * can set up a kids profile's folders without switching to it).
 */
// A website list's source is named after the list as it is now, not as it
// was when added (#997): the TV titles the row with it. The version stays
// the stored one; a rename doesn't need a save to reach the TV.
const readCollections = async (request: FastifyRequest, reply: FastifyReply) => {
  const row = await prisma.profileCollections.findUnique({ where: { profileId: requireProfileId(request) } });
  const version = row?.version ?? 0;
  reply.header("ETag", etagFor(version)).header("Cache-Control", "no-store");
  return {
    collections: await fillListNames(requireProfileId(request), (row?.collections as unknown[] | undefined) ?? []),
    updatedAt: row?.updatedAt.toISOString() ?? null,
    version,
  };
};

// Replaces the whole list, as saving does on the TV. Every save is the next
// version.
//
// A client that must not overwrite a save it hasn't seen sends `If-Match`
// with the version it last read ("0" when there was none): a mismatch is a
// 412 carrying what is there now, for it to merge with and try again. The
// check and the write are one statement, so two TVs racing on one version
// can't both win. That is what the TV and desktop apps do.
//
// Without the header the save goes through whatever is stored, which is what
// an app from before versions existed still sends. `baseUpdatedAt` is the
// older guard the website's editor used before it sent `If-Match` (a cached
// older page may still): a 409 on a mismatch, checked in the same statement
// as the write.
type CollectionsBody = { collections?: unknown; baseUpdatedAt?: unknown } | undefined;

const writeCollections = async (request: FastifyRequest<{ Body: CollectionsBody }>, reply: FastifyReply) => {
  const body = request.body ?? {};
  const result = validateCollections(body.collections);
  if (!result.ok) return reply.code(400).send({ error: result.error });

  const profileId = requireProfileId(request);
  const updatedAt = new Date();
  const collections = result.value as unknown as Prisma.InputJsonValue;
  const saved = async (version: number) => {
    // Covers kept by the website (#1647) that these folders use stay; ones they
    // no longer use start their week's grace. A failure here loses nothing: the
    // next save notes them again.
    await noteCoverReferences(profileId, result.value).catch((error: unknown) =>
      request.log.warn({ err: error }, "Couldn't note which kept folder covers are in use")
    );
    reply.header("ETag", etagFor(version));
    return { collections: result.value, updatedAt: updatedAt.toISOString(), version };
  };

  const ifMatch = parseIfMatch(request.headers["if-match"]);
  if (ifMatch === null) return reply.code(400).send({ error: "If-Match must be a version, like \"3\"" });
  if (ifMatch !== undefined) {
    const stored = await writeCollectionsAtVersion(profileId, collections, ifMatch, updatedAt);
    if (stored !== null) return saved(stored);

    const current = await prisma.profileCollections.findUnique({ where: { profileId } });
    const version = current?.version ?? 0;
    reply.header("ETag", etagFor(version));
    return reply.code(412).send({
      error: "These collections were changed somewhere else since you loaded them. Reload to see the latest.",
      code: "version_conflict",
      version,
      collections: await fillListNames(profileId, (current?.collections as unknown[] | undefined) ?? []),
      updatedAt: current?.updatedAt.toISOString() ?? null,
    });
  }

  if (typeof body.baseUpdatedAt === "string" || body.baseUpdatedAt === null) {
    // The same one-statement check-and-write as `If-Match`, on the stamp
    // instead of the version, so two saves from one stamp can't both win.
    const base = body.baseUpdatedAt === null ? null : new Date(body.baseUpdatedAt);
    if (base !== null && Number.isNaN(base.getTime())) {
      return reply.code(400).send({ error: "baseUpdatedAt must be a timestamp" });
    }
    const stored = await writeCollectionsAtStamp(profileId, collections, base, updatedAt);
    if (stored !== null) return saved(stored);

    const current = await prisma.profileCollections.findUnique({ where: { profileId } });
    return reply.code(409).send({
      error: "These collections were changed somewhere else. Reload to see the latest.",
      code: "collections_conflict",
      collections: await fillListNames(profileId, (current?.collections as unknown[] | undefined) ?? []),
      updatedAt: current?.updatedAt.toISOString() ?? null,
      version: current?.version ?? 0,
    });
  }

  const row = await prisma.profileCollections.upsert({
    where: { profileId },
    create: { profileId, collections, updatedAt, version: 1 },
    update: { collections, updatedAt, version: { increment: 1 } },
    select: { version: true },
  });
  return saved(row.version);
};


// The searches' kind and type are refused as they always were, by the enum;
// a missing one is the handler's, which says the same.
const tmdbSearchQuerySchema = {
  type: "object",
  properties: { kind: { type: "string", enum: TMDB_ENTITY_KINDS }, q: { type: "string" } },
} as const;

const watchProvidersQuerySchema = {
  type: "object",
  properties: { type: { type: "string", enum: ["movie", "tv"] } },
} as const;

// An address the server fetches. Typed only: a bad or over-long one keeps the
// handler's sentence, which says what an address should look like.
const urlBodySchema = (field: string) => ({
  type: "object",
  properties: { [field]: { type: "string" } },
});

// `source` is checked by validateSource, which names what each kind needs.
const previewBodySchema = { type: "object", properties: { source: { type: "object" } } } as const;
const collectionsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.get("/collections", readCollections);
  app.put<{ Body: CollectionsBody }>("/collections", writeCollections);

  // People, studios and film collections by name, so the builder can pick a
  // TMDB source instead of asking for its numeric id.
  app.get<{ Querystring: { kind?: TmdbEntityKind; q?: string } }>(
    "/collections/tmdb-search",
    { schema: { querystring: tmdbSearchQuerySchema }, config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const { kind } = request.query;
      if (!kind) {
        return reply.code(400).send({ error: `kind must be one of: ${TMDB_ENTITY_KINDS.join(", ")}` });
      }
      const q = request.query.q?.trim() ?? "";
      if (!q || q.length > 100) return reply.code(400).send({ error: "q is required (at most 100 characters)" });
      // No key surfaces as 503 `tmdb_not_configured` from the app's error handler.
      const tmdb = await getTmdb();
      try {
        return { results: await tmdb.searchEntities(kind, q) };
      } catch (error) {
        request.log.warn({ err: error, kind }, "TMDB entity search failed");
        return reply.code(502).send({ error: "TMDB didn't answer. Try again in a moment." });
      }
    }
  );

  // The streaming services TMDB lists for the account's region (#1283), for
  // the Discover builder's "Streaming on" and "Not on" pickers. Provider ids
  // only mean something with a `watch_region`, so the answer says which region
  // it is for, and the builder saves that with the ids.
  app.get<{ Querystring: { type?: "movie" | "tv" } }>(
    "/collections/watch-providers",
    { schema: { querystring: watchProvidersQuerySchema }, config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const { type } = request.query;
      if (!type) return reply.code(400).send({ error: "type must be one of: movie, tv" });
      const region = await getRegionSetting(await ownerForRequest(request));
      // No key surfaces as 503 `tmdb_not_configured` from the app's error handler.
      const tmdb = await getTmdb();
      const cacheKey = `${type}:${region}:${tmdb.getLanguage()}`;
      const cached = regionWatchProvidersCache.get(cacheKey);
      if (cached) return { region, providers: cached };
      try {
        const providers = await tmdb.regionWatchProviders(type, region);
        regionWatchProvidersCache.set(cacheKey, providers);
        return { region, providers };
      } catch (error) {
        request.log.warn({ err: error, type, region }, "TMDB watch provider list failed");
        return reply.code(502).send({ error: "TMDB didn't answer. Try again in a moment." });
      }
    }
  );

  // An addon's manifest, for the builder's "Addon catalog" picker. Read here
  // rather than by the browser, whose Content-Security-Policy can't name every
  // host a community addon lives on; installing an addon on the TV list
  // (`POST /profiles/:id/addons`) reads it the same way, under the same rules.
  app.post<{ Body: { manifestUrl?: string } }>(
    "/collections/addon-manifest",
    { ...optionalBody(urlBodySchema("manifestUrl")), config: { rateLimit: { max: 30, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const raw = request.body.manifestUrl;
      const base = raw !== undefined && raw.length <= 2048 ? addonBase(raw) : null;
      const manifestUrl = base ? normalizeManifestUrl(`${base}/manifest.json`) : null;
      if (!base || !manifestUrl) {
        return reply.code(400).send({ error: "That isn't an addon address. It should start with https:// (or stremio://)." });
      }
      const result = await fetchManifest(manifestUrl, await outboundScopeForProfile(requireProfileId(request)));
      if (!result.ok) {
        if (result.detail) request.log.info({ addon: manifestUrlForLog(manifestUrl), detail: result.detail }, "Addon manifest refused");
        return reply.code(400).send({ error: result.reason, code: "manifest_invalid" });
      }
      const { id, name, catalogs } = result.manifest;
      return { manifest: { id, name, transportUrl: base, catalogs } };
    }
  );

  // A stream badge pack file, fetched for the website's badge settings, which
  // parses it with the TV's rules. Through the server for the reason above.
  app.post<{ Body: { url?: string } }>(
    "/collections/badge-pack",
    { ...optionalBody(urlBodySchema("url")), config: { rateLimit: { max: 20, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const raw = request.body.url;
      const packUrl = raw !== undefined && raw.length <= 2048 ? normalizeBadgePackUrl(raw) : null;
      if (!packUrl) {
        return reply.code(400).send({ error: "That isn't a web address. It should start with https://." });
      }
      const result = await fetchBadgePack(packUrl, await outboundScopeForProfile(requireProfileId(request)));
      if (!result.ok) {
        if (result.detail) request.log.info({ pack: badgePackUrlForLog(packUrl), detail: result.detail }, "Badge pack refused");
        return reply.code(400).send({ error: result.reason, code: "badge_pack_invalid" });
      }
      return { url: packUrl, body: result.body };
    }
  );

  // A Home folders file at a web address, for the website's Import
  // (lib/home-folders-file.ts): the browser can't fetch other sites itself.
  app.post<{ Body: { url?: string } }>(
    "/collections/import-url",
    { ...optionalBody(urlBodySchema("url")), config: { rateLimit: { max: 20, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const raw = request.body.url;
      const fileUrl = raw !== undefined && raw.length <= 2048 ? normalizeHomeFoldersUrl(raw) : null;
      if (!fileUrl) {
        return reply.code(400).send({ error: "That isn't a web address. It should start with https://." });
      }
      const result = await fetchHomeFoldersFile(fileUrl, await outboundScopeForProfile(requireProfileId(request)));
      if (!result.ok) {
        if (result.detail) request.log.info({ file: homeFoldersUrlForLog(fileUrl), detail: result.detail }, "Home folders file refused");
        return reply.code(400).send({ error: result.reason, code: "home_folders_invalid" });
      }
      return { url: fileUrl, body: result.body };
    }
  );

  // The first page of one source, so the website's builder can show what a row
  // will hold before it is saved. An addon catalog is read from the address the
  // source carries (`addonUrl`): the server doesn't know the TV's addons.
  app.post<{ Body: { source?: Record<string, unknown> } }>(
    "/collections/preview",
    { ...optionalBody(previewBodySchema), config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const source = request.body.source as PreviewSource | undefined;
      const invalid = validateSource(source, "source");
      if (invalid || !source) return reply.code(400).send({ error: invalid ?? "source is required" });

      const provider = (source.provider ?? "addon").toLowerCase();
      const profileId = requireProfileId(request);

      if (provider === "fetch") {
        const list = await prisma.list.findFirst({
          where: { id: source.listId as string, profileId },
          select: { id: true, kind: true, sortMode: true, rulesResolvedAt: true },
        });
        if (!list) return reply.code(404).send({ error: "List not found" });
        // A smart list a day old is resolved first, as the TV's row of it is (#1276).
        await ensureFresh(list, request.log);
        const types: ("movie" | "series")[] =
          source.mediaType === undefined || source.mediaType === null ? ["movie", "series"] : [stremioTypeOf(source.mediaType)];
        const metas = (await Promise.all(types.map((type) => getCustomListMetas(list.id, type, PREVIEW_LIMIT, 0, list.sortMode)))).flat();
        return { metas: metas.slice(0, PREVIEW_LIMIT) };
      }

      if (provider === "tmdb") {
        // No key surfaces as 503 `tmdb_not_configured` from the app's error handler.
        const tmdb = await getTmdb();
        const query: TmdbCollectionSourceQuery = {
          sourceType: String(source.tmdbSourceType).toUpperCase() as TmdbCollectionSourceQuery["sourceType"],
          tmdbId: typeof source.tmdbId === "number" ? source.tmdbId : null,
          mediaType: typeof source.mediaType === "string" && source.mediaType.toUpperCase() === "TV" ? "TV" : "MOVIE",
          sortBy: typeof source.sortBy === "string" ? source.sortBy : null,
          filters: (source.filters as TmdbCollectionSourceQuery["filters"]) ?? null,
        };
        const results = await tmdb.collectionSourcePage(query);
        const metas: StremioMetaPreview[] = results.slice(0, PREVIEW_LIMIT).map((item) => ({
          id: item.imdbId,
          type: item.type === MetadataType.movie ? "movie" : "series",
          name: item.name,
          poster: item.poster ?? undefined,
          year: item.year ?? undefined,
          description: item.description ?? undefined,
          genres: item.genres,
          rating: item.rating ?? undefined,
        }));
        return { metas };
      }

      if (provider === "trakt") {
        // The profile's own Trakt: a list preview reads from it.
        const traktOwner = requireProfileId(request);
        if (!(await isTraktConnected(traktOwner))) {
          return reply.code(409).send({ error: "Connect Trakt in Settings to preview Trakt lists.", code: "trakt_not_connected" });
        }
        const type = stremioTypeOf(source.mediaType);
        const client = await getTraktClient(traktOwner);
        const items = await client.fetchListItemsPage(
          source.traktListId as number,
          type === "movie" ? "movie" : "show",
          request.log
        );
        const ids = items
          .map((item) => (type === "movie" ? item.movie : item.show)?.ids?.imdb)
          .filter((id): id is string => typeof id === "string" && id.startsWith("tt"))
          .slice(0, PREVIEW_LIMIT);
        return { metas: await buildMetasFromIds(ids, type) };
      }

      if (provider === "local") {
        return reply.code(422).send({ error: "This list is kept on the TV, so only the TV can show it.", code: "preview_on_tv" });
      }

      const base = typeof source.addonUrl === "string" ? addonBase(source.addonUrl) : null;
      if (!base) {
        return reply.code(422).send({
          error: "Enter the addon's manifest address to preview its catalog.",
          code: "addon_url_required",
        });
      }
      const result = await fetchAddonCatalog(
        base,
        {
          type: source.type as string,
          catalogId: source.catalogId as string,
          genre: typeof source.genre === "string" ? source.genre : null,
        },
        await outboundScopeForProfile(profileId),
        PREVIEW_LIMIT
      );
      if (!result.ok) {
        if (result.detail) {
          request.log.info({ addon: manifestUrlForLog(`${base}/manifest.json`), detail: result.detail }, "Addon catalog preview failed");
        }
        return reply.code(502).send({ error: result.reason, code: "addon_unreachable" });
      }
      return { metas: result.metas };
    }
  );
};

/**
 * `/profiles/:id/collections`: one profile's Home folders, named in the path,
 * past the same PIN gate as its addons. The website's editor uses it for a
 * profile other than the one it is open as, a kids profile above all: those
 * can't open the TV page themselves, and a grown-up shouldn't have to switch
 * into one to set up its Home. The read also lists that profile's own lists,
 * since a folder can only show lists of the profile it is on.
 *
 * Not for a helper (Ask a helper): a folder can carry an addon's address, key
 * and all, and the Help page has no use for them.
 */
export const profileCollectionsRoutes: FastifyPluginAsync = async (app) => {
  const profileGate = [resolveProfileParam, refuseHelpGrant];
  app.get("/profiles/:id/collections", { preHandler: profileGate }, async (request, reply) => {
    const doc = await readCollections(request, reply);
    const lists = await prisma.list.findMany({
      where: { profileId: requireProfileId(request), kind: { in: ["watchlist", "custom"] } },
      orderBy: [{ kind: "asc" }, { createdAt: "asc" }],
      select: { id: true, name: true, kind: true, _count: { select: { items: true } } },
    });
    return {
      ...doc,
      lists: lists.map(({ _count, ...list }) => ({ ...list, itemCount: _count.items })),
    };
  });
  app.put<{ Body: CollectionsBody }>("/profiles/:id/collections", { preHandler: profileGate }, writeCollections);
};

export default collectionsRoutes;
