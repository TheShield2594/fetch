import { ItemType } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { resolveProfile } from "../lib/profile.js";
import { requireProfileId } from "../lib/request-profile.js";
import { NON_BLANK, uuidSchema } from "../lib/request-schema.js";

const ITEM_TYPES = [ItemType.movie, ItemType.series, ItemType.episode] as const;
const itemTypeSchema = { type: "string", enum: ITEM_TYPES } as const;
const nonBlankSchema = { type: "string", pattern: NON_BLANK } as const;

// A tag's name. Its length is checked in the handler, after trimming, so that
// padding doesn't count against the limit.
const MAX_TAG_NAME_LENGTH = 50;
const TAG_NAME_TOO_LONG = `name must be ${MAX_TAG_NAME_LENGTH} characters or fewer`;

const tagIdParamsSchema = {
  type: "object",
  required: ["tagId"],
  properties: { tagId: uuidSchema },
} as const;

const tagNameBodySchema = {
  type: "object",
  required: ["name"],
  properties: { name: nonBlankSchema },
} as const;

const tagsQuerySchema = {
  type: "object",
  properties: { type: itemTypeSchema, imdbId: { type: "string" } },
} as const;

const assignBodySchema = {
  type: "object",
  required: ["tagName", "type", "imdbId"],
  properties: { tagName: nonBlankSchema, type: itemTypeSchema, imdbId: nonBlankSchema },
} as const;

const unassignBodySchema = {
  type: "object",
  required: ["tagId", "type", "imdbId"],
  properties: { tagId: uuidSchema, type: itemTypeSchema, imdbId: nonBlankSchema },
} as const;

type TagIdParams = { tagId: string };
type TagNameBody = { name: string };
type ItemRef = { type: ItemType; imdbId: string };

const tagsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  // List all tags for the profile, optionally scoped to a specific item.
  app.get<{ Querystring: Partial<ItemRef> }>("/tags", { schema: { querystring: tagsQuerySchema } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const { type, imdbId } = request.query;

    if (type !== undefined || imdbId !== undefined) {
      if (type === undefined || imdbId === undefined || !imdbId.trim()) {
        return reply.code(400).send({ error: "type and imdbId are required together" });
      }
      const tags = await prisma.tag.findMany({
        where: { profileId, items: { some: { type, imdbId: imdbId.trim() } } },
        orderBy: { name: "asc" },
      });
      return { tags: tags.map(toTagPayload) };
    }

    const tags = await prisma.tag.findMany({
      where: { profileId },
      orderBy: { name: "asc" },
      include: { _count: { select: { items: true } } },
    });
    return { tags: tags.map((t) => ({ ...toTagPayload(t), itemCount: t._count.items })) };
  });

  // Create a tag (or return the existing one with that name).
  app.post<{ Body: TagNameBody }>("/tags", { schema: { body: tagNameBodySchema } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const name = request.body.name.trim();
    if (name.length > MAX_TAG_NAME_LENGTH) return reply.code(400).send({ error: TAG_NAME_TOO_LONG });

    const tag = await prisma.tag.upsert({
      where: { profileId_name: { profileId, name } },
      create: { profileId, name },
      update: {},
    });
    return reply.code(200).send({ tag: toTagPayload(tag) });
  });

  // `Tag.id` is a uuid column, so a malformed id is rejected by Postgres rather
  // than simply matching nothing — an unhandled driver error and a 500 where the
  // caller sent a bad request. The params schemas here refuse one first.
  app.delete<{ Params: TagIdParams }>("/tags/:tagId", { schema: { params: tagIdParamsSchema } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId } = request.params;
    await prisma.tag.deleteMany({ where: { id: tagId, profileId } });
    return reply.code(204).send();
  });

  // Rename a tag (#1117). Rename only: a name another of the profile's tags
  // already has is a 409 rather than a merge, so the manager can say so.
  const renameSchema = { params: tagIdParamsSchema, body: tagNameBodySchema };
  app.patch<{ Params: TagIdParams; Body: TagNameBody }>("/tags/:tagId", { schema: renameSchema }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId } = request.params;
    const name = request.body.name.trim();
    if (name.length > MAX_TAG_NAME_LENGTH) return reply.code(400).send({ error: TAG_NAME_TOO_LONG });

    const tag = await prisma.tag.findFirst({ where: { id: tagId, profileId } });
    if (!tag) return reply.code(404).send({ error: "Tag not found" });
    if (tag.name === name) return { tag: toTagPayload(tag) };

    const clash = await prisma.tag.findFirst({ where: { profileId, name, NOT: { id: tagId } } });
    if (clash) return reply.code(409).send({ error: "A tag with that name already exists" });

    try {
      const updated = await prisma.tag.update({ where: { id: tag.id }, data: { name } });
      return { tag: toTagPayload(updated) };
    } catch (error) {
      // Another request took the name between the check and the write.
      if (isUniqueConstraintError(error)) {
        return reply.code(409).send({ error: "A tag with that name already exists" });
      }
      throw error;
    }
  });

  // The titles carrying one of the profile's tags (#1117), for the Shelf's
  // `?tag=` filter. Episodes are included; the caller decides what to show.
  app.get<{ Params: TagIdParams }>("/tags/:tagId/items", { schema: { params: tagIdParamsSchema } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId } = request.params;
    const tag = await prisma.tag.findFirst({ where: { id: tagId, profileId }, select: { id: true } });
    if (!tag) return reply.code(404).send({ error: "Tag not found" });

    const items = await prisma.itemTag.findMany({
      where: { tagId: tag.id },
      select: { type: true, imdbId: true },
      orderBy: [{ type: "asc" }, { imdbId: "asc" }],
    });
    return { items };
  });

  // Assign a tag to an item, creating the tag by name if needed.
  app.post<{ Body: ItemRef & { tagName: string } }>("/tags/assign", { schema: { body: assignBodySchema } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const tagName = request.body.tagName.trim();
    const { type } = request.body;
    const imdbId = request.body.imdbId.trim();

    const tag = await prisma.tag.upsert({
      where: { profileId_name: { profileId, name: tagName } },
      create: { profileId, name: tagName },
      update: {},
    });

    await prisma.itemTag.upsert({
      where: { tagId_type_imdbId: { tagId: tag.id, type, imdbId } },
      create: { tagId: tag.id, type, imdbId },
      update: {},
    });

    return reply.code(200).send({ tag: toTagPayload(tag) });
  });

  app.delete<{ Body: ItemRef & { tagId: string } }>("/tags/assign", { schema: { body: unassignBodySchema } }, async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId, type } = request.body;
    const imdbId = request.body.imdbId.trim();

    const tag = await prisma.tag.findFirst({ where: { id: tagId, profileId } });
    if (!tag) return reply.code(404).send({ error: "Tag not found" });

    await prisma.itemTag.deleteMany({ where: { tagId: tag.id, type, imdbId } });
    return reply.code(204).send();
  });
};

const toTagPayload = (tag: { id: string; name: string; createdAt: Date }) => ({
  id: tag.id,
  name: tag.name,
  createdAt: tag.createdAt.toISOString(),
});

export default tagsRoutes;
