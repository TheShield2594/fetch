/**
 * Share my setup: a profile's addons, TV settings and Home folders as a link
 * that lasts a week, for a friend or relative who may use another Fetch
 * website. The Home folders page makes links of Home folders alone.
 *
 * The sharer's calls (what could go in, make a link, the open links, turn one
 * off) and the friend's (open a link typed on their own website, whose server
 * asks the sharer's) go through the app's client. The public read a link's own
 * page makes is a plain fetch: anyone with the link may make it, so it carries
 * no cookie and no profile.
 */

import { request } from "./client";
import type { Collection } from "./types";
import { runtimeConfig } from "./runtime";

/** An addon the profile's TVs run, as the share page offers it. Never Fetch's own: the server leaves it out. */
export type SetupShareCandidate = { id: string; name: string; manifestUrl: string; enabled: boolean };

export type SetupShareCandidates = {
  addons: SetupShareCandidate[];
  /** The profile uses the main profile's addons, whose PIN this browser hasn't passed. */
  addonsLocked?: boolean | undefined;
  hasSettings: boolean;
  /** Folder rows that would still hold something without the sharer's own lists. */
  homeFolders?: { id: string; title: string; folderCount: number }[] | undefined;
};

/** One of the account's open links. */
export type SetupShare = {
  id: string;
  profileId: string;
  /** The name the friend sees: "Sam shared their Fetch setup with you". */
  label: string;
  addonCount: number;
  hasSettings: boolean;
  /** Folder rows in it; absent from a server older than Home folders sharing. */
  homeFolderCount?: number | undefined;
  createdAt: string;
  expiresAt: string;
  /**
   * `ABCD-EFGH-JKMN`; null when the server can no longer read it, or the
   * profile has a PIN this browser hasn't passed (it can still be turned off).
   */
  code: string | null;
  /** Null when the server doesn't know its website's address: build it here (`setupShareLink`). */
  link: string | null;
};

export type SharedSetupAddon = { name: string; manifestUrl: string };

/** What a link holds, as its public page reads it. */
export type SharedSetup = {
  label: string;
  expiresAt: string;
  addons: SharedSetupAddon[];
  /** The sharer's TV settings, or null when they weren't shared. */
  settings: Record<string, unknown> | null;
  /** The sharer's Home folder rows; empty or absent when there were none. */
  homeFolders?: Collection[] | undefined;
};

/** A link opened on the friend's website, from there or from another. */
export type OpenedSetupShare = SharedSetup & { fromThisWebsite: boolean };

/** This website's API, as an absolute address without a trailing slash. */
export const absoluteApiBase = (): string =>
  new URL(runtimeConfig.getApiBase().replace(/\/+$/, "") + "/", window.location.origin).toString().replace(/\/+$/, "");

/**
 * The link to give someone for a share: the server's when it knows the
 * website's address, else this website's page for the code with where its API
 * is, the way the server would have written it.
 */
export const setupShareLink = (share: Pick<SetupShare, "code" | "link">): string | null => {
  if (share.link) return share.link;
  if (!share.code) return null;
  return `${window.location.origin}/shared/setup/${share.code}?api=${encodeURIComponent(absoluteApiBase())}`;
};

export const setupSharesApi = {
  getSetupShareCandidates(profileId: string) {
    return request<SetupShareCandidates>(`/profiles/${encodeURIComponent(profileId)}/setup-shares/candidates`);
  },
  createSetupShare(
    profileId: string,
    body: {
      addonIds: string[];
      includeSettings: boolean;
      label?: string | undefined;
      /** Folder rows to share, by id. */
      homeFolderIds?: string[] | undefined;
      /** Whether their addon addresses go too: they often carry a key. */
      keepAddonUrls?: boolean | undefined;
    }
  ) {
    return request<{ share: SetupShare }>(`/profiles/${encodeURIComponent(profileId)}/setup-shares`, {
      method: "POST",
      body: JSON.stringify(body),
    });
  },
  /** The account's links that are still open, newest first. */
  getSetupShares() {
    return request<{ shares: SetupShare[] }>("/setup-shares");
  },
  stopSetupShare(shareId: string) {
    return request<void>(`/setup-shares/${encodeURIComponent(shareId)}`, { method: "DELETE" });
  },
  /** A whole link, or the bare twelve-character code for one made on this website. */
  openSetupShare(link: string) {
    return request<{ share: OpenedSetupShare }>("/setup-shares/open", {
      method: "POST",
      body: JSON.stringify({ link }),
    });
  },
};

/**
 * Where a TV (or anything that reads the TV's Home folders export) can import
 * a link's Home folders from: Settings → Customise Home → Edit folders → Import
 * → URL on the TV.
 */
export const homeFoldersJsonUrl = (share: Pick<SetupShare, "code" | "link">): string | null => {
  if (!share.code) return null;
  // The API address the server wrote into the link (`?api=`) is the public
  // one, which a TV on another network can reach; this page's may be relative.
  let apiBase = absoluteApiBase();
  if (share.link) {
    try {
      const api = new URL(share.link).searchParams.get("api");
      if (api) apiBase = api.replace(/\/+$/, "");
    } catch {
      /* keep this website's */
    }
  }
  return `${apiBase}/shared/setups/${encodeURIComponent(share.code)}/home-folders.json`;
};

/**
 * A link's contents for its public page, or null when it was turned off or
 * ran out (or never was). Throws when the server couldn't be asked.
 */
export async function getSharedSetup(code: string, signal?: AbortSignal): Promise<SharedSetup | null> {
  const response = await fetch(`${absoluteApiBase()}/shared/setups/${encodeURIComponent(code)}`, {
    signal: signal ?? null,
    credentials: "omit",
    headers: { Accept: "application/json" },
  });
  if (response.status === 404) return null;
  if (!response.ok) throw new Error("The shared setup couldn't be loaded. Check your connection and reload the page.");
  return (await response.json()) as SharedSetup;
}
