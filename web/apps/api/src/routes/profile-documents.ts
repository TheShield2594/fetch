import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import type { Prisma } from "@prisma/client";
import { resolveProfileParam } from "../lib/profile.js";
import {
  MAX_TV_SETTINGS_BYTES,
  etagFor,
  getProfileDocument,
  getProfileDocumentVersion,
  ifNoneMatchHits,
  opaqueDocumentProblem,
  requireIfMatch,
  sendVersionConflict,
  writeProfileDocument,
} from "../lib/profile-document.js";
import { openProviderKeys, providerKeysProblem, sealProviderKeys, type ProviderKeys } from "../lib/provider-keys.js";
import {
  MAX_HOME_ROWS,
  MAX_ROW_KEY_LENGTH,
  isValidRowKey,
  loadHomeRowContext,
  keepRenamedTitles,
  mergeHomeLayout,
  pruneRows,
  readStoredRows,
  type StoredRow,
} from "../lib/home-layout.js";

/**
 * The per-profile documents a TV or computer syncs as a whole: its settings,
 * its Home layout, and the API keys typed into it. Each is read with a version
 * and written with `If-Match` naming it — see lib/profile-document.ts for why.
 */

const tvSettingsBodySchema = {
  type: "object",
  required: ["settings"],
  properties: { settings: { type: "object" } },
} as const;

const homeLayoutBodySchema = {
  type: "object",
  required: ["rows"],
  properties: {
    rows: {
      type: "array",
      maxItems: MAX_HOME_ROWS,
      items: {
        type: "object",
        required: ["key"],
        properties: {
          key: { type: "string", maxLength: MAX_ROW_KEY_LENGTH },
          hidden: { type: "boolean" },
          title: { type: "string", maxLength: 300 },
        },
      },
    },
  },
} as const;

const providerKeysBodySchema = {
  type: "object",
  required: ["keys"],
  properties: { keys: { type: "object" } },
} as const;

/**
 * API keys go only to a paired TV or computer, which is what uses them. A
 * browser session has no use for one, and a page that could read them would
 * make every script on it able to.
 */
const requireDevice = async (request: FastifyRequest, reply: FastifyReply) => {
  if (request.auth?.kind !== "device") {
    return reply.code(403).send({ error: "Only a paired TV or computer can read or change these keys", code: "device_required" });
  }
};

const profileDocumentsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfileParam);

  // ─── TV settings ───
  //
  // An opaque document: validated for size and shape, never interpreted. The
  // TV app owns its schema (today `{ version, features: { <feature>: { <key>:
  // { type, value } } } }`), so a TV on a newer version can add settings
  // without this server learning about them, and the website's forms edit the
  // keys they know while carrying the rest through untouched.

  app.get<{ Params: { id: string } }>("/profiles/:id/settings/tv", async (request, reply) => {
    // A TV checking in the foreground for a change made here sends the version it
    // holds; an unchanged document is a 304 read from the version alone (#1027).
    const ifNoneMatch = request.headers["if-none-match"];
    if (ifNoneMatch !== undefined) {
      const version = await getProfileDocumentVersion(request.profileId!, "tv-settings");
      if (ifNoneMatchHits(ifNoneMatch, version)) {
        return reply.code(304).header("ETag", etagFor(version)).header("Cache-Control", "no-store").send();
      }
    }
    const stored = await getProfileDocument(request.profileId!, "tv-settings");
    const version = stored?.version ?? 0;
    reply.header("ETag", etagFor(version)).header("Cache-Control", "no-store");
    return { settings: stored?.document ?? {}, version, updatedAt: stored?.updatedAt.toISOString() ?? null };
  });

  app.put<{ Params: { id: string }; Body: { settings: Record<string, unknown> } }>(
    "/profiles/:id/settings/tv",
    { schema: { body: tvSettingsBodySchema } },
    async (request, reply) => {
      const expected = requireIfMatch(request.headers["if-match"], reply);
      if (expected === null) return reply;

      const problem = opaqueDocumentProblem(request.body.settings, MAX_TV_SETTINGS_BYTES);
      if (problem) return reply.code(400).send({ error: `settings ${problem}` });

      const result = await writeProfileDocument(
        request.profileId!,
        "tv-settings",
        request.body.settings as Prisma.InputJsonValue,
        expected
      );
      if (!result.ok) return sendVersionConflict(reply, result.current);

      reply.header("ETag", etagFor(result.stored.version));
      return {
        settings: result.stored.document,
        version: result.stored.version,
        updatedAt: result.stored.updatedAt.toISOString(),
      };
    }
  );

  // ─── Home layout ───

  app.get<{ Params: { id: string } }>("/profiles/:id/home-layout", async (request, reply) => {
    const profileId = request.profileId!;
    const [stored, context] = await Promise.all([
      getProfileDocument(profileId, "home-layout"),
      loadHomeRowContext(profileId),
    ]);
    const version = stored?.version ?? 0;
    reply.header("ETag", etagFor(version)).header("Cache-Control", "no-store");
    return {
      rows: mergeHomeLayout(readStoredRows(stored?.document), context),
      version,
      updatedAt: stored?.updatedAt.toISOString() ?? null,
    };
  });

  /**
   * The whole order, as it should appear. Rows left out aren't hidden — they go
   * back to being "not placed yet" and reappear at the end — so send every row
   * with `hidden` set to hide one.
   */
  app.put<{ Params: { id: string }; Body: { rows: StoredRow[] } }>(
    "/profiles/:id/home-layout",
    { schema: { body: homeLayoutBodySchema } },
    async (request, reply) => {
      const expected = requireIfMatch(request.headers["if-match"], reply);
      if (expected === null) return reply;

      const invalid = request.body.rows.findIndex((row) => !isValidRowKey(row.key));
      if (invalid !== -1) {
        return reply.code(400).send({ error: `rows.${invalid}.key isn't a row key, like "addon:<id>:<type>:<catalog>" or "list:<id>"` });
      }

      const profileId = request.profileId!;
      const context = await loadHomeRowContext(profileId);
      const rows = keepRenamedTitles(pruneRows(readStoredRows({ rows: request.body.rows }), context), context);

      const result = await writeProfileDocument(
        profileId,
        "home-layout",
        { rows },
        expected
      );
      if (!result.ok) return sendVersionConflict(reply, result.current);

      reply.header("ETag", etagFor(result.stored.version));
      return {
        rows: mergeHomeLayout(rows, context),
        version: result.stored.version,
        updatedAt: result.stored.updatedAt.toISOString(),
      };
    }
  );

  // ─── Provider keys ───
  //
  // The API keys typed into one of the profile's devices, for its other
  // devices to pick up (lib/provider-keys.ts). A versioned document like the
  // two above, stored encrypted and never read by the website itself.

  app.get<{ Params: { id: string } }>(
    "/profiles/:id/provider-keys",
    { preHandler: requireDevice },
    async (request, reply) => {
      const stored = await getProfileDocument(request.profileId!, "provider-keys");
      const version = stored?.version ?? 0;
      reply.header("ETag", etagFor(version)).header("Cache-Control", "no-store");
      const keys = stored ? openProviderKeys(stored.document) : {};
      // Unreadable (the server's encryption key changed): say so rather than
      // "no keys", which a device would take as every key having been removed.
      return {
        keys: keys ?? {},
        readable: keys !== null,
        version,
        updatedAt: stored?.updatedAt.toISOString() ?? null,
      };
    }
  );

  app.put<{ Params: { id: string }; Body: { keys: ProviderKeys } }>(
    "/profiles/:id/provider-keys",
    { preHandler: requireDevice, schema: { body: providerKeysBodySchema } },
    async (request, reply) => {
      const expected = requireIfMatch(request.headers["if-match"], reply);
      if (expected === null) return reply;

      const problem = providerKeysProblem(request.body.keys);
      if (problem) return reply.code(400).send({ error: `keys ${problem}` });

      const result = await writeProfileDocument(
        request.profileId!,
        "provider-keys",
        sealProviderKeys(request.body.keys),
        expected
      );
      if (!result.ok) return sendVersionConflict(reply, result.current);

      reply.header("ETag", etagFor(result.stored.version)).header("Cache-Control", "no-store");
      return {
        keys: request.body.keys,
        readable: true,
        version: result.stored.version,
        updatedAt: result.stored.updatedAt.toISOString(),
      };
    }
  );
};

export default profileDocumentsRoutes;
