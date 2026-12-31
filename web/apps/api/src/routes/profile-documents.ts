import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import type { Prisma } from "@prisma/client";
import { refuseHelpGrant, resolveProfileParam } from "../lib/profile.js";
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
import { MAX_PROVIDER_KEYS, openProviderKeys, providerKeysProblem, sealProviderKeys, type ProviderKeys } from "../lib/provider-keys.js";
import {
  MAX_HOME_ROWS,
  MAX_ROW_KEY_LENGTH,
  isValidRowKey,
  dropUndecidedRows,
  loadHomeRowContext,
  keepRenamedTitles,
  mergeHomeLayout,
  pruneRows,
  readStoredRows,
  type StoredRow,
} from "../lib/home-layout.js";
import { requireProfileId } from "../lib/request-profile.js";
import { keepAddressSettings, withoutAddressSettings } from "../lib/tv-settings-addresses.js";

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

/**
 * The website's way in, write-only: someone signed in to the website can put a
 * key in for the profile's devices (the guided TV setup, #1045) and see which
 * names are set, but is never given a key back. A personal access token or
 * `API_TOKEN` gets neither: a script has no reason to hand a TV a key.
 */
const requireSessionOrDevice = async (request: FastifyRequest, reply: FastifyReply) => {
  const kind = request.auth?.kind;
  if (kind !== "session" && kind !== "device") {
    return reply
      .code(403)
      .send({ error: "Only the website or a paired TV or computer can change these keys", code: "session_required" });
  }
};

const providerKeysPatchSchema = {
  type: "object",
  properties: {
    set: { type: "object" },
    remove: { type: "array", maxItems: MAX_PROVIDER_KEYS, items: { type: "string", maxLength: 64 } },
  },
} as const;

/** What the website is told about a profile's keys: their names, never the keys. */
const providerKeyNamesView = (keys: ProviderKeys | null, stored: { version: number; updatedAt: Date } | null) => ({
  names: Object.keys(keys ?? {}).sort(),
  readable: keys !== null,
  version: stored?.version ?? 0,
  updatedAt: stored?.updatedAt.toISOString() ?? null,
});

/** How many times a patch re-reads and re-applies itself when a device saved in between. */
const PATCH_ATTEMPTS = 3;

const profileDocumentsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfileParam);

  // ─── TV settings ───
  //
  // An opaque document: validated for size and shape, never interpreted. The
  // TV app owns its schema (today `{ version, features: { <feature>: { <key>:
  // { type, value } } } }`), so a TV on a newer version can add settings
  // without this server learning about them, and the website's forms edit the
  // keys they know while carrying the rest through untouched. A helper isn't
  // sent the settings that hold an address; see lib/tv-settings-addresses.ts.

  app.get<{ Params: { id: string } }>("/profiles/:id/settings/tv", async (request, reply) => {
    // A TV checking in the foreground for a change made here sends the version it
    // holds; an unchanged document is a 304 read from the version alone (#1027).
    const ifNoneMatch = request.headers["if-none-match"];
    if (ifNoneMatch !== undefined) {
      const version = await getProfileDocumentVersion(requireProfileId(request), "tv-settings");
      if (ifNoneMatchHits(ifNoneMatch, version)) {
        return reply.code(304).header("ETag", etagFor(version)).header("Cache-Control", "no-store").send();
      }
    }
    const stored = await getProfileDocument(requireProfileId(request), "tv-settings");
    const version = stored?.version ?? 0;
    reply.header("ETag", etagFor(version)).header("Cache-Control", "no-store");
    const settings = stored?.document ?? {};
    return {
      settings: request.viaHelpGrantOnly ? withoutAddressSettings(settings) : settings,
      version,
      updatedAt: stored?.updatedAt.toISOString() ?? null,
    };
  });

  app.put<{ Params: { id: string }; Body: { settings: Record<string, unknown> } }>(
    "/profiles/:id/settings/tv",
    { schema: { body: tvSettingsBodySchema } },
    async (request, reply) => {
      const expected = requireIfMatch(request.headers["if-match"], reply);
      if (expected === null) return reply;

      const profileId = requireProfileId(request);
      let settings = request.body.settings;
      if (request.viaHelpGrantOnly) {
        // Read before the write, which only lands on `expected`: a save in
        // between is a 412, never a merge with an older document.
        const stored = await getProfileDocument(profileId, "tv-settings");
        if ((stored?.version ?? 0) !== expected) return sendVersionConflict(reply, stored);
        if (stored) settings = keepAddressSettings(settings, stored.document);
      }
      const problem = opaqueDocumentProblem(settings, MAX_TV_SETTINGS_BYTES);
      if (problem) return reply.code(400).send({ error: `settings ${problem}` });

      const result = await writeProfileDocument(profileId, "tv-settings", settings as Prisma.InputJsonValue, expected);
      if (!result.ok) return sendVersionConflict(reply, result.current);

      reply.header("ETag", etagFor(result.stored.version));
      return {
        settings: request.viaHelpGrantOnly ? withoutAddressSettings(result.stored.document) : result.stored.document,
        version: result.stored.version,
        updatedAt: result.stored.updatedAt.toISOString(),
      };
    }
  );

  // ─── Home layout ───

  app.get<{ Params: { id: string } }>("/profiles/:id/home-layout", async (request, reply) => {
    const profileId = requireProfileId(request);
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
   * back to being "not placed yet" and reappear at the end (the TV's own rows,
   * at the top) — so send every row with `hidden` set to hide one.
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

      const profileId = requireProfileId(request);
      const [stored, context] = await Promise.all([getProfileDocument(profileId, "home-layout"), loadHomeRowContext(profileId)]);
      const sent = keepRenamedTitles(pruneRows(readStoredRows({ rows: request.body.rows }), context), context);
      const rows = dropUndecidedRows(sent, readStoredRows(stored?.document), context);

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
      const stored = await getProfileDocument(requireProfileId(request), "provider-keys");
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
        requireProfileId(request),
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

  // Which keys are set, by name, for the website's forms. Never the keys.
  app.get<{ Params: { id: string } }>(
    "/profiles/:id/provider-keys/names",
    { preHandler: [requireSessionOrDevice, refuseHelpGrant] },
    async (request, reply) => {
      const stored = await getProfileDocument(requireProfileId(request), "provider-keys");
      reply.header("Cache-Control", "no-store");
      return providerKeyNamesView(stored ? openProviderKeys(stored.document) : {}, stored);
    }
  );

  // Sets or removes single keys without reading the rest back: the website
  // sends the one key typed into it, and the profile's devices pick it up on
  // their next sync (a device takes the website's key for any it hasn't changed
  // itself since). Applied to whatever is stored now, so no If-Match: the
  // names it doesn't touch are kept as a device last saved them.
  app.patch<{ Params: { id: string }; Body: { set?: Record<string, unknown>; remove?: string[] } }>(
    "/profiles/:id/provider-keys",
    {
      preHandler: [requireSessionOrDevice, refuseHelpGrant],
      schema: { body: providerKeysPatchSchema },
      config: { rateLimit: { max: 30, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const set = request.body.set ?? {};
      const remove = request.body.remove ?? [];
      const setProblem = providerKeysProblem(set);
      if (setProblem) return reply.code(400).send({ error: `set ${setProblem}` });
      if (Object.keys(set).length === 0 && remove.length === 0) {
        return reply.code(400).send({ error: "Send a key to set or a name to remove" });
      }
      reply.header("Cache-Control", "no-store");

      for (let attempt = 0; attempt < PATCH_ATTEMPTS; attempt++) {
        const stored = await getProfileDocument(requireProfileId(request), "provider-keys");
        const current = stored ? openProviderKeys(stored.document) : {};
        // Written over, keys the server can no longer read would be lost for
        // good, and the devices would take that as every key removed. A device
        // saves its own again first.
        if (current === null) {
          return reply.code(409).send({
            error:
              "This profile's saved keys can't be read since the server's encryption key changed. Open Fetch on one of its TVs or computers so it saves them again, then try once more.",
            code: "provider_keys_unreadable",
          });
        }
        const next: ProviderKeys = { ...current };
        for (const name of remove) delete next[name];
        for (const [name, key] of Object.entries(set)) next[name] = (key as string).trim();
        const problem = providerKeysProblem(next);
        if (problem) return reply.code(400).send({ error: `keys ${problem}` });

        const result = await writeProfileDocument(requireProfileId(request), "provider-keys", sealProviderKeys(next), stored?.version ?? 0);
        if (result.ok) return providerKeyNamesView(next, result.stored);
      }
      return reply.code(409).send({ error: "These keys kept changing while saving. Try again.", code: "version_conflict" });
    }
  );
};

export default profileDocumentsRoutes;
