import { beforeEach, describe, expect, it, vi } from "vitest";
import sharp from "sharp";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const COVER_ID = "0f8b2c1e-6f1a-4c3d-9a7b-2e5d4c3b2a19";

vi.mock("../lib/profile.js", () => ({
  resolveProfileParam: async (request: { profileId?: string }) => {
    request.profileId = PROFILE_ID;
  },
  refuseHelpGrant: async () => undefined,
}));
const prismaMock = {
  coverImage: { findUnique: vi.fn(), create: vi.fn(), deleteMany: vi.fn(), findMany: vi.fn(async () => []) },
};
vi.mock("../lib/prisma.js", () => ({ prisma: prismaMock }));

const buildApp = () => buildRouteApp(() => import("./cover-images.js"), {}, { kind: "session" } as never);

beforeEach(() => {
  vi.clearAllMocks();
  prismaMock.coverImage.deleteMany.mockResolvedValue({ count: 0 });
  prismaMock.coverImage.create.mockResolvedValue({ id: COVER_ID });
});

describe("GET /images/covers/:file (#1647)", () => {
  it("serves a kept cover, cached for a year and loadable from anywhere", async () => {
    prismaMock.coverImage.findUnique.mockResolvedValue({ data: new Uint8Array([1, 2, 3]), contentType: "image/jpeg" });
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: `/images/covers/${COVER_ID}.jpg` });
    expect(res.statusCode).toBe(200);
    expect(res.headers["content-type"]).toBe("image/jpeg");
    expect(res.headers["cache-control"]).toBe("public, max-age=31536000, immutable");
    expect(res.headers["cross-origin-resource-policy"]).toBe("cross-origin");
    expect([...res.rawPayload]).toEqual([1, 2, 3]);
    expect(prismaMock.coverImage.findUnique.mock.calls[0]![0].where).toEqual({ id: COVER_ID });
  });

  it("answers 404 for an id that isn't a cover's, without asking the database for a malformed one", async () => {
    prismaMock.coverImage.findUnique.mockResolvedValue(null);
    const app = await buildApp();
    expect((await app.inject({ method: "GET", url: `/images/covers/${COVER_ID}.jpg` })).statusCode).toBe(404);
    expect((await app.inject({ method: "GET", url: "/images/covers/nope.jpg" })).statusCode).toBe(404);
    expect((await app.inject({ method: "GET", url: `/images/covers/${COVER_ID}.png` })).statusCode).toBe(404);
    expect(prismaMock.coverImage.findUnique).toHaveBeenCalledTimes(1);
  });
});

describe("POST /profiles/:id/collections/cover-images", () => {
  const url = `/profiles/${PROFILE_ID}/collections/cover-images`;

  it("keeps an uploaded image, sized for its tile, as a choice", async () => {
    const png = await sharp({ create: { width: 300, height: 300, channels: 3, background: "#123456" } }).png().toBuffer();
    const app = await buildApp();
    const res = await app.inject({ method: "POST", url, payload: { data: `data:image/png;base64,${png.toString("base64")}`, shape: "LANDSCAPE" } });
    expect(res.statusCode).toBe(201);
    expect(res.json()).toEqual({ id: COVER_ID, path: `/images/covers/${COVER_ID}.jpg` });
    const data = prismaMock.coverImage.create.mock.calls[0]![0].data;
    expect(data).toMatchObject({ profileId: PROFILE_ID, source: "upload", width: 800, height: 450, contentType: "image/jpeg" });
    expect(data.pendingUntil).toBeInstanceOf(Date);
  });

  it("refuses what isn't an image, and a shape that isn't a tile's", async () => {
    const app = await buildApp();
    const notImage = await app.inject({ method: "POST", url, payload: { data: Buffer.from("hello").toString("base64"), shape: "POSTER" } });
    expect(notImage.statusCode).toBe(400);
    expect(notImage.json().code).toBe("invalid_image");
    expect((await app.inject({ method: "POST", url, payload: { data: "aGk=", shape: "ROUND" } })).statusCode).toBe(400);
    expect(prismaMock.coverImage.create).not.toHaveBeenCalled();
  });
});
