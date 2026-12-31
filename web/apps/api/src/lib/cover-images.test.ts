import { beforeEach, describe, expect, it, vi } from "vitest";
import sharp from "sharp";

const create = vi.fn();
const updateMany = vi.fn();
const deleteMany = vi.fn();
const findMany = vi.fn();
const transaction = vi.fn();
vi.mock("./prisma.js", () => ({
  prisma: {
    coverImage: {
      create: (...a: unknown[]) => create(...a),
      updateMany: (...a: unknown[]) => updateMany(...a),
      findMany: (...a: unknown[]) => findMany(...a),
      deleteMany: (...a: unknown[]) => deleteMany(...a),
    },
    $transaction: (...a: unknown[]) => transaction(...a),
  },
}));

const { COVER_SIZES, CoverImageError, PENDING_COVER_MS, UNUSED_COVER_MS, coverIdsIn, encodeCover, noteCoverReferences, storeCover, sweepCoverImages } =
  await import("./cover-images.js");
const { coverImageIdIn, coverImagePath, isCoverImagePath } = await import("./cover-image-path.js");

const ID = "0f8b2c1e-6f1a-4c3d-9a7b-2e5d4c3b2a19";
const png = (width: number, height: number, alpha = false) =>
  sharp({ create: { width, height, channels: alpha ? 4 : 3, background: alpha ? { r: 255, g: 0, b: 0, alpha: 0 } : "#3366ff" } }).png().toBuffer();

beforeEach(() => {
  vi.clearAllMocks();
  findMany.mockResolvedValue([]);
  create.mockResolvedValue({ id: ID });
  deleteMany.mockResolvedValue({ count: 0 });
  transaction.mockImplementation(async (ops: unknown[]) => ops);
});

describe("encodeCover (#1647)", () => {
  it("takes the picture formats a browser makes, and never draws an SVG or anything else", async () => {
    const source = sharp(await png(60, 60));
    for (const format of ["jpeg", "png", "webp", "gif", "avif"] as const) {
      expect((await encodeCover(await source.clone().toFormat(format).toBuffer(), "SQUARE", "upload")).width).toBe(512);
    }
    const svg = Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" width="60" height="60"><rect width="60" height="60"/></svg>');
    // sharp itself reads both of these.
    expect((await sharp(svg).metadata()).format).toBe("svg");
    for (const other of [svg, await source.clone().tiff().toBuffer(), Buffer.from("ftyp"), Buffer.alloc(3)]) {
      await expect(encodeCover(other, "SQUARE", "upload")).rejects.toThrow("isn't an image the website can use");
    }
  });

  it("crops any image to its tile's size as a JPEG", async () => {
    for (const shape of ["POSTER", "LANDSCAPE", "SQUARE"] as const) {
      const cover = await encodeCover(await png(1200, 700, true), shape, "upload");
      const meta = await sharp(cover.data).metadata();
      expect(meta.format).toBe("jpeg");
      expect([meta.width, meta.height]).toEqual([COVER_SIZES[shape].width, COVER_SIZES[shape].height]);
      expect(cover.contentType).toBe("image/jpeg");
    }
  });

  // Enlarged to cover the tile before the crop, 1 × 600 already took over a gigabyte.
  it("refuses a sliver that would be enlarged past the pixel limit, whichever way it is turned", async () => {
    await expect(encodeCover(await png(1, 100), "LANDSCAPE", "upload")).rejects.toThrow("too long and thin");
    await expect(encodeCover(await png(200, 1), "POSTER", "upload")).rejects.toThrow("too long and thin");
    // Within the limit as stored (1 × 120), past it as shown (120 × 1).
    const turned = await sharp(await png(1, 120)).withMetadata({ orientation: 6 }).jpeg().toBuffer();
    await expect(encodeCover(turned, "POSTER", "upload")).rejects.toThrow("too long and thin");
  });

  it("still takes small pictures and wide banners", async () => {
    for (const [width, height] of [[1, 1], [16, 16], [3000, 300], [300, 3000]] as const) {
      expect((await encodeCover(await png(width, height), "LANDSCAPE", "upload")).width).toBe(800);
    }
  });

  // Re-encoding strips the provider's own mark, so a generated cover gets ours (EU AI Act, Art. 50(2)).
  it("marks a generated cover as made by AI, and keeps no metadata on an upload", async () => {
    const xmp = async (source: "upload" | "generated") =>
      (await sharp((await encodeCover(await png(50, 50), "SQUARE", source)).data).metadata()).xmp?.toString("utf8");
    expect(await xmp("generated")).toContain("http://cv.iptc.org/newscodes/digitalsourcetype/trainedAlgorithmicMedia");
    expect(await xmp("upload")).toBeUndefined();
  });

  it("refuses what isn't an image, an empty file and one too large", async () => {
    await expect(encodeCover(Buffer.from("<svg onload=alert(1)>"), "POSTER", "upload")).rejects.toBeInstanceOf(CoverImageError);
    await expect(encodeCover(Buffer.alloc(0), "POSTER", "upload")).rejects.toBeInstanceOf(CoverImageError);
    await expect(encodeCover(Buffer.alloc(10 * 1024 * 1024 + 1), "POSTER", "upload")).rejects.toThrow("larger than 10 MB");
  });
});

describe("keeping covers", () => {
  it("stores a new one as a choice for a day, after clearing out expired ones", async () => {
    const now = new Date("2026-12-21T12:00:00Z");
    const stored = await storeCover("p1", await encodeCover(await png(50, 50), "SQUARE", "upload"), "upload", now);
    expect(stored).toEqual({ id: ID, path: `/images/covers/${ID}.jpg` });
    expect(deleteMany).toHaveBeenCalled();
    const data = create.mock.calls[0]![0].data;
    expect(data).toMatchObject({ profileId: "p1", source: "upload", width: 512, height: 512 });
    expect(data.pendingUntil).toEqual(new Date(now.getTime() + PENDING_COVER_MS));
  });

  it("drops the oldest choices past the most a profile can have open", async () => {
    findMany.mockResolvedValue([{ id: "old" }]);
    await storeCover("p1", await encodeCover(await png(50, 50), "SQUARE", "upload"), "upload");
    expect(findMany).toHaveBeenCalledWith(
      expect.objectContaining({
        where: { profileId: "p1", pendingUntil: { not: null } },
        orderBy: { createdAt: "desc" },
        skip: 40,
      })
    );
    expect(deleteMany).toHaveBeenLastCalledWith({ where: { id: { in: ["old"] } } });
  });

  it("finds the covers a profile's folders use, by address, absolute or not", () => {
    const other = "11111111-2222-4333-8444-555555555555";
    const ids = coverIdsIn([
      { folders: [{ coverImageUrl: `https://fetch.example/api/images/covers/${ID}.jpg` }, { coverImageUrl: "https://image.tmdb.org/x.jpg" }] },
      { folders: [{ coverImageUrl: `/images/covers/${other}.jpg?v=1` }, { coverImageUrl: null }, null] },
      "nonsense",
    ]);
    expect([...ids].sort()).toEqual([ID, other].sort());
    expect(coverIdsIn(null).size).toBe(0);
  });

  it("after a save: keeps the covers in use, starts the grace period for the rest", async () => {
    const now = new Date("2026-12-21T12:00:00Z");
    await noteCoverReferences("p1", [{ folders: [{ coverImageUrl: `/images/covers/${ID}.jpg` }] }], now);
    const [keep, unused] = updateMany.mock.calls.map((call) => call[0]);
    expect(keep).toMatchObject({ where: { profileId: "p1", id: { in: [ID] } }, data: { pendingUntil: null, unusedSince: null } });
    // Only kept covers not already unused, and only this profile's.
    expect(unused).toMatchObject({ where: { profileId: "p1", id: { notIn: [ID] }, pendingUntil: null, unusedSince: null }, data: { unusedSince: now } });
  });

  it("sweeps choices nobody picked and covers unused for a week", async () => {
    const now = new Date("2026-12-21T12:00:00Z");
    await sweepCoverImages(now);
    expect(deleteMany.mock.calls[0]![0].where.OR).toEqual([
      { pendingUntil: { lt: now } },
      { unusedSince: { lt: new Date(now.getTime() - UNUSED_COVER_MS) } },
    ]);
  });
});

describe("cover addresses", () => {
  it("matches only a cover's exact path", () => {
    expect(isCoverImagePath(coverImagePath(ID))).toBe(true);
    expect(isCoverImagePath(`${coverImagePath(ID)}?w=1`)).toBe(true);
    expect(isCoverImagePath(`/images/covers/${ID}.png`)).toBe(false);
    expect(isCoverImagePath(`/images/covers/${ID}.jpg/../../profiles`)).toBe(false);
    expect(isCoverImagePath("/images/covers/")).toBe(false);
    expect(coverImageIdIn(`https://x/api/images/covers/${ID}.jpg`)).toBe(ID);
    expect(coverImageIdIn(`https://x/images/covers/${ID}.jpgx`)).toBeNull();
  });
});
