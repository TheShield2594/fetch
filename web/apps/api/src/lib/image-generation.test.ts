import { beforeEach, describe, expect, it, vi } from "vitest";
import sharp from "sharp";

const SCOPE = { allowPrivateNetwork: false };
const queryRaw = vi.fn();
const executeRaw = vi.fn();
const kvDeleteMany = vi.fn();
vi.mock("./prisma.js", () => ({
  prisma: {
    $queryRaw: (...a: unknown[]) => queryRaw(...a),
    $executeRaw: (...a: unknown[]) => executeRaw(...a),
    kV: { deleteMany: (...a: unknown[]) => kvDeleteMany(...a) },
  },
}));

const readSecretKv = vi.fn();
vi.mock("./secret-store.js", () => ({ readSecretKv: (...a: unknown[]) => readSecretKv(...a) }));

vi.mock("./integration-owner.js", () => ({
  accountOwnerForProfile: vi.fn(async () => "owner-1"),
  outboundScopeForOwner: vi.fn(async () => SCOPE),
  ownerKvKey: (key: string, owner: string) => `${key}:${owner}`,
}));

const resolveAiProviderUrl = vi.fn();
const guardedFetch = vi.fn();
vi.mock("./ssrf.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./ssrf.js")>()),
  resolveAiProviderUrl: (...a: unknown[]) => resolveAiProviderUrl(...a),
  guardedFetch: (...a: unknown[]) => guardedFetch(...a),
}));

const storeCover = vi.fn();
vi.mock("./cover-images.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./cover-images.js")>()),
  storeCover: (...a: unknown[]) => storeCover(...a),
}));

const {
  DAILY_IMAGE_LIMIT,
  ImageGenerationNotConfiguredError,
  ImageProviderError,
  ImageQuotaError,
  buildCoverImagePrompt,
  generateFolderCovers,
  getImageConfig,
  requestImage,
  reserveImages,
} = await import("./image-generation.js");

const config = { url: "https://images.example/v1/images/generations", headers: { Authorization: "Bearer sk" }, payload: { model: "gpt-image-1" } };
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
let pngBase64 = "";

beforeEach(async () => {
  vi.clearAllMocks();
  pngBase64 ||= (await sharp({ create: { width: 64, height: 96, channels: 3, background: "#884422" } }).png().toBuffer()).toString("base64");
  readSecretKv.mockResolvedValue(JSON.stringify(config));
  resolveAiProviderUrl.mockResolvedValue({ url: config.url });
  queryRaw.mockResolvedValue([{ value: "2" }]);
  let n = 0;
  storeCover.mockImplementation(async () => ({ id: `id-${++n}`, path: `/images/covers/id-${n}.jpg` }));
});

describe("image provider config (#1647)", () => {
  it("is read per account and needs a URL and a model", async () => {
    expect(await getImageConfig("owner-1")).toEqual(config);
    expect(readSecretKv).toHaveBeenCalledWith("ai:imageConfig:owner-1");
    readSecretKv.mockResolvedValue(JSON.stringify({ ...config, payload: {} }));
    expect(await getImageConfig("owner-1")).toBeNull();
    readSecretKv.mockResolvedValue("not json");
    expect(await getImageConfig("owner-1")).toBeNull();
  });

  it("asks for an original image of the folder with no text or real likenesses", () => {
    const prompt = buildCoverImagePrompt("Cosy winter films", "POSTER", "Seasonal");
    expect(prompt).toContain('"Cosy winter films"');
    expect(prompt).toContain('"Seasonal"');
    expect(prompt).toContain("No text");
    expect(prompt).toContain("tall portrait");
  });
});

describe("requestImage", () => {
  it("posts one image request at the tile's size, keeping the saved payload", async () => {
    guardedFetch.mockResolvedValue(json({ data: [{ b64_json: pngBase64 }] }));
    const image = await requestImage(config, SCOPE, "a prompt", "LANDSCAPE");
    expect(image.toString("base64")).toBe(pngBase64);
    const [url, scope, init] = guardedFetch.mock.calls[0]!;
    expect([url, scope]).toEqual([config.url, SCOPE]);
    expect(init.headers).toMatchObject({ Authorization: "Bearer sk", "Content-Type": "application/json" });
    expect(JSON.parse(init.body)).toEqual({ size: "1536x1024", model: "gpt-image-1", prompt: "a prompt", n: 1 });
  });

  it("fetches an image answered by address, on a private network only from the provider itself", async () => {
    const lan = { allowPrivateNetwork: true };
    const own = new URL("/files/img.png", config.url).href;
    for (const [url, allowPrivateNetwork] of [["http://192.168.1.1/admin", false], ["https://cdn.example/img.png", false], [own, true]] as const) {
      guardedFetch.mockReset();
      guardedFetch
        .mockResolvedValueOnce(json({ data: [{ url }] }))
        .mockResolvedValueOnce(new Response(Buffer.from(pngBase64, "base64")));
      const image = await requestImage(config, lan, "p", "SQUARE");
      expect(image.toString("base64")).toBe(pngBase64);
      expect(guardedFetch.mock.calls[1]!.slice(0, 2)).toEqual([url, { allowPrivateNetwork }]);
    }
  });

  it("refuses a disallowed address and doesn't echo the provider's errors", async () => {
    resolveAiProviderUrl.mockResolvedValueOnce(null);
    await expect(requestImage(config, SCOPE, "p", "SQUARE")).rejects.toThrow("isn't an allowed outbound target");
    expect(guardedFetch).not.toHaveBeenCalled();

    guardedFetch.mockResolvedValue(json({ error: { message: "secret detail" } }, 400));
    await expect(requestImage(config, SCOPE, "p", "SQUARE")).rejects.toThrow("answered with an error (400)");
    guardedFetch.mockResolvedValue(json({ data: [] }));
    await expect(requestImage(config, SCOPE, "p", "SQUARE")).rejects.toThrow("had no image");
    guardedFetch.mockRejectedValue(new Error("ECONNRESET secret"));
    await expect(requestImage(config, SCOPE, "p", "SQUARE")).rejects.toBeInstanceOf(ImageProviderError);
  });
});

describe("a provider's answer past the size limit", () => {
  const endless = () => {
    const cancelled = vi.fn();
    const chunk = new Uint8Array(1024 * 1024);
    const body = new ReadableStream({ pull: (controller) => controller.enqueue(chunk), cancel: cancelled });
    return { cancelled, response: new Response(body) };
  };

  // No declared length, as with a small compressed body that inflates.
  it("is dropped while it is read, whether it is the answer or the image it names", async () => {
    const answer = endless();
    guardedFetch.mockResolvedValueOnce(answer.response);
    await expect(requestImage(config, SCOPE, "p", "SQUARE")).rejects.toThrow("too large");
    expect(answer.cancelled).toHaveBeenCalledOnce();

    const image = endless();
    guardedFetch.mockResolvedValueOnce(json({ data: [{ url: "https://cdn.example/img.png" }] })).mockResolvedValueOnce(image.response);
    await expect(requestImage(config, SCOPE, "p", "SQUARE")).rejects.toThrow("too large");
    expect(image.cancelled).toHaveBeenCalledOnce();
  });
});

describe("daily allowance", () => {
  it("counts down, and gives back what it took when over the limit", async () => {
    queryRaw.mockResolvedValueOnce([{ value: "6" }]);
    expect(await reserveImages("owner-1", 2)).toBe(DAILY_IMAGE_LIMIT - 6);
    queryRaw.mockResolvedValueOnce([{ value: String(DAILY_IMAGE_LIMIT + 1) }]);
    await expect(reserveImages("owner-1", 2)).rejects.toBeInstanceOf(ImageQuotaError);
    expect(executeRaw).toHaveBeenCalledTimes(1);
  });
});

describe("generateFolderCovers", () => {
  it("makes two choices and says how many are left today", async () => {
    guardedFetch.mockImplementation(async () => json({ data: [{ b64_json: pngBase64 }] }));
    const result = await generateFolderCovers("p1", "Cosy", "POSTER", null);
    expect(result.covers.map((c) => c.id).sort()).toEqual(["id-1", "id-2"]);
    expect(result.remainingToday).toBe(DAILY_IMAGE_LIMIT - 2);
    expect(storeCover.mock.calls.every((call) => call[0] === "p1" && call[2] === "generated")).toBe(true);
    expect(executeRaw).not.toHaveBeenCalled();
  });

  it("gives back an image the provider failed to make", async () => {
    guardedFetch.mockResolvedValueOnce(json({ data: [{ b64_json: pngBase64 }] })).mockResolvedValueOnce(json({}, 500));
    const result = await generateFolderCovers("p1", "Cosy", "POSTER", null);
    expect(result.covers).toHaveLength(1);
    expect(result.remainingToday).toBe(DAILY_IMAGE_LIMIT - 1);
    expect(executeRaw).toHaveBeenCalledTimes(1);
  });

  it("throws the provider's failure when it made none, and needs a provider set up", async () => {
    guardedFetch.mockImplementation(async () => json({}, 401));
    await expect(generateFolderCovers("p1", "Cosy", "POSTER", null)).rejects.toThrow("(401)");
    expect(storeCover).not.toHaveBeenCalled();

    readSecretKv.mockResolvedValue(null);
    await expect(generateFolderCovers("p1", "Cosy", "POSTER", null)).rejects.toBeInstanceOf(ImageGenerationNotConfiguredError);
  });
});
