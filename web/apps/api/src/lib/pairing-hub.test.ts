import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const fetchWithPolicy = vi.fn<() => Promise<Response>>();
vi.mock("./http.js", async (importOriginal) => ({ ...(await importOriginal<typeof import("./http.js")>()), fetchWithPolicy }));

vi.mock("./prisma.js", () => ({ prisma: {} }));

const { PairingHubUnavailableError, claimHubPairing, claimThroughHub, resetPairingHub, startHubPairing } = await import("./pairing-hub.js");

const HASH = "a".repeat(64);
const LINK = { api: "https://fetch.example/api", web: null };
const start = (ip: string) => startHubPairing({ name: "TV", handoffHash: HASH, ip });

beforeEach(() => {
  resetPairingHub();
  vi.stubEnv("FETCH_PAIRING_HUB", "https://hub.example/api");
});
afterEach(() => vi.unstubAllEnvs());

/** Codes one address may hold: taken from the hub rather than repeated here. */
const fill = (ip: (n: number) => string): number => {
  for (let n = 0; n < 1_000; n += 1) if (!start(ip(n)).ok) return n;
  throw new Error("no limit was reached");
};

describe("one address's share of the hub", () => {
  it("counts a whole IPv6 network as one address", () => {
    const limit = fill(() => "2001:db8:1:2::1");
    resetPairingHub();
    expect(fill((n) => `2001:db8:1:2::${n + 1}`)).toBe(limit);
    expect(start("2001:db8:1:3::1").ok).toBe(true);
  });

  it("still counts a code once a website has claimed it", () => {
    const limit = fill(() => "203.0.113.9");
    resetPairingHub();
    for (let n = 0; n < limit; n += 1) {
      const started = start("203.0.113.9");
      if (!started.ok) throw new Error("refused too early");
      expect(claimHubPairing(started.code, LINK).status).toBe("claimed");
    }
    expect(start("203.0.113.9")).toEqual({ ok: false, reason: "busy_ip" });
  });
});

describe("claimThroughHub", () => {
  it("reads the hub's answer", async () => {
    fetchWithPolicy.mockResolvedValue(new Response(JSON.stringify({ handoffHash: HASH, name: "Shield" })));
    expect(await claimThroughHub("ABCDEFGH", LINK)).toEqual({ status: "claimed", handoffHash: HASH, name: "Shield" });
  });

  it("gives up on an answer far longer than one can be, without reading it all", async () => {
    let sent = 0;
    const body = new ReadableStream<Uint8Array>({
      pull(controller) {
        sent += 1;
        controller.enqueue(new TextEncoder().encode(" ".repeat(1024)));
        if (sent > 5_000) controller.close();
      },
    });
    fetchWithPolicy.mockResolvedValue(new Response(body));
    await expect(claimThroughHub("ABCDEFGH", LINK)).rejects.toBeInstanceOf(PairingHubUnavailableError);
    expect(sent).toBeLessThan(100);
  });

  it("calls an answer that isn't JSON a hub that can't be used", async () => {
    fetchWithPolicy.mockResolvedValue(new Response("<html>"));
    await expect(claimThroughHub("ABCDEFGH", LINK)).rejects.toBeInstanceOf(PairingHubUnavailableError);
  });
});
