/**
 * Where the API is, who the browser is talking to it as, and the caches that
 * follow from both.
 *
 * Everything here is state the whole client shares rather than a call: the base
 * URLs, the signed-in session and profile, the scoping that keeps one profile's
 * cached rows unreadable to the next, and the messages that keep the service
 * worker's own cache in step. `api/client.ts` makes the requests; the domain
 * modules describe them.
 */

import { defaultBasesForLocation } from "@fetch/shared/public-url";
import { invalidateAll as invalidateMemoryCache, setCacheScope } from "../utils/dataCache";
import { cacheKeys, storageKeys, cachePrefixes, type AnyCacheKey, type CachePrefix } from "../utils/cacheKeys";

declare global {
  interface Window {
    __FETCH_API_BASE__?: string | undefined;
    __FETCH_ADDON_BASE__?: string | undefined;
    __FETCH_INVITE_EMAIL__?: string | undefined;
  }
}

const stripTrailingSlash = (url: string) => url.replace(/\/+$/, "");

// With no address configured, the API and add-on are at /api and /addon on the
// page's own origin, in every layout: behind a reverse proxy those are its
// routes, and on the plain LAN layout (:7002) the web container passes them on
// itself (#790). A configured address — config.js, which the web container
// fills from VITE_API_BASE or FETCH_PUBLIC_URL (#644), or the build's own
// VITE_* — still wins.
const LOCATION_BASES = defaultBasesForLocation(window.location);

const API_BASE_DEFAULT = stripTrailingSlash(
  window.__FETCH_API_BASE__ || import.meta.env.VITE_API_BASE || LOCATION_BASES.api
);
// Base URL of the dedicated apps/addon service (the full-featured Stremio
// addon with meta/search/genre support) — distinct from the API
// server above, which only hosts a thinner catalog-only manifest.
const ADDON_BASE_DEFAULT = stripTrailingSlash(
  window.__FETCH_ADDON_BASE__ || import.meta.env.VITE_ADDON_BASE || LOCATION_BASES.addon
);
const PROFILE_ID_KEY = storageKeys.profileId;
/**
 * The signed-in session's id: the API's row id for it, which is *not* a
 * credential. The credential itself is an HttpOnly cookie this code cannot
 * read. The id is what says "someone is signed in on this browser" before the
 * first request answers, and what the service worker partitions its offline
 * cache by (sent as `X-Fetch-Session`).
 */
const SESSION_ID_KEY = storageKeys.sessionId;
/**
 * Where the session token and a PIN profile's access token used to live,
 * readable by any script on the page. Only read now to move an existing
 * sign-in into the cookie (`migrateLegacySession` in api/auth.ts), then deleted.
 */
export const LEGACY_TOKEN_KEY = storageKeys.legacyToken;
export const LEGACY_PROFILE_TOKEN_KEY = storageKeys.legacyProfileToken;
/** The API's SESSION_TOKEN_PREFIX. */
export const SESSION_TOKEN_PREFIX = "fs1_";

/**
 * Notes for when a live session ends in a 401 (#1142): which account the
 * session on this tab belonged to, and which profile it had picked. The
 * account half is written whenever the tab learns it (`api/auth.ts`); both
 * halves are written by the 401 itself, and taken once by the next sign-in.
 */
const SESSION_ACCOUNT_KEY = storageKeys.sessionAccount;
const ENDED_ACCOUNT_KEY = storageKeys.endedAccount;
const ENDED_PROFILE_KEY = storageKeys.endedProfile;

// Identity of whoever the in-memory cache's entries belong to. Bumped rather
// than derived from the session: the counter is enough to make every old key
// unreachable after a sign-in or sign-out.
let identityEpoch = 0;

/**
 * A pre-cookie session token that could not be moved into a cookie on this load
 * (the API was unreachable), sent as a bearer header until the next load tries
 * again. Memory only.
 */
let legacyBearer = "";
/**
 * A pre-accounts browser stored the server's `API_TOKEN` itself. It is taken
 * out of storage on load and kept here only so the first-run form can offer it.
 */
let legacyApiToken = "";

const readStorage = (key: string): string => {
  try {
    return window.localStorage.getItem(key) ?? "";
  } catch {
    return "";
  }
};

const removeStorage = (key: string) => {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // Storage unavailable — nothing was stored either.
  }
};

// #1064: a browser with site storage blocked (privacy mode, or the user turned
// cookies off) throws on these calls instead of returning null, and
// `getProfileId` runs in App's first render — so one unguarded access is the
// whole app in the error boundary, on a device the app otherwise works on.
// Every access in this module goes through these helpers, which trade the
// write for a no-op and keep the app running without persistence.
const writeStorage = (key: string, value: string) => {
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // Storage unavailable — the write is lost, not the caller.
  }
};

// The same trade for sessionStorage, where a note about this tab's session
// belongs (#1142): it is not a preference, and it goes when the tab does.
const readSession = (key: string): string => {
  try {
    return window.sessionStorage.getItem(key) ?? "";
  } catch {
    return "";
  }
};
const writeSession = (key: string, value: string) => {
  try {
    window.sessionStorage.setItem(key, value);
  } catch {
    // Storage unavailable — the write is lost, not the caller.
  }
};
const removeSession = (key: string) => {
  try {
    window.sessionStorage.removeItem(key);
  } catch {
    // Storage unavailable — nothing was stored either.
  }
};

/**
 * Who the client is acting as right now — the selected profile and the epoch
 * above. Everything keyed by it becomes unreachable the moment either changes,
 * which is what keeps one profile from reading rows fetched for another.
 */
export const currentIdentity = () => `${runtimeConfig.getProfileId()}#${identityEpoch}`;

const applyCacheScope = () => setCacheScope(currentIdentity());

export const runtimeConfig = {
  sessionIdKey: SESSION_ID_KEY,
  profileIdKey: PROFILE_ID_KEY,
  /**
   * Where a stranger on the signed-out page asks for an account: the
   * FETCH_INVITE_EMAIL the container was started with, or null when none is
   * set (or it isn't an address), and the page then says to ask whoever runs
   * the site instead of opening an empty message.
   */
  getInviteEmail(): string | null {
    const email = (window.__FETCH_INVITE_EMAIL__ ?? "").trim();
    return /^[^\s@]+@[^\s@]+$/.test(email) ? email : null;
  },
  getApiBase() {
    return API_BASE_DEFAULT;
  },
  getAddonBase() {
    return ADDON_BASE_DEFAULT;
  },
  /** The signed-in session's (non-secret) id, or "" when signed out. */
  getSessionId() {
    return readStorage(SESSION_ID_KEY);
  },
  /**
   * Whether this browser is signed in, as far as it can tell without asking:
   * the cookie itself is out of reach, so this is the id stored beside it at
   * sign-in. A cookie that has since expired shows up as the first request's
   * 401, which signs the browser out (see `api/client.ts`).
   */
  hasSession() {
    return Boolean(runtimeConfig.getSessionId() || legacyBearer);
  },
  /**
   * Records the session a sign-in started, or "" to forget it on sign-out.
   *
   * Cached GET responses are partitioned by the session id, so a new session
   * can never *read* the old one's entries — but they stay in Cache Storage,
   * readable by any same-origin script, until they expire a day later. Signing
   * out or switching accounts has to take them with it, so the next person on a
   * shared device inherits nothing.
   */
  setSessionId(value: string) {
    const trimmed = value.trim();
    const previous = runtimeConfig.getSessionId();
    // A session still riding on a pre-cookie bearer token has no id yet, so
    // signing it out changes the id from "" to "" — but it is a sign-out all
    // the same.
    if (trimmed !== previous || (!trimmed && legacyBearer)) {
      identityEpoch += 1;
      void purgeApiCache();
      // Writes the worker is holding for later are replayed with whatever
      // session cookie the browser has *then*. Signed out (or someone else
      // signed in) on a shared device, they would otherwise be sent as the
      // next person when the connection comes back. Not on the move from a
      // pre-cookie token (previous id ""): those writes carry that same
      // session's bearer header and still belong to it.
      if (previous) void clearQueuedWrites();
    }

    if (!trimmed) {
      removeStorage(SESSION_ID_KEY);
      legacyBearer = "";
      applyCacheScope();
      return;
    }

    writeStorage(SESSION_ID_KEY, trimmed);
    applyCacheScope();
  },
  /** Forgets the session on this side. The cookie is the API's to clear. */
  clearSession() {
    runtimeConfig.setSessionId("");
  },
  /** See `legacyBearer`. */
  getLegacyBearer() {
    return legacyBearer;
  },
  setLegacyBearer(value: string) {
    legacyBearer = value;
  },
  /** See `legacyApiToken`. */
  getLegacyApiToken() {
    return legacyApiToken;
  },
  setLegacyApiToken(value: string) {
    legacyApiToken = value;
  },
  getProfileId() {
    return readStorage(PROFILE_ID_KEY);
  },
  setProfileId(value: string) {
    const trimmed = value.trim();
    if (!trimmed) {
      removeStorage(PROFILE_ID_KEY);
      applyCacheScope();
      return;
    }

    writeStorage(PROFILE_ID_KEY, trimmed);
    // Switching profiles must not let the new one read the old one's rows out
    // of memory, the same way the service-worker cache is partitioned by
    // profile — so the scope changes and the previous entries become
    // unreachable in the same tick the id does.
    applyCacheScope();
  },
  clearProfileId() {
    // Leaving a profile (its access token expired, or it locked) is a sign-out
    // of that profile — its cached responses go with it.
    // The PIN capability that went with it is an HttpOnly cookie the API set
    // at verification: it is signed for that one profile, so it opens no
    // other, and the next verification replaces it.
    void purgeApiCache();
    removeStorage(PROFILE_ID_KEY);
    applyCacheScope();
  },
  /**
   * Notes which account the session on this tab belongs to, whenever the tab
   * learns it — a sign-in, or the app's own `getMe` at start.
   */
  noteAccount(accountId: string | null) {
    if (accountId) writeSession(SESSION_ACCOUNT_KEY, accountId);
    else removeSession(SESSION_ACCOUNT_KEY);
  },
  /**
   * When a 401 ends a live session: notes the account and the profile it had
   * picked, for `signIn` to hand back if the same person returns (#1142).
   */
  rememberSessionEnded() {
    const accountId = readSession(SESSION_ACCOUNT_KEY);
    if (!accountId) return;
    writeSession(ENDED_ACCOUNT_KEY, accountId);
    writeSession(ENDED_PROFILE_KEY, runtimeConfig.getProfileId());
  },
  /**
   * Takes the note a session's end left, once: the next sign-in decides what
   * it means — the same account gets the profile back, anyone else does not.
   */
  takeSessionEnded(): { accountId: string; profileId: string } | null {
    const accountId = readSession(ENDED_ACCOUNT_KEY);
    if (!accountId) return null;
    removeSession(ENDED_ACCOUNT_KEY);
    const profileId = readSession(ENDED_PROFILE_KEY);
    removeSession(ENDED_PROFILE_KEY);
    return { accountId, profileId };
  },
};

/*
 * The cache scope starts at the identity already in storage, rather than at "".
 *
 * `setCacheScope` only ever ran from a *write* — setSessionId, setProfileId — so on
 * a plain reload, with a session and a profile id already stored, every cached
 * entry was written under the empty scope until something happened to move it.
 * That something was the shell's own profile fetch: it resolves a second in,
 * calls setProfileId with the id that was already there, and the scope steps
 * from "" to "p1#0" — which clears the cache and tells every mounted consumer
 * that the identity behind its value has changed.
 *
 * For a route page that was invisible: they refetch on mount anyway. For the
 * rail, which holds the profile's lists and never remounts, it was the
 * difference between a column of lists and an empty heading. Naming the scope
 * up front makes that first write a no-op — `setCacheScope` returns early on an
 * unchanged value — and leaves the real switches doing exactly what they did.
 */
applyCacheScope();

/** Mirrors `API_CACHE_NAME` in `sw.js` — the runtime cache of GET API responses. */
const API_CACHE_NAME = "api-runtime-v1";

/**
 * Drops every cached API response, whether or not a service worker is around
 * to be asked. `notifyServiceWorkerToInvalidateApiCache` is a no-op when no SW
 * controls the page (first load, a hard reload, an unregistered worker), which
 * is fine for the freshness case it exists for but not for signing out: the
 * previous token's responses have to leave Cache Storage even then. Cache
 * Storage is same-origin, so the page can delete the cache itself.
 */
export async function purgeApiCache(): Promise<void> {
  invalidateMemoryCache();
  await notifyServiceWorkerToInvalidateApiCache();
  try {
    if (typeof caches !== "undefined") await caches.delete(API_CACHE_NAME);
  } catch {
    // Cache Storage is unavailable (private mode in some browsers, non-secure
    // origin) — there is nothing cached to purge in that case either.
  }
}

/**
 * Tells the service worker which origin and path prefix the API answers on, so
 * its runtime cache matches the requests this browser actually makes.
 *
 * Returns without sending anything when there is no active worker to send to —
 * nothing registered, or one still installing. `navigator.serviceWorker.ready`
 * would be the obvious thing to await, but it never settles when nothing is
 * registered: on a browser that supports service workers but has none (a plain
 * http:// LAN deployment, say) every call would leave a promise pending for the
 * life of the page. The install-time read of `config.js` covers the worker's
 * first run either way, and the next page load reaches it once it is active.
 */
async function postToServiceWorker(message: unknown): Promise<void> {
  if (!navigator.serviceWorker) return;
  try {
    const registration = await navigator.serviceWorker.getRegistration();
    const worker = navigator.serviceWorker.controller ?? registration?.active;
    if (!worker) return;
    worker.postMessage(message);
  } catch {
    // Nothing to tell (unsupported, or a non-secure origin where the registration
    // lookup itself throws).
  }
}

export async function tellServiceWorkerWhereTheApiIs(): Promise<void> {
  await postToServiceWorker({ type: "SET_API_BASE", apiBase: runtimeConfig.getApiBase() });
}

/**
 * Asks the worker to send any writes it took while the connection was down.
 *
 * Chromium fires a Background Sync event for this on its own, with the app
 * closed and everything. Nothing else does — Safari has no Background Sync at
 * all — so on iOS this call, made when the browser says the network is back, is
 * what actually drains the queue. Harmless where the sync event also fires:
 * the queue is drained oldest-first under one worker, so the second attempt
 * finds it empty.
 */
export async function replayQueuedWrites(): Promise<void> {
  await postToServiceWorker({ type: "REPLAY_QUEUED_WRITES" });
}

/**
 * Asks the worker to drop the writes it is holding for later, because the
 * person who made them has signed out. Like `replayQueuedWrites`, a no-op with
 * no active worker.
 */
export async function clearQueuedWrites(): Promise<void> {
  await postToServiceWorker({ type: "CLEAR_WRITE_QUEUE" });
}

/**
 * Dispatched on `window` when a queued write turned out to be refused.
 *
 * The in-memory cache being dropped is not enough on its own: a component that
 * ticked an episode optimistically holds that tick in its own state, which no
 * cache invalidation reaches. So the surfaces that show watch state listen for
 * this and re-read it from the server — otherwise a write the user was told was
 * saved stays on screen as saved until the panel is closed and reopened, which
 * is the one outcome worse than saying nothing.
 *
 * It is also raised for writes that did land, by `markWatchStateStale` below:
 * a watch logged, checked out or deleted from the title panel's own controls
 * changes the same ticks, and the season list holding them is not told any
 * other way (#986). Either way it means one thing — what you hold about watch
 * state may no longer be true; ask the server.
 *
 * Same shape as `fetch:unauthorized` and `fetch:profile-locked` above:
 * a bare window event, because the surfaces that care are scattered and none of
 * them is an ancestor of the others.
 */
export const WATCH_STATE_STALE_EVENT = "fetch:watch-state-stale";

/** Tells every surface showing watch state to re-read it — see `WATCH_STATE_STALE_EVENT`. */
export function markWatchStateStale(): void {
  window.dispatchEvent(new Event(WATCH_STATE_STALE_EVENT));
}

/** What the worker reports back once it has drained the queue (see sw.js). */
export type QueuedWritesReplayed = {
  /** Writes the API accepted. */
  replayed: number;
  /** Writes that reached the API and were refused — those are not retried. */
  rejected: number;
};

/**
 * Calls `onReplayed` whenever the worker finishes sending queued writes.
 *
 * The rows those writes changed are rows the app is very likely rendering from
 * its own in-memory cache, so that cache is dropped here rather than in the
 * caller: every subscriber wants it, and forgetting it would leave the user
 * looking at a history that still doesn't have the watch they logged. A refusal
 * additionally raises `WATCH_STATE_STALE_EVENT`, for the optimistic ticks that
 * live in component state where no cache invalidation can reach them. Both are
 * here rather than in the callback for the same reason: nothing that subscribes
 * should be able to forget them.
 *
 * Returns an unsubscribe function.
 */
export function onQueuedWritesReplayed(onReplayed: (summary: QueuedWritesReplayed) => void): () => void {
  const container = navigator.serviceWorker;
  if (!container) return () => {};

  const listener = (event: MessageEvent) => {
    const data = event.data as { type?: unknown | undefined; replayed?: unknown | undefined; rejected?: unknown | undefined } | null;
    if (data?.type !== "QUEUED_WRITES_REPLAYED") return;
    invalidateMemoryCache();
    const summary = {
      replayed: typeof data.replayed === "number" ? data.replayed : 0,
      rejected: typeof data.rejected === "number" ? data.rejected : 0,
    };
    if (summary.rejected > 0) markWatchStateStale();
    onReplayed(summary);
  };

  container.addEventListener("message", listener);
  return () => container.removeEventListener("message", listener);
}

/**
 * How long to wait for the worker's ack before giving up on this one.
 *
 * A worker that answers does it in about a millisecond — this is the budget
 * for a busy one, not for one that is never going to reply.
 */
const INVALIDATE_ACK_TIMEOUT_MS = 200;

/**
 * Which workers answer `INVALIDATE_API_CACHE`, keyed by the worker itself.
 *
 * A worker that predates the ack handshake never replies, and the wait below is
 * on the path of every mutation the app makes: with the old one-second budget,
 * a self-hoster who had updated Fetch but not yet reloaded paid a full
 * second of spinner on every "Add to list" — after the server had already
 * answered. Once a controller has failed to reply, stop waiting on it. The
 * message is still sent, so the invalidation still happens; there is just
 * nothing to await.
 *
 * Per worker rather than one flag reset on `controllerchange`, because the two
 * are not the same during the 200ms after an update takes over: a timeout armed
 * for the outgoing worker outlives the switch, and it cannot tell whether the
 * flag it is about to write is still describing the worker it was armed for.
 * Reset-on-change loses that race and marks the *new* worker silent — which
 * turns the wait off exactly when the arriving build is the one that can answer
 * it. Keyed on the worker, a late timeout writes a verdict about the worker it
 * belongs to, and nothing else reads it.
 */
const workerAcksInvalidation = new WeakMap<ServiceWorker, boolean>();

export function notifyServiceWorkerToInvalidateApiCache(): Promise<void> {
  const sw = navigator.serviceWorker?.controller;
  if (!sw) return Promise.resolve();

  const channel = new MessageChannel();
  const acked = new Promise<void>((resolve) => {
    channel.port1.onmessage = () => {
      workerAcksInvalidation.set(sw, true);
      resolve();
    };
  });
  sw.postMessage({ type: "INVALIDATE_API_CACHE" }, [channel.port2]);

  // Awaiting the ack is what keeps a refetch issued right after a mutation from
  // being served the response the mutation just invalidated — the runtime cache
  // is stale-while-revalidate, so a read that beats the delete paints stale data
  // and says nothing about it. Worth a millisecond; not worth a second.
  if (workerAcksInvalidation.get(sw) === false) return Promise.resolve();

  return Promise.race([
    acked,
    new Promise<void>((resolve) => {
      setTimeout(() => {
        // Only if nothing is known yet: an ack that arrived while this timeout
        // was pending is the newer answer, and the truthful one.
        if (!workerAcksInvalidation.has(sw)) workerAcksInvalidation.set(sw, false);
        resolve();
      }, INVALIDATE_ACK_TIMEOUT_MS);
    }),
  ]);
}

/**
 * The in-memory cache prefixes a write to `path` can change, or `null` for
 * "no idea — drop everything".
 *
 * Every mutation used to take the second branch. `invalidateAll()` is correct
 * but blunt: rating one episode dropped the lists page's rows and the
 * calendar's along with the stats it actually moved, so the
 * next visit to any of them was a full refetch behind a skeleton — precisely
 * the wait `useCachedState` exists to remove.
 *
 * The rules below only claim what the API's own routes make true, and anything
 * unrecognised still falls through to a full drop, so a new endpoint is
 * over-invalidated rather than silently served stale.
 */
export function invalidatedCachePrefixes(path: string): Array<CachePrefix | AnyCacheKey> | null {
  // The route, without the query string a few of these carry (`/checkin?log=1`).
  const queryAt = path.search(/[?#]/);
  const route = queryAt === -1 ? path : path.slice(0, queryAt);
  const under = (prefix: string) => route === prefix || route.startsWith(`${prefix}/`);

  // List membership is read by the lists page, by the Shelf (whose grid is the
  // union of every list) and by the detail panel, which fetches on open rather
  // than from this cache. Watch progress, history, stats and the calendar are
  // all independent of it — none of the write paths in `routes/lists.ts` touch
  // a watch row.
  //
  // Discover's watchlist rail is a copy of one list's items under its own key,
  // and now that a fresh cache skips the mount's refetch (#976) it has to be
  // dropped with them — or a title added here would be missing from the rail
  // on a return visit within the freshness window.
  if (under("/lists")) return [cachePrefixes.lists, cachePrefixes.shelf, cacheKeys.watchlist];

  // A rating shows up in the "top rated" section of the detailed stats, which
  // the stats page and Discover each cache under their own key. It is not
  // part of a watch event, a list or the calendar.
  if (under("/ratings")) return [cachePrefixes.stats, cachePrefixes.dash];

  // The watch domain, and the widest of the three: a watch writes a history
  // row, moves the totals, updates series progress — and the calendar is built
  // from that same progress table, so a first episode of a new series adds a
  // row to it.
  if (
    under("/watch") ||
    under("/checkin") ||
    /^\/series\/[^/]+\/(watch-next|season\/)/.test(route) ||
    /^\/show\/[^/]+\/drop$/.test(route)
  ) {
    // The Shelf's resume points too: logging a watch clears the title's resume
    // point on the server, and a Shelf reopened within the freshness window
    // would otherwise show it again.
    return [cachePrefixes.dash, cachePrefixes.history, cachePrefixes.stats, cachePrefixes.calendar, cacheKeys.shelfPlayback];
  }

  // Paired devices and collections are read by nothing the client caches:
  // the pages that show them fetch on mount. Nor is joining or leaving
  // someone's TV (Ask a helper); what the helper then changes goes through the
  // profile routes, and is invalidated as those are.
  if (under("/devices") || under("/collections") || under("/help")) return [];

  // Share my setup: the links are read by nothing the client caches, and
  // opening one changes nothing. Making one is under `/profiles`, as usual.
  if (under("/setup-shares")) return [];

  // POSTs that change nothing: checking an AI provider's connection, and
  // signing in (which swaps the token, and that purges both caches itself).
  // Asking which profile this browser's push alerts go to (#1152) is a read
  // sent as a POST, so the subscription's address stays out of the URL.
  if (route === "/ai/test" || route === "/auth/login" || route === "/auth/login/totp" || route === "/push/status") return [];

  // Settings, keys, integrations and imports. A Trakt import writes thousands
  // of watch rows, a metadata refresh changes every poster, and a language
  // change re-renders titles — these genuinely do mean everything.
  return null;
}
