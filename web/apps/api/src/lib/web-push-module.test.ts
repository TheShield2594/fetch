import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

// push.test.ts mocks web-push, so it can't catch push.ts importing the real package the wrong
// way: a default import of web-push 4 (named exports only) passed every test there and crashed
// the API at startup. This runs push.ts against the real module, with only the database mocked.
const prismaMock = {
  kV: { findUnique: vi.fn(), create: vi.fn() },
  pushSubscription: { findMany: vi.fn(), count: vi.fn(), delete: vi.fn() },
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const originalToken = process.env.API_TOKEN;

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  process.env.API_TOKEN = "web-push-module-token";
  prismaMock.kV.findUnique.mockResolvedValue(null);
  prismaMock.kV.create.mockResolvedValue({});
});

afterEach(() => {
  if (originalToken === undefined) delete process.env.API_TOKEN;
  else process.env.API_TOKEN = originalToken;
});

describe("push.ts with the real web-push", () => {
  it("generates a VAPID keypair and configures web-push with it", async () => {
    const { getPushPublicKey } = await import("./push.js");
    // A real P-256 public key, URL-safe base64: 65 bytes is 87 characters.
    expect(await getPushPublicKey()).toMatch(/^[A-Za-z0-9_-]{87}$/);
  });
});
