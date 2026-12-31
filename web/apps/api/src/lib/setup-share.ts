import { MAX_TV_SETTINGS_BYTES } from "./profile-document.js";
import { randomInt } from "node:crypto";
import { hashSecret } from "./device-token.js";
import { secretLookupKey, secretLookupKeyUnder } from "./secret-box.js";
import { normalizeManifestUrl } from "./addon-manifest.js";
import { isFetchProfileAddonUrl, prepareHomeFoldersForSharing, type HomeFolderRowJson } from "@fetch/shared/home-folders";
import { validateCollections } from "./collections.js";
import { stripTrailingSlashes } from "./strip-trailing-slashes.js";

/*
 * Share my setup: a profile's addons, TV settings and Home folders as a link a
 * friend or relative opens on their own Fetch website, which may be another
 * install. A link can hold any of the three; one of Home folders alone is how
 * the Home folders page shares them, and its rows can also be read as a plain
 * JSON array (`/shared/setups/:code/home-folders.json`), which is what the TV's
 * own "Import from URL" takes.
 *
 * The link is the sharer's website's page for it, plus the address of the
 * sharer's API, so the friend's website (its server, not its browser: the
 * page's Content-Security-Policy only lets it talk to its own API) knows where
 * to ask. The code alone works on the website it was made on.
 *
 * What is shared is a snapshot taken when the link was made, of the addons
 * the sharer ticked. Addon addresses often carry the sharer's own debrid or
 * account key; the website leaves those unticked until the sharer chooses
 * them, and never offers the profile's own Fetch addon. Home folders go out
 * without the sharer's own lists and, unless the sharer keeps them, without the
 * addresses of the addons they read from, for the same reason
 * (`prepareHomeFoldersForSharing`).
 */

/** A week: long enough to send and get round to, short enough to forget safely. */
export const SETUP_SHARE_TTL_MS = 7 * 24 * 60 * 60 * 1000;

/** An account's links open at once. */
export const MAX_OPEN_SETUP_SHARES = 20;

/**
 * Twelve characters a person can read out: no 0/O, 1/I/L or U. About 5 × 10¹⁷
 * codes, against a public route that answers a few times a minute, for a link
 * that lives a week.
 */
const SETUP_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789";
export const SETUP_CODE_LENGTH = 12;

export const generateSetupCode = (): string =>
  Array.from({ length: SETUP_CODE_LENGTH }, () => SETUP_CODE_ALPHABET[randomInt(SETUP_CODE_ALPHABET.length)]).join("");

const SETUP_CODE_HASH_CONTEXT = "SetupShare.codeHash";

/** Uppercases and drops dashes, spaces and anything else typed around it. */
export const normalizeSetupCode = (raw: string): string => raw.toUpperCase().replace(/[^A-Z0-9]/g, "");

/** `ABCD-EFGH-JKMN`, the way the website shows it. */
export const formatSetupCode = (code: string): string =>
  `${code.slice(0, 4)}-${code.slice(4, 8)}-${code.slice(8)}`;

/** What a link is found by: under the server's key, so a copy of the database can't be searched for codes. */
export const hashSetupCode = (code: string): string => secretLookupKey(SETUP_CODE_HASH_CONTEXT, normalizeSetupCode(code));

/** {@link hashSetupCode} under another key, for `fetch rotate-key`. */
export const hashSetupCodeUnder = (root: string, code: string): string =>
  secretLookupKeyUnder(root, SETUP_CODE_HASH_CONTEXT, normalizeSetupCode(code));

/** How links were stored before; none made then is open a week later. */
export const oldHashSetupCode = (code: string): string => hashSecret(`setup:${normalizeSetupCode(code)}`);

export const isSetupCode = (code: string): boolean =>
  code.length === SETUP_CODE_LENGTH && [...code].every((c) => SETUP_CODE_ALPHABET.includes(c));

export type SharedAddon = { name: string; manifestUrl: string };

/** What a share holds, as stored (encrypted) and as the public route answers. */
export type SetupSnapshot = {
  addons: SharedAddon[];
  /** The profile's TV settings document, or null when they weren't shared. */
  settings: Record<string, unknown> | null;
  /** Folder rows for the TV's Home, ready for someone else; absent in a share made before they could be. */
  homeFolders?: HomeFolderRowJson[] | undefined;
};

/**
 * Folder rows as a share may carry them: what `prepareHomeFoldersForSharing`
 * leaves, and only if the API would store it. Null when nothing is left.
 */
export const shareableHomeFolders = (raw: unknown, keepAddonUrls: boolean): HomeFolderRowJson[] | null => {
  if (!Array.isArray(raw)) return null;
  const { rows } = prepareHomeFoldersForSharing(raw as Record<string, unknown>[], { keepAddonUrls });
  if (rows.length === 0 || !validateCollections(rows).ok) return null;
  return rows;
};


/** A link (or a bare code) as typed into the friend's website. */
export type ParsedSetupLink = { code: string; apiBase: string | null };

/**
 * The code and, for a link, the API to ask. A link is the sharer's
 * `<website>/shared/setup/<code>?api=<api address>`; without `api` the API is
 * guessed at `<website>/api`, where the standard install serves it. A bare
 * code means this website. Null when it is neither.
 */
export const parseSetupLink = (raw: string): ParsedSetupLink | null => {
  const text = raw.trim();
  if (!text) return null;
  if (!/^[a-z][a-z0-9+.-]*:\/\//i.test(text)) {
    const code = normalizeSetupCode(text);
    return isSetupCode(code) ? { code, apiBase: null } : null;
  }
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return null;
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") return null;
  const match = /\/shared\/setup\/([A-Za-z0-9-]+)\/?$/.exec(url.pathname);
  const code = match ? normalizeSetupCode(match[1]!) : "";
  if (!isSetupCode(code)) return null;
  const api = url.searchParams.get("api");
  let apiBase = `${url.origin}/api`;
  if (api) {
    try {
      const parsed = new URL(api);
      if (parsed.protocol !== "https:" && parsed.protocol !== "http:") return null;
      apiBase = `${parsed.origin}${stripTrailingSlashes(parsed.pathname)}`;
    } catch {
      return null;
    }
  }
  return { code, apiBase };
};

const MAX_SHARED_ADDONS = 100;
const MAX_ADDON_NAME = 120;
/** As much as the TV settings document itself may hold. */
const MAX_SETTINGS_BYTES = MAX_TV_SETTINGS_BYTES;

/**
 * Another website's answer, cut to what a share may hold, or null when it
 * isn't one. Addresses are normalized the way an install would take them;
 * Fetch profile addons are dropped even if a website sent them.
 */
export const parseRemoteSnapshot = (raw: unknown): (SetupSnapshot & { label: string; expiresAt: string }) | null => {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const body = raw as Record<string, unknown>;
  if (!Array.isArray(body.addons)) return null;
  const addons: SharedAddon[] = [];
  for (const entry of body.addons.slice(0, MAX_SHARED_ADDONS)) {
    if (!entry || typeof entry !== "object") return null;
    const { name, manifestUrl } = entry as Record<string, unknown>;
    if (typeof name !== "string" || typeof manifestUrl !== "string") return null;
    const normalized = normalizeManifestUrl(manifestUrl);
    if (!normalized || isFetchProfileAddonUrl(normalized)) continue;
    addons.push({ name: name.slice(0, MAX_ADDON_NAME), manifestUrl: normalized });
  }
  let settings: Record<string, unknown> | null = null;
  if (body.settings !== null && body.settings !== undefined) {
    if (typeof body.settings !== "object" || Array.isArray(body.settings)) return null;
    if (Buffer.byteLength(JSON.stringify(body.settings), "utf8") > MAX_SETTINGS_BYTES) return null;
    settings = body.settings as Record<string, unknown>;
  }
  // Another website already left out what it should; the addresses it kept
  // are the sharer's choice. Its own lists are dropped again all the same.
  const homeFolders = shareableHomeFolders(body.homeFolders, true) ?? undefined;
  const label = typeof body.label === "string" ? body.label.slice(0, 60) : "";
  const expiresAt = typeof body.expiresAt === "string" ? body.expiresAt : "";
  return { addons, settings, homeFolders, label, expiresAt };
};
