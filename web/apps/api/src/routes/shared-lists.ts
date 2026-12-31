import type { FastifyPluginAsync } from "fastify";
import { requireLinkHolder } from "../lib/account-links.js";
import { listItemOrderBy, orderedListItemKeys } from "../lib/list-sort.js";
import { ListKind, ListSortMode, MetadataType } from "@prisma/client";
import { backfillMissingMetadata } from "../lib/metadata.js";
import { prisma } from "../lib/prisma.js";
import { COPY_TOO_LONG_RESPONSE, hasMostLists, MAX_COPIED_ITEMS, TOO_MANY_LISTS_RESPONSE } from "../lib/list-limits.js";
import { resolveProfile } from "../lib/profile.js";
import {
  changeGeneration,
  listSharePath,
  nextGeneration,
  offGeneration,
  shareKeyMatches,
} from "../lib/share-keys.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { refuseCollaborator } from "../lib/list-access.js";
import { requireProfileId } from "../lib/request-profile.js";
import { stringParams, stringQuery } from "../lib/request-schema.js";

/*
 * A list as a read-only page for someone with no account here: a friend sent a
 * link to "Films to watch together". The link is its own credential
 * (lib/share-keys.ts) and shows that one list and nothing else — its name,
 * its description and its titles. Not whose it is, not what they have watched,
 * and nothing that can be changed.
 */

const changeShareGeneration = (id: string, change: (generation: number | null) => number | null) =>
  changeGeneration(
    async () => {
      const list = await prisma.list.findUnique({ where: { id }, select: { shareGeneration: true } });
      return list && { generation: list.shareGeneration };
    },
    change,
    (from, to) => prisma.list.updateMany({ where: { id, shareGeneration: from }, data: { shareGeneration: to } })
  );

/** Far more than a list anyone reads top to bottom, and a bound on what an anonymous request can ask for. */
const MAX_SHARED_ITEMS = 1000;

/** The cap POST /lists puts on a name (#1000). */
const MAX_LIST_NAME = 100;

/**
 * A name for the copy that none of the profile's lists has yet: the shared
 * list's own, cut to the cap, then " (2)", " (3)" … with the base cut to make
 * room. Compared as the lists index reads them: trimmed, any case.
 */
export const copyName = (source: string, taken: readonly string[]): string => {
  const base = source.trim().slice(0, MAX_LIST_NAME).trim() || "Shared list";
  const names = new Set(taken.map((name) => name.trim().toLowerCase()));
  if (!names.has(base.toLowerCase())) return base;
  for (let n = 2; ; n++) {
    const suffix = ` (${n})`;
    const candidate = `${base.slice(0, MAX_LIST_NAME - suffix.length).trimEnd()}${suffix}`;
    if (!names.has(candidate.toLowerCase())) return candidate;
  }
};

const sharedListRoutes: FastifyPluginAsync = async (app) => {
  // ─── Sharing and unsharing: the list's own profile ───

  const ownList = async (profileId: string, id: string) =>
    UUID_V4_PATTERN.test(id)
      ? prisma.list.findFirst({ where: { id, profileId }, select: { id: true, kind: true, shareGeneration: true } })
      : null;

  // Shares the list, or replaces the link when it is already shared: the old
  // link stops working, which is how one that went further than intended is
  // taken back without unsharing.
  app.post<{ Params: { id: string } }>("/lists/:id/share", { preHandler: [requireLinkHolder, resolveProfile], schema: { params: stringParams("id") } }, async (request, reply) => {
    const list = await ownList(requireProfileId(request), request.params.id);
    if (!list) {
      // A public link is the owner's to make or take back (#1016).
      if (UUID_V4_PATTERN.test(request.params.id) && (await refuseCollaborator(reply, request.params.id, requireProfileId(request)))) {
        return reply;
      }
      return reply.code(404).send({ error: "List not found" });
    }
    // Not in v1 (#1274): a smart list is a moving set of TMDB results.
    if (list.kind === ListKind.smart) return reply.code(409).send({ error: "Smart lists can't be shared" });

    const shareGeneration = await changeShareGeneration(list.id, nextGeneration);
    if (shareGeneration === null) return reply.code(404).send({ error: "List not found" });
    return { sharePath: listSharePath(list.id, shareGeneration) };
  });

  app.delete<{ Params: { id: string } }>("/lists/:id/share", { preHandler: resolveProfile, schema: { params: stringParams("id") } }, async (request, reply) => {
    const list = await ownList(requireProfileId(request), request.params.id);
    if (!list) {
      // A public link is the owner's to make or take back (#1016).
      if (UUID_V4_PATTERN.test(request.params.id) && (await refuseCollaborator(reply, request.params.id, requireProfileId(request)))) {
        return reply;
      }
      return reply.code(404).send({ error: "List not found" });
    }

    await changeShareGeneration(list.id, offGeneration);
    return reply.code(204).send();
  });

  // ─── The shared page's data: public, the key in the path is the credential ───

  app.get<{ Params: { listId: string; key: string }; Querystring: { fields?: string } }>(
    "/shared/lists/:listId/:key",
    { schema: { params: stringParams("listId", "key"), querystring: stringQuery("fields") }, config: { rateLimit: { max: 60, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const { listId, key } = request.params;
      // One answer for every way of being wrong: the route says nothing about
      // which lists exist or were ever shared.
      const notFound = () => reply.code(404).send({ error: "This list isn't shared, or the link is out of date." });
      if (!UUID_V4_PATTERN.test(listId)) return notFound();

      const list = await prisma.list.findUnique({
        where: { id: listId },
        select: {
          id: true,
          name: true,
          description: true,
          shareGeneration: true,
          sortMode: true,
          ranked: true,
          coverUrl: true,
          backdropUrl: true,
          _count: { select: { items: true } },
        },
      });
      if (!list || !shareKeyMatches(key, "list", listId, list.shareGeneration)) return notFound();

      // The link preview the website's own server fills in for crawlers
      // (#1261): the name and the count, nothing else, and no item reads.
      if (request.query.fields === "summary") {
        reply.header("Cache-Control", "private, max-age=60");
        return { list: { name: list.name, itemCount: list._count.items } };
      }

      // In the list's own sort, as its owner sees it (#1190).
      const orderBy = listItemOrderBy(list.sortMode);
      const items = orderBy
        ? await prisma.listItem.findMany({
            where: { listId },
            orderBy,
            take: MAX_SHARED_ITEMS,
            select: { type: true, imdbId: true },
          })
        : await orderedListItemKeys(listId, list.sortMode, { limit: MAX_SHARED_ITEMS });

      const idsByType = new Map<MetadataType, string[]>();
      for (const item of items) {
        const type: MetadataType = item.type;
        idsByType.set(type, [...(idsByType.get(type) ?? []), item.imdbId]);
      }
      const metadata = (
        await Promise.all(
          [...idsByType].map(([type, imdbIds]) =>
            prisma.metadata.findMany({
              where: { type, imdbId: { in: imdbIds } },
              select: { imdbId: true, type: true, name: true, poster: true, year: true, genres: true, rating: true, tmdbId: true },
            })
          )
        )
      ).flat();
      const metaByKey = new Map(metadata.map((meta) => [`${meta.type}:${meta.imdbId}`, meta]));

      // A title still waiting on its metadata row: the name captured when it
      // was added, as the owner's own view falls back to (#998), and a
      // backfill so the next visit has the rest. The backfill is bounded per
      // call and cools down per title, so a link opened often asks no more.
      const missing = items.filter((item) => !metaByKey.has(`${item.type}:${item.imdbId}`));
      const storedTitles = new Map<string, string>();
      if (missing.length > 0) {
        const rows = await prisma.item.findMany({
          where: { OR: missing.map((item) => ({ type: item.type, imdbId: item.imdbId })) },
          select: { type: true, imdbId: true, title: true },
        });
        for (const row of rows) if (row.title) storedTitles.set(`${row.type}:${row.imdbId}`, row.title);
        backfillMissingMetadata(
          missing.map((item) => ({
            imdbId: item.imdbId,
            type: item.type === "movie" ? MetadataType.movie : MetadataType.series,
          })),
          request.log
        );
      }

      reply.header("Cache-Control", "private, max-age=60");
      return {
        list: {
          name: list.name,
          description: list.description ?? null,
          itemCount: list._count.items,
          // More titles than one page carries: the page says it shows the first
          // MAX_SHARED_ITEMS rather than claiming the whole count (#998).
          truncated: list._count.items > items.length,
          // The art its owner chose (#1006), null for automatic. Only ever a
          // member title's TMDB poster or background (PATCH /lists/:id checks).
          coverUrl: list.coverUrl ?? null,
          backdropUrl: list.backdropUrl ?? null,
          // Its sort and whether it is numbered (#1268): a ranked list in its
          // own order shows each title's place.
          sortMode: list.sortMode,
          ranked: list.ranked ?? false,
        },
        items: items.map((item) => {
          const meta = metaByKey.get(`${item.type}:${item.imdbId}`);
          return {
            type: item.type,
            imdbId: item.imdbId,
            // Waiting on its metadata row: the stored title, and only failing
            // that the id.
            name: meta?.name ?? storedTitles.get(`${item.type}:${item.imdbId}`) ?? item.imdbId,
            year: meta?.year ?? null,
            // TMDB's own poster, never the RPDB one the signed-in app shows:
            // an RPDB poster's address carries the server's RPDB key, and this
            // response goes to whoever holds the link.
            poster: meta?.poster ?? null,
            genres: meta?.genres ?? [],
            rating: meta?.rating ?? null,
            // For the page's link out to TMDB (#1259); IMDb when unknown.
            tmdbId: meta?.tmdbId ?? null,
          };
        }),
      };
    }
  );

  // ─── Copying a shared list into the caller's profile (#1258) ───
  //
  // The shared page links to /lists?copyShared=<id>/<key> rather than calling
  // this itself, so the page keeps making no credentialed request; the signed-in
  // app calls this. The copy is a plain custom list in the shared list's order:
  // never its Trakt or MDBList link, its share link or its cover.
  app.post<{ Params: { listId: string; key: string } }>(
    "/shared/lists/:listId/:key/copy",
    { preHandler: resolveProfile, schema: { params: stringParams("listId", "key") }, config: { rateLimit: { max: 20, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const { listId, key } = request.params;
      const notFound = () => reply.code(404).send({ error: "This list isn't shared, or the link is out of date." });
      if (!UUID_V4_PATTERN.test(listId)) return notFound();

      const source = await prisma.list.findUnique({
        where: { id: listId },
        select: {
          id: true,
          name: true,
          description: true,
          shareGeneration: true,
          sortMode: true,
          _count: { select: { items: true } },
        },
      });
      if (!source || !shareKeyMatches(key, "list", listId, source.shareGeneration)) return notFound();
      // All of it or nothing: a copy cut short would look complete.
      const tooLong = () => reply.code(422).send(COPY_TOO_LONG_RESPONSE);
      if (source._count.items > MAX_COPIED_ITEMS) return tooLong();

      // The order the shared page shows (#1190), the whole list up to the cap.
      const orderBy = listItemOrderBy(source.sortMode);
      const items = orderBy
        ? await prisma.listItem.findMany({
            where: { listId },
            orderBy,
            // One past the cap: a title added since the count still shows.
            take: MAX_COPIED_ITEMS + 1,
            select: { type: true, imdbId: true },
          })
        : await orderedListItemKeys(listId, source.sortMode, { limit: MAX_COPIED_ITEMS + 1 });
      if (items.length > MAX_COPIED_ITEMS) return tooLong();

      const profileId = requireProfileId(request);
      if (await hasMostLists(prisma, profileId)) return reply.code(409).send(TOO_MANY_LISTS_RESPONSE);
      const list = await prisma.$transaction(async (tx) => {
        const taken = await tx.list.findMany({ where: { profileId }, select: { name: true } });
        const created = await tx.list.create({
          data: {
            name: copyName(source.name, taken.map((row) => row.name)),
            kind: ListKind.custom,
            profileId,
            sortMode: ListSortMode.manual,
            ...(source.description ? { description: source.description } : {}),
          },
        });
        if (items.length > 0) {
          await tx.listItem.createMany({
            data: items.map((item, position) => ({
              listId: created.id,
              type: item.type,
              imdbId: item.imdbId,
              position,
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
          itemCount: items.length,
          covers: [],
          coverUrl: null,
          backdropUrl: null,
          link: null,
          sharePath: null,
        },
      });
    }
  );
};

export default sharedListRoutes;
