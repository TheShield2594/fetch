import { ListKind, ListMemberRole, Prisma } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import type {
  ListMember,
  ListMembersResponse,
  SharedListSummary,
  SharedListsResponse,
} from "@fetch/shared/contracts";
import { membershipCounts, requireListAccess } from "../lib/list-access.js";
import { prisma } from "../lib/prisma.js";
import { resolveProfile } from "../lib/profile.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { requireProfileId } from "../lib/request-profile.js";

/*
 * Collaborative lists (#1016): a custom list shared with other profiles in the
 * owner's account, each to view it or to edit its titles. The rules for who
 * counts live in lib/list-access.ts; these are the routes that manage the
 * shares and list what is shared with a profile.
 *
 * GET /lists is deliberately left alone: the TV and the Stremio addon read it,
 * and a shared list is not meant to show on a collaborator's TV or in their
 * catalogs (v1). The web app asks GET /lists/shared for those instead.
 */

const ROLES: readonly string[] = Object.values(ListMemberRole);

// How many posters make a list's cover on the lists index, as GET /lists draws it.
const LIST_COVER_POSTERS = 4;

const listMembersRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  // The lists other profiles in this account have shared with this one, with
  // whose each is and what this profile may do to it. `?fields=summary`
  // leaves out the covers, as GET /lists does, for the sidebar rail.
  app.get<{ Querystring: { fields?: string } }>("/lists/shared", async (request, reply) => {
    const { fields } = request.query ?? {};
    if (fields !== undefined && fields !== "summary") {
      return reply.code(400).send({ error: "fields must be: summary" });
    }
    const profileId = requireProfileId(request);
    const me = await prisma.profile.findUnique({
      where: { id: profileId },
      select: { accountId: true, isKidsProfile: true },
    });
    // A kids profile receives no shares, and a profile from before accounts
    // has nobody to share with.
    if (!me || me.isKidsProfile || me.accountId === null) return { lists: [] } satisfies SharedListsResponse;

    const rows = await prisma.listMember.findMany({
      where: {
        profileId,
        list: { kind: ListKind.custom, profile: { accountId: me.accountId, isKidsProfile: false } },
      },
      orderBy: [{ createdAt: "asc" }, { listId: "asc" }],
      include: {
        list: {
          include: {
            _count: { select: { items: true } },
            profile: { select: { id: true, name: true } },
          },
        },
      },
    });

    const covers = new Map<string, string[]>();
    if (fields !== "summary" && rows.length > 0) {
      // The same cover GET /lists draws for the owner: the first posters in
      // the list's manual order.
      const coverRows = await prisma.$queryRaw<{ listId: string; poster: string }[]>(Prisma.sql`
        SELECT ranked."listId", ranked.poster
        FROM (
          SELECT li."listId", m.poster,
                 ROW_NUMBER() OVER (
                   PARTITION BY li."listId"
                   ORDER BY li.position ASC NULLS LAST, li."addedAt" DESC, li.type ASC, li."imdbId" ASC
                 ) AS rn
          FROM "ListItem" li
          JOIN "Metadata" m ON m."imdbId" = li."imdbId" AND m.type::text = li.type::text
          WHERE li."listId" = ANY(${rows.map((row) => row.listId)}::uuid[])
            AND m.poster IS NOT NULL
        ) ranked
        WHERE ranked.rn <= ${LIST_COVER_POSTERS}
        ORDER BY ranked."listId", ranked.rn
      `);
      for (const row of coverRows) {
        const posters = covers.get(row.listId);
        if (posters) posters.push(row.poster);
        else covers.set(row.listId, [row.poster]);
      }
    }

    const lists: SharedListSummary[] = rows.map(({ list, role }) => ({
      id: list.id,
      name: list.name,
      description: list.description ?? null,
      kind: "custom",
      sortMode: list.sortMode,
      ranked: list.ranked,
      createdAt: list.createdAt.toISOString(),
      itemCount: list._count.items,
      covers: covers.get(list.id) ?? [],
      coverUrl: list.coverUrl ?? null,
      backdropUrl: list.backdropUrl ?? null,
      role,
      owner: { profileId: list.profile.id, name: list.profile.name },
    }));
    return { lists } satisfies SharedListsResponse;
  });

  // Leaving a list shared with this profile. Its owner can share it again.
  app.delete<{ Params: { id: string } }>("/lists/:id/membership", async (request, reply) => {
    if (!UUID_V4_PATTERN.test(request.params.id)) {
      return reply.code(400).send({ error: "id must be a valid UUID" });
    }
    const { count } = await prisma.listMember.deleteMany({
      where: { listId: request.params.id, profileId: requireProfileId(request) },
    });
    if (count === 0) return reply.code(404).send({ error: "This list isn't shared with you" });
    return reply.code(204).send();
  });

  // ─── The owner's side ───

  // Who the list is shared with, and who else in the account it could be.
  // Only a custom list of a non-kids profile in an account has either.
  app.get<{ Params: { id: string } }>("/lists/:id/members", async (request, reply) => {
    if (!UUID_V4_PATTERN.test(request.params.id)) {
      return reply.code(400).send({ error: "id must be a valid UUID" });
    }
    const found = await requireListAccess(reply, request.params.id, requireProfileId(request), "owner");
    if (!found) return reply;
    const { list } = found;

    const owner = await prisma.profile.findUnique({
      where: { id: list.profileId },
      select: { accountId: true, isKidsProfile: true },
    });
    if (!owner || list.kind !== ListKind.custom || owner.isKidsProfile || owner.accountId === null) {
      return { members: [], available: [] } satisfies ListMembersResponse;
    }

    const [rows, others] = await Promise.all([
      prisma.listMember.findMany({
        where: { listId: list.id },
        orderBy: [{ createdAt: "asc" }, { profileId: "asc" }],
        include: { profile: { select: { id: true, name: true, accountId: true, isKidsProfile: true } } },
      }),
      prisma.profile.findMany({
        where: { accountId: owner.accountId, isKidsProfile: false, id: { not: list.profileId } },
        orderBy: [{ createdAt: "asc" }, { id: "asc" }],
        select: { id: true, name: true },
      }),
    ]);
    // A share that stopped counting (the profile moved, or became a kids
    // profile) isn't shown as one.
    const members: ListMember[] = rows
      .filter((row) => membershipCounts(list, owner, row.profile))
      .map((row) => ({
        profileId: row.profile.id,
        name: row.profile.name,
        role: row.role,
        createdAt: row.createdAt.toISOString(),
      }));
    const shared = new Set(members.map((member) => member.profileId));
    return {
      members,
      available: others.filter((other) => !shared.has(other.id)).map((other) => ({ profileId: other.id, name: other.name })),
    } satisfies ListMembersResponse;
  });

  // Shares the list with a profile, or changes the role it was shared with.
  app.put<{ Params: { id: string; profileId: string }; Body: unknown }>(
    "/lists/:id/members/:profileId",
    async (request, reply) => {
      const { id, profileId: memberId } = request.params;
      if (!UUID_V4_PATTERN.test(id) || !UUID_V4_PATTERN.test(memberId)) {
        return reply.code(400).send({ error: "id and profileId must be valid UUIDs" });
      }
      const role = request.body && typeof request.body === "object" ? (request.body as { role?: unknown }).role : undefined;
      if (typeof role !== "string" || !ROLES.includes(role)) {
        return reply.code(400).send({ error: "role must be one of: view, edit" });
      }

      const found = await requireListAccess(reply, id, requireProfileId(request), "owner");
      if (!found) return reply;
      const { list } = found;
      // The watchlist and the collection are the profile's own, and a smart
      // list is TMDB's results: only a list someone keeps by hand is shared.
      if (list.kind !== ListKind.custom) {
        return reply.code(409).send({ error: "Only custom lists can be shared with other profiles" });
      }

      const owner = await prisma.profile.findUnique({
        where: { id: list.profileId },
        select: { accountId: true, isKidsProfile: true },
      });
      if (!owner || owner.isKidsProfile) {
        return reply.code(403).send({ error: "Kids profiles can't share lists" });
      }
      if (owner.accountId === null) {
        return reply.code(409).send({ error: "Only a profile in an account can share lists" });
      }
      if (memberId === list.profileId) {
        return reply.code(400).send({ error: "A list can't be shared with its owner" });
      }
      const member = await prisma.profile.findUnique({
        where: { id: memberId },
        select: { id: true, name: true, accountId: true, isKidsProfile: true },
      });
      // Another account's profile reads as missing: the route says nothing
      // about profiles outside this one.
      if (!member || member.accountId !== owner.accountId) {
        return reply.code(404).send({ error: "Profile not found" });
      }
      if (member.isKidsProfile) {
        return reply.code(400).send({ error: "Lists can't be shared with kids profiles" });
      }

      const row = await prisma.listMember.upsert({
        where: { listId_profileId: { listId: list.id, profileId: member.id } },
        create: { listId: list.id, profileId: member.id, role: role as ListMemberRole },
        update: { role: role as ListMemberRole },
      });
      return {
        member: {
          profileId: member.id,
          name: member.name,
          role: row.role,
          createdAt: row.createdAt.toISOString(),
        } satisfies ListMember,
      };
    }
  );

  // Stops sharing the list with a profile.
  app.delete<{ Params: { id: string; profileId: string } }>("/lists/:id/members/:profileId", async (request, reply) => {
    const { id, profileId: memberId } = request.params;
    if (!UUID_V4_PATTERN.test(id) || !UUID_V4_PATTERN.test(memberId)) {
      return reply.code(400).send({ error: "id and profileId must be valid UUIDs" });
    }
    const found = await requireListAccess(reply, id, requireProfileId(request), "owner");
    if (!found) return reply;
    const { count } = await prisma.listMember.deleteMany({ where: { listId: found.list.id, profileId: memberId } });
    if (count === 0) return reply.code(404).send({ error: "This list isn't shared with that profile" });
    return reply.code(204).send();
  });
};

export default listMembersRoutes;
