import { ItemType, ListItemType, ListKind, type ListSortMode, MetadataType, Prisma } from "@prisma/client";
import { isListSortMode, listItemOrderBy, MANUAL_ORDER_BY, orderedListItemKeys } from "../lib/list-sort.js";
import type { FastifyPluginAsync, FastifyReply } from "fastify";
import { prisma } from "../lib/prisma.js";
import { backfillMissingMetadata, rememberClientMetadata, syncMetadata, upsertMetadata } from "../lib/metadata.js";
import { getTmdb } from "../lib/tmdb-client.js";
import { rethrowIfTmdbNotConfigured } from "../lib/tmdb-errors.js";
import { mapWithConcurrency } from "../lib/concurrency.js";
import { CONTENT_ID_ERROR, normalizeContentId } from "../lib/content-id.js";
import { markDeprecated } from "../lib/deprecation.js";
import { isTraktConnected, pushTraktWatchlistChange } from "../lib/trakt-client.js";
import { pushWatchlistAddToTrackers } from "../lib/trackers.js";
import { resolveProfile } from "../lib/profile.js";
import {
  isListLinkProvider,
  LIST_LINK_PROVIDERS,
  type ListLinkProvider,
  linkList,
  ListLinkError,
  listLinkTargets,
  pushListLinkChange,
  pushListLinkRename,
  summarizeListLink,
  syncListLink,
  unlinkList,
} from "../lib/list-links.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { stringParams, stringQuery, uuidSchema, optionalBody, parsedFields } from "../lib/request-schema.js";
import { refuseCollaborator, requireListAccess, sharedListFor } from "../lib/list-access.js";
import { listCatalogId, listOrderFingerprint } from "@fetch/shared";
import { getAddonConfig } from "../lib/addon.js";
import { listIdsOnHome } from "../lib/collections.js";
import { listRowKey, readStoredRows } from "../lib/home-layout.js";
import { foldersUsingList, removeListSources } from "../lib/list-sources.js";
import { getProfileDocument } from "../lib/profile-document.js";
import { copyName, listSharePath } from "./shared-lists.js";
import { ensureFresh, parseSmartRules, readSmartRules, resolveSmartList, SMART_LIST_READ_ONLY } from "../lib/smart-lists.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireProfileId } from "../lib/request-profile.js";

// A page a client asks for is capped rather than rejected: an addon asking for
// more than this gets a smaller page and a cursor, which is the same shape it
// would have handled anyway.
const MAX_LIST_ITEMS_PAGE = 500;

// The list's own order — "My order" in the web app, and the order its cover and
// shared page follow: arranged rows by position, then the never-arranged ones
// newest first. Clients that page a list (the TV app, addons) show it in the
// order it arrives, so this is the order they show.
//
// Neither `position` (NULL for every never-arranged row) nor `addedAt` (a CSV or
// Trakt import stamps a whole batch with the same timestamp) is a total order,
// and a cursor over a non-total order either repeats or skips the rows that
// tie. Falling back to the rest of the unique tuple makes the order total, so a
// page boundary landing inside a tied batch resumes at exactly the row it
// stopped on.
const LIST_ITEMS_ORDER_BY = MANUAL_ORDER_BY;

type ListItemCursor = { type: ListItemType; imdbId: string };

// A description is a line or two on the list's card, not a document.
const MAX_LIST_DESCRIPTION = 280;

// A name is read whole, at a glance — on the rail, on cards, in menus — and
// the web app's field stops at the same cap. This is the backstop for any
// other client.
const MAX_LIST_NAME = 100;

// How many titles one bulk add, bulk remove or reorder may name. A whole-list
// reorder names every title, so its cap is the larger; a list longer than that
// is arranged with moves (`from`), which name only the stretch that moved. The
// web app's Select all can pick every title of a list, so it sends a bigger
// selection as several bulk calls of at most this many.
const MAX_BULK_ITEMS = 500;
const MAX_REORDER_ITEMS = 5000;

// What one paste into a list's Add dialog may hold (#1271), and how many of
// its lines are looked up on TMDB at once.
const MAX_RESOLVE_LINES = 100;
const RESOLVE_CONCURRENCY = 5;

// How many posters make a list's cover on the lists index (a 2×2 grid).
const LIST_COVER_POSTERS = 4;

type ListItemRef = { type: ListItemType; imdbId: string };

// `{ items: [{ type, imdbId }] }`, shared by the bulk remove and the reorder.
// Returns the refs, or the message for a 400. Duplicates are refused rather
// than collapsed: a reorder naming one title twice has no single answer for
// where it goes, and a client sending one has lost track of its own list.
const parseItemRefs = (body: unknown, max: number): ListItemRef[] | string => {
  const raw = body && typeof body === "object" ? (body as { items?: unknown }).items : undefined;
  if (!Array.isArray(raw) || raw.length === 0) return "items must be a non-empty array of { type, imdbId }";
  if (raw.length > max) return `items can name at most ${max} titles`;

  const refs: ListItemRef[] = [];
  const seen = new Set<string>();
  for (const entry of raw) {
    const { type, imdbId } = (entry ?? {}) as { type?: unknown; imdbId?: unknown };
    if (!Object.values(ListItemType).includes(type as ListItemType)) {
      return "each item's type must be one of: movie, series";
    }
    if (typeof imdbId !== "string" || !imdbId.trim()) return "each item needs an imdbId";
    const ref = { type: type as ListItemType, imdbId: imdbId.trim() };
    const key = `${ref.type}:${ref.imdbId}`;
    if (seen.has(key)) return `${ref.imdbId} is named more than once`;
    seen.add(key);
    refs.push(ref);
  }
  return refs;
};

type BulkAddRef = ListItemRef & { title?: string; poster?: string | null; addedAt?: Date };

// #1001: an Undo puts a title back with the addedAt it had before the
// removal, the timestamp the sort falls back to. Only a timestamp that
// parses and is not ahead of this server's clock is accepted — anything
// malformed or future is refused rather than guessed at.
const parseAddedAt = (value: unknown): Date | null | { error: string } => {
  if (value === undefined || value === null) return null;
  if (typeof value !== "string") return { error: "addedAt must be an ISO timestamp when provided" };
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) {
    return { error: "addedAt must be an ISO timestamp when provided" };
  }
  if (parsed.getTime() > Date.now()) return { error: "addedAt cannot be in the future" };
  return parsed;
};

// The body of a bulk add: like `parseItemRefs`, with ids normalized the way a
// single add normalizes them and the optional name and poster a single add takes.
const parseBulkAdd = (body: unknown): BulkAddRef[] | string => {
  const raw = body && typeof body === "object" ? (body as { items?: unknown }).items : undefined;
  if (!Array.isArray(raw) || raw.length === 0) return "items must be a non-empty array of { type, imdbId }";
  if (raw.length > MAX_BULK_ITEMS) return `items can name at most ${MAX_BULK_ITEMS} titles`;

  const refs: BulkAddRef[] = [];
  const seen = new Set<string>();
  for (const entry of raw) {
    const { type, imdbId, title, poster, addedAt } = (entry ?? {}) as Record<string, unknown>;
    if (!Object.values(ListItemType).includes(type as ListItemType)) {
      return "each item's type must be one of: movie, series";
    }
    if (typeof imdbId !== "string" || !imdbId.trim()) return "each item needs an imdbId";
    const normalized = normalizeContentId(imdbId);
    if (!normalized) return CONTENT_ID_ERROR;
    if (title !== undefined && typeof title !== "string") return "title must be a string when provided";
    if (poster !== undefined && poster !== null && typeof poster !== "string") {
      return "poster must be a string when provided";
    }
    const when = parseAddedAt(addedAt);
    if (when !== null && "error" in when) return when.error;
    const key = `${type as string}:${normalized}`;
    if (seen.has(key)) return `${normalized} is named more than once`;
    seen.add(key);
    refs.push({
      type: type as ListItemType,
      imdbId: normalized,
      ...(typeof title === "string" && title.trim() ? { title: title.trim() } : {}),
      ...(poster !== undefined ? { poster } : {}),
      ...(when !== null ? { addedAt: when } : {}),
    });
  }
  return refs;
};

// `undefined` leaves the description alone, an empty string clears it, and
// anything else is trimmed and capped.
const parseDescription = (value: unknown): string | null | undefined | { error: string } => {
  if (value === undefined) return undefined;
  if (value === null) return null;
  if (typeof value !== "string") return { error: "description must be a string" };
  const trimmed = value.trim();
  if (trimmed.length > MAX_LIST_DESCRIPTION) {
    return { error: `description can be at most ${MAX_LIST_DESCRIPTION} characters` };
  }
  return trimmed || null;
};

// Base64 keeps the cursor opaque: it is this route's ordering in disguise, and
// a client that hand-builds one is a client that breaks when the ordering
// changes.
const encodeListItemCursor = (item: ListItemCursor) =>
  Buffer.from(`${item.type}:${item.imdbId}`, "utf8").toString("base64url");

const decodeListItemCursor = (cursor: string): ListItemCursor | null => {
  // Node's base64url decoder never throws, so garbage arrives here as garbage
  // rather than as an exception — every field is checked below.
  const decoded = Buffer.from(cursor, "base64url").toString("utf8");
  const separator = decoded.indexOf(":");
  if (separator < 1) return null;

  const type = decoded.slice(0, separator);
  const imdbId = decoded.slice(separator + 1);
  if (!imdbId || !Object.values(ListItemType).includes(type as ListItemType)) return null;

  return { type: type as ListItemType, imdbId };
};

// A list's chosen art (#1006) is an https address and nothing else: the shared
// page draws it for anyone with the link.
const MAX_ART_URL = 2048;
const isHttpsUrl = (value: unknown): value is string => {
  if (typeof value !== "string" || value.length > MAX_ART_URL) return false;
  try {
    return new URL(value).protocol === "https:";
  } catch {
    return false;
  }
};

/** Whether `url` is the poster (or background) of a title in the list right now. */
const isMemberArt = async (listId: string, field: "poster" | "background", url: string): Promise<boolean> => {
  const matches = (column: Prisma.Sql) => Prisma.sql`
    SELECT 1 AS found
    FROM "ListItem" li
    JOIN "Metadata" m ON m."imdbId" = li."imdbId" AND m.type::text = li.type::text
    WHERE li."listId" = ${listId}::uuid AND ${column} = ${url}
    LIMIT 1
  `;
  const rows = await prisma.$queryRaw<{ found: number }[]>(
    matches(field === "poster" ? Prisma.sql`m.poster` : Prisma.sql`m.background`)
  );
  return rows.length > 0;
};

// How many choices the cover and backdrop pickers offer each: a grid, not the
// whole of a long list.
const MAX_ART_CHOICES = 48;

// Every item write on a smart list (#1274) is refused: its titles come from
// its rules, and the next resolve would undo the change anyway.
const refuseSmart = (reply: FastifyReply, list: { kind: ListKind }) =>
  list.kind === ListKind.smart ? reply.code(409).send({ error: SMART_LIST_READ_ONLY }) : null;

// The lists a profile makes itself: arranged among each other on the lists
// index (PUT /lists/order) and deletable like any of its own.
const OWN_LIST_KINDS = [ListKind.custom, ListKind.smart];

const ID_PARAMS = { type: "object", required: ["id"], properties: { id: uuidSchema } } as const;
const BY_ID = { schema: { params: ID_PARAMS } };

/** `:listId` as a UUID, beside the route's other params as strings. */
const listParams = (...others: string[]) => ({
  type: "object",
  required: ["listId", ...others],
  properties: {
    listId: uuidSchema,
    ...Object.fromEntries(others.map((name) => [name, { type: "string" }])),
  },
});

// The bodies' fields are parsed by the handlers, whose sentences name what each
// one needs; a missing body reads as an empty one, as it always has.
const bodyOf = (fields: string[], params?: Record<string, unknown>) =>
  optionalBody(parsedFields(...fields), params ? { params } : {});

// The same "provider must be one of: …" the handler used to send.
const providerParamsSchema = {
  type: "object",
  required: ["provider"],
  properties: { provider: { type: "string", enum: LIST_LINK_PROVIDERS } },
} as const;

const listsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  app.post<{ Body: { name?: unknown; kind?: unknown; rules?: unknown; description?: unknown } | null }>("/lists", bodyOf(["name", "kind", "rules", "description"]), async (request, reply) => {
    if (!request.body || typeof request.body !== "object") {
      return reply.code(400).send({ error: "name and kind are required" });
    }

    const body = request.body;
    if (typeof body.name !== "string" || !body.name.trim()) {
      return reply.code(400).send({ error: "name and kind are required" });
    }
    if (body.name.trim().length > MAX_LIST_NAME) {
      return reply.code(400).send({ error: `name can be at most ${MAX_LIST_NAME} characters` });
    }

    if (!Object.values(ListKind).includes(body.kind as ListKind)) {
      return reply.code(400).send({ error: "kind must be one of: watchlist, custom, collection, smart" });
    }

    // Only `custom` and `smart` can be created here. The watchlist and the collection are
    // singletons the app bootstraps for each profile — a second one of either
    // is never the default (the lookups take the oldest), so it would be a list
    // that syncs nothing and, since the delete route protects both kinds,
    // couldn't be removed again.
    if (body.kind !== ListKind.custom && body.kind !== ListKind.smart) {
      return reply.code(409).send({
        error: "Only custom and smart lists can be created; the default watchlist and collection already exist",
      });
    }
    // A smart list (#1274) is its rules; any other kind has none.
    let rules: ReturnType<typeof parseSmartRules> | undefined;
    if (body.kind === ListKind.smart) {
      rules = parseSmartRules(body.rules);
      if (typeof rules === "string") return reply.code(400).send({ error: rules });
    } else if (body.rules !== undefined) {
      return reply.code(400).send({ error: "Only smart lists have rules" });
    }

    const description = parseDescription(body.description);
    if (typeof description === "object" && description !== null) {
      return reply.code(400).send({ error: description.error });
    }

    if (rules !== undefined) {
      // No TMDB key means a smart list could never fill: refused up front as
      // 503 tmdb_not_configured by the app's error handler.
      await getTmdb();
    }

    const list = await prisma.list.create({
      data: {
        name: body.name.trim(),
        kind: body.kind as ListKind,
        profileId: requireProfileId(request),
        ...(description !== undefined ? { description } : {}),
        ...(rules !== undefined ? { rules: rules as Prisma.InputJsonObject } : {}),
      },
    });

    if (list.kind === ListKind.smart) {
      // Filled before the answer, so the page opens it full. A TMDB failure
      // still answers 201: the list exists, and its first read tries again.
      try {
        await resolveSmartList(list.id, request.log);
      } catch (error) {
        request.log.warn({ err: error, listId: list.id }, "Resolving a new smart list failed; its first read retries");
      }
      const [resolved, itemCount] = await Promise.all([
        prisma.list.findUnique({ where: { id: list.id } }),
        prisma.listItem.count({ where: { listId: list.id } }),
      ]);
      return reply.code(201).send({ list: { ...(resolved ?? list), itemCount } });
    }

    return reply.code(201).send({ list: { ...list, itemCount: 0 } });
  });

  // `?fields=summary` leaves out the covers: every title panel, the rail, the
  // Search page and Home folders want only each list's id, name and kind, and
  // the cover query ranks every item of every list the profile has. The lists
  // index, the one page that draws covers, asks without it. A summary still
  // carries `covers` (empty) so the shape is the same either way.
  app.get<{ Querystring: { fields?: string } }>("/lists", { schema: { querystring: stringQuery("fields") } }, async (request, reply) => {
    const { fields } = request.query ?? {};
    if (fields !== undefined && fields !== "summary") {
      return reply.code(400).send({ error: "fields must be: summary" });
    }
    const withCovers = fields !== "summary";
    const profileId = requireProfileId(request);
    const [lists, coverRows, collectionsRow, addonConfig, traktConnected] = await Promise.all([
      prisma.list.findMany({
        where: { profileId: requireProfileId(request) },
        // The profile's own order (#1005): arranged lists first, then the
        // rest (the watchlist, the collection and anything never arranged)
        // in creation order, as every list was served before. The id breaks a
        // tie between two lists made in the same instant.
        orderBy: [{ position: { sort: "asc", nulls: "last" } }, { createdAt: "asc" }, { id: "asc" }],
        include: { _count: { select: { items: true } }, link: true },
      }),
      // Every list's cover in one query rather than one per list: the first
      // few items with a poster, in the list's manual order (arranged rows by
      // position, then the never-arranged ones newest first — the same order
      // "My order" shows). Titles still waiting on their metadata row have no
      // poster to give and are skipped, so a cover fills from the next ones.
      // The two enums are distinct Postgres types, hence the text casts.
      !withCovers
        ? Promise.resolve<{ listId: string; poster: string }[]>([])
        : prisma.$queryRaw<{ listId: string; poster: string }[]>(Prisma.sql`
        SELECT ranked."listId", ranked.poster
        FROM (
          SELECT li."listId", m.poster,
                 ROW_NUMBER() OVER (
                   PARTITION BY li."listId"
                   ORDER BY li.position ASC NULLS LAST, li."addedAt" DESC, li.type ASC, li."imdbId" ASC
                 ) AS rn
          FROM "ListItem" li
          JOIN "List" l ON l.id = li."listId"
          JOIN "Metadata" m ON m."imdbId" = li."imdbId" AND m.type::text = li.type::text
          WHERE l."profileId" = ${requireProfileId(request)}::uuid
            AND m.poster IS NOT NULL
        ) ranked
        WHERE ranked.rn <= ${LIST_COVER_POSTERS}
        ORDER BY ranked."listId", ranked.rn
      `),
      // Where each list shows on the TV, for the index's badges: two single-row
      // reads here rather than two more requests from the page.
      withCovers ? prisma.profileCollections.findUnique({ where: { profileId }, select: { collections: true } }) : null,
      withCovers ? getAddonConfig(profileId) : null,
      // Every watchlist add and remove is pushed to Trakt while it is connected
      // (pushTraktWatchlistChange), which the watchlist's page says (#1280).
      isTraktConnected(profileId),
    ]);
    const onHome = listIdsOnHome(collectionsRow?.collections);
    const inStremio = new Set(addonConfig?.enabledCatalogs ?? []);

    const covers = new Map<string, string[]>();
    for (const row of coverRows) {
      const posters = covers.get(row.listId);
      if (posters) posters.push(row.poster);
      else covers.set(row.listId, [row.poster]);
    }

    return {
      lists: lists.map((list) => ({
        id: list.id,
        name: list.name,
        description: list.description ?? null,
        kind: list.kind,
        // How every reader sorts it: the list view, the TV row, Stremio (#1190).
        sortMode: list.sortMode,
        // Numbered in My order on the list view and the shared page (#1268).
        ranked: list.ranked,
        // A smart list's rules and when they last filled it (#1274).
        ...(list.kind === ListKind.smart
          ? { rules: readSmartRules(list.rules), rulesResolvedAt: list.rulesResolvedAt ?? null }
          : {}),
        // Its place among the profile's lists (#1005); null until arranged.
        position: list.position ?? null,
        createdAt: list.createdAt,
        itemCount: list._count.items,
        covers: covers.get(list.id) ?? [],
        // The chosen cover and backdrop (#1006); null is automatic.
        coverUrl: list.coverUrl ?? null,
        backdropUrl: list.backdropUrl ?? null,
        link: summarizeListLink(list.link),
        // The read-only link to this list while it is shared; null otherwise.
        sharePath: listSharePath(list.id, list.shareGeneration),
        // The watchlist only: whether it is kept in step with the Trakt watchlist.
        ...(list.kind === ListKind.watchlist ? { traktMirror: traktConnected } : {}),
        // Only with covers: a summary that said "false" would be guessing.
        ...(withCovers
          ? { onTvHome: onHome.has(list.id), stremioCatalog: inStremio.has(listCatalogId(list.id)) }
          : {}),
      })),
    };
  });

  // The order of the profile's own lists (#1005): `{ ids }`, custom list ids
  // in the order they should appear. They get positions 0..n-1 and any custom
  // list left out goes back to unarranged (NULL), which sorts after them. The
  // watchlist and the collection are not ordered here: every client puts them
  // first. An id that isn't one of this profile's custom lists refuses the
  // whole order rather than applying part of it.
  app.put<{ Body: { ids?: unknown } | null }>("/lists/order", bodyOf(["ids"]), async (request, reply) => {
    const raw = request.body && typeof request.body === "object" ? request.body.ids : undefined;
    if (!Array.isArray(raw) || raw.some((id) => typeof id !== "string" || !UUID_V4_PATTERN.test(id))) {
      return reply.code(400).send({ error: "ids must be an array of list ids" });
    }
    const ids = raw as string[];
    if (new Set(ids).size !== ids.length) {
      return reply.code(400).send({ error: "ids names a list more than once" });
    }
    const profileId = requireProfileId(request);

    const owned = await prisma.list.findMany({
      where: { profileId, kind: { in: OWN_LIST_KINDS } },
      select: { id: true },
    });
    const ownedIds = new Set(owned.map((list) => list.id));
    const stranger = ids.find((id) => !ownedIds.has(id));
    if (stranger) {
      return reply.code(400).send({ error: `${stranger} isn't one of this profile's custom lists` });
    }

    // One transaction, so a reader never sees half an order. A profile has
    // tens of lists, not thousands, so an update per list is fine.
    await prisma.$transaction(async (tx) => {
      await tx.list.updateMany({
        where: { profileId, kind: { in: OWN_LIST_KINDS }, id: { notIn: ids } },
        data: { position: null },
      });
      for (const [position, id] of ids.entries()) {
        await tx.list.updateMany({ where: { id, profileId }, data: { position } });
      }
    });

    return reply.code(204).send();
  });

  // ─── Linking a custom list to a Trakt or MDBList list, or a public TMDB one (lib/list-links.ts) ───

  // Errors from the service itself (a Trakt outage, an expired MDBList token)
  // are a bad gateway rather than a 500: nothing is wrong with this server.
  const sendLinkError = (reply: FastifyReply, error: unknown) => {
    if (error instanceof ListLinkError) return reply.code(error.status).send({ error: error.message });
    return reply.code(502).send({ error: error instanceof Error ? error.message : "The service didn't answer" });
  };

  const linkTargetOptions = { schema: { params: providerParamsSchema } };
  app.get<{ Params: { provider: ListLinkProvider } }>("/lists/link-targets/:provider", linkTargetOptions, async (request, reply) => {
    try {
      return { lists: await listLinkTargets(requireProfileId(request), request.params.provider, request.log) };
    } catch (error) {
      return sendLinkError(reply, error);
    }
  });

  app.put<{ Params: { id: string }; Body: { provider?: unknown; remoteId?: unknown } | undefined }>("/lists/:id/link", bodyOf(["provider", "remoteId"], ID_PARAMS), async (request, reply) => {
    const body = request.body ?? {};
    if (!isListLinkProvider(body.provider)) {
      return reply.code(400).send({ error: `provider must be one of: ${LIST_LINK_PROVIDERS.join(", ")}` });
    }
    if (typeof body.remoteId !== "string" || !body.remoteId.trim()) {
      return reply.code(400).send({
        error: 'remoteId is required: a list id, "new" to create one, or for TMDB a list link or number',
      });
    }
    // Linking is the owner's alone (#1016).
    if (await refuseCollaborator(reply, request.params.id, requireProfileId(request))) return reply;
    try {
      const { link, sync } = await linkList(
        requireProfileId(request),
        request.params.id,
        body.provider,
        body.remoteId.trim(),
        request.log
      );
      return { link: summarizeListLink(await prisma.listLink.findUnique({ where: { id: link.id } })), sync };
    } catch (error) {
      return sendLinkError(reply, error);
    }
  });

  // Unlinking leaves both lists exactly as they are.
  app.delete<{ Params: { id: string } }>("/lists/:id/link", BY_ID, async (request, reply) => {
    if (await refuseCollaborator(reply, request.params.id, requireProfileId(request))) return reply;
    const removed = await unlinkList(requireProfileId(request), request.params.id);
    if (!removed) return reply.code(404).send({ error: "This list isn't linked" });
    return reply.code(204).send();
  });

  app.post<{ Params: { id: string } }>("/lists/:id/link/sync", BY_ID, async (request, reply) => {
    const link = await prisma.listLink.findFirst({ where: { listId: request.params.id, profileId: requireProfileId(request) } });
    if (!link) {
      if (await refuseCollaborator(reply, request.params.id, requireProfileId(request))) return reply;
      return reply.code(404).send({ error: "This list isn't linked" });
    }
    try {
      const sync = await syncListLink(link, request.log);
      return { link: summarizeListLink(await prisma.listLink.findUnique({ where: { id: link.id } })), sync };
    } catch (error) {
      return sendLinkError(reply, error);
    }
  });

  app.delete<{ Params: { id: string } }>("/lists/:id", BY_ID, async (request, reply) => {
    // The owner's alone (#1016): a collaborator can leave the list, not delete it.
    const found = await requireListAccess(reply, request.params.id, requireProfileId(request), "owner");
    if (!found) return reply;
    const { list } = found;

    // The default lists are find-or-create, so losing one doesn't break the app
    // — but ListItem cascades on the list, so the delete takes every item in it
    // and nothing brings those back. The web UI only offers delete on custom
    // lists; this makes a direct API call agree with it.
    //
    // Guarded per row rather than per kind: an install can already hold a second
    // watchlist — from the lookup that used to key on the name too, or from a
    // POST made before that route was closed — and protecting the kind would
    // leave that duplicate permanently stuck, syncing nothing and impossible to
    // remove. The default is the oldest row of its kind, which is what
    // getDefaultWatchlist/getDefaultCollection resolve to; the lookup is
    // repeated here rather than called, since those two create a row when they
    // find none and a delete has no business doing that.
    if (list.kind === ListKind.watchlist || list.kind === ListKind.collection) {
      const defaultForKind = await prisma.list.findFirst({
        where: { kind: list.kind, profileId: requireProfileId(request) },
        orderBy: { createdAt: "asc" },
      });

      if (defaultForKind?.id === list.id) {
        return reply.code(409).send({
          error:
            list.kind === ListKind.watchlist
              ? "The default watchlist can't be deleted"
              : "The default collection can't be deleted",
        });
      }
    }

    // A linked list's link goes with it (it cascades); the list on Trakt or
    // MDBList is left alone. Deleting on one side never deletes the other.
    //
    // Home folders that take titles from it lose that source in the same
    // transaction (#997): left in, a TV draws the row and can only say the
    // list is missing. The folder stays, with whatever else it holds. Its
    // Home row (`list:<id>`) and its Stremio catalog need nothing here: both
    // are dropped on read once the list is gone.
    await prisma.$transaction(async (tx) => {
      await removeListSources(tx, requireProfileId(request), list.id);
      await tx.list.delete({ where: { id: list.id } });
    });

    return reply.code(204).send();
  });

  // What deleting a list takes with it beyond its titles, for the
  // confirmation to say so (#997): the Home folders it fills, whether it is a
  // row on the TV's Home, a catalog in Stremio, and whether a link to it is
  // out.
  app.get<{ Params: { id: string } }>("/lists/:id/uses", BY_ID, async (request, reply) => {
    const profileId = requireProfileId(request);
    // About the owner's TV and Stremio, so the owner's alone (#1016).
    const found = await requireListAccess(reply, request.params.id, profileId, "owner");
    if (!found) return reply;
    const { list } = found;

    const [collections, layout, addonConfig] = await Promise.all([
      prisma.profileCollections.findUnique({ where: { profileId }, select: { collections: true } }),
      getProfileDocument(profileId, "home-layout"),
      getAddonConfig(profileId),
    ]);
    // Every list is on Home unless it was hidden there: the layout adds the
    // ones not arranged yet at the end, shown.
    const placed = readStoredRows(layout?.document ?? null).find((row) => row.key === listRowKey(list.id));
    return {
      homeFolders: foldersUsingList(collections?.collections ?? [], list.id),
      homeRow: placed ? !placed.hidden : true,
      stremioCatalog: addonConfig.enabledCatalogs.includes(listCatalogId(list.id)),
      shared: listSharePath(list.id, list.shareGeneration) !== null,
    };
  });

  // A copy of one of the profile's lists (#1263), of any kind, so the
  // watchlist can be copied into a list of its own. The copy is a plain custom
  // list named "Copy of <name>" (cut to the name cap, #1000, and numbered if
  // that name is taken) with the source's description, sort, ranking, cover
  // and backdrop, and every title with its addedAt and its place in My order.
  // Never the source's Trakt or MDBList link, its share link, or the places it
  // shows up (a Home folder, its TV row, a Stremio catalog): those are about
  // the source list.
  app.post<{ Params: { id: string } }>("/lists/:id/duplicate", BY_ID, async (request, reply) => {
    const profileId = requireProfileId(request);
    const sourceSelect = {
      name: true,
      description: true,
      sortMode: true,
      ranked: true,
      coverUrl: true,
      backdropUrl: true,
      items: { select: { type: true, imdbId: true, addedAt: true, position: true } },
    } satisfies Prisma.ListSelect;
    // The profile's own list, or one shared with it (#1016): a collaborator
    // can keep a copy of their own, as anyone with a public link can.
    const source =
      (await prisma.list.findFirst({ where: { id: request.params.id, profileId }, select: sourceSelect })) ??
      ((await sharedListFor(request.params.id, profileId))
        ? await prisma.list.findUnique({ where: { id: request.params.id }, select: sourceSelect })
        : null);
    if (!source) return reply.code(404).send({ error: "List not found" });

    const list = await prisma.$transaction(async (tx) => {
      const taken = await tx.list.findMany({ where: { profileId }, select: { name: true } });
      const created = await tx.list.create({
        data: {
          name: copyName(`Copy of ${source.name.trim()}`, taken.map((row) => row.name)),
          kind: ListKind.custom,
          profileId,
          sortMode: source.sortMode,
          ranked: source.ranked,
          ...(source.description ? { description: source.description } : {}),
          ...(source.coverUrl ? { coverUrl: source.coverUrl } : {}),
          ...(source.backdropUrl ? { backdropUrl: source.backdropUrl } : {}),
        },
      });
      if (source.items.length > 0) {
        await tx.listItem.createMany({
          data: source.items.map((item) => ({
            listId: created.id,
            type: item.type,
            imdbId: item.imdbId,
            addedAt: item.addedAt,
            position: item.position,
          })),
          skipDuplicates: true,
        });
      }
      return created;
    });

    // The shape GET /lists gives each list, so the page can open it at once.
    return reply.code(201).send({
      list: {
        id: list.id,
        name: list.name,
        description: list.description ?? null,
        kind: list.kind,
        sortMode: list.sortMode,
        ranked: list.ranked,
        position: list.position ?? null,
        createdAt: list.createdAt,
        itemCount: source.items.length,
        covers: [],
        coverUrl: list.coverUrl ?? null,
        backdropUrl: list.backdropUrl ?? null,
        link: null,
        sharePath: null,
      },
    });
  });

  // What the cover and backdrop pickers offer (#1006): the posters and the
  // backgrounds of the list's titles, in the list's own manual order, each
  // with the title's name for its label. Only https art, the only kind
  // PATCH accepts, and one choice per address.
  app.get<{ Params: { id: string } }>("/lists/:id/art", BY_ID, async (request, reply) => {
    // For the cover and backdrop pickers, which only the owner has (#1016).
    const found = await requireListAccess(reply, request.params.id, requireProfileId(request), "owner");
    if (!found) return reply;
    const { list } = found;

    const rows = await prisma.$queryRaw<{ name: string; poster: string | null; background: string | null }[]>(Prisma.sql`
      SELECT m.name, m.poster, m.background
      FROM "ListItem" li
      JOIN "Metadata" m ON m."imdbId" = li."imdbId" AND m.type::text = li.type::text
      WHERE li."listId" = ${list.id}::uuid
        AND (m.poster IS NOT NULL OR m.background IS NOT NULL)
      ORDER BY li.position ASC NULLS LAST, li."addedAt" DESC, li.type ASC, li."imdbId" ASC
      LIMIT ${MAX_ART_CHOICES * 4}
    `);
    const pick = (field: "poster" | "background") => {
      const seen = new Set<string>();
      const choices: { url: string; name: string }[] = [];
      for (const row of rows) {
        const url = row[field];
        if (!isHttpsUrl(url) || seen.has(url)) continue;
        seen.add(url);
        choices.push({ url, name: row.name });
        if (choices.length === MAX_ART_CHOICES) break;
      }
      return choices;
    };
    return { posters: pick("poster"), backdrops: pick("background") };
  });

  const EDIT_OPTIONS = bodyOf(
    ["name", "description", "sortMode", "ranked", "coverUrl", "backdropUrl", "rules"],
    ID_PARAMS
  );
  type EditListBody = {
    name?: unknown;
    description?: unknown;
    sortMode?: unknown;
    ranked?: unknown;
    coverUrl?: unknown;
    backdropUrl?: unknown;
    rules?: unknown;
  } | null;
  app.patch<{ Params: { id: string }; Body: EditListBody }>("/lists/:id", EDIT_OPTIONS, async (request, reply) => {
    const required = "name, description, sortMode, ranked, coverUrl, backdropUrl or rules is required";
    if (!request.body || typeof request.body !== "object") {
      return reply.code(400).send({ error: required });
    }

    // Any field on its own is an edit; none is a mistake. A name, when sent,
    // still has to be a real one — a list can't be renamed to nothing.
    const body = request.body;
    if (
      body.rules === undefined &&
      body.name === undefined &&
      body.description === undefined &&
      body.sortMode === undefined &&
      body.ranked === undefined &&
      body.coverUrl === undefined &&
      body.backdropUrl === undefined
    ) {
      return reply.code(400).send({ error: required });
    }
    // The chosen art (#1006): a URL, or null for automatic. Whether it is a
    // member's is checked once the list is found.
    for (const field of ["coverUrl", "backdropUrl"] as const) {
      const value = body[field];
      if (value !== undefined && value !== null && !isHttpsUrl(value)) {
        return reply.code(400).send({ error: `${field} must be an https URL or null` });
      }
    }
    // The list's sort (#1190): every reader of the list serves it this way.
    if (body.sortMode !== undefined && !isListSortMode(body.sortMode)) {
      return reply.code(400).send({ error: "sortMode must be one of: manual, added, name, year, rating" });
    }
    const sortMode = body.sortMode;
    // Numbered in its own order (#1268).
    if (body.ranked !== undefined && typeof body.ranked !== "boolean") {
      return reply.code(400).send({ error: "ranked must be a boolean" });
    }
    const ranked = body.ranked;
    if (body.name !== undefined && (typeof body.name !== "string" || !body.name.trim())) {
      return reply.code(400).send({ error: "name is required" });
    }
    if (typeof body.name === "string" && body.name.trim().length > MAX_LIST_NAME) {
      return reply.code(400).send({ error: `name can be at most ${MAX_LIST_NAME} characters` });
    }
    const description = parseDescription(body.description);
    if (typeof description === "object" && description !== null) {
      return reply.code(400).send({ error: description.error });
    }

    // Its name, description, sort and art are the owner's alone (#1016).
    const found = await requireListAccess(reply, request.params.id, requireProfileId(request), "owner");
    if (!found) return reply;
    const { list } = found;

    // A smart list's rules (#1274), resolved again at once; no other kind has any.
    let rules: ReturnType<typeof parseSmartRules> | undefined;
    if (body.rules !== undefined) {
      if (list.kind !== ListKind.smart) return reply.code(409).send({ error: "Only smart lists have rules" });
      rules = parseSmartRules(body.rules);
      if (typeof rules === "string") return reply.code(400).send({ error: rules });
    }

    // Only the art of a title in the list: its poster for the cover, its
    // background for the backdrop. Anything else (another list's title, a
    // URL from elsewhere) is refused, so the shared page only ever shows art
    // the list itself holds.
    const coverUrl = body.coverUrl as string | null | undefined;
    const backdropUrl = body.backdropUrl as string | null | undefined;
    if (typeof coverUrl === "string" && !(await isMemberArt(list.id, "poster", coverUrl))) {
      return reply.code(400).send({ error: "coverUrl must be the poster of a title in this list" });
    }
    if (typeof backdropUrl === "string" && !(await isMemberArt(list.id, "background", backdropUrl))) {
      return reply.code(400).send({ error: "backdropUrl must be the background of a title in this list" });
    }

    const name = typeof body.name === "string" ? body.name.trim() : undefined;
    const updated = await prisma.list.update({
      where: { id: list.id },
      data: {
        ...(name !== undefined ? { name } : {}),
        ...(description !== undefined ? { description } : {}),
        ...(sortMode !== undefined ? { sortMode } : {}),
        ...(ranked !== undefined ? { ranked } : {}),
        ...(coverUrl !== undefined ? { coverUrl } : {}),
        ...(backdropUrl !== undefined ? { backdropUrl } : {}),
        ...(rules !== undefined ? { rules: rules as Prisma.InputJsonObject, rulesResolvedAt: null } : {}),
      },
    });
    if (rules !== undefined) {
      // New rules, new titles, before the answer. A failure keeps the old
      // titles; rulesResolvedAt stays null, so the next read tries again.
      try {
        await resolveSmartList(list.id, request.log);
      } catch (error) {
        request.log.warn({ err: error, listId: list.id }, "Resolving a smart list's new rules failed; its next read retries");
      }
      return { list: (await prisma.list.findUnique({ where: { id: list.id } })) ?? updated };
    }
    // Only a rename travels to a linked list; Trakt and MDBList descriptions
    // are theirs to keep.
    if (list.kind === ListKind.custom && name !== undefined && name !== list.name) {
      void pushListLinkRename(list.id, updated.name, request.log);
    }

    return { list: updated };
  });

  // The list's manual order. The body names items in the order they should
  // appear; they get positions 0..n-1 and every item it leaves out goes back
  // to "never arranged" (NULL), which sorts after them. In practice the web
  // app always sends the whole list. Every named item has to be in the list —
  // a stale client reordering a title someone else removed is told so rather
  // than having its order quietly half-applied.
  //
  // Items added after an arrangement get no position (POST below leaves it
  // NULL), so they land after the arranged ones, newest first, until the list
  // is arranged again.
  //
  // `expected` (#1394), optional with a whole order or a move: the
  // `listOrderFingerprint` of the order the request was based on (the whole
  // manual order, or for a move the stretch it names as it was before the
  // move). When the list's order isn't that any more, someone else arranged
  // it in between, and the request is refused with a 409 instead of putting
  // their order back. Without it, a request behaves as it always has.
  //
  // `append: true` (#1394) puts the named titles that are still unarranged
  // after the arranged ones, in the order given. It is how a merge places its
  // new titles in an arranged list: any number of them, a call per
  // MAX_REORDER_ITEMS. It never restates anyone else's order: a named title
  // that has been given a place since (another tab arranged the list with it)
  // keeps that place, one that has left the list is skipped, and the list's
  // other unarranged titles stay unarranged, so the next call's titles are
  // still there to place.
  // Every title of the list at its index in `ordered`, in one UPDATE. The
  // values go as three arrays rather than a VALUES row per title: a bound
  // parameter per value would hit Postgres's 65,535 limit on a large list.
  // Takes the List row's lock for the rest of the transaction: reorders of
  // one list run one at a time (#1016).
  const lockList = (db: Prisma.TransactionClient, listId: string) =>
    db.$queryRaw(Prisma.sql`SELECT 1 FROM "List" WHERE id = ${listId}::uuid FOR UPDATE`);
  const writePositions = (db: Prisma.TransactionClient, listId: string, ordered: readonly ListItemRef[]) =>
    db.$executeRaw(Prisma.sql`
      UPDATE "ListItem" li
      SET position = v.position
      FROM unnest(
        ${ordered.map((ref) => ref.type)}::text[],
        ${ordered.map((ref) => ref.imdbId)}::text[],
        ${ordered.map((_, position) => position)}::int[]
      ) AS v(type, "imdbId", position)
      WHERE li."listId" = ${listId}::uuid
        AND li.type::text = v.type
        AND li."imdbId" = v."imdbId"
    `);

  const REORDER_OPTIONS = bodyOf(["items", "from", "expected", "append"], ID_PARAMS);
  app.put<{ Params: { id: string }; Body: { from?: unknown; expected?: unknown; append?: unknown } | null }>("/lists/:id/order", REORDER_OPTIONS, async (request, reply) => {
    const refs = parseItemRefs(request.body, MAX_REORDER_ITEMS);
    if (typeof refs === "string") return reply.code(400).send({ error: refs });
    const { from, expected, append } = request.body ?? {};
    if (from !== undefined && !(typeof from === "number" && Number.isInteger(from) && from >= 0)) {
      return reply.code(400).send({ error: "from must be a non-negative integer" });
    }
    if (expected !== undefined && (typeof expected !== "string" || !expected)) {
      return reply.code(400).send({ error: "expected must be a non-empty string" });
    }
    if (append !== undefined && typeof append !== "boolean") {
      return reply.code(400).send({ error: "append must be a boolean" });
    }
    if (append && (from !== undefined || expected !== undefined)) {
      return reply.code(400).send({ error: "append can't be combined with from or expected" });
    }

    // Arranging is an edit: the owner, or a profile it is shared with to edit (#1016).
    const found = await requireListAccess(reply, request.params.id, requireProfileId(request), "edit");
    if (!found) return reply;
    const { list } = found;
    if (refuseSmart(reply, list)) return reply;
    const keyOf = (ref: ListItemRef) => `${ref.type}:${ref.imdbId}`;
    const readOrder = (db: Prisma.TransactionClient) =>
      db.listItem.findMany({
        where: { listId: list.id },
        orderBy: LIST_ITEMS_ORDER_BY,
        select: { type: true, imdbId: true },
      });
    const changed = () => reply.code(409).send({ error: "The list changed; reload it and arrange again" });

    if (append) {
      await prisma.$transaction(async (tx) => {
        await lockList(tx, list.id);
        const current = await tx.listItem.findMany({
          where: { listId: list.id },
          orderBy: LIST_ITEMS_ORDER_BY,
          select: { type: true, imdbId: true, position: true },
        });
        const arranged = current.filter((item) => item.position !== null);
        const unarranged = new Set(current.filter((item) => item.position === null).map(keyOf));
        const placed = refs.filter((ref) => unarranged.has(keyOf(ref)));
        // Only the arranged titles and the ones placed now are written; the
        // rest keep their NULL.
        if (placed.length > 0) await writePositions(tx, list.id, [...arranged, ...placed]);
      });
      return reply.code(204).send();
    }

    // `from` is a move rather than a whole order: `items` is the stretch of
    // the current manual order starting at `from`, rearranged, and everything
    // outside it stays where it is. A move only touches the titles between
    // where one left and where it landed, so a list of any size saves with a
    // body the size of the change rather than of the list.
    //
    // The read, the check and the write run under a row lock on the List, so
    // two moves of one list (the owner and an editor, or two tabs) take turns:
    // the second reads the order the first wrote and moves within it, rather
    // than both reading the same order and the later write undoing the
    // earlier move (#1016).
    if (typeof from === "number") {
      const moved = await prisma.$transaction(async (tx) => {
        await lockList(tx, list.id);
        const current = await readOrder(tx);
        const segment = current.slice(from, from + refs.length);
        // The same titles in another order: another tab arranged this
        // stretch after the caller read it (#1394).
        if (expected !== undefined && listOrderFingerprint(segment) !== expected) return false;
        const segmentKeys = new Set(segment.map(keyOf));
        if (segment.length !== refs.length || refs.some((ref) => !segmentKeys.has(keyOf(ref)))) {
          return false;
        }
        const ordered = [...current.slice(0, from), ...refs, ...current.slice(from + refs.length)];
        await writePositions(tx, list.id, ordered);
        return true;
      });
      if (!moved) {
        // The list moved under the caller (another tab, a sync): its stretch
        // no longer holds these titles, or not in the order it read.
        return changed();
      }
      return reply.code(204).send();
    }

    if (expected !== undefined) {
      // A whole order based on one the caller read: checked and written under
      // the list's lock, so nothing lands between the check and the write.
      const outcome = await prisma.$transaction(async (tx) => {
        await lockList(tx, list.id);
        const current = await readOrder(tx);
        if (listOrderFingerprint(current) !== expected) return "changed" as const;
        const inList = new Set(current.map(keyOf));
        const stranger = refs.find((ref) => !inList.has(keyOf(ref)));
        if (stranger) return stranger;
        // As without `expected`: anything the body leaves out goes back to
        // never arranged, and the named titles take 0..n-1.
        await tx.listItem.updateMany({ where: { listId: list.id }, data: { position: null } });
        await writePositions(tx, list.id, refs);
        return "written" as const;
      });
      if (outcome === "changed") return changed();
      if (outcome !== "written") {
        return reply.code(400).send({ error: `${outcome.imdbId} (${outcome.type}) isn't in this list` });
      }
      return reply.code(204).send();
    }

    const present = await prisma.listItem.findMany({
      where: { listId: list.id },
      select: { type: true, imdbId: true },
    });
    const inList = new Set(present.map((item) => `${item.type}:${item.imdbId}`));
    const stranger = refs.find((ref) => !inList.has(`${ref.type}:${ref.imdbId}`));
    if (stranger) {
      return reply.code(400).send({ error: `${stranger.imdbId} (${stranger.type}) isn't in this list` });
    }

    // One UPDATE over a VALUES table rather than one per row: a whole list
    // re-sorted is one round trip, and the clear-then-set pair runs in a
    // transaction so a reader never sees half an order.
    const values = Prisma.join(
      refs.map((ref, position) => Prisma.sql`(${ref.type}, ${ref.imdbId}, ${position}::int)`)
    );
    await prisma.$transaction(async (tx) => {
      await lockList(tx, list.id);
      await tx.listItem.updateMany({ where: { listId: list.id }, data: { position: null } });
      await tx.$executeRaw(Prisma.sql`
        UPDATE "ListItem" li
        SET position = v.position
        FROM (VALUES ${values}) AS v(type, "imdbId", position)
        WHERE li."listId" = ${list.id}::uuid
          AND li.type::text = v.type
          AND li."imdbId" = v."imdbId"
      `);
    });

    return reply.code(204).send();
  });

  // Several titles out of one list at once. Answers with the ones actually
  // removed — anything already gone is skipped rather than failing the batch,
  // since the end state the caller asked for holds either way. Each removed
  // title goes to Trakt's watchlist or the linked list exactly as a single
  // delete would send it.
  app.post<{ Params: { listId: string }; Body: unknown }>(
    "/lists/:listId/items/remove",
    bodyOf(["items"], listParams()),
    async (request, reply) => {
      const refs = parseItemRefs(request.body, MAX_BULK_ITEMS);
      if (typeof refs === "string") return reply.code(400).send({ error: refs });

      // The owner, or a profile it is shared with to edit (#1016).
      const found = await requireListAccess(reply, request.params.listId, requireProfileId(request), "edit");
      if (!found) return reply;
      const { list } = found;
      if (refuseSmart(reply, list)) return reply;

      const where = {
        listId: list.id,
        OR: refs.map((ref) => ({ type: ref.type, imdbId: ref.imdbId })),
      } satisfies Prisma.ListItemWhereInput;
      const existing = await prisma.listItem.findMany({ where, select: { type: true, imdbId: true } });
      if (existing.length > 0) await prisma.listItem.deleteMany({ where });

      const removed = existing.map((item) => ({ type: item.type, imdbId: item.imdbId }));
      if (list.kind === ListKind.watchlist && removed.length > 0) {
        // One at a time in the background: Trakt has no bulk endpoint here
        // that this client speaks, and five hundred awaited calls would hold
        // the response for minutes. A failed push is logged by the helper.
        void (async () => {
          for (const item of removed) {
            await pushTraktWatchlistChange("remove", item, request.log, list.profileId);
          }
        })();
      } else if (list.kind === ListKind.custom) {
        for (const item of removed) void pushListLinkChange(list.id, "remove", item, request.log);
      }

      return { removed };
    }
  );

  // IMDb ids and IMDb or TMDB links pasted into a list's Add dialog (#1271),
  // one per line, resolved to the titles they name so the dialog can show
  // them before anything is added. Free text is never searched for: a line
  // that isn't a reference comes back skipped as "not recognised", and one
  // TMDB doesn't know as "not found". A bare IMDb id that is both a film and
  // a show answers both. What resolves is stored as metadata, as a search's
  // results are, so a title added from here has its name and poster.
  app.post<{ Body: { lines?: unknown } | null }>(
    "/lists/resolve",
    { ...bodyOf(["lines"]), config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const raw = request.body?.lines;
      if (!Array.isArray(raw) || raw.some((line) => typeof line !== "string")) {
        return reply.code(400).send({ error: "lines must be an array of strings" });
      }
      const lines = [...new Set((raw as string[]).map((line) => line.trim()).filter(Boolean))];
      if (lines.length === 0) return reply.code(400).send({ error: "lines must hold at least one line" });
      if ((raw as string[]).filter((line) => line.trim()).length > MAX_RESOLVE_LINES) {
        return reply.code(400).send({ error: `At most ${MAX_RESOLVE_LINES} lines at a time` });
      }

      let tmdb: Awaited<ReturnType<typeof getTmdb>>;
      try {
        tmdb = await getTmdb();
      } catch (error) {
        rethrowIfTmdbNotConfigured(error);
        request.log.error(error, "TMDB client initialization failed");
        return reply.code(500).send({ error: "TMDB integration is not configured" });
      }

      const answers = await mapWithConcurrency(lines, RESOLVE_CONCURRENCY, async (line) => {
        try {
          return { line, found: await tmdb.resolveReference(line) };
        } catch (err) {
          // A link to a TMDB page that doesn't exist answers 404; either way
          // there is nothing to add for this line.
          request.log.warn({ err, line }, "Resolving a pasted reference failed");
          return { line, found: [] };
        }
      });

      // Each title as a search result has it, genres and rating included, so
      // the list's filters see a pasted title before the list reloads.
      const results: {
        line: string;
        type: MetadataType;
        imdbId: string;
        name: string;
        year: number | null;
        poster: string | null;
        description: string | null;
        genres: string[];
        rating: number | null;
      }[] = [];
      const skipped: { line: string; reason: "not recognised" | "not found" }[] = [];
      const seen = new Set<string>();
      const stored: Parameters<typeof upsertMetadata>[0][] = [];
      for (const { line, found } of answers) {
        if (found === null) {
          skipped.push({ line, reason: "not recognised" });
          continue;
        }
        if (found.length === 0) {
          skipped.push({ line, reason: "not found" });
          continue;
        }
        for (const title of found) {
          // Two lines naming one title (its id and its link) show it once.
          const key = `${title.type}:${title.imdbId}`;
          if (seen.has(key)) continue;
          seen.add(key);
          stored.push(title);
          results.push({
            line,
            type: title.type,
            imdbId: title.imdbId,
            name: title.name,
            year: title.year,
            poster: title.poster,
            description: title.description,
            genres: title.genres,
            rating: title.rating,
          });
        }
      }
      await Promise.allSettled(stored.map((title) => upsertMetadata(title)));

      return { results, skipped };
    }
  );

  // Several titles into one list at once: the web app's Move to another list
  // and the Undo after a bulk remove. Titles already in the list are skipped
  // rather than failing the batch; the answer names the ones actually added.
  // Each added title goes to Trakt, the other trackers or the linked list as a
  // single add would send it, in the background.
  app.post<{ Params: { listId: string }; Body: unknown }>(
    "/lists/:listId/items/add",
    bodyOf(["items"], listParams()),
    async (request, reply) => {
      const refs = parseBulkAdd(request.body);
      if (typeof refs === "string") return reply.code(400).send({ error: refs });

      // The owner, or a profile it is shared with to edit (#1016).
      const found = await requireListAccess(reply, request.params.listId, requireProfileId(request), "edit");
      if (!found) return reply;
      const { list } = found;
      if (refuseSmart(reply, list)) return reply;

      const added = await prisma.$transaction(async (tx) => {
        const present = await tx.listItem.findMany({
          where: { listId: list.id, OR: refs.map((ref) => ({ type: ref.type, imdbId: ref.imdbId })) },
          select: { type: true, imdbId: true },
        });
        const inList = new Set(present.map((item) => `${item.type}:${item.imdbId}`));
        const fresh = refs.filter((ref) => !inList.has(`${ref.type}:${ref.imdbId}`));
        if (fresh.length === 0) return [];
        await tx.item.createMany({
          data: fresh.map((ref) => ({
            type: ref.type as ItemType,
            imdbId: ref.imdbId,
            ...(ref.title ? { title: ref.title } : {}),
          })),
          skipDuplicates: true,
        });
        // An Item row that already existed keeps its row but takes the name
        // sent, as a single add's upsert does; one sent without a name keeps its own.
        const titled = fresh.filter((ref) => ref.title);
        if (titled.length > 0) {
          await tx.$executeRaw(Prisma.sql`
            UPDATE "Item" i
            SET title = v.title
            FROM unnest(
              ${titled.map((ref) => ref.type)}::text[],
              ${titled.map((ref) => ref.imdbId)}::text[],
              ${titled.map((ref) => ref.title!)}::text[]
            ) AS v(type, "imdbId", title)
            WHERE i.type::text = v.type AND i."imdbId" = v."imdbId"
          `);
        }
        await tx.listItem.createMany({
          // #1001: an Undo re-adds with the addedAt each title had; a fresh
          // add sends none and keeps the default.
          data: fresh.map((ref) => ({
            listId: list.id,
            type: ref.type,
            imdbId: ref.imdbId,
            ...(ref.addedAt ? { addedAt: ref.addedAt } : {}),
          })),
          skipDuplicates: true,
        });
        return fresh;
      });

      const metadataTypeOf = (ref: ListItemRef) =>
        (ref.type as ItemType) === ItemType.movie ? MetadataType.movie : MetadataType.series;
      for (const ref of added) {
        await rememberClientMetadata(ref.imdbId, metadataTypeOf(ref), { name: ref.title, poster: ref.poster });
      }
      // Bounded and off the response path, as a list load repairs missing metadata.
      backfillMissingMetadata(
        added.map((ref) => ({ imdbId: ref.imdbId, type: metadataTypeOf(ref) })),
        request.log
      );

      const refsAdded = added.map((ref) => ({ type: ref.type, imdbId: ref.imdbId }));
      if (list.kind === ListKind.watchlist && refsAdded.length > 0) {
        // One at a time, as a bulk remove pushes its removals.
        void (async () => {
          for (const item of refsAdded) {
            try {
              await pushTraktWatchlistChange("add", item, request.log, list.profileId);
              await pushWatchlistAddToTrackers(list.profileId, item, request.log);
            } catch (err) {
              request.log.warn({ err, imdbId: item.imdbId }, "Pushing a bulk-added title to the trackers failed");
            }
          }
        })();
      } else if (list.kind === ListKind.custom) {
        for (const item of refsAdded) void pushListLinkChange(list.id, "add", item, request.log);
      }

      return { added: refsAdded };
    }
  );

  app.post<{
    Params: { listId: string };
    Body: { type?: unknown; imdbId?: unknown; title?: unknown; poster?: unknown; addedAt?: unknown } | null;
  }>(
    "/lists/:listId/items",
    // No body schema: a missing body answers "type and imdbId are required",
    // and the body is checked before the list id, as it always was.
    { schema: { params: stringParams("listId") } },
    async (request, reply) => {
      if (!request.body || typeof request.body !== "object") {
        return reply.code(400).send({ error: "type and imdbId are required" });
      }

      const body = request.body;
      if (!Object.values(ListItemType).includes(body.type as ListItemType)) {
        return reply.code(400).send({ error: "type must be one of: movie, series" });
      }

      if (typeof body.imdbId !== "string" || !body.imdbId.trim()) {
        return reply.code(400).send({ error: "type and imdbId are required" });
      }
      const imdbId = normalizeContentId(body.imdbId);
      if (!imdbId) return reply.code(400).send({ error: CONTENT_ID_ERROR });

      if (body.title !== undefined && typeof body.title !== "string") {
        return reply.code(400).send({ error: "title must be a string when provided" });
      }
      if (body.poster !== undefined && body.poster !== null && typeof body.poster !== "string") {
        return reply.code(400).send({ error: "poster must be a string when provided" });
      }
      // #1001: an Undo re-adds with the addedAt the title had; a fresh add
      // sends none and keeps the default.
      const when = parseAddedAt(body.addedAt);
      if (when !== null && "error" in when) return reply.code(400).send({ error: when.error });

      if (!UUID_V4_PATTERN.test(request.params.listId)) {
        return reply.code(400).send({ error: "listId must be a valid UUID" });
      }

      // The owner, or a profile it is shared with to edit (#1016).
      const found = await requireListAccess(reply, request.params.listId, requireProfileId(request), "edit");
      if (!found) return reply;
      const { list } = found;
      if (refuseSmart(reply, list)) return reply;

      const type = body.type as ListItemType;
      const itemType = type as ItemType;

      try {
        const listItem = await prisma.$transaction(async (tx) => {
          const title = (body.title as string | undefined)?.trim();
          await tx.item.upsert({
            where: { type_imdbId: { type: itemType, imdbId } },
            create: { type: itemType, imdbId, ...(title ? { title } : {}) },
            update: title ? { title } : {},
          });

          return tx.listItem.create({
            data: { listId: request.params.listId, type, imdbId, ...(when ? { addedAt: when } : {}) },
          });
        });

        const metadataTypeForSync = itemType === ItemType.movie ? MetadataType.movie : MetadataType.series;
        await rememberClientMetadata(imdbId, metadataTypeForSync, {
          name: body.title,
          poster: body.poster,
        });
        void syncMetadata(imdbId, metadataTypeForSync, app.log).catch((err) =>
          app.log.warn({ imdbId, type: metadataTypeForSync, err }, "Background metadata sync failed")
        );

        if (list.kind === ListKind.watchlist) {
          await pushTraktWatchlistChange("add", { type, imdbId }, request.log, list.profileId);
          // Simkl's plan-to-watch and MDBList's watchlist, as the TV adds to
          // them. Not awaited: they never fail the add, and shouldn't slow it.
          void pushWatchlistAddToTrackers(list.profileId, { type, imdbId }, request.log);
        } else if (list.kind === ListKind.custom) {
          // To the Trakt or MDBList list it is linked to, if any. Not awaited,
          // and never fails the add: the next sync retries a push that failed.
          void pushListLinkChange(list.id, "add", { type, imdbId }, request.log);
        }

        return reply.code(201).send({ listItem });
      } catch (error) {
        if (isUniqueConstraintError(error)) {
          return reply.code(409).send({ error: "Item already exists in this list" });
        }
        throw error;
      }
    }
  );

  app.delete<{ Params: { listId: string; type: string; imdbId: string } }>(
    "/lists/:listId/items/:type/:imdbId",
    { schema: { params: listParams("type", "imdbId") } },
    async (request, reply) => {
      const type = request.params.type;
      if (!Object.values(ListItemType).includes(type as ListItemType)) {
        return reply.code(400).send({ error: "type must be one of: movie, series" });
      }

      // The owner, or a profile it is shared with to edit (#1016).
      const found = await requireListAccess(reply, request.params.listId, requireProfileId(request), "edit");
      if (!found) return reply;
      const { list } = found;
      if (refuseSmart(reply, list)) return reply;

      const removed = await prisma.listItem.deleteMany({
        where: {
          listId: request.params.listId,
          type: type as ListItemType,
          imdbId: request.params.imdbId,
        },
      });

      if (removed.count === 0) return reply.code(404).send({ error: "List item not found" });

      if (list.kind === ListKind.watchlist) {
        const item = { type: type as ListItemType, imdbId: request.params.imdbId };
        await pushTraktWatchlistChange("remove", item, request.log, list.profileId);
      } else if (list.kind === ListKind.custom) {
        const item = { type: type as ListItemType, imdbId: request.params.imdbId };
        void pushListLinkChange(list.id, "remove", item, request.log);
      }

      return reply.code(204).send();
    }
  );

  app.delete<{ Params: { listId: string; imdbId: string }; Querystring: { type?: string } }>(
    "/lists/:listId/items/:imdbId",
    { schema: { params: stringParams("listId", "imdbId"), querystring: stringQuery("type") } },
    async (request, reply) => {
      // The typed route above says the type instead of inferring it, and nothing in
      // this repository calls this untyped form any more; api.md still documents it,
      // so it answers with deprecation headers (lib/deprecation.ts).
      markDeprecated(reply);
      if (!UUID_V4_PATTERN.test(request.params.listId)) {
        return reply.code(400).send({ error: "listId must be a valid UUID" });
      }

      // The owner, or a profile it is shared with to edit (#1016).
      const found = await requireListAccess(reply, request.params.listId, requireProfileId(request), "edit");
      if (!found) return reply;
      const { list } = found;
      if (refuseSmart(reply, list)) return reply;

      const where: { listId: string; imdbId: string; type?: ListItemType } = {
        listId: request.params.listId,
        imdbId: request.params.imdbId,
      };

      if (request.query.type) {
        if (!Object.values(ListItemType).includes(request.query.type as ListItemType)) {
          return reply.code(400).send({ error: "type must be one of: movie, series" });
        }
        where.type = request.query.type as ListItemType;
      } else {
        const [onlyMatch, ...otherMatches] = await prisma.listItem.findMany({ where });
        if (!onlyMatch) return reply.code(404).send({ error: "List item not found" });
        if (otherMatches.length > 0) {
          return reply.code(400).send({
            error: "Multiple items match this imdbId; provide ?type=movie or ?type=series to disambiguate",
          });
        }
        where.type = onlyMatch.type;
      }

      const removed = await prisma.listItem.deleteMany({ where });
      if (removed.count === 0) return reply.code(404).send({ error: "List item not found" });

      if (list.kind === ListKind.watchlist) {
        const item = { type: where.type!, imdbId: request.params.imdbId };
        await pushTraktWatchlistChange("remove", item, request.log, list.profileId);
      } else if (list.kind === ListKind.custom) {
        void pushListLinkChange(list.id, "remove", { type: where.type!, imdbId: request.params.imdbId }, request.log);
      }

      return reply.code(204).send();
    }
  );

  /*
   * A page of a list sorted by its titles' metadata (name, year, rating), which
   * the database can only reach by a join Prisma's cursor can't follow. The
   * keys come back in order, the cursor's row is found among them, and only
   * the page after it is read in full. A cursor naming a row that has since
   * left the list ends the listing, as Prisma's cursor does.
   */
  const sortedByMetadataPage = async (
    listId: string,
    mode: ListSortMode,
    type: ListItemType | undefined,
    take: number | null,
    cursor: ListItemCursor | null
  ) => {
    const keys = await orderedListItemKeys(listId, mode, { type });
    const start = cursor ? keys.findIndex((k) => k.type === cursor.type && k.imdbId === cursor.imdbId) + 1 : 0;
    if (cursor && start === 0) return [];
    const wanted = keys.slice(start, take !== null ? start + take + 1 : undefined);
    if (wanted.length === 0) return [];
    // The whole list when unpaged; a page's titles by id when paged (a page
    // is at most MAX_LIST_ITEMS_PAGE + 1, well inside a query's parameters).
    const rows = await prisma.listItem.findMany({
      where: {
        listId,
        ...(type ? { type } : {}),
        ...(take !== null ? { imdbId: { in: [...new Set(wanted.map((k) => k.imdbId))] } } : {}),
      },
    });
    const byKey = new Map(rows.map((row) => [`${row.type}:${row.imdbId}`, row]));
    return wanted.flatMap((k) => byKey.get(`${k.type}:${k.imdbId}`) ?? []);
  };

  // Each row with its title's metadata, or the title captured when it was
  // added while the metadata row is still being filled in (that row is then
  // scheduled). Metadata is read once per title, however many lists hold it.
  const withMetadata = async <T extends { type: ListItemType; imdbId: string }>(listItems: T[]) => {
    const metadataMap = new Map<
      string,
      { name: string; poster: string | null; year: number | null; genres: string[]; rating: number | null }
    >();

    if (listItems.length > 0) {
      const imdbIdsByType = new Map<MetadataType, Set<string>>();
      for (const item of listItems) {
        const type: MetadataType = item.type;
        const ids = imdbIdsByType.get(type);
        if (ids) ids.add(item.imdbId);
        else imdbIdsByType.set(type, new Set([item.imdbId]));
      }

      const metadata = (
        await Promise.all(
          [...imdbIdsByType.entries()].map(([type, imdbIds]) =>
            prisma.metadata.findMany({
              where: { type, imdbId: { in: [...imdbIds] } },
              select: { imdbId: true, type: true, name: true, poster: true, year: true, genres: true, rating: true },
            })
          )
        )
      ).flat();

      for (const m of metadata) {
        metadataMap.set(`${m.imdbId}:${m.type}`, {
          name: m.name,
          poster: m.poster,
          year: m.year,
          genres: m.genres,
          rating: m.rating,
        });
      }
    }

    // Items still waiting on a metadata row fall back to the title captured when
    // they were added, so a list shows real names instead of raw IMDb IDs while
    // the rows are being filled in.
    const titleMap = new Map<string, string>();
    const missing = listItems.filter((item) => !metadataMap.has(`${item.imdbId}:${item.type}`));

    if (missing.length > 0) {
      const rows = await prisma.item.findMany({
        where: { imdbId: { in: [...new Set(missing.map((item) => item.imdbId))] } },
        select: { imdbId: true, type: true, title: true },
      });
      for (const row of rows) {
        if (row.title) titleMap.set(`${row.imdbId}:${row.type}`, row.title);
      }

      const toBackfill = new Map(missing.map((item) => [`${item.imdbId}:${item.type}`, item]));
      backfillMissingMetadata(
        [...toBackfill.values()].map((item) => ({ imdbId: item.imdbId, type: item.type })),
        app.log
      );
    }

    return listItems.map((item) => {
      const key = `${item.imdbId}:${item.type}`;
      const meta = metadataMap.get(key);
      return { ...item, title: titleMap.get(key) ?? null, metadata: meta ?? null };
    });
  };

  // Every row of every list the profile has, in one answer: the Shelf's
  // library is the union of all of them, and asking list by list made its
  // first load grow with the number of lists. One row per membership, so a
  // title in two lists comes back twice and the client knows both.
  //
  // Smart lists (#1274) are left out: their titles are TMDB's results for
  // some rules, not titles anyone put in the library, and counting them
  // would mark a hundred strangers as "in a list" on the Shelf and Discover.
  app.get("/lists/items", async (request) => {
    const listItems = await prisma.listItem.findMany({
      where: { list: { profileId: requireProfileId(request), kind: { not: ListKind.smart } } },
      orderBy: LIST_ITEMS_ORDER_BY,
    });
    return { items: await withMetadata(listItems) };
  });

  app.get<{
    Params: { listId: string };
    Querystring: { type?: string; limit?: string; cursor?: string };
  }>(
    "/lists/:listId/items",
    { schema: { params: listParams(), querystring: stringQuery("type", "limit", "cursor") } },
    async (request, reply) => {
      const typeFilter = request.query.type;
      if (typeFilter !== undefined && !Object.values(ListItemType).includes(typeFilter as ListItemType)) {
        return reply.code(400).send({ error: "type must be one of: movie, series" });
      }

      // Paging is opt-in. The list page in the web app renders a whole list in one
      // request and has no paging UI of its own, so an absent `limit` keeps the
      // original behaviour of returning everything rather than silently truncating
      // every existing caller to a default page.
      let take: number | null = null;
      if (request.query.limit !== undefined) {
        const parsed = Number(request.query.limit);
        if (!Number.isInteger(parsed) || parsed < 1) {
          return reply.code(400).send({ error: "limit must be a positive integer" });
        }
        take = Math.min(parsed, MAX_LIST_ITEMS_PAGE);
      }

      let cursor: ListItemCursor | null = null;
      if (request.query.cursor !== undefined) {
        cursor = decodeListItemCursor(request.query.cursor);
        if (!cursor) return reply.code(400).send({ error: "cursor is not a valid pagination cursor" });
      }

      // The owner, or any profile it is shared with (#1016).
      const found = await requireListAccess(reply, request.params.listId, requireProfileId(request), "view");
      if (!found) return reply;
      const { list } = found;
      // A smart list's results a day old are resolved again first (#1274).
      await ensureFresh(list, request.log);

      // In the list's own sort (#1190). The cursor names the last row served,
      // and each sort is a total order, so the next page starts right after it
      // whichever sort the list is in.
      const where = {
        listId: request.params.listId,
        ...(typeFilter ? { type: typeFilter as ListItemType } : {}),
      };
      const orderBy = listItemOrderBy(list.sortMode);
      const page = orderBy
        ? await prisma.listItem.findMany({
            where,
            orderBy,
            // One row past the page answers "is there more?" without a second COUNT
            // over the same rows.
            ...(take !== null ? { take: take + 1 } : {}),
            ...(cursor
              ? {
                  cursor: { listId_type_imdbId: { listId: request.params.listId, ...cursor } },
                  skip: 1,
                }
              : {}),
          })
        : await sortedByMetadataPage(list.id, list.sortMode, typeFilter as ListItemType | undefined, take, cursor);

      const listItems = take !== null && page.length > take ? page.slice(0, take) : page;
      const hasMore = listItems.length < page.length;

      const items = await withMetadata(listItems);

      const last = listItems[listItems.length - 1];
      return { items, ...(hasMore && last ? { nextCursor: encodeListItemCursor(last) } : {}) };
    }
  );

  // `?include=shared` (#1016) adds the lists shared with this profile that
  // hold the title, each marked `shared: true`, for the web app's Add to list.
  // Without it the answer is only the profile's own lists, as every other
  // client expects.
  app.get<{ Params: { imdbId: string }; Querystring: { type?: string; include?: string } }>(
    "/items/:imdbId/lists",
    { schema: { params: stringParams("imdbId"), querystring: stringQuery("type", "include") } },
    async (request) => {
      const { imdbId } = request.params;
      const typeFilter = request.query.type;
      const profileId = requireProfileId(request);
      const type =
        typeFilter && Object.values(ListItemType).includes(typeFilter as ListItemType)
          ? (typeFilter as ListItemType)
          : undefined;

      const listItems = await prisma.listItem.findMany({
        where: { imdbId, ...(type ? { type } : {}), list: { profileId } },
        include: { list: { select: { id: true, name: true, kind: true } } },
      });

      let sharedItems: typeof listItems = [];
      if (request.query.include === "shared") {
        // The same rule as lib/list-access.ts, as a filter: a custom list of
        // a non-kids profile in this profile's account, and this profile
        // not a kids one.
        const me = await prisma.profile.findUnique({
          where: { id: profileId },
          select: { accountId: true, isKidsProfile: true },
        });
        if (me && !me.isKidsProfile && me.accountId !== null) {
          sharedItems = await prisma.listItem.findMany({
            where: {
              imdbId,
              ...(type ? { type } : {}),
              list: {
                kind: ListKind.custom,
                members: { some: { profileId } },
                profile: { accountId: me.accountId, isKidsProfile: false },
              },
            },
            include: { list: { select: { id: true, name: true, kind: true } } },
          });
        }
      }

      const entry = (item: (typeof listItems)[number]) => ({
        listId: item.list.id,
        listName: item.list.name,
        listKind: item.list.kind,
        type: item.type,
        addedAt: item.addedAt,
      });
      return {
        lists: [...listItems.map(entry), ...sharedItems.map((item) => ({ ...entry(item), shared: true }))],
      };
    }
  );
};

export default listsRoutes;
