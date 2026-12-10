import { readHomeFoldersText } from "@fetch/shared/home-folders";
import { guardedFetch, type GuardedRequest, type OutboundScope, readBodyText, ResponseTooLargeError } from "./ssrf.js";

/*
 * A Home folders file at a web address, for the website's Import: a TV's or
 * Nuvio's export someone put online, or another Fetch website's shared
 * `home-folders.json`. Fetched here because the website's Content-Security-Policy
 * only lets the browser reach its own API. The text goes back as it was; the
 * page reads it with `readHomeFoldersText`, as it reads a file or a paste.
 */

/** A thousand folder rows' worth, well past what anyone shares. */
export const MAX_HOME_FOLDERS_FILE_BYTES = 1024 * 1024;
const TIMEOUT_MS = 10_000;

export type HomeFoldersFileResult = { ok: true; body: string } | { ok: false; reason: string; detail?: string };
export type HomeFoldersFetcher = (url: string, scope: OutboundScope, init: GuardedRequest) => Promise<Response | null>;

export const normalizeHomeFoldersUrl = (raw: string): string | null => {
  let url: URL;
  try {
    url = new URL(raw.trim());
  } catch {
    return null;
  }
  if (url.protocol !== "http:" && url.protocol !== "https:") return null;
  url.hash = "";
  return url.toString();
};

/** Host and file name only: the rest of an address can be someone's key. */
export const homeFoldersUrlForLog = (fileUrl: string): string => {
  try {
    const url = new URL(fileUrl);
    return `${url.protocol}//${url.host}/…/${url.pathname.split("/").pop() ?? ""}`;
  } catch {
    return "(invalid URL)";
  }
};

const UNREACHABLE = "That address didn't answer. Check it and try again.";
const NOT_HOME_FOLDERS = "That address answered, but not with Home folders.";

export const fetchHomeFoldersFile = async (
  fileUrl: string,
  scope: OutboundScope,
  { fetcher = guardedFetch }: { fetcher?: HomeFoldersFetcher } = {}
): Promise<HomeFoldersFileResult> => {
  let response: Response | null;
  try {
    response = await fetcher(fileUrl, scope, {
      headers: { Accept: "application/json" },
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
  } catch (error) {
    return { ok: false, reason: UNREACHABLE, detail: error instanceof Error ? error.message : "fetch failed" };
  }
  if (!response) return { ok: false, reason: "That address isn't one this server may fetch." };
  if (!response.ok) {
    await response.body?.cancel().catch(() => undefined);
    return response.status === 404
      ? { ok: false, reason: "Nothing is there. The link may have been turned off or run out.", detail: "HTTP 404" }
      : { ok: false, reason: NOT_HOME_FOLDERS, detail: `HTTP ${response.status}` };
  }
  let body: string;
  try {
    body = await readBodyText(response, MAX_HOME_FOLDERS_FILE_BYTES);
  } catch (error) {
    if (error instanceof ResponseTooLargeError) return { ok: false, reason: "That file is too large (the most is 1 MB).", detail: "body too large" };
    return { ok: false, reason: UNREACHABLE, detail: error instanceof Error ? error.message : "body cut off" };
  }
  const read = readHomeFoldersText(body);
  if (!read.ok) return { ok: false, reason: NOT_HOME_FOLDERS, detail: read.error };
  return { ok: true, body };
};
