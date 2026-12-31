import type { FastifyBaseLogger, FastifyPluginAsync, FastifyRequest } from "fastify";
import { Prisma, type ProfileAddon } from "@prisma/client";
import { prisma } from "../lib/prisma.js";
import { assertHelpStillOpen, HELP_ENDED_RESPONSE, HelpEndedError } from "../lib/help-session.js";
import { resolveProfileParam } from "../lib/profile.js";
import { outboundScopeForRequest } from "../lib/integration-owner.js";
import type { OutboundScope } from "../lib/ssrf.js";
import {
  type CachedManifest,
  type ManifestResult,
  configureUrlFor,
  fetchManifest,
  manifestUrlForLog,
  normalizeManifestUrl,
  parseManifest,
  readCachedManifest,
} from "../lib/addon-manifest.js";
import { MAX_URL_LENGTH, NON_BLANK, uuidSchema } from "../lib/request-schema.js";
import { SECRET_CONTEXT, decryptSecret, encryptSecret, secretLookupKey } from "../lib/secret-box.js";
import { pruneHomeLayoutForAddons } from "../lib/home-layout.js";
import { etagFor, getProfileDocument, parseIfMatch, touchAddonList } from "../lib/profile-document.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireProfileId } from "../lib/request-profile.js";

/**
 * Each profile's installed Stremio addons, in the order the TV lists them.
 *
 * The website edits the list one change at a time (add, toggle, reorder,
 * remove); the TV syncs it as a whole with `PUT /profiles/:id/addons`, which is
 * how its `AddonSyncService` already treats the list — a full replace.
 *
 * A manifest URL can carry the addon's credentials, so it is only ever logged
 * through `manifestUrlForLog`, and an error message never repeats it. It is
 * also encrypted at rest; the profile's own TV and website still get it in
 * full, since installing and running the addon is what they need it for. A
 * helper (Ask a helper) gets the addon's host instead (`toAddonView`), and
 * names an installed addon by its id.
 *
 * A row whose URL can't be decrypted (`API_TOKEN` changed since it was saved)
 * is treated as gone: left out of the list and not found by id, so the TV's
 * next whole-list sync replaces it and the website can install it again.
 */

/** More than any TV would run; a ceiling so the whole-list replace stays bounded. */
const MAX_ADDONS_PER_PROFILE = 100;
/** How many manifests a whole-list replace fetches at once. */
const MANIFEST_FETCH_CONCURRENCY = 4;

type AddonParams = { id: string; addonId: string };
// `id` is the profile, which `resolveProfile` checks; the addon id is the
// row's own and refused here when it can't be one.
const addonParamsSchema = {
  type: "object",
  required: ["id", "addonId"],
  properties: { id: { type: "string" }, addonId: uuidSchema },
} as const;

/** The columns that hold `manifestUrl`: its ciphertext and its lookup key. */
const storedUrl = (manifestUrl: string) => ({
  manifestUrl: encryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, manifestUrl),
  manifestUrlKey: secretLookupKey(SECRET_CONTEXT.profileAddonManifestUrl, manifestUrl),
});

type ReadableAddon = { row: ProfileAddon; manifestUrl: string; logo: string | null };

/** `row`, whose URL is known, with its logo decrypted. */
const readable = (row: ProfileAddon, manifestUrl: string): ReadableAddon => ({
  row,
  manifestUrl,
  logo: row.logo === null ? null : decryptSecret(SECRET_CONTEXT.profileAddonLogo, row.logo),
});

/** `row` with its URL and logo decrypted, or null when this key can't open the URL. */
const readAddon = (row: ProfileAddon): ReadableAddon | null => {
  const manifestUrl = decryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, row.manifestUrl);
  return manifestUrl === null ? null : readable(row, manifestUrl);
};

const readAddons = (rows: ProfileAddon[]): ReadableAddon[] =>
  rows.map(readAddon).filter((addon): addon is ReadableAddon => addon !== null);

/**
 * Whether `manifestUrl` is the website's own addon for `profileId`
 * (`/u/<profileId>/<key>/` or `/p/<profileId>/`), wherever it is served from.
 */
const isProfilesOwnAddon = (manifestUrl: string, profileId: string): boolean => {
  const { pathname } = new URL(manifestUrl);
  return pathname.endsWith(`/p/${profileId}/manifest.json`) || pathname.includes(`/u/${profileId}/`);
};

const toAddonData = ({ row, manifestUrl, logo }: ReadableAddon) => {
  const manifest = readCachedManifest(row.manifest);
  return {
    id: row.id,
    manifestUrl,
    host: new URL(manifestUrl).host,
    /** This website's own addon for the profile: its lists, and nobody else's. */
    ownAddon: isProfilesOwnAddon(manifestUrl, row.profileId),
    position: row.position,
    enabled: row.enabled,
    addonId: row.addonId,
    name: row.name,
    version: row.version,
    description: row.description,
    logo,
    types: manifest?.types ?? [],
    resources: manifest?.resources ?? [],
    catalogs: manifest?.catalogs ?? [],
    configurable: manifest?.configurable ?? false,
    configureUrl: manifest?.configurable ? configureUrlFor(manifestUrl) : null,
    // False when the manifest has never been fetched: the addon is kept and
    // named by its host, but its catalogs are unknown.
    reachable: manifest !== null,
    manifestFetchedAt: row.manifestFetchedAt?.toISOString() ?? null,
  };
};

/**
 * An addon as this request may see it. For someone a help session let in, the
 * addresses are left out: they can hold a debrid key, which would go on working
 * after the session ends. The logo goes too, as an addon can serve it from under
 * its configured path.
 */
const toAddonView = (request: FastifyRequest) => (addon: ReadableAddon) => {
  const data = toAddonData(addon);
  return request.viaHelpGrantOnly ? { ...data, manifestUrl: null, configureUrl: null, logo: null } : data;
};

const listAddons = async (profileId: string): Promise<ReadableAddon[]> =>
  readAddons(
    await prisma.profileAddon.findMany({ where: { profileId }, orderBy: [{ position: "asc" }, { createdAt: "asc" }] })
  );

/** One of the profile's addons by id, or null when it is missing or unreadable. */
const findAddon = async (id: string, profileId: string): Promise<ReadableAddon | null> => {
  const row = await prisma.profileAddon.findFirst({ where: { id, profileId } });
  return row && readAddon(row);
};

/**
 * The columns a manifest fills in. The logo is encrypted like the address: an
 * addon can serve it from under its configured path, key and all.
 */
const manifestColumns = (manifest: CachedManifest, fetchedAt: Date) => ({
  addonId: manifest.id,
  name: manifest.name,
  version: manifest.version,
  description: manifest.description,
  logo: manifest.logo === null ? null : encryptSecret(SECRET_CONTEXT.profileAddonLogo, manifest.logo),
  manifest: { ...manifest, logo: null } as unknown as Prisma.InputJsonValue,
  manifestFetchedAt: fetchedAt,
});

/** A name for an addon whose manifest couldn't be read: the one given, or its host. */
const fallbackName = (manifestUrl: string, given?: string | null): string => {
  if (given?.trim()) return given.trim().slice(0, 300);
  try {
    return new URL(manifestUrl).host;
  } catch {
    return "Addon";
  }
};

/**
 * The server's own fetch first; a manifest the caller sent is the fallback.
 *
 * The fallback exists for addons this server can't reach but the caller can:
 * the website's own addon on a public URL the API container can't resolve, or
 * an addon the TV reaches over a network the server isn't on. It is parsed by
 * the same rules, so it is never stored as anything but a valid manifest.
 */
const resolveManifest = async (
  manifestUrl: string,
  supplied: unknown,
  scope: OutboundScope,
  log: FastifyBaseLogger
): Promise<ManifestResult> => {
  const fetched = await fetchManifest(manifestUrl, scope);
  if (!fetched.ok) {
    log.info({ addon: manifestUrlForLog(manifestUrl), reason: fetched.reason, detail: fetched.detail }, "Addon manifest rejected");
  }
  if (fetched.ok || supplied === undefined || supplied === null) {
    return fetched;
  }
  const parsed = parseManifest(supplied);
  return parsed.ok ? parsed : fetched;
};

const addAddonBodySchema = {
  type: "object",
  required: ["manifestUrl"],
  properties: {
    manifestUrl: { type: "string", pattern: NON_BLANK, maxLength: MAX_URL_LENGTH },
    manifest: { type: "object" },
  },
} as const;

const patchAddonBodySchema = {
  type: "object",
  properties: {
    enabled: { type: "boolean" },
    manifestUrl: { type: "string", pattern: NON_BLANK, maxLength: MAX_URL_LENGTH },
    manifest: { type: "object" },
  },
} as const;

const orderBodySchema = {
  type: "object",
  required: ["ids"],
  properties: {
    ids: { type: "array", maxItems: MAX_ADDONS_PER_PROFILE, items: { type: "string", maxLength: 36 } },
  },
} as const;

const replaceBodySchema = {
  type: "object",
  required: ["addons"],
  properties: {
    addons: {
      type: "array",
      maxItems: MAX_ADDONS_PER_PROFILE,
      items: {
        type: "object",
        properties: {
          id: uuidSchema,
          manifestUrl: { type: "string", pattern: NON_BLANK, maxLength: MAX_URL_LENGTH },
          enabled: { type: "boolean" },
          name: { type: "string", maxLength: 300 },
          manifest: { type: "object" },
        },
      },
    },
  },
} as const;

/** An addon by its address, or an installed one by its `id`, for a caller that isn't shown addresses. */
type ReplaceEntry = { id?: string; manifestUrl?: string; enabled?: boolean; name?: string; manifest?: unknown };

/** Runs `work` over `items`, at most `limit` at a time, keeping their order. */
const mapLimited = async <T, R>(items: T[], limit: number, work: (item: T) => Promise<R>): Promise<R[]> => {
  const results = new Array<R>(items.length);
  let next = 0;
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (next < items.length) {
      const index = next++;
      results[index] = await work(items[index]!);
    }
  });
  await Promise.all(workers);
  return results;
};

const profileAddonsRoutes: FastifyPluginAsync = async (app) => {
  app.addHook("preHandler", resolveProfileParam);
  app.setErrorHandler((error, _request, reply) => {
    if (error instanceof HelpEndedError) return reply.code(403).send(HELP_ENDED_RESPONSE);
    throw error;
  });

  app.get<{ Params: { id: string } }>("/profiles/:id/addons", async (request) => {
    const [rows, marker] = await Promise.all([
      listAddons(requireProfileId(request)),
      getProfileDocument(requireProfileId(request), "addon-list"),
    ]);
    // Null until the list is first changed from anywhere, which is how a TV
    // pairing for the first time knows to hand the website its own addons.
    // `version` is what a whole-list replace names in `If-Match` (#1522).
    return {
      addons: rows.map(toAddonView(request)),
      updatedAt: marker?.updatedAt.toISOString() ?? null,
      version: marker?.version ?? 0,
    };
  });

  /** Install one addon by manifest URL, at the end of the list. */
  app.post<{ Params: { id: string }; Body: { manifestUrl: string; manifest?: unknown } }>(
    "/profiles/:id/addons",
    { schema: { body: addAddonBodySchema }, config: { rateLimit: { max: 30, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const manifestUrl = normalizeManifestUrl(request.body.manifestUrl);
      if (!manifestUrl) {
        return reply.code(400).send({
          error: "That isn't an addon manifest address. It should start with https:// (or stremio://) and end in /manifest.json.",
        });
      }

      const existing = await prisma.profileAddon.findMany({ where: { profileId } });
      if (readAddons(existing).some((addon) => addon.manifestUrl === manifestUrl)) {
        return reply.code(409).send({ error: "That addon is already installed on this profile." });
      }
      if (existing.length >= MAX_ADDONS_PER_PROFILE) {
        return reply.code(400).send({ error: `A profile can have at most ${MAX_ADDONS_PER_PROFILE} addons.` });
      }

      const scope = await outboundScopeForRequest(request, requireProfileId(request));
      const result = await resolveManifest(manifestUrl, request.body.manifest, scope, request.log);
      if (!result.ok) return reply.code(400).send({ error: result.reason, code: "manifest_invalid" });

      const position = existing.reduce((max, row) => Math.max(max, row.position + 1), 0);
      try {
        const created = await prisma.$transaction(async (tx) => {
          await assertHelpStillOpen(tx, request);
          return tx.profileAddon.create({
            data: { profileId, ...storedUrl(manifestUrl), position, enabled: true, ...manifestColumns(result.manifest, new Date()) },
          });
        });
        await touchAddonList(profileId);
        return reply.code(201).send({ addon: toAddonView(request)(readable(created, manifestUrl)) });
      } catch (error) {
        // Two adds of the same URL racing past the check above.
        if (isUniqueConstraintError(error)) {
          return reply.code(409).send({ error: "That addon is already installed on this profile." });
        }
        throw error;
      }
    }
  );

  /**
   * Turn an addon on or off, or point it at a new manifest URL — what an addon's
   * configure page hands back after its settings change.
   */
  app.patch<{ Params: AddonParams; Body: { enabled?: boolean; manifestUrl?: string; manifest?: unknown } }>(
    "/profiles/:id/addons/:addonId",
    { schema: { params: addonParamsSchema, body: patchAddonBodySchema } },
    async (request, reply) => {
      const { addonId } = request.params;
      const addon = await findAddon(addonId, requireProfileId(request));
      if (!addon) return reply.code(404).send({ error: "Addon not found" });
      const { row } = addon;
      let nextUrl = addon.manifestUrl;

      const data: Prisma.ProfileAddonUpdateInput = {};
      if (request.body.enabled !== undefined) data.enabled = request.body.enabled;

      if (request.body.manifestUrl !== undefined) {
        const manifestUrl = normalizeManifestUrl(request.body.manifestUrl);
        if (!manifestUrl) {
          return reply.code(400).send({ error: "That isn't an addon manifest address. It should end in /manifest.json." });
        }
        if (manifestUrl !== addon.manifestUrl) {
          const scope = await outboundScopeForRequest(request, requireProfileId(request));
          const result = await resolveManifest(manifestUrl, request.body.manifest, scope, request.log);
          if (!result.ok) return reply.code(400).send({ error: result.reason, code: "manifest_invalid" });
          Object.assign(data, { ...storedUrl(manifestUrl), ...manifestColumns(result.manifest, new Date()) });
          nextUrl = manifestUrl;
        }
      }

      if (Object.keys(data).length === 0) {
        return reply.code(400).send({ error: "enabled or manifestUrl must be provided" });
      }

      try {
        const updated = await prisma.$transaction(async (tx) => {
          await assertHelpStillOpen(tx, request);
          return tx.profileAddon.update({ where: { id: row.id }, data });
        });
        await touchAddonList(row.profileId);
        return { addon: toAddonView(request)(readable(updated, nextUrl)) };
      } catch (error) {
        if (isUniqueConstraintError(error)) {
          return reply.code(409).send({ error: "That addon is already installed on this profile." });
        }
        throw error;
      }
    }
  );

  /** Fetch the manifest again, for a new version or catalogs the addon added. */
  app.post<{ Params: AddonParams }>(
    "/profiles/:id/addons/:addonId/refresh",
    { schema: { params: addonParamsSchema }, config: { rateLimit: { max: 30, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const { addonId } = request.params;
      const addon = await findAddon(addonId, requireProfileId(request));
      if (!addon) return reply.code(404).send({ error: "Addon not found" });
      const { row, manifestUrl } = addon;

      const result = await fetchManifest(manifestUrl, await outboundScopeForRequest(request, row.profileId));
      if (!result.ok) {
        request.log.info(
          { addon: manifestUrlForLog(manifestUrl), reason: result.reason, detail: result.detail },
          "Addon manifest refresh failed"
        );
        return reply.code(502).send({ error: result.reason, code: "manifest_unreachable" });
      }
      const updated = await prisma.profileAddon.update({
        where: { id: row.id },
        data: manifestColumns(result.manifest, new Date()),
      });
      return { addon: toAddonView(request)(readable(updated, manifestUrl)) };
    }
  );

  app.delete<{ Params: AddonParams }>(
    "/profiles/:id/addons/:addonId",
    { schema: { params: addonParamsSchema } },
    async (request, reply) => {
      const { addonId } = request.params;
      const profileId = requireProfileId(request);
      const { count } = await prisma.profileAddon.deleteMany({ where: { id: addonId, profileId } });
      if (count === 0) return reply.code(404).send({ error: "Addon not found" });
      await touchAddonList(profileId);
      // The removed addon's rows leave the Home layout with it, so the TV doesn't
      // keep a gap where they were.
      await pruneHomeLayoutForAddons(profileId);
      return reply.code(204).send();
    }
  );

  /** A new order for the installed addons: every id, once each. */
  app.put<{ Params: { id: string }; Body: { ids: string[] } }>(
    "/profiles/:id/addons/order",
    { schema: { body: orderBodySchema } },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const { ids } = request.body;
      const rows = await prisma.profileAddon.findMany({ where: { profileId } });
      // Every addon the caller can see; an unreadable one goes after them.
      const known = new Set(readAddons(rows).map((addon) => addon.row.id));
      if (new Set(ids).size !== ids.length || ids.length !== known.size || ids.some((id) => !known.has(id))) {
        return reply.code(400).send({ error: "ids must list every installed addon exactly once" });
      }
      const hidden = rows.filter((row) => !known.has(row.id)).map((row) => row.id);

      await prisma.$transaction(
        [...ids, ...hidden].map((id, position) => prisma.profileAddon.update({ where: { id }, data: { position } }))
      );
      await touchAddonList(profileId);
      return { addons: (await listAddons(profileId)).map(toAddonView(request)) };
    }
  );

  /**
   * Replace the whole list, in order — the TV's sync. Addons already installed
   * keep their cached manifest; new ones are fetched (or read from the
   * `manifest` the TV sent), and one that can't be read is still kept, named by
   * the `name` sent or its host, so a TV's list survives the round trip intact.
   *
   * With `If-Match` naming the version the device last read, a list changed
   * somewhere else since is not replaced: the answer is a 412 carrying the list
   * as it is now, for the device to merge its own changes into and send again
   * (#1522). Without it the list is replaced as it always was, for devices that
   * predate versions.
   */
  app.put<{ Params: { id: string }; Body: { addons: ReplaceEntry[] } }>(
    "/profiles/:id/addons",
    { schema: { body: replaceBodySchema }, config: { rateLimit: { max: 30, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const profileId = requireProfileId(request);
      const ifMatch = parseIfMatch(request.headers["if-match"]);
      if (ifMatch === null) return reply.code(400).send({ error: 'If-Match must be a version, like "3"' });
      const sendConflict = async () => {
        const [rows, marker] = await Promise.all([listAddons(profileId), getProfileDocument(profileId, "addon-list")]);
        const version = marker?.version ?? 0;
        reply.header("ETag", etagFor(version));
        return reply.code(412).send({
          error: "These addons were changed somewhere else since you loaded them.",
          code: "version_conflict",
          version,
          addons: rows.map(toAddonView(request)),
          updatedAt: marker?.updatedAt.toISOString() ?? null,
        });
      };
      // Checked before any manifest is fetched; the write below checks it again.
      if (ifMatch !== undefined && ifMatch !== ((await getProfileDocument(profileId, "addon-list"))?.version ?? 0)) {
        return sendConflict();
      }

      const existing = readAddons(await prisma.profileAddon.findMany({ where: { profileId } }));
      const urlById = new Map(existing.map(({ row, manifestUrl }) => [row.id, manifestUrl]));
      const entries: (ReplaceEntry & { manifestUrl: string })[] = [];
      const seen = new Set<string>();
      for (const [index, entry] of request.body.addons.entries()) {
        const installedUrl = entry.id === undefined ? undefined : urlById.get(entry.id);
        if (entry.id !== undefined && installedUrl === undefined) {
          return reply.code(400).send({ error: `addons.${index}.id isn't an addon installed on this profile` });
        }
        const manifestUrl = installedUrl ?? normalizeManifestUrl(entry.manifestUrl ?? "");
        if (!manifestUrl) {
          return reply.code(400).send({ error: `addons.${index}.manifestUrl isn't an addon manifest address` });
        }
        // A list naming the same addon twice keeps its first position, as the
        // TV's own list does.
        if (seen.has(manifestUrl)) continue;
        seen.add(manifestUrl);
        entries.push({ ...entry, manifestUrl });
      }

      const byUrl = new Map(existing.map(({ row, manifestUrl }) => [manifestUrl, row]));
      // What the sync keeps; everything else goes, unreadable rows included.
      const keptIds = entries.flatMap((entry) => byUrl.get(entry.manifestUrl)?.id ?? []);
      const fetchedAt = new Date();
      const scope = await outboundScopeForRequest(request, profileId);

      const fresh = await mapLimited(
        entries.filter((entry) => !byUrl.has(entry.manifestUrl)),
        MANIFEST_FETCH_CONCURRENCY,
        async (entry) => [entry.manifestUrl, await resolveManifest(entry.manifestUrl, entry.manifest, scope, request.log)] as const
      );
      const manifestsByUrl = new Map(fresh);

      const written = await prisma.$transaction(async (tx) => {
        await assertHelpStillOpen(tx, request);
        // The version is claimed first, in the same transaction as the rows, so
        // two devices that read the same version can't both replace the list.
        if (ifMatch !== undefined && !(await claimAddonListVersion(tx, profileId, ifMatch))) return false;
        await tx.profileAddon.deleteMany({ where: { profileId, id: { notIn: keptIds } } });
        for (const [position, entry] of entries.entries()) {
          const enabled = entry.enabled ?? true;
          const current = byUrl.get(entry.manifestUrl);
          if (current) {
            await tx.profileAddon.update({ where: { id: current.id }, data: { position, enabled } });
            continue;
          }
          const result = manifestsByUrl.get(entry.manifestUrl);
          const columns = result?.ok
            ? manifestColumns(result.manifest, fetchedAt)
            : { name: fallbackName(entry.manifestUrl, entry.name) };
          await tx.profileAddon.create({
            data: { profileId, ...storedUrl(entry.manifestUrl), position, enabled, ...columns },
          });
        }
        return true;
      });
      if (!written) return sendConflict();

      if (ifMatch === undefined) await touchAddonList(profileId);
      await pruneHomeLayoutForAddons(profileId);
      const [rows, marker] = await Promise.all([listAddons(profileId), getProfileDocument(profileId, "addon-list")]);
      return {
        addons: rows.map(toAddonView(request)),
        updatedAt: marker?.updatedAt.toISOString() ?? null,
        version: marker?.version ?? 0,
      };
    }
  );
};

/**
 * Moves the `addon-list` marker on from `expected`, the version a whole-list
 * replace was based on; false when the list is at another version now.
 * Version 0 is "never set", which only a first write can claim.
 */
const claimAddonListVersion = async (
  tx: Prisma.TransactionClient,
  profileId: string,
  expected: number
): Promise<boolean> => {
  const updatedAt = new Date();
  if (expected === 0) {
    const { count } = await tx.profileDocument.createMany({
      data: [{ profileId, kind: "addon-list", document: {}, version: 1, updatedAt }],
      skipDuplicates: true,
    });
    return count === 1;
  }
  const { count } = await tx.profileDocument.updateMany({
    where: { profileId, kind: "addon-list", version: expected },
    data: { version: { increment: 1 }, updatedAt },
  });
  return count === 1;
};

export default profileAddonsRoutes;
