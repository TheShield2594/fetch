import { ItemType } from "@prisma/client";
import type { FastifyPluginAsync } from "fastify";
import { prisma } from "../lib/prisma.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { resolveProfile } from "../lib/profile.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import { requireProfileId } from "../lib/request-profile.js";

const isValidItemType = (v: unknown): v is ItemType => v === "movie" || v === "series" || v === "episode";

const tagsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfile);

  // List all tags for the profile, optionally scoped to a specific item.
  app.get<{ Querystring: { type?: string; imdbId?: string } }>("/tags", async (request, reply) => {
    const profileId = requireProfileId(request);
    const { type, imdbId } = request.query;

    if (type !== undefined || imdbId !== undefined) {
      if (!isValidItemType(type) || typeof imdbId !== "string" || !imdbId.trim()) {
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
  app.post<{ Body: unknown }>("/tags", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body as { name?: unknown } | null;
    const name = typeof body?.name === "string" ? body.name.trim() : "";
    if (!name) return reply.code(400).send({ error: "name is required" });
    if (name.length > 50) return reply.code(400).send({ error: "name must be 50 characters or fewer" });

    const tag = await prisma.tag.upsert({
      where: { profileId_name: { profileId, name } },
      create: { profileId, name },
      update: {},
    });
    return reply.code(200).send({ tag: toTagPayload(tag) });
  });

  // `Tag.id` is a uuid column, so a malformed id is rejected by Postgres rather
  // than simply matching nothing — an unhandled driver error and a 500 where the
  // caller sent a bad request. Guarded here as the sibling routes in lists.ts
  // already do.
  app.delete<{ Params: { tagId: string } }>("/tags/:tagId", async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId } = request.params;
    if (!UUID_V4_PATTERN.test(tagId)) {
      return reply.code(400).send({ error: "tagId must be a valid UUID" });
    }
    await prisma.tag.deleteMany({ where: { id: tagId, profileId } });
    return reply.code(204).send();
  });

  // Rename a tag (#1117). Rename only: a name another of the profile's tags
  // already has is a 409 rather than a merge, so the manager can say so.
  app.patch<{ Params: { tagId: string }; Body: unknown }>("/tags/:tagId", async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId } = request.params;
    if (!UUID_V4_PATTERN.test(tagId)) {
      return reply.code(400).send({ error: "tagId must be a valid UUID" });
    }
    const body = request.body as { name?: unknown } | null;
    const name = typeof body?.name === "string" ? body.name.trim() : "";
    if (!name) return reply.code(400).send({ error: "name is required" });
    if (name.length > 50) return reply.code(400).send({ error: "name must be 50 characters or fewer" });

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
  app.get<{ Params: { tagId: string } }>("/tags/:tagId/items", async (request, reply) => {
    const profileId = requireProfileId(request);
    const { tagId } = request.params;
    if (!UUID_V4_PATTERN.test(tagId)) {
      return reply.code(400).send({ error: "tagId must be a valid UUID" });
    }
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
  app.post<{ Body: unknown }>("/tags/assign", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body as { tagName?: unknown; type?: unknown; imdbId?: unknown } | null;
    const tagName = typeof body?.tagName === "string" ? body.tagName.trim() : "";
    const type = body?.type;
    const imdbId = typeof body?.imdbId === "string" ? body.imdbId.trim() : "";

    if (!tagName) return reply.code(400).send({ error: "tagName is required" });
    if (!isValidItemType(type)) return reply.code(400).send({ error: "type must be one of: movie, series, episode" });
    if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });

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

  app.delete<{ Body: unknown }>("/tags/assign", async (request, reply) => {
    const profileId = requireProfileId(request);
    const body = request.body as { tagId?: unknown; type?: unknown; imdbId?: unknown } | null;
    const tagId = typeof body?.tagId === "string" ? body.tagId.trim() : "";
    const type = body?.type;
    const imdbId = typeof body?.imdbId === "string" ? body.imdbId.trim() : "";

    if (!tagId) return reply.code(400).send({ error: "tagId is required" });
    if (!UUID_V4_PATTERN.test(tagId)) {
      return reply.code(400).send({ error: "tagId must be a valid UUID" });
    }
    if (!isValidItemType(type)) return reply.code(400).send({ error: "type must be one of: movie, series, episode" });
    if (!imdbId) return reply.code(400).send({ error: "imdbId is required" });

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
