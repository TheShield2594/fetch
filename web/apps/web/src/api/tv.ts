/**
 * What a TV syncs per profile: its addons, its Home row order and its
 * settings, plus the read-only overview of all three.
 *
 * Every call names the profile in the path — the profile being arranged, which
 * is the active one on every page that uses these.
 *
 * The two documents (`settings/tv`, `home-layout`) are versioned: a save sends
 * the version it was loaded at as `If-Match`, and a 412 means someone else (a
 * TV, another browser) saved in between. Callers never retry blindly: they
 * merge their edits onto what is stored now and retry that, asking only about
 * keys changed on both sides (`components/tv/useVersionedDocument.ts`).
 */

import type { TvSettingsDocument } from "@fetch/shared/tv-settings";
import type { Collection, CollectionFolder, Device, SmartListRules } from "./types";
import { SMART_LIST_RESOLVE_TIMEOUT_MS } from "./lists";
import { request } from "./client";
import { runtimeConfig } from "./runtime";

export type FolderTileShape = "POSTER" | "LANDSCAPE" | "SQUARE";

/** A folder the Home folders assistant made, as the TV saves one, plus what it holds in words. */
export type SuggestedFolder = CollectionFolder & { description?: string };
/**
 * The Home folders assistant's answer: new folder rows, and new folders for
 * rows the page has. Nothing is saved: the page puts them in as an unsaved edit.
 */
export type HomeFoldersSuggestion = {
  summary: string;
  rows: (Collection & { folders: SuggestedFolder[] })[];
  additions: { rowId: string; folders: SuggestedFolder[] }[];
  /** Renames, merges and removals in the page's rows, applied before the additions. */
  edits?: FolderEdit[];
};

/**
 * A change the Home folders assistant makes to a row the page has. A merge
 * moves the sources of `from` into `into` and removes `from`.
 */
export type FolderEdit =
  | { op: "renameRow"; rowId: string; title: string }
  | { op: "renameFolder"; rowId: string; folderId: string; title: string }
  | { op: "mergeFolders"; rowId: string; into: string; from: string[] }
  | { op: "removeFolder"; rowId: string; folderId: string };
/** A cover the API keeps (#1647): `path` is where it is served, under the API. */
export type StoredFolderCover = { id: string; path: string };

/**
 * The address a stored cover goes into the folder with: absolute, because the
 * TV loads it, and built from where this browser reaches the API (a relative
 * API base is resolved against this page).
 */
export const folderCoverUrl = (path: string): string =>
  new URL(`${runtimeConfig.getApiBase().replace(/\/+$/, "")}${path}`, `${window.location.origin}/`).toString();

export type TvAddonCatalog = { type: string; id: string; name: string };

export type TvAddon = {
  id: string;
  /** Null when only a help session (Ask a helper) lets this browser see the addon: an address can hold a key. */
  manifestUrl: string | null;
  host: string;
  /** Fetch's own addon for this profile: its lists, and nobody else's. */
  ownAddon: boolean;
  position: number;
  enabled: boolean;
  /** The manifest's own id; null when the manifest has never been readable. */
  addonId: string | null;
  name: string;
  version: string | null;
  description: string | null;
  logo: string | null;
  types: string[];
  resources: string[];
  catalogs: TvAddonCatalog[];
  configurable: boolean;
  configureUrl: string | null;
  reachable: boolean;
  manifestFetchedAt: string | null;
};

export type HomeRowSource = "addon" | "list" | "collection" | "builtin" | "other";

export type HomeRow = {
  key: string;
  /** The name shown: a rename made here or on a device, else `defaultTitle`. */
  title: string;
  /** The name the row's catalog, list or folder gives it; null when the server can't resolve the row. */
  defaultTitle: string | null;
  hidden: boolean;
  source: HomeRowSource;
  addonName: string | null;
  type: string | null;
  available: boolean;
  /** Only on a row nobody has arranged yet, listed where it would go by default. */
  placed?: false;
};

export type FolderCoverCandidate = {
  name: string;
  year: number | null;
  type: "movie" | "series";
  poster: string | null;
  backdrop: string | null;
};

/** `lookupFailed`: nothing found, but a TMDB lookup for it failed, so trying again may find some. */
export type FolderCoverSuggestion = { id: string; candidates: FolderCoverCandidate[]; lookupFailed?: true };

export type HomeLayout = { rows: HomeRow[]; version: number; updatedAt: string | null };

/**
 * A new Home row the AI proposed (#1649): a smart list with these rules, made
 * only once the person confirms it, then placed after `afterKey` (first when null).
 */
export type ProposedHomeRow = {
  ref: string;
  title: string;
  /** What it holds, in words ("Films · Sci-Fi · 1990–1999 · most popular first"). */
  description: string;
  rules: SmartListRules;
  afterKey: string | null;
};

export type TvSettings = { settings: TvSettingsDocument; version: number; updatedAt: string | null };

/** Which of a profile's device API keys are set. `readable: false`: stored, but the server can't decrypt them. */
export type ProviderKeyNames = { names: string[]; readable: boolean; version: number; updatedAt: string | null };

export type SyncOverviewProfile = {
  id: string;
  name: string;
  /** The profile uses the primary profile's addons, and its addon counts are the primary's. */
  addonsFromPrimary: boolean;
  counts: { addons: number; enabledAddons: number; lists: number; resumePoints: number; watchedItems: number };
  tvSettingsUpdatedAt: string | null;
  homeLayoutUpdatedAt: string | null;
};

/**
 * A paired TV and what it said after its last sync. The `report` fields are null
 * until it first reports. The same shape the device list (#1050) shows, so the
 * website renders one row per TV, whatever endpoint it came from.
 */
export type SyncOverviewDevice = Pick<
  Device,
  "id" | "name" | "lastSeenAt" | "appVersion" | "flavor" | "lastSyncAt" | "lastSyncOk" | "lastSyncError" | "appTooOld"
>;

export type SyncOverview = {
  profiles: SyncOverviewProfile[];
  /** Absent when a device asks; the website always gets it. */
  devices?: SyncOverviewDevice[] | undefined;
  /** The oldest TV app this server serves; sent alongside `devices`. */
  minTvApp?: string | undefined;
  server: {
    database: { ok: boolean; latencyMs: number };
    jobs: { job: string; status: "ok" | "failed"; message: string | null; at: string }[];
  };
};

const profilePath = (profileId: string, rest: string) => `/profiles/${encodeURIComponent(profileId)}/${rest}`;

/**
 * The AI helpers wait up to 60 seconds for the account's provider's whole answer on the
 * server (callAiProvider), so the page waits longer than that rather than
 * calling a slow answer a dead server.
 */
const AI_ASSISTANT_TIMEOUT_MS = 90_000;

const ifMatch = (version: number) => ({ "If-Match": `"${version}"` });

export const tvApi = {
  getSyncOverview() {
    return request<SyncOverview>("/sync/overview");
  },

  // Addons
  getTvAddons(profileId: string) {
    return request<{ addons: TvAddon[]; updatedAt: string | null }>(profilePath(profileId, "addons"));
  },
  /**
   * `manifest` is the fallback for an addon the server can't reach but the
   * browser can — the website's own addon on a public address, typically.
   */
  addTvAddon(profileId: string, manifestUrl: string, manifest?: unknown) {
    return request<{ addon: TvAddon }>(profilePath(profileId, "addons"), {
      method: "POST",
      body: JSON.stringify(manifest === undefined ? { manifestUrl } : { manifestUrl, manifest }),
    });
  },
  updateTvAddon(profileId: string, addonId: string, patch: { enabled?: boolean; manifestUrl?: string }) {
    return request<{ addon: TvAddon }>(profilePath(profileId, `addons/${encodeURIComponent(addonId)}`), {
      method: "PATCH",
      body: JSON.stringify(patch),
    });
  },
  refreshTvAddon(profileId: string, addonId: string) {
    return request<{ addon: TvAddon }>(profilePath(profileId, `addons/${encodeURIComponent(addonId)}/refresh`), {
      method: "POST",
    });
  },
  removeTvAddon(profileId: string, addonId: string) {
    return request<void>(profilePath(profileId, `addons/${encodeURIComponent(addonId)}`), { method: "DELETE" });
  },
  /**
   * Replaces the profile's whole addon list with these, in this order. Ask a
   * helper's "Copy my setup" is the one caller: the helper's own addons onto
   * the TV's profile. One already installed there is named by its id, as its
   * address isn't shown to a helper.
   */
  replaceTvAddons(profileId: string, addons: (({ id: string } | { manifestUrl: string }) & { enabled: boolean; name: string })[]) {
    return request<{ addons: TvAddon[] }>(profilePath(profileId, "addons"), {
      method: "PUT",
      body: JSON.stringify({ addons }),
    });
  },
  reorderTvAddons(profileId: string, ids: string[]) {
    return request<{ addons: TvAddon[] }>(profilePath(profileId, "addons/order"), {
      method: "PUT",
      body: JSON.stringify({ ids }),
    });
  },

  // Home layout
  getHomeLayout(profileId: string) {
    return request<HomeLayout>(profilePath(profileId, "home-layout"));
  },
  saveHomeLayout(profileId: string, rows: { key: string; hidden: boolean; title?: string }[], version: number) {
    return request<HomeLayout>(profilePath(profileId, "home-layout"), {
      method: "PUT",
      headers: ifMatch(version),
      body: JSON.stringify({ rows }),
    });
  },

  /**
   * A layout the account's AI provider suggests for `instruction`, built on
   * `rows` (the page's order, unsaved edits included). Nothing is saved: the
   * page shows it as an edit to keep or discard.
   */
  /**
   * [pins]: the page's pinned rows (in pin order) and hero rows, by row key,
   * unsaved edits included; left out when the page can't change them. The
   * answer's `pinned` and `hero` are there only when the suggestion changes them.
   */
  suggestHomeLayout(
    profileId: string,
    instruction: string,
    rows: { key: string; hidden: boolean; title?: string }[],
    pins?: { pinned: string[]; hero: string[] }
  ) {
    return request<{ rows: HomeRow[]; summary: string; newRows?: ProposedHomeRow[]; pinned?: string[]; hero?: string[] }>(profilePath(profileId, "home-layout/assistant"), {
      method: "POST",
      body: JSON.stringify({ instruction, rows, ...(pins ?? {}) }),
      timeoutMs: AI_ASSISTANT_TIMEOUT_MS,
    });
  },
  /**
   * Makes the proposed rows the person confirmed, as smart lists on the
   * profile, filled from TMDB before this answers. Returns them as Home rows,
   * for the page to place; the layout itself is saved by Save layout.
   */
  /**
   * [requestId] names this confirmation: sent again (the first answer was
   * lost), it answers with the lists the first made instead of a second set.
   */
  createSuggestedRows(profileId: string, rows: { title: string; description: string; rules: SmartListRules }[], requestId?: string) {
    return request<{ rows: HomeRow[] }>(profilePath(profileId, "home-layout/assistant/rows"), {
      method: "POST",
      body: JSON.stringify({ rows, ...(requestId ? { requestId } : {}) }),
      timeoutMs: SMART_LIST_RESOLVE_TIMEOUT_MS,
    });
  },
  /**
   * TV display settings from a request in plain words (#1648): changes for the
   * page to apply as an unsaved edit. [values] are the page's current values of
   * the settings the assistant may change, unsaved edits included.
   */
  suggestTvSettings(profileId: string, instruction: string, values: Record<string, string | number | boolean>) {
    return request<{ summary: string; changes: { id: string; value: string | number | boolean }[] }>(
      profilePath(profileId, "tv-settings/assistant"),
      { method: "POST", body: JSON.stringify({ instruction, values }), timeoutMs: AI_ASSISTANT_TIMEOUT_MS }
    );
  },
  /**
   * Keeps an image chosen on this device as a folder's cover (#1647), cropped
   * to the tile. [data] is the file as a data: URL or base64. The cover is a
   * choice until a save of the folders uses it.
   */
  uploadFolderCover(profileId: string, data: string, shape: FolderTileShape) {
    return request<StoredFolderCover>(profilePath(profileId, "collections/cover-images"), {
      method: "POST",
      body: JSON.stringify({ data, shape }),
      timeoutMs: 60_000,
    });
  },
  /** Original covers for a folder from the account's image-generation provider (#1647), each billed to it. */
  generateFolderCovers(profileId: string, title: string, shape: FolderTileShape, rowTitle?: string) {
    return request<{ covers: StoredFolderCover[]; remainingToday: number }>(
      profilePath(profileId, "collections/cover-images/generate"),
      {
        method: "POST",
        body: JSON.stringify({ title, shape, ...(rowTitle?.trim() ? { rowTitle } : {}) }),
        // Two images side by side, each up to the API's two minutes.
        timeoutMs: 150_000,
      }
    );
  },
  /** Artwork for folders by their names: titles the AI picks, with TMDB's images. At most 12 folders a call. */
  /**
   * Folder rows from a request in plain words: new rows, new folders for the
   * page's rows ([rows], unsaved edits included, each folder's sources in
   * words), and renames, merges and removals in them. Saves nothing.
   */
  suggestHomeFolders(
    profileId: string,
    instruction: string,
    rows: { id: string; title: string; folders: { id: string; title: string; sources: string[] }[] }[]
  ) {
    return request<HomeFoldersSuggestion>(profilePath(profileId, "collections/assistant"), {
      method: "POST",
      body: JSON.stringify({ instruction, rows }),
      // TMDB keyword and service lookups come after the provider's answer.
      timeoutMs: AI_ASSISTANT_TIMEOUT_MS + 30_000,
    });
  },
  suggestFolderCovers(profileId: string, folders: { id: string; title: string }[], rowTitle?: string) {
    return request<{ covers: FolderCoverSuggestion[] }>(profilePath(profileId, "collections/cover-suggestions"), {
      method: "POST",
      body: JSON.stringify({ folders, ...(rowTitle?.trim() ? { rowTitle } : {}) }),
      // The TMDB lookups come after the provider's answer.
      timeoutMs: AI_ASSISTANT_TIMEOUT_MS + 30_000,
    });
  },

  // TV settings
  getTvSettings(profileId: string) {
    return request<TvSettings>(profilePath(profileId, "settings/tv"));
  },
  saveTvSettings(profileId: string, settings: TvSettingsDocument, version: number) {
    return request<TvSettings>(profilePath(profileId, "settings/tv"), {
      method: "PUT",
      headers: ifMatch(version),
      body: JSON.stringify({ settings }),
    });
  },

  // API keys for the profile's devices: write-only from here, so only the
  // names that are set ever come back.
  getProviderKeyNames(profileId: string) {
    return request<ProviderKeyNames>(profilePath(profileId, "provider-keys/names"));
  },
  /** Sets or removes single keys; the rest stay as a device last saved them. */
  updateProviderKeys(profileId: string, change: { set?: Record<string, string>; remove?: string[] }) {
    return request<ProviderKeyNames>(profilePath(profileId, "provider-keys"), {
      method: "PATCH",
      body: JSON.stringify(change),
    });
  },
};
