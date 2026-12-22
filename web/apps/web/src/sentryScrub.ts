import type { Breadcrumb, Event } from "@sentry/react";

const REDACTED = "REDACTED";

// What a path may keep: route and endpoint names. Everything else in one (a
// title or person id, a list's key, an invite or setup code) is masked, so a
// route added later is masked until it is spelled like these.
const ROUTE_WORD = /^[a-z]+(?:-[a-z]+)*$/;
// The segment after these is a code or a key, however it is spelled.
const BEFORE_A_SECRET = new Set(["invite", "setup", "setups", "u", "stremio"]);

const scrubPath = (path: string): string =>
  path
    .split("/")
    .map((segment, index, all) => {
      if (segment === "") return segment;
      return ROUTE_WORD.test(segment) && !BEFORE_A_SECRET.has(all[index - 1] ?? "") ? segment : REDACTED;
    })
    .join("/");

/**
 * An address with everything that says what someone opened taken out: the query
 * (`?title=series:tt…`, a search), the hash, and any part of the path that isn't
 * a route's name.
 */
export const scrubUrl = (url: string): string => {
  const bare = url.replace(/[?#].*$/s, "");
  const origin = /^[a-z][a-z0-9+.-]*:\/\/[^/]*/i.exec(bare)?.[0] ?? "";
  return origin + scrubPath(bare.slice(origin.length));
};

/** Addresses and title ids inside an error's own words. */
const scrubText = (text: string): string =>
  text
    .replace(/https?:\/\/[^\s"'<>)]+/gi, scrubUrl)
    .replace(/(^|[\s"'(])(\/[^\s"'<>)]+)/g, (_match, before: string, path: string) => before + scrubUrl(path))
    .replace(/\btt\d{5,}\b/g, REDACTED)
    .replace(/\btmdb:[\w:]+/gi, REDACTED);

/**
 * Keeps the steps that say how the page got here, by address only. A click's
 * breadcrumb names the control (a poster's label is its title) and a console
 * line can hold anything, so those are dropped.
 */
export const scrubBreadcrumb = (breadcrumb: Breadcrumb): Breadcrumb | null => {
  const { category, data } = breadcrumb;
  if (category !== "navigation" && category !== "fetch" && category !== "xhr") return null;
  const kept: Record<string, unknown> = {};
  for (const key of ["url", "from", "to"]) {
    const value: unknown = data?.[key];
    if (typeof value === "string") kept[key] = scrubUrl(value);
  }
  for (const key of ["method", "status_code"]) {
    if (data?.[key] !== undefined) kept[key] = data[key];
  }
  const scrubbed: Breadcrumb = { ...breadcrumb, data: kept };
  delete scrubbed.message;
  return scrubbed;
};

/** What leaves the browser: the error, without what was being watched. */
export const scrubEvent = <T extends Event>(event: T): T => {
  if (event.request) {
    // The headers hold the referring page's address and the browser's name.
    const userAgent = event.request.headers?.["User-Agent"];
    event.request = {
      ...(event.request.url ? { url: scrubUrl(event.request.url) } : {}),
      ...(userAgent ? { headers: { "User-Agent": userAgent } } : {}),
    };
  }
  if (event.message) event.message = scrubText(event.message);
  for (const exception of event.exception?.values ?? []) {
    if (exception.value) exception.value = scrubText(exception.value);
  }
  if (typeof event.extra?.["path"] === "string") event.extra["path"] = scrubUrl(event.extra["path"]);
  if (event.breadcrumbs) {
    event.breadcrumbs = event.breadcrumbs.flatMap((breadcrumb) => scrubBreadcrumb(breadcrumb) ?? []);
  }
  return event;
};
