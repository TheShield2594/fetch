import sharp from "sharp";
import { prisma } from "./prisma.js";
import { coverImageIdIn, coverImagePath } from "./cover-image-path.js";

/**
 * Home folder covers kept by the website (#1647): uploaded, or made by the
 * account's image-generation provider. Each is resized to its tile and
 * re-encoded as a JPEG before it is stored, so what is served is always a small
 * plain image whatever came in (no metadata, no animation, no other format),
 * except that a generated one says so in its XMP (AI_GENERATED_XMP), and the TV loads it from `/images/covers/<id>.jpg` like any artwork.
 *
 * Nothing is kept for long without a folder using it: a new image is a choice
 * (`pendingUntil`) until a save of the profile's folders uses it, and one no
 * folder uses any more goes a week later (`unusedSince`). See CoverImage in
 * schema.prisma.
 */

export type TileShape = "POSTER" | "LANDSCAPE" | "SQUARE";

export const TILE_SHAPES: readonly TileShape[] = ["POSTER", "LANDSCAPE", "SQUARE"];

/** Each tile's stored size: larger than the TV draws it, small enough to load at once. */
export const COVER_SIZES: Record<TileShape, { width: number; height: number }> = {
  POSTER: { width: 400, height: 600 },
  LANDSCAPE: { width: 800, height: 450 },
  SQUARE: { width: 512, height: 512 },
};

/** The largest image taken in, before it is shrunk. */
export const MAX_COVER_INPUT_BYTES = 10 * 1024 * 1024;
/**
 * A picture bigger than this many pixels is refused rather than decoded (a
 * "decompression bomb"). So is one that would pass it once enlarged to cover its
 * tile, before the crop: 1 × 3,000 pixels is a tiny file that fills gigabytes.
 */
const MAX_INPUT_PIXELS = 40_000_000;

/** How long an image stays a choice without a save using it. */
export const PENDING_COVER_MS = 24 * 60 * 60 * 1000;
/** How long a kept image no folder uses stays, in case a newer copy of the folders still does. */
export const UNUSED_COVER_MS = 7 * 24 * 60 * 60 * 1000;

const NOT_A_PICTURE = "That file isn't an image the website can use. Try a JPEG, PNG or WebP.";

export class CoverImageError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "CoverImageError";
  }
}

/**
 * IPTC's machine-readable mark for media made by a trained model. Re-encoding
 * drops whatever mark the provider put in the file, so generated covers get
 * this one (EU AI Act, Art. 50(2)).
 */
export const AI_GENERATED_XMP = `<?xpacket begin="\uFEFF" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" xmlns:Iptc4xmpExt="http://iptc.org/std/Iptc4xmpExt/2008-02-29/" Iptc4xmpExt:DigitalSourceType="http://cv.iptc.org/newscodes/digitalsourcetype/trainedAlgorithmicMedia"/></rdf:RDF></x:xmpmeta>
<?xpacket end="w"?>`;

const XMP_HEADER = Buffer.from("http://ns.adobe.com/xap/1.0/\0", "latin1");
/** Present in a file that carries the mark, whoever wrote it. */
const AI_GENERATED_TERM = Buffer.from("digitalsourcetype/trainedAlgorithmicMedia", "latin1");

/**
 * `jpeg` with AI_GENERATED_XMP put in its header, or null when it is already
 * marked or isn't a JPEG. The picture itself is copied byte for byte, so
 * nothing is lost to another round of compression.
 */
export const withAiGeneratedMark = (jpeg: Buffer): Buffer | null => {
  if (jpeg.length < 4 || jpeg.readUInt16BE(0) !== 0xffd8 || jpeg.includes(AI_GENERATED_TERM)) return null;
  // JFIF asks for its own segment (APP0) to come straight after the start.
  const at = jpeg.readUInt16BE(2) === 0xffe0 && jpeg.length >= 6 ? 4 + jpeg.readUInt16BE(4) : 2;
  if (at > jpeg.length) return null;
  const body = Buffer.concat([XMP_HEADER, Buffer.from(AI_GENERATED_XMP, "utf8")]);
  const segment = Buffer.alloc(4);
  segment.writeUInt16BE(0xffe1, 0);
  segment.writeUInt16BE(body.length + 2, 2);
  return Buffer.concat([jpeg.subarray(0, at), segment, body, jpeg.subarray(at)]);
};

/**
 * Whether the file starts as a JPEG, PNG, GIF, WebP or AVIF does. sharp would
 * also read an SVG, a document whose drawing time neither its size nor its
 * canvas bounds, so what isn't one of these never reaches it.
 */
const isAllowedPicture = (input: Buffer): boolean => {
  const at = (offset: number, text: string) => input.subarray(offset, offset + text.length).equals(Buffer.from(text, "latin1"));
  if (at(0, "\xff\xd8\xff") || at(0, "\x89PNG\r\n\x1a\n") || at(0, "GIF87a") || at(0, "GIF89a")) return true;
  if (at(0, "RIFF") && at(8, "WEBP")) return true;
  if (!at(4, "ftyp")) return false;
  // AVIF names itself as the main brand or among the compatible ones.
  const brands = input.subarray(8, Math.min(input.readUInt32BE(0), 256)).toString("latin1");
  return brands.includes("avif") || brands.includes("avis");
};

/** How long one step of re-encoding may take; a real picture takes well under a second. */
const ENCODE_TIMEOUT_SECONDS = 10;

export type EncodedCover = { data: Buffer; width: number; height: number; contentType: "image/jpeg" };

/**
 * `input` (a JPEG, PNG, WebP, AVIF, or a GIF's first frame)
 * cropped to fill `shape`'s tile around its centre, as a JPEG. Throws a
 * `CoverImageError` for anything that isn't an image it can read. A
 * `generated` one is marked as made by AI; an upload keeps no metadata.
 */
export const encodeCover = async (input: Buffer, shape: TileShape, source: "upload" | "generated"): Promise<EncodedCover> => {
  if (input.length === 0) throw new CoverImageError("The image is empty.");
  if (input.length > MAX_COVER_INPUT_BYTES) throw new CoverImageError("The image is larger than 10 MB.");
  if (!isAllowedPicture(input)) throw new CoverImageError(NOT_A_PICTURE);
  const { width, height } = COVER_SIZES[shape];
  const options = { limitInputPixels: MAX_INPUT_PIXELS, animated: false };
  try {
    // As the picture is shown, after its EXIF rotation.
    const { autoOrient: shown } = await sharp(input, options).metadata();
    const scale = Math.max(width / shown.width, height / shown.height);
    if (shown.width * scale * shown.height * scale > MAX_INPUT_PIXELS) {
      throw new CoverImageError("That image is too long and thin for a cover. Crop it first.");
    }
    const image = sharp(input, options)
      .rotate()
      .resize(width, height, { fit: "cover", position: "attention" })
      // Transparent parts on the TV's dark background, not black-on-unknown.
      .flatten({ background: "#111111" })
      .jpeg({ quality: 82, mozjpeg: true })
      .timeout({ seconds: ENCODE_TIMEOUT_SECONDS });
    const data = await (source === "generated" ? image.withXmp(AI_GENERATED_XMP) : image).toBuffer();
    return { data, width, height, contentType: "image/jpeg" };
  } catch (error) {
    if (error instanceof CoverImageError) throw error;
    throw new CoverImageError(NOT_A_PICTURE);
  }
};

/** Choices a profile can have open: more than anyone makes before a save. */
const MAX_PENDING_COVERS = 40;

/**
 * Keeps `cover` for `profileId` as a choice (until a save of its folders uses
 * it) and returns its id and the path it is served at. Clears out expired
 * images first, and the oldest choices past `MAX_PENDING_COVERS` after, so a
 * profile that never saves can't pile them up.
 */
export const storeCover = async (
  profileId: string,
  cover: EncodedCover,
  source: "upload" | "generated",
  now: Date = new Date()
): Promise<{ id: string; path: string }> => {
  await sweepCoverImages(now);
  const row = await prisma.coverImage.create({
    data: {
      profileId,
      contentType: cover.contentType,
      data: new Uint8Array(cover.data),
      width: cover.width,
      height: cover.height,
      source,
      pendingUntil: new Date(now.getTime() + PENDING_COVER_MS),
    },
    select: { id: true },
  });
  const surplus = await prisma.coverImage.findMany({
    where: { profileId, pendingUntil: { not: null } },
    orderBy: { createdAt: "desc" },
    skip: MAX_PENDING_COVERS,
    select: { id: true },
  });
  if (surplus.length > 0) await prisma.coverImage.deleteMany({ where: { id: { in: surplus.map(({ id }) => id) } } });
  return { id: row.id, path: coverImagePath(row.id) };
};

export const readCover = (id: string) =>
  prisma.coverImage.findUnique({ where: { id }, select: { data: true, contentType: true } });

/** Every cover kept here that a profile's folders (`collections`, as saved) point at. */
export const coverIdsIn = (collections: unknown): Set<string> => {
  const ids = new Set<string>();
  if (!Array.isArray(collections)) return ids;
  for (const collection of collections as unknown[]) {
    const folders = (collection as { folders?: unknown } | null)?.folders;
    if (!Array.isArray(folders)) continue;
    for (const folder of folders as unknown[]) {
      const id = coverImageIdIn((folder as { coverImageUrl?: unknown } | null)?.coverImageUrl);
      if (id) ids.add(id);
    }
  }
  return ids;
};

/**
 * After a save of `profileId`'s folders: the covers they use are kept (no
 * longer choices, no longer unused), and the profile's kept covers they don't
 * use are marked unused, to go a week later unless a save uses them again.
 */
export const noteCoverReferences = async (profileId: string, collections: unknown, now: Date = new Date()): Promise<void> => {
  const used = [...coverIdsIn(collections)];
  await prisma.$transaction([
    prisma.coverImage.updateMany({
      where: { profileId, id: { in: used }, OR: [{ pendingUntil: { not: null } }, { unusedSince: { not: null } }] },
      data: { pendingUntil: null, unusedSince: null },
    }),
    prisma.coverImage.updateMany({
      where: { profileId, id: { notIn: used }, pendingUntil: null, unusedSince: null },
      data: { unusedSince: now },
    }),
  ]);
};

/** Deletes choices nobody picked and kept covers unused for a week. */
export const sweepCoverImages = async (now: Date = new Date()): Promise<number> => {
  const result = await prisma.coverImage.deleteMany({
    where: {
      OR: [{ pendingUntil: { lt: now } }, { unusedSince: { lt: new Date(now.getTime() - UNUSED_COVER_MS) } }],
    },
  });
  return result.count;
};

/**
 * Marks the generated covers stored before they were marked when made (#1727).
 * One picture is read at a time, and a marked one is left as it is, so it can
 * be stopped and run again. Returns how many it marked.
 */
export const markStoredGeneratedCovers = async (): Promise<number> => {
  const rows = await prisma.coverImage.findMany({ where: { source: "generated" }, select: { id: true } });
  let marked = 0;
  for (const { id } of rows) {
    const cover = await readCover(id);
    const data = cover && withAiGeneratedMark(Buffer.from(cover.data));
    if (!data) continue;
    // updateMany, as the cover may have been swept since it was read.
    marked += (await prisma.coverImage.updateMany({ where: { id }, data: { data: new Uint8Array(data) } })).count;
  }
  return marked;
};
