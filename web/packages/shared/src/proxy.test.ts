import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { normalizeProxyPath, parseProxyPathPrefixes, parseTrustProxy, stripProxyPrefix, type TrustsAddress } from "./proxy.js";

// This module decides two things a reverse-proxied deployment depends on:
// which path prefix is stripped before routing (get it wrong and every route
// 404s behind the proxy), and whether `request.ip` is the client or the proxy.
// The second is the security-relevant one — `request.ip` keys the rate limit
// and the WEBHOOK_ALLOWED_IPS allowlist, so trusting X-Forwarded-* too widely
// lets a client pick its own address, and too narrowly puts a whole household
// in one bucket.

describe("parseProxyPathPrefixes", () => {
  it("falls back when unset or blank", () => {
    expect(parseProxyPathPrefixes(undefined, ["/api"])).toEqual(["/api"]);
    expect(parseProxyPathPrefixes("", ["/api"])).toEqual(["/api"]);
    expect(parseProxyPathPrefixes("  ,  ,", ["/api"])).toEqual(["/api"]);
  });

  it("returns a copy of the fallback, not the caller's array", () => {
    const fallback = ["/api"] as const;
    expect(parseProxyPathPrefixes(undefined, fallback)).not.toBe(fallback);
  });

  it("splits a list and trims each entry", () => {
    expect(parseProxyPathPrefixes("/api, /fetch", ["/x"])).toEqual(["/api", "/fetch"]);
  });

  it("adds the leading slash a hand-written value usually omits", () => {
    expect(parseProxyPathPrefixes("api", ["/x"])).toEqual(["/api"]);
  });

  it("drops trailing slashes, so /api/ and /api mount the same", () => {
    expect(parseProxyPathPrefixes("/api/", ["/x"])).toEqual(["/api"]);
    expect(parseProxyPathPrefixes("/api///", ["/x"])).toEqual(["/api"]);
  });

  it("keeps a bare root prefix as /", () => {
    // The length > 1 guard: stripping the trailing slash off "/" would leave "".
    expect(parseProxyPathPrefixes("/", ["/x"])).toEqual(["/"]);
  });
});

describe("stripProxyPrefix", () => {
  it("maps the bare prefix to the root", () => {
    expect(stripProxyPrefix("/api", "/api")).toBe("/");
  });

  it("strips the prefix from a path below it", () => {
    expect(stripProxyPrefix("/api/health", "/api")).toBe("/health");
    expect(stripProxyPrefix("/api/watch/history?limit=5", "/api")).toBe("/watch/history?limit=5");
  });

  it("strips the prefix from a bare-prefix URL carrying a query string", () => {
    // Used to return null — the check required a slash after the prefix — so
    // the URL reached routing as "/api?x=1" and 404'd.
    expect(stripProxyPrefix("/api?x=1", "/api")).toBe("/?x=1");
  });

  it("strips the prefix from a bare-prefix URL carrying a fragment", () => {
    expect(stripProxyPrefix("/api#top", "/api")).toBe("/#top");
  });

  it("refuses a prefix that only matches as a substring", () => {
    // The reason a boundary is checked at all rather than a bare startsWith.
    expect(stripProxyPrefix("/apiary", "/api")).toBeNull();
    expect(stripProxyPrefix("/api-docs", "/api")).toBeNull();
  });

  it("refuses an unrelated path", () => {
    expect(stripProxyPrefix("/health", "/api")).toBeNull();
  });

  it("is case-sensitive, as request targets are", () => {
    expect(stripProxyPrefix("/API/health", "/api")).toBeNull();
  });
});

describe("normalizeProxyPath", () => {
  it("uses the first prefix that applies", () => {
    expect(normalizeProxyPath("/fetch/health", ["/api", "/fetch"])).toBe("/health");
  });

  it("passes a URL under no prefix through unchanged", () => {
    expect(normalizeProxyPath("/health", ["/api"])).toBe("/health");
  });

  it("returns the root for a bare prefix rather than falling through", () => {
    // "/" is truthy, but a falsiness check here would be one refactor away from
    // returning "/api" — the URL the caller was trying to normalize.
    expect(normalizeProxyPath("/api", ["/api"])).toBe("/");
  });

  it("leaves a path alone when no prefixes are configured", () => {
    expect(normalizeProxyPath("/api/health", [])).toBe("/api/health");
  });
});

describe("parseTrustProxy", () => {
  it("trusts nothing when unset, so request.ip is the socket address", () => {
    // Not `false`: Fastify's own default is what "undefined" leaves in place,
    // and the two are not the same value to hand it.
    expect(parseTrustProxy(undefined)).toBeUndefined();
    expect(parseTrustProxy("")).toBeUndefined();
  });

  it('reads "true" and "false" as the booleans Fastify takes', () => {
    expect(parseTrustProxy("true")).toBe(true);
    expect(parseTrustProxy(" true ")).toBe(true);
    expect(parseTrustProxy("false")).toBe(false);
  });

  it("reads anything else as the list of proxies to trust", () => {
    expect(parseTrustProxy("172.16.0.0/12")).toEqual(["172.16.0.0/12"]);
    expect(parseTrustProxy("172.16.0.0/12, 10.0.0.5")).toEqual(["172.16.0.0/12", "10.0.0.5"]);
  });

  it("drops empty entries from a trailing or doubled comma", () => {
    expect(parseTrustProxy("10.0.0.5,,")).toEqual(["10.0.0.5"]);
  });

  it("is whitespace-only-safe, which is what a blank compose default produces", () => {
    expect(parseTrustProxy("   ")).toEqual([]);
  });
});

describe("parseTrustProxy with a host name", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  const settle = () => vi.advanceTimersByTimeAsync(0);
  const trusting = (raw: string, resolve: (name: string) => Promise<string[]>) => {
    const trust = parseTrustProxy(raw, resolve);
    expect(trust).toBeTypeOf("function");
    return (address: string) => (trust as TrustsAddress)(address, 0);
  };

  it("trusts the address the name has, and no other on the same network", async () => {
    const trusts = trusting("web", async () => ["172.18.0.5"]);
    await settle();
    expect(trusts("172.18.0.5")).toBe(true);
    expect(trusts("::ffff:172.18.0.5")).toBe(true);
    // The Docker gateway, which is how some direct clients of port 7000 look.
    expect(trusts("172.18.0.1")).toBe(false);
  });

  it("finds a container that started later, from its first request on", async () => {
    let addresses: string[] | null = null;
    const trusts = trusting("web", async () => {
      if (!addresses) throw Object.assign(new Error("not found"), { code: "ENOTFOUND" });
      return addresses;
    });
    await settle();
    addresses = ["172.18.0.6"];
    vi.advanceTimersByTime(1_500);
    expect(trusts("172.18.0.6")).toBe(false);
    await settle();
    expect(trusts("172.18.0.6")).toBe(true);
  });

  it("follows the name to a new address and forgets the old one", async () => {
    let addresses = ["172.18.0.5"];
    const trusts = trusting("web", async () => addresses);
    await settle();
    addresses = ["172.18.0.9"];
    await vi.advanceTimersByTimeAsync(10_000);
    expect(trusts("172.18.0.9")).toBe(true);
    expect(trusts("172.18.0.5")).toBe(false);
  });

  it("stops trusting an address once its name no longer resolves", async () => {
    let up = true;
    const trusts = trusting("web", async () => {
      if (!up) throw new Error("not found");
      return ["172.18.0.5"];
    });
    await settle();
    up = false;
    await vi.advanceTimersByTimeAsync(10_000);
    expect(trusts("172.18.0.5")).toBe(false);
  });

  it("doesn't look the name up for every untrusted request", async () => {
    const resolve = vi.fn(async () => ["172.18.0.5"]);
    const trusts = trusting("web", resolve);
    await settle();
    for (let i = 0; i < 50; i += 1) trusts("192.168.1.20");
    await settle();
    expect(resolve).toHaveBeenCalledTimes(1);
  });

  it("takes names, addresses and ranges together", async () => {
    const trusts = trusting("web, 10.0.0.5, 192.168.8.0/24, fd00::/8, loopback", async () => ["172.18.0.5"]);
    await settle();
    for (const address of ["172.18.0.5", "10.0.0.5", "192.168.8.40", "fd00::1", "127.0.0.1"]) expect(trusts(address)).toBe(true);
    for (const address of ["10.0.0.6", "192.168.9.1", "fe80::1", "not an address"]) expect(trusts(address)).toBe(false);
  });

  it("never reads 'true' inside a list as trusting everyone", async () => {
    const trusts = trusting("10.0.0.5,true", async () => {
      throw new Error("not found");
    });
    await settle();
    expect(trusts("10.0.0.5")).toBe(true);
    expect(trusts("192.168.1.20")).toBe(false);
  });

  it("refuses a mistyped range instead of ignoring it", () => {
    expect(() => parseTrustProxy("web,10.0.0.0/33", async () => [])).toThrow(/10\.0\.0\.0\/33/);
    expect(() => parseTrustProxy("web,10.0.0.300", async () => [])).toThrow(/10\.0\.0\.300/);
  });

  it("reads a range with a netmask, as Fastify does without a name beside it", () => {
    const trusts = trusting("web,10.0.0.0/255.255.255.0", async () => []);
    expect(trusts("10.0.0.9")).toBe(true);
    expect(trusts("10.0.1.9")).toBe(false);
  });

  it("doesn't let an IPv6 range trust IPv4 addresses", () => {
    const trusts = trusting("web,::/64", async () => []);
    for (const address of ["192.0.2.5", "::ffff:192.0.2.5"]) expect(trusts(address)).toBe(false);
    expect(trusts("::1")).toBe(true);
  });

  it("leaves a list without names to Fastify", () => {
    expect(parseTrustProxy("loopback,10.0.0.5")).toEqual(["loopback", "10.0.0.5"]);
  });
});
