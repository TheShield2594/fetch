import * as Sentry from "@sentry/node";
import type { Breadcrumb, Event } from "@sentry/node";
import { decodeKey, isSensitiveQueryParam, redactQueryString, redactUrl } from "./redact-url.js";

export { Sentry };

// Request headers that carry a credential. Dropped, not masked: none of them
// says anything worth reading in an error report.
const SENSITIVE_HEADERS = new Set([
  "authorization",
  "proxy-authorization",
  "cookie",
  "set-cookie",
  "x-api-key",
  "x-webhook-secret",
  "x-fetch-session",
  "x-fetch-service-token",
  "x-fetch-stremio-profile-key",
  "x-profile-token",
  "x-target-profile-token",
  "x-pairing-secret",
]);

const REDACTED = "REDACTED";

// Query parameters that hold what someone looked for or opened.
const TITLE_QUERY_PARAMS = new Set(["q", "query", "search", "title", "name", "imdbid", "tmdbid", "i", "t"]);

const isTitleParam = (key: string): boolean => TITLE_QUERY_PARAMS.has(decodeKey(key).toLowerCase());

/**
 * Masks what a URL says about someone's viewing: title ids in the path and the
 * query, and searches. Error reports only: the server's own logs keep the ids,
 * and stay on the server.
 */
const maskTitles = (text: string): string =>
  text
    .replace(/([?&]([^=&#\s]+)=)[^&#\s]*/g, (whole, start: string, key: string) =>
      isTitleParam(key) ? `${start}${REDACTED}` : whole,
    )
    .replace(/\btt\d{5,}\b/g, REDACTED)
    .replace(/\btmdb(:|%3A)[\w:%]+/gi, REDACTED)
    .replace(/(\/(?:movie|tv|series|person|collection)\/)\d+/g, `$1${REDACTED}`);

const scrubUrl = (url: string): string => maskTitles(redactUrl(url));

const isMaskedParam = (key: string): boolean => isSensitiveQueryParam(key) || isTitleParam(key);

type QueryString = NonNullable<NonNullable<Event["request"]>["query_string"]>;

const scrubQueryString = (query: QueryString): QueryString => {
  if (typeof query === "string") {
    return maskTitles(`?${redactQueryString(query.replace(/^\?/, ""))}`).slice(1);
  }
  if (Array.isArray(query)) {
    return query.map(([key, value]) => [key, isMaskedParam(key) ? REDACTED : value] as [string, string]);
  }
  return Object.fromEntries(
    Object.entries(query).map(([key, value]) => [key, isMaskedParam(key) ? REDACTED : value]),
  );
};

/**
 * Strips the credentials a request can carry from a Sentry event: the secret
 * path segments and query parameters `redactUrl` masks in the logs, and the
 * auth and cookie headers (#636). What was watched goes too: title ids, searches
 * and the request's body, which can also be a password. Exported for tests; `initNodeSentry` wires it
 * in as both `beforeSend` and `beforeSendTransaction`.
 */
export const scrubSentryEvent = <T extends Event>(event: T): T => {
  const request = event.request;
  if (request) {
    if (typeof request.url === "string") request.url = scrubUrl(request.url);
    if (request.query_string !== undefined) request.query_string = scrubQueryString(request.query_string);
    if (request.headers) {
      request.headers = Object.fromEntries(
        Object.entries(request.headers).filter(([name]) => !SENSITIVE_HEADERS.has(name.toLowerCase())),
      );
    }
    delete request.cookies;
    delete request.data;
  }
  // An unmatched route is named after its raw URL.
  if (typeof event.transaction === "string") event.transaction = scrubUrl(event.transaction);
  if (typeof event.message === "string") event.message = maskTitles(event.message);
  for (const exception of event.exception?.values ?? []) {
    if (exception.value) exception.value = maskTitles(exception.value);
  }
  if (event.breadcrumbs) event.breadcrumbs = event.breadcrumbs.map(scrubSentryBreadcrumb);
  return event;
};

/**
 * An address without its query or fragment, wherever one stands in `text`. It starts from the `?` or
 * `#` and looks back for the path: matching from each slash took quadratic time on a run of them.
 */
const dropQueries = (text: string): string =>
  text.replace(/[?#](?<=\/[^\s?#"'<>]*[?#])[^\s"'<>)]*/g, "");

/** Leaves the URL an HTTP breadcrumb records (an outgoing fetch, or an incoming request) its masked path. */
export const scrubSentryBreadcrumb = (breadcrumb: Breadcrumb): Breadcrumb => {
  const url: unknown = breadcrumb.data?.["url"];
  if (typeof url === "string" && breadcrumb.data) {
    breadcrumb.data = { ...breadcrumb.data, url: dropQueries(scrubUrl(url)) };
  }
  // The query again, on its own: an outgoing TMDB request's holds its API key.
  if (breadcrumb.data) {
    delete breadcrumb.data["http.query"];
    delete breadcrumb.data["http.fragment"];
  }
  if (typeof breadcrumb.message === "string") breadcrumb.message = dropQueries(scrubUrl(breadcrumb.message));
  return breadcrumb;
};

// Shared bootstrap for the api and addon services. Opt-in via SENTRY_DSN;
// error tracking only — no performance tracing — to keep this a
// lightweight, privacy-conscious opt-in for self-hosted deployments.
export const initNodeSentry = (service: string): boolean => {
  const dsn = process.env.SENTRY_DSN?.trim();
  if (!dsn) return false;

  Sentry.init({
    dsn,
    environment: process.env.NODE_ENV ?? "development",
    initialScope: { tags: { service } },
    tracesSampleRate: 0,
    beforeSend: (event) => scrubSentryEvent(event),
    beforeSendTransaction: (event) => scrubSentryEvent(event),
    beforeBreadcrumb: (breadcrumb) => scrubSentryBreadcrumb(breadcrumb),
  });
  return true;
};
