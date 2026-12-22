import { lookup } from "node:dns/promises";
import { BlockList, isIP } from "node:net";

export const parseProxyPathPrefixes = (raw: string | undefined, fallback: readonly string[]) => {
  const parsed = (raw ?? "")
    .split(",")
    .map((prefix) => prefix.trim())
    .filter(Boolean)
    .map((prefix) => (prefix.startsWith("/") ? prefix : `/${prefix}`))
    .map((prefix) => (prefix.length > 1 ? prefix.replace(/\/+$/, "") : prefix));

  return parsed.length > 0 ? parsed : [...fallback];
};

/**
 * `url` with `prefix` removed, or null when the prefix doesn't apply.
 *
 * What comes after the prefix has to be a boundary, not just any character, or
 * a prefix of `/api` would also claim `/apiary`. The boundaries are the three a
 * request target can actually have: nothing at all (`/api`), a path separator
 * (`/api/health`), or the start of the query or fragment (`/api?debug=1`).
 *
 * That last case is the one worth stating: it used to be rejected, because the
 * check was a bare `startsWith(prefix + "/")` and `/api?x=1` has no slash after
 * the prefix. The URL was then passed through unmodified, so it reached routing
 * as `/api?x=1` and 404'd — a bare-prefix request with a query string was the
 * one shape a proxy mount didn't normalize.
 */
export const stripProxyPrefix = (url: string, prefix: string) => {
  if (!url.startsWith(prefix)) {
    return null;
  }

  const rest = url.slice(prefix.length);

  if (rest === "") return "/";
  if (rest.startsWith("/")) return rest;
  if (rest.startsWith("?") || rest.startsWith("#")) return `/${rest}`;

  return null;
};

export const normalizeProxyPath = (rawUrl: string, prefixes: readonly string[]) => {
  for (const prefix of prefixes) {
    const stripped = stripProxyPrefix(rawUrl, prefix);
    // Against null, not falsiness: "/" is the correct answer for a bare prefix
    // and would fail a truthiness check on the day someone returns "" instead.
    if (stripped !== null) {
      return stripped;
    }
  }

  return rawUrl;
};

/** Every address a name has now. */
export type NameResolver = (name: string) => Promise<string[]>;

/** Fastify's `trustProxy` as a function: whether the hop at `address` may say who it is forwarding for. */
export type TrustsAddress = (address: string, hop: number) => boolean;

/** Names Fastify itself understands as address ranges. */
const RANGE_NAMES = new Map<string, readonly string[]>([
  ["loopback", ["127.0.0.1/8", "::1/128"]],
  ["linklocal", ["169.254.0.0/16", "fe80::/10"]],
  ["uniquelocal", ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7"]],
]);

/** A hostname or a Docker service name; needs a letter, so a mistyped address isn't one. */
const HOST_NAME = /^(?=.*[a-z])[a-z0-9_](?:[a-z0-9_.-]*[a-z0-9_])?$/i;

/** How often a trusted proxy's name is looked up again. */
const NAME_REFRESH_MS = 10_000;
/** The least time between lookups when an unknown address asks. */
const NAME_RETRY_MS = 1_000;

const resolveName: NameResolver = async (name) =>
  (await lookup(name, { all: true })).map((record) => record.address);

/** An IPv4 address a dual-stack socket reports as `::ffff:172.18.0.5`, as itself. */
const plainAddress = (address: string) => address.replace(/^::ffff:(?=\d+\.)/i, "");

const addressMatcher = (entries: readonly string[]) => {
  const list = new BlockList();
  for (const entry of entries.flatMap((raw) => RANGE_NAMES.get(raw) ?? [raw])) {
    const [address = "", prefix, ...rest] = entry.split("/");
    const family = isIP(address);
    const bits = prefix === undefined ? (family === 6 ? 128 : 32) : Number(prefix);
    if (!family || rest.length > 0 || prefix === "" || !Number.isInteger(bits) || bits < 0 || bits > (family === 6 ? 128 : 32)) {
      throw new Error(`TRUST_PROXY: "${entry}" is not an IP address, a CIDR range or a host name`);
    }
    list.addSubnet(address, bits, family === 6 ? "ipv6" : "ipv4");
  }
  return (address: string) => {
    const family = isIP(address);
    return family !== 0 && list.check(address, family === 6 ? "ipv6" : "ipv4");
  };
};

/**
 * Trusts `addresses`, and whatever `names` resolve to at the moment. Docker
 * gives a container a new address whenever it is made again, so the names are
 * looked up again on a timer, and when an address nobody knows asks: the `web`
 * container starts after the api, which can't find it at startup. Fastify needs
 * the answer at once, so the first request from a new address may still count
 * as the proxy's own. A name that stops resolving is trusted no more, since its
 * address may be another container's next.
 */
const trustNames = (names: readonly string[], addresses: readonly string[], resolve: NameResolver): TrustsAddress => {
  const matches = addressMatcher(addresses);
  let current = new Set<string>();
  let lastLookup = 0;
  let looking = false;

  const refresh = async () => {
    if (looking) return;
    looking = true;
    lastLookup = Date.now();
    const found = await Promise.all(names.map((name) => resolve(name).catch(() => [])));
    current = new Set(found.flat().map(plainAddress));
    looking = false;
  };
  void refresh();
  setInterval(() => void refresh(), NAME_REFRESH_MS).unref();

  return (raw) => {
    const address = plainAddress(raw);
    if (matches(address) || current.has(address)) return true;
    if (Date.now() - lastLookup >= NAME_RETRY_MS) void refresh();
    return false;
  };
};

// Only trust X-Forwarded-* headers from explicitly configured proxies, so
// request.ip (used as the rate-limit key and by the sign-in lockout) can't be
// spoofed by clients that reach this service directly. An entry may also be a
// host name: docker-compose.yml trusts its own `web` service by default, which
// passes every browser's requests on.
export const parseTrustProxy = (
  raw: string | undefined,
  resolve: NameResolver = resolveName
): boolean | string[] | TrustsAddress | undefined => {
  if (!raw) return undefined;
  const trimmed = raw.trim();
  if (trimmed === "true") return true;
  if (trimmed === "false") return false;
  const entries = trimmed.split(",").map((entry) => entry.trim()).filter(Boolean);
  const isName = (entry: string) => HOST_NAME.test(entry) && !isIP(entry) && !RANGE_NAMES.has(entry);
  const names = entries.filter(isName);
  if (names.length === 0) return entries;
  return trustNames(names, entries.filter((entry) => !isName(entry)), resolve);
};
