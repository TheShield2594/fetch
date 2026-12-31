import { beforeEach, describe, expect, it, vi } from "vitest";

const model = () => ({
  findMany: vi.fn(async (): Promise<unknown[]> => []),
  update: vi.fn<(args: { where: unknown; data: unknown }) => Promise<object>>(async () => ({})),
});

/** The `data` of a model's first update. */
const dataOf = <T>(m: ReturnType<typeof model>): T => {
  const call = m.update.mock.calls[0];
  if (!call) throw new Error("expected an update");
  return call[0].data as T;
};
const tx = {
  kV: model(),
  traktToken: model(),
  notificationChannel: model(),
  profileAddon: model(),
  profileConnection: model(),
  profileDocument: model(),
  profileCollections: model(),
  account: model(),
  setupShare: { ...model(), deleteMany: vi.fn(async () => ({ count: 0 })) },
};
const prismaMock = { $transaction: vi.fn(async (fn: (client: typeof tx) => Promise<unknown>) => fn(tx)) };

vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const { RotationError, rotateStoredSecrets } = await import("./secret-rotation.js");
const { SECRET_CONTEXT, decryptSecretUnder, encryptSecretUnder, kvSecretContext, secretLookupKeyUnder } = await import(
  "./secret-box.js"
);

const OLD = "o".repeat(64);
const NEW = "n".repeat(64);
const under = (root: string, context: string, value: string) => encryptSecretUnder(root, context, value);

beforeEach(() => {
  vi.clearAllMocks();
  for (const m of Object.values(tx)) m.findMany.mockResolvedValue([]);
});

const { hashSetupCodeUnder } = await import("./setup-share.js");

describe("rotateStoredSecrets (#638)", () => {
  it("moves a profile's synced API keys to the new key, leaving its version alone", async () => {
    const context = SECRET_CONTEXT.profileProviderKeys;
    // Asked once for these and once for the TV settings, which this profile has none of.
    tx.profileDocument.findMany.mockResolvedValueOnce([
      { profileId: "p1", kind: "provider-keys", version: 3, document: { sealed: under(OLD, context, '{"tmdb_api_key":"k"}') } },
    ]);
    expect(await rotateStoredSecrets(OLD, NEW)).toEqual({ reencrypted: 1 });
    const call = tx.profileDocument.update.mock.calls[0]![0];
    expect(call.where).toEqual({ profileId_kind: { profileId: "p1", kind: "provider-keys" } });
    const data = call.data as { document: { sealed: string }; version?: number };
    expect(data.version).toBeUndefined();
    expect(decryptSecretUnder(NEW, context, data.document.sealed)).toBe('{"tmdb_api_key":"k"}');
  });

  it("re-encrypts every column from the old root to the new one", async () => {
    tx.kV.findMany.mockResolvedValue([{ key: "tmdb:apiKey", value: under(OLD, kvSecretContext("tmdb:apiKey"), "tmdb") }]);
    tx.traktToken.findMany.mockResolvedValue([
      {
        id: "p1",
        accessToken: under(OLD, SECRET_CONTEXT.traktAccessToken, "access"),
        refreshToken: under(OLD, SECRET_CONTEXT.traktRefreshToken, "refresh"),
      },
    ]);
    tx.notificationChannel.findMany.mockResolvedValue([
      { id: "c1", name: "ntfy", url: under(OLD, SECRET_CONTEXT.notificationChannelUrl, "https://ntfy.sh/t"), token: null },
    ]);
    tx.profileAddon.findMany.mockResolvedValue([
      { id: "a1", name: "Torrentio", manifestUrl: under(OLD, SECRET_CONTEXT.profileAddonManifestUrl, "https://t/manifest.json"), logo: under(OLD, SECRET_CONTEXT.profileAddonLogo, "https://t/logo.png") },
    ]);
    tx.account.findMany.mockResolvedValue([
      { id: "u1", username: "admin", totpSecret: under(OLD, SECRET_CONTEXT.accountTotpSecret, "TOTP"), totpPendingSecret: null },
    ]);

    expect(await rotateStoredSecrets(OLD, NEW)).toEqual({ reencrypted: 5 });

    const kvData = dataOf<{ value: string }>(tx.kV);
    expect(decryptSecretUnder(NEW, kvSecretContext("tmdb:apiKey"), kvData.value)).toBe("tmdb");
    expect(decryptSecretUnder(OLD, kvSecretContext("tmdb:apiKey"), kvData.value)).toBeNull();

    const trakt = dataOf<{ accessToken: string; refreshToken: string }>(tx.traktToken);
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.traktAccessToken, trakt.accessToken)).toBe("access");
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.traktRefreshToken, trakt.refreshToken)).toBe("refresh");

    const channel = dataOf<{ url: string; token: string | null }>(tx.notificationChannel);
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.notificationChannelUrl, channel.url)).toBe("https://ntfy.sh/t");
    expect(channel.token).toBeNull();

    const addon = dataOf<{ manifestUrl: string; manifestUrlKey: string; logo: string }>(tx.profileAddon);
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.profileAddonLogo, addon.logo)).toBe("https://t/logo.png");
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.profileAddonManifestUrl, addon.manifestUrl)).toBe("https://t/manifest.json");
    expect(addon.manifestUrlKey).toBe(
      secretLookupKeyUnder(NEW, SECRET_CONTEXT.profileAddonManifestUrl, "https://t/manifest.json")
    );

    const account = dataOf<{ totpSecret: string; totpPendingSecret: null }>(tx.account);
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.accountTotpSecret, account.totpSecret)).toBe("TOTP");
    expect(account.totpPendingSecret).toBeNull();
  });

  it("moves a shared setup's code and contents to the new root", async () => {
    tx.setupShare.findMany.mockResolvedValue([
      {
        id: "share",
        label: "Living room",
        code: under(OLD, SECRET_CONTEXT.setupShareCode, "ABCDEFGHJKMN"),
        snapshot: under(OLD, SECRET_CONTEXT.setupShareSnapshot, "{\"addons\":[]}"),
      },
    ]);
    await rotateStoredSecrets(OLD, NEW);
    const data = dataOf<{ code: string; codeHash: string; snapshot: string }>(tx.setupShare);
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.setupShareCode, data.code)).toBe("ABCDEFGHJKMN");
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.setupShareSnapshot, data.snapshot)).toBe("{\"addons\":[]}");
    // What the link is found by moves too, or it would stop opening.
    expect(data.codeHash).toBe(hashSetupCodeUnder(NEW, "ABCD-EFGH-JKMN"));
  });

  it("moves only open shared setups and deletes the rest, so a removed unreadable one can't block it", async () => {
    tx.setupShare.findMany.mockResolvedValue([]);
    tx.kV.findMany.mockResolvedValue([{ key: "tmdb:apiKey", value: under(OLD, kvSecretContext("tmdb:apiKey"), "tmdb") }]);
    await rotateStoredSecrets(OLD, NEW);
    const scan = (tx.setupShare.findMany.mock.calls[0] as unknown as [{ where: unknown }])[0];
    expect(scan.where).toEqual({ revokedAt: null, expiresAt: { gt: expect.any(Date) } });
    expect(tx.setupShare.deleteMany).toHaveBeenCalledWith({
      where: { OR: [{ revokedAt: { not: null } }, { expiresAt: { lte: expect.any(Date) } }] },
    });
  });

  it("deletes no shared setups when it changes nothing", async () => {
    tx.kV.findMany.mockResolvedValue([{ key: "tmdb:apiKey", value: under("x".repeat(64), kvSecretContext("tmdb:apiKey"), "tmdb") }]);
    await expect(rotateStoredSecrets(OLD, NEW)).rejects.toBeInstanceOf(RotationError);
    expect(tx.setupShare.deleteMany).not.toHaveBeenCalled();
  });

  it("encrypts leftover plaintext under the new root", async () => {
    tx.profileConnection.findMany.mockResolvedValue([{ id: "x", provider: "simkl", credentials: "{\"token\":\"t\"}" }]);
    await rotateStoredSecrets(OLD, NEW);
    const data = dataOf<{ credentials: string }>(tx.profileConnection);
    expect(decryptSecretUnder(NEW, SECRET_CONTEXT.profileConnectionCredentials, data.credentials)).toBe("{\"token\":\"t\"}");
  });

  it("writes nothing, and names the credential, when one can't be opened with the old root", async () => {
    tx.traktToken.findMany.mockResolvedValue([
      {
        id: "p1",
        accessToken: under(OLD, SECRET_CONTEXT.traktAccessToken, "access"),
        refreshToken: under(OLD, SECRET_CONTEXT.traktRefreshToken, "refresh"),
      },
    ]);
    tx.notificationChannel.findMany.mockResolvedValue([
      { id: "c1", name: "Gotify", url: under("x".repeat(64), SECRET_CONTEXT.notificationChannelUrl, "u"), token: null },
    ]);

    const error = await rotateStoredSecrets(OLD, NEW).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(RotationError);
    expect((error as InstanceType<typeof RotationError>).unreadable).toEqual(["Notification channel URL (Gotify)"]);
    expect(tx.traktToken.update).not.toHaveBeenCalled();
    expect(tx.notificationChannel.update).not.toHaveBeenCalled();
  });

  it("says --old is wrong when it opens nothing at all", async () => {
    tx.kV.findMany.mockResolvedValue([{ key: "omdb:apiKey", value: under(NEW, kvSecretContext("omdb:apiKey"), "k") }]);
    await expect(rotateStoredSecrets(OLD, NEW)).rejects.toThrow(/not the key they were saved under/);
    expect(tx.kV.update).not.toHaveBeenCalled();
  });
});
