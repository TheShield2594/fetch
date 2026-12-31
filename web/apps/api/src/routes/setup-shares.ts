import type { FastifyPluginAsync, FastifyReply, FastifyRequest } from "fastify";
import { isFetchProfileAddonUrl } from "@fetch/shared/home-folders";
import { prisma } from "../lib/prisma.js";
import { canUnlockProfile, findOwnedProfile, resolveProfileParam } from "../lib/profile.js";
import { findAddonsProfileId } from "../lib/help-session.js";
import { getProfileCollections, peekProfileCollections } from "../lib/profile-collections.js";
import { getProfileDocument, getProfileDocumentVersion } from "../lib/profile-document.js";
import { decryptSecret, encryptSecret, SECRET_CONTEXT } from "../lib/secret-box.js";
import { normalizeManifestUrl } from "../lib/addon-manifest.js";
import { outboundScopeForOwner } from "../lib/integration-owner.js";
import { guardedFetch, readBodyText } from "../lib/ssrf.js";
import { beginAttempt, releaseAttempt } from "../lib/attempt-lockout.js";
import { recordAccountEvent } from "../lib/account-events.js";
import { UUID_V4_PATTERN } from "../lib/types.js";
import {
  formatSetupCode,
  generateSetupCode,
  hashSetupCode,
  oldHashSetupCode,
  isSetupCode,
  MAX_OPEN_SETUP_SHARES,
  normalizeSetupCode,
  parseRemoteSnapshot,
  parseSetupLink,
  SETUP_SHARE_TTL_MS,
  shareableHomeFolders,
  type SetupSnapshot,
} from "../lib/setup-share.js";
import { isUniqueConstraintError } from "../lib/prisma-tolerant.js";
import { requireProfileId } from "../lib/request-profile.js";
import { withoutAddressSettings } from "../lib/tv-settings-addresses.js";
import { MAX_URL_LENGTH, nullable, stringParams } from "../lib/request-schema.js";

/*
 * Share my setup (lib/setup-share.ts).
 *
 * - `GET    /profiles/:id/setup-shares/candidates`  what could go in a link
 * - `POST   /profiles/:id/setup-shares`             make a link
 * - `GET    /setup-shares`                          the account's open links
 * - `DELETE /setup-shares/:id`                      turn one off
 * - `GET    /shared/setups/:code`                   a link's contents: public, the code is the credential
 * - `GET    /shared/setups/:code/home-folders.json` its Home folders alone, as the TV's "Import from URL" reads them
 * - `POST   /setup-shares/open`                     a link or code typed on this website, from here or elsewhere
 */

const WEB_PUBLIC = (process.env.FETCH_WEB_PUBLIC ?? process.env.WEB_PUBLIC_BASE)?.trim().replace(/\/+$/, "") || null;
const API_PUBLIC = process.env.FETCH_API_PUBLIC?.trim().replace(/\/+$/, "") || null;

const NOT_FOUND = "That link isn't one, or it was turned off or has run out.";
const REMOTE_TIMEOUT_MS = 10_000;
/** The settings a share may carry (lib/setup-share.ts) with room for its addons and the rest. */
const MAX_REMOTE_BYTES = 1024 * 1024;
const MAX_LABEL = 60;

/** The link a friend opens: this website's page for the share, with where its API is. */
// Null without both public addresses: the website then builds the link from
// where it is served and its API base, so another website always knows where
// to ask.
export const setupShareLink = (code: string): string | null =>
  WEB_PUBLIC && API_PUBLIC
    ? `${WEB_PUBLIC}/shared/setup/${formatSetupCode(code)}?api=${encodeURIComponent(API_PUBLIC)}`
    : null;

const requireSignedIn = async (request: FastifyRequest, reply: FastifyReply) => {
  if (request.auth?.kind !== "session") {
    return reply.code(403).send({ error: "Sign in to the Fetch website to share a setup", code: "session_required" });
  }
};

/** The profile's own, never one only a help session opened (Ask a helper), its PIN not given: only its owner shares it. */
const requireOwnProfile = async (request: FastifyRequest<{ Params: { id: string } }>, reply: FastifyReply) => {
  const profile = await findOwnedProfile(request, request.params.id);
  if (!profile || request.viaHelpGrantOnly) return reply.code(404).send({ error: "Profile not found" });
};

/**
 * The addons a profile's TVs run, readable, without Fetch's own; null when
 * they are the main profile's and its PIN hasn't been passed, as asking for
 * them there directly would be refused.
 */
const shareableAddons = async (request: FastifyRequest, profileId: string, addonsProfileId: string) => {
  if (addonsProfileId !== profileId && !(await canUnlockProfile(request, addonsProfileId))) return null;
  const rows = await prisma.profileAddon.findMany({
    where: { profileId: addonsProfileId },
    orderBy: [{ position: "asc" }, { createdAt: "asc" }],
    select: { id: true, name: true, manifestUrl: true, enabled: true },
  });
  return rows.flatMap((row) => {
    const manifestUrl = decryptSecret(SECRET_CONTEXT.profileAddonManifestUrl, row.manifestUrl);
    if (!manifestUrl || isFetchProfileAddonUrl(manifestUrl)) return [];
    return [{ id: row.id, name: row.name, manifestUrl, enabled: row.enabled }];
  });
};

type ShareRow = {
  id: string;
  code: string;
  label: string;
  addonCount: number;
  hasSettings: boolean;
  homeFolderCount: number;
  createdAt: Date;
  expiresAt: Date;
  profileId: string;
};

const toShareView = (row: ShareRow) => {
  const code = decryptSecret(SECRET_CONTEXT.setupShareCode, row.code);
  return {
    id: row.id,
    profileId: row.profileId,
    label: row.label,
    addonCount: row.addonCount,
    hasSettings: row.hasSettings,
    homeFolderCount: row.homeFolderCount,
    createdAt: row.createdAt.toISOString(),
    expiresAt: row.expiresAt.toISOString(),
    code: code ? formatSetupCode(code) : null,
    link: code ? setupShareLink(code) : null,
  };
};

const openShareWhere = (now: Date) => ({ revokedAt: null, expiresAt: { gt: now } });

/** An open share's contents by its code, or null. */
const findShareByCode = async (code: string, now = new Date()) => {
  const byHash = (codeHash: string) => prisma.setupShare.findUnique({ where: { codeHash } });
  const row = (await byHash(hashSetupCode(code))) ?? (await byHash(oldHashSetupCode(code)));
  if (!row || row.revokedAt || row.expiresAt <= now) return null;
  const json = decryptSecret(SECRET_CONTEXT.setupShareSnapshot, row.snapshot);
  if (!json) return null;
  const snapshot = JSON.parse(json) as SetupSnapshot;
  return { label: row.label, expiresAt: row.expiresAt.toISOString(), ...snapshot };
};

const UNREACHABLE = "That website didn't answer. Check the link, or try again later.";

type OpenedShare =
  | { share: (SetupSnapshot & { label: string; expiresAt: string }) | null }
  | { status: number; error: string };

/** Another website's share, asked of its API by this server (never the browser: see lib/setup-share.ts). */
const openRemoteShare = async (apiBase: string, code: string, accountId: string): Promise<OpenedShare> => {
  let response: Response | null;
  try {
    response = await guardedFetch(
      `${apiBase}/shared/setups/${formatSetupCode(code)}`,
      await outboundScopeForOwner(accountId),
      { headers: { Accept: "application/json" }, signal: AbortSignal.timeout(REMOTE_TIMEOUT_MS) }
    );
  } catch {
    return { status: 502, error: UNREACHABLE };
  }
  if (!response) return { status: 400, error: "That address isn't one this server may fetch." };
  if (!response.ok) {
    await response.body?.cancel().catch(() => undefined);
    return response.status === 404 ? { share: null } : { status: 502, error: UNREACHABLE };
  }
  let share: ReturnType<typeof parseRemoteSnapshot>;
  try {
    share = parseRemoteSnapshot(JSON.parse(await readBodyText(response, MAX_REMOTE_BYTES)));
  } catch {
    share = null;
  }
  return share ? { share } : { status: 502, error: "That website answered, but not with a shared setup." };
};


// What to share. addonIds and includeSettings are required; the folder rows
// to share (by id), whether their addon addresses go too, and a label are
// optional. A blank label falls back to the profile's name.
const createShareBodySchema = {
  type: "object",
  required: ["addonIds", "includeSettings"],
  properties: {
    addonIds: { type: "array", items: { type: "string" } },
    includeSettings: { type: "boolean" },
    label: nullable({}, "string"),
    homeFolderIds: nullable({ items: { type: "string" } }, "array"),
    keepAddonUrls: nullable({}, "boolean"),
  },
} as const;

type CreateShareBody = {
  addonIds: string[];
  includeSettings: boolean;
  label?: string | null;
  homeFolderIds?: string[] | null;
  keepAddonUrls?: boolean | null;
};

// A pasted link or code. Whether it is one is parseSetupLink's call, which
// answers a person who pasted the wrong thing in words they can act on.
// Room for a website address with the API's own in its query.
const MAX_SETUP_LINK_LENGTH = 2 * MAX_URL_LENGTH;
const openShareBodySchema = {
  type: "object",
  required: ["link"],
  properties: { link: { type: "string", maxLength: MAX_SETUP_LINK_LENGTH } },
} as const;

const setupShareRoutes: FastifyPluginAsync = async (app) => {
  // ─── The sharer ───

  app.get<{ Params: { id: string } }>(
    "/profiles/:id/setup-shares/candidates",
    { preHandler: [requireSignedIn, resolveProfileParam, requireOwnProfile] },
    async (request) => {
      const addonsProfileId = await findAddonsProfileId(requireProfileId(request));
      const [addons, settingsVersion, collections] = await Promise.all([
        shareableAddons(request, requireProfileId(request), addonsProfileId),
        getProfileDocumentVersion(requireProfileId(request), "tv-settings"),
        peekProfileCollections(requireProfileId(request)),
      ]);
      // The rows that would still hold something once the sharer's own lists are left out.
      const homeFolders = (shareableHomeFolders(collections?.collections, true) ?? []).map((row) => ({
        id: row.id,
        title: row.title,
        folderCount: row.folders.length,
      }));
      return { addons: addons ?? [], addonsLocked: addons === null, hasSettings: settingsVersion > 0, homeFolders };
    }
  );

  app.post<{ Params: { id: string }; Body: CreateShareBody }>(
    "/profiles/:id/setup-shares",
    {
      schema: { body: createShareBodySchema },
      preHandler: [requireSignedIn, resolveProfileParam, requireOwnProfile],
      config: { rateLimit: { max: 10, timeWindow: "1 minute" } },
    },
    async (request, reply) => {
      const accountId = request.auth!.kind === "session" ? request.auth!.accountId : "";
      const profileId = requireProfileId(request);
      const body = request.body;
      const addonIds = body.addonIds;
      const homeFolderIds = new Set(body.homeFolderIds ?? []);
      const profile = await prisma.profile.findUnique({
        where: { id: profileId },
        select: { name: true, isKidsProfile: true },
      });
      if (!profile) return reply.code(404).send({ error: "Profile not found" });
      if (profile.isKidsProfile) return reply.code(403).send({ error: "A kids profile's setup can't be shared" });

      const chosen = new Set(addonIds);
      const addonsProfileId = await findAddonsProfileId(profileId);
      const addons = ((await shareableAddons(request, profileId, addonsProfileId)) ?? [])
        .filter((addon) => chosen.has(addon.id))
        .map(({ name, manifestUrl }) => ({ name, manifestUrl }));
      const settingsDoc = body.includeSettings ? await getProfileDocument(profileId, "tv-settings") : null;
      const settings =
        settingsDoc && settingsDoc.document && typeof settingsDoc.document === "object" && !Array.isArray(settingsDoc.document)
          ? // An addon the sharer left unticked is still named, address and all, by its Live TV favourites.
            (withoutAddressSettings(settingsDoc.document) as Record<string, unknown>)
          : null;
      let homeFolders: SetupSnapshot["homeFolders"];
      if (homeFolderIds.size > 0) {
        const stored = await getProfileCollections(profileId);
        const chosenRows = Array.isArray(stored?.collections)
          ? (stored.collections as unknown[]).filter(
              (row) => !!row && typeof row === "object" && homeFolderIds.has((row as { id?: unknown }).id as string)
            )
          : [];
        homeFolders = shareableHomeFolders(chosenRows, body.keepAddonUrls === true) ?? undefined;
      }
      if (addons.length === 0 && !settings && !homeFolders) {
        return reply.code(400).send({ error: "Pick at least one addon or Home folder row, or share your settings" });
      }

      const now = new Date();
      const label =
        typeof body.label === "string" && body.label.trim() ? body.label.trim().slice(0, MAX_LABEL) : profile.name;
      const snapshot: SetupSnapshot = { addons, settings, ...(homeFolders ? { homeFolders } : {}) };
      for (let attempt = 0; attempt < 5; attempt++) {
        const code = generateSetupCode();
        try {
          const created = await prisma.$transaction(async (tx) => {
            // Counted and made one request at a time per account, so two at
            // once can't both slip under the limit.
            await tx.$executeRaw`SELECT pg_advisory_xact_lock(hashtext(${`setupshare:${accountId}`}))`;
            const open = await tx.setupShare.count({ where: { accountId, ...openShareWhere(now) } });
            if (open >= MAX_OPEN_SETUP_SHARES) return null;
            return tx.setupShare.create({
              data: {
                codeHash: hashSetupCode(code),
                code: encryptSecret(SECRET_CONTEXT.setupShareCode, code),
                accountId,
                profileId,
                addonsProfileId,
                label,
                snapshot: encryptSecret(SECRET_CONTEXT.setupShareSnapshot, JSON.stringify(snapshot)),
                addonCount: addons.length,
                hasSettings: settings !== null,
                homeFolderCount: homeFolders?.length ?? 0,
                expiresAt: new Date(now.getTime() + SETUP_SHARE_TTL_MS),
              },
            });
          });
          if (!created) {
            return reply.code(409).send({ error: "You have too many links open. Turn one off first." });
          }
          await recordAccountEvent(accountId, "setup_shared", { request, detail: label });
          return reply.code(201).send({ share: toShareView(created) });
        } catch (error) {
          if (isUniqueConstraintError(error)) continue;
          throw error;
        }
      }
      return reply.code(503).send({ error: "Couldn't make a link. Try again." });
    }
  );

  app.get("/setup-shares", { preHandler: requireSignedIn }, async (request) => {
    const accountId = request.auth!.kind === "session" ? request.auth!.accountId : "";
    const rows = await prisma.setupShare.findMany({
      where: { accountId, ...openShareWhere(new Date()) },
      orderBy: { createdAt: "desc" },
    });
    // Every open link can be turned off, but one for a profile whose PIN
    // hasn't been passed is listed without its code: the code would let
    // anyone read what that profile shared. The same goes for the profile
    // its addons came from, when that is another one.
    const sources = (row: (typeof rows)[number]) => [row.profileId, ...(row.addonsProfileId ? [row.addonsProfileId] : [])];
    const unlocked = new Map<string, boolean>();
    for (const profileId of new Set(rows.flatMap(sources))) {
      unlocked.set(profileId, await canUnlockProfile(request, profileId));
    }
    const readable = (row: (typeof rows)[number]) =>
      // From before the addons' profile was recorded: it could be any.
      (row.addonCount === 0 || row.addonsProfileId !== null) && sources(row).every((id) => unlocked.get(id));
    return {
      shares: rows.map((row) => (readable(row) ? toShareView(row) : { ...toShareView(row), code: null, link: null })),
    };
  });

  app.delete<{ Params: { id: string } }>(
    "/setup-shares/:id",
    // A malformed id is a 404, as any id this account doesn't own is.
    { preHandler: requireSignedIn, schema: { params: stringParams("id") } },
    async (request, reply) => {
      const accountId = request.auth!.kind === "session" ? request.auth!.accountId : "";
      if (!UUID_V4_PATTERN.test(request.params.id)) return reply.code(404).send({ error: "Not found" });
      // Gone, not marked: nothing reads a closed link, and its copy of the setup can be large.
      await prisma.setupShare.deleteMany({ where: { id: request.params.id, accountId } });
      return reply.code(204).send();
    }
  );

  // ─── The friend ───

  // Public: another website's server asks here (and this website's page for
  // the link). One answer for every way of being wrong.
  app.get<{ Params: { code: string } }>(
    "/shared/setups/:code",
    { schema: { params: stringParams("code") }, config: { rateLimit: { max: 20, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const code = normalizeSetupCode(request.params.code);
      const share = isSetupCode(code) ? await findShareByCode(code) : null;
      reply.header("Cache-Control", "no-store");
      if (!share) return reply.code(404).send({ error: NOT_FOUND });
      return share;
    }
  );

  // The same link's Home folders as a bare array, the TV's own export format,
  // so "Import from URL" on a TV (or Nuvio, or anything else that reads it)
  // takes the link as it is. A share without Home folders is a 404 here.
  app.get<{ Params: { code: string } }>(
    "/shared/setups/:code/home-folders.json",
    { schema: { params: stringParams("code") }, config: { rateLimit: { max: 20, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const code = normalizeSetupCode(request.params.code);
      const share = isSetupCode(code) ? await findShareByCode(code) : null;
      reply.header("Cache-Control", "no-store");
      if (!share?.homeFolders?.length) return reply.code(404).send({ error: NOT_FOUND });
      return share.homeFolders;
    }
  );

  app.post<{ Body: { link: string } }>(
    "/setup-shares/open",
    { schema: { body: openShareBodySchema }, preHandler: requireSignedIn, config: { rateLimit: { max: 10, timeWindow: "1 minute" } } },
    async (request, reply) => {
      const accountId = request.auth!.kind === "session" ? request.auth!.accountId : "";
      const parsed = parseSetupLink(request.body.link);
      if (!parsed) {
        return reply.code(400).send({ error: "Paste the whole link, or the twelve-character code" });
      }

      // Wrong codes lock this account out for a while, here as for help codes.
      const lockKey = `setupcodeattempts:${accountId}`;
      const attempt = await beginAttempt(lockKey);
      if (attempt.locked) {
        return reply.code(429).header("Retry-After", String(attempt.retryAfterSec)).send({
          error: "Too many wrong links. Wait a few minutes and try again.",
          retryAfterSec: attempt.retryAfterSec,
        });
      }

      const here = parsed.apiBase === null || (API_PUBLIC !== null && parsed.apiBase === API_PUBLIC);
      const opened = here
        ? { share: await findShareByCode(parsed.code) }
        : await openRemoteShare(parsed.apiBase!, parsed.code, accountId);
      if (!("error" in opened) && !opened.share) return reply.code(404).send({ error: NOT_FOUND });
      // Not a wrong code: the count is what it was before this one. Not
      // cleared either, or one's own link would start it over between guesses.
      await releaseAttempt(lockKey, attempt);
      if ("error" in opened) return reply.code(opened.status).send({ error: opened.error });
      const share = opened.share!;
      return {
        share: {
          label: share.label,
          expiresAt: share.expiresAt,
          fromThisWebsite: here,
          addons: share.addons
            .map((addon) => ({ name: addon.name, manifestUrl: normalizeManifestUrl(addon.manifestUrl) }))
            .filter((addon): addon is { name: string; manifestUrl: string } => addon.manifestUrl !== null),
          settings: share.settings,
          homeFolders: share.homeFolders ?? [],
        },
      };
    }
  );
};

export default setupShareRoutes;
