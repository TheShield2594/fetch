import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { first } from "./test-fixtures/present.js";

const prismaMock = {
  kV: { findUnique: vi.fn(), create: vi.fn() },
  pushSubscription: { findMany: vi.fn(), count: vi.fn(), delete: vi.fn() },
};

vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const generateVAPIDKeys = vi.fn();
const setVapidDetails = vi.fn();
const sendNotification = vi.fn();
// Shaped like web-push 4: named exports, no default.
vi.mock("web-push", () => ({
  generateVAPIDKeys: () => generateVAPIDKeys(),
  setVapidDetails: (...args: unknown[]) => setVapidDetails(...args),
  sendNotification: (...args: unknown[]) => sendNotification(...args),
}));

const KEYS = { publicKey: "vapid-public", privateKey: "vapid-private" };

const originalToken = process.env.API_TOKEN;

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  process.env.API_TOKEN = "push-token";
  generateVAPIDKeys.mockReturnValue(KEYS);
  prismaMock.kV.create.mockResolvedValue({});
});

afterEach(() => {
  if (originalToken === undefined) delete process.env.API_TOKEN;
  else process.env.API_TOKEN = originalToken;
});

describe("getPushPublicKey", () => {
  it("encrypts the generated keypair before it is persisted", async () => {
    prismaMock.kV.findUnique.mockResolvedValue(null);
    const { getPushPublicKey } = await import("./push.js");
    const { decryptSecret, kvSecretContext } = await import("./secret-box.js");

    expect(await getPushPublicKey()).toBe("vapid-public");

    const { value } = first(prismaMock.kV.create.mock.calls, "prismaMock.kV.create call")[0].data;
    // The private half is the one that matters: it signs every push this
    // server sends, and it is the reason this row is a credential.
    expect(value).not.toContain("vapid-private");
    expect(JSON.parse(decryptSecret(kvSecretContext("push:vapidKeys"), value)!)).toEqual(KEYS);
  });

  it("reads an encrypted keypair back and configures web-push with it", async () => {
    const { encryptSecret, kvSecretContext } = await import("./secret-box.js");
    prismaMock.kV.findUnique.mockResolvedValue({
      value: encryptSecret(kvSecretContext("push:vapidKeys"), JSON.stringify(KEYS)),
    });
    const { getPushPublicKey } = await import("./push.js");

    expect(await getPushPublicKey()).toBe("vapid-public");
    expect(setVapidDetails).toHaveBeenCalledWith(expect.any(String), "vapid-public", "vapid-private");
    expect(generateVAPIDKeys).not.toHaveBeenCalled();
  });

  it("still reads a keypair stored before encryption at rest", async () => {
    prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(KEYS) });
    const { getPushPublicKey } = await import("./push.js");

    expect(await getPushPublicKey()).toBe("vapid-public");
    expect(generateVAPIDKeys).not.toHaveBeenCalled();
  });

  it("refuses rather than generating a new keypair when the stored one won't decrypt", async () => {
    const { encryptSecret, kvSecretContext } = await import("./secret-box.js");
    const stored = encryptSecret(kvSecretContext("push:vapidKeys"), JSON.stringify(KEYS));
    process.env.API_TOKEN = "rotated-token";
    prismaMock.kV.findUnique.mockResolvedValue({ value: stored });
    const { getPushPublicKey } = await import("./push.js");

    // Quietly minting a replacement would unsubscribe every browser that ever
    // subscribed, with nothing anywhere saying so.
    await expect(getPushPublicKey()).rejects.toThrow(/could not be decrypted/);
    expect(generateVAPIDKeys).not.toHaveBeenCalled();
    expect(prismaMock.kV.create).not.toHaveBeenCalled();
  });
});

describe("sendPushToSubscription", () => {
  const SUB = { id: "sub-1", endpoint: "https://fcm.googleapis.com/fcm/send/abc", p256dh: "p", auth: "a" };
  const PAYLOAD = { title: "Fetch", body: "Hello", url: "/settings" };

  beforeEach(() => {
    prismaMock.kV.findUnique.mockResolvedValue({ value: JSON.stringify(KEYS) });
    prismaMock.pushSubscription.delete.mockResolvedValue({});
  });

  it("sends to that one subscription and nothing else", async () => {
    sendNotification.mockResolvedValue({ statusCode: 201 });
    const { sendPushToSubscription } = await import("./push.js");
    const { pushAgent } = await import("./ssrf.js");

    expect(await sendPushToSubscription(SUB, PAYLOAD)).toBe("sent");
    expect(sendNotification).toHaveBeenCalledTimes(1);
    expect(sendNotification).toHaveBeenCalledWith(
      { endpoint: SUB.endpoint, keys: { p256dh: "p", auth: "a" } },
      JSON.stringify(PAYLOAD),
      { agent: pushAgent, timeout: 15_000 }
    );
    expect(prismaMock.pushSubscription.findMany).not.toHaveBeenCalled();
  });

  it("gives up on a push service that never finishes answering", async () => {
    vi.useFakeTimers();
    try {
      sendNotification.mockReturnValue(new Promise(() => undefined));
      const { sendPushToSubscription } = await import("./push.js");
      const sent = expect(sendPushToSubscription(SUB, PAYLOAD)).rejects.toThrow(/too long/);
      await vi.advanceTimersByTimeAsync(15_000);
      await sent;
    } finally {
      vi.useRealTimers();
    }
  });

  it.each(["https://192.168.1.10/push", "https://[::1]/push", "http://push.example.com/x"])(
    "doesn't connect to a stored endpoint it wouldn't accept now (%s)",
    async (endpoint) => {
      const { sendPushToSubscription } = await import("./push.js");
      await expect(sendPushToSubscription({ ...SUB, endpoint }, PAYLOAD)).rejects.toThrow(/may connect to/);
      expect(sendNotification).not.toHaveBeenCalled();
    }
  );

  it.each([404, 410])("deletes the subscription when the push service answers %i", async (statusCode) => {
    sendNotification.mockRejectedValue(Object.assign(new Error("gone"), { statusCode }));
    const { sendPushToSubscription } = await import("./push.js");

    expect(await sendPushToSubscription(SUB, PAYLOAD)).toBe("expired");
    expect(prismaMock.pushSubscription.delete).toHaveBeenCalledWith({ where: { id: "sub-1" } });
  });

  it("throws any other failure and keeps the subscription", async () => {
    sendNotification.mockRejectedValue(Object.assign(new Error("boom"), { statusCode: 500 }));
    const { sendPushToSubscription } = await import("./push.js");

    await expect(sendPushToSubscription(SUB, PAYLOAD)).rejects.toThrow("boom");
    expect(prismaMock.pushSubscription.delete).not.toHaveBeenCalled();
  });
});
